package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownFrame
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The cache holds at most eight text pages, independent of document size. */
internal class CombinedDocumentPageCache(private val load: suspend (Int, Int) -> List<CombinedDocumentBlock>) {
    private val lock = Mutex()
    private val pages = LinkedHashMap<Int, CombinedDocumentBlock>(8, 0.75f, true)
    internal val retainedCharacters: Int get() = pages.values.sumOf { it.text.length }
    internal val retainedPages: Int get() = pages.size

    suspend fun get(index: Int): CombinedDocumentBlock = lock.withLock {
        pages[index]?.let { return@withLock it }
        val first = index / 4 * 4
        val loaded = load(first, 4)
        require(loaded.size <= 4 && loaded.map { it.sequence } == (first until first + loaded.size).toList()) { "COMBINED_DOCUMENT_PAGE_ORDER" }
        loaded.forEach { pages[it.sequence] = it }
        while (pages.size > 8) pages.remove(pages.keys.first())
        requireNotNull(pages[index]) { "COMBINED_DOCUMENT_PAGE_MISSING" }
    }
}

internal data class InlineDocumentPageKey(val index: Int, val replacement: Long, val frame: CombinedMarkdownFrame, val passageRevision: Long)

/** Composition-local reuse: settled blocks survive an append to another page. */
internal class InlineDocumentPageCache {
    private val lock = Mutex()
    private val pages = LinkedHashMap<InlineDocumentPageKey, CombinedDocumentBlock>(8, 0.75f, true)
    internal val retainedPages: Int get() = pages.size

    suspend fun get(key: InlineDocumentPageKey, load: suspend () -> CombinedDocumentBlock): CombinedDocumentBlock = lock.withLock {
        pages[key]?.let { return@withLock it }
        load().also { block ->
            require(block.sequence == key.index && block.start == key.frame.start) { "INLINE_DOCUMENT_PAGE_IDENTITY" }
            pages[key] = block
            while (pages.size > 8) pages.remove(pages.keys.first())
        }
    }
}

private data class InlineDocumentSnapshot(val text: String, val frames: List<CombinedMarkdownFrame>, val wording: CombinedWordingPresentation?, val replacement: Long, val passageRevision: Long)

private data class DocumentPageState(
    val block: CombinedDocumentBlock? = null,
    val visuals: CombinedDocumentVisuals = CombinedDocumentVisuals(),
    val failed: Boolean = false
)

/** One logical answer, bounded composition and parsing, complete document actions on its bubble. */
@Composable
internal fun BoundedAssistantDocument(
    identity: Any,
    reference: CombinedManifestReference,
    loadBlocks: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>,
    wording: CombinedWordingPresentation?,
    proseColor: Color?,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    articleCards: @Composable (String) -> Unit = {}
) {
    val currentLoader by rememberUpdatedState(loadBlocks)
    val cache = remember(reference) { CombinedDocumentPageCache { first, count -> currentLoader(reference, first, count) } }
    val page = remember<suspend (Int) -> CombinedDocumentBlock>(cache) { { index -> cache.get(index) } }
    val searchTarget = LocalConversationSearchTarget.current
    DocumentViewport(identity, reference.blockCount, wording, proseColor, page, outputTrace?.copy(partId = "${reference.id}:${reference.revisionId}"), articleCards, initialBlock = searchTarget.block.takeIf { searchTarget.documentId == reference.id } ?: 0)
}

/** Contributor tabs share the bounded viewport; only the selected original is read. */
@Composable
internal fun BoundedOriginalAssistantDocument(
    identity: Any,
    reader: CombinedOriginalSourceReader,
    proseColor: Color?,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    articleCards: @Composable (String) -> Unit = {}
) {
    val count by key(reader) { produceState<Int?>(null) { value = reader.count() } }
    val cache = remember(reader) {
        CombinedDocumentPageCache { first, requested ->
            val trace = CombinedOperationTrace.begin("source_tab_load", reader.traceOwner.copy(blockId = "$first:${first + requested}"))
            try {
                reader.pages(first, requested)
            } finally {
                CombinedOperationTrace.end(trace)
            }
        }
    }
    val page = remember<suspend (Int) -> CombinedDocumentBlock>(cache) { { index -> cache.get(index) } }
    val total = count
    if (total == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        key(identity) {
            DocumentViewport(identity, total, null, proseColor, page, outputTrace?.copy(partId = "source:${reader.source.platformUid}:${reader.source.originalDocument?.payloadId}"), articleCards, reader::endTabTransition, initialBlock = LocalConversationSearchTarget.current.let { target -> target.block.takeIf { target.documentId == reader.source.originalDocument?.payloadId } ?: 0 })
        }
    }
}

