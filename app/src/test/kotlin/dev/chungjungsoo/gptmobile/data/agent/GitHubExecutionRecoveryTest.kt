package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.ProviderContinuationConnectivity
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate
import java.net.UnknownHostException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionRecoveryTest {
    private val read = AgentToolDefinition("github_read", "Read the selected source", JsonObject(emptyMap()))
    private val call = ProviderEvent.ToolCall("source", read.name, JsonObject(emptyMap()))
    private val receipt = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Saved result"), false)))
    private val interrupted = ProviderEvent.Failed(
        "The response stopped",
        errorCode = "CONNECTION_ABORTED",
        failureDetails = buildJsonObject {
            put("failed_stage", "response_stream")
            put("http_status", 200)
            put("remote_acceptance", "YES")
            put("dispatched", true)
            put("generation_completed", false)
            put("retryable", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", true)
        }
    )

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun unsentDnsGateAfterToolsUsesOneLiveRecoveryWithoutReplayingTheTurn() = runTest {
        val gate = ResearchConnectivityGate { testScheduler.currentTime }
        val network = ProviderContinuationConnectivity { testScheduler.currentTime }
        val host = "provider.example"
        gate.failed(host, UnknownHostException())
        network.networkChanged("wifi", "VALIDATED")
        val context = buildJsonObject {
            put("profile_uid", "profile")
            put("model", "model")
            put("task_binding", "a".repeat(64))
        }
        val details = buildJsonObject {
            put("failed_stage", "provider_admission")
            put("dispatch_state", "PRECHECK_REJECTED")
            put("waiting_for_connectivity", true)
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("generation_completed", false)
            put("partial_output_preserved", false)
            put("visible_output_preserved", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", true)
            put("retryable", false)
            put("retry_after_ms", 15000)
        }
        val wait = ProviderLimitDecision("TEST", "profile", "model", 15000, "scope", "DNS_RESOLUTION_FAILED", true, retrySource = "CONNECTIVITY_BACKOFF")
        val blocked = ProviderEvent.Failed("DNS unavailable", errorCode = wait.category, providerLimit = wait, failureDetails = details)
        var opened = 0
        var saved: JsonObject? = null
        val owner = GitHubOutputContinuationSession(
            session(),
            checkpointContext = context,
            saveCheckpoint = { saved = it },
            awaitConnectivity = { network.awaitUsable(host, it, gate) }
        ) { draft, retained, _ ->
            opened++
            assertEquals("", draft)
            assertEquals(listOf(receipt), retained)
            assertEquals(15000L, testScheduler.currentTime)
            session(ProviderEvent.TextDelta("Result from saved evidence."), ProviderEvent.Completed)
        }
        val reader = owner.executionStage(session(blocked))
        val failure = reader.streamRound(listOf(read), listOf(receipt)).toList().last() as ProviderEvent.Failed
        assertNull(failure.providerLimit)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive("INTERRUPTED"), saved?.get("state"))
        assertNull(GitHubTaskRecovery.delayMillis(failure, 1))
        assertNull(GitHubTaskRecovery.delayMillis(failure, 0, hasUnknownOutcome = true))
        delay(requireNotNull(GitHubTaskRecovery.delayMillis(failure, 0)))
        assertTrue(reader.awaitRecoveryReady(30_000))
        assertEquals(ProviderEvent.Completed, reader.streamRound(listOf(read), listOf(receipt)).toList().last())
        assertEquals(1, opened)
        assertEquals(JsonPrimitive(1), saved?.get("transport_recoveries"))
        for (key in listOf("dispatched", "logical_continuation_allowed", "request_replay_allowed", "generation_completed", "visible_output_preserved")) {
            val changed = blocked.copy(failureDetails = JsonObject(details + (key to JsonPrimitive(details[key] != JsonPrimitive(true)))))
            assertEquals(changed, GitHubTaskRecovery.afterToolDnsPreflight(changed, context))
        }
        assertEquals(blocked, GitHubTaskRecovery.afterToolDnsPreflight(blocked, JsonObject(emptyMap())))
        val initial = GitHubOutputContinuationSession(session(blocked), checkpointContext = context) { _, _, _ -> error("No initial retry") }
        assertEquals(blocked, initial.streamRound(listOf(read), emptyList()).toList().last())
    }

    @Test fun acceptedStreamWithNoHttpRetryCanContinueOnceFromItsSettledReceipts() = runTest {
        var saved: JsonObject? = null
        var opened = 0
        val owner = GitHubOutputContinuationSession(
            session(ProviderEvent.ThinkingDelta("Do not save"), interrupted),
            recoveryRevision = "run",
            saveCheckpoint = { saved = it },
            readCheckpoint = { saved }
        ) { draft, exchanges, tools ->
            opened++
            assertEquals("", draft)
            assertEquals(listOf(receipt), exchanges)
            assertEquals(listOf(read), tools)
            session(ProviderEvent.TextDelta("Result from the retained source."), ProviderEvent.Completed)
        }
        val failure = owner.streamRound(listOf(read), listOf(receipt)).toList().last() as ProviderEvent.Failed
        assertEquals(1000L, GitHubTaskRecovery.delayMillis(failure, 0))
        assertNull(GitHubTaskRecovery.delayMillis(failure, 1))
        assertEquals(JsonPrimitive(true), saved?.get("resume_allowed"))
        assertEquals(JsonPrimitive(false), (saved?.get("failure_details") as JsonObject)["request_replay_allowed"])
        assertFalse(saved.toString().contains("Do not save"))
        assertEquals(0, opened)
        val result = owner.streamRound(listOf(read), listOf(receipt)).toList()
        assertEquals(1, opened)
        assertEquals(ProviderEvent.Completed, result.last())
        val completed = requireNotNull(saved)
        assertEquals(JsonPrimitive(1), completed["transport_recoveries"])
        assertEquals(JsonPrimitive(0), completed["continuations"])
        assertEquals(JsonPrimitive(false), completed["tool_actions_replayed"])
    }

    @Test fun transportPermissionNeverOverridesAnExplicitVetoOrUnsettledOutcome() = runTest {
        for ((key, value) in mapOf(
            "logical_continuation_allowed" to false,
            "resume_allowed" to false,
            "requires_reconciliation" to true,
            "user_input_required" to true,
            "generation_completed" to true
        )) {
            val veto = interrupted.copy(failureDetails = JsonObject(interrupted.failureDetails.orEmpty() + (key to JsonPrimitive(value))))
            var saved: JsonObject? = null
            val owner = GitHubOutputContinuationSession(
                session(veto),
                readCheckpoint = { saved },
                saveCheckpoint = { saved = it }
            ) { _, _, _ -> error("No generation after a veto") }
            assertNull(GitHubTaskRecovery.delayMillis(veto, 0))
            assertEquals(veto, owner.streamRound(emptyList(), emptyList()).toList().last())
            assertEquals(JsonPrimitive(false), saved?.get("resume_allowed"))
            assertEquals("BLOCKED", (owner.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed).taskOutcome)
        }
    }

    @Test fun executionReaderKeepsItsDraftAndSharesThePrimaryLengthBudget() = runTest {
        val prefix = "The first verified finding is retained."
        val limit = ProviderEvent.Failed("Length boundary", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        val checkpoints = mutableListOf<JsonObject>()
        var requests = 0
        val reader = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                requests++
                assertEquals(listOf(receipt), exchanges)
                emit(ProviderEvent.TextDelta(prefix))
                emit(ProviderEvent.Usage(outputTokens = 5379, reasoningTokens = 4660))
                emit(limit)
            }
        }
        val original = GitHubOutputContinuationSession(
            session(call, ProviderEvent.Completed),
            initialContinuationAttempts = 1,
            saveCheckpoint = { checkpoints += it }
        ) { _, _, _ -> error("No continuation before the tool result") }
        original.streamRound(listOf(read), emptyList()).toList()
        val owner = GitHubOutputContinuationSession(
            session(),
            maxContinuations = 2,
            readCheckpoint = { checkpoints.lastOrNull() },
            saveCheckpoint = { checkpoints += it }
        ) { draft, confirmed, definitions ->
            assertEquals(2, attempt)
            assertTrue(lengthClaim)
            assertEquals(prefix, draft)
            assertEquals(listOf(receipt), confirmed)
            assertEquals(listOf(read), definitions)
            session(ProviderEvent.TextDelta(prefix + " Further checks are pending."), ProviderEvent.Completed)
        }
        val events = owner.executionStage(reader).streamRound(listOf(read), listOf(receipt)).toList()
        assertEquals(1, requests)
        assertEquals(2, owner.continuationAttemptsUsed())
        assertEquals(5379, events.filterIsInstance<ProviderEvent.Usage>().single().outputTokens)
        assertEquals(prefix + " Further checks are pending.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
        val saved = checkpoints.first { it["state"] == JsonPrimitive("OUTPUT_LIMIT") }
        assertEquals(JsonPrimitive(prefix), saved["draft"])
        assertEquals(1, (saved["completed_results"] as JsonArray).size)
        assertEquals(JsonPrimitive(false), checkpoints.last()["task_completion_evaluated"])
    }

    @Test fun executionReplanCannotSkipAPendingToolHandoff() = runTest {
        val owner = GitHubOutputContinuationSession(session(call, ProviderEvent.Completed)) { _, _, _ ->
            error("Wait for the missing receipt")
        }
        owner.streamRound(listOf(read), emptyList()).toList()
        val reader = session(ProviderEvent.TextDelta("Unexpected"), ProviderEvent.Completed)
        val failure = owner.executionStage(reader).streamRound(listOf(read), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("OUTPUT_CONTINUATION_PENDING_TOOLS", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(0, owner.continuationAttemptsUsed())
    }

    @Test fun onlyAnUnsentExecutionPlanCanSwitchToANoToolsSynthesis() = runTest {
        for (veto in listOf(false, true)) {
            val admission = ProviderEvent.Failed(
                "The prepared request is too large",
                errorCode = "INPUT_CAPACITY_EXCEEDED",
                failureDetails = buildJsonObject {
                    put("attempt_dispatch_state", "NOT_DISPATCHED")
                    put("dispatched", false)
                    put("remote_acceptance", "NO")
                    put("failure_origin", "APPLICATION")
                    put("request_replay_allowed", false)
                    put("retryable", false)
                    put("prompt_tokens", 8000)
                    put("safety_tokens", 2000)
                    put("capacity_tokens", 8192)
                    if (veto) put("logical_continuation_allowed", false)
                }
            )
            val owner = GitHubOutputContinuationSession(session()) { _, _, _ -> error("No request replay") }
            val first = owner.executionStage(session(admission)).streamRound(listOf(read), listOf(receipt)).toList()
            assertEquals(admission, first.last())
            val fresh = owner.executionStage(session(ProviderEvent.TextDelta("Smaller assessment"), ProviderEvent.Completed))
            val events = fresh.streamRound(emptyList(), listOf(receipt)).toList()
            if (veto) {
                assertEquals("BLOCKED", (events.single() as ProviderEvent.Failed).taskOutcome)
            } else {
                assertEquals(ProviderEvent.Completed, events.last())
                assertEquals("Smaller assessment", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            }
            assertEquals(0, owner.continuationAttemptsUsed())
        }
    }

    @Test fun executionReplanCannotDispatchUnfinishedCallsOrResetTheContinuationCounter() = runTest {
        val limit = ProviderEvent.Failed("Length boundary", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        for (buffered in listOf(false, true)) {
            val owner = GitHubOutputContinuationSession(session(), maxContinuations = 1, initialContinuationAttempts = 1) { _, _, _ ->
                error("No new allowance")
            }
            val reader = if (buffered) session(call, limit) else session(ProviderEvent.TextDelta("Retained finding."), limit)
            val events = owner.executionStage(reader).streamRound(listOf(read), emptyList()).toList()
            assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta || it is ProviderEvent.Completed })
            assertEquals(if (buffered) "OUTPUT_LIMIT" else "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", (events.last() as ProviderEvent.Failed).errorCode)
            assertEquals(1, owner.continuationAttemptsUsed())
        }
    }
}
