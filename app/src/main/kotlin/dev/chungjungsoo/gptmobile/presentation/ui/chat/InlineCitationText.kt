package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.R
import java.net.URI
import java.util.Locale

internal val LocalInlineCitationsEnabled = compositionLocalOf { false }

internal val LocalCitationProgress = compositionLocalOf<State<Float>> { mutableStateOf(0f) }
internal val LocalCitationVisible = compositionLocalOf { false }

private const val INLINE_CITATIONS = "response-citations"
private const val MAX_CITATION_LOGOS = 3
private const val CITATION_SIZE_DP = 28
private const val CITATION_STEP_DP = 19

internal data class InlineCitationRun(val start: Int, val end: Int, val sources: List<ChatSource>)

private data class CitationArtwork(val res: Int, val background: Color)

private fun citationArtwork(host: String): CitationArtwork? = when (host) {
    "wwe.com" -> CitationArtwork(R.drawable.inline_citation_wwe, Color.Black)
    "apnews.com" -> CitationArtwork(R.drawable.inline_citation_ap, Color.White)
    "wusf.org", "wusf.usf.edu" -> CitationArtwork(R.drawable.inline_citation_wusf, Color(0xFF313E49))
    "reddit.com" -> CitationArtwork(R.drawable.inline_citation_reddit, Color(0xFFFF4500))
    else -> null
}

internal data class InlineCitationBadges(val publishers: List<ChatSource>, val overflow: Int) {
    val count: Int get() = publishers.size + if (overflow > 0) 1 else 0
}

internal fun inlineCitationBadges(sources: List<ChatSource>): InlineCitationBadges {
    val publishers = sources.distinctBy { source ->
        citationArtwork(source.host)?.res ?: chatSourceBrand(source.host)?.icon ?: source.host
    }
    return InlineCitationBadges(publishers.take(MAX_CITATION_LOGOS), (publishers.size - MAX_CITATION_LOGOS).coerceAtLeast(0))
}

/** Ordinary contextual links and paragraphs containing other inline elements keep their original renderer. */
internal fun trailingInlineCitations(text: AnnotatedString): InlineCitationRun? {
    if (text.getStringAnnotations(0, text.length).any { it.tag == "androidx.compose.foundation.text.inlineContent" }) return null
    var end = text.length
    while (end > 0 && (text[end - 1].isWhitespace() || text[end - 1] in ".,;:!?")) end--
    val links = text.getLinkAnnotations(0, end).sortedByDescending { it.end }
    val sources = mutableListOf<ChatSource>()
    var cursor = end
    for (link in links) {
        if (link.end != cursor) {
            if (sources.isEmpty() || link.end > cursor) break
            val separator = text.text.substring(link.end, cursor)
            if (separator.any { !it.isWhitespace() && it !in ",;·" }) break
        }
        val url = (link.item as? LinkAnnotation.Url)?.url ?: break
        val uri = runCatching { URI(url) }.getOrNull() ?: break
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) break
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: break
        if (citationArtwork(host) == null && chatSourceBrand(host) == null) break
        val label = text.text.substring(link.start, link.end)
        if (!publisherLabel(label, host) || publisherAttribution(text.text, link.start)) break
        sources += ChatSource(url, label, host)
        cursor = link.start
        while (cursor > 0 && text[cursor - 1].isWhitespace()) cursor--
    }
    if (sources.isEmpty() || cursor == 0) return null
    return InlineCitationRun(cursor, end, sources.asReversed().distinctBy { it.url })
}

@Composable
internal fun InlineCitationText(
    text: AnnotatedString,
    citations: InlineCitationRun,
    modifier: Modifier,
    style: TextStyle,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val badges = remember(citations) { inlineCitationBadges(citations.sources) }
    val placeholder = with(LocalDensity.current) {
        Placeholder(
            maxOf(44, CITATION_SIZE_DP + (badges.count - 1) * CITATION_STEP_DP + 4).dp.toSp(),
            CITATION_SIZE_DP.dp.toSp(),
            PlaceholderVerticalAlign.TextCenter
        )
    }
    val display = remember(text, citations) {
        AnnotatedString.Builder().apply {
            append(text.subSequence(0, citations.start))
            append(" ")
            appendInlineContent(INLINE_CITATIONS, citations.sources.joinToString(", ") { it.title })
            append(text.subSequence(citations.end, text.length))
        }.toAnnotatedString()
    }
    BasicText(
        text = display,
        modifier = modifier,
        style = style,
        inlineContent = mapOf(INLINE_CITATIONS to InlineTextContent(placeholder) { InlineCitationStack(citations.sources, badges) }),
        onTextLayout = onTextLayout
    )
}

