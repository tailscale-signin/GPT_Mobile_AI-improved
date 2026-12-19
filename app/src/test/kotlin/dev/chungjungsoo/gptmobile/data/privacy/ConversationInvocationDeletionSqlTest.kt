package dev.chungjungsoo.gptmobile.data.privacy

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationInvocationDeletionSqlTest {
    @Test fun paidRecordsKeepOnlyUnlinkedDailyCostsAndOrdinaryOrChildAttributionCannotSurvive() {
        SQLiteDatabase.create(null).use { database ->
            val fields = ModelInvocation::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            database.execSQL("CREATE TABLE model_invocations (${fields.joinToString { "${it.name} ${if (it.type == String::class.java) "TEXT" else "INTEGER"}" }})")
            database.execSQL("CREATE TABLE agent_runs (run_id TEXT, chat_id INTEGER)")
            database.execSQL("INSERT INTO agent_runs VALUES ('owned-run', 17), ('other-run', 170)")
            fun seed(id: String, parent: String, turn: String, cost: Long) {
                val values = ContentValues().apply {
                    fields.forEach { if (it.type == String::class.java) put(it.name, "private-${it.name}") else put(it.name, 99L) }
                    put("id", id)
                    put("parentRunId", parent)
                    put("turnKey", turn)
                    put("costMicros", cost)
                    put("currency", "USD")
                    put("startedAt", 1_720_000_000_123L)
                }
                database.insertOrThrow("model_invocations", null, values)
            }
            seed("paid-owned", "owned-run", "17:first", 12)
            seed("paid-ordinary", "no-run-row", "17:ordinary", 23)
            seed("paid-child", "owned-run", "foreign-root", 7)
            seed("unpaid-ordinary", "no-run-row", "17:unpaid", 0)
            seed("other-chat", "other-run", "170:other", 31)
            seed("unbound", "unproven-parent", "unproven-root", 11)
            database.execSQL(ConversationInvocationDeletionSql.anonymizePaid, arrayOf(17, 17))
            database.execSQL(ConversationInvocationDeletionSql.deleteRemaining, arrayOf(17, 17))
            val expected = mapOf(
                "parentRunId" to "", "turnKey" to "deleted", "provider" to "Deleted conversation", "model" to "", "kind" to "anonymous_cost",
                "inputTokens" to "0", "outputTokens" to "0", "estimated" to "1", "durationMs" to "0", "assistInclusionVerified" to "0",
                "inputTokenSource" to "estimated", "outputTokenSource" to "estimated", "status" to "COMPLETED", "currency" to "USD"
            )
            database.rawQuery("SELECT * FROM model_invocations WHERE kind = 'anonymous_cost'", null).use { cursor ->
                assertEquals(3, cursor.count)
                var total = 0L
                while (cursor.moveToNext()) {
                    for (field in fields) {
                        val column = cursor.getColumnIndexOrThrow(field.name)
                        when (field.name) {
                            "id" -> assertTrue(cursor.getString(column).matches(Regex("deleted:[a-f0-9]{32}")))
                            "costMicros" -> total += cursor.getLong(column)
                            "startedAt" -> assertEquals(0L, cursor.getLong(column) % 86_400_000)
                            in expected -> assertEquals(field.name, expected[field.name], cursor.getString(column))
                            else -> assertNull("Sensitive field ${field.name} survived deletion", cursor.getString(column))
                        }
                    }
                }
                assertEquals(42L, total)
            }
            database.rawQuery("SELECT id FROM model_invocations WHERE id IN ('paid-owned','paid-ordinary','paid-child','unpaid-ordinary')", null).use { assertFalse(it.moveToFirst()) }
            database.rawQuery("SELECT usageEvidenceJson FROM model_invocations WHERE id IN ('other-chat','unbound')", null).use {
                assertEquals(2, it.count)
                while (it.moveToNext()) assertEquals("private-usageEvidenceJson", it.getString(0))
            }
            database.execSQL(ConversationInvocationDeletionSql.anonymizePaid, arrayOf(17, 17))
            database.execSQL(ConversationInvocationDeletionSql.deleteRemaining, arrayOf(17, 17))
            database.rawQuery("SELECT COUNT(*) FROM model_invocations", null).use {
                it.moveToFirst()
                assertEquals(5, it.getInt(0))
            }
        }
    }
}
