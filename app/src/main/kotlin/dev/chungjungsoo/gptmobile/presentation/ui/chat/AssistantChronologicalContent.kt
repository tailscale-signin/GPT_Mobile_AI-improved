package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.displayResult
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.authorshipOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.responseAuthorshipLabel
import dev.chungjungsoo.gptmobile.data.database.entity.uniformOutputOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.uniformResponseSource
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchResponseBlock
import dev.chungjungsoo.gptmobile.data.research.feature.researchResponseBlocks
import dev.chungjungsoo.gptmobile.presentation.ui.thinking.ThinkingParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PreparedAssistantDisplay(val thinking: String = "", val citationText: String = "", val response: String = "", val outputLineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage? = null, val privacyProtectedValues: List<String> = emptyList(), val streaming: Boolean = false) {
    fun traceOwner(owner: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner?) = owner?.copy(
        origin = outputLineage?.origin ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.UNKNOWN,
        invocationId = outputLineage?.invocationId
    )
}

internal fun prepareAssistantDisplay(raw: String, combined: Boolean, privacyProtectedValues: List<String> = emptyList()): PreparedAssistantDisplay {
    val parsed = ThinkingParser.extractThinking(raw)
    val citationText = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(parsed.response)
    val response = if (combined) citationText else answerWithoutSourceLists(citationText)
    // Subject metadata removal retains a suffix and cannot join disjoint source runs.
    // Trailing-whitespace removal also keeps a prefix. Other source-list cleanup can join
    // characters; without its own map it cannot retain proof.
    val protected = if (response == citationText || response == citationText.trimEnd()) privacyProtectedValuesAfterThinking(raw, parsed.response, privacyProtectedValues) else emptyList()
    return PreparedAssistantDisplay(parsed.thinking.orEmpty(), citationText, response, privacyProtectedValues = protected)
}

private data class PreparedResearchBlocks(
    val response: String,
    val splitParagraphs: Boolean,
    val blocks: List<ResearchResponseBlock>
)

