package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/** A new activity stays readable for a moment. Faster updates skip ahead to the newest one. */
internal const val PREVIEW_MINIMUM_READ_MILLIS = 650L

/** Screen readers hear the newest state at most this often. */
internal const val PREVIEW_ANNOUNCEMENT_MILLIS = 5000L

/**
 * One parent task on one line: icon, text, dots while it is live, and a chevron when it opens.
 * Counts, elapsed time and completion labels belong in the timeline, never under this row.
 */
@Composable
internal fun PreviewTaskRow(
    text: String,
    operation: PreviewOperation,
    live: Boolean,
    clock: PreviewClock,
    modifier: Modifier = Modifier,
    identity: Any = text,
    onOpen: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val settled = remember(colors.onBackground, colors.background) { previewSettled(colors.onBackground, colors.background) }
    val accent = remember(colors.primary, colors.onBackground, colors.background) { previewAccent(colors.primary, colors.onBackground, colors.background) }
    val highlight = remember(accent, colors.onBackground, colors.background) { previewHighlight(accent, colors.onBackground, colors.background) }
    val motion = rememberGitHubActivityAnimationsEnabled()
    val strength = animateFloatAsState(if (live) 1f else 0f, if (motion) tween(PREVIEW_SETTLE_MILLIS, easing = FastOutSlowInEasing) else snap(), label = "preview_settle")
    val displayed by rememberCoalescedText(text, PREVIEW_MINIMUM_READ_MILLIS, live && motion)
    val announced by rememberCoalescedText(text, PREVIEW_ANNOUNCEMENT_MILLIS, live)
    val interaction = if (onOpen == null) {
        Modifier
    } else {
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Show the activity timeline", role = Role.Button, onClick = onOpen)
    }
    val reportLayout = rememberGitHubTextLayout("preview" to identity, updatesAddLines = false)
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().then(interaction).heightIn(min = 36.dp).padding(vertical = 4.dp)
                .semantics { if (live) stateDescription = "In progress" }.testTag("preview_task_row"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(PREVIEW_ICON_SIZE), contentAlignment = Alignment.Center) {
                Crossfade(live, animationSpec = if (motion) tween(PREVIEW_SETTLE_MILLIS) else snap(), label = "preview_icon") { active ->
                    if (active) {
                        PreviewSquares(clock, accent, Modifier.testTag("preview_active_icon"))
                    } else {
                        Icon(previewIcon(operation), contentDescription = null, tint = settled, modifier = Modifier.size(PREVIEW_ICON_SIZE).testTag("preview_icon_${operation.name.lowercase()}"))
                    }
                }
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f, fill = false)
                        .then(if (live || strength.value > 0f) Modifier.previewGradient(clock, accent, highlight) { strength.value } else Modifier)
                ) {
                    PreviewTextCrossfade(displayed, motion) { shown, current ->
                        Text(
                            shown,
                            style = MaterialTheme.typography.bodyMedium,
                            color = settled,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (current) reportLayout(it) },
                            modifier = if (current) Modifier.testTag("preview_task_text") else Modifier
                        )
                    }
                }
                if (live) PreviewDots(clock, accent, Modifier.testTag("preview_dots"))
            }
            if (onOpen != null) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = settled.copy(alpha = 0.7f), modifier = Modifier.size(18.dp).testTag("preview_chevron"))
            }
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

/** Fades between words in place. Only the newest text is exposed to accessibility services. */
@Composable
internal fun PreviewTextCrossfade(text: String, animate: Boolean, content: @Composable (String, Boolean) -> Unit) {
    if (!animate) {
        Box { content(text, true) }
        return
    }
    Crossfade(text, animationSpec = tween(PREVIEW_TEXT_MILLIS), label = "preview_text") { shown ->
        val current = shown == text
        Box(if (current) Modifier else Modifier.clearAndSetSemantics { }) { content(shown, current) }
    }
}

/** Shows the newest value, but changes at most once in [interval]. Nothing is queued or lost. */
@Composable
internal fun rememberCoalescedText(text: String, interval: Long, enabled: Boolean): State<String> {
    val latest by rememberUpdatedState(text)
    val displayed = remember { mutableStateOf(text) }
    LaunchedEffect(enabled, interval) {
        if (enabled) {
            snapshotFlow { latest }.conflate().collect {
                if (displayed.value != latest) {
                    displayed.value = latest
                    delay(interval)
                }
            }
        }
    }
    return if (enabled) displayed else rememberUpdatedState(text).also { LaunchedEffect(text) { displayed.value = text } }
}
