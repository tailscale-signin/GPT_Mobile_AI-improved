package dev.chungjungsoo.gptmobile.data.diagnostics

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.FilterReader
import java.io.IOException
import java.io.Reader
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Whole JSON scalar values are redacted before fragmentation; raw text is never cut across a secret. */
internal object DiagnosticJsonFragments {
    data class Result(val fragments: Int, val complete: Boolean, val failure: String? = null)

    suspend fun read(
        input: Reader,
        field: String,
        maximumCharacters: Int,
        redact: (JsonElement) -> JsonElement,
        emit: suspend (JsonObject) -> Unit
    ): Result {
        require(maximumCharacters in 1024..1_048_576)
        var count = 0
        val bounded = object : FilterReader(input) {
            var quoted = false
            var escaped = false
            var scalar = 0
            var primitive = 0
            var total = 0L
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                val size = super.read(buffer, offset, minOf(length, 4096))
                for (index in offset until offset + size.coerceAtLeast(0)) {
                    if (++total > 32L * 1024 * 1024) throw FragmentLimit("OVERSIZED_FIELD_SOURCE_LIMIT")
                    val character = buffer[index]
                    if (quoted) {
                        if (++scalar > maximumCharacters / 2) throw FragmentLimit("OVERSIZED_FIELD_SCALAR_LIMIT")
                        if (escaped) {
                            escaped = false
                        } else if (character == '\\') {
                            escaped = true
                        } else if (character == '"') {
                            quoted = false
                        }
                    } else if (character == '"') {
                        quoted = true
                        scalar = 0
                        primitive = 0
                    } else if (character.isWhitespace() || character in "{}[]:,") {
                        primitive = 0
                    } else if (++primitive > 128) {
                        throw FragmentLimit("OVERSIZED_FIELD_NUMBER_LIMIT")
                    }
                }
                return size
            }
        }
        suspend fun fragment(path: List<String>, kind: String, value: JsonElement) {
            if (count >= 262_144) throw FragmentLimit("OVERSIZED_FIELD_NODE_LIMIT")
            // The complete original ancestry is retained for credential-key policy.
            // This path is used only for explicitly selected full-forensic capture.
            // Archive expansion must precede credential redaction. Applying it
            // afterwards could expose a credential that was still compressed.
            val projectedValue = DiagnosticValueProjector(maximumCharacters) { throw FragmentLimit(it) }.element(value)
            var wrapped = projectedValue
            (listOf(field) + path).asReversed().forEach { key -> wrapped = JsonObject(mapOf(key to wrapped)) }
            var safe = redact(wrapped)
            val kept = mutableListOf<String>()
            for (key in listOf(field) + path) {
                val parent = safe as? JsonObject ?: break
                safe = parent[key] ?: throw FragmentLimit("OVERSIZED_FIELD_REDACTION_SHAPE")
                kept += key
            }
            val pointer = kept.joinToString("/", prefix = "/") { it.replace("~", "~0").replace("/", "~1") }
            if (redact(JsonPrimitive(pointer)) != JsonPrimitive(pointer)) throw FragmentLimit("OVERSIZED_FIELD_SENSITIVE_NAME")
            val record = buildJsonObject {
                put("fragmentIndex", count)
                put("pointer", pointer)
                put("nodeKind", if (kept.size == path.size + 1 && safe === projectedValue) kind else "REDACTED_VALUE")
                put("value", safe)
                put("valueSha256", DiagnosticRecordChunks.sha256(safe.toString()))
            }
            // A stage budget, revoked authority or a sink failure is a capture
            // boundary, not malformed JSON. Preserve its original exception.
            try {
                emit(record)
            } catch (failure: Exception) {
                throw EmissionFailure(failure)
            }
            count++
        }
        try {
            JsonReader(bounded).use { reader ->
                reader.strictness = Strictness.STRICT
                suspend fun readValue(path: List<String>) {
                    if (path.size > 24) throw FragmentLimit("NESTED_DIAGNOSTIC_DEPTH_LIMIT")
                    when (reader.peek()) {
                        JsonToken.BEGIN_OBJECT -> {
                            reader.beginObject()
                            fragment(path, "OBJECT", JsonObject(emptyMap()))
                            val names = hashSetOf<String>()
                            var nameCharacters = 0
                            while (reader.hasNext()) {
                                val key = reader.nextName()
                                nameCharacters += key.length
                                if (dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec.PREFIX in key) throw FragmentLimit("ARCHIVED_FIELD_NAME_NOT_EXPORTED")
                                if (key.length > 1024 || nameCharacters > maximumCharacters || names.size >= 4096 || !names.add(key)) throw FragmentLimit("OVERSIZED_FIELD_OBJECT_LIMIT")
                                readValue(path + key)
                            }
                            reader.endObject()
                        }
                        JsonToken.BEGIN_ARRAY -> {
                            reader.beginArray()
                            fragment(path, "ARRAY", JsonArray(emptyList()))
                            var index = 0
                            while (reader.hasNext()) readValue(path + (index++).toString())
                            reader.endArray()
                        }
                        JsonToken.STRING -> fragment(path, "VALUE", JsonPrimitive(reader.nextString()))
                        JsonToken.NUMBER -> {
                            val number = reader.nextString()
                            if (number.length > 128) throw FragmentLimit("OVERSIZED_FIELD_NUMBER_LIMIT")
                            fragment(path, "VALUE", Json.parseToJsonElement(number))
                        }
                        JsonToken.BOOLEAN -> fragment(path, "VALUE", JsonPrimitive(reader.nextBoolean()))
                        JsonToken.NULL -> {
                            reader.nextNull()
                            fragment(path, "VALUE", JsonNull)
                        }
                        else -> throw FragmentLimit("OVERSIZED_FIELD_INVALID_JSON")
                    }
                }
                if (reader.peek() !in setOf(JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY)) throw FragmentLimit("OVERSIZED_FIELD_NOT_STRUCTURED")
                readValue(emptyList())
                if (reader.peek() != JsonToken.END_DOCUMENT) throw FragmentLimit("OVERSIZED_FIELD_INVALID_JSON")
            }
            return Result(count, true)
        } catch (failed: EmissionFailure) {
            throw failed.cause
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (deferred: JavaHeapWorkDeferred) {
            throw deferred
        } catch (limit: FragmentLimit) {
            return Result(count, false, limit.reason)
        } catch (_: IOException) {
            return Result(count, false, "OVERSIZED_FIELD_READ_FAILED")
        } catch (_: IllegalArgumentException) {
            return Result(count, false, "OVERSIZED_FIELD_INVALID_JSON")
        } finally {
            bounded.close()
        }
    }

    private class FragmentLimit(val reason: String) : IOException(reason)
    private class EmissionFailure(override val cause: Exception) : RuntimeException(cause)
}
