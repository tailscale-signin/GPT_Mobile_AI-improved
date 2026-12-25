package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerCheckpointFenceTest {
    @Test fun terminalCanOvertakeOnlyMonotonicProgressOfTheSameOwner() {
        val expected = MessageV2(id = 1, chatId = 2, content = "Hello", platformType = "test", currentRunId = "run", ownershipFence = 4)
        val current = expected.copy(content = "Hello there")
        val terminal = expected.copy(content = "Hello there friend")
        assertTrue(AnswerCheckpointFence.compatibleProgress(expected, current, terminal))
        assertFalse(AnswerCheckpointFence.compatibleProgress(expected, current.copy(ownershipFence = 5), terminal))
        assertFalse(AnswerCheckpointFence.compatibleProgress(expected, current.copy(currentRunId = "other"), terminal))
        assertFalse(AnswerCheckpointFence.compatibleProgress(expected, current, terminal.copy(content = "Hello again")))
        assertFalse(AnswerCheckpointFence.compatibleProgress(expected, current.copy(isFavorite = true), terminal))
    }
}
