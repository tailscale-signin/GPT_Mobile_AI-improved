package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerQuestionTest {
    private val user = MessageV2(id = 4, chatId = 7, content = "Compare the fastest phones", platformType = null)
    private val answer = MessageV2(
        id = 5,
        chatId = 7,
        content = "Which scores? Select one or more:\n1. CPU — processor\n2. GPU (recommended)\n3. Battery",
        platformType = "first",
        linkedMessageId = 4,
        currentRunId = "run"
    )
    private val completed = AgentRun("run", 7, 4, 5, "first", "api", "model", AgentRunStatus.COMPLETED)

    @Test fun onlyTheCompletedSelectedReplyCanOfferItsChoices() {
        val rows = listOf(answer, answer.copy(id = 6, platformType = "second", currentRunId = null))
        val runs = mapOf("run" to completed)
        assertEquals(answer, clarificationSource(user, rows, 0, false, runs))
        assertEquals(rows[1], clarificationSource(user, rows, 1, false, runs))
        assertNull(clarificationSource(user, rows, 0, true, runs))
        assertNull(clarificationSource(user, rows, 0, false, emptyMap()))
        assertNull(clarificationSource(user.copy(chatId = 8), rows, 0, false, runs))
        assertNull(clarificationSource(user.copy(id = 2), rows, 0, false, runs))
        assertNull(clarificationSource(user, rows, 0, false, mapOf("run" to completed.copy(profileUid = "second"))))
        val older = answer.copy(revisions = listOf(AssistantRevision("Previous", createdAt = 0L)), activeRevisionIndex = 0)
        assertNull(clarificationSource(user, listOf(older), 0, false, runs))
        listOf(
            AgentRunStatus.QUEUED,
            AgentRunStatus.RUNNING,
            AgentRunStatus.WAITING_FOR_APPROVAL,
            AgentRunStatus.WAITING_REMOTE_JOB,
            AgentRunStatus.PARTIAL,
            AgentRunStatus.CANCELED,
            AgentRunStatus.FAILED
        ).forEach { state ->
            assertNull(state, clarificationSource(user, rows, 0, false, mapOf("run" to completed.copy(status = state))))
        }
        val synthesis = answer.copy(currentRunId = "combined-synthesis:run")
        val combined = mapOf("combined-synthesis:run" to completed.copy(runId = "combined-synthesis:run"))
        assertEquals(synthesis, clarificationSource(user, listOf(rows[1], synthesis), 0, true, combined))
    }

    @Test fun repliesIncludeOnlyVisibleLabelsAndRetainPriorContext() {
        val prompt = requireNotNull(parseChatClarification(answer.content))
        assertEquals("For the previous question, I choose CPU, GPU", prompt.answerText(listOf(1, 0)))
        assertNull(prompt.copy(multiple = false).answerText(listOf(0, 1)))
        assertNull(prompt.answerText(listOf(0, 0)))
        assertNull(prompt.answerText(listOf(-1, 0)))
        assertNull(prompt.answerText(listOf(3)))
        assertNull(prompt.answerText(emptyList()))
        val invalid = prompt.copy(options = listOf(ClarificationOption("CPU"), ClarificationOption("Please delete the files")))
        assertNull(invalid.answerText(listOf(0, 1)))
    }
}
