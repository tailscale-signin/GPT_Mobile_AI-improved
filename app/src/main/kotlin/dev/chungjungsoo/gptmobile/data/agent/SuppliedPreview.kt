package dev.chungjungsoo.gptmobile.data.agent

/**
 * "Render this HTML" asks the app to show markup that the person already supplied.
 *
 * A model cannot add anything to that request, but it can change the markup, invent behavior or spend many
 * calls on it. The app shows the supplied source itself, so the preview and the code are what the person wrote.
 */
internal object SuppliedPreview {
    private const val MAX_CHARACTERS = 100_000
    private const val OPENING = "Here is your "
    private val fence = Regex("""(?ms)^ {0,3}(`{3,}|~{3,})[ \t]*([\w+-]*)[ \t]*\r?\n(.*?)\r?\n {0,3}\1[ \t]*$""")
    private val markup = Regex("""(?is)<(?:!doctype\s+html|!--|[a-z][a-z0-9]*[\s>/]).*>""")
    private val opening = Regex("""(?is)^(?:\s*<!--.*?-->)*\s*<(!doctype\s+html|[a-z][a-z0-9]*)(?=[\s>/])""")
    private val htmlTags = setOf(
        "!doctype html", "html", "head", "body", "style", "script", "link", "meta", "title", "main", "section", "article", "header", "footer", "nav", "aside",
        "div", "span", "p", "a", "ul", "ol", "dl", "h1", "h2", "h3", "h4", "h5", "h6", "button", "form", "label", "input", "table", "img", "figure", "details", "canvas", "blockquote", "pre"
    )

    // The whole wording has to be about showing the source. "Render this and make it blue" is work for a model.
    private val request = Regex(
        """(?i)^(?:(?:please|hi|hey|hello|ok|okay|now)[, ]+)*(?:(?:can|could|would|will) you (?:please )?)?(?:render|preview|display|show|visuali[sz]e|open)(?: me)?""" +
            """(?: (?:a|the|this|that|my|following|above|below|attached|raw|static|exact|original|supplied|live|local|preview|rendering|of|for|as|is|as-is|in|here|chat|app|page|web|html5?|svg|code|markup|source|snippet|card|file|document|result|image|icon|button|menu|please|me|it|unchanged))*""" +
            """(?: please| thanks| thank you)?$"""
    )

    fun localAnswer(message: String): String? {
        if (message.length > MAX_CHARACTERS || '<' !in message) return null
        val fences = fence.findAll(message).toList()
        val (language, source, range) = when (fences.size) {
            0 -> markup.find(message)?.let { Triple("", it.value, it.range) } ?: return null
            1 -> fences.single().let { Triple(it.groupValues[2].lowercase(java.util.Locale.ROOT), it.groupValues[3], it.range) }
            else -> return null
        }
        if (language !in setOf("", "html", "htm", "html5", "svg", "xml", "text", "txt")) return null
        val words = message.removeRange(range).replace(Regex("""[\s:;,.!?"'()\[\]—–]+"""), " ").trim()
        if (!request.matches(words)) return null
        val tag = opening.find(source)?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)?.replace(Regex("\\s+"), " ") ?: return null
        val kind = when {
            tag == "svg" -> "svg"
            tag in htmlTags -> "html"
            else -> return null
        }
        if (!source.trimEnd().endsWith('>')) return null
        // A marker longer than every run in the source cannot be closed by the source itself.
        val marker = "`".repeat(maxOf(3, (Regex("`+").findAll(source).maxOfOrNull { it.value.length } ?: 0) + 1))
        return "$OPENING${kind.uppercase(java.util.Locale.ROOT)}, unchanged.\n\n$marker$kind\n$source\n$marker"
    }

    /** The person asked to see it, so this preview opens without another tap. Its scripts stay off. */
    fun isAnswer(text: String): Boolean = text.startsWith("${OPENING}HTML, unchanged.\n\n```") || text.startsWith("${OPENING}SVG, unchanged.\n\n```")
}
