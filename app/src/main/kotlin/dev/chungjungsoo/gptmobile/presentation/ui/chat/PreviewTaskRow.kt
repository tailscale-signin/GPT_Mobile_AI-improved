package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/** A new activity stays readable for a moment. Faster updates skip ahead to the newest one. */
internal const val PREVIEW_MINIMUM_READ_MILLIS = 650L

/** Screen readers hear the newest state at most this often. */
internal const val PREVIEW_ANNOUNCEMENT_MILLIS = 5000L

/**
 * One parent task per line. The whole row opens its timeline when one is available.
 * Counts, elapsed time and completion labels belong in the timeline, never under this row.
 */
@Composable
internal fun PreviewTaskRow(
    text: String,
    operation: PreviewOperation,
    live: Boolean,
    clock: PreviewClock,
    modifier: Modifier = Modifier,
    motion: Boolean = rememberPreviewMotionAllowed(),
    active: Boolean = live,
    background: Color = previewCanvas(appBaseBackground()),
    onOpen: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val tint = LocalReplyTint.current.takeIf { active && live }
    val accent = tint?.light ?: remember(colors.primary, colors.onBackground, background) {
        val candidate = previewAccent(colors.primary, colors.onBackground, background)
        if (minOf(candidate.red, candidate.green, candidate.blue) > 0.96f) {
            previewHighlight(candidate, colors.onBackground, background)
        } else {
            candidate
        }
    }
    val highlighted = active && live
    val settled = remember(background) { previewSettledInk(background) }
    val ink by rememberPreviewInk(highlighted, motion, accent, settled)
    val displayed by rememberCoalescedText(text, PREVIEW_MINIMUM_READ_MILLIS, live && motion)
    val announced by rememberCoalescedText(text, PREVIEW_ANNOUNCEMENT_MILLIS, live)
    val interaction = if (onOpen == null) {
        Modifier
    } else {
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Show the activity timeline", role = Role.Button, onClick = onOpen)
    }
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().then(interaction).heightIn(min = 36.dp).padding(vertical = 4.dp)
                .semantics { if (live) stateDescription = "In progress" }.testTag("preview_task_row"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (live) {
                PreviewSquares(if (motion) clock else null, ink, Modifier.testTag("preview_active_icon"))
            } else {
                Icon(previewIcon(operation), contentDescription = null, tint = ink, modifier = Modifier.size(PREVIEW_ICON_SIZE).testTag("preview_icon_${operation.name.lowercase()}"))
            }
            // Keep the gradient layer tightly scoped to the glyphs, excluding the icon and dots.
            val sweep = if (highlighted && motion) {
                val highlight = remember(accent, colors.onBackground, background) { previewHighlight(accent, colors.onBackground, background) }
                Modifier.previewGradient(
                    clock,
                    accent,
                    when (tint) {
                        ReplyTint.Pro -> Color(0xFFE2F6FF)
                        ReplyTint.Ultra -> tint.accent
                        null -> highlight
                    },
                    if (tint == ReplyTint.Ultra) 2L else 1L
                )
            } else {
                Modifier
            }
            val label = if (live) displayed.trimEnd().removeSuffix("...").removeSuffix("…").trimEnd() else displayed
            val reveal = rememberPreviewReveal(label, highlighted && motion)
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = ink,
                maxLines = 1,
                overflow = if (live) TextOverflow.Clip else TextOverflow.Ellipsis,
                onTextLayout = {
                    reveal?.layout = it
                },
                modifier = Modifier.weight(1f, fill = false).padding(start = 10.dp).then(reveal?.mask ?: Modifier).then(sweep).testTag("preview_task_text")
            )
            if (live) PreviewDots(ink, Modifier.testTag("preview_dots"), if (motion) clock else null)
        }
        // Kept outside the row, so rapid visual updates are never announced one by one.
        if (live) {
            Box(
                Modifier.size(1.dp).testTag("preview_task_state").semantics {
                    contentDescription = announced
                    liveRegion = LiveRegionMode.Polite
                }
            )
        }
    }
}

/** Shows the newest value, but changes at most once in [interval]. Nothing is queued or lost. */
@Composable
internal fun rememberCoalescedText(text: String, interval: Long, enabled: Boolean): State<String> {
    if (!enabled) return rememberUpdatedState(text)
    val latest by rememberUpdatedState(text)
    val displayed = remember { mutableStateOf(text) }
    LaunchedEffect(interval) {
        snapshotFlow { latest }.conflate().collect {
            if (displayed.value != latest) {
                displayed.value = latest
                delay(interval)
            }
        }
    }
    return displayed
}
