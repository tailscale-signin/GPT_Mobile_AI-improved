package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import kotlin.math.roundToInt

internal fun settleQueuePull(expanded: Boolean, delta: Float, threshold: Float): Boolean =
    if (expanded) delta < threshold else delta <= -threshold

/** Clip only the drawer. The composer stays in the same slot, retaining selection and IME ownership. */
@Composable
internal fun MessageQueueDrawer(
    chatId: Int,
    count: Int,
    expanded: Boolean,
    animate: Boolean,
    maxHeight: Dp,
    enabled: Boolean,
    draft: TextFieldState,
    onExpandedChange: (Boolean) -> Unit,
    composer: @Composable () -> Unit,
    drawer: @Composable () -> Unit
) {
    val available = count > 0
    val density = LocalDensity.current
    val limit = with(density) { maxHeight.toPx() }
    val threshold = with(density) { 40.dp.toPx() }
    val change by rememberUpdatedState(onExpandedChange)
    var measured by remember(chatId, available, limit) { mutableFloatStateOf(limit) }
    var pull by remember(chatId, available, enabled, limit) { mutableStateOf<Float?>(null) }
    val open = available && expanded
    val target by rememberUpdatedState(if (open) measured else 0f)
    val reveal by animateFloatAsState(
        targetValue = (target - (pull ?: 0f)).coerceIn(0f, measured),
        animationSpec = if (pull != null || !animate || !available) snap() else tween(190),
        label = "Message queue"
    )
    BackHandler(enabled = enabled && open) { change(false) }
    val gesture = Modifier.pointerInput(chatId, available, enabled, open, limit) {
        if (!available || !enabled) return@pointerInput
        try {
            detectVerticalDragGestures(
                onDragStart = { pull = 0f },
                onVerticalDrag = { _, dy -> pull = ((pull ?: 0f) + dy).coerceIn(target - measured, target) },
                onDragEnd = {
                    val next = settleQueuePull(open, pull ?: 0f, minOf(threshold, measured / 2))
                    pull = null
                    if (next != open) change(next)
                },
                onDragCancel = { pull = null }
            )
        } finally {
            pull = null
        }
    }
    Column(Modifier.fillMaxWidth()) {
        // Child text scrolling consumes drags first. Leave explicit selection and newlines alone.
        val editing = !draft.selection.collapsed || draft.text.contains('\n')
        Box(Modifier.fillMaxWidth().then(if (editing) Modifier else gesture)) { composer() }
        if (available) {
            val action = stringResource(if (open) R.string.pending_queue_answer else R.string.delivery_show)
            val description = stringResource(R.string.delivery_count, count)
            Box(
                Modifier.align(Alignment.CenterHorizontally).then(gesture)
                    .size(156.dp, 24.dp)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = action) { change(!open) }
                    .semantics {
                        contentDescription = action
                        stateDescription = description
                    }
                    .testTag("show_prompt_queue"),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(108.dp, 3.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            }
            if (open || pull != null || reveal > 0f) {
                Box(
                    Modifier.fillMaxWidth().heightIn(max = maxHeight).clipToBounds()
                        .layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, reveal.roundToInt().coerceIn(0, child.height)) { child.placeRelative(0, 0) }
                        }
                        .onSizeChanged { measured = it.height.toFloat().coerceIn(1f, limit.coerceAtLeast(1f)) }
                        .testTag("prompt_queue_drawer")
                ) { drawer() }
            }
        }
    }
}
