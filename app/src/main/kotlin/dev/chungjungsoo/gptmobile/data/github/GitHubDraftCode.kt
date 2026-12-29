package dev.chungjungsoo.gptmobile.data.github

/**
 * Separates the code blocks of a draft from its prose.
 *
 * Replacing brackets keeps unverified prose from becoming a link or live markup. The same replacement turns
 * HTML, SVG and interface data into text that no preview can read, so finished code keeps every character.
 */
internal object GitHubDraftCode {
    /** [code] is the content of a block, and null for prose. [text] is what is shown. */
    data class Part(val text: String, val code: String? = null)

    private val open = Regex("""^ {0,3}(`{3,}|~{3,})[ \t]*([^`\s]*)[^`]*$""")

    // A block without a code language can hold a report, whose claims need the same care as prose.
    private val proseLanguages = setOf("", "text", "txt", "plain", "plaintext", "markdown", "md", "log", "logs", "output", "console")

    // Direction controls can make code read differently from what it does. Tabs belong to the code.
    private val hidden = Regex("""[\p{Cntrl}&&[^\n\t]]|[\u202A-\u202E\u2066-\u2069]""")

    fun parts(draft: String): List<Part> = buildList {
        val prose = StringBuilder()
        fun flush() {
            if (prose.isNotBlank()) add(Part(prose.toString().trim('\n')))
            prose.clear()
        }
        val lines = draft.lines()
        var index = 0
        while (index < lines.size) {
            val fence = open.matchEntire(lines[index])
            val language = fence?.groupValues?.get(2).orEmpty().lowercase(java.util.Locale.ROOT)
            if (fence == null || language in proseLanguages) {
                prose.append(lines[index++]).append('\n')
                continue
            }
            val marker = fence.groupValues[1]
            val close = Regex("^ {0,3}${Regex.escape(marker.take(1))}{${marker.length},}[ \\t]*$")
            var end = index + 1
            while (end < lines.size && !close.matches(lines[end])) end++
            val code = lines.subList(index + 1, end).joinToString("\n").replace(hidden, "")
            if (code.isNotBlank()) {
                flush()
                // An answer that stopped inside its code still gets a closing line, or the rest of the page becomes code.
                add(Part("$marker$language\n$code\n$marker", code))
            }
            index = end + 1
        }
        flush()
    }
}
