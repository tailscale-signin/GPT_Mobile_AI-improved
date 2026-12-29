package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCompletionSignalTest {
    private val prompt = MessageV2(id = 2, chatId = 7, content = "Question", platformType = null)
    private val reply = MessageV2(id = 3, chatId = 7, content = "Finished", platformType = "p", currentRunId = "answer", linkedMessageId = 2)
    private val completed = AgentRun("answer", 7, 2, 3, "p", "provider", "model", AgentRunStatus.COMPLETED)

    private fun signal(
        run: AgentRun = completed,
        answer: MessageV2 = reply,
        busy: Boolean = false,
        active: Set<String> = emptySet(),
        github: Boolean = false
    ) = chatCompletionSignal(prompt, listOf(answer), 0, false, github, mapOf(run.runId to run), active, busy)

    @Test fun ordinaryAndGitHubWaitForFinalContentAndInactiveProfiles() {
        for (github in listOf(false, true)) {
            assertTrue(signal(completed.copy(status = AgentRunStatus.RUNNING), github = github).live)
            assertFalse(signal(answer = reply.copy(content = ""), github = github).ready)
            assertFalse(signal(busy = true, github = github).ready)
            assertFalse(signal(active = setOf("answer"), github = github).ready)
            assertTrue(signal(github = github).ready)
        }
    }

    @Test fun canceledFailedPartialAndMismatchedDeliveriesNeverTrigger() {
        for (status in AgentRunStatus.terminal - AgentRunStatus.COMPLETED) {
            assertFalse(status, signal(completed.copy(status = status)).ready)
        }
        assertFalse(signal(completed.copy(userMessageId = 1)).ready)
        assertFalse(signal(completed.copy(assistantMessageId = 4)).ready)
        assertFalse(signal(completed.copy(ownershipFence = 3)).ready)
        assertFalse(signal(completed.copy(terminalError = "stopped")).ready)
        assertFalse(signal(answer = reply.copy(content = "Error: try again")).ready)
    }

    @Test fun aChronologicalReplyCanFinishWithoutAnAggregateButProgressAloneCannot() {
        val text = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "The reply")
        fun ready(vararg parts: AssistantTimelineItem) = signal(answer = reply.copy(content = "", timeline = parts.toList())).ready
        assertTrue(ready(text))
        assertFalse(ready(text.copy(progressCheckpoint = true)))
        assertFalse(ready(text.copy(statusSummary = true)))
        assertFalse(ready(text.copy(type = AssistantTimelineItemType.THINKING)))
        assertFalse(ready(text.copy(type = AssistantTimelineItemType.LEGACY_ORDER), text))
    }

    @Test fun aFastReplyCanCompleteBetweenSlotCreationAndRunSubscription() {
        fun waiting(answer: MessageV2) = chatCompletionSignal(prompt, listOf(answer), 0, false, false, emptyMap(), emptySet(), true)
        val tracker = ChatCompletionTracker()
        assertFalse(waiting(reply).live)
        assertFalse(tracker.consume(waiting(reply.copy(content = ""))))
        assertTrue(tracker.consume(signal()))
        assertFalse(tracker.consume(signal()))
    }

    @Test fun staleLookupWrongParentAndHistoricalRevisionCannotLightTheCurrentTurn() {
        val stale = mapOf("answer" to completed.copy(runId = "older"))
        assertFalse(chatCompletionSignal(prompt, listOf(reply), 0, false, false, stale, emptySet(), false).ready)
        assertFalse(signal(answer = reply.copy(linkedMessageId = 8)).ready)
        val older = AssistantRevision(content = "Previous answer", createdAt = 1, runId = "older")
        assertFalse(signal(answer = reply.copy(revisions = listOf(older), activeRevisionIndex = 0)).ready)
    }

    @Test fun combinedRevealsTheFinishedSynthesisOnceEvenIfADeferredContributorIsStillBusy() {
        val id = "combined-synthesis:fast"
        val synthesis = reply.copy(id = 4, currentRunId = id)
        val runs = mapOf(
            "answer" to completed.copy(status = AgentRunStatus.RUNNING),
            id to completed.copy(runId = id, assistantMessageId = 4)
        )
        val tracker = ChatCompletionTracker()
        fun project(active: Set<String>, combined: Boolean = true) =
            chatCompletionSignal(prompt, listOf(reply, synthesis), 1, combined, false, runs, active, active.isNotEmpty())
        assertFalse(tracker.consume(project(setOf(id, "answer"))))
        assertFalse(project(setOf("answer"), combined = false).ready)
        assertTrue(tracker.consume(project(setOf("answer"))))
        assertFalse(tracker.consume(project(emptySet())))
    }

    @Test fun combinedWaitsForSynthesisAndMultiUsesOnlyTheSelectedProfile() {
        val id = "combined-synthesis:42"
        val synthesis = reply.copy(id = 4, currentRunId = id)
        val runs = mapOf("answer" to completed, id to completed.copy(runId = id, assistantMessageId = 4))
        fun project(answers: List<MessageV2>, tab: Int, combined: Boolean) =
            chatCompletionSignal(prompt, answers, tab, combined, false, runs, emptySet(), false)
        assertFalse(project(listOf(reply), 0, true).ready)
        val row = listOf(reply, synthesis)
        assertEquals(ChatCompletionSignal(id, false, true), project(row, 0, true))
        assertEquals("answer", project(row, 0, false).runId)
        assertEquals(id, project(row, 1, false).runId)
    }
}
