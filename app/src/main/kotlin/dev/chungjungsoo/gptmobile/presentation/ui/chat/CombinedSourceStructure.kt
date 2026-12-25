package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.research.SourceIdentity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val STRUCTURE_DURATION_MS = 600
internal val LocalStructureProgress = compositionLocalOf<State<Float>?> { null }
internal val LocalFeaturedSources = compositionLocalOf { FeaturedSourceIndex() }

@Composable
internal fun SourceStructureButton(checked: Boolean, change: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (checked) colors.primaryContainer else Color.Transparent, tween(260), label = "Source structure")
    IconToggleButton(checked, change, Modifier.size(48.dp).testTag("combined_source_structure")) {
        Surface(shape = CircleShape, color = fill) {
            Icon(
                Icons.Rounded.AccountTree,
                contentDescription = "Source structure",
                modifier = Modifier.padding(9.dp).size(22.dp),
                tint = if (checked) colors.onPrimaryContainer else colors.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ComposerBubble(
    modifier: Modifier,
    shape: Shape,
    color: Color,
    contentColor: Color,
    border: BorderStroke,
    outsideAction: (@Composable () -> Unit)?,
    content: @Composable () -> Unit
) {
    if (outsideAction == null) {
        Surface(modifier = modifier, shape = shape, color = color, contentColor = contentColor, border = border, content = content)
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(modifier = Modifier.weight(1f).then(modifier), shape = shape, color = color, contentColor = contentColor, border = border, content = content)
            outsideAction()
        }
    }
}

@Composable
internal fun SourceStructureDock(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(STRUCTURE_DURATION_MS), expandFrom = Alignment.Top) + fadeIn(tween(460)),
        exit = shrinkVertically(tween(STRUCTURE_DURATION_MS), shrinkTowards = Alignment.Top) + fadeOut(tween(420))
    ) { content() }
}

internal data class FeaturedSourceIndex(
    val byUrl: Map<String, ChatSource> = emptyMap(),
    val byEvidence: Map<String, ChatSource> = emptyMap()
)

internal fun featuredSourceIndex(events: List<ToolEvent>, references: List<String>): FeaturedSourceIndex {
    val byUrl = linkedMapOf<String, ChatSource>()
    val byId = linkedMapOf<String, ChatSource>()
    fun retain(source: ChatSource) {
        val key = SearchUrlIdentity.parse(source.url)?.key ?: return
        val previous = byUrl[key]
        val saved = if (previous == null) source else previous.copy(engines = (previous.engines + source.engines).distinct())
        byUrl[key] = saved
        val canonical = SourceIdentity.canonicalResearchUrl(source.url)
        if (canonical.isNotBlank()) byId["E" + researchHash(canonical).take(20)] = saved
    }
    events.forEach { event ->
        val result = collectChatSources("", listOf(event))
        result.sources.forEach { source ->
            retain(if (source.engines.isEmpty() && result.engines.size == 1) source.copy(engines = result.engines) else source)
            source.similarSources.forEach(::retain)
        }
    }
    collectChatSources(references.joinToString("\n"), emptyList()).sources.forEach(::retain)
    return FeaturedSourceIndex(byUrl, byId)
}

@Composable
internal fun rememberFeaturedSourceIndex(events: List<ToolEvent>, references: List<String>): FeaturedSourceIndex {
    val index by androidx.compose.runtime.key(events, references) {
        produceState(FeaturedSourceIndex()) {
            value = withContext(Dispatchers.Default) { featuredSourceIndex(events, references) }
        }
    }
    return index
}

internal data class FeaturedReference(val position: Int, val url: ChatSource? = null, val evidenceId: String? = null)

private val citationRow = Regex("""(?:\[\d+]\(https?://[^\s]+?\)\s*)+""")

