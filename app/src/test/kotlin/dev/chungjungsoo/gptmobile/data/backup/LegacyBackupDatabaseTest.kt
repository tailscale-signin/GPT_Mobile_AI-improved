package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.mockk
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LegacyBackupDatabaseTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun firstAndAlternateGatewaySchemasRestoreHistoryWithoutLocalPaths() = runBlocking {
        for (version in listOf(1, 50)) verifyHistoryRestore(version)
    }

    private suspend fun verifyHistoryRestore(version: Int) {
        val work = File(context.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val saved = File(work, "database.sqlite")
        val schema = File(System.getProperty("room.schemas"), "dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2/$version.json")
        SQLiteDatabase.openOrCreateDatabase(saved, null).use { old ->
            val data = Json.parseToJsonElement(schema.readText()).jsonObject.getValue("database").jsonObject
            for (entry in data.getValue("entities").jsonArray) {
                val entity = entry.jsonObject
                val table = entity.getValue("tableName").jsonPrimitive.content
                val statements = listOf(entity) + entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
                statements.forEach { old.execSQL(it.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            old.execSQL("INSERT INTO chats_v2(chat_id,title,enabled_platform,created_at,updated_at) VALUES(7,'Original','profile',1,1)")
            if (version == 1) {
                old.execSQL("INSERT INTO messages_v2(message_id,chat_id,content,files,linked_message_id,created_at) VALUES(11,7,'Saved question','/old/device/photo.png',0,1)")
            } else {
                old.execSQL("INSERT INTO messages_v2(message_id,chat_id,thoughts,content,attachments,linked_message_id,created_at) VALUES(11,7,'','Saved question','[]',0,1)")
            }
            old.execSQL("UPDATE sqlite_sequence SET seq = 100 WHERE name = 'messages_v2'")
            old.version = version
        }
        val archive = File(work, "early.gptbackup")
        val manifest = CompleteBackupManifest(version = 1, files = mapOf(saved.name to saved.length()))
        CompleteBackupArchive.write(archive, manifest, mapOf(saved.name to saved))
        val database = Room.inMemoryDatabaseBuilder(context, ChatDatabaseV2::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val preferences = PreferenceDataStoreFactory.create(scope = scope) { File(work, "settings.preferences_pb") }
        val vault = object : SecretVault {
            val values = mutableMapOf<String, ByteArray>()
            override suspend fun put(secretRef: String, secret: ByteArray) {
                values[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()
            override suspend fun delete(secretRef: String) {
                values.remove(secretRef)
            }
            override suspend fun references() = values.keys.toSet()
        }
        val benchmark = BenchmarkStore(context)
        try {
            val manager = CompleteBackupManager(context, database, preferences, vault, mockk(relaxed = true), mockk(relaxed = true), benchmarkStore = benchmark)
            database.chatRoomDao().addChatRoom(ChatRoomV2(id = 7, title = "Current", enabledPlatform = listOf("profile"), privacyModeLocked = true))
            val uri = Uri.fromFile(archive)
            val preview = manager.previewRestore(uri)
            assertTrue(preview.available.includes(CompleteBackupSection.CONVERSATIONS))
            assertEquals("Current", database.chatRoomDao().getChatRooms().single().title)
            val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS))
            val result = manager.restoreReviewedWithProgress(uri, null, selection, null, preview) {}
            assertTrue(result.message, result.success)
            val chat = database.chatRoomDao().getChatRooms().single()
            assertEquals("Original", chat.title)
            assertTrue(chat.privacyModeLocked)
            val message = database.messageDao().loadMessages(7).single()
            assertEquals("Saved question", message.content)
            assertTrue(message.attachments.isEmpty())
            assertTrue(database.agentPersistenceDao().insertMessage(MessageV2(chatId = 7, content = "next", platformType = null)) > 100)
        } finally {
            database.close()
            benchmark.close()
            scope.cancel()
            work.deleteRecursively()
        }
    }

    @Test
    fun alternateVersion50OnlyToleratesMissingSideTablesWhenTheyContainNoEvidence() {
        helper().use { alternate ->
            helper().use { standard ->
                val old = alternate.writableDatabase
                val current = standard.writableDatabase
                old.execSQL("CREATE TABLE retained_v50_gateway_messages (messageId TEXT PRIMARY KEY, content TEXT)")
                CompleteBackupDatabase.validate(old, current)
                CompleteBackupDatabase.validate(current, old)
                old.execSQL("INSERT INTO retained_v50_gateway_messages VALUES('1', 'Original evidence')")
                assertThrows(IllegalArgumentException::class.java) { CompleteBackupDatabase.restore(old, current) }
                assertThrows(IllegalArgumentException::class.java) { CompleteBackupDatabase.restore(current, old) }
                old.query("SELECT content FROM retained_v50_gateway_messages").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Original evidence", it.getString(0))
                }
            }
        }
    }

    @Test
    fun stagingOnlySelectedRowsAvoidsReadingLargeOptionalValues() {
        helper().use { source ->
            helper().use { staging ->
                val incoming = source.writableDatabase
                incoming.execSQL("INSERT INTO chats_v2(chat_id,title,draft_attachments) VALUES(7,'Saved',hex(zeroblob(2097152)))")
                incoming.execSQL("INSERT INTO messages_v2(chat_id,content,attachments) VALUES(7,'Kept',hex(zeroblob(2097152)))")
                incoming.execSQL("INSERT INTO openrouter_batch_cache(value) VALUES(hex(zeroblob(2097152)))")
                val selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS))
                val target = staging.writableDatabase
                CompleteBackupDatabase.restore(incoming, target, selection)
                target.query("SELECT title, draft_attachments, content, attachments FROM chats_v2 JOIN messages_v2 USING(chat_id)").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Saved", it.getString(0))
                    assertEquals("[]", it.getString(1))
                    assertEquals("Kept", it.getString(2))
                    assertEquals("[]", it.getString(3))
                }
                target.query("SELECT 1 FROM openrouter_batch_cache").use { assertFalse(it.moveToFirst()) }
                incoming.query("SELECT length(attachments) FROM messages_v2").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(4194304, it.getInt(0))
                }
            }
        }
    }

    @Test
    fun exportAndRestoreBoundHistoryCursorsAndPreserveSparseSignedKeys() {
        helper(cacheOnly = true).use { source ->
            helper(cacheOnly = true).use { staging ->
                val incoming = source.writableDatabase
                val target = staging.writableDatabase
                for (db in listOf(incoming, target)) {
                    db.execSQL("ALTER TABLE openrouter_batch_cache ADD COLUMN _ROWID_ TEXT DEFAULT 'same'")
                    db.execSQL("ALTER TABLE openrouter_batch_cache ADD COLUMN rowid TEXT DEFAULT 'same'")
                }
                incoming.execSQL("WITH RECURSIVE n(i) AS (VALUES(-256) UNION ALL SELECT i+1 FROM n WHERE i < 255) INSERT INTO openrouter_batch_cache(id, value) SELECT i*5, 'row-' || i FROM n")
                incoming.execSQL("INSERT INTO openrouter_batch_cache(id, value) VALUES(-9223372036854775808,'min'),(9223372036854775807,'max')")
                val bounded = object : SupportSQLiteDatabase by incoming {
                    override fun query(query: String): Cursor {
                        val rows = incoming.query(query)
                        if ("FROM \"openrouter_batch_cache\"" in query && rows.count > 128) {
                            rows.close()
                            throw AssertionError("A cursor read the entire history at once.")
                        }
                        return rows
                    }
                }
                val selection = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS))
                val file = File(context.cacheDir, UUID.randomUUID().toString())
                try {
                    CompleteBackupDatabase.snapshot(bounded, file, selection)
                    SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { exported ->
                        exported.rawQuery("SELECT id, value FROM openrouter_batch_cache ORDER BY id", null).use(::assertHistory)
                    }
                } finally {
                    file.delete()
                }
                var checkedDuringValidation = false
                val copy = CompleteBackupDatabase.prepareSectionRestore(bounded, target, selection, checkActive = { checkedDuringValidation = true })
                assertTrue(checkedDuringValidation)
                val progress = mutableListOf<Int>()
                copy.copy({}) { progress += it }
                assertEquals(listOf(128, 128, 128, 128, 2), progress)
                target.query("SELECT id, value FROM openrouter_batch_cache ORDER BY id").use(::assertHistory)
            }
        }
    }

    private fun assertHistory(rows: Cursor) {
        assertEquals(514, rows.count)
        assertTrue(rows.moveToFirst())
        assertEquals(Long.MIN_VALUE, rows.getLong(0))
        for (i in -256..255) {
            assertTrue(rows.moveToNext())
            assertEquals(i * 5, rows.getInt(0))
            assertEquals("row-$i", rows.getString(1))
        }
        assertTrue(rows.moveToNext())
        assertEquals(Long.MAX_VALUE, rows.getLong(0))
    }

    @Test
    fun tablesWithoutAnAccessibleRowIdStillCopyEveryRecord() {
        helper().use { source ->
            helper().use { staging ->
                val incoming = source.writableDatabase
                val target = staging.writableDatabase
                for (db in listOf(incoming, target)) {
                    db.execSQL("CREATE TABLE by_key (name TEXT PRIMARY KEY) WITHOUT ROWID")
                    db.execSQL("CREATE TABLE shadowed (rowid TEXT, oid TEXT, _rowid_ TEXT)")
                }
                incoming.execSQL("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i < 300) INSERT INTO by_key SELECT i FROM n")
                incoming.execSQL("INSERT INTO shadowed SELECT 'a', 'b', 'c' FROM by_key")
                CompleteBackupDatabase.restore(incoming, target)
                for (table in listOf("by_key", "shadowed")) {
                    target.query("SELECT COUNT(*) FROM $table").use {
                        assertTrue(it.moveToFirst())
                        assertEquals(300, it.getInt(0))
                    }
                }
            }
        }
    }

    @Test
    fun cancellationStopsLargeCopiesAndAllowsTheStagingTransactionToRollBack() {
        helper().use { source ->
            helper().use { staging ->
                val incoming = source.writableDatabase
                incoming.execSQL("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i < 2000) INSERT INTO openrouter_batch_cache(value) SELECT i FROM n")
                val target = staging.writableDatabase
                val selection = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS))
                target.beginTransaction()
                try {
                    assertThrows(CancellationException::class.java) {
                        CompleteBackupDatabase.restore(incoming, target, selection) {
                            target.query("SELECT COUNT(*) FROM openrouter_batch_cache").use {
                                it.moveToFirst()
                                if (it.getInt(0) in 1..1999) throw CancellationException()
                            }
                        }
                    }
                } finally {
                    target.endTransaction()
                }
                target.query("SELECT 1 FROM openrouter_batch_cache").use { assertFalse(it.moveToFirst()) }
            }
        }
    }

    private fun helper(cacheOnly: Boolean = false): SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(54) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE openrouter_batch_cache (id INTEGER PRIMARY KEY AUTOINCREMENT, value TEXT NOT NULL)")
                    if (cacheOnly) return
                    db.execSQL("CREATE TABLE chats_v2 (chat_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, draft_attachments TEXT NOT NULL, is_temporary INTEGER DEFAULT 0)")
                    db.execSQL("CREATE TABLE messages_v2 (message_id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id INTEGER REFERENCES chats_v2(chat_id), content TEXT NOT NULL, attachments TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE agent_runs (run_id TEXT PRIMARY KEY, chat_id INTEGER, user_message_id INTEGER, assistant_message_id INTEGER, profile_uid TEXT, provider_snapshot TEXT, model_snapshot TEXT, synthesis_key TEXT, synthesis_snapshot TEXT, status TEXT, terminal_error TEXT)")
                    db.execSQL("CREATE TABLE agent_run_policy_refs (runId TEXT, chatId INTEGER, digest TEXT)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
    )
}
