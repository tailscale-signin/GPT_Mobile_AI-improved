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
            val entry = WorkspaceRecord("assist_" + UUID.randomUUID(), AssistStore.KIND, "Virtual Assist", workspace.json.encodeToString(task))
            workspace.dao.save(entry)
            val done = task.copy(completed = true)
            val body = AssistBriefing.compose("Send sketch", emptyList())
            suspend fun publish() = store.publish(entry, done, "Send sketch", body, "selected", options)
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
        } finally {
            db.close()
        }
    }
}
