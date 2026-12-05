package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Immutable candidate filters. Every positive still goes through the exact source matcher. */
internal object GitHubLiteralCandidateIndex {
    const val VERSION = 1
    private const val MAX_FILTER_BYTES = 16 * 1024
    private const val MAX_SYMBOL_CHARACTERS = 64 * 1024
    private val digest = Regex("[a-f0-9]{64}")

    fun key(sha: String) = "source-literal:$VERSION:$sha"

    // JVM code-point case matching can combine surrogate pairs. Those queries,
    // short needles and fuzzy/pattern searches use the existing source matcher.
    fun supports(query: String, mode: String, options: GitHubSearchOptions): Boolean = !options.fuzzy &&
        (mode in setOf("definitions", "references") || mode in setOf("literal", "tests") && !options.pattern && query.length >= 3 && query.none(Char::isSurrogate))

    fun build(sha: String, text: String, lexical: JsonObject?, checkpoint: () -> Unit = {}): JsonObject {
        // Saturation increases false positives only. Memory and persisted size stay bounded.
        val bytes = ByteArray((text.length.coerceAtLeast(128) / 2).coerceIn(64, MAX_FILTER_BYTES))
        for (offset in 0 until (text.length - 2).coerceAtLeast(0)) {
            if (offset % 1024 == 0) checkpoint()
            val positions = positions(text, offset, bytes.size * 8)
            set(bytes, (positions ushr 32).toInt())
            set(bytes, positions.toInt())
        }
        checkpoint()
        return buildJsonObject {
            put("version", VERSION)
            put("blob_sha", sha)
            put("source_sha256", hash(text.toByteArray(Charsets.UTF_8)))
            put("folding", "KOTLIN_CHAR_IGNORE_CASE_V1")
            put("filter", Base64.getEncoder().encodeToString(bytes))
            put("filter_sha256", hash(bytes))
            for (mode in listOf("definitions", "references")) {
                val rows = (lexical?.get(mode) as? JsonArray).orEmpty()
                val names = rows.mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }.distinct()
                val bounded = names.sumOf { it.length.toLong() } <= MAX_SYMBOL_CHARACTERS
                val symbols = JsonArray(if (bounded) names.map(::JsonPrimitive) else emptyList())
                val complete = bounded && lexical?.get("${mode}_complete") == JsonPrimitive(true) && rows.all { (it as? JsonObject)?.get("name") is JsonPrimitive }
                put(mode, symbols)
                put("${mode}_complete", complete)
                put("${mode}_sha256", hash("$complete:$symbols".toByteArray(Charsets.UTF_8)))
            }
        }
    }

    /** null means unsupported, incomplete or corrupt: callers must inspect source. */
    fun mayMatch(index: JsonObject?, sha: String, query: String, mode: String, options: GitHubSearchOptions): Boolean? {
        if (!supports(query, mode, options) ||
            index == null ||
            (index["version"] as? JsonPrimitive)?.intOrNull != VERSION ||
            index["blob_sha"] != JsonPrimitive(sha) ||
            !(index["source_sha256"] as? JsonPrimitive)?.contentOrNull.orEmpty().matches(digest) ||
            index["folding"] != JsonPrimitive("KOTLIN_CHAR_IGNORE_CASE_V1")
        ) {
            return null
        }
        if (mode in setOf("definitions", "references")) {
            if (index["${mode}_complete"] != JsonPrimitive(true)) return null
            if (index["${mode}_sha256"] != JsonPrimitive(hash("true:${index[mode]}".toByteArray(Charsets.UTF_8)))) return null
            val names = (index[mode] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null } ?: return null
            return names.any { it.equals(query, ignoreCase = !options.caseSensitive) }
        }
        val encoded = (index["filter"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.length <= MAX_FILTER_BYTES * 2 } ?: return null
        val bytes = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()?.takeIf { it.size in 64..MAX_FILTER_BYTES } ?: return null
        if (index["filter_sha256"] != JsonPrimitive(hash(bytes))) return null
        for (offset in 0 until query.length - 2) {
            val positions = positions(query, offset, bytes.size * 8)
            if (!contains(bytes, (positions ushr 32).toInt()) || !contains(bytes, positions.toInt())) return false
        }
        return true
    }

    private fun set(bytes: ByteArray, bit: Int) {
        bytes[bit / 8] = (bytes[bit / 8].toInt() or (1 shl (bit % 8))).toByte()
    }

    private fun contains(bytes: ByteArray, bit: Int) = bytes[bit / 8].toInt() and (1 shl (bit % 8)) != 0

    private fun positions(text: String, offset: Int, bits: Int): Long {
        // This is the same per-Char fold as Kotlin's ignoreCase equality. Unlike
        // whole-string lowercase it does not expand or combine Unicode characters.
        var value = 0x811c9dc5.toInt()
        repeat(3) { value = (value xor text[offset + it].uppercaseChar().lowercaseChar().code) * 16777619 }
        val other = Integer.rotateLeft(value, 13) xor 0x9e3779b9.toInt()
        // Pack two offsets without allocating an array for every source character.
        return (((value and Int.MAX_VALUE) % bits).toLong() shl 32) or ((other and Int.MAX_VALUE) % bits).toLong()
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
