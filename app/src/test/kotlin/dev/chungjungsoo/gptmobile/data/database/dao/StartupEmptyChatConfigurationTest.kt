package dev.chungjungsoo.gptmobile.data.database.dao

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StartupEmptyChatConfigurationTest {
    @Test fun startupMembershipIncludesArchivedRoomsAndExcludesDeletedTemporaryRooms() = runBlocking {
        val db = database()
        try {
            val rooms = db.chatRoomDao()
            assertTrue(rooms.existingChatIds().isEmpty())
            val active = privateDraft().copy(id = 11, isArchived = false, isTemporary = false, draftText = "draft".repeat(8192))
            val archived = privateDraft().copy(id = 12, isTemporary = false, isArchived = true)
            val temporary = privateDraft().copy(id = 13, isTemporary = true)
            listOf(active, archived, temporary).forEach { rooms.addChatRoom(it) }
            assertEquals(setOf(11, 12, 13), rooms.existingChatIds().toSet())
            rooms.deleteChatRooms(temporary)
            assertEquals(setOf(11, 12), rooms.existingChatIds().toSet())
            assertEquals(listOf(active), rooms.getChatRooms())
            assertEquals(listOf(archived), rooms.getArchivedChatRooms())
        } finally {
            db.close()
        }
    }

    @Test fun firstConfigurationRetainsDraftAndPrivacyWithoutAcceptingAMessage() = runBlocking {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val original = privateDraft().copy(id = 0, enabledPlatform = listOf("a"), activePlatform = listOf("a", "", "a"))

            val saved = dao.configureEmptyChat(original, mapOf("a" to "selected-model", "other" to "unused-model"))

            assertTrue(saved.id > 0)
            assertEquals(original.copy(id = saved.id, activePlatform = listOf("a")), saved)
            assertEquals(saved, dao.getChatRoom(saved.id))
            assertEquals(mapOf("a" to "selected-model"), dao.getModels(saved.id).associate { it.platformUid to it.model })
            assertFalse(dao.hasAcceptedChatMessages(saved.id))
            assertTrue(dao.rawGetMessages(saved.id).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun staleSelectionCanChangeProfilesButCannotReplaceSavedDraftPrivacyOrMetadata() = runBlocking {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val current = privateDraft()
            dao.insertChatRoom(current)
            val stale = ChatRoomV2(
                id = current.id,
                title = "Stale title",
                enabledPlatform = listOf("b", "c"),
                activePlatform = listOf("b", "c"),
                createdAt = 1,
                updatedAt = 300,
                draftText = "Stale draft",
                draftAttachments = "[]",
                draftUpdatedAt = 2,
                conversationMode = ConversationMode.COMBINED,
                combinedPrimaryUid = "c"
            )

            val saved = dao.configureEmptyChat(stale, mapOf("b" to "b-model", "c" to "c-model"))

            val expected = current.copy(
                enabledPlatform = listOf("b", "c"),
                activePlatform = listOf("b", "c"),
                conversationMode = ConversationMode.COMBINED,
                combinedPrimaryUid = "c",
                updatedAt = 300
            )
            assertEquals(expected, saved)
            assertEquals(expected, dao.getChatRoom(current.id))
            assertEquals(mapOf("b" to "b-model", "c" to "c-model"), dao.getModels(current.id).associate { it.platformUid to it.model })
            assertFalse(dao.hasAcceptedChatMessages(current.id))
        } finally {
            db.close()
        }
    }

    @Test fun autosavedDraftAcceptsPrivacyUpgradeAndIgnoresStaleDowngrade() = runBlocking {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val draft = dao.configureEmptyChat(ChatRoomV2(title = "Autosaved", draftText = "Keep locally"), emptyMap())
            val locked = dao.configureEmptyChat(draft.copy(privacyModeLocked = true), emptyMap())
            assertTrue(locked.privacyModeLocked)
            assertEquals(locked, dao.getChatRoom(draft.id))
            val stale = dao.configureEmptyChat(draft.copy(activePlatform = listOf("b")), emptyMap())
            assertTrue(stale.privacyModeLocked)
            assertEquals(stale, dao.getChatRoom(draft.id))
            assertEquals(draft.draftText, stale.draftText)
            assertFalse(stale.isTemporary)
            assertFalse(dao.hasAcceptedChatMessages(draft.id))
        } finally {
            db.close()
        }
    }

    @Test fun acceptedUserMessagePreventsConfigurationAndKeepsEveryStoredRow() = runBlocking {
        assertAcceptedMessageRejectsConfiguration(platformUid = null)
    }

    @Test fun acceptedAssistantMessageAlsoPreventsConfigurationWithoutAUserRow() = runBlocking {
        assertAcceptedMessageRejectsConfiguration(platformUid = "a")
    }

    @Test fun missingDraftIsNotRecreatedAndIncompleteProfileSelectionRemainsAllowed() = runBlocking {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val missing = runCatching { dao.configureEmptyChat(ChatRoomV2(id = 99, title = "Missing"), emptyMap()) }
            assertTrue(missing.exceptionOrNull() is IllegalArgumentException)
            assertEquals(0, roomCount(db))

            val saved = dao.configureEmptyChat(ChatRoomV2(title = "Draft without a configured profile", draftText = "Keep my question"), mapOf("unused" to "unused-model"))

            assertTrue(saved.id > 0)
            assertEquals("Keep my question", saved.draftText)
            assertTrue(saved.enabledPlatform.isEmpty())
            assertTrue(saved.activePlatform.isEmpty())
            assertTrue(dao.getModels(saved.id).isEmpty())
            assertFalse(dao.hasAcceptedChatMessages(saved.id))
        } finally {
            db.close()
        }
    }

    @Test fun modelWriteFailureRollsBackExistingDraftConfigurationAndEarlierModelWrites() = runBlocking {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val current = privateDraft()
            val originalModel = ChatPlatformModelV2(current.id, "a", "original-model", updatedAt = 100)
            dao.insertChatRoom(current)
            dao.upsertModels(listOf(originalModel))
            rejectBlockedModelWrites(db)

            val result = runCatching {
                dao.configureEmptyChat(
                    current.copy(enabledPlatform = listOf("b", "blocked"), activePlatform = listOf("b", "blocked"), updatedAt = 500),
                    linkedMapOf("b" to "new-model", "blocked" to "rejected-model")
                )
            }

            assertNotNull(result.exceptionOrNull())
            assertEquals(current, dao.getChatRoom(current.id))
            assertEquals(listOf(originalModel), dao.getModels(current.id))
            assertFalse(dao.hasAcceptedChatMessages(current.id))
        } finally {
            db.close()
        }
    }

    @Test fun modelWriteFailureDoesNotLeaveAnOrphanNewDraft() = runBlocking {
        val db = database()
        try {
            rejectBlockedModelWrites(db)
            val result = runCatching {
                db.agentPersistenceDao().configureEmptyChat(
                    privateDraft().copy(id = 0, enabledPlatform = listOf("blocked"), activePlatform = listOf("blocked")),
                    mapOf("blocked" to "rejected-model")
                )
            }

            assertNotNull(result.exceptionOrNull())
            assertEquals(0, roomCount(db))
        } finally {
            db.close()
        }
    }

    private suspend fun assertAcceptedMessageRejectsConfiguration(platformUid: String?) {
        val db = database()
        try {
            val dao = db.agentPersistenceDao()
            val current = privateDraft()
            val originalModel = ChatPlatformModelV2(current.id, "a", "original-model", updatedAt = 100)
            val message = MessageV2(id = 8, chatId = current.id, content = "Accepted content", platformType = platformUid)
            dao.insertChatRoom(current)
            dao.upsertModels(listOf(originalModel))
            dao.insertMessage(message)

            val result = runCatching {
                dao.configureEmptyChat(
                    current.copy(enabledPlatform = listOf("b"), activePlatform = listOf("b"), draftText = null, privacyModeEnabled = false, privacyModeLocked = false),
                    mapOf("b" to "replacement-model")
                )
            }

            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
            assertEquals(current, dao.getChatRoom(current.id))
            assertEquals(listOf(originalModel), dao.getModels(current.id))
            assertEquals(listOf(message), dao.rawGetMessages(current.id))
            assertTrue(dao.hasAcceptedChatMessages(current.id))
        } finally {
            db.close()
        }
    }

    private fun privateDraft() = ChatRoomV2(
        id = 7,
        title = "A retained custom title",
        enabledPlatform = listOf("a"),
        createdAt = 100,
        updatedAt = 200,
        isFavorite = true,
        isArchived = true,
        draftText = "The newest unsent question",
        draftAttachments = "[{\"id\":\"retained-attachment\",\"text\":\"retained extracted content\"}]",
        lastShareToken = "retained-share-token",
        draftUpdatedAt = 201,
        isTitleCustomized = true,
        isTemporary = true,
        parentChatId = 4,
        branchMessageId = 5,
        privacyModeEnabled = true,
        privacyModeLocked = true
    )

    private fun database() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()

    private fun roomCount(db: ChatDatabaseV2): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM chats_v2").use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private fun rejectBlockedModelWrites(db: ChatDatabaseV2) {
        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER reject_startup_model BEFORE INSERT ON chat_platform_model_v2
            WHEN NEW.platform_uid = 'blocked'
            BEGIN SELECT RAISE(ABORT, 'Rejected test model'); END
            """.trimIndent()
        )
    }
}
