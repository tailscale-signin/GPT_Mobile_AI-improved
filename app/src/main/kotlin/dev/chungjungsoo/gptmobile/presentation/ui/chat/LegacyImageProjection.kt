package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.net.URLDecoder
import java.util.Base64

/**
 * Old answers sometimes contain Markdown links whose destination is a data URI with
 * literal spaces. The ordinary image tokenizer splits those and prints their bytes.
 * Keep source and attribution records untouched. Only an opaque slot reaches Markdown.
 */
internal object LegacyImageProjection {
    const val LANGUAGE = "nexus-static-image"
    const val PENDING = "Preparing image…"
    const val UNAVAILABLE = "Image preview unavailable."
    private const val PREFIX = "data:image/svg+xml"
    private const val MAX_URI = 32_768
    private const val MAX_IMAGE = 24_576
    private const val MAX_IMAGES = 4

    data class Image(val label: String, val xml: String?)
    data class Result(val text: String, val slots: Map<String, Image> = emptyMap())

    fun prepare(source: String, pending: Boolean, nonce: String): Result {
        val images = mutableMapOf<String, Image>()
        val text = replace(source) { start, uri, stop, end ->
            when {
                pending -> PENDING
                images.size >= MAX_IMAGES -> UNAVAILABLE
                else -> {
                    val key = nonce + images.size
                    val label = if (start < uri) source.substring(start + 2, uri - 2).trim().take(120) else ""
                    val xml = if (stop - uri > MAX_URI || start < uri && stop == end) null else decode(source.substring(uri, stop))
                    images[key] = Image(label.ifEmpty { "Illustration" }, xml)
                    "\n\n~~~$LANGUAGE\n$key\n~~~\n\n"
                }
            }
        }
        return Result(text, images)
    }

    /** Lightweight path for live plain text and parser recovery. Never decode a partial image. */
    fun readable(source: String, pending: Boolean): String = replace(source) { _, _, _, _ -> if (pending) PENDING else UNAVAILABLE }

    /** Never leave an oversized data URI's tail on another visible page. */
    fun limit(source: String): String {
        if (source.length <= MAX_URI) return source
        return replace(source) { start, _, _, end ->
            if (end - start > MAX_URI) UNAVAILABLE else null
        }
    }

    fun ranges(source: String): List<IntRange> = buildList {
        scan(source) { start, _, _, end -> add(start until end) }
    }

    private fun decode(uri: String): String? {
        val comma = uri.indexOf(',')
        if (comma !in PREFIX.length..64) return null
        val format = uri.substring(PREFIX.length, comma).lowercase()
        if (format.removeSuffix(";base64") !in listOf("", ";utf8", ";charset=utf-8")) return null
        val value = uri.substring(comma + 1)
        return try {
            val bytes = if (format.endsWith(";base64")) {
                Base64.getDecoder().decode(value)
            } else {
                // '+' in SVG text and numbers is literal, not a form-encoded space.
                URLDecoder.decode(value.replace("+", "%2B"), "UTF-8").toByteArray()
            }
            if (bytes.size !in 1..MAX_IMAGE) return null
            bytes.toString(Charsets.UTF_8).trim().takeIf { it.startsWith("<svg") && '\uFFFD' !in it }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun replace(text: String, replacement: (Int, Int, Int, Int) -> String?): String {
        var copied = 0
        val out = StringBuilder()
        scan(text) { start, uri, stop, end ->
            val value = replacement(start, uri, stop, end) ?: return@scan
            out.append(text, copied, start).append(value)
            copied = end
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }

    /** A single forward pass. Leave deliberate inline and fenced code examples alone. */
    private fun scan(text: String, visit: (Int, Int, Int, Int) -> Unit) {
        if (!text.contains(PREFIX, ignoreCase = true)) return
        var at = 0
        var fence = ""
        while (at < text.length) {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            var i = at
            while (i < end && text[i] == ' ') i++
            if (i < end && i - at < 4 && (text[i] == '`' || text[i] == '~')) {
                var last = i + 1
                while (last < end && text[last] == text[i]) last++
                if (fence.isEmpty() && last - i >= 3) {
                    fence = text.substring(i, last)
                } else if (fence.isNotEmpty() && last - i >= fence.length && text[i] == fence.first() && text.substring(last, end).isBlank()) {
                    fence = ""
                }
            }
            if (fence.isEmpty() && i - at < 4) {
                var ticks = 0
                var link = -1
                while (i < end) {
                    if (text[i] == '`') {
                        val first = i++
                        while (i < end && text[i] == '`') i++
                        if (ticks == 0 || i - first == ticks) ticks = if (ticks == 0) i - first else 0
                        continue
                    }
                    if (ticks == 0 && text.startsWith("![", i)) link = i
                    if (link >= 0 && text[i] == ']' && !text.startsWith("]($PREFIX", i, ignoreCase = true)) link = -1
                    if (ticks != 0 || !text.startsWith(PREFIX, i, ignoreCase = true)) {
                        i++
                        continue
                    }
                    val linked = link >= 0 && i >= link + 4 && text.startsWith("](", i - 2)
                    val start = if (linked) link else i
                    var depth = 0
                    var stop = i + PREFIX.length
                    val header = text.substring(stop, minOf(end, stop + 60))
                    val spacedXml = header.contains(",%3Csvg", true) || header.contains(",<svg", true)
                    while (stop < end) {
                        val ch = text[stop]
                        if (!linked && ch.isWhitespace() && !spacedXml) break
                        if (!linked && spacedXml && text.startsWith("</svg>", stop)) {
                            stop += 6
                            break
                        }
                        if (!linked && spacedXml && text.startsWith("%3C/svg%3E", stop, ignoreCase = true)) {
                            stop += 10
                            break
                        }
                        if (ch == '(') depth++
                        if (ch == ')') {
                            if (depth == 0) break
                            depth--
                        }
                        stop++
                    }
                    val after = if (linked && stop < end) stop + 1 else stop
                    visit(start, i, stop, after)
                    link = -1
                    i = after
                }
            }
            at = end + 1
        }
    }
}
