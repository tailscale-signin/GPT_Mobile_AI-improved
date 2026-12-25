package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerValidationStructuredTest {
    private val footer = "Return only a raw JSON object. Use exactly the named fields, JSON numbers for whole numbers, JSON booleans for true/false, and strings for all other answers."
    private val request = "computed: What is 7 + 9? Return only the integer.\njudgment: Which painting is most beautiful?\n$footer"
    private val original = "{\"computed\":19,\"judgment\":\"Blue landscape\"}"
    private val corrected = "{\"computed\":16,\"judgment\":\"Blue landscape\"}"
    private val model = OutputLineage(OutputOrigin.MODEL_TEXT, "primary-invocation", "selected-model")
    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }
    private fun internalSession(vararg events: ProviderEvent) = object : AgentProviderSession {
        override val handlesToolsInternally = true
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }
    private fun toolCall(id: String) = ProviderEvent.ToolCall(id, "read_source", JsonObject(emptyMap()))
    private fun toolResult(call: ProviderEvent.ToolCall) = ProviderEvent.ToolResult(call, AgentToolResult(call.callId, ToolResultContent.Text("Retained source evidence."), isError = false))
    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test fun internalToolFinalStructuredAnswerIsValidatedAndPublishedOnce() = runBlocking {
        val call = toolCall("internal-read")
        val result = toolResult(call)
        val saved = mutableListOf<Pair<String, Boolean>>()
        val receipts = mutableListOf<JsonObject>()
        val events = AnswerValidationSession(
            internalSession(call, result, ProviderEvent.TextDelta(original, model), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            observeStructured = { receipts += it }
        ) { _, _, _ -> error("Internal tool completion must not open another provider request") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(call, result), events.take(2))
        val answer = events.filterIsInstance<ProviderEvent.TextDelta>().single()
        assertEquals(json(corrected), json(answer.text))
        assertEquals(OutputOrigin.APPLICATION_REPORT, answer.lineage.origin)
        assertEquals(listOf(answer.text to true), saved)
        assertEquals(JsonPrimitive(true), receipts.single()["correctionPrepared"])
        assertEquals(1, events.count { it == ProviderEvent.Completed })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun internalToolInterimStructuredTextCannotPolluteTheFinalAnswer() = runBlocking {
        val first = toolCall("first-read")
        val second = toolCall("second-read")
        val stale = original.replace("Blue landscape", "Stale draft")
        val saved = mutableListOf<Pair<String, Boolean>>()
        var replacements = 0
        val events = AnswerValidationSession(
            internalSession(
                ProviderEvent.TextDelta(stale, model),
                first,
                toolResult(first),
                ProviderEvent.TextDelta("{\"computed\":", model),
                second,
                toolResult(second),
                ProviderEvent.TextDelta(original.take(18), model),
                ProviderEvent.TextDelta(original.drop(18), model),
                ProviderEvent.Completed
            ),
            request,
            save = { text, complete -> saved += text to complete },
            replaceDraft = { _, _ ->
                replacements++
                true
            }
        ) { _, _, _ -> error("Interim tool text must not cause a rewrite") }.streamRound(emptyList(), emptyList()).toList()
        val answer = events.filterIsInstance<ProviderEvent.TextDelta>().single()
        assertEquals(json(corrected), json(answer.text))
        assertEquals(listOf(answer.text to true), saved)
        assertEquals(0, replacements)
        assertEquals(listOf(first, second), events.filterIsInstance<ProviderEvent.ToolCall>())
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun externalStructuredToolRoundStaysPrivateUntilTheFinalRound() = runBlocking {
        val call = toolCall("external-read")
        var round = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta(original, model))
                if (round++ == 0) emit(call)
                emit(ProviderEvent.Completed)
            }
        }
        val saved = mutableListOf<Pair<String, Boolean>>()
        val validation = AnswerValidationSession(provider, request, save = { text, complete -> saved += text to complete }) { _, _, _ -> error("No rewrite") }
        val toolRound = validation.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(call, ProviderEvent.Completed), toolRound)
        assertTrue(saved.isEmpty())
        val finalRound = validation.streamRound(emptyList(), emptyList()).toList()
        assertEquals(json(corrected), json(finalRound.filterIsInstance<ProviderEvent.TextDelta>().single().text))
        assertEquals(1, saved.size)
        assertEquals(ProviderEvent.Completed, finalRound.last())
    }

    @Test fun earlierToolUsageCannotMarkACompleteFinalAnswerAsTruncated() = runBlocking {
        val call = toolCall("internal-read")
        for (truncatedFinal in listOf(false, true)) {
            val truncated = ProviderEvent.Usage(finishReason = "length")
            val events = AnswerValidationSession(
                internalSession(
                    truncated,
                    call,
                    toolResult(call),
                    ProviderEvent.TextDelta(corrected, model),
                    if (truncatedFinal) truncated else ProviderEvent.Usage(),
                    ProviderEvent.Completed
                ),
                request
            ) { _, _, _ -> error("No replacement writer in a native tool round") }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(!truncatedFinal, events.contains(ProviderEvent.Completed))
            val failure = events.filterIsInstance<ProviderEvent.Failed>().singleOrNull()
            assertEquals(truncatedFinal, failure != null)
            if (truncatedFinal) assertEquals(JsonPrimitive(true), failure?.failureDetails?.get("partial_output_preserved"))
        }
    }

    @Test fun internalToolRoundWithoutFinalTextCannotPublishAnEarlierStructuredDraft() = runBlocking {
        val call = toolCall("unfinished-read")
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = AnswerValidationSession(
            internalSession(ProviderEvent.TextDelta(original, model), call, toolResult(call), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete }
        ) { _, _, _ -> error("A tool round without final text cannot request another writer") }.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertEquals(listOf("" to false), saved)
        assertFalse(events.contains(ProviderEvent.Completed))
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("ANSWER_REQUEST_UNSATISFIED", failure.errorCode)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("partial_output_preserved"))
    }

    @Test fun incompleteInternalToolJsonStaysPrivateAndCannotRequestARewrite() = runBlocking {
        val call = toolCall("partial-read")
        val partial = "{\"computed\":19,\"judgment\":"
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = AnswerValidationSession(
            internalSession(call, toolResult(call), ProviderEvent.TextDelta(partial, model), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete }
        ) { _, _, _ -> error("A tool round cannot acquire a replacement writer") }.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertEquals(listOf(partial to false), saved)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertEquals("ANSWER_REQUEST_UNSATISFIED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun failedOrIncompleteInternalToolAnswersKeepTheirOriginalPartialEvidence() = runBlocking {
        val call = toolCall("failed-read")
        val result = toolResult(call)
        val failure = ProviderEvent.Failed("connection lost", errorCode = "NETWORK_FAILURE", taskOutcome = "PARTIAL")
        for (terminal in listOf<ProviderEvent?>(failure, null)) {
            val saved = mutableListOf<Pair<String, Boolean>>()
            val receipts = mutableListOf<JsonObject>()
            val events = AnswerValidationSession(
                internalSession(*listOfNotNull(call, result, ProviderEvent.TextDelta(original, model), terminal).toTypedArray()),
                request,
                save = { text, complete -> saved += text to complete },
                observeStructured = { receipts += it }
            ) { _, _, _ -> error("Failed or incomplete native rounds cannot request a writer") }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(listOf(call, result), events.take(2))
            assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(model, events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage)
            assertEquals(listOf(original to false), saved)
            assertEquals(JsonPrimitive(false), receipts.single()["correctionPrepared"])
            assertFalse(events.contains(ProviderEvent.Completed))
            if (terminal != null) assertEquals(failure, events.last())
        }
    }

    @Test fun completeStructuredAnswersAreLocallyCorrectedWithoutAProviderRewrite() = runBlocking {
        var rewrites = 0
        val receipts = mutableListOf<JsonObject>()
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original, model), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            observeStructured = { receipts += it }
        ) { _, _, _ ->
            rewrites++
            error("No provider request is needed")
        }.streamRound(emptyList(), emptyList()).toList()
        val answer = events.filterIsInstance<ProviderEvent.TextDelta>().single()
        assertEquals(json(corrected), json(answer.text))
        assertEquals(OutputOrigin.APPLICATION_REPORT, answer.lineage.origin)
        assertEquals(null, answer.lineage.invocationId)
        assertEquals(listOf(answer.text to true), saved)
        assertEquals(0, rewrites)
        assertEquals(JsonPrimitive(true), receipts.single()["correctionPrepared"])
        assertEquals(JsonPrimitive(false), receipts.single()["allFieldsChecked"])
        assertEquals(JsonPrimitive(0), receipts.single()["providerRequests"])
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().single().let { it.persistent && "remaining fields are unverified" in it.message })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun structuredDraftIsBufferedAndCompletionSavedOnlyAfterPublication() = runBlocking {
        val ordering = mutableListOf<String>()
        var replacements = 0
        val validation = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original, model), ProviderEvent.Completed),
            request,
            save = { _, complete -> ordering += "save:$complete" },
            replaceDraft = { _, _ ->
                replacements++
                true
            }
        ) { _, _, _ -> error("No rewrite") }
        validation.streamRound(emptyList(), emptyList()).collect {
            when (it) {
                is ProviderEvent.TextDelta -> {
                    assertEquals(json(corrected), json(it.text))
                    ordering += "published"
                }
                is ProviderEvent.Notice -> if (it.message.startsWith("Corrected")) ordering += "notice"
                ProviderEvent.Completed -> ordering += "completed"
                else -> Unit
            }
        }
        assertEquals(listOf("published", "save:true", "notice", "completed"), ordering)
        assertEquals(0, replacements)
    }

    @Test fun sourceReceiptFailureRetainsTheOriginalAndCannotClaimCorrectionOrCompletion() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        var rewrites = 0
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original, model), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            observeStructured = { throw java.io.IOException("protected evidence unavailable") }
        ) { _, _, _ ->
            rewrites++
            error("Evidence loss must not dispatch a writer")
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(model, events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage)
        assertEquals(listOf(original to false), saved)
        assertEquals(0, rewrites)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Corrected") })
        assertEquals("STRUCTURED_VERIFICATION_RECEIPT_UNAVAILABLE", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun sourceReceiptCancellationSavesPartialAndPropagates() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        val cancellation = CancellationException("user stopped")
        val validation = AnswerValidationSession(
            session(ProviderEvent.TextDelta(original, model), ProviderEvent.Completed),
            request,
            save = { text, complete -> saved += text to complete },
            observeStructured = { throw cancellation }
        ) { _, _, _ -> error("No rewrite") }
        try {
            validation.streamRound(emptyList(), emptyList()).toList()
            org.junit.Assert.fail("Cancellation must propagate")
        } catch (actual: CancellationException) {
            org.junit.Assert.assertSame(cancellation, actual)
        }
        assertEquals(listOf(original to false), saved)
    }

    @Test fun rejectedRevisionOwnerKeepsThePreviouslyPublishedDraftPartial() = runBlocking {
        var round = 0
        val prior = corrected
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta(if (round++ == 0) prior else original.replace("Blue landscape", "Different painting"), model))
                emit(ProviderEvent.Completed)
            }
        }
        val saved = mutableListOf<Pair<String, Boolean>>()
        val validation = AnswerValidationSession(provider, request, save = { text, complete -> saved += text to complete }, replaceDraft = { _, _ -> false }) { _, _, _ -> error("No rewrite") }
        assertEquals(ProviderEvent.Completed, validation.streamRound(emptyList(), emptyList()).toList().last())
        val rejected = validation.streamRound(emptyList(), emptyList()).toList()
        assertEquals(prior to false, saved.last())
        assertFalse(rejected.contains(ProviderEvent.Completed))
        assertTrue(rejected.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertFalse(rejected.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Corrected") })
        assertEquals("ANSWER_REVISION_OWNER_CHANGED", rejected.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun failedOrIncompleteProviderAnswersCannotBecomeNativeCompletedAnswers() = runBlocking {
        for (terminal in listOf<ProviderEvent?>(ProviderEvent.Failed("connection lost", errorCode = "NETWORK_FAILURE"), null)) {
            val receipts = mutableListOf<JsonObject>()
            val events = AnswerValidationSession(
                session(*listOfNotNull(ProviderEvent.TextDelta(original, model), terminal).toTypedArray()),
                request,
                observeStructured = { receipts += it }
            ) { _, _, _ -> error("Incomplete provider output must not dispatch a writer") }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertFalse(events.contains(ProviderEvent.Completed))
            assertEquals(JsonPrimitive(false), receipts.single()["correctionPrepared"])
            assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Corrected") })
        }
    }

    @Test fun ordinaryProseHasNoStructuredReceiptOrAdditionalWork() = runBlocking {
        var observations = 0
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta("Hello."), ProviderEvent.Completed),
            "Hello",
            observeStructured = { observations++ }
        ) { _, _, _ -> error("No rewrite") }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(0, observations)
        assertEquals("Hello.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun missingFieldsUseTheExistingSingleRewriteAndPreserveNativeChecks() = runBlocking {
        var rewrites = 0
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta("{\"computed\":19}"), ProviderEvent.Completed), request) { draft, failures, _ ->
            assertEquals("{\"computed\":19}", draft)
            assertTrue("STRUCTURED_FIELDS_MISMATCH" in failures)
            rewrites++
            session(ProviderEvent.TextDelta(original, model), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, rewrites)
        assertEquals(json(corrected), json(events.filterIsInstance<ProviderEvent.TextDelta>().single().text))
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun unsupportedFieldFormatFailureCannotCompleteAfterTheBoundedRewrite() = runBlocking {
        val request = "known: What is 7 + 9?\njudgment: Which painting is most beautiful?\nReturn only a JSON object. Use exactly the named fields. Use JSON strings for all values."
        val malformed = "{\"known\":\"19\",\"judgment\":42}"
        var rewrites = 0
        val saved = mutableListOf<Pair<String, Boolean>>()
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(malformed), ProviderEvent.Completed), request, save = { text, complete -> saved += text to complete }) { _, failures, _ ->
            assertTrue(failures.any { it.startsWith("STRUCTURED_FIELD_FORMAT:") })
            rewrites++
            session(ProviderEvent.TextDelta(malformed), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, rewrites)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertTrue(events.last() is ProviderEvent.Failed)
        assertTrue(saved.all { !it.second })
        assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Corrected") })
    }

    @Test fun providerFilteringOrRefusalCannotBecomeALocallyCompletedAnswer() = runBlocking {
        for (finish in listOf("content_filter", "refusal", "safety", "blocked")) {
            val saved = mutableListOf<Pair<String, Boolean>>()
            val events = AnswerValidationSession(
                session(ProviderEvent.TextDelta(original, model), ProviderEvent.Usage(finishReason = finish), ProviderEvent.Completed),
                request,
                save = { text, complete -> saved += text to complete }
            ) { _, _, _ -> error("A provider-limited answer must not dispatch a replacement") }.streamRound(emptyList(), emptyList()).toList()
            assertFalse(events.contains(ProviderEvent.Completed))
            assertEquals(original, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertTrue(saved.all { !it.second })
            assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Corrected") })
            assertEquals("STRUCTURED_PROVIDER_LIMITED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        }
    }
}
