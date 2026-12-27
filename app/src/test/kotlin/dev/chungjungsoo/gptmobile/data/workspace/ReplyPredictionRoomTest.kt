package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScopeResolver
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeGraphEngine
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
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
    private val secrets = object : SecretVault {
        override suspend fun read(secretRef: String) = null
        override suspend fun put(secretRef: String, secret: ByteArray) = Unit
        override suspend fun delete(secretRef: String) = Unit
    }

    @Test
    fun ordinaryPersistedUserReceiptsAllowPredictionAndLearning() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val memory = FactVaultRepository(secrets, KnowledgeGraphEngine(), scopes = MemoryScopeResolver(db))
            fun reader() = ReplyPredictionSources(db, memory, FactVaultSnapshot(enabled = true), emptyList(), AppFeatureSettings())
            val profile = PlatformV2(name = "Test profile")
            db.platformDao().addPlatform(profile)
            suspend fun send(room: ChatRoomV2, runId: String, text: String) = db.agentPersistenceDao().persistAgentTurn(
                PersistAgentTurnRequest(
                    chatRoom = room,
                    userMessage = MessageV2(content = text, platformType = null),
                    runs = listOf(AgentRunDraft(runId, profile.uid, "CUSTOM", "model")),
                    chatPlatformModels = mapOf(profile.uid to "model")
                )
            )
            val room = ChatRoomV2(title = "Design", enabledPlatform = listOf(profile.uid))
            val first = send(room, "first", "Make the colour picker easier to use.")
            val chat = first.chatRoom.id
            val answer = first.assistantMessages.single().copy(content = "The layout now opens beside the selection.")
            db.messageDao().editMessages(answer)
            val run = first.runs.single()
            db.agentRunDao().updateStatus(run.runId, AgentRunStatus.COMPLETED, run.createdAt, run.createdAt, null)
            assertEquals(first.userMessage.content, reader().turn(chat, answer.id, 2)?.context?.prompt)
            val sent = send(first.chatRoom, "second", "Double check and enhance").userMessage
            for (user in listOf(first.userMessage, sent)) {
                val stored = requireNotNull(db.messageDao().rawMessage(user.id))
                assertEquals(
                    PrivacyProtectionReceipt.create(user.content, emptyList(), confirmed = true),
                    stored.timeline.mapNotNull { it.privacyProtection }.single()
                )
            }
            val checked = reader().checked(chat, answer.id, sent.id, 2, 0L, System.currentTimeMillis())
            assertEquals(sent.content, checked?.example?.text)
        } finally {
            db.close()
        }
    }

    @Test
    fun historicalReferencesAreCheckedAgainstTheCurrentRoomRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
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
            val owner = ReplyOrigin(requireNotNull(db.messageDao().rawMessage(answer)))
            assertEquals(checked, reader().checked(chat, answer, sent, 2, 0L, now, expected = owner))
            listOf(
                owner.copy(fence = owner.fence + 1),
                owner.copy(run = "different"),
                owner.copy(parent = prompt + 1),
                owner.copy(slot = "another writer"),
                owner.copy(manifest = "retired")
            ).forEach { stale -> assertNull(reader().checked(chat, answer, sent, 2, 0L, now, expected = stale)) }
            val models = db.chatPlatformModelDao()
            models.upsertChatPlatformModel(ChatPlatformModelV2(chat, profile.uid, "example:free"))
            assertNull(reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
            models.deleteByChatId(chat)
            val user = requireNotNull(db.messageDao().rawMessage(prompt))
            val voice = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, voiceResponsePolicy = VoiceResponsePolicy.CONVERSATIONAL)
            db.messageDao().editMessages(user.copy(timeline = listOf(voice)))
            assertEquals("VOICE", reader().checked(chat, answer, sent, 2, 0L, now)?.example?.context?.mode)
            val translation = voice.copy(voiceResponsePolicy = VoiceResponsePolicy.TRANSLATE_FRENCH)
            db.messageDao().editMessages(user.copy(timeline = listOf(translation)))
            assertNull(reader().checked(chat, answer, sent, 2, 0L, now))
            db.messageDao().editMessages(user)
            val disabled = AppFeatureSettings().withProfileToolPluginEnabled(profile.uid, ToolPluginId.LOCAL_MEMORY, false)
            val restricted = ReplyPredictionSources(db, memory, facts, emptyList(), disabled)
            assertNull(restricted.checked(chat, answer, sent, 2, 0L, now, checked.source))
            assertEquals(checked, reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
            assertNull(reader().turn(chat, answer, 2))
            assertNull(reader(listOf("colour picker")).checked(chat, answer, sent, 2, 0L, now))
            // Late protection or failure evidence invalidates the example without changing its text or IDs.
            for (id in listOf(prompt, answer, sent)) {
                val row = requireNotNull(db.messageDao().rawMessage(id))
                val clear = PrivacyProtectionReceipt.create(row.content, emptyList())
                val notice = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, privacyProtection = clear)
                val blocked = listOf(
                    listOf(notice.copy(privacyProtection = clear.copy(confirmed = false))),
                    listOf(notice.copy(privacyProtection = clear.copy(ranges = listOf(PrivacyProtectedRange(0, 1))))),
                    listOf(notice.copy(privacyProtection = PrivacyProtectionReceipt.create("different text", emptyList()))),
                    listOf(notice.copy(type = AssistantTimelineItemType.TEXT)),
                    listOf(notice, notice),
                    listOf(notice, AssistantTimelineItem(AssistantTimelineItemType.NOTICE, runError = "Failed"))
                )
                for (timeline in blocked) {
                    db.messageDao().editMessages(row.copy(timeline = timeline))
                    assertNull(reader().checked(chat, answer, sent, 2, 0L, now, checked.source))
                }
                db.messageDao().editMessages(row.copy(timeline = listOf(notice)))
                val current = reader().checked(chat, answer, sent, 2, 0L, now, checked.source)
                if (id == answer) assertNull(current) else assertEquals(checked, current)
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
