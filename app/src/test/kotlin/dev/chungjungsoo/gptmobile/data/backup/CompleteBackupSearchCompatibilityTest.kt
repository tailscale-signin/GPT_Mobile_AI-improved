package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchDatabase
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CompleteBackupSearchCompatibilityTest {
    @Test
    fun archiveWithoutSearchTablesRestoresAndQueuesFreshIndexing() {
        helper().use { source ->
            helper().use { destination ->
                val incoming = source.writableDatabase
                val current = destination.writableDatabase
                seed(incoming, "Restored reply")
                ConversationSearchDatabase.install(current)
                seed(current, "Current reply")
                index(current, "Obsolete search text")

                CompleteBackupDatabase.restore(incoming, current)

                assertEquals("Restored reply", body(current))
                assertPending(current)
                assertEquals(0, count(current, "conversation_search_chunks"))
                assertEquals(0, matches(current, "Obsolete"))
                index(current, "Restored searchable reply")
                assertEquals(1, matches(current, "searchable"))
                current.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("ok", it.getString(0))
                }
            }
        }
    }

    @Test
    fun indexedSnapshotOmitsDerivedSchemaAndPreservesTheLiveIndex() {
        helper().use { source ->
            val current = source.writableDatabase
            ConversationSearchDatabase.install(current)
            seed(current, "Canonical reply")
            index(current, "Private derived tokens")
            current.execSQL("INSERT INTO chats_v2(chat_id,title,is_temporary) VALUES(2,'Temporary',1),(20,'Saved',0)")
            current.execSQL("INSERT INTO model_invocations(turnKey) VALUES('2:discard'),('20:keep')")
            val file = File.createTempFile("search-backup-", ".sqlite", RuntimeEnvironment.getApplication().cacheDir)
            try {
                CompleteBackupDatabase.snapshot(current, file)

                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { snapshot ->
                    snapshot.rawQuery("SELECT name FROM sqlite_master WHERE name GLOB 'conversation_search_*'", null).use {
                        assertFalse("Derived search schema or FTS shadow table leaked into the archive", it.moveToFirst())
                    }
                    snapshot.rawQuery("SELECT name FROM sqlite_sequence WHERE name GLOB 'conversation_search_*'", null).use { assertFalse(it.moveToFirst()) }
                    snapshot.rawQuery("SELECT turnKey FROM model_invocations", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals("20:keep", it.getString(0))
                        assertFalse(it.moveToNext())
                    }
                    snapshot.rawQuery("SELECT content FROM messages_v2 WHERE message_id=1", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals("Canonical reply", it.getString(0))
                    }
                }
                assertEquals(2, count(current, "model_invocations"))
                assertEquals(1, matches(current, "Private"))
                assertEquals(1, count(current, "conversation_search_chunks"))
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun conversationRestoreKeepsLocalIndexSchemaButDiscardsBothOldTokenSets() {
        helper().use { source ->
            helper().use { destination ->
                val incoming = source.writableDatabase
                val current = destination.writableDatabase
                ConversationSearchDatabase.install(incoming)
                ConversationSearchDatabase.install(current)
                seed(incoming, "Saved reply")
                seed(current, "Current reply")
                index(incoming, "Archive tokens")
                index(current, "Obsolete tokens")
                current.execSQL("INSERT INTO openrouter_batch_cache VALUES(1,'Keep settings')")

                CompleteBackupDatabase.restoreSections(incoming, current, CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS)))

                assertEquals("Saved reply", body(current))
                assertPending(current)
                assertEquals(0, matches(current, "Archive"))
                assertEquals(0, matches(current, "Obsolete"))
                assertEquals(1, matches(incoming, "Archive"))
                current.query("SELECT value FROM openrouter_batch_cache").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Keep settings", it.getString(0))
                }
                ConversationSearchDatabase.install(current)
                assertPending(current)
            }
        }
    }

    @Test
    fun settingsRestoreDoesNotInvalidateUnselectedIndexedConversations() {
        helper().use { source ->
            helper().use { destination ->
                val incoming = source.writableDatabase
                val current = destination.writableDatabase
                ConversationSearchDatabase.install(current)
                seed(current, "Unselected reply")
                index(current, "Retained tokens")
                incoming.execSQL("INSERT INTO openrouter_batch_cache VALUES(1,'Restored settings')")

                CompleteBackupDatabase.restoreSections(incoming, current, CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS)))

                assertEquals("Unselected reply", body(current))
                assertEquals(1, matches(current, "Retained"))
                current.query("SELECT pending,failed FROM conversation_search_summary").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                    assertEquals(0, it.getInt(1))
                }
            }
        }
    }

    @Test
    fun missingCanonicalTableStillRejectsBeforeChangingCurrentDataOrSearch() {
        helper().use { source ->
            helper().use { destination ->
                val incoming = source.writableDatabase
                val current = destination.writableDatabase
                incoming.execSQL("DROP TABLE messages_v2")
                ConversationSearchDatabase.install(current)
                seed(current, "Keep canonical content")
                index(current, "Retained tokens")

                val failure = runCatching { CompleteBackupDatabase.restore(incoming, current) }.exceptionOrNull()

                assertTrue(failure is IllegalArgumentException)
                assertTrue(failure!!.message!!.contains("messages_v2"))
                assertEquals("Keep canonical content", body(current))
                assertEquals(1, matches(current, "Retained"))
            }
        }
    }

    @Test
    fun callerRollbackRestoresCanonicalRowsAndTheirSearchStateTogether() {
        helper().use { source ->
            helper().use { destination ->
                val incoming = source.writableDatabase
                val current = destination.writableDatabase
                seed(incoming, "Incoming reply")
                ConversationSearchDatabase.install(current)
                seed(current, "Original reply")
                index(current, "Original tokens")

                current.beginTransaction()
                try {
                    CompleteBackupDatabase.restore(incoming, current)
                    assertEquals("Incoming reply", body(current))
                    assertPending(current)
                } finally {
                    current.endTransaction()
                }

                assertEquals("Original reply", body(current))
                assertEquals(1, matches(current, "Original"))
                current.query("SELECT pending FROM conversation_search_summary").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            }
        }
    }

    private fun seed(db: SupportSQLiteDatabase, text: String) {
        db.execSQL("INSERT INTO chats_v2(chat_id,title) VALUES(1,'Room')")
        db.execSQL("INSERT INTO messages_v2(message_id,chat_id,content) VALUES(1,1,?)", arrayOf<Any>(text))
    }

    private fun body(db: SupportSQLiteDatabase): String = db.query("SELECT content FROM messages_v2 WHERE message_id=1").use {
        check(it.moveToFirst())
        it.getString(0)
    }

    private fun index(db: SupportSQLiteDatabase, text: String) {
        db.execSQL("INSERT INTO conversation_search_chunks(message_id,revision,kind,revision_index,block,text,revision_key,document_id,source_uid) SELECT message_id,revision,'reply',-1,0,?,'','','' FROM conversation_search_state WHERE message_id=1", arrayOf<Any>(text))
        db.execSQL("UPDATE conversation_search_state SET indexed_revision=revision WHERE message_id=1")
    }

    private fun assertPending(db: SupportSQLiteDatabase) {
        db.query("SELECT pending,failed FROM conversation_search_summary WHERE singleton=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals(0, it.getInt(1))
        }
        db.query("SELECT indexed_revision,failed_revision FROM conversation_search_state WHERE message_id=1").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
            assertTrue(it.isNull(1))
        }
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Int = db.query("SELECT COUNT(*) FROM $table").use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private fun matches(db: SupportSQLiteDatabase, text: String): Int = db.query("SELECT COUNT(*) FROM conversation_search_fts WHERE conversation_search_fts MATCH ?", arrayOf<Any>(text)).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private fun helper(): SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication())
            .callback(object : SupportSQLiteOpenHelper.Callback(54) {
                override fun onConfigure(db: SupportSQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE chats_v2(chat_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,title TEXT NOT NULL,is_temporary INTEGER NOT NULL DEFAULT 0,last_share_token TEXT)")
                    db.execSQL("CREATE TABLE messages_v2(message_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,chat_id INTEGER NOT NULL,content TEXT NOT NULL,revisions TEXT NOT NULL DEFAULT '[]',combined_manifest TEXT,combined_sources TEXT NOT NULL DEFAULT '[]',attachments TEXT NOT NULL DEFAULT '[]',current_run_id TEXT,ownership_fence INTEGER NOT NULL DEFAULT 0,FOREIGN KEY(chat_id) REFERENCES chats_v2(chat_id) ON DELETE CASCADE)")
                    db.execSQL("CREATE TABLE agent_runs(run_id TEXT PRIMARY KEY NOT NULL,chat_id INTEGER NOT NULL,user_message_id INTEGER,assistant_message_id INTEGER,profile_uid TEXT,provider_snapshot TEXT,model_snapshot TEXT,synthesis_key TEXT,synthesis_snapshot TEXT,status TEXT,terminal_error TEXT)")
                    db.execSQL("CREATE TABLE agent_run_policy_refs(runId TEXT,chatId INTEGER,digest TEXT)")
                    db.execSQL("CREATE TABLE tool_approvals(runId TEXT)")
                    db.execSQL("CREATE TABLE model_invocations(parentRunId TEXT,turnKey TEXT)")
                    db.execSQL("CREATE TABLE workspace_records(chatId INTEGER,runId TEXT)")
                    db.execSQL("CREATE TABLE tool_events(status TEXT,error TEXT)")
                    db.execSQL("CREATE TABLE openrouter_batch_cache(id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,value TEXT NOT NULL)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
    )
}
