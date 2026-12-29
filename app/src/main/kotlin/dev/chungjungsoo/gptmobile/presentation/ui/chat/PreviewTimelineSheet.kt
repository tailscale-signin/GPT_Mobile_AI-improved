package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.chungjungsoo.gptmobile.data.github.GitHubRichSummaryPresentation
import dev.chungjungsoo.gptmobile.data.preview.MiniPreviewActivity
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal const val PREVIEW_SHEET_DEFAULT = 0.47f
internal const val PREVIEW_SHEET_EXPANDED = 0.88f
internal const val PREVIEW_SHEET_OPEN_MILLIS = 450
internal const val PREVIEW_SHEET_CLOSE_MILLIS = 300
private const val FLING = 900f
private val decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/** The visible share of the screen, from hidden to expanded. A share survives rotation and resizing. */
@Stable
internal class PreviewSheetState(val resting: Float, private val animated: Boolean) {
    private val share = Animatable(0f)
    val visible: Float get() = share.value
    var closing by mutableStateOf(false)
        private set

    suspend fun open() = moveTo(resting, PREVIEW_SHEET_OPEN_MILLIS)
    suspend fun expand() = moveTo(PREVIEW_SHEET_EXPANDED, PREVIEW_SHEET_CLOSE_MILLIS)
    suspend fun collapse() = moveTo(resting, PREVIEW_SHEET_CLOSE_MILLIS)

    suspend fun close() {
        closing = true
        if (animated) share.animateTo(0f, tween(PREVIEW_SHEET_CLOSE_MILLIS, easing = FastOutLinearInEasing)) else share.snapTo(0f)
    }

    private suspend fun moveTo(target: Float, millis: Int) {
        if (animated) share.animateTo(target, tween(millis, easing = decelerate)) else share.snapTo(target)
    }

    suspend fun drag(change: Float) = share.snapTo((share.value + change).coerceIn(0f, PREVIEW_SHEET_EXPANDED))

    /** A fling moves one stop. Without one, the sheet rests at the nearest stop or closes when pulled well below its default. */
    fun destination(velocity: Float): Float = when {
        velocity > FLING -> if (visible > resting + 0.02f) resting else 0f
        velocity < -FLING -> PREVIEW_SHEET_EXPANDED
        visible < resting * 0.7f -> 0f
        else -> listOf(resting, PREVIEW_SHEET_EXPANDED).minBy { abs(it - visible) }
    }
}

