package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.R
import java.net.URI
import java.util.Locale

internal val LocalInlineCitationsEnabled = compositionLocalOf { false }
internal val LocalInlineCitationMotion = compositionLocalOf { true }

private const val INLINE_CITATIONS = "response-citations"

internal data class InlineCitationRun(val start: Int, val end: Int, val sources: List<ChatSource>)

private data class CitationArtwork(val res: Int, val background: Color)

private fun citationArtwork(host: String): CitationArtwork? = when (host) {
    "wwe.com" -> CitationArtwork(R.drawable.inline_citation_wwe, Color.Black)
    "apnews.com" -> CitationArtwork(R.drawable.inline_citation_ap, Color.White)
    "wusf.org", "wusf.usf.edu" -> CitationArtwork(R.drawable.inline_citation_wusf, Color(0xFF313E49))
    "reddit.com" -> CitationArtwork(R.drawable.inline_citation_reddit, Color(0xFFFF4500))
    else -> null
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
        if (link.end != cursor) break
        val url = (link.item as? LinkAnnotation.Url)?.url ?: break
        val uri = runCatching { URI(url) }.getOrNull() ?: break
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) break
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: break
        if (citationArtwork(host) == null && chatSourceBrand(host) == null) break
        sources += ChatSource(url, text.text.substring(link.start, link.end), host)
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
    val unique = remember(citations) { citations.sources.distinctBy { it.host } }
    val count = unique.size.coerceAtMost(3)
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
        inlineContent = mapOf(
            INLINE_CITATIONS to InlineTextContent(
                Placeholder(maxOf(44, 28 + (count - 1) * 19 + 4).sp, 28.sp, PlaceholderVerticalAlign.TextCenter)
            ) { InlineCitationStack(citations.sources, unique.take(3)) }
        ),
        onTextLayout = onTextLayout
    )
}

@Composable
private fun InlineCitationStack(sources: List<ChatSource>, visibleSources: List<ChatSource>) {
    val visible = LocalChatControlsVisible.current
    val motion = LocalInlineCitationMotion.current
    val progress by animateFloatAsState(
        if (visible) 1f else 0f,
        tween(if (motion) CHAT_CONTROLS_REVEAL_MS else 0),
        label = "inline citations"
    )
    var center by remember { mutableStateOf(Offset.Zero) }
    var origin by remember(sources) { mutableStateOf<Offset?>(null) }
    val label = sources.joinToString(", ") { it.title }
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
        visibleSources.forEachIndexed { index, source ->
            val offset = (index - (visibleSources.size - 1) / 2f) * 19f * progress
            val modifier = Modifier.offset(x = offset.dp).size(28.dp)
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
    }
    origin?.let { SourceListDialog(ChatSources(emptyList(), sources), it) { origin = null } }
}
