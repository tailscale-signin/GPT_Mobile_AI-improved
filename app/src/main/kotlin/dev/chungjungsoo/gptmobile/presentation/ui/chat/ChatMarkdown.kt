package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.collection.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownInlineContent
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.compose.LocalReferenceLinkHandler
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownText
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownAnnotator
import com.mikepenz.markdown.model.State as MarkdownParseState
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownInlineContent
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.ui.component.SandboxedArtifactView
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownTokenTypes

private const val VISUAL_PENDING = "Preparing visual…"
private const val CLIPBOARD_LABEL_CODE = "code"
internal const val MARKDOWN_PREPARATION_SAMPLE_MS = 40L
private const val DISPLAY_MATH_PLACEHOLDER_PREFIX = "CHAT_MATH_DISPLAY_"
private const val DISPLAY_MATH_PLACEHOLDER_SUFFIX = "_TOKEN"
private const val DISPLAY_MATH_PLACEHOLDER_TEST_NONCE = "test"

/**
 * LRU cache for syntax highlighted code spans.
 * Tokenizing and parsing abstract syntax trees for programming languages (Python, Kotlin, JSON, etc.)
 * during chat scrolling or recomposition is computationally heavy and causes frame drops.
 * Caching the formatted AnnotatedString prevents repetitive parsing of identical code blocks.
 */
private val codeHighlightCache = object : LruCache<String, AnnotatedString>(2 * 1024 * 1024) {
    override fun sizeOf(key: String, value: AnnotatedString): Int =
        (key.length.toLong() * 2 + value.length.toLong() * 2 + value.spanStyles.size * 64L).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
}
private val codeHighlightCacheLock = Any()
private var codeHighlightGeneration = 0L

/** Drop derived rendering data under Android memory pressure; saved messages remain intact. */
internal fun clearChatRenderingCaches() {
    synchronized(codeHighlightCacheLock) {
        codeHighlightGeneration++
        codeHighlightCache.evictAll()
    }
    clearChatMarkdownParseCache()
    settledMarkdownRendererCache.clear()
}

private data class MarkdownRenderRequest(
    val content: String,
    val streaming: Boolean,
    val memoryValues: List<String>,
    val provenance: MarkdownProvenancePresentation?,
    val wording: CombinedWordingPresentation?,
    val outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner?,
    val githubReferences: GitHubAssistantReferenceContext?,
    val sharedCacheAllowed: Boolean,
    val combinedResponse: Boolean,
    val syntheticSuffix: String,
    val handoffs: Int
)

internal data class PreparedChatMarkdown(
    val parsed: ParsedChatMarkdown = ParsedChatMarkdown(emptyList(), emptyList()),
    val markdown: String = "",
    val memoryRanges: List<IntRange> = emptyList(),
    val profileIndex: ProfileSpanIndex = ProfileSpanIndex(emptyList()),
    val contentDigest: String? = null,
    val sourceLinkRanges: List<IntRange> = emptyList(),
    val outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    val renderer: SettledMarkdownRenderer? = null,
    val featured: List<FeaturedReference> = emptyList(),
    val live: Boolean = false,
    val syntheticSuffix: String = "",
    val rendererMayBeShared: Boolean = false,
    val demo: PreparedUiDemo? = null,
    val legacyImages: Map<String, LegacyImageProjection.Image> = emptyMap()
)

private suspend fun prepareChatMarkdown(request: MarkdownRenderRequest, displayMathNonce: String, contentIdentity: Any): PreparedChatMarkdown = withContext(Dispatchers.Default) {
    CombinedOperationTrace.measure("markdown_prepare", CombinedOperationOwner(runId = request.outputTrace?.runId, blockId = request.outputTrace?.partId, messageId = request.outputTrace?.messageId, profileUid = request.outputTrace?.profileUid)) {
        val originalSource = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(request.content)
        val legacyImages = LegacyImageProjection.prepare(originalSource, request.streaming, displayMathNonce)
        val sourceWithoutMetadata = legacyImages.text
        val nativePayload = sourceWithoutMetadata.trim()
        val standalone = !request.streaming &&
            dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter.standalone(nativePayload) != null
        val visibleSource = if (standalone) {
            "```json\n$nativePayload\n```"
        } else {
            request.githubReferences
                ?.takeIf { request.provenance == null && request.wording == null }
                ?.let { linkifyGitHubAssistantReferences(sourceWithoutMetadata, it) }
                ?: sourceWithoutMetadata
        }
        val renderContext = currentCoroutineContext()
        val parsed = parseChatMarkdown(visibleSource, cacheResult = !request.streaming && request.sharedCacheAllowed, checkActive = { renderContext.ensureActive() })
        // Rendering is sampled above; completed passage mappings can colour live output.
        // Shared, invalid and unknown source declarations remain neutral.
        val wordingCandidate = request.wording != null && !request.streaming && request.content.isNotBlank()
        val wantsWording = wordingCandidate &&
            (request.wording?.sources?.isNotEmpty() == true || request.wording?.passages?.isNotEmpty() == true)
        val mapped = if (request.provenance != null || wantsWording) {
            buildMappedMarkdown(request.content, visibleSource, parsed, displayMathNonce)
        } else {
            null
        }
        val combined = mapped?.first ?: buildCombinedMarkdown(parsed.blocks, displayMathNonce)
        val profileSpans = if (request.provenance != null && mapped != null) {
            mapped.second.exclusiveSpans(request.content, combined, request.provenance.validated, request.provenance.corpusDigest, request.provenance.policyRevision)
        } else if (wantsWording && mapped != null) {
            mapped.second.wordingSpans(request.content, combined, requireNotNull(request.wording).sources, request.wording.passages, request.wording.fullAnswer, includeShared = true)
        } else {
            emptyList()
        }
        if (wordingCandidate && CombinedAttributionDiagnostics.changed("mapping:${request.outputTrace?.runId}:$contentIdentity", dev.chungjungsoo.gptmobile.data.research.researchHash(request.content + profileSpans))) {
            val zeroReason = when {
                profileSpans.isNotEmpty() -> "NONE"
                request.content.isBlank() -> "EMPTY_RENDER_INPUT"
                request.wording?.sources.isNullOrEmpty() -> "STRUCTURED_CONTRIBUTORS_UNAVAILABLE"
                mapped?.second?.runs.isNullOrEmpty() -> "NO_VERBATIM_MARKDOWN_RUNS"
                request.wording?.sources.orEmpty().all { it.content.isBlank() } && request.wording?.passages.isNullOrEmpty() -> "SOURCE_MAP_UNAVAILABLE"
                else -> "NO_CONSERVATIVE_LINK_MATCH"
            }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedPalette", "DISPLAY_SPAN_MAPPING · run=${request.outputTrace?.runId ?: "unavailable"} · part=${request.outputTrace?.partId ?: "unavailable"} · contentIdentityDigest=${dev.chungjungsoo.gptmobile.data.research.researchHash(contentIdentity.toString())} · bodyDigest=${dev.chungjungsoo.gptmobile.data.research.researchHash(request.content)} · parser=$ATTRIBUTION_MARKDOWN_PARSER_VERSION · zeroLinkReason=$zeroReason · uniqueSpans=${profileSpans.count { it.profileUids.size == 1 }} · sharedSpans=${profileSpans.count { it.profileUids.size > 1 }} · linkedCharacters=${profileSpans.sumOf { it.end - it.start }} · represented=${profileSpans.flatMap { it.profileUids }.distinct().take(32)} · palette=PERSISTED_PROFILE_HUE · factualVerification=false")
        }
        // Live and settled pages enter composition with matching renderer syntax.
        // Both parsers share this bounded background queue; live deltas never
        // populate the shared cache. Font, theme and layout remain current.
        val renderer = prepareChatMarkdownRenderer(combined, request.streaming, request.sharedCacheAllowed) { renderContext.ensureActive() }
        PreparedChatMarkdown(parsed, combined, memoryHighlightRanges(combined, request.memoryValues), ProfileSpanIndex(profileSpans), dev.chungjungsoo.gptmobile.data.research.researchHash(request.content), Regex("""\[[^\]\n]*]\([^)\n]+\)|https?://[^\s<>]+""").findAll(combined).map { it.range }.toList()).copy(
            renderer = renderer,
            live = request.streaming,
            syntheticSuffix = request.syntheticSuffix,
            featured = if (request.combinedResponse && !request.streaming) featuredReferences(combined, request.content, mapped?.second, request.wording) else emptyList(),
            rendererMayBeShared = !request.streaming && request.sharedCacheAllowed,
            demo = if (request.streaming) null else PreparedUiDemo.prepare(combined),
            legacyImages = legacyImages.slots
        )
    }
}

private fun newDisplayMathNonce() = UUID.randomUUID().toString().replace("-", "")

/**
 * Formatted text that another renderer of the same live reply can show in its first frame. Otherwise the reader sees
 * the raw source, or nothing, each time a growing reply moves to its paged form or starts another page.
 */
internal class ChatMarkdownHandoff(val nonce: String, val rendered: PreparedChatMarkdown, val shownCharacters: Int) {
    companion object {
        /** [shownCharacters] of [content] are already on screen and must not fade in again. */
        suspend fun format(content: String, syntheticSuffix: String, shownCharacters: Int): ChatMarkdownHandoff {
            val nonce = newDisplayMathNonce()
            val request = MarkdownRenderRequest(content, true, emptyList(), null, null, null, null, sharedCacheAllowed = false, combinedResponse = false, syntheticSuffix = syntheticSuffix, handoffs = 0)
            return ChatMarkdownHandoff(nonce, prepareChatMarkdown(request, nonce, content), shownCharacters)
        }
    }
}

