package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenerationWorkedTimeTest {
    @Test fun `timer formats full elapsed duration and clamps clock changes`() {
        assertEquals("Worked for 25m 37s", workedTimeText(1537))
        assertEquals("Worked for 5s", workedTimeText(5))
        assertEquals("Worked for 0s", workedTimeText(-1))
    }

    @Test fun `combined duration includes all workers and assembly`() {
        val first = run("first", 100, 150)
        val second = run("second", 110, 160)
        val combined = run("combined", 160, 162)
        assertEquals(GenerationTiming(100, 162), responseGenerationTiming(combined, listOf(first, second)))
        assertEquals(GenerationTiming(110, 160), responseGenerationTiming(second))
        assertEquals(GenerationTiming(100, null), responseGenerationTiming(combined.copy(completedAt = null), listOf(first, second)))
        assertNull(responseGenerationTiming(first.copy(startedAt = null, status = AgentRunStatus.QUEUED)))
    }

    @Test fun onlyAnActiveRunningReplyForThisTurnShowsGenerationDots() {
        val reply = dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(id = 2, chatId = 1, content = "text", platformType = "p", currentRunId = "live")
        val run = run("live", 100, 150).copy(status = AgentRunStatus.RUNNING, completedAt = null)
        val tasks = mapOf("live" to run)
        assertEquals(true, latestAnswerGenerating(listOf(reply), tasks.keys, tasks))
        assertEquals(false, latestAnswerGenerating(listOf(reply), emptySet(), tasks))
        assertEquals(false, latestAnswerGenerating(listOf(reply.copy(currentRunId = "old")), tasks.keys, tasks))
        for (status in AgentRunStatus.terminal + listOf(AgentRunStatus.QUEUED, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_REMOTE_JOB)) {
            assertEquals(status, false, latestAnswerGenerating(listOf(reply), tasks.keys, mapOf("live" to run.copy(status = status))))
        }
    }

    private fun run(id: String, start: Long, end: Long) = AgentRun(id, 1, 1, 2, id, "provider", "model", AgentRunStatus.COMPLETED, createdAt = start, startedAt = start, completedAt = end)
}
