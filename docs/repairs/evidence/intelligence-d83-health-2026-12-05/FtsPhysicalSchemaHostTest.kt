package dev.chungjungsoo.gptmobile.data.knowledge

import android.database.Cursor
import android.database.SQLException
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.Helper
import java.sql.DriverManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FtsPhysicalSchemaHostTest {
    private class Db :
        SupportSQLiteDatabase,
        AutoCloseable {
        private val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        private val transactions = mutableListOf<Boolean>()
        private var rollback = false
        var afterCommit: (() -> Unit)? = null
        init {
            execSQL("CREATE TABLE knowledge_documents(id TEXT PRIMARY KEY, chatId INTEGER, projectId TEXT, deleted INTEGER DEFAULT 0, updatedAt INTEGER)")
            execSQL("CREATE TABLE knowledge_chunks(id TEXT PRIMARY KEY, documentId TEXT, chunkIndex INTEGER, text TEXT)")
        }
        override fun execSQL(sql: String) {
            wrap { connection.createStatement().use { it.execute(sql) } }
        }
        override fun query(sql: String): Cursor = query(SimpleSQLiteQuery(sql, emptyArray()))
        override fun query(query: SimpleSQLiteQuery): Cursor = wrap {
            val statement = connection.prepareStatement(query.sql)
            query.bindArgs.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
            val result = statement.executeQuery()
            object : Cursor {
                override fun moveToNext() = result.next()
                override fun moveToFirst() = result.next()
                override fun getString(index: Int): String = result.getString(index + 1)
                override fun getLong(index: Int) = result.getLong(index + 1)
                override fun close() {
                    result.close()
                    statement.close()
                }
            }
        }
        override fun beginTransaction() {
            if (transactions.isEmpty()) {
                connection.autoCommit = false
                rollback = false
            }
            transactions += false
        }
        override fun setTransactionSuccessful() {
            transactions[transactions.lastIndex] = true
        }
        override fun endTransaction() {
            rollback = rollback || !transactions.removeAt(transactions.lastIndex)
            if (transactions.isEmpty()) {
                if (rollback) connection.rollback() else connection.commit()
                connection.autoCommit = true
                if (!rollback) afterCommit?.invoke()
            }
        }
        override fun inTransaction() = transactions.isNotEmpty()
        override fun close() {
            connection.close()
        }
        fun insert(id: String, chat: Int, project: String = "NULL") {
            execSQL("INSERT INTO knowledge_documents VALUES('$id', $chat, $project, 0, 1)")
            execSQL("INSERT INTO knowledge_chunks VALUES('$id-chunk', '$id', 0, 'orchid source $id')")
        }
        private fun <T> wrap(body: () -> T): T = try {
            body()
        } catch (failure: java.sql.SQLException) {
            throw SQLException(failure.message.orEmpty(), failure)
        }
    }

    @Test fun lostTableRepairsInSameIndexAndConversationProjectDeletionScopesRemainEffective() = runBlocking {
        Db().use { db ->
            db.insert("first", 1)
            db.insert("other", 2)
            db.insert("project", 2, "'shared'")
            val index = DocumentSearchIndex(ChatDatabaseV2(Helper(db)))
            assertEquals(setOf("first-chunk"), index.candidates("orchid", 1, null).toSet())
            db.execSQL("DROP TABLE knowledge_chunks_fts")
            assertEquals(setOf("first-chunk"), index.candidates("orchid", 1, null).toSet())
            assertEquals(setOf("first-chunk", "project-chunk"), index.candidates("orchid", 1, "shared").toSet())
            db.execSQL("UPDATE knowledge_documents SET deleted=1 WHERE id='first'")
            assertEquals(emptyList<String>(), index.candidates("orchid", 1, null))
        }
    }

    @Test fun missingInsertTriggerBackfillsWritesThatHappenedBeforeRepair() = runBlocking {
        Db().use { db ->
            db.insert("first", 1)
            val index = DocumentSearchIndex(ChatDatabaseV2(Helper(db)))
            assertEquals(1, index.candidates("orchid", 1, null).size)
            db.execSQL("DROP TRIGGER knowledge_chunks_fts_insert")
            db.insert("second", 1)
            assertEquals(setOf("first-chunk", "second-chunk"), index.candidates("orchid", 1, null).toSet())
            db.insert("third", 1)
            assertEquals(3, index.candidates("orchid", 1, null).size)
        }
    }

    @Test fun enclosingRollbackDoesNotPublishReadinessOfRolledBackSchema() = runBlocking {
        Db().use { db ->
            db.insert("first", 1)
            val index = DocumentSearchIndex(ChatDatabaseV2(Helper(db)))
            db.beginTransaction()
            assertEquals(listOf("first-chunk"), index.candidates("orchid", 1, null))
            db.endTransaction()
            assertEquals(listOf("first-chunk"), index.candidates("orchid", 1, null))
        }
    }

    @Test fun replacementConnectionAndConcurrentQueriesUseTheReplacementCanonicalRows() = runBlocking {
        Db().use { old ->
            Db().use { replacement ->
                old.insert("old", 1)
                replacement.insert("current", 1)
                val helper = Helper(old)
                val index = DocumentSearchIndex(ChatDatabaseV2(helper))
                assertEquals(listOf("old-chunk"), index.candidates("orchid", 1, null))
                helper.writableDatabase = replacement
                val results = (0..7).map { async { index.candidates("orchid", 1, null) } }.awaitAll()
                assertTrue(results.all { it == listOf("current-chunk") })
            }
        }
    }

    @Test fun malformedDerivedSchemaNeverLooksLikeAnEmptySuccessfulSearch() = runBlocking {
        Db().use { db ->
            db.insert("first", 1)
            db.execSQL("CREATE TABLE knowledge_chunks_fts(unrelated TEXT)")
            val index = DocumentSearchIndex(ChatDatabaseV2(Helper(db)))
            assertTrue(runCatching { index.candidates("orchid", 1, null) }.isFailure)
            assertEquals(
                1L,
                db.query("SELECT count(*) FROM knowledge_chunks").use {
                    it.moveToFirst()
                    it.getLong(0)
                }
            )
        }
    }

    @Test fun triggerDropAndWriteAtCommitCannotPublishAnUnverifiedSchemaCookie() = runBlocking {
        Db().use { db ->
            db.insert("first", 1)
            val index = DocumentSearchIndex(ChatDatabaseV2(Helper(db)))
            db.afterCommit = {
                db.afterCommit = null
                db.execSQL("DROP TRIGGER knowledge_chunks_fts_insert")
                db.insert("late", 1)
            }
            assertEquals(setOf("first-chunk", "late-chunk"), index.candidates("orchid", 1, null).toSet())
            db.insert("after", 1)
            assertEquals(3, index.candidates("orchid", 1, null).size)
        }
    }
}
