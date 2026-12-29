package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the review owner and the publication owner together, as a chat turn does. */
class ReviewedAnswerRevisionTest {
    private val task = "Research the published findings and explain the sources"
    private val draft = "The report was published in 2019."
    private val corrected = "The report was published in 2020."

    private inner class Turn(
        effort: IntelligenceEffort = IntelligenceEffort.BALANCED,
        private val verdict: String = "CONSISTENT",
        private val evidence: String = "Page excerpt: the report",
        private val gaps: List<String> = emptyList(),
        private val request: String = task,
        private val acceptReplacement: Boolean = true
    ) {
        val policy = IntelligenceExecutionPolicy.accept(request, effort, IntelligenceExecutionOwner.ORDINARY, "route", 32, 1_024, 4, 1_000L)
        val trace = mutableListOf<String>()
        val replacements = mutableListOf<Pair<String, String>>()
        val saved = mutableListOf<Pair<String, Boolean>>()
        var visible = ""
        private var checkpoint: JsonObject? = null

        private fun reply(text: String) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta(text))
                emit(ProviderEvent.Completed)
            }
        }

        private fun helper(role: String, instruction: String): AgentProviderSession {
            trace += role
            return when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> reply("""{"steps":[{"goal":"Read the report","check":"Match its date"}]}""")
                IntelligenceWorkflowSession.REVIEW_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted review packet:\n")).jsonObject
                    val outcome = if (packet.getValue("candidate").jsonPrimitive.content == corrected) "CONSISTENT" else verdict
                    reply(
                        buildJsonObject {
                            put("candidateDigest", packet.getValue("candidateDigest"))
                            put("evidenceDigest", packet.getValue("evidenceDigest"))
                            put("verdict", outcome)
                            put("reason", "Checked the date.")
                            put("issues", JsonArray(if (outcome == "CONSISTENT") emptyList() else listOf(JsonPrimitive("The year is wrong."))))
                        }.toString()
                    )
                }
                else -> reply(corrected)
            }
        }

        private val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                draft.chunked(9).forEach { emit(ProviderEvent.TextDelta(it)) }
                emit(ProviderEvent.Completed)
            }
        }

        suspend fun run(): List<ProviderEvent> {
            val revision = ReviewedAnswerRevision()
            val workflow = IntelligenceWorkflowSession(
                primary, policy, request,
                open = { role, instruction, _, _ -> helper(role, instruction) },
                continueWith = { primary },
                load = { checkpoint },
                save = { checkpoint = it },
                admit = { _, _, _ -> true },
                evidence = { evidence },
                clock = { 1_000L },
                evidenceGaps = { gaps },
                revision = revision
            )
            val delivery = AnswerValidationSession(
                workflow,
                request,
                save = { text, complete -> saved += text to complete },
                replaceDraft = { digest, text ->
                    replacements += digest to text
                    (acceptReplacement && digest == researchHash(visible)).also { if (it) visible = text }
                },
                reviewedRevision = revision
            ) { _, _, _ -> error("No rewrite should run") }
            val events = mutableListOf<ProviderEvent>()
            delivery.streamRound(emptyList(), emptyList()).collect { event ->
                if (event is ProviderEvent.TextDelta) {
                    if (visible.isEmpty()) trace += "first-text"
                    visible += event.text
                }
                events += event
            }
            return events
        }

        fun textBeforeReview() = trace.indexOf("first-text") in 0 until trace.indexOf(IntelligenceWorkflowSession.REVIEW_ROLE)
    }

    @Test fun supportedDraftIsVisibleBeforeItsCheckAtEveryReviewedLevel() = runBlocking {
        for (effort in listOf(IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val turn = Turn(effort)
            val events = turn.run()
            assertTrue(effort.name, turn.textBeforeReview())
            assertEquals(draft, turn.visible)
            assertTrue(turn.replacements.isEmpty())
            assertEquals(ProviderEvent.Completed, events.last())
            assertEquals(draft to true, turn.saved.last())
        }
    }

    @Test fun correctionReplacesTheVisibleDraftInsteadOfAppending() = runBlocking {
        val turn = Turn(verdict = "REVISE")
        val events = turn.run()
        assertTrue(turn.textBeforeReview())
        assertEquals(listOf(researchHash(draft) to corrected), turn.replacements)
        assertEquals(corrected, turn.visible)
        assertEquals(corrected to true, turn.saved.last())
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "corrected" in it.message })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun unsupportedDraftsStayPrivateUntilTheCheckEnds() = runBlocking {
        for (turn in listOf(Turn(evidence = ""), Turn(gaps = listOf("PAGE_EVIDENCE_MISSING")))) {
            turn.run()
            assertFalse(turn.textBeforeReview())
            assertEquals(draft, turn.visible)
        }
    }

    @Test fun rejectedReplacementKeepsTheDraftWithoutClaimingCompletion() = runBlocking {
        val turn = Turn(verdict = "REVISE", acceptReplacement = false)
        val events = turn.run()
        assertEquals(draft, turn.visible)
        assertEquals("ANSWER_REVISION_OWNER_CHANGED", (events.last() as ProviderEvent.Failed).errorCode)
        assertFalse(turn.saved.any { it.second })
    }

    @Test fun reviewedRevisionChecksTheRawCandidateAndReplacesOnlyTheVisibleAnswer() = runBlocking {
        val raw = "<progress_update>Checking</progress_update>$draft"
        val revision = ReviewedAnswerRevision().apply { offer(raw, corrected, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()) }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                raw.chunked(1).forEach { emit(ProviderEvent.TextDelta(it)) }
                emit(ProviderEvent.Completed)
            }
        }
        val replacements = mutableListOf<Pair<String, String>>()
        val events = AnswerValidationSession(provider, task, replaceDraft = { digest, text ->
            replacements += digest to text
            true
        }, reviewedRevision = revision) { _, _, _ ->
            error("No rewrite should run")
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(researchHash(draft) to corrected), replacements)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun mismatchedRevisionIsDisclosedAndNeverPublished() = runBlocking {
        val revision = ReviewedAnswerRevision().apply { offer("another draft", corrected, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()) }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta(draft))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AnswerValidationSession(provider, task, replaceDraft = { _, _ -> error("Must not replace") }, reviewedRevision = revision) { _, _, _ ->
            error("No rewrite should run")
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "could not be applied" in it.message })
    }

    @Test fun constrainedHealthAndSpokenAnswersKeepOneCheckedPublication() {
        assertTrue(ReviewedAnswerRevision.eligible(task, spoken = false))
        assertFalse(ReviewedAnswerRevision.eligible(task, spoken = true))
        assertFalse(ReviewedAnswerRevision.eligible("Return only JSON with the published findings", spoken = false))
        assertFalse(ReviewedAnswerRevision.eligible("What are the risks of this medication?", spoken = false))
    }
}