/** Remembers what the inline renderer showed last, for the paged one that replaces it. */
internal class ChatMarkdownCarry {
    var last: ChatMarkdownHandoff? = null
}

private class AcceptedHandoffs(var last: ChatMarkdownHandoff?) {
    var count = 0
    var waited = false
}

internal val LocalResearchReportRevisions = androidx.compose.runtime.compositionLocalOf { emptyMap<Int, String?>() }

@Composable
private fun contentDrawCallback(
    owner: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner?,
    contentDigest: String?,
    onContentDrawn: (() -> Unit)?
): AnswerDrawCallback {
    val researchDrawObserver = LocalResearchReportDrawObserver.current
    val revision = owner?.messageId?.let { LocalResearchReportRevisions.current[it] }
    return key(revision) {
        rememberAnswerDrawCallback(owner) {
            onContentDrawn?.invoke()
            if (owner != null && contentDigest != null) researchDrawObserver?.invoke(ResearchReportDrawObservation(owner, contentDigest))
        }
    }
}

internal val LocalCompleteMarkdownContent = androidx.compose.runtime.staticCompositionLocalOf { false }

// Public findings keep their own foreground through Markdown preparation and source attribution.
internal val LocalPreviewSummaryInk = androidx.compose.runtime.staticCompositionLocalOf<Color?> { null }

@Composable
fun ChatMarkdown(
    content: String,
    contentIdentity: Any = content,
    memoryValues: List<String> = emptyList(),
    highlightSentence: String? = null,
    highlightProgress: Float = 0f,
    streaming: Boolean = false,
    animateStreaming: Boolean = true,
    proseColor: Color? = null,
    provenance: MarkdownProvenancePresentation? = null,
    wording: CombinedWordingPresentation? = null,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    modifier: Modifier = Modifier,
    minimumPendingHeight: Dp = 0.dp,
    onContentDrawn: (() -> Unit)? = null,
    adaptiveAnswerLength: Int? = null,
    syntheticSuffix: String = "",
    previewWhileFormatting: Boolean = false
) {
    LiveChatMarkdown(content, contentIdentity, memoryValues, highlightSentence, highlightProgress, streaming, animateStreaming, proseColor, provenance, wording, outputTrace, modifier, minimumPendingHeight, onContentDrawn, adaptiveAnswerLength, syntheticSuffix, previewWhileFormatting)
}

