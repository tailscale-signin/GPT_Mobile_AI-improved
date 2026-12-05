package dev.chungjungsoo.gptmobile.data.workspace

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticJsonShapeScanner
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticNodeBudget
import dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData
import java.io.FilterReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A diagnostic-only summary of an oversized protected checkpoint. The original is
 * still omitted, never silently promoted to a complete source or used for resume.
 * Only one vault chunk and an 8 KiB pipe are live alongside the bounded summary.
 */
internal suspend fun readProtectedDiagnosticProjection(
    references: List<String>,
    expectedDigest: String,
    maximumBytes: Int,
    beforeRead: suspend () -> Unit,
    authorized: suspend () -> Boolean,
    read: suspend (String) -> ByteArray?,
    omitted: (String) -> Unit,
    projector: DiagnosticValueProjector?
): WorkspaceDiagnosticPayload = coroutineScope {
    val sourceLimit = 1_500_000 // The unchanged protected-checkpoint retention bound.
    val input = ClearingDiagnosticPipe()
    val output = PipedOutputStream(input)
    val context = currentCoroutineContext()
    val parsed = async(Dispatchers.IO) {
        try {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val reader = object : FilterReader(InputStreamReader(input, decoder)) {
                private val shape = DiagnosticJsonShapeScanner(diagnosticNodeBudget(maximumBytes), 24)
                private var quoted = false
                private var escaped = false
                private var stringCharacters = 0

                override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                    context.ensureActive()
                    val count = super.read(buffer, offset, length)
                    for (index in offset until offset + count.coerceAtLeast(0)) {
                        val character = buffer[index]
                        shape.accept(character)?.let { throw ProtectedProjectionLimit(it) }
                        if (quoted) {
                            // Bound even one scalar token before Gson can materialize it.
                            if (++stringCharacters > 64 * 1024) throw ProtectedProjectionLimit("PROTECTED_PAYLOAD_BYTE_LIMIT")
                            if (escaped) {
                                escaped = false
                            } else if (character == '\\') {
                                escaped = true
                            } else if (character == '"') {
                                quoted = false
                            }
                        } else if (character == '"') {
                            quoted = true
                            stringCharacters = 0
                        }
                    }
                    return count
                }
            }
            val projection = ProtectedProjectionReader(maximumBytes)
            ProtectedProjectionResult(
                value = JsonReader(reader).use { json ->
                    json.strictness = Strictness.STRICT
                    projection.read(json)
                },
                references = projection.references.build()
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: ProtectedProjectionLimit) {
            ProtectedProjectionResult(omissionReason = limit.reason)
        } catch (_: Exception) {
            ProtectedProjectionResult(omissionReason = "PROTECTED_PAYLOAD_INVALID_JSON")
        } finally {
            input.close()
        }
    }
    val digest = MessageDigest.getInstance("SHA-256")
    var used = 0
    var sourceFailure: String? = null
    var parserClosed = false
    try {
        withContext(Dispatchers.IO) {
            output.use { stream ->
                for (reference in references) {
                    beforeRead()
                    val chunk = try {
                        read(reference)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (deferred: JavaHeapWorkDeferred) {
                        throw deferred
                    } catch (_: Exception) {
                        sourceFailure = "PROTECTED_STORAGE_UNAVAILABLE"
                        break
                    }
                    if (chunk == null) {
                        sourceFailure = "PROTECTED_CHUNK_MISSING"
                        break
                    }
                    try {
                        if (chunk.size > 64 * 1024 || used + chunk.size > sourceLimit) {
                            sourceFailure = "PROTECTED_PAYLOAD_BYTE_LIMIT"
                            break
                        }
                        used += chunk.size
                        digest.update(chunk)
                        try {
                            stream.write(chunk)
                        } catch (_: IOException) {
                            // Either a syntax error or a capacity limit can close the
                            // reader early. Preserve its specific reason after joining.
                            parserClosed = true
                            break
                        }
                    } finally {
                        chunk.fill(0)
                    }
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } finally {
        output.close()
    }
    val result = parsed.await()
    if (sourceFailure != null) return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = sourceFailure)
    if (parserClosed) return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = result.omissionReason ?: "PROTECTED_PAYLOAD_INVALID_JSON")
    if (DiagnosticRecordChunks.hex(digest.digest()) != expectedDigest) {
        return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = "PROTECTED_DIGEST_MISMATCH")
    }
    if (result.omissionReason != null) return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = result.omissionReason)
    val value = requireNotNull(result.value)
    beforeRead()
    if (!authorized()) return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = "PROTECTED_SOURCE_CHANGED")
    val summary = JsonObject(
        value + (
            "diagnostic_partial_payload" to buildJsonObject {
                put("representation", "BOUNDED_PROTECTED_CHECKPOINT_SUMMARY")
                put("source_sha256", expectedDigest)
                put("source_bytes", used)
                put("complete", false)
                put("reason", "PROTECTED_PAYLOAD_BYTE_LIMIT")
                put("scope", "Diagnostic summary only; omitted checkpoint content is not reconstructed.")
            }
            )
    )
    val criteria = WorkspaceDiagnosticCriteria.fromSource(expectedDigest, value["acceptance_ledger"] as? JsonObject, result.references)
    criteria?.omissionReason?.takeUnless { it == "PROTECTED_CRITERIA_NOT_RECORDED" }?.let(omitted)
    // Pages have their own bounded export records. Do not spend the summary's
    // budget on them or allow a partial generic projection to claim completeness.
    val ledger = summary["acceptance_ledger"] as? JsonObject
    val boundedSummary = if (ledger == null) summary else JsonObject(summary + ("acceptance_ledger" to JsonObject(ledger - "diagnostic_pages")) + listOfNotNull(criteria?.let { "diagnostic_criterion_index" to it.summary() }).toMap())
    val safe = redactChatDebugData((projector ?: DiagnosticValueProjector(maximumBytes, omitted)).element(boundedSummary))
    beforeRead()
    if (!authorized()) return@coroutineScope WorkspaceDiagnosticPayload(true, omissionReason = "PROTECTED_SOURCE_CHANGED")
    // Keep the original omission visible even though useful bounded evidence survived.
    omitted("PROTECTED_PAYLOAD_BYTE_LIMIT")
    return@coroutineScope WorkspaceDiagnosticPayload(true, payload = safe, decodedBytes = used, criteria = criteria)
}

