package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.highlightOwner
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistantChronologicalContent
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseActionHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatRenderCacheRetentionAllowed
import dev.chungjungsoo.gptmobile.presentation.ui.chat.friendlyToolActivity
import dev.chungjungsoo.gptmobile.util.SafeClipboard
import kotlinx.coroutines.Dispatchers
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

internal suspend fun copyFavorite(context: android.content.Context, message: MessageV2, markdown: Boolean) {
    val text = withContext(Dispatchers.Default) {
        val source = message.effectiveContent()
        if (markdown) source else favoritePlainText(source)
    }
    SafeClipboard.copy(context, text, if (markdown) "Markdown" else "Plain text")
}

@Composable
internal fun FavoriteReplyContent(message: MessageV2, persistent: Boolean, tools: List<ToolEvent>, startHighlight: Boolean, startTools: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = remember(message) { message.effectiveContent() }
    val protectedValues = remember(message) { message.effectivePrivacyProtectedValues() }
    val identity = "${message.id}:${message.platformType.orEmpty()}:${message.effectiveRunId().orEmpty()}:${message.activeRevisionIndex}:"
    val scroll = rememberScrollState()
    var showTools by rememberSaveable(identity) { mutableStateOf(startTools) }
    ResponseActionHost(
        identity = identity,
        actions = emptyList(),
        persistentChatId = message.chatId.takeIf {
            persistent && it > 0 && message.id > 0 && protectedValues.isEmpty() && chatRenderCacheRetentionAllowed()
        },
        allowHighlight = text.isNotBlank(),
        startHighlight = startHighlight,
        pinnedTools = {
            FavoriteCopyButton { markdown -> scope.launch { copyFavorite(context, message, markdown) } }
            TextButton(onClick = {
                showTools = !showTools
                if (showTools) scope.launch { scroll.animateScrollTo(0) }
            }, modifier = Modifier.testTag("favorite_tool_highlighter")) {
                Text(if (showTools) "Hide tools" else "Highlight tools")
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
                        Text("Tool activity", style = MaterialTheme.typography.titleSmall)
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
            AssistantChronologicalContent(
                timeline = remember(message) { message.effectiveTimeline() },
                toolEvents = emptyList(),
                fallbackText = text,
                fallbackThoughts = "",
                contentIdentity = identity,
                isLoading = false,
                privacyProtectedValues = protectedValues,
                animateResponse = false,
                debugMode = false,
                showReasoning = false,
                expanded = false,
                onExpandedChange = {}
            )
        }
    }
}

@Composable
internal fun FavoriteCardPreview(message: MessageV2, load: suspend (MessageV2) -> FavoritePreview?) {
    val context = LocalContext.current.applicationContext
    var preview by remember(message) { mutableStateOf<FavoritePreview?>(null) }
    var snippet by remember(message) { mutableStateOf(message.content.take(240)) }
    LaunchedEffect(message) {
        // Avoid decoding a complete transcript for every visible card. Only marked replies
        // need the original Markdown layout to position saved ranges correctly.
        snippet = withContext(Dispatchers.Default) { favoritePlainText(message.content.take(240)) }
        if (message.id <= 0 || message.chatId <= 0 || !chatRenderCacheRetentionAllowed()) return@LaunchedEffect
        val hasMarks = withContext(Dispatchers.IO) {
            val owner = highlightOwner("${message.id}:::${message.activeRevisionIndex}:")
            try {
                ResponseHighlightStore(context.noBackupFilesDir, message.chatId, owner).load().isNotEmpty()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        if (hasMarks) {
            preview = load(message)?.takeIf {
                it.persistHighlights &&
                    it.message.activeRevisionIndex == message.activeRevisionIndex &&
                    it.message.effectiveContent().length <= 4096 &&
                    it.message.effectiveTimeline().size <= 32
            }
        }
    }
    val full = preview
    if (full == null) {
        Text(snippet.ifBlank { "Open saved reply" }, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
    } else {
        FavoriteHighlightedPreview(full.message, full.persistHighlights)
    }
}

@Composable
private fun FavoriteHighlightedPreview(message: MessageV2, persistHighlights: Boolean) {
    val protectedValues = remember(message) { message.effectivePrivacyProtectedValues() }
    val identity = "${message.id}:${message.platformType.orEmpty()}:${message.effectiveRunId().orEmpty()}:${message.activeRevisionIndex}:"
    ResponseActionHost(
        identity = identity,
        actions = emptyList(),
        persistentChatId = message.chatId.takeIf { persistHighlights && it > 0 && message.id > 0 && protectedValues.isEmpty() && chatRenderCacheRetentionAllowed() },
        allowHighlight = true,
        readOnlyHighlights = true
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 140.dp).clipToBounds()) {
            AssistantChronologicalContent(
                timeline = remember(message) { message.effectiveTimeline() },
                toolEvents = emptyList(), fallbackText = message.effectiveContent(), fallbackThoughts = "",
                contentIdentity = identity, isLoading = false, privacyProtectedValues = protectedValues,
                animateResponse = false, debugMode = false, showReasoning = false, expanded = false,
                onExpandedChange = {}
            )
        }
    }
}
