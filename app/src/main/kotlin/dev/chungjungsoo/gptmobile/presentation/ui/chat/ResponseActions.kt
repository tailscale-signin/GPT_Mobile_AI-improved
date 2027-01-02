package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlinx.coroutines.launch

internal val LocalResponseHighlights = staticCompositionLocalOf<ResponseHighlights?> { null }
internal val LocalResponseDocument = staticCompositionLocalOf<String?> { null }

internal const val CHAT_CONTROLS_REVEAL_MS = 820
internal const val CHAT_CONTROLS_HIDE_MS = CHAT_CONTROLS_REVEAL_MS
internal val LocalChatControlsVisible = compositionLocalOf { false }
internal val LocalChatTapPulse = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** Reject the whole gesture if it ever dragged, added another finger or was claimed by a child. */
private suspend fun AwaitPointerEventScope.awaitMessageRelease(down: PointerInputChange): PointerInputChange? {
    while (true) {
        val change = awaitPointerEvent().changes.singleOrNull() ?: return null
        if (
            change.id != down.id ||
            change.isConsumed ||
            change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
            (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
            change.isOutOfBounds(size, extendedTouchPadding)
        ) {
            return null
        }
        if (change.changedToUp()) return change
        // A scrolling parent may claim the move later in the same event pass.
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
    }
}

/** A summary or expanded history owns the tap. Otherwise the toolbar sees the release too. */
internal suspend fun PointerInputScope.detectMessageTaps(consumeUp: Boolean = false, onTap: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitMessageRelease(down) }
        if (up != null) {
            if (consumeUp) up.consume()
            onTap()
        }
    }
}

