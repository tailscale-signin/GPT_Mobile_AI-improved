package dev.chungjungsoo.gptmobile.data.agent.tool

/**
 * Removes page furniture that survives text extraction: share bars, photo licensing links,
 * archive photo captions and reader headers. Article sentences are never rewritten.
 */
internal object PageClutter {
    private const val SHARE = """(?:Share|Facebook|Twitter|Copy Link copied|Copy Link|Link copied|Copy|Print|E-?mail|LinkedIn|Bluesky|Flipboard|Pinterest|Reddit|WhatsApp|Telegram|Threads|Messenger|SMS|Tumblr|X)"""

    /** Four or more share labels in a row are a toolbar. Fewer can be ordinary words. */
    private val shareBar = Regex("""(?<![\p{L}\p{N}])(?:$SHARE(?![\p{L}\p{N}])[\s\uFFFC|·•,]*){4,}""")
    private val prompts = Regex("""(?:Add [\p{L}\p{N}.&’' ]{2,40} on Google|Add [\p{L}\p{N}.&’' ]{2,40} as your preferred source to see more of our stories on Google\.?|License this photo|Leer en español)""")

    // Only stock images are dropped. A caption from the reported event can hold its date or place.
    private val archiveCaption = Regex("""(?:\uFFFC|\b\d{1,2} of \d{1,2} \|)[^\uFFFC]{1,400}?\((?:Photo by |Foto )?[^()\uFFFC]{1,80}, (?:File|archivo)\)""")
    private val slideMarker = Regex("""\b\d{1,2} of \d{1,2} \|\s*|\bRead More\b""")
    private val embed = Regex("""</?iframe\b[^>]{0,600}>""")
    private val readerHeader = Regex("""(?m)\A(?:Title: .*|URL Source: .*|Published Time: .*|Markdown Content:|Warning: .*|\s)+$""")
    private val markdownImage = Regex("""!\[[^\]\n]{0,400}]\([^)\s]{1,2000}\)""")
    private val markdownLink = Regex("""\[([^\]\n]{1,300})]\(https?://[^)\s]{1,2000}\)""")

    private val spaces = Regex("""[ \t\u00A0]{2,}""")

    fun strip(text: String): String {
        if (text.isBlank()) return text
        val cleaned = text
            .replace(readerHeader, "")
            .replace(markdownImage, " ")
            .replace(markdownLink) { it.groupValues[1] }
            .replace(archiveCaption, " ")
            .replace(slideMarker, " ")
            .replace(embed, " ")
            .replace(prompts, " ")
            .replace(shareBar, " ")
            .replace('\uFFFC', ' ')
        // Untouched text keeps its exact spacing. A page made only of furniture stays as it was,
        // so its emptiness is judged by the reader.
        if (cleaned == text) return text
        return cleaned.replace(spaces, " ").trim().ifBlank { text }
    }
}
