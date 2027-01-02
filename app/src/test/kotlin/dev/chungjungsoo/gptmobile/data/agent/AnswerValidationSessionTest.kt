package dev.chungjungsoo.gptmobile.data.agent

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerValidationSessionTest {
    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    /** A question back used to cost a second request and then end as an error. */
    @Test fun aQuestionBeforeARequestedPreviewIsACompleteReply() = runBlocking {
        fun events(reply: String): Pair<List<ProviderEvent>, Int> = runBlocking {
            var rewrites = 0
            val validator = AnswerValidationSession(
                session(ProviderEvent.TextDelta(reply), ProviderEvent.Completed),
                "Help design a new dashboard.",
                richPreviewRequested = true
            ) { _, failures, _ ->
                rewrites++
                assertTrue("RETURN_ONE_CLOSED_HTML_PREVIEW" in failures)
                session(ProviderEvent.TextDelta("Still no preview."), ProviderEvent.Completed)
            }
            validator.streamRound(emptyList(), emptyList()).toList() to rewrites
        }
        for (question in listOf("Which scope?", "Which data should the dashboard show?\n- Sales\n- Support tickets")) {
            val (seen, rewrites) = events(question)
            assertEquals(question, 0, rewrites)
            assertEquals(question, ProviderEvent.Completed, seen.last())
        }
        // Describing the dashboard is still not a preview.
        val (seen, rewrites) = events("The dashboard has three cards and a chart.")
        assertEquals(1, rewrites)
        assertTrue(seen.last() is ProviderEvent.Failed)
    }

    @Test fun localTimelineRepairIsDurableAndSkipsTheWriter() = runBlocking {
        val rows = (1..38).joinToString(",") { """["$it","Milestone $it"]""" }
        val draft = """An introduction to the mission and its history.
```gptmobile-visual
{"version":1,"type":"timeline","title":"Milestones","columns":["Date","Event"],"rows":[$rows]}
```
A conclusion."""
        var saved = ""
        var visible = draft
        val validator = AnswerValidationSession(
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed),
            "History of the mission",
            save = { text, satisfied -> if (satisfied) saved = text },
            replaceDraft = { digest, text ->
                assertEquals(dev.chungjungsoo.gptmobile.data.research.researchHash(visible), digest)
                visible = text
                true
            }
        ) { _, _, _ -> error("unexpected paid rewrite") }
        assertEquals(ProviderEvent.Completed, validator.streamRound(emptyList(), emptyList()).toList().last())
        assertEquals(saved, visible)
        assertEquals(4, dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.visualRanges(visible).size)
        val copied = dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.markdown(saved)
        assertTrue(copied.contains("Milestone 38") && copied.contains("A conclusion."))
    }

    @Test fun locallyRepairableVisualDoesNotOverrideAnUnrelatedAnswer() = runBlocking {
        val rows = (1..38).joinToString(",") { """["$it","Milestone $it"]""" }
        val draft = """An introduction.
```gptmobile-visual
{"version":1,"type":"timeline","title":"Milestones","columns":["Date","Event"],"rows":[$rows]}
```
A conclusion."""
        val request = "History of the mission"
        val fixed = requireNotNull(dev.chungjungsoo.gptmobile.data.model.TimelinePanels.repair(request, draft))
        assertTrue("TASK_SUBJECT_MISMATCH" in AnswerCompletionChecks.failures(request, fixed.text))
        var satisfied = false
        var calls = 0
        val validator = AnswerValidationSession(
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed),
            request,
            save = { _, passed -> satisfied = satisfied || passed }
        ) { candidate, failures, _ ->
            calls++
            assertEquals(draft, candidate)
            assertTrue("TASK_SUBJECT_MISMATCH" in failures)
            session(ProviderEvent.Failed("Writer unavailable"))
        }
        val events = validator.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        assertFalse(satisfied)
        assertTrue(events.last() is ProviderEvent.Failed)
        assertEquals(draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
    }

    @Test fun explicitVisualCorrectionOnlyAcceptsOneCompleteBlock() = runBlocking {
        val invalid = "```gptmobile-visual\n{}\n```"
        val valid = "```gptmobile-visual\n" + """{"version":1,"type":"timeline","title":"Dates","columns":["Date","Event"],"rows":[["1","Start"],["2","Finish"]]}""" + "\n```"
        val draft = "Original introduction.\n$invalid\nPreserved conclusion."
        for (replacement in listOf(valid, "Other content.\n$valid", invalid)) {
            val validator = AnswerValidationSession(session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed), "Give a timeline") { candidate, _, _ ->
                assertEquals(invalid, candidate.trim())
                session(ProviderEvent.TextDelta(replacement), ProviderEvent.Completed)
            }
            val events = validator.streamRound(emptyList(), emptyList()).toList()
            assertEquals(if (replacement == valid) draft.replace(invalid, valid) else draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(replacement == valid, events.last() == ProviderEvent.Completed)
        }
    }

    @Test fun bufferedToolRoundsDoNotReplaceAPrivateDraftFromAnEarlierRound() = runBlocking {
        var round = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                round++
                if (round == 1) {
                    emit(ProviderEvent.TextDelta("I will inspect the source."))
                    emit(ProviderEvent.ToolCall("read", "github_read", kotlinx.serialization.json.JsonObject(emptyMap())))
                } else {
                    emit(ProviderEvent.TextDelta("The source confirms the cause."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val validation = AnswerValidationSession(provider, "Explain the cause") { _, _, _ -> error("No rewrite needed") }
        val first = validation.streamRound(emptyList(), emptyList()).toList()
        val second = validation.streamRound(emptyList(), emptyList()).toList()
        assertTrue(first.any { it is ProviderEvent.ToolCall })
        assertEquals("The source confirms the cause.", second.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, second.last())
    }

    @Test fun thrownProviderFailureRetainsBufferedOutputWithoutRewriting() = runBlocking {
        val saved = mutableListOf<Pair<String, Boolean>>()
        var rewrites = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("A retained partial answer."))
                throw java.io.IOException("connection interrupted")
            }
        }
        val events = AnswerValidationSession(provider, "Explain the result", save = { text, complete -> saved += text to complete }) { _, _, _ ->
            rewrites++
            session()
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("A retained partial answer." to false), saved)
        assertEquals("A retained partial answer.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertEquals(0, rewrites)
    }

    @Test fun wrappedStorageFailureKeepsItsLocalOperationAtTheStreamBoundary() = runBlocking {
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                throw IllegalStateException(
                    "private wrapper",
                    dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure(
                        java.io.IOException("private database path"),
                        "read_recovery_run"
                    )
                )
            }
        }
        val validation = AnswerValidationSession(provider, "Explain") { _, _, _ -> error("No rewrite") }
        val failure = validation.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("LOCAL_STORAGE_FAILURE", failure.errorCode)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("read_recovery_run"), failure.failureDetails?.get("storage_operation"))
        assertFalse(failure.failureDetails.toString().contains("private"))
    }

    @Test fun replacementChecksTheExactVisibleDraftAcrossProgressAndWhitespaceChunks() = runBlocking {
        val provider = object : AgentProviderSession {
            var index = 0
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                if (index++ == 0) {
                    for (chunk in listOf("<progress_", "update>Checking sources.</progress_update>", "An", " ", "answer.")) {
                        emit(ProviderEvent.TextDelta(chunk))
                    }
                } else {
                    emit(ProviderEvent.TextDelta("The revised answer."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val expected = dev.chungjungsoo.gptmobile.data.research.researchHash("An answer.")
        val replacements = mutableListOf<String>()
        val validation = AnswerValidationSession(
            provider,
            "Explain",
            bufferInitialDraft = true,
            replaceDraft = { digest, text ->
                assertEquals(expected, digest)
                replacements += text
                true
            }
        ) { _, _, _ -> error("No rewrite") }
        repeat(2) { assertEquals(ProviderEvent.Completed, validation.streamRound(emptyList(), emptyList()).toList().last()) }
        assertEquals(listOf("The revised answer."), replacements)
    }

    @Test fun rejectedOwnerDuringPartialDeliveryPreservesThePublishedDraft() = runBlocking {
        var round = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                if (round++ == 0) {
                    emit(ProviderEvent.TextDelta("Original answer."))
                    emit(ProviderEvent.Completed)
                } else {
                    emit(ProviderEvent.TextDelta("Interrupted replacement."))
                    emit(ProviderEvent.Failed("Connection lost", errorCode = "CONNECTION_ABORTED"))
                }
            }
        }
        val saved = mutableListOf<Pair<String, Boolean>>()
        val validation = AnswerValidationSession(provider, "Explain", save = { text, complete -> saved += text to complete }, replaceDraft = { _, _ -> false }, bufferInitialDraft = true) { _, _, _ -> error("No rewrite") }
        assertEquals(ProviderEvent.Completed, validation.streamRound(emptyList(), emptyList()).toList().last())
        val events = validation.streamRound(emptyList(), emptyList()).toList()
        assertEquals("ANSWER_REVISION_OWNER_CHANGED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertEquals("Original answer." to false, saved.last())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun cancellationSavesDraftAndPropagatesWithoutFailureOrRewrite() = runBlocking {
        var saved = ""
        var rewrites = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("Before Stop"))
                throw CancellationException("user stopped")
            }
        }
        val validation = AnswerValidationSession(provider, "Explain", save = { text, complete ->
            saved = text
            assertFalse(complete)
        }) { _, _, _ ->
            rewrites++
            session()
        }
        try {
            validation.streamRound(emptyList(), emptyList()).toList()
            org.junit.Assert.fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals("Before Stop", saved)
            assertEquals(0, rewrites)
        }
    }

    @Test fun downstreamFailureIsNotConvertedIntoAProviderFailure() = runBlocking {
        val failure = java.io.IOException("consumer closed")
        val validation = AnswerValidationSession(session(ProviderEvent.TextDelta("Hello")), "Hello", replaceDraft = { _, _ -> true }) { _, _, _ -> error("No rewrite") }
        try {
            validation.streamRound(emptyList(), emptyList()).collect { throw failure }
            org.junit.Assert.fail("Consumer failure must propagate")
        } catch (actual: java.io.IOException) {
            org.junit.Assert.assertSame(failure, actual)
        }
    }

    @Test fun visualHandoffRechecksTheSameOwnerOnlyOnceAndNeverReplaysTheWriter() = runBlocking {
        val bad = "```gptmobile-visual\n{}\n```"
        val valid = "```gptmobile-visual\n" + """{"version":2,"type":"bar","title":"Scores","columns":["Item","Score"],"rows":[["A","2"],["B","1"]]}""" + "\n```"
        val draft = "The two scores follow.\n\n$bad\n\nThe first score is higher."
        val expected = draft.replace(bad, valid)
        val plan = requireNotNull(AnswerBlockRepair.plan(draft, listOf("INVALID_OR_INCOMPLETE_VISUAL")))
        assertTrue(plan.permitsRetry(draft, expected))
        assertFalse(plan.permitsRetry(draft + " Edit", expected))
        assertFalse(plan.permitsRetry(draft, expected.replace("higher", "lower")))
        assertFalse(plan.permitsRetry(draft, draft))
        for (ownerRemains in listOf(true, false)) {
            var checks = 0
            var rewrites = 0
            val result = AnswerValidationSession(
                session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed),
                "Show a chart of scores",
                replaceDraft = { digest, replacement ->
                    assertEquals(dev.chungjungsoo.gptmobile.data.research.researchHash(draft), digest)
                    assertEquals(expected, replacement)
                    ++checks == 2 && ownerRemains
                }
            ) { _, _, _ ->
                rewrites++
                session(ProviderEvent.TextDelta(valid), ProviderEvent.Completed)
            }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, rewrites)
            assertEquals(2, checks)
            assertEquals(ownerRemains, result.last() == ProviderEvent.Completed)
            if (!ownerRemains) assertEquals("ANSWER_REVISION_OWNER_CHANGED", (result.last() as ProviderEvent.Failed).errorCode)
        }
    }

    @Test fun oversizedAnswerIsReplacedOnceAndNeverAppended() = runBlocking {
        val draft = (1..150).joinToString(" ") { "item$it" } + "."
        val corrected = (1..100).joinToString(" ") { "point$it" } + "."
        var rewrites = 0
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed), "Write 100 words.") { original, failures, _ ->
            assertEquals(draft, original)
            assertTrue(failures.any { it.startsWith("WORD_TARGET_EXCEEDED") })
            rewrites++
            session(ProviderEvent.TextDelta(corrected), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, rewrites)
        assertEquals(corrected, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.last() == ProviderEvent.Completed)
    }

    @Test fun streamingDraftUsesFencedFullReplacementBeforeCompletion() = runBlocking {
        val draft = (1..150).joinToString(" ") { "item$it" } + "."
        val corrected = (1..100).joinToString(" ") { "point$it" } + "."
        var replaced = ""
        val events = AnswerValidationSession(
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed),
            "Write 100 words.",
            replaceDraft = { digest, text ->
                assertEquals(dev.chungjungsoo.gptmobile.data.research.researchHash(draft), digest)
                replaced = text
                true
            }
        ) { _, _, _ -> session(ProviderEvent.TextDelta(corrected), ProviderEvent.Completed) }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(corrected, replaced)
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun wrongSubjectCannotCompleteEvenAfterRewrite() = runBlocking {
        val wrong = "Portugal became a republic in 1910. Portugal joined the European Communities in 1986."
        val events = AnswerValidationSession(session(ProviderEvent.TextDelta(wrong), ProviderEvent.Completed), "History of Germany") { _, _, _ ->
            session(ProviderEvent.TextDelta(wrong), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertFalse(events.contains(ProviderEvent.Completed))
        assertTrue(events.last() is ProviderEvent.Failed)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isNotEmpty())
    }

    @Test fun queueFailuresNeverTriggerARewriteOrGenericContinuation() = runBlocking {
        var rewrites = 0
        val message = "QUEUE_STREAM_DISCONNECTED: stream ended before completion"
        val events = AnswerValidationSession(session(ProviderEvent.Failed(message)), "Write an essay") { _, _, _ ->
            rewrites++
            session()
        }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(0, rewrites)
        assertFalse(isRecoverableStreamFailure(message))
        assertTrue(events.last() is ProviderEvent.Failed)
    }

    @Test fun checksDetectBothLengthDirectionsRepetitionAndUnfinishedProse() {
        assertTrue(AnswerCompletionChecks.failures("Write 500 words", "brief").any { it.startsWith("WORD_TARGET_UNDERSHOT") })
        assertTrue(AnswerCompletionChecks.failures("Write at most 10 words", (1..30).joinToString(" ") { "word$it" }).any { it.startsWith("WORD_LIMIT_EXCEEDED") })
        assertTrue(AnswerCompletionChecks.failures("Write an essay", "This sentence repeats without adding any useful information. ".repeat(10)).contains("SUBSTANTIAL_REPETITION"))
        assertTrue(AnswerCompletionChecks.failures("Write an essay", (1..50).joinToString(" ") { "word$it" }).contains("UNFINISHED_PROSE"))
        assertTrue(AnswerCompletionChecks.failures("Write a poem", "Blue\nThe strange quiet\nGreen").isEmpty())
    }

    @Test fun deviceDateUsesTimezoneAndComputesWeekdayWithoutSearch() {
        val instant = Instant.parse("2026-10-23T01:00:00Z")
        assertEquals("Today is Thursday, October 22, 2026 (America/Toronto), according to your device clock.", DeviceDateAnswer.answer("what's today?", instant, ZoneId.of("America/Toronto")))
        assertTrue(DeviceDateAnswer.answer("today's date", instant, ZoneId.of("UTC"))!!.contains("Friday, October 23"))
        assertNull(DeviceDateAnswer.answer("What's today and what are the headlines?", instant, ZoneId.of("UTC")))
    }
}