/** A short unclaimed tap toggles actions. Leave long presses, links, scrolling and selection handles to their owners. */
@Composable
internal fun ResponseActionHost(
    identity: Any,
    actions: List<BubbleAction>,
    persistentChatId: Int?,
    allowHighlight: Boolean,
    readOnlyHighlights: Boolean = false,
    startHighlight: Boolean = false,
    initialIsolationColor: Int? = null,
    highlightRunId: String? = null,
    highlightEditIndex: Int? = null,
    highlightStorageIdentity: String? = null,
    onHighlightTap: ((Int) -> Unit)? = null,
    pinnedTools: (@Composable () -> Unit)? = null,
    timestamp: String = "",
    prompt: Boolean = false,
    toolbarIdentity: Any = identity,
    reserveToolbar: Boolean = false,
    pinRevisions: Boolean = false,
    revision: (@Composable () -> Unit)? = null,
    sources: (@Composable () -> Unit)? = null,
    inlineCitations: Boolean = false,
    content: @Composable () -> Unit
) {
    val reading = LocalReadingComfort.current
    val motion = LocalReadingMotionEnabled.current && !reading.reduceDecorativeEffects
    val pulse = remember(identity, motion) { Animatable(0f) }
    val highlightAction = allowHighlight && !readOnlyHighlights
    val enabled = actions.any { it.enabled } || sources != null || revision != null || highlightAction || inlineCitations || timestamp.isNotBlank()
    val scope = rememberCoroutineScope()
    var revealed by remember(toolbarIdentity, enabled, reserveToolbar) { mutableStateOf(false) }
    var citationsRevealed by remember(toolbarIdentity, identity, inlineCitations) { mutableStateOf(false) }
    val highlights = rememberResponseHighlights(
        highlightStorageIdentity ?: identity,
        persistentChatId,
        allowHighlight,
        readOnlyHighlights,
        startHighlight,
        initialIsolationColor,
        highlightRunId,
        highlightEditIndex
    )
    highlights.previewTap = onHighlightTap
    val pinned = pinRevisions || reading.alwaysShowActions || pinnedTools != null
    if (highlights.editing) {
        BackHandler(enabled = highlights.sheet == null && !highlights.saving) { highlights.editing = false }
    }
    val visible = revealed || pinned || highlights.editing
    val showNumbers = inlineCitations && citationsRevealed && !highlights.editing
    // A new response can share the revision toolbar. Never show the previous
    // response's last animation frames on an untapped revision.
    val citationProgress = key(toolbarIdentity, identity, inlineCitations) {
        animateFloatAsState(
            if (showNumbers) 1f else 0f,
            tween(if (motion) CHAT_CONTROLS_REVEAL_MS else 0),
            label = "Response citations"
        )
    }
    val label = stringResource(
        when {
            pinned && inlineCitations -> if (showNumbers) R.string.response_hide_citations else R.string.response_show_citations
            visible -> R.string.response_hide_actions
            else -> R.string.message_actions
        }
    )
    // Keep the same gesture recognizer while preferences, callbacks or the selected revision change.
    val tapMessage by rememberUpdatedState {
        if (inlineCitations) citationsRevealed = !citationsRevealed
        if (!pinned) revealed = if (inlineCitations) citationsRevealed else !revealed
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
                if (!pinned || inlineCitations) {
                    onClick(label) {
                        tapMessage()
                        true
                    }
                }
            }
            .pointerInput(highlights, toolbarIdentity, reserveToolbar) {
                detectMessageTaps { tapMessage() }
            }
    }

    Column {
        Box(if (pinnedTools != null) Modifier.weight(1f) else tap) {
            CompositionLocalProvider(
                LocalResponseHighlights provides highlights,
                LocalChatControlsVisible provides (visible && !highlights.editing),
                LocalChatTapPulse provides pulse.asState(),
                LocalInlineCitationsEnabled provides inlineCitations,
                LocalCitationProgress provides citationProgress,
                LocalCitationVisible provides showNumbers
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
                    if (prompt) 1_500 else CHAT_CONTROLS_REVEAL_MS
                } else {
                    reading.motion.toolbarMillis
                },
                timestamp = timestamp,
                prompt = prompt,
                revision = revision.takeUnless { highlights.editing }
            ) { slots ->
                Row(Modifier.testTag("response_actions"), verticalAlignment = Alignment.CenterVertically) {
                    if (highlights.editing) {
                        TextButton(enabled = !highlights.saving, onClick = { highlights.editing = false }) { Text(stringResource(R.string.done)) }
                    } else {
                        // Keep the marker out of More, even on replies with many actions.
                        // The same button always starts a new selection. Existing marks
                        // remain editable by holding the passage or opening the list.
                        if (highlightAction) {
                            val ready = !highlights.saving && (persistentChatId == null || highlights.store != null)
                            IconButton(
                                enabled = visible && ready,
                                onClick = { highlights.editing = true },
                                modifier = Modifier.testTag("response_highlight_start")
                            ) {
                                Icon(Icons.Rounded.Highlight, stringResource(R.string.response_highlight), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        val buttons = actions.filter { it.enabled }.map { action ->
                            action.copy(invoke = {
                                revealed = false
                                citationsRevealed = false
                                action.invoke()
                            })
                        }.toMutableList()
                        if (highlightAction && highlights.marks.isNotEmpty()) {
                            buttons.add(
                                0,
                                BubbleAction(stringResource(R.string.highlighter_list), Icons.AutoMirrored.Rounded.FormatListBulleted, !highlights.saving) {
                                    highlights.open(showList = true)
                                }
                            )
                        }
                        val reserved = (if (sources == null) 0 else 1) + (if (highlightAction) 1 else 0)
                        ResponseButtons(identity, visible, buttons, (slots - reserved).coerceAtLeast(1))
                        pinnedTools?.invoke()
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
        DisableSelection { HighlightSheetForReply(highlights) }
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
    val exitDuration = if (reserveSpace && duration > 0 && prompt) 240 else duration
    val bounds = if (reserveSpace) Modifier.height(maxOf(48.dp, 32.dp * scale)) else Modifier
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp).then(bounds), contentAlignment = Alignment.CenterStart) {
        val width = if (constraints.hasBoundedWidth) maxWidth else 0.dp
        val clockWidth = if (timestamp.isNotBlank()) 64.dp * scale else 0.dp
        val pickerWidth = if (revision != null) 96.dp + 44.dp * scale else 0.dp
        val slots = if (reserveSpace) ((width - clockWidth - pickerWidth) / 48.dp).toInt().coerceAtLeast(1) else Int.MAX_VALUE
        androidx.compose.animation.AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(duration)) + if (reserveSpace && !prompt) {
                slideInHorizontally(tween(duration)) { -offset }
            } else {
                slideInVertically(tween(duration)) { if (reserveSpace) -offset else it / 10 }
            },
            exit = fadeOut(tween(exitDuration)) + if (reserveSpace && !prompt) {
                slideOutHorizontally(tween(exitDuration)) { -offset }
            } else {
                slideOutVertically(tween(exitDuration)) { if (reserveSpace) -offset else it / 10 }
            }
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

// Popup and Dialog inherit composition locals, but their text lives in another Android
// window. Neither Compose selection nor a Highlighter stroke can span those layout roots.
// A window can still provide its own SelectionContainer for copyable passages.
@Composable
internal fun WithoutResponseSelection(content: @Composable () -> Unit) {
    DisableSelection {
        CompositionLocalProvider(
            LocalResponseHighlights provides null,
            LocalResponseDocument provides null,
            LocalHighlightViewport provides null,
            LocalHighlightIsolation provides null,
            content = content
        )
    }
}

@Composable
internal fun ResponseDocument(identity: Any, content: @Composable () -> Unit) {
    val highlights = LocalResponseHighlights.current
    if (highlights == null) {
        content()
        return
    }
    val viewport = if (highlights.editing) remember(highlights, identity) { HighlightViewport() } else null
    // Move the prepared Markdown between hosts without restarting formatting or losing scroll state.
    val latestContent by rememberUpdatedState(content)
    val body = remember { movableContentOf { latestContent() } }
    CompositionLocalProvider(LocalResponseDocument provides identity.toString(), LocalHighlightViewport provides viewport) {
        if (viewport == null) {
            SelectionContainer(content = body)
        } else {
            // Read-only text fields own editing gestures. Never register their popup labels
            // with a document selection container in a different Android window (#4335).
            DisposableEffect(viewport) {
                onDispose { viewport.coordinates = null }
            }
            DisableSelection {
                Box(
                    Modifier.bringIntoViewRequester(viewport.requester)
                        .onGloballyPositioned { layout -> viewport.coordinates = layout.takeIf { it.isAttached } },
                    propagateMinConstraints = true
                ) {
                    body()
                }
            }
        }
    }
}
