package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu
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

internal const val CHAT_CONTROLS_REVEAL_MS = 1_500
internal const val CHAT_CONTROLS_HIDE_MS = 240
internal val LocalChatControlsVisible = compositionLocalOf { false }
internal val LocalChatTapPulse = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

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
    prompt: Boolean = false,
    toolbarIdentity: Any = identity,
    reserveToolbar: Boolean = false,
    pinRevisions: Boolean = false,
    revision: (@Composable () -> Unit)? = null,
    sources: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val reading = LocalReadingComfort.current
    val motion = LocalReadingMotionEnabled.current && !reading.reduceDecorativeEffects
    val pulse = remember(identity, motion) { Animatable(0f) }
    val highlightAction = allowHighlight && !readOnlyHighlights
    val enabled = actions.any { it.enabled } || sources != null || revision != null || highlightAction || timestamp.isNotBlank()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var revealed by remember(toolbarIdentity, enabled, reserveToolbar) { mutableStateOf(false) }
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
    val pinned = pinRevisions || reading.alwaysShowActions || pinnedTools != null
    val visible = revealed || pinned
    val label = stringResource(if (visible) R.string.response_hide_actions else R.string.message_actions)
    // Keep the same gesture recognizer while preferences, callbacks or the selected revision change.
    val tapMessage by rememberUpdatedState {
        if (!pinned) revealed = !revealed
        if (motion && reserveToolbar) {
            scope.launch {
                pulse.animateTo(
                    0f,
                    keyframes {
                        durationMillis = 250
                        1f at 90
                    }
                )
            }
        }
    }
    val tap = if (pinnedTools != null || pinRevisions || !enabled || highlights.editing) {
        Modifier
    } else {
        Modifier
            .semantics {
                if (!pinned) {
                    onClick(label) {
                        tapMessage()
                        true
                    }
                }
            }
            .pointerInput(highlights, toolbarIdentity, reserveToolbar) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                    if (
                        up != null &&
                        up.id == down.id &&
                        up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis &&
                        (up.position - down.position).getDistance() <= viewConfiguration.touchSlop
                    ) {
                        tapMessage()
                    }
                }
            }
    }

    Column {
        Box(if (pinnedTools != null) Modifier.weight(1f) else tap) {
            CompositionLocalProvider(
                LocalResponseHighlights provides highlights,
                LocalChatControlsVisible provides (visible && !highlights.editing),
                LocalChatTapPulse provides pulse.asState()
            ) {
                content()
            }
        }
        if (enabled || pinnedTools != null) {
            ResponseToolbar(
                visible = visible,
                reserveSpace = reserveToolbar,
                duration = if (!motion) {
                    0
                } else if (reserveToolbar) {
                    CHAT_CONTROLS_REVEAL_MS
                } else {
                    reading.motion.toolbarMillis
                },
                timestamp = timestamp,
                prompt = prompt,
                revision = revision.takeUnless { highlights.editing }
            ) { slots ->
                Row(Modifier.testTag("response_actions"), verticalAlignment = Alignment.CenterVertically) {
                    if (highlights.editing) {
                        TextButton(onClick = { highlights.editing = false }) { Text(stringResource(R.string.done)) }
                        if (highlights.marks.isNotEmpty()) {
                            TextButton(enabled = !highlights.saving, onClick = { highlights.save(emptyList()) }) {
                                Text(stringResource(R.string.response_clear_highlights))
                            }
                        }
                    } else {
                        pinnedTools?.invoke()
                        val buttons = actions.filter { it.enabled }.map { action ->
                            action.copy(invoke = {
                                revealed = false
                                action.invoke()
                            })
                        }.toMutableList()
                        if (highlightAction) {
                            buttons += BubbleAction(
                                stringResource(R.string.response_highlight),
                                Icons.Rounded.Highlight,
                                persistentChatId == null || highlights.store != null
                            ) { highlights.editing = true }
                        }
                        val capacity = if (sources == null) slots else (slots - 1).coerceAtLeast(1)
                        ResponseButtons(identity, visible, buttons, capacity)
                        sources?.invoke()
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
private fun ResponseButtons(identity: Any, visible: Boolean, buttons: List<BubbleAction>, capacity: Int) {
    val tint = MaterialTheme.colorScheme.primary
    val direct = if (buttons.size > capacity) capacity - 1 else buttons.size
    buttons.take(direct).forEach { action ->
        IconButton(enabled = visible && action.enabled, onClick = action.invoke) {
            Icon(action.icon, action.label, tint = tint)
        }
    }
    if (buttons.size > direct) {
        var open by remember(identity, visible) { mutableStateOf(false) }
        Box {
            IconButton(enabled = visible, onClick = { open = true }, modifier = Modifier.testTag("response_action_overflow")) {
                Icon(Icons.Rounded.MoreVert, stringResource(R.string.options), tint = tint)
            }
            FadingDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                buttons.drop(direct).forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        leadingIcon = { Icon(action.icon, null, tint = tint) },
                        enabled = action.enabled,
                        onClick = {
                            open = false
                            action.invoke()
                        }
                    )
                }
            }
        }
    }
}

/** Keep the reserved chat row stable. Extra actions go into More before the strip needs to scroll. */
@Composable
private fun ResponseToolbar(
    visible: Boolean,
    reserveSpace: Boolean,
    duration: Int,
    timestamp: String,
    prompt: Boolean,
    revision: (@Composable () -> Unit)?,
    actions: @Composable (Int) -> Unit
) {
    val density = LocalDensity.current
    val scale = density.fontScale.coerceAtLeast(1f)
    val offset = with(density) { 12.dp.roundToPx() }
    val exitDuration = if (reserveSpace && duration > 0) CHAT_CONTROLS_HIDE_MS else duration
    val bounds = if (reserveSpace) Modifier.height(maxOf(48.dp, 32.dp * scale)) else Modifier
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp).then(bounds), contentAlignment = Alignment.CenterStart) {
        val width = if (constraints.hasBoundedWidth) maxWidth else 0.dp
        val clockWidth = if (timestamp.isNotBlank()) 64.dp * scale else 0.dp
        val pickerWidth = if (revision != null) 96.dp + 44.dp * scale else 0.dp
        val slots = if (reserveSpace) ((width - clockWidth - pickerWidth) / 48.dp).toInt().coerceAtLeast(1) else Int.MAX_VALUE
        androidx.compose.animation.AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(duration)) + slideInVertically(tween(duration)) { if (reserveSpace) -offset else it / 10 },
            exit = fadeOut(tween(exitDuration)) + slideOutVertically(tween(exitDuration)) { if (reserveSpace) -offset else it / 10 }
        ) {
            // The scroll fallback preserves full localized labels and 48 dp actions at large font scales.
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .widthIn(min = width)
                    .then(if (visible) Modifier else Modifier.clearAndSetSemantics { }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (prompt || timestamp.isBlank() && revision == null) Arrangement.End else Arrangement.SpaceBetween
            ) {
                if (timestamp.isNotBlank() || revision != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (timestamp.isNotBlank()) {
                            Text(
                                timestamp,
                                modifier = Modifier.padding(horizontal = 4.dp).testTag("response_time"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.40f),
                                maxLines = 1
                            )
                        }
                        revision?.invoke()
                    }
                }
                actions(slots)
            }
        }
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
