package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.ResearchReferences
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort

/** One line of report Markdown, split into its layout and its words. */
internal sealed interface ReportLine {
    data class Prose(val text: String) : ReportLine
    data class Quote(val text: String) : ReportLine
    data class Item(val marker: String, val text: String, val depth: Int) : ReportLine
}

private val quoteLine = Regex("^\\s{0,3}>\\s?(.*)$")
private val bulletLine = Regex("^(\\s*)[-*+]\\s+(.+)$")
private val numberedLine = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.+)$")

internal fun reportLine(raw: String): ReportLine {
    quoteLine.matchEntire(raw)?.let { return ReportLine.Quote(it.groupValues[1].trim()) }
    bulletLine.matchEntire(raw)?.let { return ReportLine.Item("•", it.groupValues[2], (it.groupValues[1].length / 2).coerceAtMost(3)) }
    numberedLine.matchEntire(raw)?.let { return ReportLine.Item("${it.groupValues[2]}.", it.groupValues[3], (it.groupValues[1].length / 2).coerceAtMost(3)) }
    return ReportLine.Prose(raw.trim())
}

private val inline = Regex(
    """\[(S[0-9a-f]+)]|\[([^\[\]]+)]\((https?://[^\s()]+(?:\([^\s()]*\)[^\s()]*)*)\)|\*\*(\S(?:[^*]*\S)?)\*\*|(?<![\w*])\*(\S(?:[^*]*\S)?)\*(?![\w*])|`([^`]+)`"""
)

/** Citations open their saved source. Unknown citations stay visible as unresolved. */
internal fun reportInline(text: String, references: ResearchReferences, citation: TextLinkStyles, link: TextLinkStyles, onSource: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    fun AnnotatedString.Builder.write(value: String, nested: Boolean) {
        var start = 0
        for (match in inline.findAll(value)) {
            val before = value.substring(start, match.range.first)
            // A citation stays on the line of the words it belongs to.
            append(if (match.groupValues[1].isEmpty()) before else before.trimEnd(' '))
            start = match.range.last + 1
            val (id, label, url, strong, emphasis, code) = match.destructured
            when {
                id.isNotEmpty() -> {
                    val number = references[id]
                    if (length > 0 && before.endsWith(' ')) append('\u00A0')
                    if (number == null) append("[Unresolved]") else withLink(LinkAnnotation.Clickable(id, citation) { onSource(id) }) { append("\u00A0$number\u00A0") }
                }
                url.isNotEmpty() -> withLink(LinkAnnotation.Url(url, link)) { append(label) }
                strong.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { if (nested) append(strong) else write(strong, true) }
                emphasis.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { if (nested) append(emphasis) else write(emphasis, true) }
                else -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
            }
        }
        append(value.substring(start))
    }
    write(text, false)
}

@Composable
internal fun ReportText(block: ReportBlock.Paragraph, references: ResearchReferences, onSource: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val reading = LocalReadingComfort.current
    val body = MaterialTheme.typography.bodyLarge.copy(
        fontSize = reading.size.bodySp.sp,
        lineHeight = (reading.size.lineSp + reading.lineHeightAdjustment.coerceIn(-2, 8)).sp
    )
    val citation = TextLinkStyles(SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer, fontWeight = FontWeight.Bold, fontSize = 0.78.em))
    val link = TextLinkStyles(SpanStyle(color = colors.primary))

    @Composable
    fun words(text: String, style: TextStyle, modifier: Modifier = Modifier) {
        val content = remember(text, references, colors) { reportInline(text, references, citation, link, onSource) }
        Text(content, modifier, style = style)
    }
    when {
        block.heading -> {
            val section = block.level in 1..2
            words(
                block.value,
                (if (section) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium).copy(fontWeight = FontWeight.SemiBold),
                Modifier.padding(top = if (section) 18.dp else 6.dp).semantics { heading() }
            )
        }
        block.literal -> Text(block.value, Modifier.horizontalScroll(rememberScrollState()), style = body.copy(fontFamily = FontFamily.Monospace), softWrap = false)
        else -> when (val line = reportLine(block.value)) {
            is ReportLine.Prose -> words(line.text, body)
            is ReportLine.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(colors.primary.copy(alpha = 0.7f), CircleShape))
                words(line.text, body.copy(color = colors.onSurfaceVariant), Modifier.weight(1f).padding(vertical = 2.dp))
            }
            is ReportLine.Item -> Row(Modifier.fillMaxWidth().padding(start = (line.depth * 16).dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(line.marker, Modifier.widthIn(min = 14.dp), style = body.copy(color = colors.primary, fontWeight = FontWeight.SemiBold))
                words(line.text, body, Modifier.weight(1f))
            }
        }
    }
}
