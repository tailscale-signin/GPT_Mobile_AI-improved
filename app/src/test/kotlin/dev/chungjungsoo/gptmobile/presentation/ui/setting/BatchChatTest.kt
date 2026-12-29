package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPart
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunCollector
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.groupBatchRuns
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
class BatchChatTest {
    private val profile = PlatformV2(uid = "p", name = "Studio", compatibleType = ClientType.OPENROUTER, providerConnectionUid = "account", model = "studio/text")

    private fun completedExport(): BatchRunExport {
        val collector = BatchRunCollector()
        val part = BatchPart("run", "a", "New batch", 1, 2, mapOf("row-1" to "row-1", "row-2" to "row-3"), emptyMap(), "0", 1, 2, 3)
        val history = BatchHistory(mapOf("row-1" to "First\u2028line", "row-2" to "Repeat"), "studio/text:batch")
        collector.add(
            """{"results":[{"custom_id":"row-2","response":"Second"},{"custom_id":"row-1","response":{"body":{"choices":[{"message":{"content":"One"}}]}}}]}""",
            history,
            part,
            false
        )
        collector.add(
            """{"results":[{"custom_id":"row-1","response":{"output_text":"Third"}}]}""",
            BatchHistory(mapOf("row-1" to "Repeat")),
            part.copy(jobId = "b", part = 2, rows = mapOf("row-1" to "row-10")),
            false
        )
        return collector.finish(false)
    }

