package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import java.util.BitSet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * CI source is not an application diagnostic message. The GitHub sign-in that this
 * app used for the read is always removed. A private conversation also scans bounded
 * overlapping windows for credential-shaped text. Characters are masked in place, so
 * newlines and UTF-16 source coordinates survive; GitHub command markers and unrelated
 * build output are data.
 */
internal object GitHubCiLogSanitizer {
    const val WINDOW_CHARACTERS = 4096
    private const val PREFIX_LOOKAHEAD = 512
    private val assignment = Regex("""(?<![A-Za-z0-9_.-])["']?([A-Za-z_][A-Za-z0-9_.-]{0,95})["']?[ \t]{0,16}[:=][ \t]{0,16}""")
    private val sensitiveKey = Regex("(?i)password|passwd|secret|token|authorization|cookie|api.?key|credential|signature|^sig$|access.?key")
    private val query = Regex("""[?&][A-Za-z0-9_.%+-]{1,96}=""")
    private val url = Regex("https?://", RegexOption.IGNORE_CASE)
    private val tokenPrefix = Regex("""\b(?:gh[pousr]_|github_pat_|glpat-|xox[baprs]-|sk-(?:proj-|ant-)?|AIza|AKIA|ASIA|eyJ)""")
    private val privateKey = Regex("""-----BEGIN (?:[A-Z0-9]{1,24} )?PRIVATE KEY-----""")

    data class Redaction(val startCharacter: Int, val endCharacter: Int)

    class View internal constructor(val source: GitHubCiLogReader.Log, val text: String, val redactions: List<Redaction>) {
        val lines: List<String> by lazy { text.split('\n') }
        val lineStarts: List<Int> by lazy {
            buildList {
                add(0)
                text.forEachIndexed { index, character -> if (character == '\n') add(index + 1) }
            }
        }

        fun excerpt(line: Int, offset: Int, text: String): JsonObject = buildJsonObject {
            val start = lineStarts[line - 1] + offset
            put("line", line)
            put("start_line", line)
            put("end_line", line)
            put("start_offset", offset)
            put("source_start_character", start)
            put("source_end_character", start + text.length)
            put("text", text)
        }

        /** Coverage belongs to this projection, not to all future pages or a provider delivery. */
        fun coverage(excerpts: List<JsonObject>, completeDelivery: Boolean): JsonObject = buildJsonObject {
            put("source_sha256", source.sourceSha256)
            put("source_bytes_captured", source.bytes)
            put("source_characters", source.text.length)
            put("sanitized_source_bytes", text.encodeToByteArray().size)
            put("transport_complete", source.transportComplete)
            put("source_capture_complete", source.complete)
            put("redaction_complete", true)
            put("sanitizer_policy", "CI_CREDENTIAL_MASK_V1")
            put("coordinate_unit", "UTF16_SOURCE_CHARACTERS")
            put("redacted_character_count", redactions.sumOf { range -> (range.startCharacter until range.endCharacter).count { source.text[it] != '\n' && source.text[it] != '\r' } })
            put("redacted_range_count", redactions.size)
            put("redaction_mapping_complete", redactions.size <= 128)
            put(
                "redacted_ranges",
                JsonArray(
                    redactions.take(128).map { range ->
                        buildJsonObject {
                            put("start_character", range.startCharacter)
                            put("end_character", range.endCharacter)
                            put("reason", "CREDENTIAL")
                        }
                    }
                )
            )
            put(
                "omitted_ranges",
                JsonArray(
                    if (source.complete) {
                        emptyList()
                    } else {
                        listOf(
                            buildJsonObject {
                                put("start_byte", source.bytes)
                                source.sourceBytes?.let { put("end_byte", it) }
                                put("reason", "SOURCE_CAPTURE_LIMIT")
                            }
                        )
                    }
                )
            )
            put("delivered_excerpt_bytes", excerpts.sumOf { (it.getValue("text") as JsonPrimitive).content.encodeToByteArray().size })
            put("model_delivery_complete", source.complete && completeDelivery)
            put("coverage_scope", "THIS_TOOL_RESULT")
            put("provider_delivery_confirmed", false)
        }
    }

