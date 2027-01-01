package dev.chungjungsoo.gptmobile.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2Migrations
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal enum class RestoreRequirement { NONE, PASSWORD, OPTIONAL_PASSWORD, RECOVERY_KEY }

data class RecentBackup(
    val uri: String,
    val displayName: String,
    val savedAtEpochMs: Long,
    val folderKey: String
)

internal suspend fun matchesSavedDocument(input: java.io.InputStream, size: Long, digest: ByteArray): Boolean {
    if (size <= 0L) return false
    val actual = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var remaining = size
    try {
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) return false
            actual.update(buffer, 0, count)
            remaining -= count
        }
        currentCoroutineContext().ensureActive()
        return input.read() == -1 && java.security.MessageDigest.isEqual(digest, actual.digest())
    } finally {
        buffer.fill(0)
    }
}

@Singleton
class CompleteBackupManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: ChatDatabaseV2,
    dataStore: DataStore<Preferences>,
    private val secretVault: SecretVault,
    private val settings: SettingRepository,
    private val legacy: AppBackupManager,
    private val nativePlugins: dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry? = null,
    private val benchmarkStore: BenchmarkStore,
    private val toolStatistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository(context),
    private val memoryStore: dev.chungjungsoo.gptmobile.data.memory.v2.MemoryRepository? = null,
    private val healthImportStore: dev.chungjungsoo.gptmobile.data.health.HealthConnectLocalImportStore =
        dev.chungjungsoo.gptmobile.data.health.HealthConnectLocalImportStore(context),
    private val researchBackup: dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup? = null,
    private val walletLocal: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterWalletLocalStore? = null,
    private val githubDecisions: dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions? = null,
    private val githubNotifications: dev.chungjungsoo.gptmobile.data.github.GitHubDecisionNotifications? = null
) {
    private val mutex = Mutex()
    private val protectionMutex = Mutex()
    private val activeDestinations = mutableSetOf<Uri>()
    private val preferences = CompleteBackupPreferences(context, dataStore)
    private val restoreJournal = RestoreStoreJournal(secretVault)

    /** Startup calls this before workers, credentials, memory or chat repositories are used. */
    suspend fun recoverAtStartup() = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.diagnostics.traceBackupStep(dev.chungjungsoo.gptmobile.data.diagnostics.BackupAction.RECOVERY) {
            mutex.withLock {
                recoverWithMutationLocks()
                preferences.normalizeAssist()
                preferences.repairRestoredGatewayDrafts(database.chatRoomDao())
                dev.chungjungsoo.gptmobile.data.chat.LegacyReplyInboxMigration.migrate(context, database)
            }
        }
    }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private fun files() = CompleteBackupFiles(
        mapOf("internal" to context.filesDir, "external" to (context.getExternalFilesDir(null) ?: context.filesDir)),
        context.noBackupFilesDir,
        File(context.noBackupFilesDir, RESTORE_JOURNAL_FILE)
    )
    suspend fun getBackupStatus() = legacy.getBackupStatus()

    suspend fun recentBackups(): List<RecentBackup> = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE)
        val entries = (0 until RECENT_BACKUP_HISTORY_LIMIT).mapNotNull { index ->
            val uri = prefs.getString("recent_${index}_uri", null) ?: return@mapNotNull null
            RecentBackup(
                uri = uri,
                displayName = prefs.getString("recent_${index}_name", null).orEmpty().ifBlank { "Nexus AI backup" },
                savedAtEpochMs = prefs.getLong("recent_${index}_time", 0L),
                folderKey = prefs.getString("recent_${index}_folder", null).orEmpty()
            )
        }.sortedByDescending { it.savedAtEpochMs }
        val latestFolder = entries.firstOrNull()?.folderKey.orEmpty()
        entries
            .filter { latestFolder.isBlank() || it.folderKey == latestFolder }
            .take(3)
    }

    private fun recordRecentBackup(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
                if (rows.moveToFirst()) rows.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment ?: "Nexus AI backup" }
        val folderKey = runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val documentId = DocumentsContract.getDocumentId(uri)
                val parent = documentId.substringBeforeLast('/', missingDelimiterValue = documentId.substringBeforeLast(':', documentId))
                "${uri.authority.orEmpty()}|$parent"
            } else {
                uri.buildUpon().path(uri.path?.substringBeforeLast('/')).build().toString()
            }
        }.getOrDefault(uri.authority.orEmpty())

        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE)
        val existing = (0 until RECENT_BACKUP_HISTORY_LIMIT).mapNotNull { index ->
            val value = prefs.getString("recent_${index}_uri", null) ?: return@mapNotNull null
            RecentBackup(
                uri = value,
                displayName = prefs.getString("recent_${index}_name", null).orEmpty(),
                savedAtEpochMs = prefs.getLong("recent_${index}_time", 0L),
                folderKey = prefs.getString("recent_${index}_folder", null).orEmpty()
            )
        }
        val updated = (listOf(RecentBackup(uri.toString(), displayName, now, folderKey)) + existing.filterNot { it.uri == uri.toString() })
            .sortedByDescending { it.savedAtEpochMs }
            .take(RECENT_BACKUP_HISTORY_LIMIT)
        val editor = prefs.edit()
        repeat(RECENT_BACKUP_HISTORY_LIMIT) { index ->
            editor.remove("recent_${index}_uri")
                .remove("recent_${index}_name")
                .remove("recent_${index}_time")
                .remove("recent_${index}_folder")
        }
        updated.forEachIndexed { index, entry ->
            editor.putString("recent_${index}_uri", entry.uri)
                .putString("recent_${index}_name", entry.displayName)
                .putLong("recent_${index}_time", entry.savedAtEpochMs)
                .putString("recent_${index}_folder", entry.folderKey)
        }
        check(editor.commit()) { "Could not save recent backup history." }
    }

    suspend fun savedSelection(): CompleteBackupSelection = withContext(Dispatchers.IO) {
        val raw = context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE)
            .getStringSet("sections", null)
            ?: return@withContext CompleteBackupSelection()
        val sections = raw.mapNotNull { runCatching { CompleteBackupSection.valueOf(it) }.getOrNull() }.toSet()
        // Older defaults saved Settings without Tools even though the UI now
        // presents them as one group. Include installs in that saved choice.
        CompleteBackupSelection(if (CompleteBackupSection.SETTINGS in sections) sections + CompleteBackupSection.TOOLS else sections).normalized()
    }

    suspend fun saveSelection(selection: CompleteBackupSelection) = withContext(Dispatchers.IO) {
        val names = selection.normalized().sections.mapTo(mutableSetOf()) { it.name }
        check(
            context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putStringSet("sections", names)
                .commit()
        ) { "Could not save backup selection." }
    }

    suspend fun savedProtection(): BackupProtection = withContext(Dispatchers.IO) {
        protectionMutex.withLock {
            val bytes = secretVault.read(BACKUP_PASSWORD_REF)
            try {
                BackupProtection(
                    context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE).getBoolean("encrypt", false),
                    bytes?.decodeToString().orEmpty()
                )
            } finally {
                bytes?.fill(0)
            }
        }
    }

    suspend fun saveProtection(protection: BackupProtection) = withContext(Dispatchers.IO) {
        protectionMutex.withLock {
            val bytes = protection.password.toByteArray()
            try {
                secretVault.put(BACKUP_PASSWORD_REF, bytes)
            } finally {
                bytes.fill(0)
            }
            check(
                context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean("encrypt", protection.enabled).commit()
            ) { "Could not save backup encryption settings." }
        }
    }

    suspend fun backup(
        uri: Uri,
        selection: CompleteBackupSelection = CompleteBackupSelection(),
        password: String? = null,
        recoveryKeyUri: Uri? = null,
        encrypt: Boolean = true,
        onBytesWritten: (Long) -> Unit = {}
    ): BackupRestoreResult = operation { work ->
        val selected = selection.normalized()
        require(selected.sections.isNotEmpty()) { "Select at least one backup section." }
        require(!selected.requiresEncryption || encrypt) { "Encrypt backups that contain health data, credentials or memory." }

        require(!encrypt || password.isNullOrBlank() || password.length >= 8) { "Use a backup password with at least 8 characters." }
        require(!encrypt || !password.isNullOrBlank() || recoveryKeyUri != null) { "Save a separate recovery key file to create a passwordless encrypted backup." }
        require(recoveryKeyUri != uri) { "The backup and recovery key must be separate files." }

        val destinations = setOfNotNull(uri, recoveryKeyUri)
        synchronized(activeDestinations) {
            check(destinations.none { it in activeDestinations }) { "This file is still being written. Choose a different destination." }
            activeDestinations.addAll(destinations)
        }
        try {
            val archive = withBackupState { buildArchive(work, selected) }
            // A slow or unresponsive document provider must not own the live database lock.
            currentCoroutineContext().ensureActive()
            onBytesWritten(0L)
            saveArchive(archive.file, uri, password, recoveryKeyUri, encrypt, onBytesWritten).let { it.copy(message = it.message + archive.notice) }
        } finally {
            synchronized(activeDestinations) { activeDestinations.removeAll(destinations) }
        }
    }

    private fun mediaOwners(db: SupportSQLiteDatabase) = db.query(
        "SELECT chat_id, created_at FROM chats_v2 WHERE is_temporary = 0 AND privacy_mode_enabled = 0 AND privacy_mode_locked = 0"
    ).use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getInt(0), rows.getLong(1)) }
    }

    private class BuiltArchive(val file: File, val notice: String)

    private suspend fun buildArchive(work: File, selected: CompleteBackupSelection): BuiltArchive {
        val skips = RestoreSkips()
        val storage = files()
        val sources = linkedMapOf<String, File>()
        val lockToolState = selected.includes(CompleteBackupSection.TOOLS) || selected.includes(CompleteBackupSection.CREDENTIALS)
        var toolPreferencesSnapshot: Map<String, BackupValue>? = null
        var conversationSettings: ConversationCombinedPortableSnapshot? = null
        var toolSecretsSnapshot: Map<String, String>? = null
        if (lockToolState) dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.lock()
        try {
            val databaseSelected = selected.sections.any(::isDatabaseSection)

            if (databaseSelected) {
                val dbFile = File(work, "database.sqlite")
                dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation {
                    database.withTransaction {
                        ensureIdle(restoring = false, models = selected.includes(CompleteBackupSection.LOCAL_MODELS))
                        dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository(database.toolConnectionDao(), secretVault).listConnections()
                        if (selected.includes(CompleteBackupSection.CONVERSATIONS) || selected.includes(CompleteBackupSection.SETTINGS)) {
                            val ids = database.openHelper.readableDatabase.query("SELECT chat_id FROM chats_v2 WHERE is_temporary = 0").use { rows ->
                                buildSet { while (rows.moveToNext()) add(rows.getInt(0)) }
                            }
                            conversationSettings = preferences.captureConversationSettings(ids)
                        }
                        CompleteBackupDatabase.snapshot(database.openHelper.writableDatabase, dbFile, selected, portable = true)
                    }
                }

                val snapshot = openSnapshot(dbFile)
                try {
                    val snapshotDb = snapshot.openHelper.writableDatabase
                    CompleteBackupDatabase.retainSections(snapshotDb, selected)
                    if (selected.sections.any { it in CompleteBackupSelection.MEDIA }) {
                        sources.putAll(PortableStudioFiles.snapshot(context.noBackupFilesDir, work, selected, mediaOwners(snapshotDb)))
                    }

                    if (CompleteBackupSection.CONVERSATIONS in selected.sections) {
                        if (CompleteBackupSection.ATTACHMENTS in selected.sections) {
                            rewriteAttachments(snapshotDb) { path ->
                                storage.archivePath(path, sources)
                            }
                        } else {
                            clearAttachments(snapshotDb)
                        }.let { if (it.prompts > 0) skips.add(CompleteBackupSection.CONVERSATIONS, unreadablePrompts(it.prompts)) }
                    }

                    if (CompleteBackupSection.LOCAL_MODELS in selected.sections) {
                        storage.collect()
                            .filterKeys(::isModelArchivePath)
                            .forEach { (archivePath, source) -> sources.putIfAbsent(archivePath, source) }
                        validateModels(snapshotDb, sources.keys)
                    }
                    // Apply the checks of a restore now. A problem must show up while the original
                    // data is still on this device, not when the user needs the backup.
                    currentCoroutineContext().ensureActive()
                    val orphans = CompleteBackupDatabase.removeOrphans(snapshotDb)
                    if (orphans > 0) skips.add(CompleteBackupSection.CONVERSATIONS, leftoverRecords(orphans))
                    CompleteBackupDatabase.validate(snapshotDb, snapshotDb)
                } finally {
                    snapshot.close()
                }
                sources["database.sqlite"] = dbFile
            }

            if (!databaseSelected && selected.includes(CompleteBackupSection.SETTINGS)) {
                dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation {
                    database.withTransaction {
                        ensureIdle(restoring = false, models = selected.includes(CompleteBackupSection.LOCAL_MODELS))
                        val ids = database.openHelper.readableDatabase.query("SELECT chat_id FROM chats_v2 WHERE is_temporary = 0").use { rows ->
                            buildSet { while (rows.moveToNext()) add(rows.getInt(0)) }
                        }
                        conversationSettings = preferences.captureConversationSettings(ids)
                    }
                }
            }
            if (selected.includes(CompleteBackupSection.CONVERSATIONS)) {
                sources.putAll(CompleteBackupResearchFiles.snapshot(File(context.filesDir, "research-history"), File(work, "research-recovery")))
            }
            // A recovery corpus can contain both tool history and captured Research evidence.
            // Omitted sections must not be reintroduced through a derived recovery reference.
            if (selected.includes(CompleteBackupSection.AGENT_HISTORY) && selected.includes(CompleteBackupSection.CHAT_RESEARCH)) {
                File(context.filesDir, "research-history/recovery-corpora").listFiles().orEmpty()
                    .filter { it.isFile && it.name.matches(Regex("[1-9][0-9]*-[a-f0-9]{64}\\.recovery-(corpus|piece)")) }
                    .forEach { sources["internal/research-history/recovery-corpora/${it.name}"] = it }
            }
            if (selected.sections.any { it in dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup.SECTIONS }) {
                sources.putAll(requireNotNull(researchBackup) { "Research backup is unavailable" }.export(selected, work))
            }
            if (selected.includes(CompleteBackupSection.HEALTH_DATA)) {
                val healthImport = File(work, "health-connect-local-import-v1")
                if (healthImportStore.copyTo(healthImport)) {
                    sources[HEALTH_PATH] = healthImport
                }
            }
            if (CompleteBackupSection.STATISTICS in selected.sections) {
                val benchmarkFile = File(work, "benchmark-results.json").apply {
                    writeText(benchmarkStore.exportJson())
                }
                sources[BENCHMARK_PATH] = benchmarkFile
                if (toolStatistics.preferences.value.includeInBackup) {
                    sources["tool-statistics.json"] = File(work, "tool-statistics.json").apply { writeText(toolStatistics.export()) }
                }
            }
            if (selected.includes(CompleteBackupSection.GITHUB_WORKSPACE)) {
                val drafts = storage.collectGitHubDrafts()
                drafts.forEach { (path, file) ->
                    val reference = dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.portableKeyReference(file.name)
                    val key = secretVault.read(reference) ?: secretVault.read(dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.KEY)
                    require(key != null) { "GitHub draft encryption key is missing." }
                    try {
                        require(key.size == 32)
                    } finally {
                        key.fill(0)
                    }
                    val snapshot = File(work, path).apply { parentFile!!.mkdirs() }
                    file.copyTo(snapshot, overwrite = true)
                    sources[path] = snapshot
                }
            }
            if (selected.includes(CompleteBackupSection.TOOLS)) {
                val pluginSnapshotDirectory = File(work, "plugin-snapshot").apply { check(mkdirs() || isDirectory) }
                storage.collectPlugins().forEach { (archivePath, source) ->
                    val snapshot = File(pluginSnapshotDirectory, source.name)
                    source.copyTo(snapshot, overwrite = true)
                    sources[archivePath] = snapshot
                }
                nativePlugins?.backupState()?.let { bytes ->
                    val snapshot = File(work, "plugin-registry.json").apply { writeBytes(bytes) }
                    sources["internal/plugin-installations/native-marketplace-v1.json"] = snapshot
                }
                toolPreferencesSnapshot = preferences.read()
                toolSecretsSnapshot = readSecrets(selected)
            }
            if (toolSecretsSnapshot == null && selected.includes(CompleteBackupSection.CREDENTIALS)) toolSecretsSnapshot = readSecrets(selected)
        } finally {
            if (lockToolState) dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.unlock()
        }

        val manifest = CompleteBackupManifest(
            preferences = if (CompleteBackupSection.SETTINGS in selected.sections) {
                toolPreferencesSnapshot ?: preferences.read()
            } else if (selected.includes(CompleteBackupSection.TOOLS)) {
                PluginBackupPreferences.capture(toolPreferencesSnapshot ?: preferences.read())
            } else {
                emptyMap()
            },
            sharedPreferences = buildMap {
                if (CompleteBackupSection.SETTINGS in selected.sections) putAll(preferences.readShared())
                if (CompleteBackupSection.TOOLS in selected.sections) put("github_workspace", preferences.readSectionOwnedShared("github_workspace"))
                if (CompleteBackupSection.STATISTICS in selected.sections) {
                    put(dev.chungjungsoo.gptmobile.data.backup.PROFILE_STATISTICS_PREFERENCES, preferences.readSectionOwnedShared(dev.chungjungsoo.gptmobile.data.backup.PROFILE_STATISTICS_PREFERENCES))
                }
            },
            secrets = toolSecretsSnapshot ?: readSecrets(selected),
            files = sources.mapValues { it.value.length() },
            sections = selected.sections.mapTo(linkedSetOf()) { it.name },
            protection = if (selected.includes(CompleteBackupSection.SETTINGS)) savedProtection().copy(password = "") else null,
            conversationSettings = conversationSettings,
            portableGitHubCredentials = selected.includes(CompleteBackupSection.CREDENTIALS) && githubCredentialReferences(database.toolConnectionDao().getAllConnections()).any { it in (toolSecretsSnapshot ?: emptyMap()) }
        )

        val archive = File(work, "archive.zip")
        runInterruptible { CompleteBackupArchive.write(archive, manifest, sources) }
        currentCoroutineContext().ensureActive()
        return BuiltArchive(archive, skips.text)
    }

    private suspend fun writeCheckedDocument(uri: Uri, report: (Long) -> Unit, write: (java.io.OutputStream) -> Unit) {
        val expected = java.security.MessageDigest.getInstance("SHA-256")
        var written = 0L
        // BackupOutput reports its final byte count on flush, including the encryption envelope.
        val progress: (Long) -> Unit = { count ->
            written = count
            report(count)
        }
        RestoreDocument.write(context.contentResolver, uri, progress) { output ->
            write(java.security.DigestOutputStream(output, expected))
        }
        val verified = RestoreDocument.read(context.contentResolver, uri) { input, _ ->
            matchesSavedDocument(input, written, expected.digest())
        }
        if (!verified) {
            throw java.io.IOException("Saved copy could not be verified. Choose a different location and try again.")
        }
    }

    private suspend fun saveArchive(
        archive: File,
        uri: Uri,
        password: String?,
        recoveryKeyUri: Uri?,
        encrypt: Boolean,
        onBytesWritten: (Long) -> Unit
    ): BackupRestoreResult {
        val protectionPassword = password?.takeIf(String::isNotBlank)
        val recoveryKey = if (encrypt && protectionPassword == null) CompleteBackupCrypto.generateRecoveryKey() else null
        try {
            if (recoveryKey != null) {
                writeCheckedDocument(requireNotNull(recoveryKeyUri), {}) {
                    CompleteBackupCrypto.writeRecoveryKey(it, recoveryKey)
                }
            }
            writeCheckedDocument(uri, onBytesWritten) { output ->
                if (!encrypt) {
                    archive.inputStream().buffered().use { it.copyTo(output) }
                } else if (protectionPassword != null) {
                    CompleteBackupCrypto.encrypt(archive, output, protectionPassword)
                } else {
                    CompleteBackupCrypto.encryptPortable(archive, output, requireNotNull(recoveryKey))
                }
            }
            currentCoroutineContext().ensureActive()
            if (recoveryKey != null) secretVault.put(recoveryKeyReference(CompleteBackupCrypto.keyId(recoveryKey)), recoveryKey)
        } finally {
            recoveryKey?.fill(0)
        }

        legacy.recordBackupMetadata()
        recordRecentBackup(uri)
        return BackupRestoreResult(
            true,
            if (!encrypt) {
                "Backup saved without encryption."
            } else if (password.isNullOrBlank()) {
                "Encrypted backup and recovery key saved. Keep the key private and separate; it is required after reinstall or on another device."
            } else {
                "Password-encrypted backup saved."
            }
        )
    }

    suspend fun restore(
        uri: Uri,
        legacyPassword: String? = null,
        selection: CompleteBackupSelection = CompleteBackupSelection.ALL,
        recoveryKeyUri: Uri? = null
    ): BackupRestoreResult = restoreWithProgress(uri, legacyPassword, selection, recoveryKeyUri) {}

    /** Reports the real restore phase and byte progress without changing restore atomicity. */
    suspend fun restoreWithProgress(
        uri: Uri,
        legacyPassword: String? = null,
        selection: CompleteBackupSelection = CompleteBackupSelection.ALL,
        recoveryKeyUri: Uri? = null,
        onProgress: (RestoreProgress) -> Unit
    ): BackupRestoreResult = restoreChecked(uri, legacyPassword, selection, recoveryKeyUri, null, onProgress)

    /** The confirmation applies only to the archive that the user actually previewed. */
    suspend fun restoreReviewedWithProgress(
        uri: Uri,
        legacyPassword: String?,
        selection: CompleteBackupSelection,
        recoveryKeyUri: Uri?,
        preview: BackupRestorePreview,
        onProgress: (RestoreProgress) -> Unit
    ): BackupRestoreResult = restoreChecked(uri, legacyPassword, selection, recoveryKeyUri, preview.sourceSha256, onProgress)

    private suspend fun restoreChecked(
        uri: Uri,
        legacyPassword: String?,
        selection: CompleteBackupSelection,
        recoveryKeyUri: Uri?,
        expectedSourceSha256: String?,
        onProgress: (RestoreProgress) -> Unit
    ): BackupRestoreResult {
        var reached: RestorePhase? = null
        val report: (RestoreProgress) -> Unit = { progress ->
            if (progress.phase != RestorePhase.ROLLING_BACK) reached = progress.phase
            onProgress(progress)
        }
        val result = operation { work ->
            require(selection.sections.isNotEmpty()) { "Select at least one restore section." }
            report(RestoreProgress(RestorePhase.READING))
            val prepared = prepareRestoreArchive(uri, legacyPassword, recoveryKeyUri, work, report)
            if (expectedSourceSha256 != null) {
                require(prepared.sourceSha256 == expectedSourceSha256) { "The backup changed after its preview. Select it again before restoring." }
            }
            withBackupState { applyRestore(work, prepared, selection, report) }
        }
        return if (result.success) result else result.copy(failedAt = reached)
    }

    private suspend fun applyRestore(
        work: File,
        prepared: PreparedRestoreArchive,
        selection: CompleteBackupSelection,
        onProgress: (RestoreProgress) -> Unit
    ): BackupRestoreResult {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val operationContext = currentCoroutineContext()
        fun report(phase: RestorePhase, completedBytes: Long = 0L, totalBytes: Long = 0L) {
            onProgress(RestoreProgress(phase, completedBytes, totalBytes))
        }
        val requested = selection.normalized()
        ensureIdle(restoring = true, models = requested.includes(CompleteBackupSection.LOCAL_MODELS))
        val convertedLegacy = prepared.payload != null
        val encryptedArchive = prepared.encrypted
        val staging = File(work, "files").apply { check(mkdirs()) }
        val originalFavoriteCount = prepared.payload?.favoriteIds?.size ?: 0
        val converting = databaseProgress(RestorePhase.CONVERTING, onProgress)
        val payload = prepared.payload?.matchFavorites(database, converting)
        val favoriteIds = payload?.favoriteIds
        val manifest = if (payload != null) {
            report(RestorePhase.CONVERTING)
            convertLegacy(payload, staging, requested, converting)
        } else {
            report(RestorePhase.EXTRACTING)
            CompleteBackupArchive.read(prepared.archive, staging, work.usableSpace - RESERVE, includePath = { path ->
                shouldStage(path, requested)
            }) { done, total ->
                operationContext.ensureActive()
                report(RestorePhase.EXTRACTING, done, total)
            }.also { prepared.archive.delete() }
        }
        report(RestorePhase.VERIFYING)
        val available = manifestSelection(manifest)
        val effective = CompleteBackupSelection(
            requested.sections.intersect(available.sections)
        ).normalized()

        if (effective.sections.isEmpty()) {
            report(RestorePhase.FINALIZING)
            return BackupRestoreResult(false, "None of the selected sections exist in this backup.")
        }

        var statisticsNotice = ""
        val skips = RestoreSkips()
        if (effective.includes(CompleteBackupSection.ATTACHMENTS)) noteLocalDiagnosticFiles(manifest, skips)
        val researchSections = effective.sections.intersect(dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup.SECTIONS)
        val researchSnapshot = if (researchSections.isNotEmpty() && "research-feature.json" in manifest.files) {
            require(encryptedArchive) { "Research evidence requires an encrypted backup" }
            skips.optional(researchSections.first(), "Research evidence could not be verified and was left out. Current research was preserved.") {
                val research = requireNotNull(researchBackup) { "Research backup is unavailable" }
                research.validate(File(staging, "research-feature.json"), staging).also {
                    if (effective.includes(CompleteBackupSection.CHAT_RESEARCH)) research.validateTaskRecovery(it)
                }
            }.also { snapshot -> if (snapshot == null) researchSections.forEach { skips.leaveOut(it) } }
        } else {
            null
        }
        var conversationRecovery = if (favoriteIds == null && effective.includes(CompleteBackupSection.CONVERSATIONS)) {
            skips.optional(CompleteBackupSection.CONVERSATIONS, "Unfinished research tasks could not be verified and were left out. Keep this backup.") {
                CompleteBackupResearchFiles.recovery(staging, manifest.files.keys).also {
                    if (it.tasks.isNotEmpty()) requireNotNull(researchBackup) { "Research recovery is unavailable" }.validateConversationRecovery(it)
                }
            }?.takeIf { it.tasks.isNotEmpty() }
        } else {
            null
        }
        val statisticsSnapshot = if (CompleteBackupSection.STATISTICS in effective.sections && "tool-statistics.json" in manifest.files) {
            runCatching {
                val snapshotFile = File(staging, "tool-statistics.json")
                require(snapshotFile.length() <= 25L * 1024 * 1024) { "Statistics snapshot exceeds the import limit." }
                snapshotFile.readText().also { toolStatistics.validateSnapshot(it) }
            }
                .onFailure { statisticsNotice = " Tool statistics were skipped: invalid or unsupported snapshot. Current statistics were preserved." }.getOrNull()
        } else {
            null
        }
        val researchStatisticsSnapshot = if (effective.includes(CompleteBackupSection.STATISTICS) && "research-statistics.ndjson" in manifest.files) {
            skips.optional(CompleteBackupSection.STATISTICS, "Research statistics could not be read and were left out. Existing totals were preserved.") {
                File(staging, "research-statistics.ndjson").also { requireNotNull(researchBackup).validateStatistics(it) }
            }
        } else {
            null
        }
        val restoreSettings = CompleteBackupSection.SETTINGS in effective.sections
        val restoreConversations = favoriteIds == null && CompleteBackupSection.CONVERSATIONS in effective.sections
        val restorePreferences = restoreSettings || restoreConversations || CompleteBackupSection.TOOLS in effective.sections || CompleteBackupSection.STATISTICS in effective.sections
        if (restoreSettings || restoreConversations) manifest.conversationSettings?.let(ConversationCombinedPortable::validate)
        val mediaSections = effective.sections.intersect(CompleteBackupSelection.MEDIA)
        require(mediaSections.isEmpty() || (encryptedArchive && restoreConversations && "database.sqlite" in manifest.files)) {
            "Studio results and highlights require an encrypted conversation backup."
        }
        val restoreSecrets = CompleteBackupSelection(effective.sections - mediaSections).requiresEncryption
        val currentGitHubSecrets = if (restoreSecrets && manifest.secrets.isNotEmpty()) {
            githubCredentialReferences(database.toolConnectionDao().getAllConnections())
        } else {
            emptySet()
        }
        val portableGitHub = manifest.portableGitHubCredentials && effective.includes(CompleteBackupSection.CREDENTIALS)
        require(!portableGitHub || encryptedArchive) { "GitHub API credentials require an encrypted backup." }
        var selectedSecrets = manifest.secrets.filterKeys {
            secretBelongsTo(it, effective) && (portableGitHub || (it !in currentGitHubSecrets && !it.startsWith("github-")))
        }
        if (portableGitHub) selectedSecrets = GitHubBackupCredentials.requireRevalidation(selectedSecrets)
        val restoreAttachments = CompleteBackupSection.ATTACHMENTS in effective.sections
        val restoreModels = CompleteBackupSection.LOCAL_MODELS in effective.sections
        val restoreDatabase = favoriteIds == null &&
            effective.sections.any(::isDatabaseSection) &&
            "database.sqlite" in manifest.files

        if (restoreSettings) {
            preferences.validate(manifest.preferences, manifest.sharedPreferences)
        }
        if (restoreSecrets) {
            validateSecrets(selectedSecrets)
        }

        val storage = files()
        val researchChunks = if (!restoreConversations && researchSnapshot != null) {
            researchSnapshot.versions.flatMapTo(hashSetOf()) { json.decodeFromString<List<String>>(it.bodyChunksJson) }
        } else {
            emptySet()
        }
        val requestedPaths = manifest.files.keys
            .asSequence()
            .filterNot { it == "database.sqlite" || it == "tool-statistics.json" || it == "research-feature.json" || it == "research-statistics.ndjson" }
            .filterNot(CompleteBackupFiles::isLocalDiagnosticPath)
            .filter { path ->
                if (path.startsWith(PortableStudioFiles.PREFIX)) {
                    PortableStudioFiles.section(path) in mediaSections
                } else if (path.startsWith("internal/research-history/recovery-corpora/")) {
                    effective.includes(CompleteBackupSection.AGENT_HISTORY) && effective.includes(CompleteBackupSection.CHAT_RESEARCH)
                } else if (path.startsWith("internal/research-history/")) {
                    restoreConversations || path.substringAfterLast('/') in researchChunks
                } else if (path == BENCHMARK_PATH) {
                    CompleteBackupSection.STATISTICS in effective.sections
                } else if (path == HEALTH_PATH) {
                    CompleteBackupSection.HEALTH_DATA in effective.sections
                } else if (CompleteBackupFiles.isGitHubDraftPath(path)) {
                    effective.includes(CompleteBackupSection.GITHUB_WORKSPACE)
                } else if (CompleteBackupFiles.isPluginPath(path)) {
                    effective.includes(CompleteBackupSection.TOOLS)
                } else {
                    (restoreModels && isModelArchivePath(path)) ||
                        (restoreAttachments && !isModelArchivePath(path))
                }
            }
            .toSet()
        // Counters and fences on this device can be newer than the backup and are never rolled back.
        // Then all research records stay as they are, instead of refusing the chats as well.
        val preservedPaths = skips.optional(
            CompleteBackupSection.CONVERSATIONS,
            "Research records are damaged in the backup or newer on this device. The records on this device stay as they are."
        ) {
            CompleteBackupResearchFiles.preservablePaths(staging, File(context.filesDir, "research-history"), requestedPaths)
        } ?: requestedPaths.filterNotTo(linkedSetOf()) { it.startsWith("internal/research-history/") }.also { conversationRecovery = null }
        val lockedDrafts = mutableSetOf<String>()
        if (effective.includes(CompleteBackupSection.GITHUB_WORKSPACE)) {
            val draftKeys = preservedPaths.filter(CompleteBackupFiles::isGitHubDraftPath).mapNotNull { path ->
                require(encryptedArchive) { "GitHub drafts require an encrypted backup." }
                val reference = dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.portableKeyReference(path.substringAfterLast('/'))
                val encoded = selectedSecrets[reference] ?: selectedSecrets[dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.KEY]
                if (encoded != null && isDraftKeyValue(encoded)) {
                    reference to encoded
                } else {
                    lockedDrafts += path
                    null
                }
            }.toMap()
            selectedSecrets = selectedSecrets.filterKeys { !dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.isDraftKey(it) } + draftKeys
            if (lockedDrafts.isNotEmpty()) {
                skips.add(CompleteBackupSection.GITHUB_WORKSPACE, countText(lockedDrafts.size, "GitHub draft was", "GitHub drafts were") + " left out. The backup does not contain the key.")
            }
        }
        val optionalFiles = checkOptionalFiles(staging, preservedPaths - lockedDrafts, effective, selectedSecrets.keys, skips)
        val selectedPaths = optionalFiles.paths
        val benchmarkImportJson = optionalFiles.benchmarkJson
        require(selectedPaths.map(storage::target).toSet().size == selectedPaths.size) {
            "Conflicting backup file locations."
        }

        report(RestorePhase.PREPARING)
        val preparing = databaseProgress(RestorePhase.PREPARING, onProgress)
        val snapshot = when {
            !restoreDatabase -> null
            // Conversion already produced an isolated current-schema database.
            convertedLegacy -> openSnapshot(File(staging, "database.sqlite"))
            else -> prepareSnapshot(File(staging, "database.sqlite"), selection = effective, skips = skips, checkActive = preparing)
        }

        try {
            operationContext.ensureActive()
            val source = snapshot?.openHelper?.writableDatabase
            if (source != null) {
                if (convertedLegacy) {
                    val orphans = CompleteBackupDatabase.removeOrphans(source, preparing)
                    if (orphans > 0) skips.add(CompleteBackupSection.CONVERSATIONS, leftoverRecords(orphans))
                }
                if (!convertedLegacy && effective.includes(CompleteBackupSection.PLATFORMS)) {
                    // Early schemas stored tokens inline. A profile selection alone never imports secrets.
                    source.execSQL("UPDATE platform_v2 SET token = NULL")
                }
                if (!convertedLegacy && (effective.includes(CompleteBackupSection.TOOLS) || effective.includes(CompleteBackupSection.PLATFORMS))) {
                    // Old archives never opted into portable GitHub credentials.
                    if (!portableGitHub) {
                        val githubReferences = githubCredentialReferences(source)
                        selectedSecrets = selectedSecrets.filterKeys { it !in githubReferences }
                    }
                    clearMissingToolSecrets(source, selectedSecrets.keys)
                }

                if (CompleteBackupSection.CONVERSATIONS in effective.sections) {
                    if (restoreAttachments) {
                        val cleanup = rewriteAttachments(source) { path ->
                            when {
                                path.isBlank() -> path
                                path in selectedPaths -> storage.target(path).absolutePath
                                else -> null
                            }
                        }
                        if (cleanup.attachments > 0) {
                            skips.add(CompleteBackupSection.ATTACHMENTS, countText(cleanup.attachments, "attachment was", "attachments were") + " missing from the backup and left out.")
                        }
                        if (cleanup.prompts > 0) skips.add(CompleteBackupSection.CONVERSATIONS, unreadablePrompts(cleanup.prompts))
                    } else {
                        val cleanup = clearAttachments(source)
                        if (cleanup.prompts > 0) skips.add(CompleteBackupSection.CONVERSATIONS, unreadablePrompts(cleanup.prompts))
                    }
                }

                if (restoreModels) {
                    val missing = validateModels(source, selectedPaths, removeMissing = true)
                    if (missing > 0) skips.add(CompleteBackupSection.LOCAL_MODELS, countText(missing, "downloaded model was", "downloaded models were") + " missing from the backup. Download again from Local models.")
                }
            }

            if (mediaSections.isNotEmpty()) {
                val owners = mediaOwners(requireNotNull(source)) - database.chatRoomDao().privacyLockedChatIds().toSet()
                PortableStudioFiles.prepare(staging, context.noBackupFilesDir, selectedPaths, owners)
            }
            val sectionRestore = source?.let {
                var lastClearUpdate = 0L
                CompleteBackupDatabase.prepareSectionRestore(
                    it,
                    database.openHelper.writableDatabase,
                    effective,
                    preparing,
                    sourceAlreadyNormalized = !convertedLegacy
                ) { cleared ->
                    val now = System.nanoTime()
                    if (lastClearUpdate == 0L || now - lastClearUpdate >= 150_000_000L) {
                        onProgress(RestoreProgress(RestorePhase.APPLYING, messagesCleared = cleared))
                        lastClearUpdate = now
                    }
                }
            }
            val lockToolState = effective.includes(CompleteBackupSection.TOOLS) || effective.includes(CompleteBackupSection.CREDENTIALS)
            if (lockToolState) dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.lock()
            try {
                dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation {
                    val oldPreferences = if (restorePreferences) preferences.read() else emptyMap()
                    val oldShared = if (restorePreferences) {
                        val current = preferences.readShared()
                        if (effective.includes(CompleteBackupSection.STATISTICS)) {
                            current + (PROFILE_STATISTICS_PREFERENCES to preferences.readSectionOwnedShared(PROFILE_STATISTICS_PREFERENCES))
                        } else {
                            current
                        }
                    } else {
                        emptyMap()
                    }
                    if (restoreSettings || restoreConversations) {
                        val currentFeatures = oldPreferences[ConversationCombinedPortable.FEATURE_KEY]?.value?.let(dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson::decode)
                        check(currentFeatures?.combinedSettingsJournal?.values?.none { !it.roomSettled } != false) { "Finish or recover the conversation settings save before restoring." }
                    }
                    val oldSecrets = if (restoreSecrets) readSecrets(effective, includeGitHubForRollback = true) else emptyMap()
                    // Per-file keys preserve unrelated drafts on this installation. The
                    // journal retains the complete previous key set for exact rollback.
                    if (effective.includes(CompleteBackupSection.GITHUB_WORKSPACE)) selectedSecrets = oldSecrets.filterKeys { dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.isDraftKey(it) } + selectedSecrets
                    val protectedMemory = if (effective.includes(CompleteBackupSection.MEMORY) || restoreConversations) memoryStore?.read() else null
                    val oldProtection = if (restoreSettings) savedProtection() else BackupProtection()
                    val restoreTransactionId = UUID.randomUUID().toString()
                    val replacement = storage.replacement(staging, selectedPaths, restoreTransactionId)
                    val publishRecovery = restoreJournal.prepare(
                        RestoreStoreSnapshot(
                            restoreTransactionId,
                            effective,
                            oldPreferences.takeIf { restorePreferences },
                            oldShared.takeIf { restorePreferences },
                            oldSecrets.takeIf { restoreSecrets },
                            oldProtection.takeIf { restoreSettings },
                            oldProtection.password,
                            // Large results are not worth thousands of encrypted recovery writes. If the app
                            // stops in the short time between commit and import, restore them again.
                            benchmarkImportJson?.takeIf { it.length <= RECOVERY_BENCHMARK_CHARS }
                        ),
                        preparing
                    )
                    // Waiting for another Room writer remains cancellable. An unpublished
                    // journal cannot revert unrelated edits if the wait is interrupted.
                    var applying = false
                    report(RestorePhase.WAITING)
                    try {
                        database.withTransaction {
                            operationContext.ensureActive()
                            ensureIdle(restoring = true, models = restoreModels)
                            report(RestorePhase.APPLYING)
                            operationContext.ensureActive()
                            applying = true
                            restoreStep("The recovery record could not be saved in time. Try again.") { publishRecovery() }
                            // Restored credentials must not inherit another account's association.
                            if (restoreSettings || effective.includes(CompleteBackupSection.PLATFORMS) || effective.includes(CompleteBackupSection.CREDENTIALS)) {
                                restoreStep("Account protection did not respond. Try again.") { walletLocal?.invalidateAssociations() }
                            }
                            // Revocation survives rollback and also covers credential/platform-only restores.
                            // Never erase pending provider mutation receipts or the independently trusted issuer.
                            check(
                                context.getSharedPreferences("privacy_personal_setup_v1", Context.MODE_PRIVATE).edit()
                                    .remove("records").putString("revision", UUID.randomUUID().toString()).commit()
                            ) { "Could not revoke saved personal privacy setup before restoring." }
                            if (favoriteIds != null && effective.includes(CompleteBackupSection.CONVERSATIONS)) {
                                val matches = favoriteIds.sumOf { database.messageDao().updateFavoriteIfPresent(it, true) }
                                require(matches > 0) { "No saved replies matched this favourites backup. Your data is unchanged." }
                                statisticsNotice += " Matched $matches of $originalFavoriteCount saved replies."
                            }
                            if (sectionRestore != null) {
                                var copied = 0L
                                var published = 0L
                                var lastUpdate = 0L
                                sectionRestore.copy({ operationContext.ensureActive() }) { count ->
                                    copied += count
                                    val now = System.nanoTime()
                                    if (lastUpdate == 0L || now - lastUpdate >= 150_000_000L) {
                                        onProgress(RestoreProgress(RestorePhase.APPLYING, rowsCopied = copied))
                                        published = copied
                                        lastUpdate = now
                                    }
                                }
                                if (copied != published) onProgress(RestoreProgress(RestorePhase.APPLYING, rowsCopied = copied))
                            }
                            if (selectedPaths.isNotEmpty()) {
                                report(RestorePhase.FILES)
                                replacement.apply()
                            }
                            run {
                                database.openHelper.writableDatabase.execSQL(
                                    "INSERT OR REPLACE INTO $RESTORE_MARKER_TABLE(singleton, transaction_id) VALUES (1, ?)",
                                    arrayOf(restoreTransactionId)
                                )
                            }
                            if (restoreSecrets) {
                                report(RestorePhase.CREDENTIALS)
                                replaceSecrets(selectedSecrets, effective)
                            }
                            if (effective.includes(CompleteBackupSection.MEMORY)) {
                                restoreStep("The memory store did not respond. Try again.") { memoryStore?.restorePortable(selectedSecrets, protectedMemory) }
                            }
                            if (restorePreferences) {
                                report(RestorePhase.SETTINGS)
                                val live = database.openHelper.writableDatabase
                                val existingIds = live.query("SELECT chat_id FROM chats_v2").use { rows ->
                                    buildSet { while (rows.moveToNext()) add(rows.getInt(0)) }
                                }
                                var nextPreferences = if (restoreSettings) PluginBackupPreferences.sanitizeAcademic(manifest.preferences) else PluginBackupPreferences.merge(oldPreferences, manifest.preferences)
                                if (restoreSettings || restoreConversations) {
                                    val restoredIds = if (restoreConversations && source != null) {
                                        source.query("SELECT chat_id FROM chats_v2").use { rows ->
                                            buildMap<Int, Int> { while (rows.moveToNext()) rows.getInt(0).let { put(it, it) } }
                                        }
                                    } else {
                                        null
                                    }
                                    val combined = ConversationCombinedPortable.restore(
                                        currentRaw = oldPreferences[ConversationCombinedPortable.FEATURE_KEY]?.value,
                                        incomingRaw = manifest.preferences[ConversationCombinedPortable.FEATURE_KEY]?.value,
                                        snapshot = manifest.conversationSettings,
                                        restoredIdMap = restoredIds,
                                        existingChatIds = existingIds,
                                        replaceGlobalSettings = restoreSettings,
                                        baseRaw = nextPreferences[ConversationCombinedPortable.FEATURE_KEY]?.value
                                    )
                                    nextPreferences = nextPreferences + (ConversationCombinedPortable.FEATURE_KEY to BackupValue("string", combined))
                                }
                                nextPreferences = GitHubBackupPreferences.restore(
                                    nextPreferences, oldPreferences, manifest.preferences,
                                    manifest.conversationSettings,
                                    restoringChats = restoreConversations && source != null,
                                    restoreGlobal = restoreSettings || effective.includes(CompleteBackupSection.TOOLS),
                                    existingChatIds = existingIds,
                                    connections = live.query("SELECT connection_uid FROM tool_connections").use { rows ->
                                        buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
                                    },
                                    profiles = live.query("SELECT uid FROM platform_v2").use { rows ->
                                        buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
                                    }
                                )
                                val nextShared = if (restoreSettings) {
                                    if (effective.includes(CompleteBackupSection.STATISTICS)) manifest.sharedPreferences else manifest.sharedPreferences - PROFILE_STATISTICS_PREFERENCES
                                } else if (CompleteBackupSection.STATISTICS in effective.sections) {
                                    oldShared + (dev.chungjungsoo.gptmobile.data.backup.PROFILE_STATISTICS_PREFERENCES to manifest.sharedPreferences[dev.chungjungsoo.gptmobile.data.backup.PROFILE_STATISTICS_PREFERENCES].orEmpty())
                                } else {
                                    oldShared
                                }.let { shared ->
                                    if (effective.includes(CompleteBackupSection.TOOLS) && "github_workspace" in manifest.sharedPreferences) shared + ("github_workspace" to manifest.sharedPreferences.getValue("github_workspace")) else shared
                                }
                                restoreStep("The settings store did not respond. Try again.") {
                                    val draftRooms = if (restoreSettings || restoreConversations) database.chatRoomDao() else null
                                    preferences.replace(nextPreferences, nextShared, draftRooms)
                                }
                            }
                            if (selectedPaths.any(CompleteBackupFiles::isPluginPath)) {
                                restoreStep("The plugin registry did not respond. Try again.") { nativePlugins?.reload() }
                            }
                            if (restoreSettings) {
                                manifest.protection?.let { protection ->
                                    restoreStep("Backup protection did not respond. Try again.") { saveProtection(protection.copy(password = oldProtection.password)) }
                                }
                            }
                            report(RestorePhase.COMMITTING)
                        }
                    } catch (error: Throwable) {
                        if (applying) {
                            withContext(NonCancellable) {
                                // Neither a detached UI nor a failed progress observer may prevent recovery.
                                try {
                                    report(RestorePhase.ROLLING_BACK)
                                } finally {
                                    restoreStep("Recovery is still pending. Restart the app before trying again.", 180_000L) { recoverInterruptedRestore() }
                                }
                            }
                        }
                        throw error
                    }

                    settings.invalidatePlatformCache()
                    report(RestorePhase.CLEANUP)
                    if (selectedPaths.isNotEmpty()) replacement.cleanup()
                    if (benchmarkImportJson != null) {
                        // The chats and settings are already saved. Results that cannot be imported now
                        // must neither report a failed restore nor block the next backup.
                        val outcome = skips.optional(CompleteBackupSection.STATISTICS, "Benchmark results could not be imported. Current results were preserved.") {
                            var imported: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBackupImportOutcome? = null
                            restoreStep("Benchmark import timed out.", 180_000L) { imported = benchmarkStore.importCommittedBackupJson(benchmarkImportJson) }
                            requireNotNull(imported)
                        }
                        if (outcome == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBackupImportOutcome.RETAINED_PENDING_OWNERSHIP) {
                            skips.add(CompleteBackupSection.STATISTICS, dev.chungjungsoo.gptmobile.data.benchmark.BENCHMARK_BACKUP_RETAINED_NOTICE)
                        }
                    }
                    restoreStep("Data was saved. Restart the app to finish clearing the recovery record.") { restoreJournal.clear() }
                    clearRestoreMarker()
                }
            } finally {
                if (lockToolState) dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.unlock()
            }
            if (mediaSections.isNotEmpty()) {
                try {
                    PortableStudioFiles.refreshMirrors(context.noBackupFilesDir, selectedPaths)
                    PortableStudioFiles.restoredIds(selectedPaths, CompleteBackupSection.STUDIO_IMAGES).takeIf { it.isNotEmpty() }?.let { ids ->
                        dev.chungjungsoo.gptmobile.studio.StudioLibrary.get(context).reload(ids)
                    }
                    PortableStudioFiles.restoredIds(selectedPaths, CompleteBackupSection.STUDIO_MODELS).takeIf { it.isNotEmpty() }?.let { ids ->
                        dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary.open(context).reload(ids)
                    }
                    selectedPaths.filter { PortableStudioFiles.section(it) == CompleteBackupSection.REPLY_HIGHLIGHTS }
                        .map { it.removePrefix(PortableStudioFiles.PREFIX).substringAfter('/').substringBefore('/').toInt() }
                        .distinct().forEach { dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore.notifyRestored(context.noBackupFilesDir, it) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    statisticsNotice += " Saved media was restored. Restart the app to refresh the library."
                }
            }
            if (effective.includes(CompleteBackupSection.CREDENTIALS) || effective.includes(CompleteBackupSection.TOOLS)) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.clear()
            if (restoreConversations || effective.includes(CompleteBackupSection.TOOLS)) {
                restoreStep("Data was saved. Restart the app before using GitHub chats.") {
                    githubDecisions?.resetAfterRestore()?.forEach { githubNotifications?.dismiss(it) }
                }
            }
        } finally {
            snapshot?.close()
        }

        if (conversationRecovery != null || researchSnapshot != null || researchStatisticsSnapshot != null || statisticsSnapshot != null) {
            report(RestorePhase.RESEARCH)
        }
        conversationRecovery?.let { recovery ->
            statisticsNotice += researchRecoveryNotice {
                restoreStep("Research task recovery timed out.", 180_000L) {
                    requireNotNull(researchBackup).restoreConversationRecovery(recovery)
                }
            }
        }
        if (researchSnapshot != null) {
            try {
                restoreStep("Research import timed out.", 180_000L) {
                    requireNotNull(researchBackup).restore(researchSnapshot, effective, dev.chungjungsoo.gptmobile.data.research.researchHash(File(staging, "research-feature.json").readText()), staging)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                statisticsNotice += " Research evidence was not restored; current research was preserved. Resolve article jobs or identity conflicts and retry."
            }
        }
        if (researchStatisticsSnapshot != null) {
            try {
                restoreStep("Research statistics import timed out.", 180_000L) {
                    requireNotNull(researchBackup).restoreStatistics(researchStatisticsSnapshot)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                statisticsNotice += " Research statistics were not restored; existing receipt totals were preserved."
            }
        }
        if (statisticsSnapshot != null) {
            try {
                restoreStep("Tool statistics import timed out.", 180_000L) { toolStatistics.restore(statisticsSnapshot) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                statisticsNotice += " Tool statistics could not be restored. Current statistics were preserved."
            }
        }
        report(RestorePhase.FINALIZING)
        return BackupRestoreResult(
            true,
            (if (convertedLegacy) "Legacy backup converted to the current format. " else "") + "Restored: " + (effective.sections - skips.sections)
                .sortedBy { it.ordinal }
                .joinToString { section -> if (favoriteIds != null && section == CompleteBackupSection.CONVERSATIONS) "favourites" else section.displayName() } + "." + statisticsNotice + skips.text
        )
    }

    private fun shouldStage(path: String, requested: CompleteBackupSelection): Boolean = when {
        CompleteBackupFiles.isLocalDiagnosticPath(path) -> false
        path.startsWith(PortableStudioFiles.PREFIX) -> PortableStudioFiles.section(path) in requested.sections
        path == "database.sqlite" -> requested.sections.any(::isDatabaseSection)
        path in setOf("tool-statistics.json", "research-statistics.ndjson", BENCHMARK_PATH) -> requested.includes(CompleteBackupSection.STATISTICS)
        path == HEALTH_PATH -> requested.includes(CompleteBackupSection.HEALTH_DATA)
        path == "research-feature.json" -> requested.sections.any { it in dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup.SECTIONS }
        path.startsWith("internal/research-history/recovery-corpora/") -> requested.includes(CompleteBackupSection.AGENT_HISTORY) && requested.includes(CompleteBackupSection.CHAT_RESEARCH)
        path.startsWith("internal/research-history/") -> requested.includes(CompleteBackupSection.CONVERSATIONS) || requested.sections.any { it in dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup.SECTIONS }
        CompleteBackupFiles.isGitHubDraftPath(path) -> requested.includes(CompleteBackupSection.GITHUB_WORKSPACE)
        CompleteBackupFiles.isPluginPath(path) -> requested.includes(CompleteBackupSection.TOOLS)
        isModelArchivePath(path) -> requested.includes(CompleteBackupSection.LOCAL_MODELS)
        else -> requested.includes(CompleteBackupSection.ATTACHMENTS)
    }

    private suspend fun convertLegacy(
        payload: LegacyBackupConverter.Payload,
        staging: File,
        requested: CompleteBackupSelection,
        checkActive: () -> Unit
    ): CompleteBackupManifest {
        val file = File(staging, "database.sqlite")
        val selection = CompleteBackupSelection(payload.snapshotSelection.sections.intersect(requested.sections))
        if (selection.sections.any(::isDatabaseSection)) {
            database.withTransaction { CompleteBackupDatabase.snapshot(database.openHelper.writableDatabase, file, selection) }
        }
        val snapshot = openSnapshot(file)
        val settingsSelected = selection.includes(CompleteBackupSection.SETTINGS)
        val metadata = try {
            LegacyBackupConverter.convert(
                payload,
                snapshot,
                if (settingsSelected) preferences.read() else emptyMap(),
                if (settingsSelected) preferences.readShared() else emptyMap(),
                if (selection.includes(CompleteBackupSection.CREDENTIALS)) readSecrets(CompleteBackupSelection(setOf(CompleteBackupSection.CREDENTIALS))) else emptyMap(),
                requested,
                checkActive
            )
        } finally {
            snapshot.close()
        }
        return metadata.copy(files = mapOf("database.sqlite" to file.length()))
    }

    /** Authentication and compatibility checks use disposable files. No live snapshot is needed for preview. */
    suspend fun previewRestore(
        uri: Uri,
        legacyPassword: String? = null,
        recoveryKeyUri: Uri? = null,
        onProgress: (RestoreProgress) -> Unit = {}
    ): BackupRestorePreview = withContext(Dispatchers.IO) {
        val work = File(context.cacheDir, "complete-backup-preview-${UUID.randomUUID()}")
        try {
            check(work.mkdirs()) { "Could not create temporary backup storage." }
            val prepared = prepareRestoreArchive(uri, legacyPassword, recoveryKeyUri, work, onProgress)
            val operationContext = currentCoroutineContext()
            operationContext.ensureActive()
            onProgress(RestoreProgress(RestorePhase.VERIFYING))
            prepared.payload?.let { payload ->
                return@withContext BackupRestorePreview(
                    payload.available,
                    1,
                    prepared.sourceBytes,
                    true,
                    prepared.encrypted,
                    prepared.sourceSha256,
                    skippedChatCount = payload.skippedChatCount,
                    favoritesOnly = payload.favoriteIds != null
                )
            }
            val databasePreview = File(work, "preview.sqlite")
            val manifest = CompleteBackupArchive.inspect(
                prepared.archive,
                work.usableSpace - RESERVE,
                databasePreview,
                onProgress = { done, total ->
                    operationContext.ensureActive()
                    onProgress(RestoreProgress(RestorePhase.EXTRACTING, done, total))
                }
            ) { false }
            operationContext.ensureActive()
            val available = manifestSelection(manifest)
            val skips = RestoreSkips()
            if (available.includes(CompleteBackupSection.ATTACHMENTS)) noteLocalDiagnosticFiles(manifest, skips)
            val optional = manifest.files.filter { (path, size) ->
                size <= OPTIONAL_PREVIEW_BYTES && (path == BENCHMARK_PATH || path == HEALTH_PATH || CompleteBackupFiles.isPluginPath(path))
            }.keys
            if (optional.isNotEmpty()) {
                val staging = File(work, "optional").apply { check(mkdirs()) { "Could not create temporary backup storage." } }
                CompleteBackupArchive.read(prepared.archive, staging, work.usableSpace - RESERVE, includePath = { it in optional })
                checkOptionalFiles(staging, optional, available, manifest.secrets.keys, skips)
                staging.deleteRecursively()
            }
            prepared.archive.delete()
            operationContext.ensureActive()
            if (databasePreview.exists()) {
                onProgress(RestoreProgress(RestorePhase.VERIFYING))
                prepareSnapshot(databasePreview, validateOnly = true, skips = skips, checkActive = databaseProgress(RestorePhase.VERIFYING, onProgress)).close()
            }
            BackupRestorePreview(
                available = available,
                fileCount = manifest.files.size,
                expandedBytes = manifest.files.values.sum(),
                mediaBytes = CompleteBackupSelection.MEDIA.associateWith { section ->
                    manifest.files.filterKeys { PortableStudioFiles.section(it) == section }.values.sum()
                },
                convertedLegacy = false,
                encrypted = prepared.encrypted,
                sourceSha256 = prepared.sourceSha256,
                notices = skips.notices
            )
        } catch (_: AEADBadTagException) {
            error("The backup could not be unlocked. Check its password or recovery key.")
        } finally {
            work.deleteRecursively()
        }
    }

    private class PreparedRestoreArchive(
        val archive: File,
        val payload: LegacyBackupConverter.Payload?,
        val encrypted: Boolean,
        val sourceSha256: String,
        val sourceBytes: Long
    )

    private suspend fun prepareRestoreArchive(
        uri: Uri,
        legacyPassword: String?,
        recoveryKeyUri: Uri?,
        work: File,
        onProgress: (RestoreProgress) -> Unit
    ): PreparedRestoreArchive {
        val operationContext = currentCoroutineContext()
        fun report(phase: RestorePhase, completedBytes: Long = 0L, totalBytes: Long = 0L) {
            operationContext.ensureActive()
            onProgress(RestoreProgress(phase, completedBytes, totalBytes))
        }
        val archive = File(work, "archive.zip")
        var payload: LegacyBackupConverter.Payload? = null
        var encryptedArchive = false
        var sourceBytes = 0L
        val sourceDigest = java.security.MessageDigest.getInstance("SHA-256")
        RestoreDocument.read(context.contentResolver, uri) { raw, total ->
            var reading = true
            val counted = RestoreInput(raw, { operationContext.ensureActive() }) { bytes ->
                if (reading) report(RestorePhase.READING, bytes, total)
            }
            val input = java.security.DigestInputStream(counted, sourceDigest).buffered(64 * 1024)
            input.mark(64)
            val header = readBackupHeader(input)
            input.reset()

            if (LegacyBackupConverter.isPlainUserBackup(header)) {
                report(RestorePhase.VERIFYING)
                payload = LegacyBackupConverter.decodePlainUserBackup(input)
                require(input.read() == -1) { "The backup contains unexpected trailing data." }
                sourceBytes = counted.bytesRead
                return@read
            }
            if (header.copyOfRange(0, 7).decodeToString() == "GPTBKUP") {
                encryptedArchive = true
                report(RestorePhase.DECRYPTING)
                payload = LegacyBackupConverter.decode(input, header[8].toInt(), legacyPassword?.takeIf(String::isNotEmpty))
                require(input.read() == -1) { "The backup contains unexpected trailing data." }
                sourceBytes = counted.bytesRead
                return@read
            }

            val isLegacyComplete = header.copyOfRange(0, 8).decodeToString() == "GPTFULL1"
            val isPasswordlessComplete = header.copyOfRange(0, 8).decodeToString() == "GPTFULL2"
            val isZip = header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()

            encryptedArchive = isLegacyComplete || isPasswordlessComplete || (header.copyOfRange(0, 8).decodeToString() == "GPTFULL3")
            reading = !encryptedArchive
            when {
                header.copyOfRange(0, 8).decodeToString() == "GPTFULL3" -> {
                    input.mark(64)
                    val keyId = CompleteBackupCrypto.readPortableKeyId(input)
                    input.reset()
                    val key = if (recoveryKeyUri != null) {
                        RestoreDocument.read(context.contentResolver, recoveryKeyUri) { keyInput, _ ->
                            CompleteBackupCrypto.readRecoveryKey(RestoreInput(keyInput, { operationContext.ensureActive() }) {})
                        }
                    } else {
                        secretVault.read(recoveryKeyReference(keyId)) ?: error("Select the recovery key saved with this backup. No password is required.")
                    }
                    try {
                        report(RestorePhase.DECRYPTING)
                        CompleteBackupCrypto.decryptPortable(input, archive, key, work.usableSpace - RESERVE) { done, total ->
                            report(RestorePhase.DECRYPTING, done, total)
                        }
                    } finally {
                        key.fill(0)
                    }
                }
                isPasswordlessComplete -> {
                    val backupKey = requireExistingBackupKey()
                    try {
                        report(RestorePhase.DECRYPTING)
                        CompleteBackupCrypto.decryptWithKey(input, archive, backupKey, work.usableSpace - RESERVE) { done, total ->
                            report(RestorePhase.DECRYPTING, done, total)
                        }
                    } finally {
                        backupKey.fill(0)
                    }
                }
                isLegacyComplete -> {
                    val password = legacyPassword?.takeIf(String::isNotBlank)
                        ?: error("This backup is password protected. Enter its password.")
                    report(RestorePhase.DECRYPTING)
                    CompleteBackupCrypto.decrypt(input, archive, password, work.usableSpace - RESERVE) { done, total ->
                        report(RestorePhase.DECRYPTING, done, total)
                    }
                }
                isZip -> runInterruptible { copyArchiveWithLimit(input, archive, work.usableSpace - RESERVE) }
                else -> error("Select a Nexus AI backup file.")
            }
            sourceBytes = counted.bytesRead
        }
        operationContext.ensureActive()
        return PreparedRestoreArchive(archive, payload, encryptedArchive, sourceDigest.digest().joinToString("") { "%02x".format(it) }, sourceBytes)
    }

    // A document provider can return fewer bytes than requested even for a valid header.
    private fun readBackupHeader(input: java.io.InputStream): ByteArray = try {
        ByteArray(9).also { java.io.DataInputStream(input).readFully(it) }
    } catch (_: java.io.EOFException) {
        error("The backup is incomplete. Select another file.")
    }

    /** One provider open for the entire unlock decision, including recent backups. */
    internal suspend fun restoreRequirement(uri: Uri): RestoreRequirement = withContext(Dispatchers.IO) {
        RestoreDocument.read(context.contentResolver, uri) { raw, _ ->
            val operationContext = currentCoroutineContext()
            val input = RestoreInput(raw, { operationContext.ensureActive() }) {}.buffered(64)
            input.mark(64)
            val header = readBackupHeader(input)
            val magic = header.copyOfRange(0, 8).decodeToString()
            when {
                magic.startsWith("GPTBKUP") && header[7].toInt() == 1 -> RestoreRequirement.OPTIONAL_PASSWORD
                magic == "GPTFULL1" || (magic.startsWith("GPTBKUP") && header[7].toInt() == 2) -> RestoreRequirement.PASSWORD
                magic == "GPTFULL3" -> {
                    input.reset()
                    val key = secretVault.read(recoveryKeyReference(CompleteBackupCrypto.readPortableKeyId(input)))
                    if (key == null) {
                        RestoreRequirement.RECOVERY_KEY
                    } else {
                        key.fill(0)
                        RestoreRequirement.NONE
                    }
                }
                else -> RestoreRequirement.NONE
            }
        }
    }

    suspend fun requiresPassword(uri: Uri): Boolean = restoreRequirement(uri) == RestoreRequirement.PASSWORD

    suspend fun requiresRecoveryKey(uri: Uri): Boolean = restoreRequirement(uri) == RestoreRequirement.RECOVERY_KEY

    private fun recoveryKeyReference(id: ByteArray): String = "backup-recovery-" + id.joinToString("") { "%02x".format(it) }

    private fun copyArchiveWithLimit(input: java.io.InputStream, target: File, maxBytes: Long) {
        require(maxBytes > 0) { "Insufficient free space to restore the backup." }
        target.outputStream().buffered().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= maxBytes) { "Backup is too large for the available storage." }
                output.write(buffer, 0, count)
            }
        }
    }

    /** Reset the idle deadline only when migrations, table checks or row batches actually advance. */
    private suspend fun databaseProgress(phase: RestorePhase, onProgress: (RestoreProgress) -> Unit): () -> Unit {
        val context = currentCoroutineContext()
        var lastReport = System.nanoTime()
        var checkpoints = 0L
        return {
            context.ensureActive()
            checkpoints++
            val now = System.nanoTime()
            if (now - lastReport >= 1_000_000_000L) {
                onProgress(RestoreProgress(phase, databaseCheckpoint = checkpoints))
                lastReport = now
            }
        }
    }

    /** Rebuild in a fresh Room schema instead of trusting the exporting installation's schema identity. */
    private fun prepareSnapshot(
        file: File,
        validateOnly: Boolean = false,
        selection: CompleteBackupSelection? = null,
        skips: RestoreSkips? = null,
        checkActive: () -> Unit
    ): ChatDatabaseV2 {
        val prepared = openSnapshot(File(file.parentFile, "restore-prepared.sqlite"))
        try {
            val target = prepared.openHelper.writableDatabase
            val originalVersion = android.database.sqlite.SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY
            ).use { it.version }
            require(originalVersion in 1..target.version) {
                "This backup uses database version $originalVersion. Update the app to a version that supports it; your current data is unchanged."
            }
            val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(file.absolutePath)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(originalVersion) {
                        override fun onCreate(db: SupportSQLiteDatabase) = error("The backup database is missing.")
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    }).build()
            )
            helper.use {
                val source = it.writableDatabase
                // Use Room's complete path so direct upgrades (such as 49 -> 51)
                // avoid manufacturing an obsolete intermediate gateway archive.
                val migrations = RoomDatabase.MigrationContainer().apply {
                    addMigrations(*ChatDatabaseV2Migrations.ALL_MIGRATIONS)
                }.findMigrationPath(source.version, target.version)
                    ?: error("No upgrade path exists for this backup. Your current data is unchanged.")
                // Android SQLite with legacy_alter_table enabled only redirects foreign keys
                // on rename when FK enforcement is on. The alternate v50 schema renames
                // Gateway tables and creates unrelated replacements with their old names.
                if (source.version == 50) source.setForeignKeyConstraintsEnabled(true)
                source.beginTransaction()
                try {
                    for (migration in migrations) {
                        checkActive()
                        migration.migrate(source)
                        source.version = migration.endVersion
                    }
                    dev.chungjungsoo.gptmobile.data.database.AgentToolBindingDatabase.enforceBuiltInUniqueness(source)
                    val oversizedDebug = if (validateOnly || selection == null || selection.includes(CompleteBackupSection.CONVERSATIONS)) {
                        CompleteBackupDatabase.removeOversizedDebugRequests(source, checkActive)
                    } else {
                        0
                    }
                    if (oversizedDebug > 0) {
                        skips?.add(
                            CompleteBackupSection.CONVERSATIONS,
                            countText(oversizedDebug, "oversized debug capture was", "oversized debug captures were") +
                                " left out so your chats can be restored. The original backup still contains these captures."
                        )
                    }
                    val orphans = CompleteBackupDatabase.removeOrphans(source, checkActive)
                    if (orphans > 0) skips?.add(CompleteBackupSection.CONVERSATIONS, leftoverRecords(orphans))
                    if (validateOnly) {
                        CompleteBackupDatabase.validate(source, target, checkActive)
                    } else {
                        // restore() validates the migrated source before copying into this fresh schema.
                        target.beginTransaction()
                        try {
                            CompleteBackupDatabase.restore(source, target, selection, checkActive)
                            target.query("PRAGMA foreign_key_check").use { rows ->
                                require(!rows.moveToFirst()) { "The backup contains incomplete relationships. Your current data is unchanged." }
                            }
                            target.setTransactionSuccessful()
                        } finally {
                            target.endTransaction()
                        }
                    }
                    source.setTransactionSuccessful()
                } finally {
                    source.endTransaction()
                }
            }
            return prepared
        } catch (error: Throwable) {
            prepared.close()
            throw error
        }
    }

    private fun openSnapshot(file: File): ChatDatabaseV2 = Room.databaseBuilder(context, ChatDatabaseV2::class.java, file.absolutePath)
        .addMigrations(*ChatDatabaseV2Migrations.ALL_MIGRATIONS)
        .addCallback(dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotDatabase.callback)
        .addCallback(dev.chungjungsoo.gptmobile.data.database.AgentToolBindingDatabase.callback)
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
        .build()

    /** What had to be removed from a disposable copy. */
    private class CopyCleanup(val prompts: Int, val attachments: Int = 0)

    private fun clearAttachments(db: SupportSQLiteDatabase): CopyCleanup {
        db.execSQL("UPDATE messages_v2 SET attachments = '[]' WHERE attachments != '[]'")
        db.execSQL("UPDATE chats_v2 SET draft_attachments = '[]' WHERE draft_attachments != '[]'")
        return CopyCleanup(rewritePrompts(db) { emptyList() })
    }

    /** A null path means that the file is not available. Its attachment is left out of this copy. */
    private fun rewriteAttachments(db: SupportSQLiteDatabase, transform: (String) -> String?): CopyCleanup {
        var missing = 0
        fun rewrite(attachments: List<ChatAttachment>): List<ChatAttachment> = attachments.mapNotNull { attachment ->
            val local = transform(attachment.localFilePath)
            if (local == null) {
                missing++
                return@mapNotNull null
            }
            attachment.copy(localFilePath = local, preparedFilePath = transform(attachment.preparedFilePath).orEmpty())
        }
        listOf(Triple("chats_v2", "chat_id", "draft_attachments"), Triple("messages_v2", "message_id", "attachments")).forEach { (table, key, column) ->
            keys(db, "SELECT $key FROM $table WHERE $column != '[]'").forEach { id ->
                // Media metadata can be larger than one read window.
                val attachments = json.decodeFromString<List<ChatAttachment>>(BackupRows.text(db, table, column, key, id).orEmpty().ifBlank { "[]" })
                db.execSQL("UPDATE $table SET $column = ? WHERE $key = ?", arrayOf(json.encodeToString(rewrite(attachments)), id))
            }
        }
        val prompts = rewritePrompts(db, ::rewrite)
        return CopyCleanup(prompts, missing)
    }

    private fun rewritePrompts(db: SupportSQLiteDatabase, rewrite: (List<ChatAttachment>) -> List<ChatAttachment>): Int {
        var unreadable = 0
        keys(db, "SELECT id FROM pending_prompts").forEach { id ->
            val payload = runCatching {
                json.decodeFromString<dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload>(BackupRows.text(db, "pending_prompts", "payload", "id", id).orEmpty())
            }.getOrNull()
            if (payload == null) {
                // The app cannot send it either. One damaged queue entry must not block every chat.
                db.execSQL("DELETE FROM pending_prompts WHERE id = ?", arrayOf(id))
                unreadable++
            } else if (payload.attachments.isNotEmpty()) {
                db.execSQL("UPDATE pending_prompts SET payload = ? WHERE id = ?", arrayOf(json.encodeToString(payload.copy(attachments = rewrite(payload.attachments))), id))
            }
        }
        return unreadable
    }

    private fun keys(db: SupportSQLiteDatabase, sql: String): List<Any> = db.query(sql).use { rows ->
        buildList { while (rows.moveToNext()) add(if (rows.getType(0) == android.database.Cursor.FIELD_TYPE_INTEGER) rows.getLong(0) else rows.getString(0)) }
    }

    /** Returns the number of finished models without a file. Those are removed only from a restore copy. */
    private fun validateModels(db: SupportSQLiteDatabase, paths: Set<String>, removeMissing: Boolean = false): Int {
        val missing = mutableListOf<Long>()
        db.query("SELECT relative_directory, file_name, status, rowid FROM local_models").use { rows ->
            while (rows.moveToNext()) {
                val path = "${rows.getString(0)}/${rows.getString(1)}"
                require(path.startsWith("models/")) { "Unsupported model location in backup." }
                CompleteBackupArchive.validatePath("external/$path")
                if (rows.getString(2) == "READY" && "internal/$path" !in paths && "external/$path" !in paths) {
                    require(removeMissing) { "A downloaded model is missing. Remove it or download it again before backing up." }
                    missing += rows.getLong(3)
                }
            }
        }
        missing.forEach { db.execSQL("DELETE FROM local_models WHERE rowid = ?", arrayOf<Any>(it)) }
        return missing.size
    }

    /** Checks the small files of optional parts. The preview and the restore use the same rules. */
    private suspend fun checkOptionalFiles(
        staging: File,
        requested: Set<String>,
        selection: CompleteBackupSelection,
        secretReferences: Set<String>,
        skips: RestoreSkips
    ): RestoreOptionalFiles {
        val unusable = mutableSetOf<String>()
        var benchmarkJson: String? = null
        if (BENCHMARK_PATH in requested) {
            if (skips.optional(CompleteBackupSection.STATISTICS, dev.chungjungsoo.gptmobile.data.benchmark.BENCHMARK_BACKUP_RETAINED_NOTICE) { benchmarkStore.ensureBackupReplacementAllowed() } != null) {
                benchmarkJson = skips.optional(CompleteBackupSection.STATISTICS, "Benchmark results use an unsupported format and were left out. Current results were preserved.") {
                    File(staging, BENCHMARK_PATH).readText().also(benchmarkStore::validateBackupJson)
                }
            }
            if (benchmarkJson == null) unusable += BENCHMARK_PATH
        }
        if (HEALTH_PATH in requested) {
            skips.optional(CompleteBackupSection.HEALTH_DATA, "Imported health data could not be read and was left out. Current health data was preserved.", whole = true) {
                requireNotNull(dev.chungjungsoo.gptmobile.data.health.HealthConnectLocalImportCodec.decode(File(staging, HEALTH_PATH).readBytes()))
            } ?: unusable.add(HEALTH_PATH)
        }
        if (selection.includes(CompleteBackupSection.TOOLS)) unusable += unusablePlugins(staging, requested, secretReferences, skips)
        return RestoreOptionalFiles(requested - unusable, benchmarkJson)
    }

    /**
     * A plugin can leave the catalogue or change its package after a backup was made. It has to be
     * installed again, but it must not keep the user from restoring everything else.
     */
    private fun unusablePlugins(staging: File, paths: Set<String>, importedSecretRefs: Set<String>, skips: RestoreSkips): Set<String> {
        val packagePrefix = "internal/plugin-installations/optional_marketplace_v1/"
        val packages = paths.filter { it.startsWith(packagePrefix) }
        val unusable = packages.filterTo(mutableSetOf()) { path ->
            val packageFile = File(staging, path)
            runCatching {
                val entry = requireNotNull(dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.find(path.removePrefix(packagePrefix).removeSuffix(".zip")))
                require(packageFile.length() in 1..dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceDownloadPolicy.MAX_PACKAGE_BYTES.toLong())
                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceDownloadPolicy.verifyPackage(entry, packageFile.readBytes())
            }.isFailure
        }
        fun report(count: Int) {
            if (count > 0) skips.add(CompleteBackupSection.TOOLS, countText(count, "plugin was", "plugins were") + " left out because the package is no longer available. Install again from Plugins.")
        }
        val removed = unusable.mapTo(mutableSetOf()) { it.removePrefix(packagePrefix).removeSuffix(".zip") }
        val registryPath = "internal/plugin-installations/native-marketplace-v1.json"
        if (registryPath !in paths) {
            report(removed.size)
            return unusable
        }
        val registryFile = File(staging, registryPath)
        val saved = runCatching {
            json.decodeFromString<Map<String, dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation>>(registryFile.readText())
        }.getOrElse {
            skips.add(CompleteBackupSection.TOOLS, "Installed plugins could not be read and were left out. Current plugins were preserved.")
            return packages.toSet() + registryPath
        }
        val catalogIds = (
            dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.packages +
                dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.legacyPackages
            ).mapTo(mutableSetOf()) { it.id }
        val records = saved.filterKeys { it in catalogIds && it !in removed }
        report((removed + (saved.keys - records.keys)).size)
        val safeRecords = records.mapValues { (_, record) ->
            val missingKey = record.credentialRef != null && record.credentialRef !in importedSecretRefs
            val configs = record.endpointConfigs.mapValues { (_, config) ->
                if (config.secretRef != null && config.secretRef !in importedSecretRefs) config.copy(secretRef = null) else config
            }
            val missingEndpointKey = configs.filterKeys { it !in record.disabledOperations }.values.any {
                it.authType != dev.chungjungsoo.gptmobile.data.marketplace.EndpointAuthType.NONE && it.secretRef == null
            }
            record.copy(enabled = record.enabled && !missingKey && !missingEndpointKey, credentialRef = if (missingKey) null else record.credentialRef, endpointConfigs = configs)
        }
        registryFile.writeText(json.encodeToString(safeRecords))
        return unusable
    }

    private fun isDraftKeyValue(encoded: String): Boolean {
        val key = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return false
        return try {
            key.size == 32
        } finally {
            key.fill(0)
        }
    }

    private fun countText(count: Int, one: String, many: String) = "$count ${if (count == 1) one else many}"

    private fun noteLocalDiagnosticFiles(manifest: CompleteBackupManifest, skips: RestoreSkips) {
        val count = manifest.files.keys.count(CompleteBackupFiles::isLocalDiagnosticPath)
        if (count > 0) {
            skips.add(
                CompleteBackupSection.ATTACHMENTS,
                countText(count, "old diagnostic log file was", "old diagnostic log files were") +
                    " left out. Logs on this device were kept."
            )
        }
    }

    private fun unreadablePrompts(count: Int) = countText(count, "queued message", "queued messages") + " could not be read and " + (if (count == 1) "was" else "were") + " left out."

    private fun leftoverRecords(count: Int) = countText(count, "leftover record", "leftover records") + " without a chat " + (if (count == 1) "was" else "were") + " left out."

    private fun clearMissingToolSecrets(db: SupportSQLiteDatabase, importedSecretRefs: Set<String>) {
        val refs = importedSecretRefs.filter { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
        listOf("tool_connections", "platform_v2", "provider_connections").forEach { table ->
            val columns = db.query("PRAGMA table_info(`$table`)").use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            if ("secret_ref" !in columns) return@forEach
            if (refs.isEmpty()) {
                db.execSQL("UPDATE `$table` SET secret_ref = NULL WHERE secret_ref IS NOT NULL")
            } else {
                val placeholders = refs.joinToString(",") { "?" }
                db.execSQL("UPDATE `$table` SET secret_ref = NULL WHERE secret_ref IS NOT NULL AND secret_ref NOT IN ($placeholders)", arrayOf<Any>(*refs.toTypedArray()))
            }
        }
    }

    private suspend fun readSecrets(selection: CompleteBackupSelection, includeGitHubForRollback: Boolean = false): Map<String, String> {
        val githubReferences = githubCredentialReferences(database.toolConnectionDao().getAllConnections())
        val refs = (
            secretVault.references() +
                database.platformDao().getPlatforms().mapNotNull { it.secretRef } +
                database.toolConnectionDao().getAllConnections().mapNotNull { it.secretRef }
            ).filter { reference ->
            val rollbackCredential = includeGitHubForRollback && selection.includes(CompleteBackupSection.CREDENTIALS) && (reference in githubReferences || reference.startsWith("github-oauth-session-"))
            !reference.startsWith("gateway_scope_") && (rollbackCredential || secretBelongsTo(reference, selection))
        }
        val portableMemory = if (selection.includes(CompleteBackupSection.MEMORY)) memoryStore?.exportPortable().orEmpty() else emptyMap()
        return buildMap {
            putAll(portableMemory)
            refs.filterNot { portableMemory.isNotEmpty() && (it == FactVaultRepository.VAULT_REFERENCE || it.startsWith("memory-part-")) }.forEach { reference ->
                secretVault.read(reference)?.let { bytes ->
                    try {
                        put(reference, Base64.getEncoder().encodeToString(bytes))
                    } finally {
                        bytes.fill(0)
                    }
                }
            }
        }
    }

    private fun githubCredentialReferences(connections: List<dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection>): Set<String> =
        connections.filter { connection ->
            connection.type == "GITHUB" || connection.marketplaceProviderId.orEmpty().contains("github", true) || dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.forConnection(connection).id == dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB
        }.flatMap { connection -> listOfNotNull(connection.secretRef, "connection_${connection.connectionUid}", dev.chungjungsoo.gptmobile.data.security.EndpointSecrets.reference(connection.connectionUid), dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.sessionReference(connection.connectionUid), dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.bindingReference(connection.connectionUid)) }.toSet()

    private fun githubCredentialReferences(source: SupportSQLiteDatabase): Set<String> {
        val connections = source.query("SELECT connection_uid, name, alias, type, endpoint_url, secret_ref, marketplace_provider_id, marketplace_origin FROM tool_connections").use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection(
                            rows.getString(0), rows.getString(1), rows.getString(2), rows.getString(3), if (rows.isNull(4)) null else rows.getString(4), "NONE", if (rows.isNull(5)) null else rows.getString(5), null,
                            marketplaceProviderId = if (rows.isNull(6)) null else rows.getString(6), marketplaceOrigin = rows.getString(7)
                        )
                    )
                }
            }
        }
        return githubCredentialReferences(connections)
    }

    private fun secretBelongsTo(reference: String, selection: CompleteBackupSelection): Boolean = when {
        reference == dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionVault.KEY -> false
        reference.startsWith("gateway_scope_") -> false
        reference.startsWith("github-oauth-session-") || reference.startsWith("github-account-binding-") -> selection.includes(CompleteBackupSection.CREDENTIALS)
        reference.startsWith("github-") || reference.startsWith("mcp_oauth_pending_") -> false
        dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore.isDraftKey(reference) -> selection.includes(CompleteBackupSection.GITHUB_WORKSPACE)
        reference.startsWith("openrouter-management-") || reference == "privacy_openrouter_management" -> false
        reference.startsWith("share-") || reference.startsWith(RestoreStoreJournal.PREFIX) -> false
        reference.startsWith("memory-portable-") -> selection.includes(CompleteBackupSection.MEMORY)
        reference.startsWith("workspace-memory-") -> selection.includes(CompleteBackupSection.MEMORY)
        reference == BACKUP_PASSWORD_REF || reference == BACKUP_KEY_REF || reference.startsWith("backup-recovery-") -> false
        reference == FactVaultRepository.VAULT_REFERENCE || reference.startsWith("memory-part-") -> selection.includes(CompleteBackupSection.MEMORY)
        else -> selection.includes(CompleteBackupSection.CREDENTIALS)
    }

    private fun validateSecrets(values: Map<String, String>) {
        values.forEach { (reference, encoded) ->
            require(Regex("[A-Za-z0-9_-]{1,128}").matches(reference)) { "Invalid credential reference." }
            val bytes = Base64.getDecoder().decode(encoded)
            try {
                require(bytes.size <= 64 * 1024) { "Invalid credential size." }
            } finally {
                bytes.fill(0)
            }
        }
    }

    private suspend fun replaceSecrets(values: Map<String, String>, selection: CompleteBackupSelection) {
        values.filterKeys { it != dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionVault.KEY && !it.startsWith("memory-portable-") && !it.startsWith("gateway_scope_") && it != "privacy_openrouter_management" }.forEach { (reference, encoded) ->
            val bytes = Base64.getDecoder().decode(encoded)
            try {
                restoreStep("Credential storage did not respond. Try again.") { secretVault.put(reference, bytes) }
            } finally {
                bytes.fill(0)
            }
        }
        restoreStep("Credential cleanup did not respond. Try again.") {
            (secretVault.references().filter { secretBelongsTo(it, selection) && !it.startsWith("github-account-binding-") }.toSet() - values.keys).forEach { secretVault.delete(it) }
            if (selection.includes(CompleteBackupSection.CREDENTIALS)) {
                secretVault.references().filter { (it == dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.PENDING_REFERENCE || it.startsWith("mcp_oauth_pending_")) && it !in values }.forEach { secretVault.delete(it) }
            }
        }
    }

    private suspend fun requireExistingBackupKey(): ByteArray {
        val key = secretVault.read(BACKUP_KEY_REF)
            ?: error(
                "This passwordless encrypted backup is protected by another app installation. " +
                    "Restore it from the installation that created it, or use an older password-based backup."
            )
        if (key.size != BACKUP_KEY_BYTES) {
            key.fill(0)
            error("The passwordless backup encryption key is invalid.")
        }
        return key
    }

    private fun isDatabaseSection(section: CompleteBackupSection): Boolean = when (section) {
        CompleteBackupSection.SETTINGS,
        CompleteBackupSection.CONVERSATIONS,
        CompleteBackupSection.PLATFORMS,
        CompleteBackupSection.TOOLS,
        CompleteBackupSection.LOCAL_MODELS,
        CompleteBackupSection.AGENT_HISTORY,
        CompleteBackupSection.STATISTICS,
        CompleteBackupSection.AMAZON_DATA -> true

        CompleteBackupSection.CREDENTIALS,
        CompleteBackupSection.GITHUB_WORKSPACE,
        CompleteBackupSection.ATTACHMENTS,
        CompleteBackupSection.MEMORY,
        CompleteBackupSection.HEALTH_DATA,
        CompleteBackupSection.RESEARCH_ARCHIVE,
        CompleteBackupSection.CHAT_RESEARCH,
        CompleteBackupSection.STUDIO_IMAGES,
        CompleteBackupSection.STUDIO_MODELS,
        CompleteBackupSection.REPLY_HIGHLIGHTS,
        CompleteBackupSection.RESEARCH_APPRAISALS -> false
    }

    private fun manifestSelection(manifest: CompleteBackupManifest): CompleteBackupSelection {
        val modern = manifest.sections.mapNotNull { raw ->
            runCatching { CompleteBackupSection.valueOf(raw) }.getOrNull()
        }.toSet()
        if (FactVaultRepository.VAULT_REFERENCE in manifest.secrets && CompleteBackupSection.CREDENTIALS in modern) {
            return CompleteBackupSelection(modern + CompleteBackupSection.MEMORY).normalized()
        }
        if (modern.isNotEmpty()) return CompleteBackupSelection(modern).normalized()

        // Compatibility with brief v2 development builds that used four broad section names.
        val legacySections = buildSet {
            if ("database" in manifest.sections) {
                add(CompleteBackupSection.CONVERSATIONS)
                add(CompleteBackupSection.PLATFORMS)
                add(CompleteBackupSection.TOOLS)
                add(CompleteBackupSection.LOCAL_MODELS)
                add(CompleteBackupSection.AGENT_HISTORY)
            }
            if ("settings" in manifest.sections) add(CompleteBackupSection.SETTINGS)
            if ("credentials" in manifest.sections) add(CompleteBackupSection.CREDENTIALS)
            if ("app_files" in manifest.sections) {
                add(CompleteBackupSection.ATTACHMENTS)
                add(CompleteBackupSection.LOCAL_MODELS)
            }
        }
        return CompleteBackupSelection(legacySections).normalized()
    }

    private fun isModelArchivePath(path: String): Boolean =
        path.substringAfter('/', missingDelimiterValue = path).startsWith("models/")

    private fun CompleteBackupSection.displayName(): String = when (this) {
        CompleteBackupSection.SETTINGS -> "settings"
        CompleteBackupSection.CONVERSATIONS -> "conversations"
        CompleteBackupSection.PLATFORMS -> "AI platforms"
        CompleteBackupSection.TOOLS -> "tool connections"
        CompleteBackupSection.CREDENTIALS -> "credentials"
        CompleteBackupSection.GITHUB_WORKSPACE -> "GitHub workspace drafts"
        CompleteBackupSection.MEMORY -> "memory"
        CompleteBackupSection.LOCAL_MODELS -> "local models"
        CompleteBackupSection.ATTACHMENTS -> "attachments"
        CompleteBackupSection.AGENT_HISTORY -> "agent history"
        CompleteBackupSection.STATISTICS -> "debug statistics"
        CompleteBackupSection.AMAZON_DATA -> "Amazon observations & manual watches"
        CompleteBackupSection.HEALTH_DATA -> "Health Connect data"
        CompleteBackupSection.RESEARCH_ARCHIVE -> "research archive"
        CompleteBackupSection.CHAT_RESEARCH -> "chat research"
        CompleteBackupSection.RESEARCH_APPRAISALS -> "article appraisals"
        CompleteBackupSection.STUDIO_IMAGES -> "Studio images"
        CompleteBackupSection.STUDIO_MODELS -> "3D Studio results"
        CompleteBackupSection.REPLY_HIGHLIGHTS -> "reply highlights"
    }

    /** A model download only conflicts with a backup or restore of the models themselves. */
    private fun ensureIdle(restoring: Boolean, models: Boolean) {
        val db = database.openHelper.writableDatabase
        if (models) {
            db.query("SELECT COUNT(*) FROM local_models WHERE status = 'DOWNLOADING'").use {
                it.moveToFirst()
                require(it.getInt(0) == 0) { "Finish or cancel model downloads before backing up or restoring models." }
            }
        }
        if (restoring) {
            db.query("SELECT COUNT(*) FROM agent_runs WHERE status IN ('QUEUED', 'RUNNING')").use {
                it.moveToFirst()
                require(it.getInt(0) == 0) { "Stop active chats before restoring." }
            }
        }
    }

    private suspend fun <T> withBackupState(block: suspend () -> T): T = mutex.withLock {
        currentCoroutineContext().ensureActive()
        val readinessLease = dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.enter()
        try {
            recoverWithMutationLocks()
            block()
        } finally {
            readinessLease.close()
        }
    }

    private suspend fun operation(block: suspend (File) -> BackupRestoreResult): BackupRestoreResult = withContext(Dispatchers.IO) {
        val work = File(context.cacheDir, "complete-backup-${UUID.randomUUID()}")
        try {
            check(work.mkdirs()) { "Could not create temporary backup storage." }
            block(work)
        } catch (error: CancellationException) {
            throw error
        } catch (_: AEADBadTagException) {
            BackupRestoreResult(false, "The encrypted backup could not be authenticated. It may be damaged, from another installation, or use a different legacy password.", failure = BackupFailure.AUTHENTICATION)
        } catch (error: Exception) {
            BackupRestoreResult(false, backupFailureMessage(error), failure = backupFailureKind(error))
        } catch (_: OutOfMemoryError) {
            BackupRestoreResult(false, "This device does not have enough free memory for the backup. Close other apps, then try again with fewer sections.", failure = BackupFailure.STORAGE)
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun recoverWithMutationLocks() {
        // Match export/restore ordering. Their rollback already holds these locks
        // and must call recoverInterruptedRestore() without acquiring them again.
        dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
            dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation { recoverInterruptedRestore() }
        }
    }

    private suspend fun recoverInterruptedRestore() {
        val db = database.openHelper.writableDatabase
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $RESTORE_MARKER_TABLE (singleton INTEGER PRIMARY KEY CHECK(singleton = 1), transaction_id TEXT NOT NULL)"
        )
        val committed = db.query("SELECT transaction_id FROM $RESTORE_MARKER_TABLE WHERE singleton = 1").use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val previous = restoreJournal.read()
        if (previous != null && previous.transactionId != committed) {
            previous.secrets?.let { replaceSecrets(it, previous.selection) }
            previous.preferences?.let { preferences.replace(it, previous.shared.orEmpty()) }
            previous.protection?.let { saveProtection(it.copy(password = previous.protectionPassword)) }
        }
        files().recoverInterruptedRestore(committed)
        if (previous?.selection?.includes(CompleteBackupSection.TOOLS) == true) {
            // Applying files may already have published the imported registry to
            // its StateFlow. Refresh only after restoring files and credentials,
            // and retain the store journal if refresh fails so recovery can retry.
            restoreStep("The plugin registry did not respond. Restart the app to finish restore recovery.") { nativePlugins?.reload() }
        }
        if (previous != null && previous.transactionId == committed) {
            previous.benchmarkJson?.let { payload ->
                try {
                    benchmarkStore.importCommittedBackupJson(payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The restored chats are saved. An import that can never succeed would
                    // otherwise block every later backup, restore and startup recovery.
                }
            }
        }
        restoreJournal.clear()
        clearRestoreMarker()
    }

    private fun clearRestoreMarker() {
        val committed = database.openHelper.readableDatabase.query("SELECT transaction_id FROM $RESTORE_MARKER_TABLE WHERE singleton = 1").use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        if (committed != null) {
            // Publish only the database commit, including recovery after process death.
            // Keep the marker until this tiny journal is durable, so recovery can retry it.
            check(context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE).edit().putString("last_committed_restore", committed).commit())
        }
        database.openHelper.writableDatabase.execSQL("DELETE FROM $RESTORE_MARKER_TABLE")
    }

    internal suspend fun lastCommittedRestoreIdentity(): String? = withContext(Dispatchers.IO) {
        context.getSharedPreferences(BACKUP_UI_PREFS, Context.MODE_PRIVATE).getString("last_committed_restore", null)
    }

    /** Welcome only offers export when it has actual settings to preserve, not just tour state. */
    internal suspend fun hasSavedSettings(): Boolean = withContext(Dispatchers.IO) {
        preferences.read().isNotEmpty() || preferences.readShared().values.any { it.isNotEmpty() }
    }

    private companion object {
        const val RESERVE = 16L * 1024 * 1024
        const val BACKUP_KEY_BYTES = 32
        const val BACKUP_PASSWORD_REF = "complete_backup_password_v1"
        const val BACKUP_UI_PREFS = "complete_backup_ui_v1"
        const val RECENT_BACKUP_HISTORY_LIMIT = 12
        const val RESTORE_JOURNAL_FILE = "complete-backup-restore-v1.json"
        const val BENCHMARK_PATH = "internal/benchmark-results/benchmark-results.json"
        const val HEALTH_PATH = "internal/health-connect/local-import-v1"
        const val RECOVERY_BENCHMARK_CHARS = 8 * 1024 * 1024
        const val OPTIONAL_PREVIEW_BYTES = 32L * 1024 * 1024
        const val RESTORE_MARKER_TABLE = "gpt_internal_restore_commit"

        // Restore-only compatibility for retired GPTFULL2 backups. New backups never use this key.
        const val BACKUP_KEY_REF = "complete_backup_master_v2"
    }
}
