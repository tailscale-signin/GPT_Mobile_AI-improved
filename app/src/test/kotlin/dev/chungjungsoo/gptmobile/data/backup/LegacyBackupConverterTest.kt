package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LegacyBackupConverterTest {
    private val password = "test-password"

    @Test
    fun oldestPasswordProtectedMessagesMayOmitNullableFieldsButStillRequireAuthentication() {
        val text = "çã 漢字 🏔".repeat(3_000)
        val bytes = passwordFile(
            """{"version":1,"chatRooms":[{"id":3,"title":"Legacy"}],"messages":[{"id":4,"chatId":3,"content":"$text"}]}"""
        )
        assertThrows(AEADBadTagException::class.java) { LegacyBackupConverter.decode(bytes.inputStream(), 2, null) }
        val decoded = LegacyBackupConverter.decode(bytes.inputStream(), 2, "short")
        assertEquals(setOf(CompleteBackupSection.CONVERSATIONS), decoded.available.sections)
        assertTrue(decoded.snapshotSelection.sections.isEmpty())
        val message = decoded.history.messages.single()
        assertNull(message.platformType)
        assertEquals(text, message.content)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { LegacyBackupConverter.decode(bytes.inputStream(), 2, "short") }
    }

    @Test
    fun invalidVersionMissingRequiredContentAndOrphanDatabaseRowsAreRejectedAtPreview() {
        for (json in listOf(
            """{"version":3}""",
            """{"version":1,"chatRooms":[{"id":1,"title":"A"}],"messages":[{"id":2,"chatId":1}]}""",
            """{"version":1,"messages":[{"id":2,"chatId":1,"content":"orphan"}]}"""
        )) {
            val bytes = passwordFile(json)
            assertThrows(IllegalArgumentException::class.java) { LegacyBackupConverter.decode(bytes.inputStream(), 2, "short") }
        }
    }

    @Test
    fun userExportsPreserveOwnedMessagesAcrossBatchesAndSkipOnlyMissingOrTemporaryRooms() = runBlocking {
        val data = UserBackupData(
            chatRooms = listOf(ChatRoomV2(1, "Save", lastShareToken = "device-local"), ChatRoomV2(2, "Temporary", isTemporary = true)),
            messages = (1..259).map { id -> MessageV2(id = id, chatId = if (id > 257) id - 256 else 1, content = "item $id", platformType = null) },
            models = (1..3).map { ChatPlatformModelV2(it, "test", "model") },
            messageGroups = mapOf(1 to "Saved", 258 to "Temporary", 259 to "Orphan")
        )
        val bytes = ByteArrayOutputStream().also { AppBackupCrypto.encryptUserBackup(data, it, password) }
        val decoded = LegacyBackupConverter.decode(bytes.toByteArray().inputStream(), 3, password)
        assertEquals(2, decoded.skippedChatCount)
        assertEquals(mapOf(1 to "Saved"), decoded.history.messageGroups)
        assertEquals(setOf(CompleteBackupSection.SETTINGS, CompleteBackupSection.CONVERSATIONS), decoded.available.sections)
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val manifest = LegacyBackupConverter.convert(decoded, database, emptyMap(), emptyMap(), emptyMap())
            assertEquals(decoded.available.sections.map { it.name }.toSet(), manifest.sections)
            val room = database.chatRoomDao().getChatRooms().single()
            assertEquals(1, room.id)
            assertNull(room.lastShareToken)
            assertEquals((1..257).toList(), database.messageDao().getMessageList().map { it.id })
            assertEquals(1, database.chatPlatformModelDao().getChatPlatformModels().single().chatId)
        } finally {
            database.close()
        }
    }

    @Test
    fun exportingModelChoicesWithoutHistoryDoesNotAuthorizeReplacingChats() {
        val data = UserBackupData(
            platforms = listOf(PlatformV2(uid = "profile", name = "Model")),
            models = listOf(ChatPlatformModelV2(17, "profile", "model"))
        )
        val bytes = ByteArrayOutputStream().also { AppBackupCrypto.encryptUserBackup(data, it, password) }
        val decoded = LegacyBackupConverter.decode(bytes.toByteArray().inputStream(), 3, password)
        assertEquals(setOf(CompleteBackupSection.PLATFORMS), decoded.available.sections)
        assertTrue(decoded.history.chatPlatformModels.isEmpty())
    }

    @Test
    fun configurationPreviewMatchesCredentialAndMergeSelections() = runBlocking {
        val connection = ToolConnection("conn", "Test", "test", "MCP", null, "BEARER", null, null)
        val data = ConfigBackupPayload(
            platforms = listOf(PlatformV2(uid = "profile", name = "Imported")),
            toolConnections = listOf(ToolConnectionWithCredential(connection, "fixture")),
            uiPreferences = UiPreferencesBackupDto(themeMode = 1)
        )
        val bytes = ByteArrayOutputStream().also { AppBackupCrypto.encryptConfig(data, it, password) }
        val decoded = LegacyBackupConverter.decode(bytes.toByteArray().inputStream(), 1, password)
        assertEquals(setOf(CompleteBackupSection.TOOLS, CompleteBackupSection.PLATFORMS, CompleteBackupSection.CREDENTIALS, CompleteBackupSection.SETTINGS), decoded.available.sections)
        assertEquals(decoded.available, decoded.snapshotSelection)
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            database.platformDao().addPlatform(PlatformV2(uid = "current", name = "Existing"))
            val manifest = LegacyBackupConverter.convert(decoded, database, emptyMap(), emptyMap(), mapOf("other" to "MQ=="))
            assertEquals(decoded.available.sections.map { it.name }.toSet(), manifest.sections)
            assertEquals(setOf("other", "connection_conn"), manifest.secrets.keys)
            assertEquals("1", manifest.preferences.getValue("theme_mode").value)
            assertEquals(DynamicTheme.OFF.ordinal.toString(), manifest.preferences.getValue("dynamic_mode").value)
            assertEquals(setOf("current", "profile"), database.platformDao().getPlatforms().map { it.uid }.toSet())
        } finally {
            database.close()
        }
    }

    @Test
    fun favouritesIdentifyExistingRowsWithoutBuildingAReplacementHistory() {
        val data = FavoritesBackupPayload(favoriteIds = listOf(11, -1, 12, 11))
        val bytes = ByteArrayOutputStream().also { AppBackupCrypto.encryptFavorites(data, it, password) }
        val decoded = LegacyBackupConverter.decode(bytes.toByteArray().inputStream(), 4, password)
        assertEquals(listOf(11, 12), decoded.favoriteIds)
        assertTrue(decoded.available.includes(CompleteBackupSection.CONVERSATIONS))
        assertFalse(decoded.snapshotSelection.includes(CompleteBackupSection.CONVERSATIONS))
    }

    @Test
    fun favouritesRespectMessageIdentityAndKeepExistingGroups() = runBlocking {
        val data = FavoritesBackupPayload(
            favoriteIds = listOf(10, 11, 12, 13),
            favoriteMessages = (10..13).map { FavoriteItemBackupDto(it, 1, "saved") },
            favoriteGroups = listOf("Incoming"),
            messageGroups = (10..13).associateWith { "Incoming" }
        )
        val bytes = ByteArrayOutputStream().also { AppBackupCrypto.encryptFavorites(data, it, password) }
        val decoded = LegacyBackupConverter.decode(bytes.toByteArray().inputStream(), 4, password)
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        val snapshot = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            database.chatRoomDao().addChatRoom(ChatRoomV2(1, "One"))
            database.chatRoomDao().addChatRoom(ChatRoomV2(2, "Two"))
            database.messageDao().addMessages(
                MessageV2(id = 10, chatId = 1, content = "saved", platformType = null),
                MessageV2(id = 11, chatId = 1, content = "another", platformType = null),
                MessageV2(id = 12, chatId = 2, content = "saved", platformType = null)
            )
            val matched = decoded.matchFavorites(database)
            assertEquals(listOf(10), matched.favoriteIds)
            val current = mapOf(
                "favorite_groups_json" to BackupValue("string", """["Current"]"""),
                "favorite_message_groups_json" to BackupValue("string", """{"12":"Current"}""")
            )
            val metadata = LegacyBackupConverter.convert(matched, snapshot, current, emptyMap(), emptyMap())
            assertEquals("""["Current","Incoming"]""", metadata.preferences.getValue("favorite_groups_json").value)
            assertEquals("""{"12":"Current","10":"Incoming"}""", metadata.preferences.getValue("favorite_message_groups_json").value)
            assertFalse(database.messageDao().message(10)!!.isFavorite)
        } finally {
            database.close()
            snapshot.close()
        }
    }

    @Test
    fun originalJsonAndGzipHaveStrictEnvelopesAndNeverRestoreCredentials() {
        val data = """
            {"version":1,"exportedAt":100,"chatRooms":[{"id":5,"title":"Stored"}],
             "messages":[{"id":6,"chatId":5,"content":"Olá","platformType":null}],
             "platforms":[{"uid":"old","name":"Old","token":"only-in-input","secretRef":"existing","enabled":true}],
             "toolConnections":[{"connectionUid":"server","alias":"test","name":"test","type":"MCP",
                "endpointUrl":"https://example.invalid/?key=demo","authType":"API_KEY","secretRef":"existing","oauthClientId":null}],
             "models":[],"localModels":[]}
        """.trimIndent().encodeToByteArray()
        val compressed = ByteArrayOutputStream().also { GZIPOutputStream(it).use { out -> out.write(data) } }.toByteArray()
        listOf(data, compressed).forEach { bytes ->
            assertTrue(LegacyBackupConverter.isPlainUserBackup(bytes.take(9).toByteArray()))
            val decoded = LegacyBackupConverter.decodePlainUserBackup(bytes.inputStream())
            assertEquals("Olá", decoded.history.messages.single().content)
            assertFalse(decoded.available.includes(CompleteBackupSection.CREDENTIALS))
            val profile = decoded.config.platforms.single()
            assertNull(profile.secretRef)
            assertNull(profile.token)
            assertFalse(profile.enabled)
            val tool = decoded.config.toolConnections.single().connection
            assertNull(tool.secretRef)
            assertNull(tool.endpointUrl)
            assertEquals("READ_ONLY", tool.toolPolicy)
        }
        assertTrue(compressed.size < data.size - 1)
        assertThrows(IllegalArgumentException::class.java) {
            LegacyBackupConverter.decodePlainUserBackup(compressed.inputStream(), data.size - 1)
        }
        assertThrows(java.io.IOException::class.java) {
            LegacyBackupConverter.decodePlainUserBackup(compressed.copyOf(compressed.size - 2).inputStream())
        }
        assertThrows(IllegalStateException::class.java) {
            LegacyBackupConverter.decodePlainUserBackup("""{"version":1,"chatRooms":[],"messages":[]}""".byteInputStream())
        }
    }

    @Test
    fun originalRowsWithRetiredFieldsAndOmittedNullsStillRequireAnIntactEnvelope() {
        val row = """{"id":6,"chatId":5,"content":"Olá","files":"old-photo.jpg"}"""
        val text = "\uFEFF  \r\n" + """
            {"version":1,"exportedAt":123,"chatRooms":[{"id":5,"title":"Stored"}],
            "messages":[$row],"platforms":[],"models":[],"toolConnections":[],"localModels":[]}
        """.trimIndent()
        val bytes = text.encodeToByteArray()
        val compressed = ByteArrayOutputStream().also { GZIPOutputStream(it).use { out -> out.write(bytes) } }.toByteArray()
        for (source in listOf(bytes, compressed)) {
            assertTrue(LegacyBackupConverter.isPlainUserBackup(source.copyOf(9)))
            val message = LegacyBackupConverter.decodePlainUserBackup(source.inputStream()).history.messages.single()
            assertEquals("Olá", message.content)
            assertNull(message.platformType)
            assertTrue(message.attachments.isEmpty())
        }
        assertThrows(IllegalStateException::class.java) {
            LegacyBackupConverter.decodePlainUserBackup(text.replace(""""models":[],""", "").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            LegacyBackupConverter.decodePlainUserBackup(text.replace(row, "$row,$row").byteInputStream())
        }
    }

    @Test
    fun oldUnsectionedArchivesCannotReplaceUnrelatedModernData() {
        val manifest = CompleteBackupManifest(version = 1, files = mapOf("database.sqlite" to 100L))
        val upgraded = LegacyBackupConverter.upgrade(manifest)
        assertEquals(setOf("CONVERSATIONS", "PLATFORMS", "TOOLS", "AGENT_HISTORY"), upgraded.sections)
        val withMedia = LegacyBackupConverter.upgrade(
            manifest.copy(
                files = manifest.files + mapOf("internal/photos/a" to 8L, "external/models/a" to 52L),
                preferences = mapOf("theme" to BackupValue("int", "1")),
                secrets = mapOf("token" to "MQ==")
            )
        )
        assertEquals(upgraded.sections + setOf("SETTINGS", "CREDENTIALS", "LOCAL_MODELS", "ATTACHMENTS"), withMedia.sections)
        assertThrows(IllegalArgumentException::class.java) {
            LegacyBackupConverter.upgrade(manifest.copy(version = 2, sections = setOf("unrecognized")))
        }
    }

    /** Test-only writer for the first, optional-password GPTBKUP format. */
    private fun passwordFile(json: String): ByteArray {
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12).also(java.security.SecureRandom()::nextBytes)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec("short".toCharArray(), salt, 65_536, 256))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.encoded, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(byteArrayOf(2))
        val encrypted = cipher.doFinal(json.encodeToByteArray())
        return ByteBuffer.allocate(41 + encrypted.size).put("GPTBKUP".encodeToByteArray()).put(1).put(2)
            .put(salt).put(iv).putInt(encrypted.size).put(encrypted).array()
    }
}
