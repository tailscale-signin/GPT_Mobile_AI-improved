package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.editSelection
import dev.chungjungsoo.gptmobile.data.conversation.highlightOwner
import dev.chungjungsoo.gptmobile.data.conversation.paintSelection
import dev.chungjungsoo.gptmobile.data.conversation.responsePageKey
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class ResponseHighlights {
    var marks by mutableStateOf(emptyList<ResponseMark>())
    var color by mutableStateOf(0xFFFFD600.toInt())
    var label by mutableStateOf("Yellow")
    var editing by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var error by mutableStateOf<Int?>(null)
    var store by mutableStateOf<ResponseHighlightStore?>(null)
    var save: (List<ResponseMark>) -> Unit = {}
}

private val LocalResponseHighlights = staticCompositionLocalOf<ResponseHighlights?> { null }
private val LocalResponseDocument = staticCompositionLocalOf<String?> { null }

/** A short unclaimed tap toggles actions. Leave long presses, links, scrolling and selection handles to their owners. */
@Composable
internal fun ResponseActionHost(
    identity: Any,
    actions: List<BubbleAction>,
    persistentChatId: Int?,
    allowHighlight: Boolean,
    readOnlyHighlights: Boolean = false,
    startHighlight: Boolean = false,
    pinnedTools: (@Composable () -> Unit)? = null,
    timestamp: String = "",
    showHeader: Boolean = false,
    header: (@Composable () -> Unit)? = null,
    sources: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val reading = LocalReadingComfort.current
    val motion = if (LocalReadingMotionEnabled.current) reading.motion.toolbarMillis else 0
    val palette = MaterialTheme.colorScheme
    val actionTint = remember(palette) {
        val surface = palette.surface
        val tint = palette.primary.copy(alpha = 0.5f).compositeOver(surface)
        composerContrast(tint, surface, 4.5f)
    }
    val enabled = actions.any { it.enabled } || sources != null || header != null
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var revealed by remember(identity, enabled, persistentChatId, allowHighlight) { mutableStateOf(false) }
    val highlights = remember(identity, persistentChatId, allowHighlight) { ResponseHighlights() }
    LaunchedEffect(highlights) {
        if (!allowHighlight) return@LaunchedEffect
        if (persistentChatId == null) {
            highlights.editing = startHighlight
            return@LaunchedEffect
        }
        try {
            val (store, marks) = withContext(Dispatchers.IO) {
                val store = ResponseHighlightStore(context.noBackupFilesDir, persistentChatId, highlightOwner(identity.toString()))
                var marks = store.load()
                if (marks.isEmpty()) {
                    val legacy = ResponseHighlightStore(context.noBackupFilesDir, persistentChatId, identity.toString()).load()
                    if (legacy.isNotEmpty()) {
                        store.save(emptyList(), legacy)
                        ResponseHighlightStore(context.noBackupFilesDir, persistentChatId, identity.toString()).save(legacy, emptyList())
                        marks = legacy
                    }
                }
                store to marks
            }
            highlights.store = store
            highlights.marks = marks
            highlights.editing = startHighlight
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            highlights.error = R.string.response_highlights_load_failed
        }
    }
    highlights.save = save@{ next ->
        if (highlights.saving) return@save
        if (next.size > ResponseHighlightStore.MAX_MARKS) {
            highlights.error = R.string.response_highlights_limit
            return@save
        }
        val before = highlights.marks
        highlights.saving = true
        scope.launch {
            try {
                if (persistentChatId != null) {
                    val store = checkNotNull(highlights.store)
                    withContext(Dispatchers.IO) {
                        check(chatRenderCacheRetentionAllowed())
                        store.save(before, next)
                    }
                }
                highlights.marks = next
                highlights.error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                highlights.error = R.string.response_highlights_save_failed
            } finally {
                highlights.saving = false
            }
        }
    }
    val visible = revealed || reading.alwaysShowActions || pinnedTools != null
    val label = stringResource(if (visible) R.string.response_hide_actions else R.string.message_actions)
    val highlightAction = allowHighlight && !readOnlyHighlights
    val tap = if (pinnedTools != null || reading.alwaysShowActions || !enabled || highlights.editing) {
        Modifier
    } else {
        Modifier
            .semantics {
                onClick(label) {
                    revealed = !revealed
                    true
                }
            }
            .pointerInput(highlights) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                    if (up != null && up.id == down.id && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                        revealed = !revealed
                    }
                }
            }
    }

    Column {
        if (header != null) {
            AnimatedVisibility(
                visible = visible || showHeader,
                enter = fadeIn(tween(motion)),
                exit = fadeOut(tween(motion))
            ) {
                Box(Modifier.padding(start = 16.dp, top = 8.dp)) { header() }
            }
        }
        Box(if (pinnedTools != null) Modifier.weight(1f) else tap) {
            CompositionLocalProvider(LocalResponseHighlights provides highlights) {
                content()
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = visible && (timestamp.isNotBlank() || enabled || highlightAction || pinnedTools != null),
            enter = fadeIn(tween(motion)) + slideInVertically(tween(motion)) { -it / 4 },
            exit = fadeOut(tween(motion)) + slideOutVertically(tween(motion)) { -it / 4 }
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (timestamp.isNotBlank()) {
                    Text(
                        timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f, fill = false).testTag("response_actions").horizontalScroll(rememberScrollState(), reverseScrolling = true),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (highlights.editing) {
                                TextButton(onClick = { highlights.editing = false }) { Text(stringResource(R.string.done)) }
                                if (highlights.marks.isNotEmpty()) {
                                    TextButton(enabled = !highlights.saving, onClick = { highlights.save(emptyList()) }) {
                                        Text(stringResource(R.string.response_clear_highlights))
                                    }
                                }
                            } else {
                                pinnedTools?.invoke()
                                actions.filter { it.enabled }.forEach { action ->
                                    IconButton(enabled = visible, onClick = {
                                        revealed = false
                                        action.invoke()
                                    }) { Icon(action.icon, action.label, tint = actionTint) }
                                }
                                if (highlightAction) {
                                    IconButton(onClick = { highlights.editing = true }, enabled = visible && (persistentChatId == null || highlights.store != null)) {
                                        Icon(Icons.Rounded.Highlight, stringResource(R.string.response_highlight), tint = actionTint)
                                    }
                                }
                            }
                        }
                        if (!highlights.editing) sources?.invoke()
                    }
                }
            }
        }
        if (highlights.editing) {
            Text(
                stringResource(if (persistentChatId != null) R.string.response_highlight_help else R.string.response_highlight_temporary),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(8.dp)
            )
        }
        highlights.error?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun ResponseDocument(identity: Any, content: @Composable () -> Unit) {
    val highlights = LocalResponseHighlights.current
    if (highlights == null) {
        content()
        return
    }
    CompositionLocalProvider(LocalResponseDocument provides identity.toString()) {
        SelectionContainer(content = content)
    }
}