/** Anchor the app's separate numeric citation row to the preceding paragraph. */
internal fun featuredReferences(markdown: String, original: String, map: MarkdownSourceMap?, wording: CombinedWordingPresentation?): List<FeaturedReference> {
    val result = mutableListOf<FeaturedReference>()
    val links = Regex("""(?i)https?://[^\s<>"`\\]+|\bPMID\s*:?\s*(\d{5,9})\b""")
    var start = 0
    var preceding = -1
    for (line in markdown.lineSequence()) {
        val citationsOnly = citationRow.matches(line.trim())
        for (match in links.findAll(line)) {
            val pmid = match.groupValues[1]
            val raw = if (pmid.isNotEmpty()) "https://pubmed.ncbi.nlm.nih.gov/$pmid/" else match.value
            val source = collectChatSources(raw, emptyList()).sources.singleOrNull() ?: continue
            val position = if (citationsOnly && preceding >= 0) preceding else start + match.range.first
            result += FeaturedReference(position, source)
        }
        if (line.isNotBlank() && !citationsOnly) preceding = start + line.indexOfLast { !it.isWhitespace() }
        start += line.length + 1
    }
    if (map != null && wording != null && original.isNotEmpty() && map.answerDigest == researchHash(original) && map.markdownDigest == researchHash(markdown)) {
        val offset = wording.fullAnswer.indexOf(original)
        if (offset >= 0 && wording.fullAnswer.indexOf(original, offset + 1) < 0) {
            for (passage in wording.passages) {
                if (passage.sourceIds.isEmpty() || !passage.matches(wording.fullAnswer)) continue
                val end = passage.end - offset
                if (end !in 1..original.length) continue
                val run = map.runs.lastOrNull { it.sourceStart < end && it.sourceEnd > passage.start - offset } ?: continue
                val position = run.transformedStart + minOf(end, run.sourceEnd) - run.sourceStart - 1
                passage.sourceIds.forEach { result += FeaturedReference(position, evidenceId = it) }
            }
        }
    }
    return result
}

internal fun paragraphSources(references: List<FeaturedReference>, index: FeaturedSourceIndex, start: Int, end: Int): List<ChatSource> =
    references.filter { it.position in start until end }.mapNotNull { ref ->
        ref.url?.let { index.byUrl[SearchUrlIdentity.parse(it.url)?.key] ?: it } ?: index.byEvidence[ref.evidenceId]
    }.distinctBy { SearchUrlIdentity.parse(it.url)?.key }

internal fun featuredBrands(source: ChatSource): List<ChatSourceBrand> =
    chatSourceBrand(source.host)?.let(::listOf) ?: source.engines.mapNotNull(::chatSearchEngineBrand)

@Composable
internal fun FeaturedSourceBubble(references: List<FeaturedReference>, start: Int, end: Int) {
    if (references.isEmpty()) return
    val index = LocalFeaturedSources.current
    val sources = remember(index, references, start, end) { paragraphSources(references, index, start, end) }
    if (sources.isEmpty()) return
    val brands = remember(sources) { sources.flatMap(::featuredBrands).distinctBy { it.id } }
    var center by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember(sources) { mutableStateOf<Offset?>(null) }
    val label = remember(sources) { sources.map { it.host }.distinct().joinToString(", ") }
    Surface(
        modifier = Modifier.padding(top = 3.dp, bottom = 4.dp)
            .testTag("combined_featured_sources")
            .onGloballyPositioned { if (it.isAttached) center = it.localToScreen(Offset(it.size.width / 2f, it.size.height / 2f)) }
            .clickable(role = Role.Button) { anchor = center }
            .semantics { contentDescription = "Sources for this passage, $label" },
        color = Color(0xFF24252B),
        contentColor = Color(0xFFE4E5EB),
        shape = CircleShape
    ) {
        Row(Modifier.padding(horizontal = 7.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (brands.isEmpty()) SourceLogo(null, false, Modifier.size(16.dp), compact = true)
            brands.take(3).forEach { SourceLogo(it, false, Modifier.size(16.dp), compact = true) }
            val extra = if (sources.size > 1) " +${sources.size - 1}" else ""
            Text(sources.first().host + extra, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    anchor?.let { SourceListDialog(ChatSources(sources.flatMap { it.engines }.distinct(), sources), it) { anchor = null } }
}
