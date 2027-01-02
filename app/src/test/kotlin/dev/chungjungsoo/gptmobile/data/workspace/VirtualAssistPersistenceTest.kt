package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class VirtualAssistPersistenceTest {
    @Test fun deliveryIsAtomicAndContinuesAsAStandardConversation() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        val secrets = object : SecretVault {
            override suspend fun read(secretRef: String) = null
            override suspend fun put(secretRef: String, secret: ByteArray) = Unit
            override suspend fun delete(secretRef: String) = Unit
        }
        try {
            val workspace = WorkspaceRepository(db, secrets)
            val store = AssistStore(app, workspace, secrets)
            val options = AssistOptions(enabled = true)
            store.configure(options)
            val task = AssistTask("profile", 1L)
            val entry = WorkspaceRecord("assist_" + UUID.randomUUID(), AssistStore.KIND, "Virtual Assist", workspace.json.encodeToString(task), updatedAt = 1L)
            workspace.dao.save(entry)
            val done = task.copy(completed = true)
            val body = AssistBriefing.compose("Send sketch", emptyList())
            suspend fun publish() = store.publish(entry, done, "Send sketch", body, "selected", options)
            // A stale profile picker returning the unchanged task must not cancel an in-flight worker.
            store.change(entry.id) { it }
            assertEquals(entry, workspace.dao.get(entry.id))
            var checks = 0
            val aborted = runCatching { store.publish(entry, done, "Send sketch", body, "selected", options) { ++checks == 1 } }
            assertTrue(aborted.exceptionOrNull() is IllegalStateException)
            assertEquals(2, checks)
            assertEquals(entry, workspace.dao.get(entry.id))
            assertTrue(db.chatRoomDao().getChatRooms().isEmpty())
            assertTrue(workspace.dao.list("assist_chat").isEmpty())
            val chat = requireNotNull(publish())
            assertNull(publish())
            val dao = db.agentPersistenceDao()
            assertEquals(listOf("profile"), dao.getChatRoom(chat)?.activePlatform)
            assertEquals("selected", dao.getModels(chat).single().model)
            val messages = dao.rawGetMessages(chat)
            assertEquals(2, messages.size)
            val reply = messages.single { it.platformType != null }
            assertEquals(messages.single { it.platformType == null }.id, reply.linkedMessageId)
            assertEquals(body, reply.content)
            val saved = requireNotNull(store.decode(requireNotNull(workspace.dao.get(entry.id))))
            assertTrue(saved.unread && saved.completed)
            assertEquals(chat, saved.chat)
            workspace.dao.delete(entry.id)
            assertNull(publish())

            val recurring = task.copy(hours = 24, search = true)
            val repeatEntry = entry.copy(id = "assist_" + UUID.randomUUID(), payload = workspace.json.encodeToString(recurring))
            workspace.dao.save(repeatEntry)
            suspend fun nextResult(message: String): Int {
                val active = requireNotNull(workspace.dao.get(repeatEntry.id))
                val next = requireNotNull(store.decode(active)).copy(due = System.currentTimeMillis() + ASSIST_DAY)
                return requireNotNull(store.publish(active, next, "Blender", message, "selected", options))
            }
            val conversation = nextResult("First update")
            assertEquals(conversation, nextResult("Second update"))
            val turns = dao.rawGetMessages(conversation)
            assertEquals(4, turns.size)
            assertEquals(2, turns.filter { it.platformType != null }.map { it.linkedMessageId }.distinct().size)
            db.chatRoomDao().updateArchived(conversation, true)
            assertTrue(conversation != nextResult("New update"))
            assertEquals(4, dao.rawGetMessages(conversation).size)
        } finally {
            db.close()
        }
    }
}
