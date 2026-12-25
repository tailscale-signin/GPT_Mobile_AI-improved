package dev.chungjungsoo.gptmobile.data.workspace

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Owned by one authorized export invocation with one frozen content policy. Only
 * encoded, content-redacted output survives a read; plaintext vault buffers never
 * enter this cache. A hit still requires current row authority and ciphertext
 * revisions before and after lookup. It cannot be reused by a resumed export.
 */
internal class WorkspaceDiagnosticReuse(
    private val redact: (JsonElement) -> JsonElement,
    private val maximumWeightBytes: Int = 512 * 1024
) {
    private val entries = linkedMapOf<String, String>()
    private var retainedWeight = 0L

    data class Hit(val payload: WorkspaceDiagnosticPayload, val omissions: List<String>)

    fun get(key: String): Hit? {
        val encoded = entries[key] ?: return null
        val saved = Json.parseToJsonElement(encoded) as JsonObject
        val index = saved["criteria"] as? JsonObject
        val criteria = index?.let {
            WorkspaceDiagnosticCriteria(
                requireNotNull(it.text("source_sha256")),
                it.text("criteria_sha256"),
                (it["criterion_count"] as? JsonPrimitive)?.intOrNull,
                (saved["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(),
                it.text("reason"),
                (saved["references"] as? JsonObject)?.let { references ->
                    WorkspaceDiagnosticReferences(
                        (references["criteria"] as JsonArray).filterIsInstance<JsonObject>(),
                        (references["continuations"] as JsonArray).filterIsInstance<JsonObject>(),
                        references["source_complete"] == JsonPrimitive(true)
                    )
                }
            )
        }
        return Hit(
            WorkspaceDiagnosticPayload(true, saved.getValue("payload"), decodedBytes = requireNotNull((saved["decoded_bytes"] as? JsonPrimitive)?.intOrNull), criteria = criteria),
            (saved["omissions"] as JsonArray).map { (it as JsonPrimitive).content }
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun retain(key: String, result: WorkspaceDiagnosticPayload, omissions: List<String>) {
        val payload = result.payload ?: return
        if (result.omissionReason != null) return
        // Retain the payload context used by the archive's content policy.
        val safe = (redact(JsonObject(mapOf("payload" to payload))) as JsonObject).getValue("payload")
        val envelope = buildJsonObject {
            put("payload", safe)
            put("decoded_bytes", result.decodedBytes)
            put("omissions", JsonArray(omissions.map(::JsonPrimitive)))
            result.criteria?.let {
                put("criteria", it.summary())
                // Validated index rows contain only fixed labels, booleans,
                // counts and digests; never source excerpts or task text.
                put("rows", JsonArray(it.rows))
                it.references?.let { references ->
                    put(
                        "references",
                        buildJsonObject {
                            put("criteria", JsonArray(references.criteria))
                            put("continuations", JsonArray(references.continuations))
                            put("source_complete", references.sourceComplete)
                        }
                    )
                }
            }
        }
        // Bound the serialized candidate before constructing a String. A large
        // uncached record must not allocate a second full plaintext-sized copy.
        val output = object : ByteArrayOutputStream(minOf(maximumWeightBytes.coerceAtLeast(0), 8192)) {
            fun clear() {
                buf.fill(0)
            }
        }
        val encoded = try {
            val bounded = object : OutputStream() {
                override fun write(value: Int) {
                    if (output.size() >= maximumWeightBytes / 2 - 1024) throw ReuseLimit()
                    output.write(value)
                }
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    if (length > maximumWeightBytes / 2 - 1024 - output.size()) throw ReuseLimit()
                    output.write(bytes, offset, length)
                }
            }
            Json.encodeToStream(JsonObject.serializer(), envelope, bounded)
            output.toString(Charsets.UTF_8.name())
        } catch (_: ReuseLimit) {
            return
        } finally {
            output.clear()
        }
        val weight = weight(encoded)
        if (weight > maximumWeightBytes) return
        entries.remove(key)?.let { retainedWeight -= weight(it) }
        while (entries.isNotEmpty() && (entries.size >= 16 || retainedWeight + weight > maximumWeightBytes)) {
            retainedWeight -= weight(requireNotNull(entries.remove(entries.keys.first())))
        }
        entries[key] = encoded
        retainedWeight += weight
    }

    fun clear() {
        entries.clear()
        retainedWeight = 0
    }

    internal val retainedBytes: Long get() = retainedWeight

    private fun weight(encoded: String) = encoded.length * 2L + 1024
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private class ReuseLimit : IOException()
}
