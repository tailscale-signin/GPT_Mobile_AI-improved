package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.conversation.highlightEditIndex
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistantChronologicalContent
import dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedOriginalSourceReader
import dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedWordingPresentation
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalResponseHighlights
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUiDemoHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.MessageFileThumbnailRow
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseActionHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.UiDemoHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatRenderCacheRetentionAllowed
import dev.chungjungsoo.gptmobile.presentation.ui.chat.friendlyToolActivity
import dev.chungjungsoo.gptmobile.presentation.ui.voice.SavedSpokenHighlights
import dev.chungjungsoo.gptmobile.util.SafeClipboard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FavoriteCopyButton(onCopy: (markdown: Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("favorite_copy")) {
            Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy_text), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Plain text") }, onClick = {
                open = false
                onCopy(false)
            })
            DropdownMenuItem(text = { Text("Markdown") }, onClick = {
                open = false
                onCopy(true)
            })
        }
    }
}

internal suspend fun copyFavorite(context: android.content.Context, presentation: FavoritePresentation, voice: FavoriteVoiceDetails?, markdown: Boolean) {
    val text = withContext(Dispatchers.Default) { favoriteCopyText(presentation, voice, markdown) }
    if (text.isNotBlank()) SafeClipboard.copy(context, text, if (markdown) "Markdown" else "Plain text")
}

