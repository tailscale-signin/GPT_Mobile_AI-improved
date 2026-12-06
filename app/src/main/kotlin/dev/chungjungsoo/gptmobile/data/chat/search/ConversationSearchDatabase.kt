package dev.chungjungsoo.gptmobile.data.chat.search

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/** Rebuildable local index in the same encrypted database and deletion transaction as its owners. */
object ConversationSearchDatabase {
    val callback = object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) = install(db)
    }

    internal val schema = listOf(
        "CREATE TABLE IF NOT EXISTS conversation_search_schema(version INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS conversation_search_summary(singleton INTEGER PRIMARY KEY CHECK(singleton=1),pending INTEGER NOT NULL,failed INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS conversation_search_state(message_id INTEGER PRIMARY KEY NOT NULL, revision TEXT NOT NULL, indexed_revision TEXT, failed_revision TEXT, FOREIGN KEY(message_id) REFERENCES messages_v2(message_id) ON DELETE CASCADE)",
        "CREATE TABLE IF NOT EXISTS conversation_search_chunks(id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, message_id INTEGER NOT NULL, revision TEXT NOT NULL, kind TEXT NOT NULL, revision_index INTEGER NOT NULL, block INTEGER NOT NULL, text TEXT NOT NULL, revision_key TEXT NOT NULL, document_id TEXT NOT NULL, source_uid TEXT NOT NULL, FOREIGN KEY(message_id) REFERENCES messages_v2(message_id) ON DELETE CASCADE)",
        "CREATE INDEX IF NOT EXISTS conversation_search_owner ON conversation_search_chunks(message_id,revision)",
        "CREATE VIRTUAL TABLE IF NOT EXISTS conversation_search_fts USING fts4(text, content='conversation_search_chunks', tokenize=unicode61)",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_chunk_ai AFTER INSERT ON conversation_search_chunks BEGIN INSERT INTO conversation_search_fts(docid,text) VALUES(NEW.id,NEW.text); END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_chunk_bd BEFORE DELETE ON conversation_search_chunks BEGIN DELETE FROM conversation_search_fts WHERE docid=OLD.id; END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_message_ai AFTER INSERT ON messages_v2 BEGIN DELETE FROM conversation_search_chunks WHERE message_id=NEW.message_id; DELETE FROM conversation_search_state WHERE message_id=NEW.message_id; INSERT INTO conversation_search_state(message_id,revision) SELECT NEW.message_id,lower(hex(randomblob(16))) WHERE EXISTS(SELECT 1 FROM chats_v2 WHERE chat_id=NEW.chat_id AND is_temporary=0); END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_message_au AFTER UPDATE OF content,revisions,combined_manifest,combined_sources,attachments,chat_id,current_run_id,ownership_fence ON messages_v2 WHEN OLD.content IS NOT NEW.content OR OLD.revisions IS NOT NEW.revisions OR OLD.combined_manifest IS NOT NEW.combined_manifest OR OLD.combined_sources IS NOT NEW.combined_sources OR OLD.attachments IS NOT NEW.attachments OR OLD.chat_id IS NOT NEW.chat_id OR OLD.current_run_id IS NOT NEW.current_run_id OR OLD.ownership_fence IS NOT NEW.ownership_fence BEGIN DELETE FROM conversation_search_chunks WHERE message_id=NEW.message_id; DELETE FROM conversation_search_state WHERE message_id=NEW.message_id; INSERT INTO conversation_search_state(message_id,revision) SELECT NEW.message_id,lower(hex(randomblob(16))) WHERE EXISTS(SELECT 1 FROM chats_v2 WHERE chat_id=NEW.chat_id AND is_temporary=0); END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_message_bd BEFORE DELETE ON messages_v2 BEGIN DELETE FROM conversation_search_chunks WHERE message_id=OLD.message_id; DELETE FROM conversation_search_state WHERE message_id=OLD.message_id; END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_chat_bd BEFORE DELETE ON chats_v2 BEGIN DELETE FROM conversation_search_chunks WHERE message_id IN (SELECT message_id FROM messages_v2 WHERE chat_id=OLD.chat_id); DELETE FROM conversation_search_state WHERE message_id IN (SELECT message_id FROM messages_v2 WHERE chat_id=OLD.chat_id); END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_chat_privacy AFTER UPDATE OF is_temporary ON chats_v2 WHEN OLD.is_temporary IS NOT NEW.is_temporary BEGIN DELETE FROM conversation_search_chunks WHERE message_id IN (SELECT message_id FROM messages_v2 WHERE chat_id=NEW.chat_id); DELETE FROM conversation_search_state WHERE message_id IN (SELECT message_id FROM messages_v2 WHERE chat_id=NEW.chat_id); INSERT INTO conversation_search_state(message_id,revision) SELECT message_id,lower(hex(randomblob(16))) FROM messages_v2 WHERE chat_id=NEW.chat_id AND NEW.is_temporary=0; END"
    )

    private fun pending(row: String) = "CASE WHEN $row.indexed_revision IS NOT $row.revision AND $row.failed_revision IS NOT $row.revision THEN 1 ELSE 0 END"
    private fun failed(row: String) = "CASE WHEN $row.failed_revision=$row.revision THEN 1 ELSE 0 END"
    private val summaryTriggers = listOf(
        "CREATE TRIGGER IF NOT EXISTS conversation_search_summary_ai AFTER INSERT ON conversation_search_state BEGIN UPDATE conversation_search_summary SET pending=pending+(${pending("NEW")}),failed=failed+(${failed("NEW")}) WHERE singleton=1; END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_summary_au AFTER UPDATE OF revision,indexed_revision,failed_revision ON conversation_search_state BEGIN UPDATE conversation_search_summary SET pending=pending+(${pending("NEW")})-(${pending("OLD")}),failed=failed+(${failed("NEW")})-(${failed("OLD")}) WHERE singleton=1; END",
        "CREATE TRIGGER IF NOT EXISTS conversation_search_summary_ad AFTER DELETE ON conversation_search_state BEGIN UPDATE conversation_search_summary SET pending=pending-(${pending("OLD")}),failed=failed-(${failed("OLD")}) WHERE singleton=1; END"
    )

    fun install(db: SupportSQLiteDatabase) {
        val owns = !db.inTransaction()
        if (owns) db.beginTransaction()
        try {
            schema.forEach(db::execSQL)
            val version = db.query("SELECT version FROM conversation_search_schema LIMIT 1").use { if (it.moveToFirst()) it.getInt(0) else null }
            check(version == null || version in 1..2) { "Unsupported conversation search index" }
            val hasSummary = db.query("SELECT 1 FROM conversation_search_summary WHERE singleton=1").use { it.moveToFirst() }
            if (version != 2 || !hasSummary) {
                db.execSQL("INSERT OR REPLACE INTO conversation_search_summary(singleton,pending,failed) SELECT 1,COALESCE(SUM(${pending("s")}),0),COALESCE(SUM(${failed("s")}),0) FROM conversation_search_state s")
            }
            summaryTriggers.forEach(db::execSQL)
            if (version != 2) {
                db.execSQL("DROP TRIGGER IF EXISTS conversation_search_message_ai")
                db.execSQL(schema.first { it.startsWith("CREATE TRIGGER IF NOT EXISTS conversation_search_message_ai ") })
            }
            if (version == null) {
                db.execSQL("INSERT INTO conversation_search_state(message_id,revision) SELECT m.message_id,lower(hex(randomblob(16))) FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE c.is_temporary=0")
                db.execSQL("INSERT INTO conversation_search_schema VALUES(2)")
            } else if (version == 1) {
                // Rebuild v1's timestamp-only/implicit-current anchors without exposing partial data.
                db.execSQL("DELETE FROM conversation_search_chunks")
                db.execSQL("UPDATE conversation_search_state SET revision=lower(hex(randomblob(16))),indexed_revision=NULL,failed_revision=NULL")
                db.execSQL("UPDATE conversation_search_schema SET version=2")
            }
            if (owns) db.setTransactionSuccessful()
        } finally {
            if (owns) db.endTransaction()
        }
    }
}
