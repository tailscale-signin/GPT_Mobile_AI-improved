package dev.chungjungsoo.gptmobile.data.model

/** Work in original Markdown offsets. Never recognise an example nested inside another code block. */
internal object UiDemoProjection {
    const val LANGUAGE = "nexus-ui"
    const val PENDING = "Preparing preview…"
    const val UNAVAILABLE = "Interactive preview unavailable."

    internal data class Fence(val start: Int, val body: Int, val close: Int, val end: Int) {
        fun decode(text: String): UiDemoSpec? {
            if (close - body !in 2..UiDemoSpec.MAX_BYTES + 2) return null
            return UiDemoSpec.parse(text.substring(body, close).removeSuffix("\n").removeSuffix("\r"), allowPlaceholders = true)
        }
    }

    fun find(text: String): UiDemoSpec? = single(text)?.decode(text)

    fun range(text: String): IntRange? = single(text)?.let { it.start until it.end }

    fun single(text: String): Fence? = singleFence(text, LANGUAGE)

    fun singleFence(text: String, language: String): Fence? {
        var result: Fence? = null
        var duplicate = false
        scanFence(text, language) {
            if (result != null) duplicate = true
            result = it
        }
        return if (duplicate) null else result
    }

    fun readable(text: String, pending: Boolean = false): String {
        if (!text.contains(LANGUAGE, ignoreCase = true)) return text
        val out = StringBuilder()
        var offset = 0
        scan(text) { fence ->
            out.append(text, offset, fence.start)
            if (pending) {
                out.append(PENDING)
            } else {
                val spec = fence.decode(text)
                if (spec == null) {
                    out.append(UNAVAILABLE)
                } else {
                    out.append(spec.title).append(" — ").append(spec.summary)
                }
            }
            offset = fence.end
        }
        return if (offset == 0) text else out.append(text, offset, text.length).toString()
    }

    fun scan(text: String, visit: (Fence) -> Unit) = scanFence(text, LANGUAGE, visit)

    private fun scanFence(text: String, language: String, visit: (Fence) -> Unit) {
        if (!text.contains(language, ignoreCase = true)) return
        var at = 0
        var marker = ""
        var start = -1
        var body = 0
        while (at < text.length) {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            val next = if (end < text.length) end + 1 else end
            var p = at
            while (p < end && p - at < 4 && text[p] == ' ') p++
            if (p - at <= 3 && p + 3 <= end && (text[p] == '~' || text[p] == '`')) {
                var last = p + 1
                while (last < end && text[last] == text[p]) last++
                if (marker.isEmpty() && last - p >= 3) {
                    marker = text.substring(p, last)
                    val demo = end - last <= 64 && text.substring(last, end).trim().equals(language, true)
                    start = if (demo) at else -1
                    body = next
                } else if (marker.isNotEmpty() && text[p] == marker.first() && last - p >= marker.length && text.substring(last, end).isBlank()) {
                    if (start >= 0) visit(Fence(start, body, at, end))
                    marker = ""
                    start = -1
                }
            }
            at = next
        }
        if (start >= 0) visit(Fence(start, body, -1, text.length))
    }
}