@Composable
internal fun BoundedInlineAssistantDocument(
    identity: Any,
    text: String,
    wording: CombinedWordingPresentation?,
    proseColor: Color?,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    articleCards: @Composable (String) -> Unit = {},
    streaming: Boolean = false,
    animateStreaming: Boolean = true
) {
    // Keep text and ranges in one committed snapshot. A replacement can shrink the
    // answer; old offsets must never index the newer text while preparation runs.
    val latest by rememberUpdatedState(Triple(text, streaming, wording))
    val cache = remember(identity) { InlineDocumentPageCache() }
    val snapshot by key(identity) {
        produceState<InlineDocumentSnapshot?>(null) {
            var prior: InlineDocumentSnapshot? = null
            snapshotFlow { latest }.presentationSnapshots(streaming = { it.second }, useful = { it.first.isNotBlank() }).prepareConflatedRender { (body, _, presentation) ->
                withContext(Dispatchers.Default) {
                    val replacement = (prior?.replacement ?: 0) + if (prior?.text?.let(body::startsWith) == false) 1 else 0
                    // Compare attribution off the UI thread. A changed full-answer
                    // string or palette does not invalidate unchanged page bytes.
                    val passageRevision = (prior?.passageRevision ?: 0) + if (prior?.wording?.passages != presentation?.passages) 1 else 0
                    InlineDocumentSnapshot(body, inlineAssistantFrames(body), presentation, replacement, passageRevision).also { prior = it }
                }
            }.collect { value = it }
        }
    }
    val ready = snapshot
    if (ready == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        DocumentViewport(identity, ready.frames.size, ready.wording, proseColor, { index ->
            withContext(Dispatchers.Default) {
                val range = ready.frames[index]
                cache.get(InlineDocumentPageKey(index, ready.replacement, range, ready.passageRevision)) {
                    val block = ready.text.substring(range.start, range.end)
                    CombinedDocumentBlock(index, range.start, block, researchHash(block), CombinedDocuments.slicePassages(ready.text, range.start, range.end, ready.wording?.passages.orEmpty()), range.openingFence, range.closingFence, range.tableHeader)
                }
            }
        }, outputTrace, articleCards, streaming = streaming, animateStreaming = animateStreaming, inline = true, pageVersion = { index -> InlineDocumentPageKey(index, ready.replacement, ready.frames[index], ready.passageRevision) })
    }
}

