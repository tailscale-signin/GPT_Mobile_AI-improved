package dev.chungjungsoo.gptmobile.data.github

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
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
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Authenticate a protected original without reconstructing its omitted result tree.
 * Gson skips unknown values directly from its reader, including a single giant string.
 * Source transport retains one protected chunk and an 8 KiB pipe. Metadata matching
 * can decode a scalar/key; only explicit hydration constructs the requested result tree.
 */
internal object GitHubOriginalReceiptReader {
    private val projectionFields = setOf(
        "result", "retained_excerpts", "review_projection", "review_projection_complete", "verified_source_digest",
        "original_receipt_id", "original_result_sha256", "original_retrieval", "original_chunks",
        "original_receipt_sha256", "original_receipt_characters"
    )

    suspend fun validate(
        manifest: JsonObject,
        expectedHash: String,
        expectedCharacters: Long,
        maximumBytes: Int,
        chunkCount: Int,
        readChunk: suspend (Int) -> String?
    ): Boolean = read(manifest, expectedHash, expectedCharacters, maximumBytes, chunkCount, false, readChunk) != null

    /** Read one requested original directly into its tree, without a body-sized joined string. */
    suspend fun hydrate(
        manifest: JsonObject,
        expectedHash: String,
        expectedCharacters: Long,
        maximumBytes: Int,
        chunkCount: Int,
        readChunk: suspend (Int) -> String?
    ): JsonObject? = read(manifest, expectedHash, expectedCharacters, maximumBytes, chunkCount, true, readChunk)

