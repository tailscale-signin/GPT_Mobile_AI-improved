package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligencePublicationTest {
    @Test
    fun finalValidationRejectsBadCandidatesWhileValidOriginalsAvoidAnExtraRewrite() = runBlocking {
        for (original in listOf("4", "The result is 4")) {
            val task = "The attached document records a total of four. Return only the number."
            val policy = IntelligenceExecutionPolicy.accept(task, IntelligenceEffort.BALANCED, IntelligenceExecutionOwner.ORDINARY, "selected", 0, 1_024, 2, 1_000L)
            val trace = mutableListOf<String>()
            var saved: JsonObject? = null
            val workflow = IntelligenceWorkflowSession(
                delegate = answer(original, "original"), policy = policy, task = task,
                open = { role, instruction, _, _ ->
                    trace += role
                    if (role == IntelligenceWorkflowSession.REPAIR_ROLE) {
                        answer("The result is 4", "model-correction")
                    } else {
                        val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted review packet:\n")).jsonObject
                        answer(
                            buildJsonObject {
                                put("candidateDigest", packet.getValue("candidateDigest"))
                                put("evidenceDigest", packet.getValue("evidenceDigest"))
                                put("verdict", "REVISE")
                                put("reason", "A model check can be mistaken")
                                put("issues", JsonArray(listOf(JsonPrimitive("Add explanation"))))
                            }.toString(),
                            "model-check"
                        )
                    }
                },
                continueWith = { error("Balanced has no planning pass") },
                load = { saved }, save = { saved = it }, admit = { _, _, _ -> true }, clock = { 1_000L }
            )
            val validated = AnswerValidationSession(
                workflow,
                task,
                replaceDraft = { _, _ -> error("An unpublished candidate must never replace a visible draft") },
                bufferInitialDraft = true
            ) { _, failures, _ ->
                assertTrue("EXPECTED_NUMBER_WITHOUT_UNITS" in failures)
                trace += "deterministic-rewrite"
                answer("4", "final-rewrite")
            }
            val events = validated.streamRound(emptyList(), emptyList()).toList()
            assertEquals(listOf("intelligence-review", "intelligence-repair") + if (original == "4") emptyList() else listOf("deterministic-rewrite"), trace)
            val delivered = events.filterIsInstance<ProviderEvent.TextDelta>()
            assertEquals(listOf("4"), delivered.map { it.text })
            assertEquals(if (original == "4") "original" else "final-rewrite", delivered.single().lineage.invocationId)
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test
    fun privateLengthFailureDoesNotMarkCompletePrimaryAsTruncated() = runBlocking {
        val task = "Calculate 2+2. Return only the number."
        val policy = IntelligenceExecutionPolicy.accept(task, IntelligenceEffort.DEEP, IntelligenceExecutionOwner.ORDINARY, "selected", 0, 1_024, 1, 1_000L)
        var saved: JsonObject? = null
        val workflow = IntelligenceWorkflowSession(
            answer("4", "primary"), policy, task,
            open = { _, _, _, _ -> answer("incomplete private verdict", "private-check", "length") },
            continueWith = { error("Only one private stage is allowed") },
            load = { saved }, save = { saved = it }, admit = { _, _, _ -> true }, clock = { 1_000L }
        )
        val validated = AnswerValidationSession(workflow, task) { _, _, _ -> error("Private finish reason must not trigger a rewrite") }
        val events = validated.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("4"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals("primary", events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.invocationId)
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals("NOT_COMPLETED", workflow.receipt().reviewStatus)
    }

    @Test
    fun bufferedProStackRetainsControlsAndSpendsOnlyOneOriginalRequestPerActiveAction() = runBlocking {
        for (action in IntelligenceRunAction.entries) {
            for (truncated in listOf(false, true)) {
                val task = "Explain how to implement bounded retries and preserve cancellation."
                val original = "Retry only transient failures within the accepted bound and propagate cancellation."
                val policy = IntelligenceExecutionPolicy.accept(task, IntelligenceEffort.PRO, IntelligenceExecutionOwner.ORDINARY, "selected", 0, 1_024, 4, 1_000L)
                val requests = AtomicInteger()
                val taskBudget = WorkerRequestBudget(60_000L, requests, requestLimit = 6)
                var directCalls = 0
                var plannedCalls = 0
                var privateCalls = 0
                var preparations = 0
                var saved: JsonObject? = null
                val checkpoints = mutableListOf<Pair<String, Boolean>>()
                val originalProvider = object : AgentProviderSession {
                    override val supportsIntelligenceRunControl = true
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        assertEquals(action, currentCoroutineContext()[IntelligenceRunRequestScope]?.action)
                        assertTrue(tools.isEmpty())
                        requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
                        directCalls++
                        emit(ProviderEvent.TextDelta("Cancellation must also be checked before each retry."))
                        emit(ProviderEvent.Usage(finishReason = if (truncated) "length" else "stop"))
                        emit(ProviderEvent.Completed)
                    }
                }
                val continued = OutputLimitRecoverySession(originalProvider, maxContinuations = 3) { _, _ -> error("An active control cannot open a continuation") }
                val workflow = IntelligenceWorkflowSession(
                    delegate = continued, policy = policy, task = task,
                    open = { role, instruction, _, _ ->
                        privateCalls++
                        when (role) {
                            IntelligenceWorkflowSession.PLAN_ROLE -> answer("""{"steps":[{"goal":"Explain bounded retries","check":"Preserve cancellation"}]}""", "plan")
                            IntelligenceWorkflowSession.REPAIR_ROLE -> answer(original, "corrected")
                            else -> {
                                val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted review packet:\n")).jsonObject
                                val consistent = packet["candidate"] == JsonPrimitive(original)
                                answer(
                                    buildJsonObject {
                                        put("candidateDigest", packet.getValue("candidateDigest"))
                                        put("evidenceDigest", packet.getValue("evidenceDigest"))
                                        put("verdict", if (consistent) "CONSISTENT" else "REVISE")
                                        put("reason", "Check the accepted retry bound")
                                        put("issues", JsonArray(if (consistent) emptyList() else listOf(JsonPrimitive("State the retry bound"))))
                                    }.toString(),
                                    "review"
                                )
                            }
                        }
                    },
                    continueWith = {
                        plannedCalls++
                        OutputLimitRecoverySession(answer("Keep retrying transient failures.", "planned")) { _, _ -> error("The original answer is complete") }
                    },
                    load = { saved }, save = { saved = it }, admit = { _, _, _ -> true }, clock = { 1_000L }
                )
                val deferred = IntelligenceTurnExecution.deferred(continued) {
                    preparations++
                    workflow
                }
                val validated = AnswerValidationSession(
                    deferred,
                    task,
                    save = { text, valid -> checkpoints += text to valid },
                    replaceDraft = { _, _ -> error("The initial answer is buffered and the control appends") },
                    bufferInitialDraft = true
                ) { _, _, _ -> error("Neither valid initial prose nor an active control requires a replacement") }
                assertTrue(validated.supportsIntelligenceRunControl)
                val first = mutableListOf<ProviderEvent>()
                withContext(taskBudget) {
                    validated.streamRound(emptyList(), emptyList()).collect { event ->
                        if (event is ProviderEvent.TextDelta) assertEquals(4, privateCalls)
                        first += event
                    }
                }
                assertEquals(listOf(original), first.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals("corrected", first.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.invocationId)
                assertEquals(5, requests.get())
                assertEquals(0, directCalls)
                assertEquals(2, workflow.receipt().completedChecks)
                val snapshot = saved
                val work = workflow.receipt()
                val retained = checkpoints.toList()
                val scope = IntelligenceRunRequestScope("run", 1, action, original)
                val events = withContext(scope + scope.physicalBudget(30_000L, taskBudget)) {
                    validated.streamRound(emptyList(), emptyList()).toList()
                }
                assertEquals(1, directCalls)
                assertEquals(1, plannedCalls)
                assertEquals(1, preparations)
                assertEquals(4, privateCalls)
                assertEquals(6, requests.get())
                assertEquals(snapshot, saved)
                assertEquals(work, workflow.receipt())
                if (truncated) {
                    assertTrue(events.any { it is ProviderEvent.Failed })
                    assertFalse(events.any { it is ProviderEvent.Completed })
                    if (action == IntelligenceRunAction.THINK_DEEPER) assertEquals(retained, checkpoints)
                } else {
                    assertEquals(ProviderEvent.Completed, events.last())
                    assertTrue(checkpoints.last().first.startsWith(original + scope.separator))
                    assertEquals(action == IntelligenceRunAction.THINK_DEEPER, checkpoints.last().second)
                }
            }
        }
    }

    @Test
    fun bufferedToolProseKeepsItsPublishedOwnerForFencedFinalReplacement() = runBlocking {
        val task = "Explain the available evidence."
        val interim = "Reading the authorized evidence."
        val final = "The available evidence supports the stated conclusion."
        var rounds = 0
        val replacements = mutableListOf<Pair<String, String>>()
        val provider = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = if (rounds++ == 0) {
                flowOf(ProviderEvent.TextDelta(interim), ProviderEvent.ToolCall("one", "read", JsonObject(emptyMap())), ProviderEvent.Completed)
            } else {
                flowOf(ProviderEvent.TextDelta(final), ProviderEvent.Completed)
            }
        }
        val validated = AnswerValidationSession(
            provider,
            task,
            replaceDraft = { digest, value ->
                replacements += digest to value
                true
            },
            bufferInitialDraft = true
        ) { _, _, _ -> error("The complete answer needs no rewrite") }
        assertTrue(validated.supportsIntelligenceRunControl)
        assertEquals(listOf(interim), validated.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        val events = validated.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertEquals(listOf(IntelligenceExecutionPolicy.digest(interim) to final), replacements)
    }

    private fun answer(text: String, invocation: String, finish: String = "stop"): AgentProviderSession = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            currentCoroutineContext()[WorkerRequestBudget]?.acquireRequest()
            emit(ProviderEvent.TextDelta(text, OutputLineage(OutputOrigin.MODEL_TEXT, invocation)))
            emit(ProviderEvent.Usage(finishReason = finish, invocationId = invocation))
            emit(ProviderEvent.Completed)
        }
    }
}