@Composable
private fun DocumentViewport(
    identity: Any,
    count: Int,
    wording: CombinedWordingPresentation?,
    proseColor: Color?,
    page: suspend (Int) -> CombinedDocumentBlock,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner?,
    articleCards: @Composable (String) -> Unit,
    onVisiblePage: (() -> Unit)? = null,
    streaming: Boolean = false,
    animateStreaming: Boolean = false,
    pageVersion: (Int) -> Any = { page },
    initialBlock: Int = 0,
    inline: Boolean = false
) {
    if (count == 0) return
    val highlightBlock = LocalResponseHighlights.current?.requestedBlock
    val viewport = (LocalConfiguration.current.screenHeightDp * 0.7f).coerceAtLeast(240f).dp
    val renderPage: @Composable (Int, androidx.compose.ui.unit.Dp) -> Unit = { index, pendingHeight ->
        val latestPage by rememberUpdatedState(page)
        // Appends to the same inline page keep the existing layout while loading.
        // Replacements, attribution changes and archived revisions still clear it.
        val version = pageVersion(index)
        val owner = remember(version) {
            if (version is InlineDocumentPageKey) version.copy(frame = version.frame.copy(end = version.frame.start)) else version
        }
        val demoHost = LocalUiDemoHost.current
        val resolveInline = inline && !streaming && demoHost?.complete == true && (demoHost.eligible || demoHost.saved)
        val loaded by key(identity, index, owner) {
            produceState(DocumentPageState(), version, resolveInline) {
                value = try {
                    val read = latestPage
                    val block = read(index)
                    val visuals = if (inline && !resolveInline) CombinedDocumentVisuals() else combinedDocumentVisuals(block, count, read)
                    DocumentPageState(block, visuals.copy(syntheticOpening = block.openingFence.isNotEmpty(), syntheticClosing = block.closingFence.isNotEmpty()))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    DocumentPageState(failed = true)
                }
            }
        }
        val block = loaded.block
        when {
            block != null -> {
                if (index == 0 && block.attributionStatus == dev.chungjungsoo.gptmobile.data.agent.CombinedAttributionRecovery.PENDING) {
                    Text("Source attribution is pending. The saved answer is preserved, but its source links could not be reconstructed.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                }
                val prefix = remember(block) { block.openingFence + block.tableHeader }
                val display = remember(block) { prefix + block.text + block.closingFence }
                val presentation = remember(wording, block) {
                    wording?.copy(
                        sources = wording.sources.map { it.copy(content = "") },
                        fullAnswer = display,
                        passages = block.passages.map { passage ->
                            passage.copy(
                                start = passage.start + prefix.length,
                                end = passage.end + prefix.length,
                                links = passage.links.map { it.copy(start = it.start + prefix.length, end = it.end + prefix.length) }
                            )
                        }
                    )
                }
                CompositionLocalProvider(
                    LocalHighlightBlock provides if (count > 1) index else -1,
                    LocalCombinedDocumentVisuals provides loaded.visuals
                ) {
                    ChatMarkdown(adaptiveAnswerLength = if (count == 1) display.length else 1200, content = display, contentIdentity = "$identity:$index", wording = presentation, outputTrace = outputTrace?.copy(partId = "${outputTrace.partId}:block:$index:${block.digest}"), proseColor = proseColor, streaming = streaming && index == count - 1, animateStreaming = animateStreaming, modifier = Modifier.padding(vertical = 8.dp), minimumPendingHeight = pendingHeight, onContentDrawn = onVisiblePage)
                }
                articleCards(block.text)
            }
            loaded.failed -> Text("This part of the saved answer could not be opened.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 12.dp))
            else -> Box(Modifier.fillMaxWidth().height(if (pendingHeight > 0.dp) pendingHeight else 24.dp)) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
    }
    if (inline) {
        // Ordinary assistant prose shares the conversation's vertical scroll.
        // Keep page identities and incremental Markdown preparation without a nested viewport.
        Column(Modifier.fillMaxWidth().testTag("inline_assistant_document")) {
            repeat(count) { index ->
                key(identity, index) {
                    if (count <= 2) {
                        renderPage(index, 0.dp)
                    } else {
                        // Retain geometry while loading or scrolling. No inner scroller and no focus request.
                        VisibleDocumentPage(viewport, reveal = false, materialize = highlightBlock == index) { pendingHeight ->
                            renderPage(index, pendingHeight)
                        }
                    }
                }
            }
        }
    } else {
        // The conversation owns scrolling. Keep off-screen pages as measured
        // placeholders so archived answers do not retain every Markdown tree.
        Column(Modifier.fillMaxWidth().testTag("combined_document")) {
            repeat(count) { index ->
                key(identity, index) {
                    VisibleDocumentPage(
                        viewport,
                        reveal = index == initialBlock && initialBlock in 1 until count,
                        materialize = highlightBlock == index
                    ) { pendingHeight ->
                        renderPage(index, pendingHeight)
                    }
                }
            }
        }
    }
}

/** Retain page height while its content is outside the conversation viewport. */
@Composable
private fun VisibleDocumentPage(
    estimatedHeight: androidx.compose.ui.unit.Dp,
    reveal: Boolean,
    materialize: Boolean,
    content: @Composable (androidx.compose.ui.unit.Dp) -> Unit
) {
    val density = LocalDensity.current
    var visible by remember { mutableStateOf(false) }
    var measuredHeight by remember { mutableStateOf<androidx.compose.ui.unit.Dp?>(null) }
    val requester = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    if (reveal && placed) {
        LaunchedEffect(requester) { requester.bringIntoView() }
    }
    Box(
        Modifier.fillMaxWidth()
            .bringIntoViewRequester(requester)
            .onGloballyPositioned { coordinates ->
                placed = true
                val bounds = coordinates.boundsInWindow()
                visible = bounds.width > 0f && bounds.height > 0f
            }
    ) {
        // A highlight jump scrolls to the measured line itself. Mount its section
        // without starting a competing scroll request for the entire page.
        if (visible || reveal || materialize) {
            // Freeze the placeholder for this visit. Markdown padding must not feed the
            // latest measured height back into the next frame while parsing is pending.
            val pendingHeight = remember(estimatedHeight) { measuredHeight ?: estimatedHeight }
            Column(
                Modifier.fillMaxWidth().onSizeChanged { size ->
                    measuredHeight = with(density) { size.height.toDp() }
                }
            ) { content(pendingHeight) }
        } else {
            Box(Modifier.fillMaxWidth().height(measuredHeight ?: estimatedHeight))
        }
    }
}