private data class ProtectedProjectionResult(val value: JsonObject? = null, val omissionReason: String? = null, val references: WorkspaceDiagnosticReferences? = null)

private class ProtectedProjectionLimit(val reason: String) : IOException(reason)

private class ClearingDiagnosticPipe : PipedInputStream(8192) {
    override fun close() {
        super.close()
        buffer.fill(0)
    }
}

/** Select only known summary fields; large arrays and source text are skipped by the parser. */
private class ProtectedProjectionReader(maximumBytes: Int, characterBudget: Int = minOf(maximumBytes / 2, 64 * 1024), nodeBudget: Int = 4096) {
    val references = WorkspaceDiagnosticReferences.Builder()
    private var remaining = characterBudget
    private var nodes = nodeBudget
    private val scalarFields = setOf(
        "schema", "run_id", "binding", "ownership_fence", "task_state", "task_outcome", "stop_code", "verification",
        "latest_verdict", "completion_verified", "response_delivered", "required_criteria", "verified_criteria",
        "failure_code", "failed_stage", "recovery_action", "invocation_id", "dispatched", "retryable", "tested_sha",
        "observed_head_sha", "verdict_sha256", "criterion_count", "included_count", "omitted_count", "complete"
    )
    private val summaryFields = setOf("acceptance_explanation", "criterion_state_counts", "blocker_counts", "evidence_class_counts", "diagnostic_projection")