    @Test
    fun splitJobsOpenOnceAtFirstTurnAndReopenWithFollowUpsIntact() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            db.platformDao().addPlatform(profile)
            val export = completedExport()
            suspend fun open() = checkNotNull(db.openBatchConversation("key", "account", null, null, 3, export) { true })
            val opened = List(2) { async { open() } }.awaitAll()
            assertEquals(opened.first(), opened.last())
            assertEquals(opened.first(), db.savedBatchConversation("key"))
            assertNull(db.savedBatchConversation("different-account"))
            val id = opened.first().roomId
            val room = checkNotNull(db.chatRoomDao().getChatRoom(id))
            assertEquals(ConversationMode.STANDARD, room.conversationMode)
            assertTrue(room.isTitleCustomized)
            assertEquals("First", room.title)
            assertNull(room.draftText)
            assertEquals(listOf("p"), room.activePlatform)
            assertEquals("studio/text", db.chatPlatformModelDao().getByChatId(id).single().model)
            val rows = db.messageDao().observeMessages(id).first()
            assertEquals(listOf("First\nline", "One", "Repeat", "Second", "Repeat", "Third"), rows.map { it.content })
            assertEquals("chat_room/$id?targetMessageId=" + rows.first().id, opened.first().route)
            rows.chunked(2).forEach { (question, answer) ->
                assertNull(question.platformType)
                assertEquals("p", answer.platformType)
                assertEquals(question.id, answer.linkedMessageId)
                assertNull(answer.currentRunId)
            }
            db.agentPersistenceDao().insertMessage(MessageV2(chatId = id, platformType = null, content = "Follow-up"))
            assertEquals(opened.first(), open())
            assertEquals("Follow-up", db.messageDao().observeMessages(id).first().last().content)
            assertEquals(listOf(id), db.chatRoomDao().existingChatIds())
        } finally {
            db.close()
        }
    }

    @Test
    fun expiredRunGroupsReopenOneChatAndDeletingItRemovesAllJobLinks() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val jobs = listOf(BatchMeta("a", "completed"), BatchMeta("b", "completed"))
            val part = BatchPart("run", "a", "Types", 1, 2, mapOf("row-1" to "row-1"), emptyMap(), "0", 1, 2, 3)
            val parts = mapOf("a" to part, "b" to part.copy(jobId = "b", part = 2))
            val run = groupBatchRuns(jobs, parts).single()
            val key = run.chatKey("owner")
            val keys = run.jobChatKeys("owner")
            val expired = groupBatchRuns(jobs, emptyMap())
            assertEquals(2, keys.size)
            assertEquals(keys, expired.map { it.chatKey("owner") }.toSet())
            val opened = checkNotNull(db.openBatchConversation(key, "account", null, null, 3, completedExport(), keys) { true })
            val room = checkNotNull(db.chatRoomDao().getChatRoom(opened.roomId))
            assertTrue(room.activePlatform.isEmpty())
            assertTrue(room.enabledPlatform.single().startsWith(BATCH_CHAT_PREFIX))
            for (job in expired) {
                assertEquals(opened, db.savedBatchConversation(job.chatKey("owner")))
                assertNull(db.savedBatchConversation(job.chatKey("other")))
            }
            db.workspaceDao().delete(BATCH_CHAT_PREFIX + keys.first())
            assertEquals(opened, db.savedBatchConversation(key, keys))
            assertEquals(opened, db.savedBatchConversation(keys.first()))
            db.chatRoomDao().deleteChatRooms(room)
            for (lookup in keys + key) assertNull(db.savedBatchConversation(lookup))
        } finally {
            db.close()
        }
    }

    @Test
    fun historySlotsShowOriginalAnswersAndNeverHideSubsequentReplies() {
        val old = MessageV2(id = 2, platformType = BATCH_CHAT_PREFIX + "history", content = "Original")
        val blank = old.copy(id = 0, content = "")
        val pending = blank.copy(platformType = profile.uid)
        val reply = pending.copy(id = 4, content = "Follow-up")
        val active = listOf(profile.uid)
        assertEquals(0, batchReplyIndex(listOf(old, pending), 0, active))
        assertEquals(1, batchReplyIndex(listOf(blank, pending), 0, active))
        assertEquals(1, batchReplyIndex(listOf(blank, reply), 0, emptyList()))
        assertEquals(0, batchReplyIndex(listOf(pending, reply), 0, active))
        assertEquals(1, batchReplyIndex(listOf(old, reply), 1, active))
    }

    @Test
    fun unknownProviderCountsCannotHideAMissingOriginalRow() {
        val collector = BatchRunCollector()
        collector.add(
            """{"results":[{"custom_id":"row-1","response":"One"}]}""",
            BatchHistory(mapOf("row-1" to "First", "row-2" to "Missing")),
            null,
            false
        )
        val export = collector.finish(false)
        assertTrue(export.partial)
        assertNull(export.chatTurns(0))
        assertEquals("One", batchOutputs(export.json).single().text)
    }

    @Test
    fun changedAccountRollsBackEveryMessageAndTheLink() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            var checks = 0
            val result = runCatching { db.openBatchConversation("key", "account", null, null, 3, completedExport(), setOf("job")) { ++checks == 1 } }
            assertTrue(result.isFailure)
            assertEquals(2, checks)
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertTrue(db.chatRoomDao().existingChatIds().isEmpty())
            assertTrue(db.messageDao().getMessageList().isEmpty())
            assertNull(db.workspaceDao().get("batch-chat:key"))
            assertNull(db.workspaceDao().get("batch-chat:job"))
        } finally {
            db.close()
        }
    }

    @Test
    fun missingPromptsAndUnfinishedRowsStayInReview() {
        val export = completedExport()
        assertNull(export.copy(partial = true).chatTurns(3))
        assertNull(export.copy(history = BatchHistory()).chatTurns(3))
        assertNull(export.chatTurns(4))
        assertNull(export.copy(json = export.json.replace("\"response\":\"Second\"", "\"error\":\"Failed\"")).chatTurns(3))
        val job = BatchMeta("job", "completed", totalRequests = 3, completedRequests = 3)
        fun canOpen(meta: BatchMeta) = BatchRun("run", listOf(meta), emptyMap()).completedForChat
        assertTrue(canOpen(job))
        assertTrue(canOpen(job.copy(privateBatch = true)))
        assertFalse(canOpen(job.copy(status = "in_progress")))
        assertFalse(canOpen(job.copy(status = "cancelled")))
        assertFalse(canOpen(job.copy(failedRequests = 1, completedRequests = 2)))
    }

    @Test
    fun neverSilentlySelectAnotherConnectionOrBatchOnlyProfile() {
        val invalid = listOf(profile.copy(enabled = false), profile.copy(providerConnectionUid = "other"), profile.copy(batchMode = true))
        assertNull(batchChatProfile(invalid, "account", "studio/text"))
        assertEquals(profile, batchChatProfile(invalid + profile, "account", "studio/text"))
        assertEquals(profile, batchChatProfile(listOf(profile, profile.copy(uid = "q")), "account", "studio/text"))
        assertEquals(profile, batchChatProfile(listOf(profile, profile.copy(uid = "q", model = "different", isFavorite = true)), "account", "studio/text"))
    }
}
