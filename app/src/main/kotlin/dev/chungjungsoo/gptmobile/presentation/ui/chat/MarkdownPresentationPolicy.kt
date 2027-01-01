package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.util.Locale
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

/** Presentation decisions never rewrite saved Markdown, citation targets or source offsets. */
internal object MarkdownPresentationPolicy {
    private val headings = setOf(
        MarkdownElementTypes.ATX_1,
        MarkdownElementTypes.ATX_2,
        MarkdownElementTypes.ATX_3,
        MarkdownElementTypes.ATX_4,
        MarkdownElementTypes.ATX_5,
        MarkdownElementTypes.ATX_6,
        MarkdownElementTypes.SETEXT_1,
        MarkdownElementTypes.SETEXT_2
    )
    private val atxHeading = Regex(""" {0,3}#{1,6}(?:[ \t]+.*)?""")
    private val link = Regex("""\[([^\]\n]*)]\([^)\n]*\)""")
    private val quantity = Regex("""[~≈<>≤≥]?\s*[+−-]?[\p{Sc}]?\s*\p{Nd}+(?:[.,\u202F ]\p{Nd}+)*(?:\s*[-–]\s*\p{Nd}+(?:[.,]\p{Nd}+)?)?\s*(?:[%‰×°]|°?[\p{L}]{1,5}(?:/[\p{L}]{1,3})?)?""")
    private val missingNumber = setOf("", "-", "–", "—", "N/A", "n/a")
    private val factLabels = setOf(
        "fact", "facts", "key fact", "key", "field", "detail", "finding", "property", "question", "attribute", "aspect", "topic",
        "fait", "élément", "hecho", "pregunta", "fato", "pergunta", "fakt", "frage", "項目", "项目", "事实", "事実"
    )
    private val detailLabels = setOf(
        "detail", "details", "value", "answer", "description", "finding", "findings", "information", "explanation", "summary",
        "détails", "précisions", "réponse", "detalles", "respuesta", "detalhes", "resposta", "antwort", "詳細", "详情", "内容"
    )
    private val timelineLabels = setOf(
        "date", "time", "year", "when", "period", "date/time", "date & time", "date and time", "fecha", "data", "datum", "日期", "日付", "时间"
    )
    private val eventLabels = setOf(
        "event", "events", "key event", "milestone", "activity", "update", "development", "what happened", "description",
        "événement", "evento", "acontecimiento", "acontecimento", "ereignis", "事件", "出来事"
    )
    private val sourceLabels = setOf("source", "sources", "evidence", "notes", "reference", "references", "citation", "citations", "fuente", "fonte", "quelle", "来源", "出典")
    private val slashSpacing = Regex("""[ \t]*/[ \t]*""")
    private val comparisonLabels = setOf("model", "models", "option", "options", "product", "products", "candidate", "provider", "engine", "plan", "service", "alternative", "configuration")

    private fun header(text: String) = text.take(120).trim(' ', '\t', '*', '_', '`', ':').lowercase(Locale.ROOT).replace(slashSpacing, "/")

    fun timelineHeader(text: String) = header(text) in timelineLabels

    data class Column(val weight: Float, val numeric: Boolean)

    /** Share one bounded width estimate across the header and all pages. Long URLs add no display width. */
    fun comparisonColumns(rows: List<List<String>>, allRowWidths: List<Int>): List<Column> {
        val count = rows.firstOrNull()?.size ?: return emptyList()
        if (count !in 2..6 || rows.size < 2 || allRowWidths.size < rows.size || allRowWidths.any { it != count }) return emptyList()
        val sample = rows.take(13)
        if (sample.any { it.size != count }) return emptyList()
        // With more columns leave more room for a short value, including its padding.
        val limit = when (count) {
            2 -> 20
            3 -> 16
            else -> 12
        }
        return List(count) { index ->
            val visible = sample.map { link.replace(it[index].take(2048), "$1").trim(' ', '\t', '*', '_', '`') }
            val values = visible.drop(1).filterNot { it in missingNumber }
            val numeric = values.isNotEmpty() && values.all { it.length <= 48 && quantity.matches(it) }
            val longest = visible.maxOf { it.length }.coerceIn(8, limit)
            Column(longest / 8f, numeric)
        }
    }

    fun stackFacts(
        rows: List<List<String>>,
        widthDp: Float,
        fontScale: Float,
        editorial: Boolean,
        allRowWidths: List<Int> = rows.map { it.size }
    ): Boolean {
        if (rows.size < 2 || rows.first().size !in 2..3 || rows.any { it.size != rows.first().size }) return false
        // Text inspection is sampled, but no later row may lose a column in the stacked route.
        if (allRowWidths.size < rows.size || allRowWidths.any { it != rows.first().size }) return false
        if (!widthDp.isFinite() || widthDp <= 0f || !fontScale.isFinite() || fontScale <= 0f) return false
        val narrow = widthDp / fontScale < 600f
        val headers = rows.first().map(::header)
        if (headers[0] in comparisonLabels) return false
        val facts = headers[0] in factLabels && headers[1] in detailLabels
        val timeline = timelineHeader(headers[0]) && headers[1] in eventLabels
        if (headers.size == 3) {
            // Allow a source column for facts or events. Comparisons keep their columns.
            return narrow && (facts || timeline) && headers[2] in sourceLabels
        }
        if (facts || timeline) return narrow || editorial
        if (!narrow) return false
        // Non-English and unconventionally named two-column fact tables still benefit.
        // Bound inspection to the first visible page and exclude URLs from prose length.
        return rows.drop(1).take(12).any { cells ->
            val label = cells[0].trim()
            val detail = link.replace(cells[1].take(4096), "$1").trim()
            // Dense scripts can fill a phone column with very few spaces.
            val narrative = detail.length >= 100 && detail.count { it.isWhitespace() } >= 11
            val dense = detail.length >= 48 && detail.count { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' || it in '\uac00'..'\ud7af' } >= 36
            label.length in 1..64 && (narrative || dense)
        }
    }

    /** Avoid a raw Markdown flash while the first heading-only live segment is being parsed. */
    fun headingOnly(content: String): Boolean = content.length in 1..2048 &&
        content.lineSequence().filter { it.isNotBlank() }.let { lines ->
            var found = false
            lines.all { line -> atxHeading.matches(line).also { if (it) found = true } } && found
        }

    /** Keep trailing headings with their incoming body, without touching fenced code or nested blocks. */
    fun visibleRoot(root: ASTNode, streaming: Boolean): ASTNode {
        if (!streaming || root.type != MarkdownElementTypes.MARKDOWN_FILE) return root
        var firstHeading = -1
        for (index in root.children.indices.reversed()) {
            val type = root.children[index].type
            when {
                type in headings -> firstHeading = index
                type == MarkdownTokenTypes.EOL || type == MarkdownTokenTypes.WHITE_SPACE || type == MarkdownElementTypes.LINK_DEFINITION -> Unit
                else -> break
            }
        }
        if (firstHeading < 0) return root
        val visible = root.children.take(firstHeading).dropLastWhile {
            it.type == MarkdownTokenTypes.EOL || it.type == MarkdownTokenTypes.WHITE_SPACE
        }
        return object : ASTNode by root {
            override val children: List<ASTNode> = visible
        }
    }
}
