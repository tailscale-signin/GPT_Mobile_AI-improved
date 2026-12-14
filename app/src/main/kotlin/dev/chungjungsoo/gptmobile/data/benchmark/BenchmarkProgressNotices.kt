package dev.chungjungsoo.gptmobile.data.benchmark

/** Ephemeral status only. Notices never become answer text, timing samples or execution proof. */
internal class BenchmarkProgressNotices(
    private val now: () -> Long,
    private val publish: (String) -> Unit
) {
    private var lastText: String? = null
    private var lastAt: Long? = null
    private var published = 0

    fun accept(message: String) {
        if (published >= 64) return
        val text = message.take(4096)
            .filterNot { it.isISOControl() && !it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }
            .replace(WHITESPACE, " ").trim().take(160)
        if (text.isBlank() || text == lastText) return
        val time = now()
        if (time < 0 || lastAt?.let { time < it || time - it < 500 } == true) return
        lastText = text
        lastAt = time
        published++
        publish(text)
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
