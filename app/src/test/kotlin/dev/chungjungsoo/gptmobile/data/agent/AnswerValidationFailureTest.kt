package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerValidationFailureTest {
    private val request = "What is 6 + 6? Reply with only the integer."
    private val original = "11"

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    @Test fun rejectedRewriteReportsTheRetainedAnswersOwnDefect() = runBlocking {
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ ->
            session(ProviderEvent.TextDelta("private incomplete response"), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals(JsonPrimitive("INCORRECT_ARITHMETIC_VALUE"), failure.failureDetails?.get("reason_code"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("answer_rewrite_attempted"))
        assertFalse(failure.message.contains("EXPECTED_NUMBER_WITHOUT_UNITS"))
        assertFalse(failure.failureDetails.toString().contains("private incomplete response"))
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun outputLimitAliasesRequireOneCompleteReplacement() = runBlocking {
        for (reason in listOf("OUTPUT_LIMIT", "max_output_tokens", "Length", "MAX_TOKENS")) {
            var calls = 0
            val events = AnswerValidationSession(
                session(ProviderEvent.TextDelta("Partial"), ProviderEvent.Usage(finishReason = reason), ProviderEvent.Completed),
                "Explain the experiment"
            ) { _, defects, _ ->
                calls++
                assertTrue("OUTPUT_TRUNCATED" in defects)
                session(ProviderEvent.TextDelta("The experiment was inconclusive."), ProviderEvent.Completed)
            }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, calls)
            assertEquals("The experiment was inconclusive.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test fun failedPrivateRewritePreservesOriginalDraftAndFailureIdentity() = runBlocking {
        val failure = ProviderEvent.Failed("Unavailable", errorCode = "PROVIDER_UNAVAILABLE", invocationId = "rewrite-request")
        val saved = mutableListOf<Pair<String, Boolean>>()
        var replacements = 0
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            replaceDraft = { _, _ ->
                replacements++
                true
            }
        ) { _, _, _ -> session(ProviderEvent.TextDelta("1"), failure) }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(0, replacements)
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(original to false, saved.last())
        assertSame(failure, events.last())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun oversizedAnswerRetainsBoundedDraftAndTypedFailure() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta("123"), ProviderEvent.TextDelta("456"), ProviderEvent.Completed),
            request,
            maximumCharacters = 5,
            save = { text, complete -> saved += text to complete }
        ) { _, _, _ -> error("Capacity failure must not rewrite") }.streamRound(emptyList(), emptyList()).toList()
        assertEquals("123" to false, saved.last())
        assertEquals("123", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals("ANSWER_VALIDATION_CAPACITY", (events.last() as ProviderEvent.Failed).errorCode)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun interruptedPrivateRewriteWithoutTerminalPreservesOriginalDraft() = runBlocking {
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ ->
            session(ProviderEvent.TextDelta("1"))
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("ANSWER_REQUEST_UNSATISFIED", failure.errorCode)
        assertEquals(JsonPrimitive("answer_review"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
    }

    @Test fun synchronousRewriteStreamFailurePreservesOriginalDraftWithoutPrivateExceptionText() = runBlocking {
        val broken = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> =
                throw java.io.IOException("private upstream payload")
        }
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ -> broken }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("UNKNOWN"), failure.failureDetails?.get("failure_origin"))
        assertEquals(null, failure.invocationId)
        assertFalse(requireNotNull(failure.failureDetails).containsKey("dispatched"))
        assertFalse(failure.message.contains("private upstream payload"))
    }

    @Test fun thrownStreamFailureRetainsKnownInvocationAndPartialAnswer() = runBlocking {
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("A retained partial answer.", OutputLineage(invocationId = "original-request")))
                throw java.io.IOException("private transport detail")
            }
        }
        val events = AnswerValidationSession(provider, "Explain the result") { _, _, _ -> error("Provider failure cannot request a rewrite") }
            .streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals("original-request", failure.invocationId)
        assertEquals("A retained partial answer.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun partialEofKeepsTheDraftAndInvocationWithoutReplayingOrRewriting() = runBlocking {
        var invocations = 0
        val saved = mutableListOf<Pair<String, Boolean>>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                invocations++
                emit(ProviderEvent.TextDelta("Partial text", OutputLineage(invocationId = "original")))
                throw java.io.EOFException("private transport detail")
            }
        }
        val events = AnswerValidationSession(provider, "Explain the result", save = { draft, verified -> saved += draft to verified }) { _, _, _ ->
            error("An interrupted stream cannot request a new writer")
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, invocations)
        assertEquals(listOf("Partial text" to false), saved)
        assertEquals("Partial text", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("INCOMPLETE_PROVIDER_STREAM", failure.errorCode)
        assertEquals("original", failure.invocationId)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
        assertFalse(failure.toString().contains("private transport"))
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun rejectedBatchReachesTheBoundedRunnerOnlyForAnUntouchedPrimaryAttempt() = runBlocking {
        val batch = ToolBatchOversizeException("COMPLETE_CALL_COUNT", 9, 8, 9)
        val tool = AgentToolDefinition("lookup", "Read a source", JsonObject(emptyMap()))
        fun broken(partial: Boolean) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                if (partial) emit(ProviderEvent.TextDelta("A partial answer"))
                throw batch
            }
        }
        val untouched = AnswerValidationSession(broken(false), "Explain the result") { _, _, _ -> error("Do not rewrite") }
        assertSame(batch, runCatching { untouched.streamRound(listOf(tool), emptyList()).toList() }.exceptionOrNull())
        val interrupted = AnswerValidationSession(broken(true), "Explain the result") { _, _, _ -> error("Do not rewrite") }
            .streamRound(listOf(tool), emptyList()).toList()
        assertEquals("A partial answer", interrupted.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(JsonPrimitive(false), (interrupted.last() as ProviderEvent.Failed).failureDetails?.get("request_replay_allowed"))
        val rewritten = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ ->
            broken(false)
        }.streamRound(listOf(tool), emptyList()).toList()
        assertEquals(original, rewritten.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals("PROVIDER_INVOCATION_FAILED", (rewritten.last() as ProviderEvent.Failed).errorCode)
    }

    @Test fun laterStreamExceptionCannotReplaceAnObservedTypedFailure() = runBlocking {
        val failure = ProviderEvent.Failed("Unavailable", errorCode = "PROVIDER_UNAVAILABLE", invocationId = "original-request")
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta(original))
                emit(failure)
                throw java.io.IOException("private trailing transport detail")
            }
        }
        val events = AnswerValidationSession(provider, request) { _, _, _ -> error("Provider failure cannot request a rewrite") }
            .streamRound(emptyList(), emptyList()).toList()
        assertSame(failure, events.last())
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun rejectedFinalAnswerRetainsTypedStageAndOriginalInvocation() = runBlocking {
        for (bufferInitial in listOf(false, true)) {
            val saved = mutableListOf<Pair<String, Boolean>>()
            var replacements = 0
            val events = AnswerValidationSession(
                session(ProviderEvent.TextDelta(original), ProviderEvent.Completed),
                request,
                save = { text, complete -> saved += text to complete },
                replaceDraft = { _, _ ->
                    replacements++
                    true
                },
                bufferInitialDraft = bufferInitial
            ) { _, _, _ ->
                session(ProviderEvent.TextDelta("10", OutputLineage(invocationId = "rewrite-request")), ProviderEvent.Completed)
            }.streamRound(emptyList(), emptyList()).toList()
            val failure = events.last() as ProviderEvent.Failed
            assertEquals("ANSWER_REQUEST_UNSATISFIED", failure.errorCode)
            assertEquals("rewrite-request", failure.invocationId)
            assertEquals(JsonPrimitive("APPLICATION"), failure.failureDetails?.get("failure_origin"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(original to false, saved.last())
            assertEquals(0, replacements)
            assertFalse(events.contains(ProviderEvent.Completed))
        }
    }

    @Test fun validCompletedRewriteReplacesOriginalExactlyOnce() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        val replacements = mutableListOf<String>()
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            replaceDraft = { _, text ->
                replacements += text
                true
            }
        ) { _, _, _ -> session(ProviderEvent.TextDelta("12"), ProviderEvent.Completed) }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("12"), replacements)
        assertEquals("12" to true, saved.last())
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(events.none { it is ProviderEvent.Failed })
    }

    @Test fun rewritePreparationFailurePreservesOriginalAndDoesNotExposeExceptionText() = runBlocking {
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ ->
            throw IllegalStateException("private saved request")
        }.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("ANSWER_REWRITE_UNAVAILABLE", failure.errorCode)
        assertFalse(failure.message.contains("private saved request"))
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun privateRewriteCannotDispatchOrPublishRequestedTools() = runBlocking {
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(original), ProviderEvent.Completed), request) { _, _, _ ->
            session(ProviderEvent.TextDelta("1"), ProviderEvent.ToolCall("unexpected", "write", JsonObject(emptyMap())), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.ToolResult })
        assertEquals("ANSWER_REWRITE_REQUESTED_TOOLS", (events.last() as ProviderEvent.Failed).errorCode)
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun cancellingPrivateRewriteSavesOriginalWithoutPromotingUnfinishedReplacement() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = mutableListOf<ProviderEvent>()
        var replacements = 0
        val cancelled = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("1"))
                throw kotlinx.coroutines.CancellationException("user stopped")
            }
        }
        val validation = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            replaceDraft = { _, _ ->
                replacements++
                true
            }
        ) { _, _, _ -> cancelled }
        try {
            validation.streamRound(emptyList(), emptyList()).toList(events)
            org.junit.Assert.fail("Cancellation must propagate")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(original to false, saved.last())
            assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(0, replacements)
        }
    }
}
