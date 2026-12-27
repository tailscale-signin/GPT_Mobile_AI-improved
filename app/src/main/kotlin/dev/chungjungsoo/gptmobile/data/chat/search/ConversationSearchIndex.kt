package dev.chungjungsoo.gptmobile.data.chat.search

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

@Singleton
class ConversationSearchIndex @Inject constructor(private val database: ChatDatabaseV2) {
    private val indexing = Mutex()
    internal val changed = MutableStateFlow(0L)

    @Volatile private var installed = false

    private fun storage(): SupportSQLiteDatabase = database.openHelper.writableDatabase.also { db ->
        if (!installed) {
            ConversationSearchDatabase.install(db)
            installed = true
        }
    }

    internal suspend fun pending(): ConversationSearchProgress = withContext(Dispatchers.IO) {
        storage().query("SELECT pending,failed FROM conversation_search_summary WHERE singleton=1").use {
            it.moveToFirst()
            ConversationSearchProgress(it.getInt(0), it.getInt(1))
        }
    }

    suspend fun retryFailed() = withContext(Dispatchers.IO) {
        storage().execSQL("UPDATE conversation_search_state SET failed_revision=NULL")
        changed.value++
    }

    /** Single writer, bounded SQL batches, cancellable between body/source blocks. */
    internal suspend fun indexBatch(limit: Int = 8): Int = withContext(Dispatchers.IO) {
        indexing.withLock {
            val db = storage()
            val todo = db.query("SELECT s.message_id,s.revision FROM conversation_search_state s JOIN messages_v2 m ON m.message_id=s.message_id LEFT JOIN agent_runs r ON r.run_id=m.current_run_id WHERE s.indexed_revision IS NOT s.revision AND s.failed_revision IS NOT s.revision AND (r.run_id IS NULL OR r.status NOT IN ('QUEUED','RUNNING','WAITING_PROVIDER_LIMIT','WAITING_MEMORY','WAITING_REMOTE_JOB')) ORDER BY s.message_id DESC LIMIT ?", arrayOf<Any>(limit.coerceIn(1, 16))).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getInt(0) to requireNotNull(rows.getString(1))) }
            }
            for ((id, revision) in todo) {
                currentCoroutineContext().ensureActive()
                val message = database.messageDao().rawMessage(id) ?: continue
                try {
                    writeIfCurrent(db, id, revision) { it.execSQL("DELETE FROM conversation_search_chunks WHERE message_id=?", arrayOf<Any>(id)) }
                    val batch = ArrayList<ConversationSearchChunk>(8)
                    suspend fun flush() {
                        currentCoroutineContext().ensureActive()
                        check(
                            writeIfCurrent(db, id, revision) { current ->
                                batch.forEach { chunk ->
                                    current.execSQL("INSERT INTO conversation_search_chunks(message_id,revision,kind,revision_index,block,text,revision_key,document_id,source_uid) VALUES(?,?,?,?,?,?,?,?,?)", arrayOf<Any>(id, revision, chunk.kind, chunk.revisionIndex, chunk.block, chunk.text, chunk.revisionKey, chunk.documentId, chunk.sourceUid))
                                }
                            }
                        ) { "SEARCH_OWNER_CHANGED" }
                        batch.clear()
                        yield()
                    }
                    ConversationSearchContent.read(database.messageDao(), message) { chunk ->
                        batch += chunk
                        if (batch.size == 8) flush()
                    }
                    if (batch.isNotEmpty()) flush()
                    writeIfCurrent(db, id, revision) { current ->
                        current.execSQL("UPDATE conversation_search_state SET indexed_revision=revision,failed_revision=NULL WHERE message_id=? AND revision=?", arrayOf<Any>(id, revision))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Partial blocks never qualify. A source change gets a new identity and is retried.
                    writeIfCurrent(db, id, revision) { current ->
                        current.execSQL("DELETE FROM conversation_search_chunks WHERE message_id=?", arrayOf<Any>(id))
                        current.execSQL("UPDATE conversation_search_state SET failed_revision=revision WHERE message_id=?", arrayOf<Any>(id))
                    }
                }
                yield()
            }
            if (todo.isNotEmpty()) changed.value++
            todo.size
        }
    }

    private fun writeIfCurrent(db: SupportSQLiteDatabase, id: Int, revision: String, write: (SupportSQLiteDatabase) -> Unit): Boolean {
        db.beginTransaction()
        return try {
            val valid = db.query("SELECT 1 FROM conversation_search_state s JOIN messages_v2 m ON m.message_id=s.message_id JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE s.message_id=? AND s.revision=? AND c.is_temporary=0", arrayOf<Any>(id, revision)).use { it.moveToFirst() }
            if (valid) write(db)
            db.setTransactionSuccessful()
            valid
        } finally {
            db.endTransaction()
        }
    }

    internal suspend fun query(request: ConversationSearchRequest, cursor: ConversationSearchCursor?, limit: Int, chatIds: Set<Int>? = null): List<ConversationSearchRow> = withContext(Dispatchers.IO) {
        val statement = ConversationSearchSql.page(request, cursor, limit, chatIds)
        storage().query(statement.sql, statement.arguments).use { rows ->
            val terms = ConversationSearchText.terms(request.text)
            buildList {
                while (rows.moveToNext()) {
                    add(
                        ConversationSearchRow(
                            rows.getInt(0),
                            if (rows.isNull(1)) null else rows.getInt(1),
                            if (rows.isNull(2)) null else ConversationSearchText.snippet(rows.getString(2).orEmpty(), terms),
                            rows.getString(3),
                            if (rows.isNull(4)) null else rows.getInt(4),
                            if (rows.isNull(5)) null else rows.getInt(5),
                            rows.getLong(6),
                            rows.getString(7),
                            rows.getString(8),
                            rows.getString(9)
                        )
                    )
                }
            }
        }
    }

    internal suspend fun favorites(query: String, ids: Set<Int>?, cursor: ConversationCollectionCursor?): FavoriteConversationPage = withContext(Dispatchers.IO) {
        val statement = favoritePageStatement(query, ids, cursor)
        val rows = storage().query(statement.sql, statement.arguments).use { result ->
            buildList {
                while (result.moveToNext()) {
                    add(
                        dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(
                            id = result.getInt(0),
                            chatId = result.getInt(1),
                            platformType = result.getString(2),
                            createdAt = result.getLong(3),
                            content = result.getString(4).orEmpty(),
                            activeRevisionIndex = result.getInt(5),
                            currentRunId = result.getString(6),
                            isFavorite = true
                        )
                    )
                }
            }
        }
        val selected = rows.take(40)
        FavoriteConversationPage(selected, selected.lastOrNull()?.takeIf { rows.size > 40 }?.let { ConversationCollectionCursor(it.createdAt, it.id) }, cursor, query)
    }
}
