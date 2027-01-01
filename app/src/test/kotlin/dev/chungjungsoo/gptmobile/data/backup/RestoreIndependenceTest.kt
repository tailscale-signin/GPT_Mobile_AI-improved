package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dev.chungjungsoo.gptmobile.data.benchmark.BENCHMARK_BACKUP_RETAINED_NOTICE
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringLane
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.database.AgentToolBindingDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevisionListConverter
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Chats must come back whatever else is in the backup, with Debug Mode on or off. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RestoreIndependenceTest {
    private lateinit var context: Context
    private lateinit var database: ChatDatabaseV2
    private lateinit var benchmarks: BenchmarkStore
    private lateinit var manager: CompleteBackupManager
    private lateinit var preferences: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = MemoryVault()
    private val previousDebug = LocalDiagnosticsPolicy.enabled
    private val chats = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS))

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        database = Room.databaseBuilder(context, ChatDatabaseV2::class.java, "independent-${UUID.randomUUID()}.db")
            .addCallback(AgentToolBindingDatabase.callback)
            .addCallback(dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchDatabase.callback)
            .build()
        preferences = PreferenceDataStoreFactory.create(scope = scope) { File(context.cacheDir, "${UUID.randomUUID()}.preferences_pb") }
        benchmarks = BenchmarkStore(context)
        val legacy = mockk<AppBackupManager>(relaxed = true)
        coEvery { legacy.getBackupStatus() } returns BackupStatus()
        manager = CompleteBackupManager(context, database, preferences, vault, mockk<SettingRepository>(relaxed = true), legacy, benchmarkStore = benchmarks)
    }

    @After
    fun cleanup() {
        LocalDiagnosticsPolicy.setEnabled(previousDebug)
        database.close()
        benchmarks.close()
        scope.cancel()
    }

    @Test
    fun rowsLargerThanTheReadWindowAreCopiedExactly() = withPlainDatabases { source, target ->
        val create = "CREATE TABLE records (id TEXT PRIMARY KEY, body TEXT, bytes BLOB, count INTEGER, ratio REAL)"
        source.execSQL(create)
        target.execSQL(create)
        val longText = "Zażółć 🙂 ".repeat(420_000)
        val blob = ByteArray(3_000_001) { (it * 31).toByte() }
        source.execSQL("INSERT INTO records VALUES ('large', ?, ?, ?, ?)", arrayOf(longText, blob, Long.MIN_VALUE, 0.1))
        repeat(300) { source.execSQL("INSERT INTO records VALUES (?, ?, NULL, ?, NULL)", arrayOf<Any>("row-$it", "short $it", it.toLong())) }
        source.execSQL("INSERT INTO records VALUES ('empty', '', ?, NULL, NULL)", arrayOf(ByteArray(0)))
        // This is what stopped the old restore: Android cannot read such a row in one step.
        assertTrue(runCatching { source.query("SELECT * FROM records").use { it.count } }.exceptionOrNull() is SQLiteBlobTooBigException)

        var copied = 0
        BackupRows.copy(source, "records", listOf("id", "body", "bytes", "count", "ratio").map { BackupRows.Column(it) }, BackupRows.target(target)) { copied += it }

        assertEquals(302, copied)
        assertEquals(longText, BackupRows.text(target, "records", "body", "id", "large"))
        target.query("SELECT typeof(body), typeof(bytes), count, ratio, length(bytes) FROM records WHERE id='large'").use {
            assertTrue(it.moveToFirst())
            assertEquals("text", it.getString(0))
            assertEquals("blob", it.getString(1))
            assertEquals(Long.MIN_VALUE, it.getLong(2))
            assertEquals(0.1, it.getDouble(3), 0.0)
            assertEquals(blob.size, it.getInt(4))
        }
        target.query("SELECT substr(bytes, 2999001, 1001) FROM records WHERE id='large'").use {
            it.moveToFirst()
            assertArrayEquals(blob.copyOfRange(2_999_000, 3_000_001), it.getBlob(0))
        }
        target.query("SELECT typeof(body), body, typeof(bytes), count FROM records WHERE id='empty'").use {
            it.moveToFirst()
            assertEquals("text", it.getString(0))
            assertEquals("", it.getString(1))
            assertEquals("blob", it.getString(2))
            assertTrue(it.isNull(3))
        }
        target.query("SELECT body, bytes, count, ratio FROM records WHERE id='row-299'").use {
            it.moveToFirst()
            assertEquals("short 299", it.getString(0))
            assertTrue(it.isNull(1))
            assertEquals(299L, it.getLong(2))
            assertTrue(it.isNull(3))
        }
    }

    @Test
    fun pagesNeverExceedTheLimitAndKeepEveryRowInOrder() {
        val limit = BackupRows.PAGE_BYTES
        val sizes = listOf(0L, limit, 1L, limit - 1L, 1L, limit + 1L, 0L, limit * 9, 5L).mapIndexed { index, size -> index.toLong() to size }
        val pages = BackupRows.pages(sizes)
        assertEquals(sizes, pages.flatten())
        assertTrue(pages.all { page -> page.size == 1 || page.sumOf { it.second } <= limit })
        assertTrue(BackupRows.pages(emptyList()).isEmpty())
    }

    @Test
    fun aBackupMadeWithDebugModeOnRestoresWithDebugModeOff() = runBlocking {
        val debug = booleanPreferencesKey("debug_mode")
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS, CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.STATISTICS))
        for (saved in listOf(true, false)) {
            for (current in listOf(false, true)) {
                debugMode(debug, saved)
                chat(7, "Saved")
                database.workspaceDao().save(WorkspaceRecord("context", "context", "Context", "small", 7, "run"))
                val archive = File(context.cacheDir, "debug-$saved-$current.gptbackup")
                val result = manager.backup(Uri.fromFile(archive), selection, encrypt = false)
                assertTrue(result.message, result.success)
                // Older versions also saved every request, with the whole conversation in it.
                if (saved) {
                    editDatabase(archive) {
                        it.execSQL(
                            "INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) " +
                                "VALUES ('request', 'debug_request', 'Assembled request', replace(hex(zeroblob(2500000)), '0', 'd'), 7, 'run', 1, 1)"
                        )
                    }
                }

                debugMode(debug, current)
                database.chatRoomDao().updateTitle(7, "Current", true)
                val uri = Uri.fromFile(archive)
                val preview = manager.previewRestore(uri)
                assertEquals(emptyList<RestoreNotice>(), preview.notices)
                val restored = manager.restoreReviewedWithProgress(uri, null, selection, null, preview) {}
                assertTrue("saved=$saved current=$current ${restored.message}", restored.success)
                assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
                assertEquals(current, preferences.data.first()[debug])
                assertEquals("Hello", database.messageDao().loadMessages(7).single().content)
                val expected = if (saved) listOf("context" to 5L, "request" to 5_000_000L) else listOf("context" to 5L)
                assertEquals(expected, records())
                database.openHelper.writableDatabase.execSQL("DELETE FROM chats_v2")
            }
        }
    }

    @Test
    fun managedDiagnosticFilesAreNotExtractedOrInstalledFromAnOldDebugBackup() = runBlocking {
        val debug = booleanPreferencesKey("debug_mode")
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.SETTINGS, CompleteBackupSection.ATTACHMENTS))
        debugMode(debug, true)
        chat(7, "Saved")
        val archive = File(context.cacheDir, "legacy-debug-files.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), selection, encrypt = false).success)
        val attached = "internal/attachments/diagnostics/report.txt"
        val diagnosticPaths = setOf("internal/diagnostics/current.log", "external/diagnostics/previous.log")
        editArchive(
            archive,
            header = {
                it.copy(
                    sections = it.sections + CompleteBackupSection.ATTACHMENTS.name,
                    preferences = it.preferences + (debug.name to BackupValue("boolean", "true"))
                )
            }
        ) { folder, manifest ->
            for (path in diagnosticPaths + attached) {
                File(folder, path).apply {
                    parentFile!!.mkdirs()
                    writeText(if (path == attached) "user attached report" else "archived diagnostic log")
                }
            }
            manifest.files.keys + diagnosticPaths + attached
        }
        val originalBytes = archive.readBytes()
        val internalLog = File(context.filesDir, "diagnostics/current.log").apply {
            parentFile!!.mkdirs()
            writeText("local log")
        }
        val externalLog = File(context.getExternalFilesDir(null), "diagnostics/previous.log").apply {
            parentFile!!.mkdirs()
            writeText("local previous log")
        }
        debugMode(debug, false)
        database.chatRoomDao().updateTitle(7, "Current", true)
        val uri = Uri.fromFile(archive)
        val preview = manager.previewRestore(uri)
        val notice = RestoreNotice(CompleteBackupSection.ATTACHMENTS, "2 old diagnostic log files were left out. Logs on this device were kept.")
        assertEquals(listOf(notice), preview.notices)
        assertEquals("Current", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("local log", internalLog.readText())
        val expectedBytes = CompleteBackupArchive.inspect(archive, Long.MAX_VALUE).files.filterKeys { it !in diagnosticPaths }.values.sum()
        val progress = mutableListOf<RestoreProgress>()

        val restored = manager.restoreReviewedWithProgress(uri, null, selection, null, preview) {
            progress += it
            if (it.phase == RestorePhase.FILES) internalLog.appendText(" while restoring")
        }

        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, notice.text in restored.message)
        assertEquals(expectedBytes, progress.last { it.phase == RestorePhase.EXTRACTING }.totalBytes)
        assertEquals("local log while restoring", internalLog.readText())
        assertEquals("local previous log", externalLog.readText())
        assertEquals("user attached report", File(context.filesDir, attached.removePrefix("internal/")).readText())
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("Hello", database.messageDao().loadMessages(7).single().content)
        assertEquals(false, preferences.data.first()[debug])
        assertArrayEquals(originalBytes, archive.readBytes())
    }

    @Test
    fun oversizedLegacyDebugCaptureIsReportedBeforeRestoringChatsAndOrdinaryDebugHistory() = runBlocking {
        val debug = booleanPreferencesKey("debug_mode")
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.SETTINGS))
        debugMode(debug, true)
        chat(7, "Saved")
        database.workspaceDao().save(WorkspaceRecord("context", "context", "Context", "small", 7, "run"))
        val archive = File(context.cacheDir, "oversized-debug.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), selection, encrypt = false).success)
        editDatabase(archive) { copy ->
            copy.execSQL(
                "INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) " +
                    "VALUES ('oversized', 'debug_request', 'Old captured request', CAST(zeroblob(?) AS TEXT), 7, 'run', 1, 1)",
                arrayOf<Any>(BackupRows.MAX_VALUE_BYTES + 1)
            )
            copy.execSQL(
                "INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) " +
                    "VALUES ('request', 'debug_request', 'Ordinary saved request', 'small', 7, 'run', 1, 1)"
            )
        }
        val originalBytes = archive.readBytes()
        debugMode(debug, false)
        database.chatRoomDao().updateTitle(7, "Current", true)
        val uri = Uri.fromFile(archive)
        val preview = manager.previewRestore(uri)
        val notice = RestoreNotice(
            CompleteBackupSection.CONVERSATIONS,
            "1 oversized debug capture was left out so your chats can be restored. The original backup still contains these captures."
        )
        assertEquals(listOf(notice), preview.notices)
        assertEquals("Current", database.chatRoomDao().getChatRoom(7)?.title)

        val restored = manager.restoreReviewedWithProgress(uri, null, selection, null, preview) {}

        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, notice.text in restored.message)
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("Hello", database.messageDao().loadMessages(7).single().content)
        assertEquals(listOf("context" to 5L, "request" to 5L), records())
        assertEquals(false, preferences.data.first()[debug])
        assertArrayEquals(originalBytes, archive.readBytes())
    }

    @Test
    fun newBackupsAreTheSameWithDebugModeOnAndOff() = runBlocking {
        chat(7, "Saved")
        database.workspaceDao().save(WorkspaceRecord("context", "context", "Context", "small", 7, "run"))
        database.workspaceDao().save(WorkspaceRecord("request", "debug_request", "Assembled request", "The whole conversation again", 7, "run"))
        val archive = File(context.cacheDir, "portable.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), chats, encrypt = false).success)
        assertEquals(listOf("context" to 5L, "request" to 28L), records())
        assertTrue(manager.restore(Uri.fromFile(archive), selection = chats).success)
        assertEquals(listOf("context" to 5L), records())
        assertEquals("Hello", database.messageDao().loadMessages(7).single().content)
    }

    @Test
    fun waitingBenchmarkWorkIsShownInThePreviewAndNeverBlocksTheChats() = runBlocking {
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.STATISTICS))
        chat(7, "Saved")
        val archive = File(context.cacheDir, "benchmark.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), selection, encrypt = false).success)
        val pending = BenchmarkRun(
            "pending-remote", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.GITHUB_INTEGRATION, 1,
            samples = listOf(BenchmarkSample("case", "Case", "engineering", BenchmarkOutcome.PARTIAL, evidenceScope = BenchmarkEngineeringLane.LIVE_GITHUB.evidenceClass, cleanupReceipt = "gateway:submission_outcome_unknown")),
            finished = false, state = "AWAITING_REMOTE_RECONCILIATION"
        )
        benchmarks.save(pending)
        database.chatRoomDao().updateTitle(7, "Current", true)
        val uri = Uri.fromFile(archive)
        val preview = manager.previewRestore(uri)
        assertEquals(listOf(RestoreNotice(CompleteBackupSection.STATISTICS, BENCHMARK_BACKUP_RETAINED_NOTICE)), preview.notices)
        val restored = manager.restoreReviewedWithProgress(uri, null, selection, null, preview) {}
        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, restored.message.endsWith(BENCHMARK_BACKUP_RETAINED_NOTICE))
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals(listOf(pending), benchmarks.history.value)
        assertNull(RestoreStoreJournal(vault).read())
    }

    @Test
    fun unreadableOptionalFilesAreLeftOutOneByOne() = runBlocking {
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.STATISTICS, CompleteBackupSection.TOOLS))
        chat(7, "Saved")
        val archive = File(context.cacheDir, "optional.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), selection, encrypt = false).success)
        val plugins = "internal/plugin-installations/"
        editArchive(archive) { folder, manifest ->
            File(folder, "internal/benchmark-results/benchmark-results.json").writeText("""{"schemaVersion":""")
            File(folder, plugins + "optional_marketplace_v1").mkdirs()
            File(folder, plugins + "optional_marketplace_v1/no-longer-offered.zip").writeText("old package")
            File(folder, plugins + "native-marketplace-v1.json").writeText("""{"no-longer-offered":{"id":"no-longer-offered","version":"1","enabled":true}}""")
            manifest.files.keys + (plugins + "optional_marketplace_v1/no-longer-offered.zip") + (plugins + "native-marketplace-v1.json")
        }
        database.chatRoomDao().updateTitle(7, "Current", true)
        val preview = manager.previewRestore(Uri.fromFile(archive))
        assertEquals(setOf(CompleteBackupSection.STATISTICS, CompleteBackupSection.TOOLS), preview.notices.map { it.section }.toSet())
        val restored = manager.restore(Uri.fromFile(archive), selection = selection)
        assertTrue(restored.message, restored.success)
        preview.notices.forEach { assertTrue(restored.message, it.text in restored.message) }
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertFalse(File(context.noBackupFilesDir, "optional_marketplace_v1/no-longer-offered.zip").exists())
        assertFalse(File(context.noBackupFilesDir, "native-marketplace-v1.json").takeIf { it.exists() }?.readText().orEmpty().contains("no-longer-offered"))
    }

    @Test
    fun recordsWithoutTheirChatAndDamagedQueueEntriesAreCountedAndLeftOut() = runBlocking {
        chat(7, "Saved")
        val archive = File(context.cacheDir, "leftovers.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), chats, encrypt = false).success)
        editDatabase(archive) {
            it.execSQL("INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) VALUES ('lost', 'context', 'Lost', '', 99, NULL, 1, 1)")
            it.execSQL("INSERT INTO workspace_records (id, kind, title, payload, chatId, runId, updatedAt, version) VALUES ('kept', 'context', 'Kept', '', 7, NULL, 1, 1)")
        }
        val restored = manager.restore(Uri.fromFile(archive), selection = chats)
        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, restored.message.endsWith("1 leftover record without a chat was left out."))
        assertEquals(listOf("kept" to 0L), records())
        assertEquals("Hello", database.messageDao().loadMessages(7).single().content)
    }

    @Test
    fun aLongHistoryOfAnswerVersionsCanBeSavedAndRestored() = runBlocking {
        chat(7, "Saved")
        val versions = (1..3).map { AssistantRevision(content = "Version $it ".repeat(120_000), createdAt = it.toLong()) }
        database.messageDao().addMessages(MessageV2(id = 71, chatId = 7, content = "Latest", platformType = "profile", revisions = versions))
        fun stored() = database.openHelper.readableDatabase.query("SELECT length(revisions) FROM messages_v2 WHERE message_id = 71").use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val size = stored()
        assertTrue("$size", size > 3_000_000)
        val archive = File(context.cacheDir, "versions.gptbackup")
        val saved = manager.backup(Uri.fromFile(archive), chats, encrypt = false)
        assertTrue(saved.message, saved.success)
        database.messageDao().deleteMessages(MessageV2(id = 71, chatId = 7, content = "", platformType = "profile"))
        assertEquals(0, stored())
        manager.previewRestore(Uri.fromFile(archive))
        val restored = manager.restore(Uri.fromFile(archive), selection = chats)
        assertTrue(restored.message, restored.success)
        assertEquals(size, stored())
        val text = BackupRows.text(database.openHelper.readableDatabase, "messages_v2", "revisions", "message_id", 71).orEmpty()
        assertEquals(versions, AssistantRevisionListConverter().fromString(text))
    }

    @Test
    fun aMissingAttachmentIsLeftOutOfItsMessage() = runBlocking {
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS))
        val files = listOf("kept", "lost").map { File(context.filesDir, "$it.txt").apply { writeText(it) } }
        database.chatRoomDao().addChatRoom(ChatRoomV2(id = 7, title = "Saved"))
        val attachments = files.map { ChatAttachment(it.absolutePath, "", it.name, "text/plain", it.length()) }
        database.messageDao().addMessages(MessageV2(id = 70, chatId = 7, content = "Hello", platformType = null, attachments = attachments))
        val archive = File(context.cacheDir, "attachments.gptbackup")
        val saved = manager.backup(Uri.fromFile(archive), selection, encrypt = false)
        assertTrue(saved.message, saved.success)
        editArchive(archive) { folder, manifest -> manifest.files.keys.filterTo(mutableSetOf()) { File(folder, it).takeIf { file -> file.length() < 10 }?.readText() != "lost" } }
        val restored = manager.restore(Uri.fromFile(archive), selection = selection)
        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, restored.message.endsWith("1 attachment was missing from the backup and left out."))
        val kept = database.messageDao().loadMessages(7).single().attachments.single()
        assertEquals("kept.txt", kept.displayName)
        assertEquals("kept", File(kept.localFilePath).readText())
    }

    @Test
    fun aDraftWithoutItsKeyDoesNotBlockTheOtherSections() = runBlocking {
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.GITHUB_WORKSPACE))
        val password = "test-password"
        chat(7, "Saved")
        val drafts = GitHubWorkspaceDraftStore(context, vault)
        drafts.write("workspace", "saved work")
        val archive = File(context.cacheDir, "drafts.gptbackup")
        val saved = manager.backup(Uri.fromFile(archive), selection, password)
        assertTrue(saved.message, saved.success)
        val plain = File(context.cacheDir, "drafts.zip")
        archive.inputStream().use { CompleteBackupCrypto.decrypt(it, plain, password) }
        editArchive(plain, { it.copy(secrets = emptyMap()) }) { _, manifest -> manifest.files.keys }
        archive.outputStream().use { CompleteBackupCrypto.encrypt(plain, it, password) }
        drafts.write("workspace", "newer work")
        database.chatRoomDao().updateTitle(7, "Current", true)
        val restored = manager.restore(Uri.fromFile(archive), password, selection)
        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, restored.message.endsWith("1 GitHub draft was left out. The backup does not contain the key."))
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("newer work", drafts.read("workspace"))
    }

    @Test
    fun newerResearchRecordsStayWhileTheChatsAreRestored() = runBlocking {
        chat(7, "Saved")
        val directory = File(context.filesDir, "research-history").apply { mkdirs() }
        val budget = File(directory, "a".repeat(64) + ".budget").apply { writeText("1") }
        val archive = File(context.cacheDir, "research.gptbackup")
        val saved = manager.backup(Uri.fromFile(archive), chats, encrypt = false)
        assertTrue(saved.message, saved.success)
        budget.writeText("2")
        database.chatRoomDao().updateTitle(7, "Current", true)
        val restored = manager.restore(Uri.fromFile(archive), selection = chats)
        assertTrue(restored.message, restored.success)
        assertTrue(restored.message, restored.message.endsWith("The records on this device stay as they are."))
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("2", budget.readText())
        assertTrue(budget.delete())
        val again = manager.restore(Uri.fromFile(archive), selection = chats)
        assertEquals("Restored: conversations.", again.message)
        assertEquals("1", budget.readText())
    }

    @Test
    fun anImportThatCannotFinishDoesNotBlockTheNextBackup() = runBlocking {
        chat(7, "Saved")
        val archive = File(context.cacheDir, "after-recovery.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), chats, encrypt = false).success)
        RestoreStoreJournal(vault).write(RestoreStoreSnapshot("finished", chats, null, null, null, null, benchmarkJson = "{"))
        database.openHelper.writableDatabase.execSQL("INSERT INTO gpt_internal_restore_commit (singleton, transaction_id) VALUES (1, 'finished')")
        val saved = manager.backup(Uri.fromFile(archive), chats, encrypt = false)
        assertTrue(saved.message, saved.success)
        assertNull(RestoreStoreJournal(vault).read())
        assertEquals("finished", manager.lastCommittedRestoreIdentity())
    }

    @Test
    fun aFailedRestoreNamesTheStepWithoutDebugMode() = runBlocking {
        LocalDiagnosticsPolicy.setEnabled(false)
        chat(7, "Saved")
        val archive = File(context.cacheDir, "damaged.gptbackup")
        assertTrue(manager.backup(Uri.fromFile(archive), chats, encrypt = false).success)
        editArchive(archive) { folder, manifest ->
            File(folder, "database.sqlite").writeBytes(ByteArray(8192) { 7 })
            manifest.files.keys
        }
        val restored = manager.restore(Uri.fromFile(archive), selection = chats)
        assertFalse(restored.success)
        assertEquals(RestorePhase.PREPARING, restored.failedAt)
        assertEquals(BackupFailure.DATABASE, restored.failure)
        assertEquals("Saved", database.chatRoomDao().getChatRoom(7)?.title)
        assertEquals("General\nStopped at: Preparing conversations (database).", backupFailureText("General", restored.failedAt, restored.failure))
        assertEquals("Stop active chats before restoring.", backupFailureText("Stop active chats before restoring.", RestorePhase.VERIFYING, BackupFailure.VALIDATION))
        assertEquals(UNVERIFIED_BACKUP, backupFailureMessage(IllegalArgumentException("Failed requirement.")))
    }

    private suspend fun debugMode(key: androidx.datastore.preferences.core.Preferences.Key<Boolean>, enabled: Boolean) {
        LocalDiagnosticsPolicy.setEnabled(enabled)
        preferences.edit { it[key] = enabled }
    }

    private suspend fun chat(id: Int, title: String) {
        database.chatRoomDao().addChatRoom(ChatRoomV2(id = id, title = title))
        database.messageDao().addMessages(MessageV2(id = id * 10, chatId = id, content = "Hello", platformType = null))
    }

    private fun records(): List<Pair<String, Long>> = database.openHelper.readableDatabase.query("SELECT id, length(payload) FROM workspace_records ORDER BY id").use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getLong(1)) }
    }

    private fun editDatabase(archive: File, change: (SQLiteDatabase) -> Unit) = editArchive(archive) { folder, manifest ->
        SQLiteDatabase.openDatabase(File(folder, "database.sqlite").path, null, SQLiteDatabase.OPEN_READWRITE).use { change(it) }
        manifest.files.keys
    }

    private fun editArchive(archive: File, header: (CompleteBackupManifest) -> CompleteBackupManifest = { it }, change: (File, CompleteBackupManifest) -> Set<String>) {
        val folder = File(context.cacheDir, "edit-${UUID.randomUUID()}").apply { mkdirs() }
        val manifest = CompleteBackupArchive.read(archive, folder, Long.MAX_VALUE)
        val files = change(folder, manifest).associateWith { File(folder, it) }
        CompleteBackupArchive.write(archive, header(manifest).copy(files = files.mapValues { it.value.length() }), files)
        folder.deleteRecursively()
    }

    private fun withPlainDatabases(block: (SupportSQLiteDatabase, SupportSQLiteDatabase) -> Unit) {
        val helpers = listOf("source", "target").map { name ->
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context).name("$name-${UUID.randomUUID()}.db").callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
            )
        }
        try {
            block(helpers[0].writableDatabase, helpers[1].writableDatabase)
        } finally {
            helpers.forEach { it.close() }
        }
    }

    private class MemoryVault : SecretVault {
        private val values = ConcurrentHashMap<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            values[secretRef] = secret.copyOf()
        }

        override suspend fun read(secretRef: String): ByteArray? = values[secretRef]?.copyOf()

        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }

        override suspend fun references(): Set<String> = values.keys.toSet()
    }
}
