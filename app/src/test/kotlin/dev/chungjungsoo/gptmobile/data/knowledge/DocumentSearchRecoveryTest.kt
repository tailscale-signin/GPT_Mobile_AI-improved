package dev.chungjungsoo.gptmobile.data.knowledge

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DocumentSearchRecoveryTest {
    private lateinit var database: ChatDatabaseV2

    @Before fun setup() {
        database = createDatabase()
    }

    @After fun close() {
        database.close()
    }

    @Test fun sameIndexRepairsLostTableAndKeepsConversationScopeAndDeletion() = runBlocking {
        val first = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "First")).toInt()
        val other = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other")).toInt()
        val index = DocumentSearchIndex(database)
        val documents = MemoryDocumentRepository(database, MemoryScopeResolver(database), index)
        val visible = documents.index("Visible", "Kotlin evidence", chatId = first)
        documents.index("Other", "Kotlin secret", chatId = other)
        assertEquals(DocumentSearchAvailability.REBUILT, index.search("Kotlin", first, null).availability)
        withContext(Dispatchers.IO) { database.openHelper.writableDatabase.execSQL("DROP TABLE knowledge_chunks_fts") }
        val recovered = documents.recall(first, "Kotlin")
        assertEquals(DocumentSearchAvailability.REBUILT, recovered.searchAvailability)
        assertTrue(recovered.text.contains("Kotlin evidence"))
        assertFalse(recovered.text.contains("Kotlin secret"))
        documents.delete(visible)
        assertFalse(documents.search("Kotlin", first).contains("Kotlin evidence"))
    }

    @Test fun originalChatOnlyKeepsItsAttachmentsAndExcludesSharedProjectDocumentsFromEveryLookup() = runBlocking {
        val first = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "First")).toInt()
        val other = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other")).toInt()
        val dao = database.knowledgeDao()
        dao.saveProject(KnowledgeProject("p", "Shared"))
        dao.attachChat(KnowledgeProjectChat(first, "p"))
        dao.attachChat(KnowledgeProjectChat(other, "p"))
        val scopes = MemoryScopeResolver(database)
        val documents = MemoryDocumentRepository(database, scopes, DocumentSearchIndex(database))
        val local = documents.index("Local", "Kotlin attachment", chatId = first)
        documents.index("Project", "Kotlin shared", projectId = "p")
        documents.index("Other", "Kotlin sibling", chatId = other, projectId = "p")
        val shared = documents.recall(first, "Kotlin")
        assertEquals(3, shared.sources.size)
        documents.validateRecall(shared)
        assertTrue(runCatching { documents.validateRecall(shared.copy(sameChatOnly = true)) }.exceptionOrNull() is IllegalArgumentException)
        for (repo in listOf(documents, MemoryDocumentRepository(database, scopes))) {
            assertTrue(repo.search("sibling", first).contains("Kotlin sibling"))
            assertFalse(repo.search("sibling", first, sameChatOnly = true).contains("Kotlin sibling"))
            for (query in listOf("Kotlin", "overview", "whole document")) {
                val reply = repo.recall(first, query, sameChatOnly = true)
                assertEquals(local, reply.sources.single().document.id)
                assertTrue(reply.text.contains("1 of 1"))
                assertTrue(reply.text.contains("Kotlin attachment"))
                assertFalse(reply.text.contains("Kotlin shared"))
                assertFalse(reply.text.contains("Kotlin sibling"))
                repo.validateRecall(reply)
            }
        }
        val pending = documents.recall(first, "Kotlin", sameChatOnly = true)
        documents.delete(local)
        assertTrue(runCatching { documents.validateRecall(pending) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(documents.recall(first, "overview", sameChatOnly = true).text.isEmpty())
    }

    @Test fun missingTriggerRebuildsRowsChangedWhileTriggerWasAbsent() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Recall")).toInt()
        val index = DocumentSearchIndex(database)
        val documents = MemoryDocumentRepository(database, MemoryScopeResolver(database), index)
        documents.index("First", "Initial Kotlin", chatId = chat)
        index.search("Kotlin", chat, null)
        withContext(Dispatchers.IO) { database.openHelper.writableDatabase.execSQL("DROP TRIGGER knowledge_chunks_fts_insert") }
        val added = documents.index("Second", "Recovered Kotlin", chatId = chat)
        val result = index.search("Kotlin", chat, null)
        assertEquals(DocumentSearchAvailability.REBUILT, result.availability)
        assertTrue(result.ids.any { it.startsWith("$added:") })
    }

    @Test fun enclosingRollbackCannotPublishIndexReadiness() = runBlocking {
        val index = DocumentSearchIndex(database)
        withContext(Dispatchers.IO) {
            val db = database.openHelper.writableDatabase
            db.beginTransaction()
            try {
                assertEquals(DocumentSearchAvailability.REBUILT, index.search("Kotlin", 1, null).availability)
            } finally {
                db.endTransaction()
            }
            assertFalse(db.query("SELECT name FROM sqlite_master WHERE name = 'knowledge_chunks_fts'").use { it.moveToFirst() })
            assertEquals(DocumentSearchAvailability.REBUILT, index.search("Kotlin", 1, null).availability)
        }
    }

    @Test fun replacementConnectionAndConcurrentReadersRecheckPhysicalSchema() = runBlocking {
        val replacement = createDatabase()
        try {
            var active = database
            val index = DocumentSearchIndex { active.openHelper.writableDatabase }
            index.search("Kotlin", 1, null)
            active = replacement
            val results = (1..8).map { async(Dispatchers.IO) { index.search("Kotlin", 1, null) } }.awaitAll()
            assertEquals(1, results.count { it.availability == DocumentSearchAvailability.REBUILT })
            assertTrue(results.all { it.availability != DocumentSearchAvailability.UNAVAILABLE })
        } finally {
            replacement.close()
        }
    }

    @Test fun failedRepairReturnsUnavailableWithoutFalseNoMatchesOrLeakingDocuments() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Recall")).toInt()
        val index = DocumentSearchIndex(database)
        val documents = MemoryDocumentRepository(database, MemoryScopeResolver(database), index)
        documents.index("Evidence", "Kotlin retained source", chatId = chat)
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.execSQL("CREATE TABLE knowledge_chunks_fts (unexpected TEXT)")
        }
        val result = documents.recall(chat, "Kotlin")
        assertEquals(DocumentSearchAvailability.UNAVAILABLE, result.searchAvailability)
        assertTrue(result.sources.isEmpty())
        assertTrue(result.text.contains("temporarily unavailable"))
        assertFalse(result.text.contains("No matching"))
        assertFalse(result.text.contains("Kotlin retained source"))
        assertEquals(1, database.knowledgeDao().scopedChunkCount(chat, null))
    }

    @Test fun tableLossBetweenSchemaCheckAndQueryGetsExactlyOneRetry() = runBlocking {
        val db = withContext(Dispatchers.IO) { database.openHelper.writableDatabase }
        var searches = 0
        var loseEveryAttempt = false
        val racing = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, arguments ->
            val query = arguments?.firstOrNull() as? SupportSQLiteQuery
            if (method.name == "query" && query?.sql?.contains("knowledge_chunks_fts MATCH") == true) {
                searches++
                if (loseEveryAttempt || searches == 1) db.execSQL("DROP TABLE knowledge_chunks_fts")
            }
            try {
                method.invoke(db, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
        } as SupportSQLiteDatabase
        val index = DocumentSearchIndex { racing }
        assertEquals(DocumentSearchAvailability.REBUILT, index.search("Kotlin", 1, null).availability)
        assertEquals(2, searches)
        searches = 0
        loseEveryAttempt = true
        assertEquals(DocumentSearchAvailability.UNAVAILABLE, index.search("Kotlin", 1, null).availability)
        assertEquals(2, searches)
    }

    @Test fun triggerDroppedAtCommitCannotBindReadinessToAnUnverifiedSchemaCookie() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Recall")).toInt()
        val document = MemoryDocumentRepository(database, MemoryScopeResolver(database), DocumentSearchIndex(database)).index("Initial", "Orchid first", chatId = chat)
        val db = withContext(Dispatchers.IO) { database.openHelper.writableDatabase }
        var commits = 0
        val racing = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, arguments ->
            val value = try {
                method.invoke(db, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            if (method.name == "endTransaction" && ++commits == 1) {
                db.execSQL("DROP TRIGGER knowledge_chunks_fts_insert")
                db.execSQL("INSERT INTO knowledge_chunks(id, documentId, chunkIndex, startOffset, endOffset, text) VALUES (?, ?, ?, ?, ?, ?)", arrayOf<Any>("late-chunk", document, 1, 13, 25, "Orchid later"))
            }
            value
        } as SupportSQLiteDatabase
        val index = DocumentSearchIndex { racing }
        val found = index.search("orchid", chat, null)
        assertEquals(DocumentSearchAvailability.REBUILT, found.availability)
        assertTrue("A write between trigger loss and readiness publication must be backfilled", "late-chunk" in found.ids)
        assertEquals(2, commits)
        assertEquals(DocumentSearchAvailability.READY, index.search("orchid", chat, null).availability)
    }

    @Test fun onlyExactDerivedTableLossCanTriggerAutomaticRepair() {
        assertTrue(DocumentSearchIndex.missingDerivedIndex(SQLiteException("no such table: knowledge_chunks_fts (code 1)")))
        assertTrue(DocumentSearchIndex.missingDerivedIndex(SQLiteException("no such table: main.knowledge_chunks_fts")))
        assertFalse(DocumentSearchIndex.missingDerivedIndex(SQLiteException("no such table: knowledge_documents")))
        assertFalse(DocumentSearchIndex.missingDerivedIndex(SQLiteException("no such table: knowledge_chunks_fts_backup")))
        assertFalse(DocumentSearchIndex.missingDerivedIndex(SQLiteException("database disk image is malformed")))
    }

    private fun createDatabase(): ChatDatabaseV2 = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
}