    private suspend fun read(
        manifest: JsonObject,
        expectedHash: String,
        expectedCharacters: Long,
        maximumBytes: Int,
        chunkCount: Int,
        hydrate: Boolean,
        readChunk: suspend (Int) -> String?
    ): JsonObject? = coroutineScope {
        if (chunkCount !in 1..64 || expectedCharacters !in 1..maximumBytes.toLong() || !expectedHash.matches(Regex("[a-f0-9]{64}"))) return@coroutineScope null
        val expected = manifest.filterKeys { it !in projectionFields }
        val projectedResult = projectedResult(manifest) ?: return@coroutineScope null
        val input = ClearingPipe()
        val output = PipedOutputStream(input)
        val parsed = async(Dispatchers.IO) {
            try {
                runInterruptible {
                    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    JsonReader(InputStreamReader(input, decoder)).use { reader ->
                        reader.strictness = Strictness.STRICT
                        reader.nestingLimit = 128
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) return@use null
                        val seen = mutableSetOf<String>()
                        val original = if (hydrate) linkedMapOf<String, JsonElement>() else null
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            // All root fields, even omitted result fields, have one owner.
                            if (key.length > 256 || seen.size >= 256 || !seen.add(key)) return@use null
                            if (key == "result") {
                                if (original != null) {
                                    original[key] = value(reader)
                                } else if (!matches(reader, projectedResult, subset = manifest["review_projection_complete"] != JsonPrimitive(true), omittedNull = true)) {
                                    return@use null
                                }
                            } else if (key in expected) {
                                if (!matches(reader, expected.getValue(key))) return@use null
                                original?.put(key, expected.getValue(key))
                            } else {
                                if (key !in projectionFields) return@use null
                                if (original == null) reader.skipValue() else original[key] = value(reader)
                            }
                        }
                        reader.endObject()
                        if (!seen.containsAll(expected.keys) || "result" !in seen || reader.peek() != JsonToken.END_DOCUMENT) null else original?.let(::JsonObject) ?: manifest
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                input.close()
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var characters = 0L
        var previous: Char? = null
        var valid = true
        try {
            for (index in 0 until chunkCount) {
                currentCoroutineContext().ensureActive()
                val text = readChunk(index)
                if (text == null || previous?.isHighSurrogate() == true && text.firstOrNull()?.isLowSurrogate() == true) {
                    valid = false
                    break
                }
                characters += text.length
                if (characters > expectedCharacters) {
                    valid = false
                    break
                }
                previous = text.lastOrNull()
                try {
                    runInterruptible(Dispatchers.IO) {
                        ReplayUtf8.forEachEncodedChunk(text) { encoded ->
                            try {
                                bytes += encoded.size
                                if (bytes > maximumBytes) throw IOException("Original receipt exceeds its byte bound")
                                digest.update(encoded)
                                output.write(encoded)
                            } finally {
                                encoded.fill(0)
                            }
                        }
                    }
                } catch (_: IOException) {
                    // A rejected header closes the reader early; never trust the unread tail.
                    valid = false
                    break
                }
            }
        } finally {
            output.close()
        }
        val original = parsed.await()
        original?.takeIf { valid && characters == expectedCharacters && digest.digest().joinToString("") { "%02x".format(it) } == expectedHash }
    }

    private fun value(reader: JsonReader): JsonElement = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            val fields = linkedMapOf<String, JsonElement>()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                check(key !in fields) { "Duplicate original field" }
                fields[key] = value(reader)
            }
            reader.endObject()
            JsonObject(fields)
        }
        JsonToken.BEGIN_ARRAY -> {
            val values = mutableListOf<JsonElement>()
            reader.beginArray()
            while (reader.hasNext()) values += value(reader)
            reader.endArray()
            JsonArray(values)
        }
        JsonToken.STRING -> JsonPrimitive(reader.nextString())
        JsonToken.NUMBER -> Json.parseToJsonElement(reader.nextString())
        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
        JsonToken.NULL -> {
            reader.nextNull()
            JsonNull
        }
        else -> error("Invalid original JSON value")
    }

    private fun projectedResult(manifest: JsonObject): JsonElement? {
        val result = manifest["result"] ?: return null
        if (result !is JsonObject || result["ci_row_projection"] != JsonPrimitive("EXACT_SCHEDULING_AND_OUTCOME_FIELDS")) return result
        if (result["source_result_sha256"] != manifest["result_sha256"] || result["original_source_required_for_omitted_fields"] != JsonPrimitive(true)) return null
        return JsonObject(result - setOf("ci_row_projection", "source_result_sha256", "original_source_required_for_omitted_fields"))
    }

    /** Compare exact bounded metadata without building a second JSON tree. */
    private fun matches(reader: JsonReader, expected: JsonElement, subset: Boolean = false, omittedNull: Boolean = false): Boolean {
        // Projection nulls are omitted-array placeholders, never proof of the source's value.
        if (subset && omittedNull && expected === JsonNull) {
            reader.skipValue()
            return true
        }
        return when (expected) {
            is JsonObject -> {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    false
                } else {
                    val seen = mutableSetOf<String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        if (key !in expected) {
                            if (!subset) return false
                            reader.skipValue()
                        } else if (!seen.add(key) || !matches(reader, expected.getValue(key), subset)) {
                            return false
                        }
                    }
                    reader.endObject()
                    if (subset) seen.containsAll(expected.keys) else seen == expected.keys
                }
            }
            is JsonArray -> {
                if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                    false
                } else {
                    var index = 0
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (index >= expected.size) {
                            if (!subset) return false
                            reader.skipValue()
                            index++
                        } else if (!matches(reader, expected[index++], subset, omittedNull = true)) {
                            return false
                        }
                    }
                    reader.endArray()
                    if (subset) index >= expected.size else index == expected.size
                }
            }
            is JsonPrimitive -> when {
                expected === JsonNull -> if (reader.peek() == JsonToken.NULL) {
                    reader.nextNull()
                    true
                } else {
                    false
                }
                expected.isString -> reader.peek() == JsonToken.STRING && reader.nextString() == expected.content
                expected.content == "true" || expected.content == "false" -> reader.peek() == JsonToken.BOOLEAN && reader.nextBoolean().toString() == expected.content
                else -> reader.peek() == JsonToken.NUMBER && Json.parseToJsonElement(reader.nextString()) == expected
            }
        }
    }

    private class ClearingPipe : PipedInputStream(8192) {
        override fun close() {
            super.close()
            buffer.fill(0)
        }
    }
}
