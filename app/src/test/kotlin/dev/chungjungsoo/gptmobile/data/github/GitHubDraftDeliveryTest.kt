package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubDraftDeliveryTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    private val task = "Explain the source"
    private val draft = """
        ## Main finding

        The scroll handler reads the list position on every frame, which can stall a long chat.

        1. **High:** `ChatScroller.kt` keeps a stale index after a message is removed.
        2. **Medium:** The retry timer has no upper bound.

        Start with the stale index, because it can point past the end of the list.
    """.trimIndent()
    private val firstFinding = "The scroll handler reads the list position on every frame, which can stall a long chat."
    private val lastSentence = "Start with the stale index, because it can point past the end of the list."

    private class Store {
        val saved = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("draft-delivery", "o/r", "main", setOf("github_context"), now = { 1000L }, save = { key, value -> saved[key] = value }, load = { saved[it] }, retainedIds = { saved.keys.filter { it.startsWith("ev_") } }, latestVerdict = { saved.entries.singleOrNull { it.key.startsWith("verification_current_") }?.value })
        fun verdictKey() = saved.keys.single { it.startsWith("verification_current_") }
        fun deliveryKey() = saved.keys.single { it.startsWith("draft_delivery_") }
    }

    private suspend fun observed(store: Store) = store.book().also { book ->
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "checks") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("checks", 1) }), false, dispatched = true)
        )
    }

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    private fun answer(text: String) = session(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    private fun text(events: List<ProviderEvent>) = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }

    private suspend fun continued(store: Store): List<ProviderEvent> {
        val book = store.book()
        book.restore()
        return GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Continue must not write the saved answer again")
            },
            book,
            task,
            { 8192 },
            { error("Continue must not repeat an exhausted check") },
            {},
            {},
            now = { 1000L },
            currentRequest = "Continue"
        ).streamRound(emptyList(), emptyList()).toList()
    }

    private fun assertShownOnce(message: String) {
        assertTrue(message, message.contains("## Unverified AI draft"))
        for (sentence in listOf(firstFinding, "keeps a stale index after a message is removed", "The retry timer has no upper bound.", lastSentence)) {
            assertEquals("$sentence\n---\n$message", 1, Regex(Regex.escape(sentence)).findAll(message).count())
        }
        assertTrue("The answer comes before the app's report", message.indexOf(firstFinding) < message.indexOf("## Recorded observations").let { if (it < 0) Int.MAX_VALUE else it })
    }

    @Test fun anUnreadableCheckNeverHidesTheFinishedAnswerAndContinueDoesNotRepeatIt() = runBlocking {
        val store = Store()
        var checks = 0
        val events = GitHubVerifiedSession(answer(draft), observed(store), task, { 8192 }, {
            checks++
            answer("This is not a claim list")
        }, {}, {}, now = { 1000L }).streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, checks)
        assertShownOnce(text(events))
        assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", (events.last() as ProviderEvent.Failed).errorCode)
        assertFalse(ProviderEvent.Completed in events)
        val verdict = store.saved.getValue(store.verdictKey())
        assertEquals(JsonPrimitive(false), verdict["completion_verified"])
        assertEquals(GitHubDraftDelivery.State.SHOWN, GitHubDraftDelivery.state(store.saved.getValue(store.deliveryKey()), draft))
        assertFalse("The delivery record holds no answer text", store.saved.getValue(store.deliveryKey()).toString().contains(firstFinding))
        assertFalse("A shown draft is not a verified claim", verdict["claims"].toString().contains(firstFinding))

        repeat(2) {
            val again = continued(store)
            assertFalse(text(again), text(again).contains(firstFinding))
            assertTrue(again.last() is ProviderEvent.Failed)
            // A progress save replaces the verdict, but not the record of the delivered answer.
            store.book().run {
                restore()
                retainProgress(task, emptyList(), "INTERRUPTED")
            }
        }
    }

    private suspend fun failedCheck(store: Store) = GitHubVerifiedSession(answer(draft), observed(store), task, { 8192 }, { answer("This is not a claim list") }, {}, {}, now = { 1000L })
        .streamRound(emptyList(), emptyList()).toList()

    @Test fun continueRevealsAnAnswerThatAnEarlierVersionHidOnceAndOnlyOnce() = runBlocking {
        val store = Store()
        failedCheck(store)
        // Earlier versions kept no record of the finished answer.
        store.saved.remove(store.deliveryKey())
        assertShownOnce(text(continued(store)))
        val second = text(continued(store))
        assertFalse(second, second.contains(firstFinding))
    }

    @Test fun anAnswerThatWasNeverDeliveredAppearsOnContinue() = runBlocking {
        val store = Store()
        failedCheck(store)
        // The app stopped after the model finished and before the report arrived.
        store.saved[store.deliveryKey()] = GitHubDraftDelivery.record("draft-delivery", draft, GitHubDraftDelivery.State.FINISHED)
        assertShownOnce(text(continued(store)))
        assertFalse(text(continued(store)).contains(firstFinding))
    }

    @Test fun savedTextWithoutAFinishedModelAnswerIsNotShownAsOne() = runBlocking {
        val store = Store()
        failedCheck(store)
        store.saved.remove(store.deliveryKey())
        val verdict = store.saved.getValue(store.verdictKey())
        val publication = verdict.getValue(GitHubAcceptancePublicationEvidence.KEY) as JsonObject
        // The app's own summary and a cut-off reply use the same checkpoint for their check.
        store.saved[store.verdictKey()] = JsonObject(verdict + (GitHubAcceptancePublicationEvidence.KEY to JsonObject(publication + ("acceptance_publication_entry" to JsonPrimitive("RETAINED_OBSERVATIONS")))))
        val message = text(continued(store))
        assertFalse(message, message.contains(firstFinding) || message.contains("Unverified AI draft"))
    }

    @Test fun everyKindOfCheckFailureKeepsTheAnswerVisible() = runBlocking {
        val failures = mapOf<String, () -> AgentProviderSession>(
            "connection" to {
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { throw java.io.IOException("connection reset") }
                }
            },
            "rate limit" to { session(ProviderEvent.Failed("HTTP 429", errorCode = "429")) },
            "output limit" to { session(ProviderEvent.TextDelta("{\"claims\":["), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed) },
            "deadline" to { session(ProviderEvent.Failed("The check ran out of time", errorCode = "AGENT_ACTIVE_DEADLINE_EXCEEDED")) },
            "crash" to { throw ClassCastException("private checker fault") }
        )
        for ((name, check) in failures) {
            val events = GitHubVerifiedSession(answer(draft), observed(Store()), task, { 8192 }, { check() }, {}, {}, now = { 1000L })
                .streamRound(emptyList(), emptyList()).toList()
            assertTrue("$name: ${text(events)}", text(events).contains(firstFinding) && text(events).contains(lastSentence))
            assertTrue(name, events.last() is ProviderEvent.Failed)
            assertFalse(name, text(events).contains("private checker fault"))
        }
        // A fault in the app's own report code, before any check starts.
        val broken = GitHubVerifiedSession(answer(draft), observed(Store()), task, { throw ClassCastException("private report fault") }, { error("No check") }, {}, {}, now = { 1000L })
            .streamRound(emptyList(), emptyList()).toList()
        assertShownOnce(text(broken))
        assertEquals("GITHUB_VERIFICATION_INTERNAL_ERROR", (broken.last() as ProviderEvent.Failed).errorCode)
    }

    @Test fun anAnswerWithoutTrustedReadsStaysHidden() = runBlocking {
        val events = GitHubVerifiedSession(answer(draft), Store().book(), task, { 8192 }, { answer("This is not a claim list") }, {}, {}, now = { 1000L })
            .streamRound(emptyList(), emptyList()).toList()
        assertFalse(text(events), text(events).contains(firstFinding))
    }

    @Test fun onlyReasonsOutsideTheCheckHoldADraft() {
        val receipt = buildJsonObject {
            put("trusted", true)
            put("success", true)
        }
        val settled = buildJsonObject {
            put("owned_descendants_settled", true)
            put("task_outcome", "PARTIAL")
            put("fallback", "receipt_only")
            put("evidence_retention_complete", false)
            put("verification_internal_error", true)
        }
        fun hold(
            text: String? = draft,
            finished: Boolean = true,
            shown: Boolean = false,
            format: Boolean = false,
            separate: Boolean = false,
            unsettled: Boolean = false,
            report: JsonObject = settled,
            receipts: List<JsonObject> = listOf(receipt)
        ) = GitHubDraftDelivery.hold(text, finished, shown, format, separate, unsettled, report, receipts)
        fun with(key: String, value: JsonPrimitive) = JsonObject(settled + (key to value))

        assertNull("A failed check is not a reason", hold())
        assertEquals(GitHubDraftDelivery.Hold.NO_FINISHED_DRAFT, hold(text = " "))
        assertEquals(GitHubDraftDelivery.Hold.NO_FINISHED_DRAFT, hold(finished = false))
        assertEquals(GitHubDraftDelivery.Hold.REQUESTED_FORMAT, hold(format = true))
        assertEquals(GitHubDraftDelivery.Hold.SEPARATE_REPORT, hold(separate = true))
        assertEquals(GitHubDraftDelivery.Hold.SEPARATE_REPORT, hold(report = with("verification_strategy", JsonPrimitive("READ_ONLY_ISSUE_CHECKPOINT"))))
        assertEquals(GitHubDraftDelivery.Hold.SEPARATE_REPORT, hold(report = with("test_checklist", JsonPrimitive(true))))
        assertEquals(GitHubDraftDelivery.Hold.UNSETTLED_WORK, hold(unsettled = true))
        assertEquals(GitHubDraftDelivery.Hold.UNSETTLED_WORK, hold(report = with("owned_descendants_settled", JsonPrimitive(false))))
        assertEquals(GitHubDraftDelivery.Hold.UNSETTLED_WORK, hold(report = JsonObject(settled - "owned_descendants_settled")))
        for (outcome in listOf("BLOCKED", "WAITING_FOR_APPROVAL", "REJECTED")) {
            assertEquals(outcome, GitHubDraftDelivery.Hold.PENDING_DECISION, hold(report = with("task_outcome", JsonPrimitive(outcome))))
        }
        assertEquals(GitHubDraftDelivery.Hold.UNTRUSTED_EVIDENCE, hold(receipts = emptyList()))
        assertEquals(GitHubDraftDelivery.Hold.UNTRUSTED_EVIDENCE, hold(receipts = listOf(receipt, JsonObject(receipt + ("trusted" to JsonPrimitive(false))))))

        assertEquals(GitHubDraftDelivery.Hold.ALREADY_SHOWN, hold(shown = true))
    }

    @Test fun theDeliveryRecordBelongsToOneExactAnswer() {
        val record = GitHubDraftDelivery.record("binding", draft, GitHubDraftDelivery.State.SHOWN)
        assertEquals(GitHubDraftDelivery.State.SHOWN, GitHubDraftDelivery.state(record, draft))
        assertNull(GitHubDraftDelivery.state(record, "$draft\n\nOne more point."))
        assertNull(GitHubDraftDelivery.state(null, draft))
        assertNull(GitHubDraftDelivery.state(JsonObject(record + ("state" to JsonPrimitive("UNKNOWN"))), draft))
        assertNull(GitHubDraftDelivery.state(JsonObject(record - "schema"), draft))
        assertFalse(GitHubDraftDelivery.hiddenByEarlierVersion(null))
        val hidden = buildJsonObject {
            put("fallback", "receipt_only")
            put(GitHubAcceptancePublicationEvidence.KEY, buildJsonObject { put("acceptance_publication_entry", "COMPLETED_DRAFT") })
        }
        assertTrue(GitHubDraftDelivery.hiddenByEarlierVersion(hidden))
        assertFalse("A successful check already showed the draft", GitHubDraftDelivery.hiddenByEarlierVersion(JsonObject(hidden - "fallback")))
        assertFalse("A provider failure is not a finished answer", GitHubDraftDelivery.hiddenByEarlierVersion(JsonObject(hidden + ("original_failure" to JsonObject(emptyMap())))))
    }
}
