package dev.chungjungsoo.gptmobile.data.knowledge

import android.database.SQLException
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Persistent FTS4 index maintained by SQLite triggers, including cascaded document deletion. */
@Singleton
class DocumentSearchIndex internal constructor(private val currentDatabase: () -> SupportSQLiteDatabase) {
    @Inject constructor(database: ChatDatabaseV2) : this({ database.openHelper.writableDatabase })

    private val mutex = Mutex()
    private var readyDatabase: SupportSQLiteDatabase? = null
    private var readySchemaVersion: Long? = null

    suspend fun candidates(query: String, chatId: Int, projectId: String?): List<String> = search(query, chatId, projectId).let {
        check(it.availability != DocumentSearchAvailability.UNAVAILABLE) { "DOCUMENT_SEARCH_UNAVAILABLE: The derived document index could not be read." }
        it.ids
    }

    /** A missing derived index is repairable; an unavailable search is never an empty match. */
    suspend fun search(query: String, chatId: Int, projectId: String?): DocumentSearchCandidates = withContext(Dispatchers.IO) {
        mutex.withLock {
            val match = expression(query) ?: return@withLock DocumentSearchCandidates(emptyList())
            var repaired = false
            repeat(2) { attempt ->
                try {
                    val db = currentDatabase()
                    repaired = ensureReady(db) || repaired
                    val ids = db.query(
                        SimpleSQLiteQuery(
                            "SELECT f.chunk_id FROM knowledge_chunks_fts f JOIN knowledge_chunks c ON c.id = f.chunk_id JOIN knowledge_documents d ON d.id = c.documentId WHERE knowledge_chunks_fts MATCH ? AND d.deleted = 0 AND (d.chatId = ? OR d.projectId = ?) ORDER BY d.updatedAt DESC, c.chunkIndex LIMIT 256",
                            arrayOf<Any?>(match, chatId, projectId)
                        )
                    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
                    return@withLock DocumentSearchCandidates(ids, if (repaired) DocumentSearchAvailability.REBUILT else DocumentSearchAvailability.READY)
                } catch (failure: SQLException) {
                    readyDatabase = null
                    readySchemaVersion = null
                    // Only the known disposable index permits a retry. Do not hide
                    // missing canonical tables, corruption or permission failures.
                    if (attempt != 0 || failure !is SchemaGenerationChanged && !missingDerivedIndex(failure)) {
                        return@withLock DocumentSearchCandidates(emptyList(), DocumentSearchAvailability.UNAVAILABLE)
                    }
                    repaired = true
                }
            }
            DocumentSearchCandidates(emptyList(), DocumentSearchAvailability.UNAVAILABLE)
        }
    }

    private fun ensureReady(db: SupportSQLiteDatabase): Boolean {
        val version = schemaVersion(db)
        if (readyDatabase === db && readySchemaVersion == version) return false
        readyDatabase = null
        readySchemaVersion = null
        var rebuilt = false
        var committedVersion = version
        db.beginTransaction()
        try {
            val present = db.query("SELECT name FROM sqlite_master WHERE name IN ('knowledge_chunks_fts', 'knowledge_chunks_fts_insert', 'knowledge_chunks_fts_delete', 'knowledge_chunks_fts_update')")
                .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_chunks_fts USING fts4(chunk_id, text, notindexed=chunk_id, tokenize=unicode61)")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_insert AFTER INSERT ON knowledge_chunks BEGIN INSERT INTO knowledge_chunks_fts(chunk_id, text) VALUES (new.id, new.text); END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_delete AFTER DELETE ON knowledge_chunks BEGIN DELETE FROM knowledge_chunks_fts WHERE chunk_id = old.id; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_update AFTER UPDATE ON knowledge_chunks BEGIN DELETE FROM knowledge_chunks_fts WHERE chunk_id = old.id; INSERT INTO knowledge_chunks_fts(chunk_id, text) VALUES (new.id, new.text); END")
            if (present.size != 4) {
                db.execSQL("DELETE FROM knowledge_chunks_fts")
                db.execSQL("INSERT INTO knowledge_chunks_fts(chunk_id, text) SELECT id, text FROM knowledge_chunks")
                rebuilt = true
            }
            committedVersion = schemaVersion(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // An enclosing transaction can still roll back. Publish readiness only
        // after the physical schema commit, bound to its connection and cookie.
        if (!db.inTransaction()) {
            // A second connection can alter triggers immediately after commit.
            // Never bind readiness to a cookie that this transaction did not verify.
            if (schemaVersion(db) != committedVersion) throw SchemaGenerationChanged()
            readyDatabase = db
            readySchemaVersion = committedVersion
        }
        return rebuilt
    }

    private fun schemaVersion(db: SupportSQLiteDatabase): Long = db.query("PRAGMA schema_version").use {
        check(it.moveToFirst()) { "Document index schema generation is unavailable." }
        it.getLong(0)
    }

    private class SchemaGenerationChanged : SQLException("Document index schema changed before readiness could be published.")

    companion object {
        internal fun missingDerivedIndex(failure: SQLException): Boolean =
            Regex("(?i)no such table:\\s*(?:main\\.)?knowledge_chunks_fts(?:\\s|$)").containsMatchIn(failure.message.orEmpty())

        fun expression(query: String): String? = Regex("[\\p{L}\\p{N}_]+").findAll(query.lowercase(Locale.ROOT))
            .map { it.value }.filter { it.length > 1 }.distinct().take(12).toList()
            .takeIf { it.isNotEmpty() }?.joinToString(" OR ") { "\"$it\"*" }
    }
}