/** One disclosure controls the entire process; response text remains readable while collapsed. */
@Composable
internal fun AssistantChronologicalContent(
    timeline: List<AssistantTimelineItem>,
    toolEvents: List<ToolEvent>,
    fallbackText: String,
    fallbackThoughts: String,
    contentIdentity: Any,
    isLoading: Boolean,
    privacyProtectedValues: List<String> = emptyList(),
    animateResponse: Boolean = true,
    selectedModel: String? = null,
    proseColor: androidx.compose.ui.graphics.Color? = null,
    responseSurface: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.background,
    debugMode: Boolean,
    showExecutionTrace: Boolean = true,
    responseIcon: (@Composable () -> Unit)? = null,
    activityToggleTag: String? = null,
    showHeader: Boolean = true,
    beforeAnswer: @Composable () -> Unit = {},
    debugMemorySources: Map<String, DebugMemorySource> = emptyMap(),
    debugSettings: AppFeatureSettings = AppFeatureSettings(),
    showReasoning: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    isError: Boolean = false,
    outputTrace: dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner? = null,
    articleCards: @Composable () -> Unit = {},
    combinedWording: CombinedWordingPresentation? = null,
    splitForPassageIndicators: Boolean = false,
    passageIndicators: @Composable (String) -> Unit = {},
    combinedManifest: dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference? = null,
    originalSource: CombinedOriginalSourceReader? = null,
    previewSummary: Boolean = false,
    photos: List<AnswerPhotos> = emptyList(),
    photoRow: @Composable (PhotoGroup, Boolean) -> Unit = { _, _ -> },
    loadCombinedBlocks: suspend (dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, Int, Int) -> List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock> = { _, _, _ -> emptyList() }
) {
    val effectiveExecutionTrace = debugMode && showExecutionTrace
    val progressLivesInHeader = LocalChatProgressInHeader.current || LocalUniversalProgressInHeader.current
    val events = remember(toolEvents) { toolEvents.associateBy { it.sequence } }
    val recalledSources = remember(timeline, toolEvents, debugMemorySources, debugMode, debugSettings.debugShowMemoryRecall) {
        if (debugMode && debugSettings.debugShowMemoryRecall) {
            val automaticIds = timeline.flatMap { it.recalledFacts }.map { it.id }
            val toolIds = toolEvents
                .filter { !it.isError && (isMemoryRecallTool(it.toolName) || isMemoryRecallTool(it.modelToolName)) }
                .flatMap { rememberedMemoryIdsFromToolResult(it.displayResult()) }
            (automaticIds + toolIds).distinct().mapNotNull { debugMemorySources[it] }
        } else {
            emptyList()
        }
    }
    val legacy = timeline.isEmpty() || timeline.any { it.type == AssistantTimelineItemType.LEGACY_ORDER }
    val sourceItems = if (!legacy) {
        // Preserve chronological answer fragments in both display modes. Replacing
        // them with the aggregate fallback would reuse the first fragment's state
        // for different content and discard every later prepared fragment.
        if (timeline.none { it.type == AssistantTimelineItemType.TEXT } && fallbackText.isNotBlank()) {
            // A process-only timeline still needs its saved answer. Keep the
            // diagnostic entries and append the fallback as its sole text part.
            timeline + AssistantTimelineItem(AssistantTimelineItemType.TEXT, fallbackText)
        } else {
            timeline
        }
    } else if (!effectiveExecutionTrace) {
        if (fallbackText.isBlank()) emptyList() else listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, fallbackText))
    } else {
        buildList {
            if (fallbackThoughts.isNotBlank()) add(AssistantTimelineItem(AssistantTimelineItemType.THINKING, fallbackThoughts))
            addAll(toolEvents.sortedBy { it.sequence }.map { AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = it.sequence) })
            if (fallbackText.isNotBlank()) add(AssistantTimelineItem(AssistantTimelineItemType.TEXT, fallbackText))
            addAll(timeline.filter { it.type == AssistantTimelineItemType.NOTICE })
        }
    }
    val items = if (effectiveExecutionTrace) sourceItems else sourceItems.filter { it.type == AssistantTimelineItemType.TEXT }
    val totalAnswerLength = maxOf(fallbackText.length, items.sumOf { if (it.type == AssistantTimelineItemType.TEXT) it.content.length else 0 })
    val answerIdentity = AssistantRendererIdentity(
        contentIdentity,
        outputTrace?.runId,
        outputTrace?.fence,
        combinedManifest?.revisionId ?: timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality?.revisionId,
        when {
            originalSource != null -> "source:${originalSource.source.platformUid}:${originalSource.source.originalDocument?.payloadId}"
            combinedManifest != null -> "document:${combinedManifest.id}"
            else -> "inline"
        }
    )
    val numberCitations = LocalInlineCitationsEnabled.current &&
        LocalResponseHighlights.current?.editing != true &&
        !isLoading &&
        combinedWording == null &&
        combinedManifest == null &&
        originalSource == null &&
        !LocalPrivateChat.current &&
        privacyProtectedValues.isEmpty()
    // Prepare all completed fragments in reading order off the UI thread. No mutable
    // numbering state survives a revision, a profile change or a different message.
    val citationItems = remember(sourceItems, numberCitations) {
        if (numberCitations && sourceItems.any { it.type == AssistantTimelineItemType.TEXT && "](" in it.content }) {
            sourceItems.filter { it.type == AssistantTimelineItemType.TEXT }
        } else {
            emptyList()
        }
    }
    val numbered by key(citationItems, debugMode) {
        produceState(emptyList<PreparedAssistantDisplay>()) {
            value = withContext(Dispatchers.Default) {
                val parts = citationItems.map { item ->
                    prepareAssistantDisplay(assistantTextForDisplay(item, debugMode), combined = true).copy(outputLineage = item.outputLineage)
                }
                val numberedParts = numberAnswerFragments(parts.map { it.citationText })
                parts.mapIndexed { index, part -> part.copy(response = numberedParts[index]) }
            }
        }
    }
    val documentSource = originalSource?.source?.responseSource ?: timeline.uniformResponseSource()
    CompositionLocalProvider(
        LocalAnswerSurface provides responseSurface,
        LocalCompleteMarkdownContent provides true,
        LocalPreviewSummaryInk provides proseColor.takeIf { previewSummary }
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            if (showHeader && (responseIcon != null || effectiveExecutionTrace || isLoading && !progressLivesInHeader)) {
                val hasTrace = effectiveExecutionTrace && (timeline.any { it.type != AssistantTimelineItemType.TEXT } || fallbackThoughts.isNotBlank() || toolEvents.isNotEmpty())
                ReplyIconRow(responseIcon, isLoading && !progressLivesInHeader, hasTrace, expanded, onExpandedChange, activityToggleTag)
            }
            if (effectiveExecutionTrace && expanded) {
                sourceItems.responseAuthorshipLabel()?.let { label ->
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            val route = timeline.lastOrNull { it.gatewayRoute != null }?.gatewayRoute
            val executionRequests = timeline.mapNotNull { it.executionRequest }.takeLast(4)
            // Route receipts remain stored and available in explicit diagnostics, not as persistent chat banners.
            if (effectiveExecutionTrace && expanded && (route != null || executionRequests.isNotEmpty())) {
                route?.let {
                    Text(it.explanation(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Selected model: ${it.modelId} · Policy: ${it.policy.title}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(it.toolOwnerExplanation(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                executionRequests.forEach { request ->
                    request.presentation().forEach { detail -> Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            beforeAnswer()
            key(answerIdentity) {
                CompositionLocalProvider(
                    LocalAnswerSource provides documentSource,
                    LocalAnswerOrigin provides timeline.uniformOutputOrigin(),
                    LocalPrivacyProtectedValues provides privacyProtectedValues
                ) {
                    if (originalSource != null) {
                        BoundedOriginalAssistantDocument(answerIdentity, originalSource, proseColor, outputTrace)
                    } else if (combinedManifest != null) {
                        BoundedAssistantDocument(answerIdentity, combinedManifest, loadCombinedBlocks, combinedWording, proseColor, outputTrace, animateResponse)
                    }
                }
            }
            if (combinedManifest == null && originalSource == null && timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality?.status == dev.chungjungsoo.gptmobile.data.agent.CombinedAttributionRecovery.PENDING) {
                Text("Source attribution is pending. The saved answer is preserved, but its source links could not be reconstructed.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            }
            var textPartIndex = 0
            val textParts = if (combinedManifest == null && originalSource == null) sourceItems.count { it.type == AssistantTimelineItemType.TEXT } else 0
            sourceItems.forEachIndexed { index, item ->
                // Retain the source timeline index for diagnostic part IDs while
                // excluding private process entries from the composition entirely.
                if (!effectiveExecutionTrace && item.type != AssistantTimelineItemType.TEXT) return@forEachIndexed
                // Debug visibility can remove process entries before an answer. Keep
                // prepared text and Markdown mounted when its process position changes.
                val rendererIndex = if (item.type == AssistantTimelineItemType.TEXT) textPartIndex++ else index
                key(if (item.type == AssistantTimelineItemType.TEXT) answerIdentity else contentIdentity, rendererIndex, item.type, item.toolSequence) {
                    when (item.type) {
                        AssistantTimelineItemType.THINKING -> if (expanded && showReasoning) {
                            Text(item.content, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        AssistantTimelineItemType.TEXT -> if (combinedManifest == null && originalSource == null) {
                            // Keep text and its protection evidence on the same prepared snapshot.
                            val displayBody = assistantTextForDisplay(item, debugMode)
                            // A terminal status can arrive while the last text is still being
                            // prepared. Publish both together so the last delta keeps its fade.
                            val latestBody = rememberUpdatedState(Triple(displayBody, item.outputLineage, privacyProtectedValues) to isLoading)
                            val ordinaryDisplay by produceState(PreparedAssistantDisplay(), combinedWording != null) {
                                snapshotFlow { latestBody.value }.prepareConflatedRender { (input, live) ->
                                    val (body, lineage, protection) = input
                                    withContext(Dispatchers.Default) { prepareAssistantDisplay(body, combinedWording != null, protection).copy(outputLineage = lineage, streaming = live) }
                                }.collect { value = it }
                            }
                            val preparedDisplay = numbered.getOrNull(rendererIndex) ?: ordinaryDisplay
                            val displayProtection = preparedDisplay.privacyProtectedValues.filter(privacyProtectedValues::contains)
                            // A retained Markdown tree must never acquire a different snapshot's proof.
                            key(displayProtection) {
                                CompositionLocalProvider(
                                    // Only text entries contribute to this ordinal. Debug events
                                    // and tool visibility must not shift saved highlights.
                                    LocalHighlightPart provides rendererIndex,
                                    LocalResponseHighlights provides LocalResponseHighlights.current?.takeIf { ResponseStatusPolicy.permitsHighlight(item) },
                                    LocalAnswerSource provides item.responseSource,
                                    LocalAnswerOrigin provides item.authorshipOrigin(),
                                    LocalPrivacyProtectedValues provides displayProtection
                                ) {
                                    // Retain the previous committed display while the next streamed
                                    // snapshot is prepared. A message key prevents cross-message reuse.
                                    if (effectiveExecutionTrace && expanded && showReasoning && preparedDisplay.thinking.isNotBlank()) {
                                        Text(preparedDisplay.thinking, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                    val citationText = preparedDisplay.citationText
                                    val response = preparedDisplay.response
                                    // Keep ownership attached to the prepared snapshot, including
                                    // when citation/thinking filtering changes its exact bytes.
                                    val preparedTrace = preparedDisplay.traceOwner(outputTrace)
                                    // Photos found after the last passage still belong to it.
                                    val placed = remember(photos, textParts, rendererIndex) {
                                        photos.filter { it.afterParts.coerceAtMost(textParts - 1) == rendererIndex }.map { it.group }
                                    }
                                    if (response.isBlank() && placed.size == 1) photoRow(placed.single(), false)
                                    if (response.isNotBlank()) {
                                        val origin = item.authorshipOrigin()
                                        val diagnosticOrigin = origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR ||
                                            origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.PROGRESS_NOTICE
                                        if (debugMode && diagnosticOrigin) {
                                            val status = remember(citationText) { ResponseStatusPolicy.failureDetail(citationText, "") }
                                            if (status != null) {
                                                val progress = origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.PROGRESS_NOTICE
                                                Text(
                                                    status,
                                                    color = if (progress) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.padding(vertical = 8.dp)
                                                )
                                            }
                                        } else {
                                            val carry = remember { ChatMarkdownCarry() }
                                            if (requiresPagedAssistantResponse(response.length)) {
                                                BoundedInlineAssistantDocument("$answerIdentity:$rendererIndex", response, combinedWording, proseColor, preparedTrace?.copy(partId = "$index"), streaming = preparedDisplay.streaming, animateStreaming = animateResponse, carry = carry)
                                                placed.forEach { photoRow(it, placed.size > 1) }
                                            } else if (placed.isNotEmpty()) {
                                                val live = preparedDisplay.streaming
                                                val layout = remember(response, placed, live) { PhotoPlacement.layout(response, placed, live) }
                                                layout.passages.forEachIndexed { passageIndex, passage ->
                                                    key(passageIndex) {
                                                        val growing = live && passageIndex == layout.passages.lastIndex
                                                        // The first passage keeps the answer's own identity, so adding a row never replays it.
                                                        val identity = "$answerIdentity:$rendererIndex" + if (passageIndex == 0) "" else ":photos:$passageIndex"
                                                        val body: @Composable () -> Unit = {
                                                            CompositionLocalProvider(LocalHighlightStart provides passage.start) {
                                                                ChatMarkdown(adaptiveAnswerLength = totalAnswerLength, wording = combinedWording, outputTrace = preparedTrace?.copy(partId = if (passageIndex == 0) "$index" else "$index:$passageIndex"), proseColor = proseColor, memoryValues = recalledSources.map { it.value }, content = passage.text, contentIdentity = identity, streaming = growing, animateStreaming = growing && animateResponse, previewWhileFormatting = passageIndex > 0, modifier = Modifier.padding(vertical = 8.dp))
                                                            }
                                                            if (!live && splitForPassageIndicators) passageIndicators(passage.text)
                                                        }
                                                        if (rendererIndex == 0 && passageIndex == 0 && !growing && PhotoPlacement.isCompactPortraitLead(passage)) {
                                                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                                                if (maxWidth >= 320.dp && LocalDensity.current.fontScale <= 1.3f) {
                                                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                                                                        Column(Modifier.weight(0.64f)) { body() }
                                                                        Box(Modifier.weight(0.36f)) { photoRow(passage.groups.single(), false) }
                                                                    }
                                                                } else {
                                                                    Column {
                                                                        body()
                                                                        photoRow(passage.groups.single(), false)
                                                                    }
                                                                }
                                                            }
                                                        } else {
                                                            body()
                                                            passage.groups.forEach { photoRow(it, !passage.named) }
                                                        }
                                                    }
                                                }
                                                // Several rows wait for their own sections instead of trailing the text as it grows.
                                                if (!live || placed.size == 1) layout.rest.forEach { photoRow(it, placed.size > 1) }
                                            } else {
                                                val split = !preparedDisplay.streaming && (splitForPassageIndicators || debugSettings.researchFeature.articleCards)
                                                val blocks = if (split) {
                                                    val prepared by produceState<PreparedResearchBlocks?>(null, response, splitForPassageIndicators) {
                                                        value = withContext(Dispatchers.Default) {
                                                            PreparedResearchBlocks(response, splitForPassageIndicators, researchResponseBlocks(response, splitParagraphs = splitForPassageIndicators))
                                                        }
                                                    }
                                                    prepared?.takeIf { it.response == response && it.splitParagraphs == splitForPassageIndicators }?.blocks
                                                } else {
                                                    null
                                                }
                                                // A pending citation scan or one unchanged block must not
                                                // unmount the reply and replay it on the last token.
                                                if (blocks == null || blocks.singleOrNull()?.text == response) {
                                                    LiveChatMarkdown(adaptiveAnswerLength = totalAnswerLength, wording = combinedWording, outputTrace = preparedTrace?.copy(partId = "$index"), proseColor = proseColor, memoryValues = recalledSources.map { it.value }, content = response, contentIdentity = "$answerIdentity:$rendererIndex", streaming = preparedDisplay.streaming, animateStreaming = animateResponse, carry = carry, modifier = Modifier.padding(vertical = 8.dp))
                                                    if (blocks != null) passageIndicators(response)
                                                } else {
                                                    // The reader already saw the whole answer. Keep each filtered
                                                    // passage visible while its own Markdown tree is prepared.
                                                    blocks.forEachIndexed { blockIndex, block ->
                                                        CompositionLocalProvider(LocalHighlightStart provides block.sourceStart) {
                                                            ChatMarkdown(adaptiveAnswerLength = totalAnswerLength, wording = combinedWording, outputTrace = preparedTrace?.copy(partId = "$index:$blockIndex"), proseColor = proseColor, memoryValues = recalledSources.map { it.value }, content = block.text, contentIdentity = "$answerIdentity:$rendererIndex:$blockIndex", streaming = false, animateStreaming = false, previewWhileFormatting = true, modifier = Modifier.padding(vertical = 8.dp))
                                                        }
                                                        passageIndicators(block.text)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        AssistantTimelineItemType.TOOL -> if (expanded) {
                            events[item.toolSequence]?.let { event ->
                                InlineExecutionTrace(
                                    listOf(event),
                                    listOf(item),
                                    "$contentIdentity:$index",
                                    debugMode,
                                    remoteDelegation = items.take(index + 1).lastOrNull { it.delegationInvocationId != null }?.delegationRemote == true ||
                                        items.drop(index + 1).firstOrNull { it.delegationInvocationId != null }?.delegationRemote == true,
                                    debugSettings = debugSettings,
                                    debugMemorySources = debugMemorySources
                                )
                            }
                        }
                        AssistantTimelineItemType.NOTICE -> if (item.delegationInvocationId != null) {
                            if (debugMode && expanded) {
                                val reviewer = item.delegationProfile.orEmpty().endsWith(" · Reviewer", true)
                                val visible = if (reviewer) debugSettings.debugShowReviewerTrace else debugSettings.debugShowDelegationTrace
                                if (visible) DebugActivityCard(item.delegationProfile.orEmpty(), item.content, reviewer)
                            }
                        } else if (expanded && !item.statusSummary && !isContextDiagnostic(item.content)) {
                            if (item.recalledFacts.isNotEmpty()) {
                                InlineExecutionTrace(emptyList(), listOf(item), "$contentIdentity:$index", debugMode, debugSettings = debugSettings, debugMemorySources = debugMemorySources)
                            } else if (item.content.isNotBlank()) {
                                Text(item.content, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        AssistantTimelineItemType.LEGACY_ORDER -> Unit
                    }
                }
            }
            if (textParts == 0) photos.forEach { photoRow(it.group, photos.size > 1) }
            // Once per answer. A long answer is split into pages, and none of them owns the source list.
            articleCards()
        }
    }
}

internal fun isContextDiagnostic(value: String): Boolean = value.startsWith("Context estimate:", true) || value.startsWith("Context:", true) || value.startsWith("[telemetry]", true)