@Composable
internal fun FavoriteReplyContent(
    message: MessageV2,
    persistent: Boolean,
    tools: List<ToolEvent>,
    startHighlight: Boolean,
    startTools: Boolean,
    settings: AppFeatureSettings,
    originalSource: CombinedOriginalSourceReader?,
    loadCombinedBlocks: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>,
    initialIsolationColor: Int? = null,
    voiceDetails: FavoriteVoiceDetails? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val presentation = rememberFavoritePresentation(message, settings)
    val actions = remember(presentation, voiceDetails, originalSource) { presentation.actions(voiceDetails, originalSource) }
    val protectedValues = remember(message) { message.effectivePrivacyProtectedValues() }
    val identity = message.favoriteResponseIdentity()
    val scroll = rememberScrollState()
    var showTools by rememberSaveable(identity) { mutableStateOf(startTools) }
    ResponseActionHost(
        identity = identity,
        highlightRunId = message.effectiveRunId(),
        highlightEditIndex = message.highlightEditIndex(),
        actions = emptyList(),
        persistentChatId = message.chatId.takeIf {
            persistent && it > 0 && message.id > 0 && protectedValues.isEmpty() && chatRenderCacheRetentionAllowed()
        },
        allowHighlight = actions.highlight,
        startHighlight = startHighlight,
        initialIsolationColor = initialIsolationColor,
        pinnedTools = {
            if (actions.copy) {
                FavoriteCopyButton { markdown -> scope.launch { copyFavorite(context, presentation, voiceDetails, markdown) } }
            }
            FilledTonalIconToggleButton(
                checked = showTools,
                onCheckedChange = { visible ->
                    showTools = visible
                    if (visible) scope.launch { scroll.animateScrollTo(0) }
                },
                modifier = Modifier.testTag("favorite_tool_highlighter")
            ) {
                Icon(Icons.Rounded.Build, stringResource(if (showTools) R.string.highlighter_hide_activity else R.string.highlighter_tool_activity))
            }
        }
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp)) {
            if (showTools) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(stringResource(R.string.highlighter_tool_activity), style = MaterialTheme.typography.titleSmall)
                        if (tools.isEmpty()) Text("No recorded tools for this reply.")
                        // Never expose raw arguments, credentials or result payloads in a saved card.
                        tools.forEach { event ->
                            val status = if (event.isError) {
                                "Failed"
                            } else if (event.completedAt != null) {
                                "Completed"
                            } else {
                                "Recorded"
                            }
                            Text("${friendlyToolActivity(event.toolName)} · $status", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(
                LocalUiDemoHost provides UiDemoHost(eligible = false, complete = message.isFavorite && message.platformType != null, privateMode = !persistent, saved = true)
            ) {
                if (actions.highlight || actions.copy || presentation.progressOnly) {
                    FavoriteAnswer(message, presentation, settings, identity, protectedValues, originalSource, loadCombinedBlocks, voiceDetails)
                } else if (message.attachments.isEmpty()) {
                    Text(
                        stringResource(R.string.favorite_no_readable_text),
                        modifier = Modifier.testTag("favorite_empty_reply"),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MessageFileThumbnailRow(
                    files = message.attachments,
                    modifier = Modifier.padding(vertical = 8.dp),
                    usePrimaryColors = false
                )
            }
        }
    }
}

@Composable
internal fun FavoriteCardPreview(
    message: MessageV2,
    highlights: FavoriteHighlights? = null,
    onIsolate: ((Int) -> Unit)? = null,
    settings: AppFeatureSettings = AppFeatureSettings(),
    load: suspend (MessageV2) -> FavoritePreview?
) {
    val summary = highlights ?: rememberFavoriteHighlights(listOf(message), load)[message.id]
    val preview = summary?.preview
    var snippet by remember(message) { mutableStateOf(favoriteSnippet(message.content)) }
    LaunchedEffect(message) {
        snippet = withContext(Dispatchers.Default) { favoritePlainText(favoriteSnippet(message.content, limit = 18000)) }
    }
    if (preview == null) {
        Text(snippet.ifBlank { "Open saved reply" }, style = MaterialTheme.typography.bodyLarge, maxLines = 5, overflow = TextOverflow.Ellipsis)
    } else {
        FavoriteHighlightedPreview(preview, settings, onIsolate, summary.voiceDetails)
    }
}

@Composable
private fun FavoriteHighlightedPreview(message: MessageV2, settings: AppFeatureSettings, onIsolate: ((Int) -> Unit)?, voiceDetails: FavoriteVoiceDetails?) {
    val protectedValues = remember(message) { message.effectivePrivacyProtectedValues() }
    val identity = message.favoriteResponseIdentity()
    ResponseActionHost(
        identity = identity,
        highlightRunId = message.effectiveRunId(),
        highlightEditIndex = message.highlightEditIndex(),
        actions = emptyList(),
        persistentChatId = message.chatId.takeIf { it > 0 && message.id > 0 && protectedValues.isEmpty() && chatRenderCacheRetentionAllowed() },
        allowHighlight = true,
        readOnlyHighlights = true,
        onHighlightTap = onIsolate
    ) {
        // Keep the real paragraph layout for mark offsets. Clip the card, never the source text.
        Column(
            Modifier.fillMaxWidth().heightIn(max = 140.dp).clipToBounds()
                .wrapContentHeight(align = Alignment.Top, unbounded = true)
        ) {
            // Show the same readable demo summary as an unmarked card. Only the reader can open it.
            androidx.compose.runtime.CompositionLocalProvider(
                LocalUiDemoHost provides UiDemoHost(eligible = false, complete = true, privateMode = protectedValues.isNotEmpty())
            ) {
                FavoriteAnswer(message, rememberFavoritePresentation(message, settings), settings, identity, protectedValues, voiceDetails = voiceDetails)
            }
        }
    }
}

@Composable
private fun rememberFavoritePresentation(message: MessageV2, settings: AppFeatureSettings): FavoritePresentation {
    val github = message.chatId in settings.conversationGitHub
    return remember(message, github) { message.favoritePresentation(github) }
}

@Composable
private fun FavoriteAnswer(
    message: MessageV2,
    presentation: FavoritePresentation,
    settings: AppFeatureSettings,
    identity: String,
    protectedValues: List<String>,
    originalSource: CombinedOriginalSourceReader? = null,
    loadCombinedBlocks: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock> = { _, _, _ -> emptyList() },
    voiceDetails: FavoriteVoiceDetails? = null
) {
    // Inline Combined answers retain source lists. Use neutral prose in the saved
    // reader so attribution links do not replace the highlight tap targets.
    val wording = remember(presentation.combined, presentation.manifest) {
        if (presentation.combined && presentation.manifest == null) CombinedWordingPresentation(emptyList(), emptyMap()) else null
    }
    SavedSpokenHighlights(message.effectiveContent(), identity, protectedValues) {
        val details = voiceDetails?.takeUnless { presentation.combined || originalSource != null || message.chatId in settings.conversationGitHub }
        val voiceText = if (details != null && !useOriginalVoiceLayout(details)) details.text else null
        AssistantChronologicalContent(
            timeline = if (voiceText != null) emptyList() else presentation.timeline,
            toolEvents = emptyList(),
            fallbackText = voiceText ?: presentation.text,
            fallbackThoughts = "",
            contentIdentity = identity,
            isLoading = false,
            privacyProtectedValues = protectedValues,
            animateResponse = false,
            debugMode = false,
            debugSettings = settings,
            showReasoning = false,
            expanded = false,
            onExpandedChange = {},
            combinedWording = wording,
            combinedManifest = presentation.manifest,
            originalSource = originalSource,
            loadCombinedBlocks = loadCombinedBlocks
        )
    }
}

/** Retry the other layout only for an unresolved jump. Keep exactly one answer on screen. */
@Composable
internal fun useOriginalVoiceLayout(details: FavoriteVoiceDetails): Boolean {
    val highlights = LocalResponseHighlights.current ?: return false
    if (!details.allowOriginal || highlights.readOnly) return false
    var original by remember(highlights, details) { mutableStateOf(false) }
    val targets = highlights.requestedMarks
    LaunchedEffect(highlights, details, targets, highlights.editing) {
        if (highlights.editing || targets.isEmpty() || targets.any { it.block >= 0 }) return@LaunchedEffect
        // Leave time in the existing bounded jump for the replacement paragraphs to mount.
        delay(1_500L)
        if (highlights.pages.none { page -> page.marks.any { it in targets } }) original = !original
    }
    return original
}
