package dev.chungjungsoo.gptmobile.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSourceImpl
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Exercise the same reviewed restore on host SQLite and the installed SQLCipher engine. */
internal suspend fun verifyDebugOffRestore(
    context: Context,
    database: ChatDatabaseV2,
    preferences: DataStore<Preferences>,
    vault: SecretVault,
    manager: CompleteBackupManager,
    publishDebugChoice: (Boolean) -> Unit = {}
) {
    val settings = SettingDataSourceImpl(preferences)
    val theme = intPreferencesKey("theme_mode")
    val selection = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS, CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS))
    val folder = File(context.cacheDir, "debug-restore-${UUID.randomUUID()}").apply { check(mkdir()) }
    val internalLog = File(context.filesDir, "diagnostics/current.log").apply { parentFile!!.mkdirs() }
    val externalLog = File(requireNotNull(context.getExternalFilesDir(null)), "diagnostics/current.log").apply { parentFile!!.mkdirs() }
    val sourceReport = File(context.filesDir, "attachments/restore-report.txt").apply { parentFile!!.mkdirs() }
    var restoredReport: File? = null
    val password = "test-password"
    try {
        internalLog.writeText("Source internal log")
        externalLog.writeText("Source external log")
        sourceReport.writeText("Saved attached report")
        settings.updateDebugMode(true)
        publishDebugChoice(true)
        assertTrue(settings.getDebugMode())
        preferences.edit { it[theme] = 2 }
        val chats = database.chatRoomDao()
        val messages = database.messageDao()
        val savedDraft = ChatRoomV2(id = 6, title = "Draft", draftText = "Unsent text")
        chats.addChatRoom(savedDraft)
        chats.addChatRoom(ChatRoomV2(id = 7, title = "Saved"))
        messages.insertMessageList(
            (1..257).map { id ->
                MessageV2(
                    id = id,
                    chatId = 7,
                    content = "savedtoken $id",
                    platformType = "profile",
                    attachments = if (id == 1) listOf(ChatAttachment(sourceReport.absolutePath, "", "Attached report", "text/plain", sourceReport.length())) else emptyList(),
                    revisions = listOf(AssistantRevision(content = "revisiontoken $id", createdAt = id.toLong()))
                )
            }
        )
        // Debug Mode can save more than Android's SQLite reads in one step. The app's own
        // database stores such a record, so its backup has to return it as well.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) " +
                "VALUES ('large', 'context', 'Large', replace(hex(zeroblob(2500000)), '0', 'd'), 7, NULL, 1, 1)"
        )
        fun largeRecord() = database.openHelper.readableDatabase.query("SELECT length(payload) FROM workspace_records WHERE id = 'large'").use { if (it.moveToFirst()) it.getInt(0) else 0 }
        fun debugRecord() = database.openHelper.readableDatabase.query("SELECT length(payload) FROM workspace_records WHERE id = 'captured-debug'").use { if (it.moveToFirst()) it.getInt(0) else 0 }
        assertEquals(5_000_000, largeRecord())
        val capturedDebugSql = "INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) " +
            "VALUES ('captured-debug', 'debug_request', 'Captured request', replace(hex(zeroblob(1500000)), '0', 'd'), 7, NULL, 1, 1)"
        database.openHelper.writableDatabase.execSQL(capturedDebugSql)
        // Include stale pins for both an existing draft and the next unallocated ID.
        settings.mutateFeatureSettings { it.copy(gatewayExclusiveChats = mapOf(6 to "stale", 7 to "history", 8 to "deleted")) }
        val current = File(folder, "current.gptbackup")
        val saved = manager.backup(Uri.fromFile(current), selection, password)
        assertTrue(saved.message, saved.success)
        assertEquals("Export must leave the source capture intact", 3_000_000, debugRecord())

        // Keep the current export intact. Also reproduce older archives that carried
        // both the debug switch and log permissions through password verification.
        val plain = File(folder, "plain.zip")
        current.inputStream().use { CompleteBackupCrypto.decrypt(it, plain, password) }
        val stage = File(folder, "snapshot").apply { check(mkdir()) }
        val manifest = CompleteBackupArchive.read(plain, stage, Long.MAX_VALUE)
        assertFalse("debug_mode" in manifest.preferences)
        assertFalse("app_diagnostics" in manifest.sharedPreferences)
        assertFalse(manifest.files.keys.any(CompleteBackupFiles::isLocalDiagnosticPath))
        val reportPath = manifest.files.keys.single { it.startsWith("internal/attachments/") }
        val report = File(context.filesDir, reportPath.removePrefix("internal/")).also { restoredReport = it }
        // Older archives carried ordinary debug history as well as the local log files.
        // Exercise a capture larger than Android's CursorWindow through real SQLCipher.
        SQLiteDatabase.openDatabase(File(stage, "database.sqlite").absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { source ->
            source.rawQuery("SELECT COUNT(*) FROM workspace_records WHERE kind = 'debug_request'", null).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals(0, rows.getInt(0))
            }
            source.execSQL(capturedDebugSql)
        }
        val archivedLogs = listOf("internal/diagnostics/current.log", "external/diagnostics/current.log")
        archivedLogs.forEach { path ->
            File(stage, path).apply { parentFile!!.mkdirs() }.writeText("Archived debug log")
        }
        val enabled = BackupValue("boolean", "true")
        val old = manifest.copy(
            preferences = manifest.preferences + ("debug_mode" to enabled),
            sharedPreferences = manifest.sharedPreferences + ("app_diagnostics" to mapOf("tracking" to enabled)),
            files = (manifest.files.keys + archivedLogs).associateWith { File(stage, it).length() }
        )
        CompleteBackupArchive.write(plain, old, old.files.keys.associateWith { File(stage, it) })
        val legacy = File(folder, "legacy.gptbackup")
        legacy.outputStream().use { CompleteBackupCrypto.encrypt(plain, it, password) }

        settings.updateDebugMode(false)
        publishDebugChoice(false)
        val logs = context.getSharedPreferences("app_diagnostics", Context.MODE_PRIVATE)
        check(logs.edit().putBoolean("tracking", false).commit())
        for (archive in listOf(current, legacy)) {
            val originalArchive = archive.readBytes()
            internalLog.writeText("Current internal log")
            externalLog.writeText("Current external log")
            report.writeText("Current attached report")
            preferences.edit { it[theme] = 1 }
            chats.updateTitle(7, "Current", true)
            database.openHelper.writableDatabase.execSQL("DELETE FROM workspace_records WHERE id IN ('large', 'captured-debug')")
            messages.addMessages(MessageV2(id = 258, chatId = 7, content = "currenttoken", platformType = null))
            val uri = Uri.fromFile(archive)
            val preview = withTimeout(60_000L) { manager.previewRestore(uri, password) }
            assertFalse(settings.getDebugMode())
            assertFalse(LocalDiagnosticsPolicy.enabled)
            assertEquals("Current attached report", report.readText())
            assertEquals("Current internal log", internalLog.readText())
            assertEquals("Current external log", externalLog.readText())
            if (archive == legacy) {
                assertTrue(preview.notices.any { it.section == CompleteBackupSection.ATTACHMENTS && "2 old diagnostic log files" in it.text })
            }
            val before = manager.lastCommittedRestoreIdentity()
            if (archive == legacy) {
                var cleared = 0L
                val interrupted = withTimeout(60_000L) {
                    manager.restoreReviewedWithProgress(uri, password, selection, null, preview) { progress ->
                        if (progress.messagesCleared > 0) {
                            cleared = progress.messagesCleared
                            error("Stop after one page")
                        }
                    }
                }
                assertEquals("Restore failed before the injected interruption", 128L, cleared)
                assertFalse(interrupted.success)
                assertEquals(setOf(6, 7), chats.getChatRooms().map { it.id }.toSet())
                assertEquals(savedDraft.draftText, chats.getChatRoom(6)?.draftText)
                assertEquals("Current", chats.getChatRoom(7)?.title)
                assertEquals(258, messages.loadMessages(7).size)
                assertEquals(listOf(7), messages.searchMessagesFts("currenttoken"))
                assertEquals(1, preferences.data.first()[theme])
                assertFalse(settings.getDebugMode())
                assertNull(RestoreStoreJournal(vault).read())
                assertEquals(before, manager.lastCommittedRestoreIdentity())

                // Fail after file installation so recovery uses the persisted file journal.
                // Appended local logs must survive both that rollback and the later restore.
                var installed = false
                val interruptedFiles = withTimeout(60_000L) {
                    manager.restoreReviewedWithProgress(uri, password, selection, null, preview) { update ->
                        if (update.phase == RestorePhase.SETTINGS) {
                            assertEquals("Saved attached report", report.readText())
                            internalLog.appendText("\nLogged before rollback")
                            externalLog.appendText("\nLogged before rollback")
                            installed = true
                            error("Stop after installing attachments")
                        }
                    }
                }
                assertTrue("The restore must reach installed attachments", installed)
                assertFalse(interruptedFiles.success)
                assertEquals("Current attached report", report.readText())
                assertEquals("Current internal log\nLogged before rollback", internalLog.readText())
                assertEquals("Current external log\nLogged before rollback", externalLog.readText())
                assertEquals("Current", chats.getChatRoom(7)?.title)
                assertEquals(258, messages.loadMessages(7).size)
                assertEquals(0, debugRecord())
                assertEquals(1, preferences.data.first()[theme])
                assertFalse(settings.getDebugMode())
                assertNull(RestoreStoreJournal(vault).read())
                assertEquals(before, manager.lastCommittedRestoreIdentity())
            }

            val progress = mutableListOf<RestoreProgress>()
            val result = withTimeout(60_000L) {
                manager.restoreReviewedWithProgress(uri, password, selection, null, preview) {
                    assertFalse("Debug enabled during ${it.phase}", LocalDiagnosticsPolicy.enabled)
                    if (it.phase == RestorePhase.FILES) {
                        internalLog.appendText("\nLogged during restore")
                        externalLog.appendText("\nLogged during restore")
                    }
                    progress.add(it)
                }
            }
            assertTrue("${archive.name} ${result.message}", result.success)
            assertEquals(mapOf(7 to "history"), settings.getFeatureSettings().gatewayExclusiveChats)
            assertEquals(128L, progress.first { it.messagesCleared > 0 }.messagesCleared)
            assertTrue(progress.any { it.phase == RestorePhase.APPLYING && it.rowsCopied >= 258L })
            assertTrue(progress.any { it.phase == RestorePhase.COMMITTING })
            assertEquals(RestorePhase.FINALIZING, progress.last().phase)
            assertTrue(before != manager.lastCommittedRestoreIdentity())
            assertEquals(setOf(6, 7), chats.getChatRooms().map { it.id }.toSet())
            assertEquals(savedDraft.draftText, chats.getChatRoom(6)?.draftText)
            assertEquals("Saved", chats.getChatRoom(7)?.title)
            assertEquals(5_000_000, largeRecord())
            assertEquals(if (archive == legacy) 3_000_000 else 0, debugRecord())
            val rollbackLog = if (archive == legacy) "\nLogged before rollback" else ""
            assertEquals("Current internal log$rollbackLog\nLogged during restore", internalLog.readText())
            assertEquals("Current external log$rollbackLog\nLogged during restore", externalLog.readText())
            assertEquals("Saved attached report", report.readText())
            // Android may expose filesDir under /data/user/0 while the restore target uses its canonical /data/data root.
            assertEquals(report.canonicalPath, messages.message(1)?.attachments?.single()?.localFilePath)
            assertTrue(progress.any { it.phase == RestorePhase.FILES })
            if (archive == legacy) preview.notices.forEach { assertTrue(result.message, it.text in result.message) }
            assertEquals(257, messages.loadMessages(7).size)
            assertEquals("revisiontoken 257", messages.message(257)?.revisions?.single()?.content)
            assertTrue(messages.searchMessagesFts("currenttoken").isEmpty())
            assertEquals(listOf(7), messages.searchMessagesFts("savedtoken"))
            assertEquals(listOf(7), messages.searchMessagesFts("revisiontoken"))
            assertEquals(2, preferences.data.first()[theme])
            assertFalse(settings.observeDebugMode().first())
            assertFalse(LocalDiagnosticsPolicy.enabled)
            assertFalse(logs.getBoolean("tracking", false))
            assertNull(RestoreStoreJournal(vault).read())
            assertArrayEquals("Restoring must not rewrite the source archive", originalArchive, archive.readBytes())
        }

        // Simulate a device that already reused the stale ID before upgrading.
        val draft = ChatRoomV2(title = "First remote chat", enabledPlatform = listOf("remote"), draftText = "Keep my draft")
        val first = chats.addChatRoom(draft).toInt()
        val gateway = chats.addChatRoom(draft.copy(conversationMode = ConversationMode.GATEWAY)).toInt()
        val second = chats.addChatRoom(draft).toInt()
        settings.mutateFeatureSettings {
            it.copy(gatewayExclusiveChats = it.gatewayExclusiveChats + mapOf(first to "deleted", gateway to "real"))
        }
        repeat(2) {
            manager.recoverAtStartup()
            val pins = settings.getFeatureSettings().gatewayExclusiveChats
            assertEquals(mapOf(7 to "history", gateway to "real"), pins)
            assertFalse(first in pins || second in pins)
            assertEquals(draft.copy(id = first), chats.getChatRoom(first))
            assertEquals(257, messages.loadMessages(7).size)
        }
    } finally {
        folder.deleteRecursively()
        internalLog.delete()
        externalLog.delete()
        sourceReport.delete()
        restoredReport?.delete()
    }
}