/** Apply offsets after Markdown has formed the final visible text. Normal rendering retains every link and annotation. */
@Composable
internal fun ResponsePage(
    page: String,
    text: AnnotatedString,
    style: TextStyle,
    render: @Composable (AnnotatedString) -> Unit
) {
    val highlights = LocalResponseHighlights.current
    val document = LocalResponseDocument.current
    if (highlights == null || document == null || !highlights.editing && highlights.marks.isEmpty()) {
        render(text)
        return
    }
    val key = remember(page, text.text) { responsePageKey("shared-response-v2", page, text.text) }
    val legacyKey = remember(document, page, text.text) { responsePageKey(document, page, text.text) }
    val marks = remember(highlights.marks, key, legacyKey) {
        highlights.marks.filter { it.matches(key, text.text) || it.matches(legacyKey, text.text) }
    }
    val marker = androidx.compose.ui.graphics.Color(0xFFFFD600)
    val marked = remember(text, marks, marker) {
        if (marks.isEmpty()) {
            text
        } else {
            AnnotatedString.Builder(text).apply {
                marks.forEach { addStyle(SpanStyle(background = androidx.compose.ui.graphics.Color(it.color).copy(alpha = .48f)), it.start, it.end) }
            }.toAnnotatedString()
        }
    }
    if (!highlights.editing) {
        render(marked)
        return
    }
    var selection by remember(key) { mutableStateOf(TextRange.Zero) }
    var focused by remember(key) { mutableStateOf(false) }
    val foreground = if (style.color == androidx.compose.ui.graphics.Color.Unspecified) androidx.compose.material3.LocalContentColor.current else style.color
    Column {
        HighlightPalette(highlights.color, highlights.label) { color, label ->
            highlights.color = color
            highlights.label = label
        }
        BasicTextField(
            value = TextFieldValue(marked, selection),
            onValueChange = { if (it.text == text.text) selection = it.selection },
            readOnly = true,
            textStyle = style.copy(color = foreground),
            modifier = Modifier.fillMaxWidth().testTag("response_highlight_editor").onFocusChanged { focused = it.isFocused }
        )
        if (focused && !selection.collapsed) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(
                    enabled = !highlights.saving,
                    onClick = { highlights.save(highlights.marks.map { if (it.page == legacyKey) it.copy(page = key) else it }.paintSelection(key, text.text, selection.start, selection.end, highlights.color, highlights.label)) }
                ) { Text(stringResource(R.string.response_highlight)) }
                if (marks.any { it.start < selection.max && it.end > selection.min }) {
                    TextButton(
                        enabled = !highlights.saving,
                        onClick = { highlights.save(highlights.marks.map { if (it.page == legacyKey) it.copy(page = key) else it }.editSelection(key, text.text, selection.start, selection.end, true)) }
                    ) { Text(stringResource(R.string.response_erase_highlight)) }
                }
                TextButton(onClick = { highlights.editing = false }) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}
