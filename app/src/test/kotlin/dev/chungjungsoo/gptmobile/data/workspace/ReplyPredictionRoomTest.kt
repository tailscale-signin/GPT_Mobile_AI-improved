package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScopeResolver
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeGraphEngine
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ReplyPredictionRoomTest {
    @Test
    fun historicalReferencesAreCheckedAgainstTheCurrentRoomRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        val secrets = object : SecretVault {
            override suspend fun read(secretRef: String) = null
            override suspend fun put(secretRef: String, secret: ByteArray) = Unit
            override suspend fun delete(secretRef: String) = Unit
        }
        try {
            val memory = FactVaultRepository(secrets, KnowledgeGraphEngine(), scopes = MemoryScopeResolver(db))
            val facts = FactVaultSnapshot(enabled = true)
            fun reader(terms: List<String> = emptyList()) = ReplyPredictionSources(db, memory, facts, terms, AppFeatureSettings())
            val profile = PlatformV2(name = "Test profile")
            db.platformDao().addPlatform(profile)
            val chat = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Design", enabledPlatform = listOf(profile.uid))).toInt()
            suspend fun insert(text: String, parent: Int = 0) = db.agentPersistenceDao().insertMessage(
                MessageV2(chatId = chat, content = text, platformType = profile.uid.takeIf { parent != 0 }, linkedMessageId = parent)
            ).toInt()
            val prompt = insert("Make the colour picker easier to use.")
            val answer = insert("The layout now opens beside the selection.", prompt)
            val phrase = "Double check and enhance"
            val sent = insert(phrase)
            val now = System.currentTimeMillis()
            val checked = requireNotNull(reader().checked(chat, answer, sent, 2, 0L, now))
            assertEquals(phrase, checked.example.text)
            val disabled = AppFeatureSettings().withProfileToolPluginEnabled(profile.uid, ToolPluginId.LOCAL_MEMORY, false)
            val restricted = ReplyPredictionSources(db, memory, facts, emptyList(), disabled)
            assertNull(restricted.checked(chat, answer, sent, 2, 0L, now, checked.source))
            assertEquals(checked, reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
            assertNull(reader().turn(chat, answer, 2))
            assertNull(reader(listOf("colour picker")).checked(chat, answer, sent, 2, 0L, now))
            // A new privacy receipt invalidates the entire example even if its text and IDs are unchanged.
            for (id in listOf(prompt, answer, sent)) {
                val row = requireNotNull(db.messageDao().rawMessage(id))
                val notice = AssistantTimelineItem(
                    AssistantTimelineItemType.NOTICE,
                    privacyProtection = PrivacyProtectionReceipt.create(row.content, emptyList())
                )
                db.messageDao().editMessages(row.copy(timeline = listOf(notice)))
                assertNull(reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
                db.messageDao().editMessages(row)
            }
            assertEquals(checked, reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
            val later = insert("Try a different design")
            assertNull(reader().checked(chat, answer, later, 2, 0L, now))
            val original = requireNotNull(db.messageDao().rawMessage(sent))
            db.messageDao().editMessages(original.copy(content = "An edited follow up"))
            assertNull(reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
            db.messageDao().deleteMessages(original)
            assertNull(reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
        } finally {
            db.close()
        }
    }
}