/** The complete history of one parent task. It reads saved records only and never touches the running request. */
@Composable
internal fun PreviewTimelineSheet(group: PreviewTaskGroup, search: GitHubSearchActivity?, onClosed: () -> Unit) {
    val scope = rememberCoroutineScope()
    val motion = rememberGitHubActivityAnimationsEnabled()
    val density = LocalDensity.current
    val closed by rememberUpdatedState(onClosed)
    var requestClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    Dialog(
        onDismissRequest = { (requestClose ?: closed)() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        // The sheet draws its own dimming, so it fades together with the motion.
        SideEffect { window?.setDimAmount(0f) }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val height = constraints.maxHeight.coerceAtLeast(1)
            // Short landscape windows and large text need more room than the usual share.
            val resting = with(density) { maxOf(PREVIEW_SHEET_DEFAULT * fontScale.coerceIn(1f, 1.3f), 260.dp.toPx() / height) }.coerceAtMost(PREVIEW_SHEET_EXPANDED)
            val sheet = remember(group.id, resting) { PreviewSheetState(resting, motion) }
            val close: () -> Unit = {
                if (!sheet.closing) {
                    scope.launch {
                        sheet.close()
                        closed()
                    }
                }
            }
            SideEffect { requestClose = close }
            LaunchedEffect(sheet) { sheet.open() }
            fun settle(velocity: Float) {
                when (sheet.destination(velocity)) {
                    0f -> close()
                    PREVIEW_SHEET_EXPANDED -> scope.launch { sheet.expand() }
                    else -> scope.launch { sheet.collapse() }
                }
            }
            Box(
                Modifier.fillMaxSize().testTag("preview_sheet_scrim")
                    .drawBehind { drawRect(Color.Black, alpha = 0.36f * (sheet.visible / sheet.resting).coerceIn(0f, 1f)) }
                    .pointerInput(sheet) { detectTapGestures { close() } }
                    .semantics {
                        contentDescription = "Close the activity timeline"
                        onClick {
                            close()
                            true
                        }
                    }
            )
            val connection = remember(sheet, height) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        // Pulling up first raises the sheet, then scrolls its content.
                        if (source != NestedScrollSource.UserInput || available.y >= 0f || sheet.visible >= PREVIEW_SHEET_EXPANDED) return Offset.Zero
                        return move(available.y)
                    }

                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                        return move(available.y)
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        val between = sheet.visible < PREVIEW_SHEET_EXPANDED - 0.005f && abs(sheet.visible - sheet.resting) > 0.005f
                        if (!between) return Velocity.Zero
                        settle(available.y)
                        return available
                    }

                    private fun move(delta: Float): Offset {
                        val room = if (delta < 0f) PREVIEW_SHEET_EXPANDED - sheet.visible else sheet.visible
                        val used = delta.coerceIn(-room * height, room * height)
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { sheet.drag(-used / height) }
                        return Offset(0f, used)
                    }
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .widthIn(max = 640.dp).fillMaxWidth()
                    .offset { IntOffset(0, height - (sheet.visible * height).roundToInt()) }
                    .layout { measurable, limits ->
                        // The content always ends at the screen edge, so its last row is reachable at every stop.
                        val room = (maxOf(sheet.visible, sheet.resting) * height).roundToInt()
                        val placeable = measurable.measure(limits.copy(minHeight = room, maxHeight = room))
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
                    .nestedScroll(connection)
                    // Taps between rows stay in the sheet.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .testTag("preview_timeline_sheet")
                    .semantics {
                        paneTitle = "Activity timeline"
                        dismiss {
                            close()
                            true
                        }
                    }
            ) {
                Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                    val dragging = rememberDraggableState { delta -> scope.launch(start = CoroutineStart.UNDISPATCHED) { sheet.drag(-delta / height) } }
                    Column(
                        Modifier.fillMaxWidth()
                            .draggable(dragging, Orientation.Vertical, onDragStopped = { velocity -> settle(velocity) })
                            .testTag("preview_sheet_header")
                    ) {
                        Box(
                            Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 6.dp).size(width = 32.dp, height = 4.dp)
                                .clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                                .semantics {
                                    contentDescription = "Drag handle"
                                    expand {
                                        scope.launch { sheet.expand() }
                                        true
                                    }
                                    collapse {
                                        scope.launch { sheet.collapse() }
                                        true
                                    }
                                }
                        )
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).testTag("preview_sheet_title").semantics { heading() }
                            )
                            IconButton(onClick = close, modifier = Modifier.testTag("preview_sheet_close")) { Icon(Icons.Outlined.Close, "Close") }
                        }
                        if (search != null) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                GitHubSearchBrandStack(search)
                                Text(search.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // Reading history must not feed the transcript's own line pacing.
                    CompositionLocalProvider(LocalGitHubLineScope provides null) {
                        PreviewTimeline(group, motion, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Chronological steps with stable keys. New steps append; nothing already read moves. */
@Composable
internal fun PreviewTimeline(group: PreviewTaskGroup, motion: Boolean, modifier: Modifier = Modifier) {
    val activities = group.activities
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (group.live) activities.lastIndex.coerceAtLeast(0) else 0)
    val scope = rememberCoroutineScope()
    val follow = remember(group.id) { PreviewTimelineFollow(group.live) }
    val clock = rememberPreviewClock(group.live, visible = true)
    var reviewed by remember(group.id) { mutableIntStateOf(activities.size) }
    LaunchedEffect(list, follow) { follow.observe(list) }
    LaunchedEffect(activities.size, follow.following) {
        if (follow.following) {
            reviewed = activities.size
            if (activities.isNotEmpty()) follow.scroll { if (motion) list.animateScrollToItem(activities.lastIndex) else list.scrollToItem(activities.lastIndex) }
        }
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("preview_timeline")) {
            itemsIndexed(activities, key = { _, activity -> activity.id }, contentType = { _, activity -> activity.finding }) { index, activity ->
                PreviewTimelineEntry(activity, first = index == 0, last = index == activities.lastIndex, active = group.live && activity.state.live, clock)
            }
        }
        if (!follow.following && activities.size > reviewed) {
            FilledTonalButton(
                onClick = {
                    scope.launch {
                        follow.resume()
                        follow.scroll { list.animateScrollToItem(activities.lastIndex) }
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).testTag("preview_return_to_latest")
            ) {
                Icon(Icons.Outlined.ArrowDownward, null, Modifier.size(18.dp))
                Text("Latest", Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Follows new steps until the reader scrolls away, and again once the reader is back at the end. */
@Stable
internal class PreviewTimelineFollow(live: Boolean) {
    var following by mutableStateOf(live)
        private set
    private var programmatic = false

    suspend fun observe(list: LazyListState) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, more) ->
            if (programmatic) return@collect
            if (moving) {
                if (more) following = false
            } else if (!more && list.layoutInfo.totalItemsCount > 0) {
                following = true
            }
        }
    }

    suspend fun scroll(move: suspend () -> Unit) {
        programmatic = true
        try {
            move()
        } finally {
            programmatic = false
        }
    }

    fun resume() {
        following = true
    }
}

@Composable
private fun PreviewTimelineEntry(activity: MiniPreviewActivity, first: Boolean, last: Boolean, active: Boolean, clock: PreviewClock) {
    val colors = MaterialTheme.colorScheme
    val line = colors.outlineVariant
    val accent = remember(colors.primary, colors.onSurface, colors.surfaceContainer) { previewAccent(colors.primary, colors.onSurface, colors.surfaceContainer) }
    val facts = remember(activity) { previewActivityFacts(activity) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .drawBehind {
                // One quiet line joins the points and leaves a gap around each icon.
                val x = 10.dp.toPx()
                val top = 8.dp.toPx()
                val bottom = 34.dp.toPx()
                if (!first) drawLine(line, Offset(x, 0f), Offset(x, top), 1.5.dp.toPx())
                if (!last) drawLine(line, Offset(x, bottom), Offset(x, size.height), 1.5.dp.toPx())
            }
            .testTag("preview_timeline_entry").semantics(mergeDescendants = true) { }
    ) {
        Box(Modifier.padding(top = 11.dp).size(20.dp), contentAlignment = Alignment.Center) {
            when {
                active -> PreviewSquares(clock, accent, size = 16.dp)
                activity.state == PreviewTaskState.FAILED && !activity.recovered -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = colors.error.copy(alpha = 0.85f))
                activity.state == PreviewTaskState.INTERRUPTED || activity.state == PreviewTaskState.PAUSED -> Icon(Icons.Outlined.PauseCircle, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                activity.state == PreviewTaskState.CANCELLED -> Icon(Icons.Outlined.Cancel, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                else -> Icon(previewIcon(activity.operation), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val rich = activity.finding && activity.detail?.let(GitHubRichSummaryPresentation::isRich) == true
            if (rich) {
                PublicActivitySummary(
                    activity.detail.orEmpty(),
                    animateEntry = false,
                    lineIdentity = activity.id,
                    sourceOwned = !activity.modelAuthored,
                    background = colors.surfaceContainer
                )
            } else if (activity.finding) {
                Text(
                    activity.detail ?: activity.text,
                    modifier = Modifier.testTag("preview_timeline_summary"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = previewSummaryInk(colors.surfaceContainer)
                )
            } else {
                Text(activity.text, style = MaterialTheme.typography.bodyMedium, color = if (active) accent else colors.onSurface)
                activity.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            }
            if (facts.isNotEmpty()) Text(facts, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

/** Recorded facts only: who did it, which attempt it was, how it ended and how long it took. */
internal fun previewActivityFacts(activity: MiniPreviewActivity): String = listOfNotNull(
    activity.agent,
    if (activity.attempt > 1) "Attempt ${activity.attempt}" else null,
    when (activity.state) {
        PreviewTaskState.PENDING -> "Waiting to start"
        PreviewTaskState.WAITING -> "Waiting"
        PreviewTaskState.PAUSED -> "Waiting for you"
        PreviewTaskState.FAILED -> if (activity.recovered) "Failed, then worked on a later attempt" else "Did not finish"
        PreviewTaskState.PARTIALLY_COMPLETED -> "Partly finished"
        PreviewTaskState.CANCELLED -> "Stopped"
        PreviewTaskState.INTERRUPTED -> "Interrupted"
        PreviewTaskState.RETRYING -> "Trying again"
        PreviewTaskState.RECOVERING -> "Recovering"
        PreviewTaskState.ACTIVE, PreviewTaskState.COMPLETED -> null
    },
    activity.elapsedSeconds?.takeIf { it > 0 }?.let { if (it < 60) "$it s" else "${it / 60} min ${it % 60} s" }
).joinToString(" · ")
