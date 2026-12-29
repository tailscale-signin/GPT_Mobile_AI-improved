package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MemoryExclusionsTest {
    @Test fun nextMessageBindingSurvivesOutOfOrderDestinationsAndRetries() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        val vault = object : SecretVault {
            override suspend fun read(secretRef: String) = null
            override suspend fun put(secretRef: String, secret: ByteArray) = Unit
            override suspend fun delete(secretRef: String) = Unit
        }
        try {
            val repo = WorkspaceRepository(db, vault)
            val chat = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Memory")).toInt()
            val other = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other")).toInt()
            suspend fun insert(platform: String? = null) = db.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "Test", platformType = platform)).toInt()
            val prior = insert()
            repo.muteMemory(chat, "private")
            repo.skipMemoryOnce(chat, "one")
            repo.skipMemoryOnce(chat, "two")
            insert("assistant")
            assertEquals(setOf("private"), repo.exclusions(chat, prior).facts)
            assertEquals(setOf("one", "two"), repo.pendingMemorySkips(chat))
            val first = insert()
            val next = insert()
            assertEquals(setOf("private"), repo.exclusions(chat, next).facts)
            val destinations = List(3) { async { repo.exclusions(chat, first).facts } }.awaitAll()
            destinations.forEach { assertEquals(setOf("one", "two", "private"), it) }
            assertEquals(ContextExclusions(), repo.exclusions(other, first))
            repo.muteMemory(chat, "private", muted = false)
            repo.skipMemoryOnce(chat, "pending")
            repo.exclude(chat, ContextExclusions())
            val reopened = WorkspaceRepository(db, vault)
            assertEquals(setOf("one", "two"), reopened.exclusions(chat, first).facts)
            assertEquals(ContextExclusions(), reopened.exclusions(chat, insert()))
        } finally {
            db.close()
        }
    }
}
