package dev.chungjungsoo.gptmobile.data.backup

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchDatabase
import dev.chungjungsoo.gptmobile.data.database.AgentToolBindingDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2Migrations
import dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotDatabase
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSourceImpl
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.repository.SettingRepositoryImpl
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.EncryptedChatDatabase
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugOffRestoreInstrumentedTest {
    @Test
    fun encryptedChatsRestoreWithDebugOffAfterInterruptedReplacement() = runBlocking {
        // Keep the running application's diagnostics off. Only the isolated source
        // DataStore is enabled when exporting the backup.
        assertFalse(LocalDiagnosticsPolicy.enabled)
        val id = "restore-test-${UUID.randomUUID()}"
        val context = RestoreTestContext(ApplicationProvider.getApplicationContext(), id)
        val vault = AndroidSecretVault(context, id, "vault")
        val keyVault = AndroidSecretVault(context, "$id-db", "db-keys")
        val database = Room.databaseBuilder(context, ChatDatabaseV2::class.java, context.getDatabasePath("chat.db").absolutePath)
            .openHelperFactory(EncryptedChatDatabase(context, keyVault))
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(*ChatDatabaseV2Migrations.ALL_MIGRATIONS)
            .addCallback(RunPolicySnapshotDatabase.callback)
            .addCallback(AgentToolBindingDatabase.callback)
            .addCallback(ConversationSearchDatabase.callback)
            .build()
        val benchmarks = BenchmarkStore(context)
        val job = SupervisorJob()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                File(context.filesDir, "datastore/settings.preferences_pb")
            }
            val settings = SettingRepositoryImpl(
                SettingDataSourceImpl(store),
                database.platformDao(),
                database.providerConnectionDao(),
                database.chatPlatformModelDao(),
                vault
            )
            val legacy = AppBackupManager(
                context,
                database,
                database.platformDao(),
                database.toolConnectionDao(),
                database.chatPlatformModelDao(),
                database.chatRoomDao(),
                database.messageDao(),
                settings,
                vault
            )
            val manager = CompleteBackupManager(context, database, store, vault, settings, legacy, benchmarkStore = benchmarks)
            val live = database.openHelper.writableDatabase
            live.query("PRAGMA cipher_version").use { rows ->
                assertTrue("Expected SQLCipher", rows.moveToFirst() && rows.getString(0).isNotBlank())
            }
            verifyDebugOffRestore(context, database, store, vault, manager)
            live.query("SELECT COUNT(*) FROM conversation_search_state WHERE indexed_revision IS NULL").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals(257, rows.getInt(0))
            }
        } finally {
            job.cancelAndJoin()
            database.close()
            benchmarks.close()
            context.cleanup()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                deleteEntry(id)
                deleteEntry("$id-db")
            }
        }
    }
}

/** Isolate file enumeration, shared preference resets and restore journals from the installed app. */
private class RestoreTestContext(base: Context, private val id: String) : ContextWrapper(base) {
    private val root = File(base.cacheDir, id).apply { check(mkdir()) }
    private val names = mutableSetOf<String>()

    private fun directory(name: String) = File(root, name).apply { mkdirs() }

    override fun getApplicationContext(): Context = this
    override fun getApplicationInfo() = ApplicationInfo(super.getApplicationInfo()).apply { dataDir = root.absolutePath }
    override fun getFilesDir() = directory("files")
    override fun getCacheDir() = directory("cache")
    override fun getNoBackupFilesDir() = directory("no_backup")
    override fun getExternalFilesDir(type: String?) = directory("external")
    override fun getDatabasePath(name: String) = if (File(name).isAbsolute) File(name) else File(directory("databases"), name)

    @Synchronized
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val key = "$id-$name"
        names.add(key)
        return super.getSharedPreferences(key, mode)
    }

    fun cleanup() {
        names.forEach { baseContext.deleteSharedPreferences(it) }
        root.deleteRecursively()
    }
}