    fun sanitize(source: GitHubCiLogReader.Log, knownSecrets: Collection<String> = emptyList()): View {
        val text = source.text
        require(text.length <= GitHubCiLogReader.MAX_LOG_BYTES) { "CI source must be captured within the ingestion limit." }
        val hidden = BitSet(text.length)
        fun mask(start: Int, end: Int) {
            if (start < end) hidden.set(start.coerceAtLeast(0), end.coerceAtMost(text.length))
        }
        fun valueEnd(start: Int, header: Boolean = false, queryValue: Boolean = false): Int {
            if (start >= text.length) return start
            val quote = text[start].takeIf { it == '"' || it == '\'' }
            var at = start + if (quote != null) 1 else 0
            var escaped = false
            while (at < text.length) {
                val character = text[at]
                if (character == '\n' || character == '\r') break
                if (quote != null) {
                    if (!escaped && character == quote) return at + 1
                    escaped = !escaped && character == '\\'
                } else if (if (header) false else character.isWhitespace() || character in "\"'<>}]" || queryValue && character in "&#" || !queryValue && character in ",;&") {
                    break
                }
                at++
            }
            return at
        }
        // Exact active credentials can be arbitrarily positioned across scan windows.
        // indexOf is linear and does not construct an unbounded regular expression.
        for (secret in knownSecrets.filter(String::isNotEmpty).distinct()) {
            var at = text.indexOf(secret)
            while (at >= 0) {
                mask(at, at + secret.length)
                at = text.indexOf(secret, at + secret.length)
            }
        }
        // Any other credential-shaped text stays readable unless this conversation is private.
        val windows = if (PrivacyModeStore.active()) text.indices step WINDOW_CHARACTERS else IntRange.EMPTY
        for (start in windows) {
            val stop = minOf(text.length, start + WINDOW_CHARACTERS)
            val window = text.substring(start, minOf(text.length, stop + PREFIX_LOOKAHEAD))
            for (match in assignment.findAll(window)) {
                if (match.range.first >= stop - start || !sensitiveKey.containsMatchIn(match.groupValues[1])) continue
                val value = start + match.range.last + 1
                val header = match.groupValues[1].lowercase() in setOf("authorization", "cookie", "set-cookie") && text.getOrNull(value) !in setOf('"', '\'')
                mask(value, valueEnd(value, header))
            }
            for (match in query.findAll(window)) {
                if (match.range.first >= stop - start) continue
                val value = start + match.range.last + 1
                mask(value, valueEnd(value, queryValue = true))
            }
            for (match in url.findAll(window)) {
                if (match.range.first >= stop - start) continue
                val value = start + match.range.last + 1
                var at = value
                while (at < text.length && !text[at].isWhitespace() && text[at] !in "/\"'<>?#") {
                    if (text[at] == '@') {
                        mask(value, at)
                        break
                    }
                    at++
                }
            }
            for (match in tokenPrefix.findAll(window)) {
                if (match.range.first >= stop - start) continue
                val value = start + match.range.first
                var at = start + match.range.last + 1
                while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "_-./+=")) at++
                if (at - value >= 12 && (match.value != "eyJ" || text.substring(value, at).count { it == '.' } == 2)) mask(value, at)
            }
            for (match in privateKey.findAll(window)) {
                if (match.range.first >= stop - start) continue
                val value = start + match.range.first
                val closing = match.value.replace("BEGIN", "END")
                val end = text.indexOf(closing, value + match.value.length)
                mask(value, if (end < 0) text.length else end + closing.length)
            }
        }
        val chars = text.toCharArray()
        val ranges = mutableListOf<Redaction>()
        var at = hidden.nextSetBit(0)
        while (at >= 0) {
            val end = hidden.nextClearBit(at).coerceAtMost(chars.size)
            ranges += Redaction(at, end)
            for (index in at until end) if (chars[index] != '\n' && chars[index] != '\r') chars[index] = '*'
            at = hidden.nextSetBit(end)
        }
        return View(source, chars.concatToString(), ranges)
    }
}
