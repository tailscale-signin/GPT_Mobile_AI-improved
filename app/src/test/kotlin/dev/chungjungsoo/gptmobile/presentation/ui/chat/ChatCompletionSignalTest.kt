package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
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
