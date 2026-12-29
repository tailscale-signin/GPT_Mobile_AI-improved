package dev.chungjungsoo.gptmobile.data.chat.search

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConversationSearchDatabaseTest {
    private lateinit var helper: SupportSQLiteOpenHelper
    private lateinit var db: SupportSQLiteDatabase

    @Before fun open() {
        helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication()).name(null).callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE chats_v2(chat_id INTEGER PRIMARY KEY,title TEXT NOT NULL,updated_at INTEGER NOT NULL,is_temporary INTEGER NOT NULL DEFAULT 0,is_archived INTEGER NOT NULL DEFAULT 0)")
                    db.execSQL("CREATE TABLE messages_v2(message_id INTEGER PRIMARY KEY,chat_id INTEGER NOT NULL,content TEXT NOT NULL,revisions TEXT NOT NULL DEFAULT '[]',combined_manifest TEXT,combined_sources TEXT NOT NULL DEFAULT '[]',attachments TEXT NOT NULL DEFAULT '[]',current_run_id TEXT,active_revision_index INTEGER NOT NULL DEFAULT -1,ownership_fence INTEGER NOT NULL DEFAULT 0,platform_type TEXT,is_favorite INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL DEFAULT 0,FOREIGN KEY(chat_id) REFERENCES chats_v2(chat_id) ON DELETE CASCADE)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        )
        db = helper.writableDatabase
        db.execSQL("PRAGMA foreign_keys=ON")
        ConversationSearchDatabase.install(db)
    }

    @After fun close() = helper.close()

    private fun chat(id: Int, title: String = "Room $id", updated: Long = id.toLong(), temporary: Boolean = false, archived: Boolean = false) {
        db.execSQL("INSERT INTO chats_v2(chat_id,title,updated_at,is_temporary,is_archived) VALUES(?,?,?,?,?)", arrayOf<Any>(id, title, updated, if (temporary) 1 else 0, if (archived) 1 else 0))
    }
    private fun message(id: Int, chat: Int = id, favorite: Boolean = false, content: String = "Stored") {
        db.execSQL("INSERT INTO messages_v2(message_id,chat_id,content,platform_type,is_favorite,created_at) VALUES(?,?,?,'profile',?,?)", arrayOf<Any>(id, chat, content, if (favorite) 1 else 0, id))
    }
    private fun revision(id: Int) = db.query("SELECT revision FROM conversation_search_state WHERE message_id=?", arrayOf<Any>(id)).use { if (it.moveToFirst()) it.getString(0) else null }
    private fun index(id: Int, text: String, kind: String = "reply", publish: Boolean = true, revision: String = requireNotNull(revision(id))) {
        db.execSQL("INSERT INTO conversation_search_chunks(message_id,revision,kind,revision_index,block,text,revision_key,document_id,source_uid) VALUES(?,?,?,-1,0,?,'','','')", arrayOf<Any>(id, revision, kind, text))
        if (publish) db.execSQL("UPDATE conversation_search_state SET indexed_revision=revision WHERE message_id=?", arrayOf<Any>(id))
    }
    private fun matches(text: String, scope: ConversationSearchScope = ConversationSearchScope.ALL, cursor: ConversationSearchCursor? = null, limit: Int = 41, chatIds: Set<Int>? = null): List<Int> {
        val query = ConversationSearchSql.page(ConversationSearchRequest(text, scope), cursor, limit, chatIds)
        return db.query(query.sql, query.arguments).use { rows -> buildList { while (rows.moveToNext()) add(rows.getInt(0)) } }
    }
    private fun count(table: String) = db.query("SELECT COUNT(*) FROM $table").use {
        it.moveToFirst()
        it.getInt(0)
    }

    @Test fun favoritesPreviewUsesTheSelectedRevisionAndNeverAnAttachmentOrContribution() {
        chat(1)
        message(1, favorite = true)
        index(1, "Private attachment", "attachment")
        index(1, "Current answer")
        index(1, "Older answer", "revision")
        db.execSQL("UPDATE conversation_search_chunks SET revision_index=0 WHERE kind='revision'")
        fun preview(): Pair<String, Int> {
            val page = favoritePageStatement("", null, null)
            return db.query(page.sql, page.arguments).use {
                assertTrue(it.moveToFirst())
                it.getString(4).orEmpty() to it.getInt(5)
            }
        }
        assertEquals("Current answer" to -1, preview())
        db.execSQL("UPDATE messages_v2 SET active_revision_index=0 WHERE message_id=1")
        assertEquals("Older answer" to 0, preview())
    }

    @Test fun installingOnExistingHistoryBackfillsOnlySavedOwnersAndIsIdempotent() {
        val triggers = db.query("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'conversation_search_%'").use { rows -> buildList { while (rows.moveToNext()) add(requireNotNull(rows.getString(0))) } }
        triggers.forEach { db.execSQL("DROP TRIGGER $it") }
        listOf("conversation_search_fts", "conversation_search_chunks", "conversation_search_state", "conversation_search_schema", "conversation_search_summary").forEach { db.execSQL("DROP TABLE $it") }
        chat(1)
        chat(2, temporary = true)
        message(1)
        message(2)
        ConversationSearchDatabase.install(db)
        assertTrue(revision(1) != null)
        assertEquals(null, revision(2))
        val owner = revision(1)
        ConversationSearchDatabase.install(db)
        assertEquals(owner, revision(1))
        assertEquals(1, count("conversation_search_state"))
    }

    private fun summary() = db.query("SELECT pending,failed FROM conversation_search_summary WHERE singleton=1").use {
        it.moveToFirst()
        it.getInt(0) to it.getInt(1)
    }

    @Test fun progressCountersTrackPublicationFailureRetryEditsDeletionAndPrivacyInOwnerTransactions() {
        chat(1)
        chat(2)
        message(1)
        message(2)
        assertEquals(2 to 0, summary())
        index(1, "Complete")
        assertEquals(1 to 0, summary())
        db.execSQL("UPDATE conversation_search_state SET failed_revision=revision WHERE message_id=2")
        assertEquals(0 to 1, summary())
        db.execSQL("UPDATE conversation_search_state SET failed_revision=NULL WHERE message_id=2")
        assertEquals(1 to 0, summary())
        db.execSQL("UPDATE messages_v2 SET content='Changed' WHERE message_id=1")
        assertEquals(2 to 0, summary())
        db.execSQL("UPDATE conversation_search_state SET failed_revision=revision WHERE message_id=1")
        assertEquals(1 to 1, summary())
        db.execSQL("DELETE FROM chats_v2 WHERE chat_id=1")
        assertEquals(1 to 0, summary())
        db.execSQL("UPDATE chats_v2 SET is_temporary=1 WHERE chat_id=2")
        assertEquals(0 to 0, summary())
        db.execSQL("UPDATE chats_v2 SET is_temporary=0 WHERE chat_id=2")
        assertEquals(1 to 0, summary())
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM messages_v2 WHERE message_id=2")
            assertEquals(0 to 0, summary())
        } finally {
            db.endTransaction()
        }
        assertEquals(1 to 0, summary())
    }

    @Test fun v1UpgradeRebuildsOldAnchorsAndInitializesCountersOnce() {
        chat(1)
        message(1)
        index(1, "Old anchor")
        db.execSQL("UPDATE conversation_search_schema SET version=1")
        db.execSQL("UPDATE conversation_search_summary SET pending=99,failed=99")
        ConversationSearchDatabase.install(db)
        assertEquals(1 to 0, summary())
        assertTrue(matches("anchor").isEmpty())
        index(1, "New anchor")
        assertEquals(0 to 0, summary())
        ConversationSearchDatabase.install(db)
        assertEquals(0 to 0, summary())
        assertEquals(listOf(1), matches("anchor"))
    }

    @Test fun replacementCannotDoubleCountOrRetainTheOldOwnerIndex() {
        chat(1)
        message(1)
        index(1, "Old body")
        db.execSQL("INSERT OR REPLACE INTO messages_v2(message_id,chat_id,content,platform_type) VALUES(1,1,'Replacement','profile')")
        assertEquals(1 to 0, summary())
        assertTrue(matches("old").isEmpty())
        db.execSQL("DELETE FROM messages_v2 WHERE message_id=1")
        assertEquals(0 to 0, summary())
    }

    @Test fun titleOnlyAndContentOnlyHitsAreMergedOnceIncludingArchivedConversations() {
        chat(1, "Needle in title")
        chat(2)
        chat(3, "Needle in both")
        chat(4, archived = true)
        for (id in 1..4) message(id)
        index(1, "Unrelated")
        index(2, "Needle in content")
        index(3, "Needle in content")
        index(4, "Needle archived")
        assertEquals(listOf(4, 3, 2, 1), matches("Needle"))
        assertEquals(listOf(4), matches("Needle", ConversationSearchScope.ARCHIVED))
        ConversationSearchDatabase.install(db)
        assertEquals(4, count("conversation_search_state"))
        assertEquals(listOf(4, 3, 2, 1), matches("Needle"))
    }

    @Test fun prefixTermsCanSpanBlocksButPartialAndInvalidatedRevisionsNeverQualify() {
        chat(1)
        message(1)
        index(1, "Archaeology research", publish = false)
        assertTrue(matches("archae").isEmpty())
        index(1, "Multilingual evidence")
        assertEquals(listOf(1), matches("archae evid"))
        val oldRevision = revision(1)!!
        db.execSQL("UPDATE messages_v2 SET content='New body' WHERE message_id=1")
        assertNotEquals(oldRevision, revision(1))
        assertTrue(matches("archae").isEmpty())
        index(1, "Archaeology stale", revision = oldRevision)
        assertTrue(matches("archae").isEmpty())
        index(1, "Current evidence")
        assertEquals(listOf(1), matches("current"))
    }

    @Test fun deletionAndTemporaryConversionRemoveFtsTokensAndIdentityCannotBeReused() {
        chat(1)
        chat(2, temporary = true)
        message(1)
        message(2)
        assertEquals(null, revision(2))
        index(1, "Private phrase")
        val old = revision(1)
        db.execSQL("DELETE FROM messages_v2 WHERE message_id=1")
        assertEquals(0, count("conversation_search_chunks"))
        assertTrue(matches("private").isEmpty())
        message(1)
        assertNotEquals(old, revision(1))
        index(1, "Replacement")
        db.execSQL("UPDATE chats_v2 SET is_temporary=1 WHERE chat_id=1")
        assertEquals(0, count("conversation_search_chunks"))
        assertEquals(null, revision(1))
        assertTrue(matches("replacement").isEmpty())
        db.execSQL("UPDATE chats_v2 SET is_temporary=0 WHERE chat_id=1")
        assertTrue(revision(1) != null)
        index(1, "Saved again")
        db.execSQL("DELETE FROM chats_v2 WHERE chat_id=1")
        assertEquals(0, count("conversation_search_state"))
        assertEquals(0, count("conversation_search_chunks"))
        db.query("SELECT COUNT(*) FROM conversation_search_fts WHERE conversation_search_fts MATCH 'saved'").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
    }

    @Test fun queryTermsCannotBeAssembledAcrossDifferentRevisionsOrContributors() {
        chat(1)
        message(1)
        index(1, "alpha current")
        index(1, "beta old", "revision")
        assertTrue(matches("alpha beta").isEmpty())
        index(1, "alpha one", "contribution")
        db.execSQL("UPDATE conversation_search_chunks SET source_uid='one' WHERE kind='contribution'")
        index(1, "beta two", "contribution")
        db.execSQL("UPDATE conversation_search_chunks SET source_uid='two' WHERE text='beta two'")
        assertTrue(matches("alpha beta").isEmpty())
        db.execSQL("UPDATE messages_v2 SET is_favorite=1 WHERE message_id=1")
        val favorite = favoritePageStatement("alpha beta", null, null)
        db.query(favorite.sql, favorite.arguments).use { assertTrue(!it.moveToFirst()) }
        index(1, "alpha beta same answer")
        db.query(favorite.sql, favorite.arguments).use { assertTrue(it.moveToFirst()) }
    }

    @Test fun favoritesAttachmentsAndLiteralTitlesDoNotMatchAnUnrelatedScope() {
        chat(1, "100% title_under")
        chat(2, "1000 titleXunder")
        message(1, favorite = true)
        message(2)
        index(1, "shared reply")
        index(2, "shared attachment", "attachment")
        assertEquals(listOf(1), matches("100%"))
        assertEquals(listOf(1), matches("title_under"))
        assertEquals(listOf(1), matches("shared", ConversationSearchScope.FAVORITES))
        assertEquals(listOf(2), matches("shared", ConversationSearchScope.ATTACHMENTS))
        assertTrue(matches("\" OR * -", ConversationSearchScope.ATTACHMENTS).isEmpty())
        db.execSQL("UPDATE messages_v2 SET is_favorite=0 WHERE message_id=1")
        assertTrue(matches("shared", ConversationSearchScope.FAVORITES).isEmpty())
    }

    @Test fun keysetPaginationDoesNotDuplicateEqualTimestampRoomsAndKeepsFortyResults() {
        for (id in 1..83) {
            chat(id, "Needle $id", updated = 100)
            message(id)
        }
        val first = matches("Needle").take(40)
        val second = matches("Needle", cursor = ConversationSearchCursor(100, first.last())).take(40)
        val third = matches("Needle", cursor = ConversationSearchCursor(100, second.last()))
        assertEquals(40, first.size)
        assertEquals(40, second.size)
        assertEquals(3, third.size)
        assertEquals((83 downTo 1).toList(), first + second + third)
    }

    @Test fun blankScopesUseCanonicalMetadataWithoutBackfillAndRespectPrivacyAndOutcomeCandidates() {
        chat(1)
        chat(2, archived = true)
        chat(3)
        chat(4)
        chat(5, temporary = true, archived = true)
        message(1)
        message(2)
        message(3, favorite = true)
        message(4)
        message(5, favorite = true)
        db.execSQL("UPDATE messages_v2 SET attachments='[{\"displayName\":\"report.pdf\"}]' WHERE message_id IN (4,5)")
        assertEquals(listOf(2), matches("", ConversationSearchScope.ARCHIVED))
        assertEquals(listOf(3), matches("", ConversationSearchScope.FAVORITES))
        assertEquals(listOf(4), matches("", ConversationSearchScope.ATTACHMENTS))
        for ((scope, expected) in listOf(ConversationSearchScope.ALL to listOf(4, 3, 2, 1), ConversationSearchScope.ARCHIVED to listOf(2), ConversationSearchScope.FAVORITES to listOf(3), ConversationSearchScope.ATTACHMENTS to listOf(4))) {
            assertEquals(expected, matches("", scope, chatIds = (1..2000).toSet()))
            assertTrue(matches("", scope, chatIds = emptySet()).isEmpty())
            assertTrue(matches("", scope, chatIds = setOf(5)).isEmpty())
        }
        assertTrue(matches("", ConversationSearchScope.FAVORITES, chatIds = setOf(1, 2, 4)).isEmpty())
        assertEquals(listOf(3), matches("", chatIds = setOf(3)))
        db.execSQL("UPDATE chats_v2 SET is_temporary=1 WHERE chat_id=3")
        assertTrue(matches("", ConversationSearchScope.FAVORITES).isEmpty())
    }

    @Test fun scopedOutcomeCandidatesKeepKeysetOrderAndCannotWidenALiteralQuery() {
        for (id in 1..83) {
            chat(id, "Needle", updated = 100, archived = true)
            message(id, favorite = true)
            index(id, "needle")
        }
        val candidates = (1..83).filter { it % 2 == 1 }.toSet()
        val first = matches("", ConversationSearchScope.ARCHIVED, chatIds = candidates).take(40)
        val second = matches("", ConversationSearchScope.ARCHIVED, ConversationSearchCursor(100, first.last()), chatIds = candidates)
        assertEquals((83 downTo 1 step 2).toList(), first + second)
        assertEquals(40, first.size)
        assertEquals(2, second.size)
        assertEquals(listOf(5, 3), matches("needle", ConversationSearchScope.FAVORITES, ConversationSearchCursor(100, 7), chatIds = setOf(3, 5, 7)))
        assertTrue(matches("absent", ConversationSearchScope.FAVORITES, chatIds = candidates).isEmpty())
    }

    @Test fun starredPagesReturnBoundedPreviewsAndRespectGroupAndCursor() {
        for (id in 1..43) {
            chat(id)
            message(id, favorite = true, content = "body".repeat(1000))
            index(id, "evidence " + "content".repeat(1000))
        }
        fun favorites(ids: Set<Int>? = null, cursor: ConversationCollectionCursor? = null): List<Pair<Int, String>> {
            val query = favoritePageStatement("evid", ids, cursor)
            return db.query(query.sql, query.arguments).use { rows -> buildList { while (rows.moveToNext()) add(rows.getInt(0) to rows.getString(4).orEmpty()) } }
        }
        assertEquals(41, favorites().size)
        assertTrue(favorites().all { it.second.length <= 240 })
        assertEquals(listOf(3, 1), favorites(setOf(1, 3)).map { it.first })
        assertEquals(listOf(3, 2, 1), favorites(cursor = ConversationCollectionCursor(4, 4)).map { it.first })
        assertTrue(favorites(emptySet()).isEmpty())
    }
}
