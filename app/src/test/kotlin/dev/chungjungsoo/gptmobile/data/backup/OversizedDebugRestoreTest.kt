package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OversizedDebugRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun onlyDebugRequestsAboveTheStoredByteLimitAreRemoved() = withDatabase { database ->
        workspace(database)
        database.execSQL("CREATE TABLE chats_v2 (chat_id INTEGER PRIMARY KEY, title TEXT)")
        database.execSQL("INSERT INTO chats_v2 VALUES (7, 'Saved conversation')")
        database.execSQL("INSERT INTO workspace_records VALUES ('ordinary', 'debug_request', 'Saved diagnostic', 7)")
        database.execSQL("INSERT INTO workspace_records VALUES ('context', 'context', 'Saved context', 7)")

        val limit = BackupRows.MAX_VALUE_BYTES
        for (bytes in listOf(limit - 1, limit, limit + 1)) {
            // SQLite creates the value directly. No large Java string or cursor row is required.
            // Embedded zero bytes also ensure the policy measures bytes, not TEXT character length.
            database.execSQL(
                "INSERT INTO workspace_records VALUES ('boundary', 'debug_request', CAST(zeroblob(?) AS TEXT), 7)",
                arrayOf<Any>(bytes)
            )
            if (bytes > limit) {
                database.beginTransaction()
                try {
                    assertThrows(CancellationException::class.java) {
                        CompleteBackupDatabase.removeOversizedDebugRequests(database) {
                            val retained = database.query("SELECT 1 FROM workspace_records WHERE id = 'boundary'").use { it.moveToFirst() }
                            if (!retained) throw CancellationException("Cancelled staged cleanup")
                        }
                    }
                } finally {
                    database.endTransaction()
                }
                database.query("SELECT LENGTH(CAST(payload AS BLOB)) FROM workspace_records WHERE id = 'boundary'").use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals(bytes, rows.getLong(0))
                }
            }
            assertEquals(if (bytes > limit) 1 else 0, CompleteBackupDatabase.removeOversizedDebugRequests(database))
            assertEquals(0, CompleteBackupDatabase.removeOversizedDebugRequests(database))
            database.query("SELECT LENGTH(CAST(payload AS BLOB)) FROM workspace_records WHERE id = 'boundary'").use { rows ->
                assertEquals(bytes <= limit, rows.moveToFirst())
                if (bytes <= limit) assertEquals(bytes, rows.getLong(0))
            }
            database.execSQL("DELETE FROM workspace_records WHERE id = 'boundary'")
        }

        database.execSQL(
            "INSERT INTO workspace_records VALUES ('large-context', 'context', CAST(zeroblob(?) AS TEXT), 7)",
            arrayOf<Any>(limit + 1)
        )
        assertEquals(0, CompleteBackupDatabase.removeOversizedDebugRequests(database))
        database.query("SELECT LENGTH(CAST(payload AS BLOB)) FROM workspace_records WHERE id = 'large-context'").use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals(limit + 1, rows.getLong(0))
        }
        database.query("SELECT id, payload FROM workspace_records WHERE id IN ('ordinary', 'context') ORDER BY id").use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals("context", rows.getString(0))
            assertEquals("Saved context", rows.getString(1))
            assertTrue(rows.moveToNext())
            assertEquals("ordinary", rows.getString(0))
            assertEquals("Saved diagnostic", rows.getString(1))
            assertEquals(2, rows.count)
        }
        database.query("SELECT title FROM chats_v2 WHERE chat_id = 7").use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals("Saved conversation", rows.getString(0))
        }
    }

    @Test
    fun missingWorkspaceIsIgnoredAndCancellationStopsBeforeMutation() = withDatabase { database ->
        assertEquals(0, CompleteBackupDatabase.removeOversizedDebugRequests(database))
        workspace(database)
        database.execSQL("INSERT INTO workspace_records VALUES ('ordinary', 'debug_request', 'Keep me', 7)")
        assertThrows(CancellationException::class.java) {
            CompleteBackupDatabase.removeOversizedDebugRequests(database) { throw CancellationException("Cancelled restore") }
        }
        database.query("SELECT payload FROM workspace_records WHERE id = 'ordinary'").use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals("Keep me", rows.getString(0))
        }
    }

    private fun workspace(database: SupportSQLiteDatabase) {
        database.execSQL("CREATE TABLE workspace_records (id TEXT PRIMARY KEY, kind TEXT NOT NULL, payload TEXT NOT NULL, chatId INTEGER)")
    }

    private fun withDatabase(block: (SupportSQLiteDatabase) -> Unit) {
        val file = temporary.newFile("staged.sqlite")
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication())
            .name(file.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper -> block(helper.writableDatabase) }
    }
}
