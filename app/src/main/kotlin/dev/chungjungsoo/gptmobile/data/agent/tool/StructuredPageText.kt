package dev.chungjungsoo.gptmobile.data.agent.tool

import org.jsoup.Jsoup

/** Local parsing only. Preserve headings, row boundaries and separate forum replies within the captured response. */
internal object StructuredPageText {
    private val structure = Regex("""(?i)<(?:table|pre|ol|ul|article)\b|itemprop\s*=|role\s*=\s*["']article""")

    fun extract(html: String): String? {
        if (html.length > 256 * 1024 || !structure.containsMatchIn(html)) return null
        return try {
            val doc = Jsoup.parseBodyFragment(html)
            doc.select("script,style,noscript,template,svg,nav,footer,aside,form,[hidden],[aria-hidden=true]").remove()
            val root = doc.selectFirst("main, [role=main]") ?: doc.body()
            val replies = root.select("[itemprop=comment], [itemprop=answer], [role=article], article")
            val body = when {
                replies.size > 1 -> root
                else -> root.selectFirst("[itemprop=articleBody], article, [role=article]") ?: root
            }
            // A row stays in source order. Do not guess a header for spanning or missing cells.
            for (row in body.select("tr")) {
                val cells = row.children().filter { it.normalName() == "td" || it.normalName() == "th" }
                if (cells.isEmpty()) continue
                for (cell in cells.dropLast(1)) cell.appendText(" | ")
                row.appendText(" ; ")
            }
            for (item in body.select("li")) item.prependText(" • ")
            for (item in body.select("pre, [itemprop=comment], [itemprop=answer], [role=article], article")) {
                if (item !== body) item.before(" · ")
            }
            body.text().takeIf { it.isNotBlank() }
        } catch (_: IllegalArgumentException) {
            // The existing tag-strip fallback still owns unsupported markup.
            null
        }
    }
}