/** [handoff] is shown at once. [carry] receives what is on screen, for the renderer that may follow this one. */
@Composable
internal fun LiveChatMarkdown(
    content: String,
    contentIdentity: Any = content,
    memoryValues: List<String> = emptyList(),
    highlightSentence: String? = null,
    highlightProgress: Float = 0f,
    streaming: Boolean = false,
    animateStreaming: Boolean = true,
    proseColor: Color? = null,
    provenance: MarkdownProvenancePresentation? = null,
    wording: CombinedWordingPresentation? = null,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    modifier: Modifier = Modifier,
    minimumPendingHeight: Dp = 0.dp,
    onContentDrawn: (() -> Unit)? = null,
    adaptiveAnswerLength: Int? = null,
    syntheticSuffix: String = "",
    previewWhileFormatting: Boolean = false,
    handoff: ChatMarkdownHandoff? = null,
    carry: ChatMarkdownCarry? = null
) {
    if (streaming && MarkdownPresentationPolicy.headingOnly(content)) return
    val visible = content
    ResponseDocument(contentIdentity) {
        val reading = LocalReadingComfort.current
        val readingWidth = if (reading.limitLineWidth) Modifier.widthIn(max = 720.dp) else Modifier
        val wasComplete = remember(contentIdentity) { !streaming }
        Box(Modifier.fillMaxWidth().chatAnswerFeedback(), contentAlignment = Alignment.TopCenter) {
            AdaptiveAnswerTypography(visible, adaptiveAnswerLength.takeIf { wasComplete && !streaming }) {
                ChatMarkdownContent(previewWhileFormatting = previewWhileFormatting, syntheticSuffix = syntheticSuffix, content = visible, contentIdentity = contentIdentity, memoryValues = memoryValues, highlightSentence = highlightSentence, highlightProgress = highlightProgress, streaming = streaming, animateStreaming = animateStreaming && !reading.reduceDecorativeEffects && LocalReadingMotionEnabled.current, proseColor = proseColor, provenance = provenance, wording = wording, outputTrace = outputTrace, modifier = readingWidth.fillMaxWidth().then(modifier), minimumPendingHeight = minimumPendingHeight, onContentDrawn = onContentDrawn, handoff = handoff, carry = carry)
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun ChatMarkdownContent(
    previewWhileFormatting: Boolean,
    syntheticSuffix: String,
    content: String,
    contentIdentity: Any = content,
    memoryValues: List<String> = emptyList(),
    highlightSentence: String? = null,
    highlightProgress: Float = 0f,
    streaming: Boolean = false,
    animateStreaming: Boolean = true,
    proseColor: Color? = null,
    provenance: MarkdownProvenancePresentation? = null,
    wording: CombinedWordingPresentation? = null,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    modifier: Modifier = Modifier,
    minimumPendingHeight: Dp = 0.dp,
    onContentDrawn: (() -> Unit)? = null,
    handoff: ChatMarkdownHandoff?,
    carry: ChatMarkdownCarry?
) {
    val completeContent = LocalCompleteMarkdownContent.current
    val delivery = LocalGhostDelivery.current
    val livePreview = remember(contentIdentity) { streaming || delivery?.waiting == true }
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val clipboardContext = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val interactionOwner = remember(contentIdentity) { MarkdownInteractionOwner() }
    DisposableEffect(interactionOwner) {
        val resources = dev.chungjungsoo.gptmobile.util.LifecycleResources()
        resources.acquire("markdown_interactions") { interactionOwner.dispose() }
        onDispose { resources.close() }
    }
    var displayMathNonce by remember(contentIdentity) { mutableStateOf(handoff?.nonce ?: newDisplayMathNonce()) }
    var rendered by remember(contentIdentity) { mutableStateOf(handoff?.rendered ?: PreparedChatMarkdown()) }
    val handoffs = remember(contentIdentity) { AcceptedHandoffs(handoff) }
    if (handoff != null && handoffs.last !== handoff) {
        // This page just ended earlier and the next one shows the rest. Change both in the same frame.
        handoffs.last = handoff
        handoffs.count++
        displayMathNonce = handoff.nonce
        rendered = handoff.rendered
    }
    if (carry != null) SideEffect { if (rendered.contentDigest != null) carry.last = ChatMarkdownHandoff(displayMathNonce, rendered, rendered.markdown.length) }
    val summaryInk = LocalPreviewSummaryInk.current
    val structure = LocalStructureProgress.current.takeIf { summaryInk == null }
    val showAttribution by remember(structure) { androidx.compose.runtime.derivedStateOf { structure == null || structure.value >= 0.5f } }
    var attributionSelection by remember(contentIdentity, showAttribution) { mutableStateOf<Pair<String, Set<String>>?>(null) }
    attributionSelection?.let { (passage, owners) ->
        wording?.let { CombinedOriginalSourceDialog(passage, owners, it) { attributionSelection = null } }
    }
    var formattingProgress by remember(contentIdentity) { mutableStateOf("") }
    var formattingFailed by remember(contentIdentity) { mutableStateOf(false) }
    var formattingAttempt by remember(contentIdentity) { mutableIntStateOf(0) }
    var lastTraceAt by remember(contentIdentity) { mutableLongStateOf(0L) }
    val privatePresentation = LocalPrivacyProtectedValues.current.isNotEmpty()
    val privateSession by dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents.privateSession.collectAsStateWithLifecycle()
    val sharedCacheAllowed = LocalUiDemoHost.current?.privateMode != true && !privatePresentation && !privateSession && !dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.privateSessionActive
    val latestRequest = rememberUpdatedState(
        MarkdownRenderRequest(content, streaming, memoryValues, provenance, wording, outputTrace, LocalGitHubAssistantReferences.current, sharedCacheAllowed, structure != null, syntheticSuffix, handoffs.count)
    )
    LaunchedEffect(contentIdentity, formattingAttempt) {
        // Finish each in-flight render and retain only the latest pending delta.
        // Cancelling on every token starves slow renderers until generation ends.
        // Leaving this composition still cancels preparation through this effect.
        val requests = snapshotFlow { latestRequest.value }
        // Live deltas are rate-limited, but saved messages and final answers
        // render immediately rather than waiting for the next sample tick.
        requests.presentationSnapshots(MARKDOWN_PREPARATION_SAMPLE_MS, streaming = { it.streaming }, useful = { it.content.isNotBlank() }).filter { request ->
            // A sampled live delta must not supersede the final answer arriving
            // from the unsampled branch in the same composition identity.
            !request.streaming || latestRequest.value.streaming
        }.prepareConflatedRender { request ->
            val prepared = recoverChatRender(
                request.content.length,
                request.streaming,
                stillCurrent = { request.streaming || latestRequest.value == request },
                progress = { formattingProgress = it }
            ) {
                prepareChatMarkdown(request, displayMathNonce, contentIdentity)
            }
            request to prepared
        }.collect { (request, prepared) ->
            // Work that began before the page changed hands would bring the old text back.
            if (request.handoffs != latestRequest.value.handoffs) return@collect
            if (latestRequest.value != request && (prepared == null || !latestRequest.value.streaming)) return@collect
            formattingProgress = ""
            formattingFailed = prepared == null
            if (prepared == null) return@collect
            val now = android.os.SystemClock.elapsedRealtime()
            val traceJournal = dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.takeIf { it.enabled }
            val trace = request.outputTrace
            val preparedOwner = if (trace != null && traceJournal != null && (!request.streaming || now - lastTraceAt >= 250)) {
                lastTraceAt = now
                val lineage = withContext(Dispatchers.Default) {
                    val input = traceJournal.traceOutput(trace.runId, dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceBoundary.RENDER_INPUT, request.content, fence = trace.fence, invocationId = trace.invocationId, representation = dev.chungjungsoo.gptmobile.data.diagnostics.OutputTextRepresentation.DISPLAY_FILTERED_MARKDOWN_UTF8, partId = trace.partId, outputOrigin = trace.origin)
                    // This transformation belongs to this exact input, not to the latest part drawn.
                    traceJournal.traceOutput(trace.runId, dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceBoundary.RENDER_TRANSFORM, prepared.markdown, fence = trace.fence, invocationId = input.invocationId, representation = dev.chungjungsoo.gptmobile.data.diagnostics.OutputTextRepresentation.MATH_PLACEHOLDER_MARKDOWN_UTF8, partId = trace.partId, outputOrigin = input.origin)
                    input
                }
                trace.copy(origin = lineage.origin, invocationId = lineage.invocationId)
            } else {
                trace
            }
            // The initial plain preview is already showing the newest text, so an older
            // prefix can wait once. Once a tree is visible, accept every live snapshot.
            val latest = latestRequest.value
            if (request.handoffs != latest.handoffs) return@collect
            if (latest != request && !latest.streaming) return@collect
            // A fast reply can outrun every parse. Do not leave its raw source on screen until it pauses.
            if (rendered.contentDigest == null && latest.content != request.content && !handoffs.waited) {
                handoffs.waited = true
                return@collect
            }
            rendered = prepared.copy(outputTrace = preparedOwner)
        }
    }
    val parsed = rendered.parsed
    val contentDrawn = contentDrawCallback(rendered.outputTrace, rendered.contentDigest, onContentDrawn)
    val combinedMarkdown = rendered.markdown
    val renderedDigest = rendered.contentDigest
    val profileIndex = if (showAttribution) rendered.profileIndex else remember { ProfileSpanIndex(emptyList()) }
    val featured = if (showAttribution && !privatePresentation) rendered.featured else emptyList()
    SideEffect { interactionOwner.update(renderedDigest) }
    val memoryRanges = rendered.memoryRanges
    val inlineMathByPlaceholder = remember(parsed.inlineMath) {
        parsed.inlineMath.associateBy { it.placeholder }
    }
    val displayMathByPlaceholder = remember(parsed.blocks, displayMathNonce) {
        parsed.blocks
            .filterIsInstance<ChatMarkdownBlock.DisplayMath>()
            .mapIndexed { index, block ->
                createDisplayMathPlaceholder(index, displayMathNonce) to block
            }
            .toMap()
    }
    val gatewaySource = summaryInk == null && structure == null && ResponseSourceAppearance.isGatewayModel(LocalAnswerSource.current, LocalAnswerOrigin.current)
    val answerForeground = when {
        summaryInk != null -> summaryInk
        gatewaySource -> ResponseSourceAppearance.gatewayForeground(MaterialTheme.colorScheme.primary, LocalAnswerSurface.current)
        else -> proseColor.takeIf { showAttribution }
    }
    val normalTextColor = answerForeground ?: MaterialTheme.colorScheme.onSurface
    // Use one timeline for the initial plain preview and its prepared Markdown.
    // Completion can precede preparation of the last delta, so follow the displayed snapshot.
    val preview = renderedDigest == null || formattingFailed
    // A page's synthetic closing fence moves on every append. It is layout
    // syntax, not part of the stream. Keep source offsets before it unchanged.
    val writerText = if (preview) content.removeSuffix(syntheticSuffix) else combinedMarkdown.removeSuffix(rendered.syntheticSuffix)
    val writer = rememberGhostWriter(
        contentIdentity,
        writerText,
        if (preview) streaming else rendered.live,
        animateStreaming,
        links = if (preview) emptyList() else rendered.sourceLinkRanges,
        shownCharacters = handoff?.shownCharacters ?: 0
    ) {
        dev.chungjungsoo.gptmobile.data.diagnostics.RenderingEffectDiagnostics.enter(
            dev.chungjungsoo.gptmobile.data.diagnostics.RenderingEffectDiagnostics.Effect.STREAMING_FADE
        )
    }
    val targetYellow = SuggestionHighlightManager.HIGHLIGHT_YELLOW
    val targetBg = SuggestionHighlightManager.HIGHLIGHT_TRANSLUCENT_BG

    val sourceLinkRanges = rendered.sourceLinkRanges
    val pictureLinkStyle = markdownTypography().textLink
    val annotator = remember(pictureLinkStyle, privatePresentation, sourceLinkRanges, memoryRanges, profileIndex, provenance, wording, answerForeground, summaryInk, gatewaySource, inlineMathByPlaceholder, highlightSentence, highlightProgress, normalTextColor, interactionOwner, renderedDigest) {
        markdownAnnotator { source, child ->
            if (appendPictureLink(source, child, pictureLinkStyle)) return@markdownAnnotator true
            val text = source.substring(child.startOffset, child.endOffset)
            val hasMath = containsInlineMathPlaceholder(text)
            val hasSentenceHighlight = !highlightSentence.isNullOrBlank() &&
                highlightProgress > 0.01f &&
                text.contains(highlightSentence, ignoreCase = true)

            val streamVisibleText = streamVisibleMarkdownTokenText(child.type, text)

            val memorySpans = memoryRanges.filter { it.first < child.endOffset && it.last >= child.startOffset }
            val profileSpans = profileIndex.overlapping(child.startOffset, child.endOffset)
            val outputStart = length
            var recordedSource = false
            val handled = if (!hasSentenceHighlight && streamVisibleText != null && (answerForeground != null || profileSpans.isNotEmpty() || privatePresentation)) {
                appendTextWithInlineMath(this, streamVisibleText, inlineMathByPlaceholder) { from, to, outputStart ->
                    val startOffset = child.startOffset + from
                    val endOffset = child.startOffset + to
                    if (privatePresentation && streamVisibleText == text) {
                        addStringAnnotation(PRIVACY_VERBATIM_SOURCE, "$startOffset:$endOffset", outputStart, outputStart + to - from)
                        recordedSource = true
                    }
                    if (sourceLinkRanges.none { it.first < endOffset && it.last >= startOffset }) {
                        answerForeground?.let { addStyle(SpanStyle(color = it), outputStart, outputStart + to - from) }
                    }
                    profileSpans.forEach { span ->
                        val start = maxOf(startOffset, span.start)
                        val end = minOf(endOffset, span.end)
                        val color = (provenance?.profileColors ?: wording?.profileColors)?.get(span.profileUid)
                        if (start < end) {
                            val from = outputStart + start - startOffset
                            val to = outputStart + end - startOffset
                            if (summaryInk == null && !gatewaySource && color != null && span.profileUids.size == 1) addStyle(SpanStyle(color = color), from, to)
                            // Keep existing citation/URL links in charge of their own tap targets.
                            if (wording != null && sourceLinkRanges.none { it.first < child.endOffset && it.last >= child.startOffset }) {
                                addLink(
                                    androidx.compose.ui.text.LinkAnnotation.Clickable("combined:${span.start}:${span.end}") {
                                        if (interactionOwner.accepts(renderedDigest)) attributionSelection = combinedMarkdown.substring(span.start, span.end) to span.profileUids
                                    },
                                    from,
                                    to
                                )
                            }
                        }
                    }
                }
                true
            } else if (!hasMath && streamVisibleText != null && memorySpans.isNotEmpty()) {
                val start = length
                append(streamVisibleText)
                memorySpans.forEach { range ->
                    val from = maxOf(range.first, child.startOffset)
                    val to = minOf(range.last + 1, child.endOffset)
                    if (to > from) {
                        addStyle(
                            SpanStyle(color = DebugMemoryPink),
                            start + (from - child.startOffset).coerceAtMost(streamVisibleText.length),
                            start + (to - child.startOffset).coerceAtMost(streamVisibleText.length)
                        )
                    }
                }
                true
            } else if (!hasMath && !hasSentenceHighlight) {
                false
            } else {
                if (hasSentenceHighlight && !hasMath) {
                    val sIndex = text.indexOf(highlightSentence!!, ignoreCase = true)
                    if (sIndex != -1) {
                        val interpolatedColor = lerp(normalTextColor, targetYellow, highlightProgress.coerceIn(0f, 1f))
                        val interpolatedBg = Color.Transparent.copy(alpha = 0f).let {
                            lerp(it, targetBg, highlightProgress.coerceIn(0f, 1f))
                        }
                        val interpolatedWeight = SuggestionHighlightManager.interpolateFontWeight(highlightProgress)

                        if (sIndex > 0) {
                            append(text.substring(0, sIndex))
                        }
                        val startSpan = length
                        append(text.substring(sIndex, sIndex + highlightSentence.length))
                        val endSpan = length
                        addStyle(
                            style = SpanStyle(
                                color = interpolatedColor,
                                background = interpolatedBg,
                                fontWeight = interpolatedWeight
                            ),
                            start = startSpan,
                            end = endSpan
                        )
                        if (sIndex + highlightSentence.length < text.length) {
                            append(text.substring(sIndex + highlightSentence.length))
                        }
                        true
                    } else {
                        false
                    }
                } else {
                    appendTextWithInlineMath(this, text, inlineMathByPlaceholder)
                    true
                }
            }
            if (privatePresentation && handled && !recordedSource && !hasMath && streamVisibleText == text && length - outputStart == text.length) {
                addStringAnnotation(PRIVACY_VERBATIM_SOURCE, "${child.startOffset}:${child.endOffset}", outputStart, length)
            }
            handled
        }
    }
    val inlineContent = remember(parsed.inlineMath) {
        parsed.inlineMath.associate { token ->
            token.placeholder to InlineTextContent(
                placeholder = Placeholder(
                    width = inlineMathWidth(token.tex),
                    height = inlineMathHeight(token.tex),
                    placeholderVerticalAlign = PlaceholderVerticalAlign.Center
                )
            ) {
                InlineMathView(token.tex)
            }
        }
    }
    val copyCodeToClipboard: (String) -> Unit = remember(clipboardContext, scope, interactionOwner) {
        { code ->
            if (interactionOwner.active) {
                scope.launch {
                    dev.chungjungsoo.gptmobile.util.SafeClipboard.copy(clipboardContext, code, CLIPBOARD_LABEL_CODE)
                }
            }
        }
    }
    val plainTextAllowed = !privatePresentation && memoryRanges.isEmpty() && provenance == null && wording == null && highlightSentence.isNullOrBlank() && inlineMathByPlaceholder.isEmpty()
    val components = remember(
        completeContent,
        streaming,
        isDarkTheme,
        copyCodeToClipboard,
        displayMathByPlaceholder,
        annotator,
        profileIndex,
        featured,
        structure,
        wording,
        combinedMarkdown,
        interactionOwner,
        renderedDigest,
        plainTextAllowed,
        sharedCacheAllowed,
        privatePresentation
    ) {
        fun Modifier.structureFade(): Modifier {
            if (structure == null) return this
            return graphicsLayer { alpha = kotlin.math.abs(2f * structure.value - 1f) }
        }

        markdownComponents(
            text = { DefaultParagraph(it.content, it.node, it.typography.text, annotator) },
            heading1 = { MeasuredMarkdownHeading(it, it.typography.h1, annotator) },
            heading2 = { MeasuredMarkdownHeading(it, it.typography.h2, annotator) },
            heading3 = { MeasuredMarkdownHeading(it, it.typography.h3, annotator) },
            heading4 = { MeasuredMarkdownHeading(it, it.typography.h4, annotator) },
            heading5 = { MeasuredMarkdownHeading(it, it.typography.h5, annotator) },
            heading6 = { MeasuredMarkdownHeading(it, it.typography.h6, annotator) },
            setextHeading1 = { MeasuredMarkdownHeading(it, it.typography.h1, annotator, MarkdownTokenTypes.SETEXT_CONTENT) },
            setextHeading2 = { MeasuredMarkdownHeading(it, it.typography.h2, annotator, MarkdownTokenTypes.SETEXT_CONTENT) },
            table = table@{ model ->
                // Long evidence tables compose a bounded page until the reader expands it.
                // Stable content keeps the page and layout inputs across progress updates.
                val tableSource = model.content.substring(model.node.startOffset, model.node.endOffset)
                val duplicate = remember(model.content, model.node.startOffset, tableSource, completeContent, streaming) {
                    !completeContent && !streaming && dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.repeatsChart(model.content, model.node.startOffset, tableSource)
                }
                if (duplicate) {
                    var open by remember(tableSource, model.node.startOffset) { mutableStateOf(false) }
                    TextButton(onClick = { open = !open }) { Text(if (open) "Hide duplicate table" else "Show the same values as a table") }
                    if (!open) return@table
                }
                val accent = LocalResearchAccent.current
                val rows = remember(model.node) {
                    model.node.children.map { row ->
                        row.children.filter { it.type == org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL }
                    }.filter { it.isNotEmpty() }
                }
                val tableLines = remember(tableSource) { tableSource.trimEnd().lines() }
                val rowWidths = remember(rows) { rows.map { it.size } }
                val cells = remember(model.content, rows) {
                    rows.take(13).map { row -> row.map { model.content.substring(it.startOffset, it.endOffset) } }
                }
                val settings = annotatorSettings(
                    LocalMarkdownTypography.current.textLink,
                    LocalMarkdownTypography.current.inlineCode.toSpanStyle(),
                    annotator,
                    LocalReferenceLinkHandler.current,
                    LocalUriHandler.current,
                    null
                )
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                    // Complete replies must show every row, including rows appended while streaming.
                    // That requirement is independent of the choice between stacked and tabular cells.
                    val stacked = rows.size == tableLines.size - 1 &&
                        MarkdownPresentationPolicy.stackFacts(cells, maxWidth.value, scale, editorial = accent != null, allRowWidths = rowWidths)
                    // The reader's expanded page survives font, width and live content updates.
                    var pageSize by remember(model.node.startOffset, completeContent) { mutableIntStateOf(if (stacked) 5 else 12) }
                    val visibleRows = if (completeContent) rows.size else pageSize
                    val availableWidth = if (constraints.hasBoundedWidth) maxWidth else 0.dp
                    val visibleEnd = remember(tableLines, visibleRows, model.node.startOffset) { model.node.startOffset + tableLines.take(visibleRows + 2).sumOf { it.length + 1 } }
                    val bandedRows = remember(tableLines, model.node.startOffset, visibleRows) {
                        val offsets = mutableSetOf<Int>()
                        var offset = model.node.startOffset
                        for (index in 0 until minOf(tableLines.size, visibleRows + 2)) {
                            if (index >= 3 && index % 2 == 1) offsets.add(offset)
                            offset += tableLines[index].length + 1
                        }
                        offsets
                    }
                    val remainingRows = (rows.size - 1 - visibleRows).coerceAtLeast(0)
                    Column(modifier = Modifier.structureFade()) {
                        if (stacked) {
                            EditorialRows(model.content, rows, visibleRows, annotator, accent ?: MaterialTheme.colorScheme.primary)
                        } else {
                            val columns = remember(cells, rowWidths) { MarkdownPresentationPolicy.comparisonColumns(cells, rowWidths) }
                            MarkdownTable(
                                content = model.content,
                                node = model.node,
                                style = LocalPreviewSummaryInk.current?.let { model.typography.table.copy(color = it) } ?: model.typography.table,
                                annotatorSettings = settings,
                                headerBlock = { tableContent, header, tableWidth, style ->
                                    MeasuredMarkdownTableRow(tableContent, header, maxOf(tableWidth, availableWidth), style, settings, columns, header = true)
                                },
                                rowBlock = { tableContent, row, tableWidth, style ->
                                    if (completeContent || row.startOffset < visibleEnd) {
                                        MeasuredMarkdownTableRow(tableContent, row, maxOf(tableWidth, availableWidth), style, settings, columns, banded = row.startOffset in bandedRows)
                                    }
                                }
                            )
                        }
                        if (remainingRows > 0) TextButton(onClick = { pageSize += 12 }) { Text("Show ${minOf(12, remainingRows)} more rows · $remainingRows remaining") }
                        if (!completeContent && stacked && pageSize > 5 && rows.size > 6) TextButton(onClick = { pageSize = 5 }) { Text("Show fewer rows") }
                        FeaturedSourceBubble(featured, model.node.startOffset, model.node.endOffset)
                        CombinedSharedSourceMarkers(combinedMarkdown, profileIndex.overlapping(model.node.startOffset, model.node.endOffset), wording) { passage, owners -> if (interactionOwner.accepts(renderedDigest)) attributionSelection = passage to owners }
                    }
                }
            },
            codeBlock = {
                Box(modifier = Modifier.structureFade()) {
                    MarkdownCodeBlock(it.content, it.node, it.typography.code) { code, language, style ->
                        val cleanLang = language?.trim()?.lowercase()
                        val isHtmlOrSvg = cleanLang == "html" || cleanLang == "htm" || cleanLang == "svg"
                        if (isHtmlOrSvg && (streaming || rendered.live)) {
                            Text(UiDemoProjection.PENDING)
                        } else if (isHtmlOrSvg) {
                            ChatArtifact(
                                cleanLang.uppercase(),
                                code,
                                contentIdentity,
                                it.node.startOffset,
                                sharedCacheAllowed,
                                privatePresentation,
                                copyCodeToClipboard
                            )
                        } else {
                            CodeBlockWithCopy(
                                code = code,
                                language = language,
                                onCopyCode = copyCodeToClipboard
                            ) {
                                HighlightedCodeContent(
                                    code = code,
                                    language = language,
                                    style = style,
                                    isDarkTheme = isDarkTheme,
                                    sourceOffset = it.node.startOffset,
                                    sourceEnd = it.node.endOffset
                                )
                            }
                        }
                    }
                }
            },
            codeFence = {
                Box(modifier = Modifier.structureFade()) {
                    MarkdownCodeFence(it.content, it.node, it.typography.code) { fragment, language, style ->
                        val code = LocalCombinedDocumentVisuals.current.codeFor(fragment, it.node.startOffset, it.node.endOffset, it.content.length)
                            ?: return@MarkdownCodeFence
                        val cleanLang = language?.trim()?.lowercase()
                        val isHtmlOrSvg = cleanLang == "html" || cleanLang == "htm" || cleanLang == "svg"
                        val visualFence = dev.chungjungsoo.gptmobile.data.model.AnswerDataset.isVisualFence(cleanLang)
                        val candidate = visualFence || cleanLang.isNullOrEmpty() || cleanLang in setOf("json", "mermaid")
                        val unfinished = it.node.children.none { child -> child.type == MarkdownTokenTypes.CODE_FENCE_END && child.endOffset > child.startOffset }
                        val dataset = remember(cleanLang, code, unfinished) {
                            if (candidate && !unfinished) {
                                dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter.parse(cleanLang, code)
                            } else {
                                null
                            }
                        }
                        if (cleanLang == LegacyImageProjection.LANGUAGE && code.trim() in rendered.legacyImages) {
                            LegacyImagePreview(rendered.legacyImages.getValue(code.trim()))
                        } else if (cleanLang == UiDemoProjection.LANGUAGE && LocalUiDemoHost.current != null) {
                            val page = LocalCombinedDocumentVisuals.current
                            val spec = when {
                                it.node.startOffset == 0 && page.syntheticOpening -> null
                                it.node.endOffset == it.content.length && page.syntheticClosing -> page.trailingDemo
                                unfinished -> null
                                else -> rendered.demo?.at(it.node.startOffset)
                            }
                            UiDemoAnswer(
                                spec,
                                contentIdentity.toString() + ":" + it.node.startOffset,
                                pending = streaming || rendered.live,
                                protectedText = privatePresentation
                            )
                        } else if (isHtmlOrSvg && (streaming || rendered.live)) {
                            Text(UiDemoProjection.PENDING)
                        } else if (unfinished && candidate && streaming && (visualFence || dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter.looksVisual(code))) {
                            Text(VISUAL_PENDING, style = MaterialTheme.typography.bodySmall)
                        } else if (dataset != null) {
                            Column {
                                AnswerDatasetCard(dataset)
                                if (!visualFence || cleanLang == "mermaid") {
                                    var showSource by rememberHighlightSourceExpanded(code, it.node.startOffset)
                                    TextButton(onClick = { showSource = !showSource }) { Text(if (showSource) "Hide source" else "Show source") }
                                    if (showSource) {
                                        CodeBlockWithCopy(code, language, copyCodeToClipboard) {
                                            HighlightedCodeContent(code, language, style, isDarkTheme, it.node.startOffset, it.node.endOffset)
                                        }
                                    }
                                }
                            }
                        } else if (visualFence) {
                            var showOriginal by rememberHighlightSourceExpanded(code, it.node.startOffset)
                            val fallback = remember(code, unfinished) {
                                if (unfinished) null else dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter.tableFallback(code)
                            }
                            Column {
                                if (fallback != null) AnswerDatasetCard(fallback, tableOnly = true)
                                Text(
                                    when {
                                        unfinished -> "The visual is incomplete."
                                        fallback != null -> "Chart type unavailable. Showing the supplied values."
                                        else -> "This visual could not be displayed."
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                                val draftQuestion = LocalChartQuestion.current
                                if (fallback == null && !streaming && !rendered.live && draftQuestion != null) {
                                    TextButton(
                                        onClick = {
                                            draftQuestion("Rebuild the incomplete chart from the same sources and scope. Keep exact values and leave unsupported cells blank.")
                                        }
                                    ) { Text("Draft a chart retry") }
                                }
                                TextButton(onClick = { showOriginal = !showOriginal }) {
                                    Text(if (showOriginal) "Hide original data" else "Show original data")
                                }
                                if (showOriginal) {
                                    CodeBlockWithCopy(code = code, language = language, onCopyCode = copyCodeToClipboard) {
                                        HighlightedCodeContent(code, language, style, isDarkTheme, it.node.startOffset, it.node.endOffset)
                                    }
                                }
                            }
                        } else if (isHtmlOrSvg) {
                            ChatArtifact(
                                cleanLang.uppercase(),
                                code,
                                contentIdentity,
                                it.node.startOffset,
                                sharedCacheAllowed,
                                privatePresentation,
                                copyCodeToClipboard,
                                incomplete = unfinished || (it.node.endOffset == it.content.length && LocalCombinedDocumentVisuals.current.syntheticClosing),
                                openFirst = dev.chungjungsoo.gptmobile.data.agent.SuppliedPreview.isAnswer(it.content)
                            )
                        } else {
                            CodeBlockWithCopy(
                                code = code,
                                language = language,
                                onCopyCode = copyCodeToClipboard
                            ) {
                                HighlightedCodeContent(
                                    code = code,
                                    language = language,
                                    style = style,
                                    isDarkTheme = isDarkTheme,
                                    sourceOffset = it.node.startOffset,
                                    sourceEnd = it.node.endOffset
                                )
                            }
                        }
                    }
                }
            },
            paragraph = { model ->
                val paragraphText = extractNodeText(model.content, model.node).trim()
                val displayMathBlocks = resolveDisplayMathParagraph(
                    paragraphText = paragraphText,
                    displayMathByPlaceholder = displayMathByPlaceholder
                )
                if (displayMathBlocks != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .structureFade()
                    ) {
                        displayMathBlocks.forEach { displayMath ->
                            DisplayMathView(
                                tex = displayMath.tex,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .wrapContentHeight()
                            )
                        }
                    }
                } else {
                    Column(Modifier.structureFade()) {
                        DefaultParagraph(model.content, model.node, model.typography.paragraph, annotator, plainTextAllowed = plainTextAllowed)
                        FeaturedSourceBubble(featured, model.node.startOffset, model.node.endOffset)
                        CombinedSharedSourceMarkers(combinedMarkdown, profileIndex.overlapping(model.node.startOffset, model.node.endOffset), wording) { passage, owners -> if (interactionOwner.accepts(renderedDigest)) attributionSelection = passage to owners }
                    }
                }
            }
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val externalHandler = LocalUriHandler.current
    val chatMedia = LocalChatMediaPreview.current
    val sourceHandler = remember(context, externalHandler, interactionOwner, chatMedia) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                if (!interactionOwner.active) return
                val parsedUri = android.net.Uri.parse(uri)
                if (parsedUri.scheme == "gptmobile" && parsedUri.host == "knowledge") {
                    context.startActivity(android.content.Intent(context, dev.chungjungsoo.gptmobile.presentation.ui.setting.KnowledgeSourceActivity::class.java).setData(parsedUri))
                } else if (parsedUri.scheme == "gptmobile" && parsedUri.host == "media") {
                    if (chatMedia != null) chatMedia(parsedUri) else context.startActivity(android.content.Intent(context, dev.chungjungsoo.gptmobile.presentation.ui.setting.McpMediaActivity::class.java).setData(parsedUri))
                } else if (parsedUri.scheme in setOf("https", "http", "mailto")) {
                    externalHandler.openUri(uri)
                }
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalUriHandler provides sourceHandler, LocalGhostWriter provides writer) {
        key(contentIdentity, formattingAttempt) {
            val markdownState = rendered.renderer?.takeIf { sharedCacheAllowed || !rendered.rendererMayBeShared } ?: rememberMarkdownState(
                content = combinedMarkdown,
                retainState = true
            )
            // Prepared renderers already own an immutable Success. Collecting a new
            // flow here retains the previous result for a frame and flashes raw text.
            val parserState = if (markdownState is SettledMarkdownRenderer) {
                markdownState.success
            } else {
                markdownState.state.collectAsStateWithLifecycle().value
            }
            // A saved page has two asynchronous preparation steps. Keep its lazy-list
            // placeholder until this renderer has parsed the matching prepared text;
            // an empty/retained parser state must not expose the next document pages.
            val awaitingContent = rendered.contentDigest == null ||
                when (val status = parserState) {
                    is MarkdownParseState.Loading -> true
                    is MarkdownParseState.Success -> status.content != combinedMarkdown
                    else -> false
                }
            var parserTimedOut by remember(contentIdentity, renderedDigest) { mutableStateOf(false) }
            LaunchedEffect(awaitingContent, renderedDigest) {
                if (awaitingContent) {
                    delay(renderBudget(content.length).timeoutMs)
                    parserTimedOut = true
                } else {
                    parserTimedOut = false
                }
            }
            val parserFailed = renderedDigest != null && parserState !is MarkdownParseState.Loading && parserState !is MarkdownParseState.Success
            val animations = markdownAnimations(animateTextSize = { this })
            val referenceColor = if (LocalGitHubAssistantReferences.current != null) MaterialTheme.colorScheme.primary else null
            val markdownTextStyle = chatMarkdownTypography(answerForeground, referenceColor)
            val layoutOwner = remember(rendered.outputTrace, renderedDigest) {
                val trace = rendered.outputTrace
                CombinedOperationOwner(runId = trace?.runId, revisionId = renderedDigest, blockId = trace?.partId, digest = renderedDigest, messageId = trace?.messageId, profileUid = trace?.profileUid)
            }
            // A new attribution alone must not invalidate a measured paragraph. Read the latest
            // committed owner when layout actually runs, then retain it through placement.
            val currentLayoutOwner = remember(contentIdentity) { java.util.concurrent.atomic.AtomicReference(layoutOwner) }
            SideEffect { currentLayoutOwner.set(layoutOwner) }
            val measurementModifier = remember(currentLayoutOwner) {
                Modifier.layout { measurable, constraints ->
                    val observedOwner = currentLayoutOwner.get().copy(
                        textLayoutContext = dev.chungjungsoo.gptmobile.data.diagnostics.TextLayoutDiagnosticContext(
                            constraints.minWidth,
                            constraints.maxWidth,
                            constraints.minHeight,
                            constraints.maxHeight,
                            density,
                            fontScale,
                            layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                        )
                    )
                    val measured = CombinedOperationTrace.measure("text_measure", observedOwner) { measurable.measure(constraints) }
                    layout(measured.width, measured.height) {
                        CombinedOperationTrace.measure("text_layout", observedOwner) { measured.placeRelative(0, 0) }
                    }
                }
            }

            Box(Modifier.heightIn(min = if (awaitingContent) minimumPendingHeight else 0.dp), propagateMinConstraints = true) {
                val hidePendingCitations = LocalInlineCitationsEnabled.current
                if (formattingFailed || parserTimedOut || parserFailed) {
                    val fallbackContent = remember(content, streaming, hidePendingCitations) {
                        val source = LegacyImageProjection.readable(dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(content), streaming)
                        if (streaming) AnswerDatasetProjection.streamingPreview(UiDemoProjection.readable(source, pending = true), VISUAL_PENDING) else AnswerDatasetProjection.markdown(UiDemoProjection.readable(if (hidePendingCitations) answerWithoutSourceLists(source) else source))
                    }
                    val fallbackSource = rememberPrivacyProtectedText(remember(fallbackContent) { AnnotatedString(fallbackContent) }, sourceText = fallbackContent)
                    val fallbackPages = remember(fallbackContent) { paragraphPageRanges(fallbackContent) }
                    var visibleFallbackPages by remember(contentIdentity, completeContent) { mutableIntStateOf(if (completeContent) fallbackPages.size else 1) }
                    Column(modifier) {
                        fallbackPages.take(if (completeContent) fallbackPages.size else visibleFallbackPages).forEachIndexed { index, range ->
                            val page = remember(fallbackSource, range) { fallbackSource.subSequence(range.first, range.last + 1) }
                            // A fallback page only establishes drawing that exact page; it
                            // cannot acknowledge the whole report or an older prepared tree.
                            val pageDigest = remember(page.text) { dev.chungjungsoo.gptmobile.data.research.researchHash(page.text) }
                            val fallbackContentDrawn = contentDrawCallback(outputTrace, pageDigest, onContentDrawn)
                            val ghost = rememberGhostText(range.first, range.last + 1)
                            MarkdownResponsePage({ base -> if (base == 0) "fallback:$index" else "fallback:$index:$base" }, page, answerBodyStyle()) { marked, ink, reportInk ->
                                Text(
                                    marked,
                                    onTextLayout = {
                                        ghost.layout(it)
                                        reportInk(it)
                                    },
                                    style = answerBodyStyle(),
                                    color = normalTextColor,
                                    modifier = fallbackContentDrawn.bounds.then(ink).then(ghost.modifier).drawWithContent {
                                        drawContent()
                                        if (size.width > 0 && size.height > 0 && page.isNotBlank()) fallbackContentDrawn()
                                    }
                                )
                            }
                        }
                        if (!completeContent && visibleFallbackPages < fallbackPages.size) {
                            TextButton(onClick = { visibleFallbackPages++ }) { Text("Show more text · ${fallbackPages.size - visibleFallbackPages} sections remaining") }
                        }
                        Text("Formatting unavailable. Your response is preserved.", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        TextButton(onClick = { formattingAttempt++ }) { Text(stringResource(R.string.chat_retry_formatting)) }
                    }
                } else {
                    Column {
                        // Completion must not replace an already visible preview with
                        // an empty Markdown tree while final formatting catches up.
                        if (awaitingContent && (streaming || livePreview || previewWhileFormatting) && content.isNotBlank()) {
                            // Show the current display text while the Markdown parser prepares
                            // the same snapshot. Never display provider reasoning here.
                            val visible = remember(content, hidePendingCitations) {
                                val source = LegacyImageProjection.readable(dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(content), pending = true)
                                val previewBody = if (hidePendingCitations) answerWithoutSourceLists(source) else source
                                AnswerDatasetProjection.streamingPreview(UiDemoProjection.readable(previewBody, pending = true), VISUAL_PENDING)
                            }
                            val plain = rememberPrivacyProtectedText(
                                remember(visible) { AnnotatedString(visible) },
                                sourceText = visible
                            )
                            val drawn = contentDrawCallback(
                                outputTrace.takeIf { visible == content },
                                remember(visible) { dev.chungjungsoo.gptmobile.data.research.researchHash(visible) },
                                null
                            )
                            val ghost = rememberGhostText(0, visible.length)
                            Text(
                                plain,
                                onTextLayout = ghost.layout,
                                style = answerBodyStyle(),
                                color = normalTextColor,
                                // Match the prepared renderer's leading block spacer and paragraph gap.
                                modifier = modifier.padding(top = markdownPadding().block, bottom = readingParagraphGap()).then(drawn.bounds).then(ghost.modifier).drawWithContent {
                                    drawContent()
                                    if (size.width > 0 && size.height > 0 && visible.isNotBlank()) drawn()
                                }
                            )
                        } else {
                            if (awaitingContent && formattingProgress.isNotEmpty()) {
                                Text(
                                    "$formattingProgress · ${content.length} characters received",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            Markdown(
                                markdownState = markdownState,
                                inlineContent = markdownInlineContent(inlineContent),
                                annotator = annotator,
                                components = components,
                                typography = markdownTextStyle,
                                animations = animations,
                                modifier = modifier.then(measurementModifier).then(contentDrawn.bounds).drawWithContent {
                                    drawContent()
                                    if (size.width > 0 && size.height > 0 && interactionOwner.accepts(renderedDigest) && !awaitingContent && parserState is MarkdownParseState.Success && combinedMarkdown.isNotBlank()) {
                                        contentDrawn()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun streamVisibleMarkdownTokenText(
    type: IElementType,
    rawText: String
): String? = when (type) {
    MarkdownTokenTypes.TEXT -> rawText
    MarkdownTokenTypes.SINGLE_QUOTE -> "'"
    MarkdownTokenTypes.DOUBLE_QUOTE -> "\""
    MarkdownTokenTypes.LPAREN -> "("
    MarkdownTokenTypes.RPAREN -> ")"
    MarkdownTokenTypes.LBRACKET -> "["
    MarkdownTokenTypes.RBRACKET -> "]"
    MarkdownTokenTypes.COLON -> ":"
    MarkdownTokenTypes.EXCLAMATION_MARK -> "!"
    MarkdownTokenTypes.BACKTICK -> "`"
    else -> null
}

@Composable
private fun CodeBlockWithCopy(
    code: String,
    language: String?,
    onCopyCode: (String) -> Unit,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    text = language?.trim()?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.code),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SaveAnswerText("Save", "code.txt", "text/plain", code)
                TextButton(
                    modifier = Modifier.heightIn(min = 32.dp),
                    onClick = { onCopyCode(code) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = stringResource(R.string.copy_code),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun HighlightedCodeContent(
    code: String,
    language: String?,
    style: TextStyle,
    isDarkTheme: Boolean,
    sourceOffset: Int,
    sourceEnd: Int
) {
    val cacheKey = remember(isDarkTheme, language, code) { "$isDarkTheme:$language:$code" }
    val cacheAllowed = LocalPrivacyProtectedValues.current.isEmpty() && chatRenderCacheRetentionAllowed()
    val (cached, generation) = synchronized(codeHighlightCacheLock) {
        (if (cacheAllowed) codeHighlightCache.get(cacheKey) else null) to codeHighlightGeneration
    }

    val highlightedCode by key(cacheKey, cacheAllowed) {
        produceState(initialValue = cached ?: AnnotatedString(code), key1 = cacheKey) {
            if (cached == null) {
                val result = withContext(Dispatchers.Default) {
                    // Builders are mutable: never share one across parallel code blocks.
                    if (code.length > 128 * 1024) {
                        AnnotatedString(code)
                    } else {
                        buildHighlightedAnnotatedString(code, language, Highlights.Builder().theme(SyntaxThemes.atom(isDarkTheme)))
                    }
                }
                if (cacheAllowed && code.length <= 128 * 1024) {
                    synchronized(codeHighlightCacheLock) {
                        if (generation == codeHighlightGeneration && chatRenderCacheRetentionAllowed()) codeHighlightCache.put(cacheKey, result)
                    }
                }
                value = result
            }
        }
    }

    val protectedCode = rememberPrivacyProtectedText(highlightedCode, MaterialTheme.colorScheme.surfaceContainerLow, sourceText = code)
    val ghost = rememberGhostText(sourceOffset, sourceEnd)
    MarkdownResponsePage({ base -> "code:${base + sourceOffset}" }, protectedCode, style) { marked, ink, reportInk ->
        Text(
            text = marked,
            onTextLayout = {
                ghost.layout(it)
                reportInk(it)
            },
            style = style,
            softWrap = false,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .then(ink)
                .then(ghost.modifier)
        )
    }
}

private fun buildHighlightedAnnotatedString(
    code: String,
    language: String?,
    highlightsBuilder: Highlights.Builder
): AnnotatedString {
    val syntaxLanguage = language?.let { SyntaxLanguage.getByName(it) }
    val codeHighlights = highlightsBuilder
        .code(code)
        .let { if (syntaxLanguage != null) it.language(syntaxLanguage) else it }
        .build()
        .getHighlights()

    return AnnotatedString.Builder(code).apply {
        codeHighlights.forEach { highlight ->
            val spanStyle = when (highlight) {
                is ColorHighlight -> SpanStyle(color = androidx.compose.ui.graphics.Color(highlight.rgb).copy(alpha = 1f))
                is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
            }
            addStyle(
                style = spanStyle,
                start = highlight.location.start,
                end = highlight.location.end
            )
        }
    }.toAnnotatedString()
}

private fun appendTextWithInlineMath(
    builder: androidx.compose.ui.text.AnnotatedString.Builder,
    text: String,
    inlineMathByPlaceholder: Map<String, InlineMathToken>,
    onTextAppended: ((Int, Int, Int) -> Unit)? = null
) {
    fun appendPlain(start: Int, end: Int) {
        val outputStart = builder.length
        builder.append(text.substring(start, end))
        onTextAppended?.invoke(start, end, outputStart)
    }
    var cursor = 0
    while (cursor < text.length) {
        val nextToken = inlineMathByPlaceholder.keys
            .mapNotNull { placeholder ->
                val start = text.indexOf(placeholder, cursor)
                if (start == -1) null else placeholder to start
            }
            .minByOrNull { it.second }

        if (nextToken == null) {
            appendPlain(cursor, text.length)
            return
        }

        val (placeholder, start) = nextToken
        if (start > cursor) {
            appendPlain(cursor, start)
        }
        builder.appendInlineContent(placeholder, "[math]")
        cursor = start + placeholder.length
    }
}

private fun inlineMathWidth(tex: String) = (tex.length.coerceIn(2, 24) * 0.55f).em

private fun inlineMathHeight(tex: String) = when {
    tex.containsDisplaySizedMath() -> 3.2.em
    tex.containsSuperscriptOrSubscriptMath() -> 2.1.em
    else -> 1.6.em
}

private fun resolveDisplayMathParagraph(
    paragraphText: String,
    displayMathByPlaceholder: Map<String, ChatMarkdownBlock.DisplayMath>
): List<ChatMarkdownBlock.DisplayMath>? {
    if (paragraphText.isEmpty()) return null

    val placeholders = displayMathByPlaceholder.keys
        .filter(paragraphText::contains)
    if (placeholders.isEmpty()) return null

    val nonPlaceholderText = placeholders.fold(paragraphText) { current, placeholder ->
        current.replace(placeholder, " ")
    }
    if (nonPlaceholderText.isNotBlank()) return null

    return placeholders.mapNotNull(displayMathByPlaceholder::get)
}

private fun String.containsDisplaySizedMath(): Boolean = listOf(
    "\\frac",
    "\\dfrac",
    "\\tfrac",
    "\\sum",
    "\\prod",
    "\\int",
    "\\oint",
    "\\lim",
    "\\begin",
    "\\left",
    "\\right",
    "\\over"
).any(::contains)

private fun String.containsSuperscriptOrSubscriptMath(): Boolean = contains('^') || contains('_')

internal fun buildCombinedMarkdown(
    blocks: List<ChatMarkdownBlock>,
    nonce: String = DISPLAY_MATH_PLACEHOLDER_TEST_NONCE,
    onMarkdownBlock: ((Int, Int) -> Unit)? = null
): String = buildString {
    var displayMathIndex = 0
    blocks.forEachIndexed { blockIndex, block ->
        when (block) {
            is ChatMarkdownBlock.Markdown -> {
                onMarkdownBlock?.invoke(blockIndex, length)
                append(block.content)
            }

            is ChatMarkdownBlock.DisplayMath -> appendDisplayMathPlaceholder(
                createDisplayMathPlaceholder(displayMathIndex++, nonce)
            )
        }
    }
}

private fun StringBuilder.appendDisplayMathPlaceholder(placeholder: String) {
    val linePrefix = currentLinePrefix().orEmpty()
    if (!isEmpty() && !endsWithBlankLine()) {
        if (last() != '\n') {
            appendLine()
        }
        appendLine()
    }
    if (linePrefix.isNotEmpty()) {
        append(linePrefix)
    }
    append(placeholder)
    appendLine()
    appendLine()
}

private fun StringBuilder.endsWithBlankLine(): Boolean = length >= 2 && this[length - 1] == '\n' && this[length - 2] == '\n'

private fun StringBuilder.currentLinePrefix(): String? {
    val lineStart = lastIndexOf('\n').let { if (it == -1) 0 else it + 1 }
    if (lineStart == length) return ""

    val currentLine = substring(lineStart, length)
    return currentLine.takeIf { line ->
        line.all { character ->
            character == ' ' || character == '\t' || character == '>'
        }
    }
}

private fun createDisplayMathPlaceholder(
    index: Int,
    nonce: String
): String = "\uE000$DISPLAY_MATH_PLACEHOLDER_PREFIX${nonce}_$index$DISPLAY_MATH_PLACEHOLDER_SUFFIX\uE001"

@Composable
private fun answerBodyStyle(): TextStyle {
    val base = MaterialTheme.typography.bodyMedium
    val reading = LocalReadingComfort.current
    val scale = LocalAnswerTextScale.current
    return base.copy(
        fontSize = reading.size.bodySp.sp * scale,
        lineHeight = (reading.size.lineSp + reading.lineHeightAdjustment.coerceIn(-2, 8)).sp * scale,
        fontWeight = FontWeight.Normal
    )
}

@Composable
private fun chatMarkdownTypography(proseColor: Color? = null, linkColor: Color? = null) = run {
    val typography = MaterialTheme.typography
    val body = answerBodyStyle().let { if (proseColor != null) it.copy(color = proseColor) else it }
    val colors = MaterialTheme.colorScheme
    val localStyle = androidx.compose.material3.LocalTextStyle.current
    // Resolve composable defaults before entering remember's non-composable calculation.
    val defaultLink = markdownTypography().textLink
    val textLink = if (linkColor == null) {
        defaultLink
    } else {
        TextLinkStyles(
            style = (defaultLink.style ?: SpanStyle()).copy(color = linkColor),
            focusedStyle = defaultLink.focusedStyle,
            hoveredStyle = defaultLink.hoveredStyle,
            pressedStyle = defaultLink.pressedStyle
        )
    }
    val resolved = markdownTypography(
        h1 = typography.headlineMedium.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, color = proseColor ?: Color.Unspecified),
        h2 = typography.headlineSmall.copy(fontSize = 21.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold, color = proseColor ?: Color.Unspecified),
        h3 = typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = proseColor ?: Color.Unspecified),
        h4 = typography.titleMedium.copy(color = proseColor ?: Color.Unspecified),
        h5 = typography.titleSmall.copy(color = proseColor ?: Color.Unspecified),
        h6 = typography.labelLarge.copy(color = proseColor ?: Color.Unspecified),
        text = body,
        paragraph = body,
        ordered = body,
        bullet = body,
        list = body,
        textLink = textLink
    )
    remember(typography, body, colors, localStyle, proseColor, linkColor) { resolved }
}

/** One receipt per visible composition. No article text or URL enters the trace. */
@Composable
private fun editorialDrawModifier(kind: String, offset: Int): Modifier {
    val run = LocalEditorialRun.current ?: return Modifier
    val log = dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
    if (log.privateSessionActive) return Modifier
    val observer = remember(run, kind, offset) {
        val render = UUID.randomUUID()
        PhotoDeliveryObservation { event ->
            if (!log.privateSessionActive && event == "PREVIEW_DRAWN_IN_VIEWPORT") {
                log.record("EDITORIAL_UI", "BLOCK_DRAWN_IN_VIEWPORT · run=$run · kind=$kind · offset=$offset · render=$render")
            }
        }
    }
    return Modifier.onGloballyPositioned { coordinates ->
        if (coordinates.isAttached) {
            val bounds = coordinates.boundsInWindow()
            observer.positioned(coordinates.size.width, coordinates.size.height, bounds.width, bounds.height)
        } else {
            observer.positioned(0, 0, 0f, 0f)
        }
    }.drawWithContent {
        drawContent()
        if (size.width > 0f && size.height > 0f) observer.drawn()
    }
}

/** Reuse the original AST cells so inline links, privacy and selection keep their offsets. */
@Composable
private fun EditorialRows(
    content: String,
    rows: List<List<org.intellij.markdown.ast.ASTNode>>,
    visible: Int,
    annotator: MarkdownAnnotator,
    accent: Color
) {
    val headers = rows.first()
    val first = headers.first()
    val timeline = MarkdownPresentationPolicy.timelineHeader(content.substring(first.startOffset, first.endOffset))
    var reversed by remember(first.startOffset) { mutableStateOf(false) }
    val displayed = remember(rows, timeline, reversed, visible) {
        val body = rows.subList(1, rows.size)
        (if (timeline && reversed) body.asReversed() else body).take(visible)
    }
    val value = answerBodyStyle().let { style -> LocalPreviewSummaryInk.current?.let { style.copy(color = it) } ?: style }
    val label = value.copy(fontWeight = FontWeight.SemiBold, color = LocalPreviewSummaryInk.current ?: accent)
    val headerStyle = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = accent.copy(alpha = 0.055f),
        contentColor = androidx.compose.material3.LocalContentColor.current
    ) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics { heading() },
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                headers.forEach { header ->
                    Box(Modifier.weight(1f)) { DefaultParagraph(content, header, headerStyle, annotator, compact = true) }
                }
            }
            displayed.forEachIndexed { index, cells ->
                val row = cells.first().startOffset
                val kind = if (timeline) "TIMELINE" else "FACT"
                key(row) {
                    if (!timeline || index == 0) HorizontalDivider(color = accent.copy(alpha = 0.16f))
                    val marker = if (timeline) {
                        Modifier.timelineMarker(accent, first = index == 0, last = index == displayed.lastIndex)
                    } else {
                        Modifier
                    }
                    Column(
                        Modifier.fillMaxWidth().then(editorialDrawModifier(kind, row)).then(marker).padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        DefaultParagraph(content, cells.first(), label, annotator, compact = true)
                        DefaultParagraph(content, cells[1], value, annotator, compact = true)
                        if (cells.size == 3) DefaultParagraph(content, cells[2], headerStyle, annotator, compact = true)
                    }
                }
            }
            if (timeline && displayed.size > 1) {
                TextButton(onClick = { reversed = !reversed }) {
                    Text(if (reversed) "Restore timeline order" else "Reverse timeline order", color = accent)
                }
            }
        }
    }
}

/** Draw the timeline outside the text so selection and screen readers receive only the actual date. */
private fun Modifier.timelineMarker(accent: Color, first: Boolean, last: Boolean): Modifier = drawBehind {
    val inset = 5.dp.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - inset else inset
    val y = minOf(size.height / 2f, 12.dp.toPx() + 11.sp.toPx())
    val line = accent.copy(alpha = 0.28f)
    if (!first) drawLine(line, Offset(x, 0f), Offset(x, y), 1.5.dp.toPx())
    if (!last) drawLine(line, Offset(x, y), Offset(x, size.height), 1.5.dp.toPx())
    drawCircle(accent, 3.5.dp.toPx(), Offset(x, y))
}.padding(start = 18.dp)

@Composable
private fun MeasuredMarkdownHeading(
    model: com.mikepenz.markdown.compose.components.MarkdownComponentModel,
    style: TextStyle,
    annotator: MarkdownAnnotator,
    contentType: IElementType = MarkdownTokenTypes.ATX_CONTENT
) {
    val node = model.node.children.firstOrNull { it.type == contentType } ?: model.node
    val accent = LocalResearchAccent.current
    val headingStyle = when {
        accent == null -> style
        style == model.typography.h1 -> style.copy(fontSize = 25.sp, lineHeight = 32.sp)
        style == model.typography.h3 -> style.copy(fontSize = 19.sp, lineHeight = 27.sp, color = accent)
        else -> style.copy(color = accent)
    }
    Column(Modifier.semantics { heading() }.padding(top = if (model.node.startOffset > 0) 10.dp else 0.dp, bottom = 2.dp)) {
        DefaultParagraph(model.content, node, headingStyle, annotator, lineOffset = model.node.startOffset)
    }
}

@Composable
private fun readingParagraphGap(): Dp = LocalReadingComfort.current.paragraphGapDp.coerceIn(0, 16).dp

@Composable
private fun DefaultParagraph(
    content: String,
    node: org.intellij.markdown.ast.ASTNode,
    style: TextStyle,
    annotator: MarkdownAnnotator,
    lineOffset: Int = node.startOffset,
    plainTextAllowed: Boolean = false,
    compact: Boolean = false
) {
    val completeContent = LocalCompleteMarkdownContent.current
    val linkStyle = LocalMarkdownTypography.current.textLink
    val inlineCodeStyle = LocalMarkdownTypography.current.inlineCode.toSpanStyle()
    val referenceHandler = LocalReferenceLinkHandler.current
    val uriHandler = LocalUriHandler.current
    val settings = annotatorSettings(
        linkStyle,
        inlineCodeStyle,
        annotator,
        referenceHandler,
        uriHandler,
        null
    )
    // The renderer rebuilds annotations on every composition. Retain settled
    // paragraphs, and do not hand a pathological unbroken answer to one layout.
    // annotatorSettings creates a new identity on every composition; key this
    // cache by its actual inputs so unrelated updates do not rebuild spans.
    val literal = remember(content, node, plainTextAllowed) { if (plainTextAllowed) literalMarkdownParagraph(content, node) else null }
    val annotated = if (literal != null) {
        // Settled plain paragraphs keep the same text/span object when a later
        // paragraph grows. Rich, linked and attributed text retains the full parser.
        remember(literal) { AnnotatedString(literal) }
    } else {
        remember(content, node, style, linkStyle, inlineCodeStyle, annotator, referenceHandler, uriHandler) {
            AnnotatedString.Builder().apply {
                pushStyle(style.toSpanStyle())
                buildMarkdownAnnotatedString(content, node, settings)
                pop()
            }.toAnnotatedString()
        }
    }
    val protectedAnnotated = rememberPrivacyProtectedText(annotated, sourceText = content)
    val inlineCitationsEnabled = LocalInlineCitationsEnabled.current &&
        !LocalPrivateChat.current &&
        LocalResponseHighlights.current?.editing != true
    val containsImage = remember(node) {
        fun hasImage(current: org.intellij.markdown.ast.ASTNode): Boolean =
            current.type == org.intellij.markdown.MarkdownElementTypes.IMAGE || current.children.any(::hasImage)
        hasImage(node)
    }
    val pages = remember(protectedAnnotated, containsImage) {
        // Image promotion uses offsets into the complete paragraph. Keep that
        // path intact; ordinary prose retains all inline annotations per page.
        if (containsImage) listOf(0 until protectedAnnotated.length) else paragraphPageRanges(protectedAnnotated)
    }
    var visiblePages by remember(node.startOffset, completeContent) { mutableIntStateOf(if (completeContent) pages.size else 1) }
    val paragraphGap = if (compact) 0.dp else readingParagraphGap()
    Column(Modifier.padding(bottom = paragraphGap)) {
        pages.take(if (completeContent) pages.size else visiblePages).forEachIndexed { index, range ->
            key(index) {
                val page = remember(protectedAnnotated, range) { protectedAnnotated.subSequence(range.first, range.last + 1) }
                val ghost = rememberGhostText(node.startOffset + range.first, node.endOffset - (protectedAnnotated.length - range.last - 1))
                MarkdownResponsePage({ base -> "prose:${base + lineOffset}:$index" }, page, style) { marked, ink, reportInk ->
                    val numbers = remember(marked, inlineCitationsEnabled) {
                        if (inlineCitationsEnabled) numberedCitations(marked) else emptyList()
                    }
                    val citations = remember(marked, inlineCitationsEnabled, containsImage) {
                        if (inlineCitationsEnabled && !containsImage && numbers.isEmpty()) trailingInlineCitations(marked) else null
                    }
                    if (numbers.isNotEmpty()) {
                        // Keep math placeholders and the renderer's image promotion path
                        // while replacing numeric links with the same tap-gated slots as tables.
                        val slots = remember(marked, numbers) { numberedCitationSlots(marked, numbers) }
                        val existing = LocalMarkdownInlineContent.current.inlineContent
                        val merged = remember(existing, slots) { existing + slots.content }
                        androidx.compose.runtime.CompositionLocalProvider(LocalMarkdownInlineContent provides markdownInlineContent(merged)) {
                            MarkdownText(slots.display, node, ink.then(ghost.modifier), style, onTextLayout = { result, _ ->
                                ghost.layout(result)
                                reportInk(result)
                            }, sourceContent = content)
                        }
                    } else if (citations == null) {
                        MarkdownText(marked, node, ink.then(ghost.modifier), style, onTextLayout = { result, _ ->
                            ghost.layout(result)
                            reportInk(result)
                        }, sourceContent = content)
                    } else {
                        InlineCitationText(marked, citations, ink.then(ghost.modifier), style) { result ->
                            ghost.layout(result)
                            reportInk(result)
                        }
                    }
                }
            }
        }
        if (!completeContent && visiblePages < pages.size) {
            TextButton(onClick = { visiblePages++ }) {
                Text("Show more text · ${pages.size - visiblePages} sections remaining")
            }
        }
    }
}

private fun extractNodeText(
    content: String,
    node: org.intellij.markdown.ast.ASTNode
): String = content.substring(node.startOffset, node.endOffset)

@Composable
private fun ChatArtifact(
    title: String,
    code: String,
    identity: Any,
    offset: Int,
    mayShare: Boolean,
    protectedContent: Boolean,
    copy: (String) -> Unit,
    incomplete: Boolean = false,
    openFirst: Boolean = false
) {
    if (protectedContent) {
        Text("Preview hidden for protected content.")
        return
    }
    val host = LocalUiDemoHost.current
    val allowed = mayShare && host != null && !host.privateMode && !host.saved && !LocalPrivateChat.current
    val composer = LocalArtifactComposer.current?.takeIf { allowed }
    val history = LocalUiDemoSession.current?.artifacts
    val edits = remember(history, identity, offset, code, allowed) {
        if (allowed && code.length <= dev.chungjungsoo.gptmobile.ui.component.MAX_ARTIFACT_CHARS) {
            history?.open("$identity:$offset", code)
        } else {
            null
        }
    }
    SandboxedArtifactView(
        title = title,
        content = code,
        edits = edits,
        onCopy = copy.takeIf { allowed },
        onAsk = composer?.let { input ->
            { prompt ->
                if (input.text.isNotEmpty()) {
                    false
                } else {
                    input.appendChartQuestion(prompt)
                    true
                }
            }
        },
        allowExport = allowed,
        incomplete = incomplete || host?.complete == false,
        openFirst = openFirst
    )
}
