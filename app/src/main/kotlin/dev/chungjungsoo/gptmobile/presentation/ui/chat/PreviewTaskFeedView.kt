package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.preview.PreviewObjective
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.data.preview.PreviewWait
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The typed reason and schedule of the current wait, read once by the screen that owns the run. */
internal val LocalPreviewWait = staticCompositionLocalOf<PreviewWait?> { null }

/** Whether the visible conversation is private. A screen that does not say so hides passwords in its rows. */
internal val LocalPrivateChat = compositionLocalOf { true }

/** A step that has been running this long is described as a wait. It is not called stalled or failed. */
internal const val PREVIEW_LONG_STEP_SECONDS = 45L

/** The same feed for ordinary, GitHub, Gateway, local, cloud, research, queued and follow-up runs. */
@Composable
internal fun PreviewTaskFeedView(input: PreviewTaskInput, animate: Boolean, modifier: Modifier = Modifier) {
    val projector = remember(input.runId) { PreviewTaskProjector() }
    val feed = remember(input) { projector.project(input) }
    PreviewTaskGroups(feed.groups, input.toolEvents, animate, modifier, feed.opening)
}

/** Only a wait observed on the selected run may take the place of a live worker. */
@Composable
internal fun CombinedWaitPreview(wait: PreviewWait, observed: Boolean, otherLive: Boolean, animate: Boolean) {
    val active = observed && !otherLive
    var visible by remember { mutableStateOf(true) }
    val motion = active && animate && visible && rememberPreviewMotionAllowed()
    PreviewTaskRow(
        wait.text,
        wait.operation,
        live = active,
        clock = rememberPreviewClock(live = active, visible = visible, motion = motion),
        modifier = Modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty },
        identity = "combined-wait",
        motion = motion
    )
}

@Composable
internal fun PreviewTaskGroups(
    groups: List<PreviewTaskGroup>,
    toolEvents: List<ToolEvent>,
    animate: Boolean,
    modifier: Modifier = Modifier,
    opening: PreviewSummary? = null,
    history: Boolean = false,
    summaryModifier: Modifier = Modifier,
    background: Color = previewCanvas(appBaseBackground())
) {
    if (groups.isEmpty()) return
    // Paragraphs switch immediately with their canvas. Only the task labels animate.
    val summaryInk = remember(background) { previewSummaryInk(background) }
    PreviewTimelineHost {
        val controller = LocalPreviewTimeline.current
        SideEffect { controller?.publish(groups) }
        PreviewSourcesEffect(controller, groups, toolEvents)
        // Parallel profiles keep their own status, but only the latest live line carries the sweep.
        val activeIndex = if (history) -1 else groups.indexOfLast { it.live }
        // An older summary can still be visible after the active line scrolls out of view.
        var visible by remember(groups.getOrNull(activeIndex)?.id) { mutableStateOf(true) }
        val motion = animate && !history && visible && rememberPreviewMotionAllowed()
        val clock = rememberPreviewClock(live = activeIndex >= 0, visible = visible, motion = motion)
        val trackVisibility = if (activeIndex >= 0 && animate) {
            Modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        } else {
            Modifier
        }

        // The line ledger distinguishes incoming paragraphs from restored history.
        val initialSummaries = remember { groups.mapNotNull { it.summary?.id }.toSet() }
        Column(
            modifier.fillMaxWidth().testTag("preview_task_feed"),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            groups.forEachIndexed { index, group ->
                key(group.id) {
                    val live = !history && group.live
                    if (index == 0 && opening != null) {
                        PreviewSummaryParagraph(opening, summaryModifier, summaryInk, incoming = false, history = history)
                    }
                    PreviewTaskRow(
                        text = if (history) group.headline else previewHeadline(group),
                        operation = group.operation,
                        live = live,
                        clock = clock,
                        identity = group.id,
                        modifier = if (index == activeIndex) trackVisibility else Modifier,
                        motion = motion,
                        active = index == activeIndex,
                        background = background,
                        onOpen = if (group.expandable && controller != null) ({ controller.open(group) }) else null
                    )
                    group.summary?.let { summary ->
                        PreviewSummaryParagraph(summary, summaryModifier, summaryInk, incoming = !history && summary.id !in initialSummaries, history = history)
                    }
                }
            }
        }
    }
}

/** The recorded step stays the headline. After a while the row also says that a result is awaited. */
@Composable
private fun previewHeadline(group: PreviewTaskGroup): String {
    val current = group.activities.lastOrNull { it.toolName != null && it.state == PreviewTaskState.ACTIVE }.takeIf { group.live && group.state == PreviewTaskState.ACTIVE }
    var waiting by remember(current?.id) { mutableStateOf(false) }
    LaunchedEffect(current?.id, current?.startedAt) {
        val started = current?.startedAt ?: return@LaunchedEffect
        val remaining = started + PREVIEW_LONG_STEP_SECONDS - System.currentTimeMillis() / 1000
        delay(remaining.coerceAtLeast(0) * 1000)
        waiting = true
    }
    return if (waiting && current != null) "Waiting for tool results · ${current.text}" else group.headline
}

/** Two to five lines after the task it belongs to. It is content, not a subtitle of the row. */
@Composable
private fun PreviewSummaryParagraph(summary: PreviewSummary, modifier: Modifier, ink: Color, incoming: Boolean, history: Boolean) {
    val reportLayout = rememberGitHubTextLayout("summary" to summary.id, firstAppearanceAddsLines = incoming)
    val reveal = rememberPreviewReveal(summary.text, !history)
    Text(
        summary.text,
        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.5.em),
        color = ink,
        minLines = 2,
        // Whole sentences already fit. Large text settings keep every word instead of a fixed height.
        maxLines = if (LocalDensity.current.fontScale <= 1.3f) 5 else Int.MAX_VALUE,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = {
            reveal?.layout = it
            reportLayout(it)
        },
        modifier = modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp)
            .then(reveal?.mask ?: Modifier).testTag("preview_task_summary")
            .semantics { if (!history) liveRegion = LiveRegionMode.Polite }
    )
}

/** Search results are parsed only while a research timeline is open. */
@Composable
private fun PreviewSourcesEffect(controller: PreviewTimelineController?, groups: List<PreviewTaskGroup>, toolEvents: List<ToolEvent>) {
    val open = controller?.group?.takeIf { group -> group.operation.objective == PreviewObjective.RESEARCH && groups.any { it.id == group.id } }
    LaunchedEffect(open?.id, toolEvents) {
        if (open != null) {
            val ids = open.activities.mapTo(hashSetOf()) { it.eventId }
            controller.search = withContext(Dispatchers.Default) { gitHubSearchActivity(toolEvents.filter { it.eventId in ids }) }
        }
    }
}