    fun read(reader: JsonReader): JsonObject {
        require(reader.peek() == JsonToken.BEGIN_OBJECT)
        val fields = linkedMapOf<String, JsonElement>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name.length <= 256)
            if (WorkspaceDiagnosticReferences.isRecoveryField(name)) references.continuation(name)
            when {
                name in scalarFields && reader.peek() !in setOf(JsonToken.BEGIN_ARRAY, JsonToken.BEGIN_OBJECT) -> boundedValue(reader, 0)?.let { fields[name] = it }
                name in summaryFields -> boundedValue(reader, 0)?.let { fields[name] = it }
                name == "acceptance_ledger" && reader.peek() == JsonToken.BEGIN_OBJECT -> fields[name] = ledgerSummary(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        require(reader.peek() == JsonToken.END_DOCUMENT)
        return JsonObject(fields)
    }

    private fun ledgerSummary(reader: JsonReader): JsonObject {
        val fields = linkedMapOf<String, JsonElement>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name.length <= 256)
            if (name in setOf("requirements", "capabilities") && reader.peek() == JsonToken.BEGIN_ARRAY) {
                criterionReferences(reader, name)
            } else if (name == "diagnostic_pages" && reader.peek() == JsonToken.BEGIN_ARRAY) {
                // This independent budget preserves every compact criterion while
                // large raw requirements, tool results and history are skipped.
                fields[name] = criterionPages(reader)
            } else if (name in scalarFields || name in summaryFields) {
                boundedValue(reader, 0)?.let { fields[name] = it }
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return JsonObject(fields)
    }

    private fun criterionReferences(reader: JsonReader, kind: String) {
        reader.beginArray()
        var index = 0
        while (reader.hasNext()) {
            val selected = linkedMapOf<String, JsonElement>()
            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                reader.beginObject()
                val bounded = ProtectedProjectionReader(1024, 64 * 1024, 16_384)
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name in setOf("receipt_ids", "pending_dependencies") && reader.peek() == JsonToken.BEGIN_ARRAY) {
                        selected[name] = referenceDigests(reader, name == "pending_dependencies")
                    } else if (name in setOf("id", "state", "receipt_ids", "pending_dependencies")) {
                        selected[name] = bounded.boundedValue(reader, 0) ?: JsonNull
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
                if (bounded.remaining <= 0 || bounded.nodes <= 0) {
                    selected["receipt_ids"] = JsonNull
                    selected["pending_dependencies"] = JsonNull
                }
            } else {
                reader.skipValue()
            }
            references.criterion(JsonObject(selected), kind, index++, alreadyHashed = true)
        }
        reader.endArray()
    }

    private fun referenceDigests(reader: JsonReader, dependency: Boolean): JsonElement {
        val digests = linkedSetOf<String>()
        var complete = true
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() == JsonToken.STRING && digests.size < 16_384) {
                val identity = reader.nextString()
                digests += DiagnosticRecordChunks.sha256(if (dependency) "gptmobile.acceptance-dependency.v1:$identity" else identity)
            } else {
                complete = false
                reader.skipValue()
            }
        }
        reader.endArray()
        return if (complete) JsonArray(digests.map(::JsonPrimitive)) else JsonNull
    }

    private fun criterionPages(reader: JsonReader): JsonArray {
        val pages = mutableListOf<JsonElement>()
        var characters = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (pages.size >= WorkspaceDiagnosticCriteria.MAXIMUM_PAGES || characters >= WorkspaceDiagnosticCriteria.MAXIMUM_CHARACTERS) {
                reader.skipValue()
                // A sentinel makes a truncated index explicitly invalid, including
                // the case where the retained prefix was itself a valid page set.
                if (pages.lastOrNull() != JsonNull) pages.add(JsonNull)
                continue
            }
            val page = ProtectedProjectionReader(1024, minOf(128 * 1024, WorkspaceDiagnosticCriteria.MAXIMUM_CHARACTERS - characters), 8192).boundedValue(reader, 0) ?: JsonNull
            characters += page.toString().length
            pages.add(page)
        }
        reader.endArray()
        return JsonArray(pages)
    }

    private fun boundedValue(reader: JsonReader, depth: Int): JsonElement? {
        if (remaining <= 0 || nodes <= 0 || depth > 16) {
            reader.skipValue()
            return null
        }
        nodes--
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val fields = linkedMapOf<String, JsonElement>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name.length > 256 || remaining < name.length) {
                        reader.skipValue()
                    } else {
                        remaining -= name.length
                        boundedValue(reader, depth + 1)?.let { fields[name] = it }
                    }
                }
                reader.endObject()
                JsonObject(fields)
            }
            JsonToken.BEGIN_ARRAY -> {
                val values = mutableListOf<JsonElement>()
                reader.beginArray()
                while (reader.hasNext()) boundedValue(reader, depth + 1)?.let(values::add)
                reader.endArray()
                JsonArray(values)
            }
            JsonToken.STRING -> reader.nextString().let { value ->
                // Retained scalar strings are independently bounded; the source itself
                // remains below the existing 1.5 MB protected-retention ceiling.
                if (value.length > minOf(remaining, 4096)) {
                    null
                } else {
                    remaining -= value.length
                    JsonPrimitive(value)
                }
            }
            JsonToken.NUMBER -> reader.nextString().let { value ->
                if (value.length > 128 || value.length > remaining) null else Json.parseToJsonElement(value).also { remaining -= value.length }
            }
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                JsonNull
            }
            else -> error("Invalid diagnostic JSON")
        }
    }
}