@Composable
private fun InlineCitationStack(sources: List<ChatSource>, badges: InlineCitationBadges) {
    val visible = LocalCitationVisible.current
    val progress by LocalCitationProgress.current
    var center by remember { mutableStateOf(Offset.Zero) }
    var origin by remember(sources, visible) { mutableStateOf<Offset?>(null) }
    val label = pluralStringResource(R.plurals.chat_source_count, sources.size, sources.size)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = progress }
            .then(
                if (visible) {
                    Modifier.onGloballyPositioned {
                        if (it.isAttached) center = it.localToScreen(Offset(it.size.width / 2f, it.size.height / 2f))
                    }.clickable(role = Role.Button) { origin = center }
                        .semantics { contentDescription = label }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        fun badgeModifier(index: Int): Modifier {
            val offset = (index - (badges.count - 1) / 2f) * CITATION_STEP_DP * progress
            return Modifier.offset(x = offset.dp).size(CITATION_SIZE_DP.dp)
        }
        badges.publishers.forEachIndexed { index, source ->
            val modifier = badgeModifier(index)
            val artwork = citationArtwork(source.host)
            if (artwork != null) {
                Box(
                    modifier.clip(CircleShape).background(artwork.background)
                        .border(1.dp, MaterialTheme.colorScheme.surface, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Image(painterResource(artwork.res), null, Modifier.size(19.dp))
                }
            } else {
                SourceLogo(chatSourceBrand(source.host), engine = false, modifier = modifier, compact = true)
            }
        }
        if (badges.overflow > 0) {
            Box(
                badgeModifier(badges.publishers.size).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .border(1.dp, MaterialTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("+${badges.overflow}", color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
    origin?.let { SourceListDialog(ChatSources(emptyList(), sources), it) { origin = null } }
}

internal data class NumberedCitation(val start: Int, val end: Int, val number: Int, val source: ChatSource)

/** Only a bound URL can be opened. Bare numbers, contextual links and vector data are not references. */
internal fun numberedCitations(text: AnnotatedString): List<NumberedCitation> =
    text.getLinkAnnotations(0, text.length).sortedBy { it.start }.mapNotNull { range ->
        val url = (range.item as? LinkAnnotation.Url)?.url ?: return@mapNotNull null
        val label = text.text.substring(range.start, range.end)
        val number = label.toIntOrNull()?.takeIf { it in 1..9999 } ?: return@mapNotNull null
        val host = sourceHost(url) ?: return@mapNotNull null
        NumberedCitation(range.start, range.end, number, ChatSource(url, host, host))
    }

@Composable
internal fun NumberedCitationText(
    text: AnnotatedString,
    citations: List<NumberedCitation>,
    modifier: Modifier,
    style: TextStyle,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val slots = remember(text, citations) { numberedCitationSlots(text, citations) }
    BasicText(text = slots.display, modifier = modifier, style = style, inlineContent = slots.content, onTextLayout = onTextLayout)
}

internal data class CitationSlots(val display: AnnotatedString, val content: Map<String, InlineTextContent>)

internal fun numberedCitationSlots(text: AnnotatedString, citations: List<NumberedCitation>): CitationSlots {
    // Fixed inline slots preserve wrapping and measured selection coordinates while the
    // shared reveal clock drives only the graphics layers. Hide alternate text from copy.
    val display = AnnotatedString.Builder().apply {
        var cursor = 0
        citations.forEachIndexed { index, citation ->
            append(text.subSequence(cursor, citation.start))
            appendInlineContent("citation-$index", "\u2063".repeat(citation.end - citation.start))
            cursor = citation.end
        }
        append(text.subSequence(cursor, text.length))
    }.toAnnotatedString()
    val content = citations.mapIndexed { index, citation ->
        val width = (20 + 8 * citation.number.toString().length).sp
        "citation-$index" to InlineTextContent(Placeholder(width, 22.sp, PlaceholderVerticalAlign.TextCenter)) {
            CitationNumber(citation)
        }
    }.toMap()
    return CitationSlots(display, content)
}

@Composable
private fun CitationNumber(citation: NumberedCitation) {
    val progress = LocalCitationProgress.current
    val visible = LocalCitationVisible.current
    var center by remember { mutableStateOf(Offset.Zero) }
    var origin by remember(citation, visible) { mutableStateOf<Offset?>(null) }
    val publisher = chatSourceBrand(citation.source.host)?.name ?: citation.source.host
    val label = stringResource(R.string.response_inline_source, citation.number, publisher)
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = progress.value
            translationX = (progress.value - 1f) * 12.dp.toPx()
        }.then(
            if (visible) {
                Modifier.testTag("inline_citation_${citation.number}").onGloballyPositioned {
                    if (it.isAttached) center = it.localToScreen(Offset(it.size.width / 2f, it.size.height / 2f))
                }.clickable(role = Role.Button) { origin = center }
                    .semantics { contentDescription = label }
            } else {
                Modifier
            }
        ),
        contentAlignment = Alignment.Center
    ) {
        val tint = LocalResearchAccent.current ?: MaterialTheme.colorScheme.primary
        Text(
            citation.number.toString(),
            modifier = Modifier.clip(CircleShape).background(tint.copy(alpha = .12f))
                .border(.75.dp, tint.copy(alpha = .38f), CircleShape)
                .padding(horizontal = 6.dp).clearAndSetSemantics { },
            color = tint,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
            maxLines = 1
        )
    }
    if (visible) origin?.let { SourceListDialog(ChatSources(emptyList(), listOf(citation.source)), it) { origin = null } }
}
