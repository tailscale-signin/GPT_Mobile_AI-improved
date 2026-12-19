package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPromptContinuationTest {
    @Test fun gatewayRecoveryMovesAheadOfDependentInstructionsWithoutReopeningConsumedWork() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        val handoff = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding(7, "profile", "https://gateway.invalid/v1", "model", "gateway", "owner", "conversation", 2, "job", "run", 1, 2)
        val payload = PendingPromptPayload(gatewayHandoff = handoff, recovery = handoff.recovery())
        val recovery = PendingPrompt("recovery", 7, dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding.CONTINUATION_TEXT, Json.encodeToString(payload), 0)
        dao.enqueue(PendingPrompt("new-instruction", 7, "Implement the next task", "{}", 0))
        assertTrue(dao.enqueueHandoffRecovery(recovery))
        assertEquals(recovery.id, dao.firstPending(7)?.id)
        rows[recovery.id] = rows.getValue(recovery.id).copy(position = 99, paused = true)
        assertFalse(dao.enqueueHandoffRecovery(recovery, resumePaused = true))
        assertEquals(recovery.id, dao.firstPending(7)?.id)
        assertFalse(rows.getValue(recovery.id).paused)
        rows[recovery.id] = rows.getValue(recovery.id).copy(userMessageId = 10)
        assertFalse(MemoryDao(rows).enqueueHandoffRecovery(recovery, resumePaused = true))
        assertEquals("new-instruction", dao.firstPending(7)?.id)
        assertEquals(10, rows.getValue(recovery.id).userMessageId)
    }

    @Test fun approvedContinuationIsEnqueuedOnceAndItsConsumedFenceSurvivesRecreation() = runBlocking {
        val saved = linkedMapOf<String, PendingPrompt>()
        val prompt = PendingPrompt("approved-commit", 7, "Continue saved work", "original profile and model", 0)
        val first = MemoryDao(saved)
        assertTrue(first.enqueueOnce(prompt))
        assertFalse(first.enqueueOnce(prompt))
        saved[prompt.id] = saved.getValue(prompt.id).copy(userMessageId = 99)
        val restored = MemoryDao(saved)
        assertFalse(restored.enqueueOnce(prompt))
        assertEquals(1, saved.size)
        assertEquals(99, saved.getValue(prompt.id).userMessageId)
    }

    @Test fun repeatedCallbackPreservesTheFirstAcceptedContextAndRejectsAnotherIntent() = runBlocking {
        val saved = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(saved)
        val original = PendingPrompt("approved-commit", 7, "Continue saved work", "original profile and model", 0)
        assertTrue(dao.enqueueOnce(original))
        assertFalse(dao.enqueueOnce(original.copy(payload = "new UI observation")))
        assertEquals(original.payload, saved.getValue(original.id).payload)
        assertTrue(runCatching { dao.enqueueOnce(original.copy(text = "Another task")) }.isFailure)
        assertTrue(runCatching { dao.enqueueOnce(original.copy(chatId = 8)) }.isFailure)
    }

    @Test fun historicalWorkspaceRequiresOneAcceptedPayloadForTheExactMessage() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        val scope = GitHubConversationContext("c", "owner", "repo", "feature", "a".repeat(40), "profile")
        val message = MessageV2(id = 99, chatId = 7, content = "Show PR #41", platformType = null)
        val payload = PendingPromptPayload(profileUids = listOf("profile"), tools = ChatMcpToolConfig(github = scope))
        val row = PendingPrompt("read", 7, message.content, Json.encodeToString(payload), 1, userMessageId = 99)
        rows[row.id] = row
        assertEquals(scope, dao.savedGitHubWorkspace(message))
        assertEquals(null, dao.savedGitHubWorkspace(message.copy(content = "Show PR #42")))
        assertEquals(null, dao.savedGitHubWorkspace(message.copy(chatId = 8)))
        rows["steering"] = row.copy(id = "steering")
        assertEquals(null, dao.savedGitHubWorkspace(message))
        rows.remove("steering")
        rows[row.id] = row.copy(payload = Json.encodeToString(payload.copy(profileUids = listOf("other"))))
        assertEquals(null, dao.savedGitHubWorkspace(message))
    }

    @Test fun queueManagementDeletesOnlyReviewedPendingRowsInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other chat", "{}", 0))
        rows["consumed"] = PendingPrompt("consumed", 7, "Sent", "{}", 20, userMessageId = 42)
        val removed = dao.clearSelected(7, listOf("first", "other", "consumed", "missing"))
        assertEquals(listOf("first"), removed.map { it.id })
        assertEquals(setOf("second", "other", "consumed"), rows.keys)
        assertEquals(42, rows.getValue("consumed").userMessageId)
    }

    @Test fun queueReorderingRequiresAdjacentUnconsumedMessagesInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        for (id in listOf("first", "second", "third")) dao.enqueue(PendingPrompt(id, 7, id, "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        rows["sent"] = PendingPrompt("sent", 7, "Sent", "{}", 50, userMessageId = 42)
        dao.swap("first", "third")
        dao.swap("first", "other")
        dao.swap("first", "sent")
        assertEquals("first", dao.firstPending(7)?.id)
        dao.swap("first", "second")
        assertEquals("second", dao.firstPending(7)?.id)
        assertEquals(42, rows.getValue("sent").userMessageId)
    }

    @Test fun bulkPauseOnlyChangesSelectedPendingRowsInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        rows["sent"] = PendingPrompt("sent", 7, "Sent", "{}", 20, userMessageId = 42)
        assertEquals(listOf("first"), dao.setSelectedPaused(7, listOf("first", "first", "other", "sent"), true).map { it.id })
        assertTrue(rows.getValue("first").paused)
        assertFalse(rows.getValue("second").paused)
        assertFalse(rows.getValue("other").paused)
        assertEquals(listOf("first"), dao.setSelectedPaused(7, listOf("first"), false).map { it.id })
        assertFalse(rows.getValue("first").paused)
    }

    @Test fun movingToEdgePreservesOtherChatsAndStopsAtRecoveryBarriers() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        dao.enqueue(PendingPrompt("barrier", 7, "Recovery", "invalid", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("third", 7, "Third", "{}", 0))
        dao.moveToEdge("third", true)
        assertEquals(listOf("first", "barrier", "third", "second"), dao.forChat(7).map { it.id })
        assertEquals(2L, rows.getValue("other").position)
        dao.moveToEdge("third", false)
        assertEquals(listOf("first", "barrier", "second", "third"), dao.forChat(7).map { it.id })
        dao.moveToEdge("barrier", true)
        assertEquals(listOf("first", "barrier", "second", "third"), dao.forChat(7).map { it.id })
    }

    @Test fun queueReorderingProtectsRecoveryAndMalformedPayloads() {
        val prompt = PendingPrompt("a", 7, "Message", "{}", 1)
        assertTrue(QueueManagementPolicy.canMove(prompt))
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(userMessageId = 1)))
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(payload = "invalid")))
        val handoff = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding(7, "profile", "https://gateway.invalid/v1", "model", "gateway", "owner", "conversation", 2, "job", "run", 1, 2)
        val recovery = PendingPromptPayload(gatewayHandoff = handoff, recovery = handoff.recovery())
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(payload = Json.encodeToString(recovery))))
        assertFalse(QueueManagementPolicy.adjacent(listOf(prompt), "a", "missing"))
    }

    private class MemoryDao(private val rows: MutableMap<String, PendingPrompt>) : PendingPromptDao {
        override suspend fun insert(prompt: PendingPrompt) {
            check(rows.putIfAbsent(prompt.id, prompt) == null)
        }
        override suspend fun get(id: String) = rows[id]
        override suspend fun nextPosition() = (rows.values.maxOfOrNull { it.position } ?: 0L) + 1
        override suspend fun firstPendingPosition(chatId: Int) = rows.values.filter { it.chatId == chatId && it.userMessageId == null }.minOfOrNull { it.position } ?: 0L
        override suspend fun acceptedForMessage(chatId: Int, messageId: Int) = rows.values.filter { it.chatId == chatId && it.userMessageId == messageId }.take(2)
        override suspend fun forChat(chatId: Int) = rows.values.filter { it.chatId == chatId && it.userMessageId == null }
            .sortedWith(compareBy<PendingPrompt> { it.position }.thenBy { it.id })
        override fun observePending(): Flow<List<PendingPrompt>> = flowOf(rows.values.filter { it.userMessageId == null })
        override suspend fun deleteUnconsumed(id: String) {
            if (rows[id]?.userMessageId == null) rows.remove(id)
        }
        override suspend fun deleteRecipePrompts(prefix: String) {
            error("Not used")
        }
        override suspend fun editUnconsumed(id: String, text: String) {
            error("Not used")
        }
        override suspend fun replaceUnconsumed(id: String, expectedText: String, expectedPayload: String, text: String, payload: String): Int = error("Not used")
        override suspend fun pauseUnconsumed(id: String, paused: Boolean) {
            rows[id]?.takeIf { it.userMessageId == null }?.let { rows[id] = it.copy(paused = paused) }
        }
        override suspend fun reposition(id: String, position: Long) {
            rows[id]?.takeIf { it.userMessageId == null }?.let { rows[id] = it.copy(position = position) }
        }
        override suspend fun firstPending(chatId: Int): PendingPrompt? = rows.values.filter { it.chatId == chatId && it.userMessageId == null }.minWithOrNull(compareBy<PendingPrompt> { it.position }.thenBy { it.id })
        override suspend fun activeRunCount(chatId: Int): Int = error("Not used")
        override suspend fun isRunningTurn(runId: String, messageId: Int): Int = error("Not used")
        override suspend fun appendFollowUp(messageId: Int, chatId: Int, suffix: String): Int = error("Not used")
        override suspend fun markFollowUpConsumed(id: String, messageId: Int): Int = error("Not used")
    }
}
