package dev.chungjungsoo.gptmobile.data.diagnostics

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.InputStreamReader
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Keeps an oversized run's identity and small fields; structured forensic fields use bounded reads. */
internal object DiagnosticDatabaseFields {
    suspend fun capture(
        database: SupportSQLiteDatabase,
        table: String,
        where: String,
        rowId: Long,
        columns: List<String>,
        maximumBytes: Int,
        contentMode: DiagnosticContentMode,
        beforeRead: suspend () -> Unit,
        redact: (JsonElement) -> JsonElement,
        omitted: (String) -> Unit,
        emit: suspend (JsonObject) -> Unit
    ): JsonObject? {
        require(table == "agent_runs" && columns.all { it.matches(Regex("[A-Za-z_][A-Za-z_0-9]*")) })
        beforeRead()
        val sizes = database.query(
            SimpleSQLiteQuery(
                "SELECT " + columns.joinToString { "COALESCE(length(CAST(t.\"$it\" AS BLOB)), 0)" } +
                    " FROM $table t WHERE t.rowid = ? AND ($where)",
                arrayOf<Any?>(rowId)
            )
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            columns.mapIndexed { index, name -> name to cursor.getLong(index) }.sortedBy { it.second }
        }
        var remaining = maximumBytes
        val projector = DiagnosticValueProjector(maximumBytes, omitted)
        val fields = linkedMapOf<String, JsonElement>()
        for ((column, expectedBytes) in sizes) {
            beforeRead()
            // One small cell at a time, with the length checked in the same query.
            // Small fields go first, so a snapshot cannot consume the identity budget.
            val cell = database.query(
                SimpleSQLiteQuery(
                    "SELECT typeof(t.\"$column\"), COALESCE(length(CAST(t.\"$column\" AS BLOB)), 0), " +
                        "CASE WHEN COALESCE(length(CAST(t.\"$column\" AS BLOB)), 0) <= ? THEN t.\"$column\" ELSE NULL END " +
                        "FROM $table t WHERE t.rowid = ? AND ($where)",
                    arrayOf<Any?>(remaining, rowId)
                )
            ).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getLong(1) != expectedBytes) return null
                val type = cursor.getString(0)
                val bounded = expectedBytes <= remaining
                val value = when {
                    !bounded -> null
                    type == "null" -> JsonNull
                    type == "integer" -> JsonPrimitive(cursor.getLong(2))
                    type == "real" -> JsonPrimitive(cursor.getDouble(2))
                    type == "text" -> projector.text(cursor.getString(2))
                    else -> null
                }
                type to value
            }
            if (cell.second != null) {
                fields[column] = cell.second!!
                remaining -= expectedBytes.toInt()
                continue
            }
            val fieldId = UUID.randomUUID().toString()
            var chain = "0".repeat(64)
            var result = DiagnosticJsonFragments.Result(0, false, "OVERSIZED_FIELD_BYTE_LIMIT")
            var sourceSha256: String? = null
            if (contentMode == DiagnosticContentMode.FULL_FORENSIC && cell.first == "text" && expectedBytes in 1..32L * 1024 * 1024) {
                val streamed = stream(database, table, where, rowId, column, expectedBytes, beforeRead) { reader ->
                    DiagnosticJsonFragments.read(reader, column, maximumBytes, redact) { fragment ->
                        val digest = DiagnosticRecordChunks.sha256(fragment.toString())
                        chain = DiagnosticRecordChunks.sha256(chain + digest)
                        emit(
                            buildJsonObject {
                                put("kind", "diagnostic_field_fragment")
                                put("schema", "gptmobile.diagnostic-field.v1")
                                put("table", table)
                                put("rowId", rowId)
                                put("field", column)
                                put("fieldId", fieldId)
                                put("fragment", fragment)
                                put("fragmentSha256", digest)
                                put("chainSha256", chain)
                            }
                        )
                    }
                }
                result = streamed.first
                sourceSha256 = streamed.second
            }
            if (!result.complete) omitted(result.failure ?: "OVERSIZED_FIELD_INCOMPLETE")
            val reference = buildJsonObject {
                put("kind", "diagnostic_field_reference")
                put("schema", "gptmobile.diagnostic-field.v1")
                put("fieldId", fieldId)
                put("complete", result.complete)
                put("fragments", result.fragments)
                put("sourceBytes", expectedBytes)
                put("representation", if (result.fragments > 0) "CREDENTIAL_REDACTED_JSON_TREE_FROM_TEXT" else "UNAVAILABLE")
                put("chainSha256", chain)
                sourceSha256?.let { put("observedSourceSha256", it) }
                result.failure?.let { put("reason", it) }
            }
            // This footer is the commit record. Fragments alone never prove a complete field.
            emit(
                buildJsonObject {
                    put("kind", "diagnostic_field_commit")
                    put("table", table)
                    put("rowId", rowId)
                    put("field", column)
                    put("reference", reference)
                }
            )
            fields[column] = reference
        }
        return JsonObject(fields)
    }

    private suspend fun stream(
        database: SupportSQLiteDatabase,
        table: String,
        where: String,
        rowId: Long,
        column: String,
        expectedBytes: Long,
        beforeRead: suspend () -> Unit,
        read: suspend (InputStreamReader) -> DiagnosticJsonFragments.Result
    ): Pair<DiagnosticJsonFragments.Result, String?> = supervisorScope {
        val input = PipedInputStream(8192)
        val output = PipedOutputStream(input)
        var sourceFailure: Exception? = null
        val producer = async(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                output.use {
                    var offset = 0L
                    while (offset < expectedBytes) {
                        val bytes = try {
                            currentCoroutineContext().ensureActive()
                            beforeRead()
                            database.query(
                                SimpleSQLiteQuery(
                                    "SELECT substr(CAST(t.\"$column\" AS BLOB), ?, 32768) FROM $table t " +
                                        "WHERE t.rowid = ? AND ($where) AND length(CAST(t.\"$column\" AS BLOB)) = ?",
                                    arrayOf<Any?>(offset + 1, rowId, expectedBytes)
                                )
                            ).use { cursor ->
                                check(cursor.moveToFirst()) { "SOURCE_CHANGED_DURING_CAPTURE" }
                                cursor.getBlob(0).also { check(it.isNotEmpty()) { "SOURCE_CHANGED_DURING_CAPTURE" } }
                            }
                        } catch (failure: Exception) {
                            // Cancellation of our producer after a bounded parse
                            // is local cleanup. A callback's own cancellation,
                            // authority or budget exception remains authoritative.
                            if (failure !is kotlinx.coroutines.CancellationException || currentCoroutineContext().isActive) sourceFailure = failure
                            return@async null
                        }
                        digest.update(bytes)
                        output.write(bytes)
                        offset += bytes.size
                    }
                }
                DiagnosticRecordChunks.hex(digest.digest())
            } catch (_: java.io.IOException) {
                // The bounded reader closes its pipe when it reaches a field limit.
                null
            } finally {
                output.close()
            }
        }
        try {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val result = InputStreamReader(input, decoder).use { read(it) }
            if (result.complete) {
                val hash = producer.await()
                sourceFailure?.let { throw it }
                (if (hash == null) result.copy(complete = false, failure = "OVERSIZED_FIELD_READ_FAILED") else result) to hash
            } else {
                producer.cancelAndJoin()
                currentCoroutineContext().ensureActive()
                sourceFailure?.let { throw it }
                result to null
            }
        } finally {
            input.close()
            producer.cancelAndJoin()
        }
    }
}
