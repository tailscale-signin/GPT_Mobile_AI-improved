package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.data.preview.ResearchAssignmentPreview
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal fun promptBackingColor(background: Color, face: Color): Color {
    val middle = lerp(background, face, .5f)
    val a = background.luminance()
    val b = face.luminance()
    return if (middle.luminance() in minOf(a, b)..maxOf(a, b)) middle else background
}

/** Tint only the rendered answer, without re-parsing Markdown or changing attributed source spans. */
@Composable
internal fun Modifier.chatAnswerFeedback(): Modifier {
    val pulse = LocalChatTapPulse.current
    val accent = MaterialTheme.colorScheme.primary
    return drawWithCache {
        val paint = Paint()
        val bounds = Rect(0f, 0f, size.width, size.height)
        onDrawWithContent {
            val strength = pulse.value.coerceIn(0f, 1f)
            if (strength == 0f) {
                drawContent()
            } else {
                paint.colorFilter = ColorFilter.tint(accent.copy(alpha = strength), BlendMode.SrcAtop)
                val canvas = drawContext.canvas
                canvas.saveLayer(bounds, paint)
                try {
                    drawContent()
                } finally {
                    canvas.restore()
                }
            }
        }
    }
}

internal const val REPLY_DURATION_MILLIS = 1_000
internal const val REPLY_DURATION_ALPHA = .4f

private fun Modifier.toggleReplyDuration(shown: MutableState<Boolean>?, consumeUp: Boolean): Modifier {
    if (shown == null) return this
    return semantics {
        onClick(if (shown.value) "Hide response duration" else "Show response duration") {
            shown.value = !shown.value
            true
        }
    }.pointerInput(shown, consumeUp) {
        detectMessageTaps(consumeUp) { shown.value = !shown.value }
    }
}

/** Keep the existing line above the icon stable. A hidden reply has no timer or accessibility node. */
@Composable
private fun ReplyElapsed(timing: GenerationTiming, visible: Boolean, motion: Boolean, delivered: Boolean) {
    val style = MaterialTheme.typography.labelSmall
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    val progress = remember { Animatable(0f) }
    val onScreen by remember { derivedStateOf { progress.value > 0f } }
    Box(Modifier.fillMaxWidth().height(lineHeight).clipToBounds()) {
        if (visible || onScreen) {
            LaunchedEffect(visible, motion) {
                val target = if (visible) 1f else 0f
                if (motion) {
                    // A tap can reverse a partial reveal. Animate only the remaining distance.
                    val duration = if (delivered) CHAT_CONTROLS_REVEAL_MS else REPLY_DURATION_MILLIS
                    val remaining = (abs(target - progress.value) * duration).roundToInt()
                    if (remaining > 0) progress.animateTo(target, tween(remaining)) else progress.snapTo(target)
                } else {
                    progress.snapTo(target)
                }
            }
            val end = timing.completedAt ?: produceState(System.currentTimeMillis() / 1000L, timing.startedAt) {
                while (true) {
                    delay(1000L)
                    value = System.currentTimeMillis() / 1000L
                }
            }.value
            Text(
                text = workedTimeText(end - timing.startedAt),
                modifier = Modifier.graphicsLayer {
                    val fraction = when {
                        motion -> progress.value
                        visible -> 1f
                        else -> 0f
                    }
                    alpha = fraction
                    translationX = if (delivered) (fraction - 1f) * 12.dp.toPx() else 0f
                    translationY = (1f - fraction) * size.height
                }.testTag("response_elapsed"),
                style = style,
                maxLines = 1,
                color = MaterialTheme.colorScheme.primary.copy(alpha = REPLY_DURATION_ALPHA)
            )
        }
    }
}

@Composable
internal fun ReplyIconRow(
    icon: (@Composable () -> Unit)?,
    progress: Boolean,
    diagnostics: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    activityToggleTag: String?,
    stars: QuietStars? = null,
    modeClock: PreviewClock? = null,
    trailing: @Composable () -> Unit = {}
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (diagnostics) {
            IconButton(
                onClick = { onExpandedChange(!expanded) },
                modifier = Modifier.testTag(activityToggleTag ?: "chat_activity_history").semantics {
                    contentDescription = if (expanded) "Hide diagnostics" else "Show diagnostics"
                }
            ) {
                if (icon != null) icon() else GPTMobileIcon(loading = false)
            }
        } else {
            icon?.invoke()
        }
        Box(Modifier.weight(1f)) {
            if (progress) {
                val tint = LocalReplyTint.current
                if (tint != null) {
                    ModeProgress(tint, modeClock ?: rememberPreviewClock(true, true))
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                }
            } else {
                // The history slot already reserves 48 dp, even when its button is hidden.
                QuietStarsLayer(stars, Modifier.fillMaxWidth().height(48.dp), header = true)
            }
        }
        trailing()
    }
}

@Composable
private fun ReplyHistoryButton(visible: Boolean, expanded: Boolean, motion: Boolean, onClick: () -> Unit) {
    val enter = if (motion) CHAT_CONTROLS_REVEAL_MS else 0
    val exit = if (motion) CHAT_CONTROLS_HIDE_MS else 0
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(if (motion) 280 else 0), label = "preview disclosure")
    // Always reserve the same height, including while controls are hidden.
    Box(Modifier.size(48.dp)) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(enter)) + slideInVertically(tween(enter)) { it / 4 },
            exit = fadeOut(tween(exit)) + slideOutVertically(tween(exit)) { it / 4 }
        ) {
            IconButton(enabled = visible, onClick = onClick, modifier = Modifier.testTag("reply_preview_toggle")) {
                ThemeIcon(
                    Icons.Rounded.KeyboardArrowUp,
                    if (expanded) "Hide preview history" else "Show preview history",
                    modifier = Modifier.rotate(rotation),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

internal const val PREVIEW_MERGE_MS = 1_000
private const val PREVIEW_RESIZE_MS = 240

/** Only a delivered answer ends the public preview. Never infer success from loading going idle. */
internal fun replyDelivered(status: String?, available: Boolean, pending: Boolean, error: Boolean): Boolean =
    available && !pending && !error && (status == null || status == AgentRunStatus.COMPLETED)

/** Only holds a projected, redacted feed while the run is visible. No raw tool events are copied. */
internal class ReplyPreviewSession {
    var lastVisible: PreviewTaskFeed? = null
        private set
    var streamed = false
        private set

    fun observe(feed: PreviewTaskFeed, answerVisible: Boolean, pending: Boolean) {
        if (!pending) {
            lastVisible = null
            streamed = false
            return
        }
        if (feed.groups.isNotEmpty()) lastVisible = feed
        if (answerVisible) streamed = true
    }
}

internal fun previewExitAlpha(fraction: Float) = 1f - (fraction / .6f).coerceIn(0f, 1f)
internal fun answerEntryAlpha(fraction: Float) = ((fraction - .2f) / .55f).coerceIn(0f, 1f)
internal fun previewHeightFraction(fraction: Float): Float {
    val t = ((fraction - .4f) / .6f).coerceIn(0f, 1f)
    return 1f - t * t * (3f - 2f * t)
}

/** Collapse the measured slot without moving text upward during the downward fade. */
private fun Modifier.mergePreview(progress: Animatable<Float, *>): Modifier =
    clearAndSetSemantics { }.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val height = (child.height * previewHeightFraction(progress.value)).roundToInt().coerceAtLeast(constraints.minHeight)
        layout(child.width, height) {
            child.placeWithLayer(0, 0) {
                alpha = previewExitAlpha(progress.value)
                translationY = (1f - alpha) * minOf(56.dp.toPx(), child.height * .65f)
            }
        }
    }

@Composable
internal fun ChatReplyPresentation(
    identity: Any,
    input: PreviewTaskInput,
    combined: PreviewTaskFeed?,
    events: List<ToolEvent>,
    timing: GenerationTiming?,
    delivered: Boolean,
    pending: Boolean,
    running: Boolean,
    animate: Boolean,
    hasError: Boolean,
    showOutcome: Boolean,
    diagnostics: Boolean,
    debugExpanded: Boolean,
    onDebugChange: (Boolean) -> Unit,
    icon: @Composable () -> Unit,
    origin: @Composable () -> Unit = {},
    delivery: GhostDelivery? = null,
    stars: QuietStars? = null,
    previewBackground: Color = previewCanvas(appBaseBackground()),
    agentInvocations: List<ModelInvocation> = emptyList(),
    ultra: Boolean = false,
    gatewayActiveAgents: Set<Int> = emptySet(),
    answer: @Composable () -> Unit
) {
    val motion = LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects
    val controls = LocalChatControlsVisible.current
    val session = remember(identity, input.privateChat, input.privateValues) { ReplyPreviewSession() }
    // Toolbars may be pinned or absent during generation. Do not restore this toggle across replies.
    val available = timing?.takeIf { it.completedAt != null || running }
    val elapsed = remember(session, available != null, delivered) { mutableStateOf(false) }
    val tap = elapsed.takeIf { available != null && LocalResponseHighlights.current?.editing != true }
    val summaryTap = Modifier.toggleReplyDuration(tap, consumeUp = true)
    val ordinary = combined ?: run {
        val projector = remember(session) { PreviewTaskProjector() }
        remember(input, projector) { projector.project(input) }
    }
    val projected = remember(ordinary, agentInvocations, input, ultra, running, gatewayActiveAgents) {
        ordinary.withAgentPreviews(input.runId, agentInvocations, ultra, running, input.answerVisible, gatewayActiveAgents, researchInput = input)
    }
    // Hold a disappearing preparation row through the first streamed token or a delivery hold.
    // The run and its final text may be emitted by separate database flows.
    val awaitingText = !delivered && !hasError && input.runStatus == AgentRunStatus.COMPLETED && !input.answerVisible
    val feed = if (awaitingText || pending && projected.groups.isEmpty()) session.lastVisible ?: projected else projected
    val outgoing = remember(session, delivered) { if (delivered) session.lastVisible else null }
    // A live answer or a new one-shot delivery already paints its own letters.
    // A second entry fade here would hide the first 200 ms of that reveal.
    val streamed = remember(session, delivered) { session.streamed || delivery != null }
    SideEffect { session.observe(feed, input.answerVisible, pending || awaitingText) }
    val merge = remember(session, delivered) { Animatable(if (outgoing != null && motion && animate) 0f else 1f) }
    var merging by remember(merge) { mutableStateOf(merge.value < 1f) }
    LaunchedEffect(merge, motion, animate) {
        if (merging) {
            if (motion && animate) merge.animateTo(1f, tween(PREVIEW_MERGE_MS, easing = LinearEasing)) else merge.snapTo(1f)
            merging = false
        }
    }
    var expanded by remember(session, delivered, controls) { mutableStateOf(false) }
    val history = if (projected.groups.isNotEmpty()) projected else outgoing
    val hasHistory = delivered && history != null && history.groups.isNotEmpty()
    val tint = LocalReplyTint.current
    // Only the header and activity rows need the continuous clock. A long answer can
    // stay on screen after both have scrolled away.
    var headerVisible by remember(session) { mutableStateOf(false) }
    val activeMode = running && tint != null && !hasError
    val trackHeader = if (tint != null) {
        Modifier.onGloballyPositioned { headerVisible = it.isAttached && !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    val iconClock = if (tint != null) {
        key(session, tint) {
            rememberPreviewClock(
                live = activeMode || tint == ReplyTint.Ultra,
                visible = headerVisible,
                motion = animate && motion && rememberPreviewMotionAllowed(),
                frameIntervalMillis = if (activeMode) 0L else 80L
            )
        }
    } else {
        null
    }
    // The idle cosmos may drift; completed progress must still settle normally.
    val headerClock = iconClock.takeIf { activeMode }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
        if (available != null) {
            key(session) { ReplyElapsed(available, elapsed.value, motion && animate, delivered) }
        }
        ReplyIconRow(
            {
                Box(Modifier.then(trackHeader)) {
                    ModeGlyph(iconClock, generating = activeMode, icon = icon)
                    if (tint != null) {
                        CompletionLights(
                            identity = identity,
                            tint = tint,
                            pending = (running || pending || awaitingText) && !hasError,
                            delivered = delivered && !hasError,
                            enabled = animate && motion && headerVisible,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }
            },
            running && !LocalChatProgressInHeader.current && !LocalUniversalProgressInHeader.current,
            diagnostics,
            debugExpanded,
            onDebugChange,
            "chat_diagnostics_toggle",
            stars,
            headerClock
        ) {
            ReplyHistoryButton(controls && hasHistory, expanded, motion) { expanded = !expanded }
        }
        origin()
        val rows: @Composable () -> Unit = {
            if (merging || !delivered) {
                val visible = if (merging && outgoing != null) outgoing else feed
                PreviewTaskGroups(
                    visible.groups,
                    events,
                    animate,
                    if (merging) Modifier.mergePreview(merge) else Modifier,
                    visible.opening,
                    // Cached work can outlive the actual task during a delivery hold or handoff.
                    history = merging || visible !== projected || !running,
                    summaryModifier = if (merging) Modifier else summaryTap,
                    // Live preview rows keep their own viewport clock. Scrolling the logo
                    // offscreen must not freeze agent lines that are still visible below it.
                    background = previewBackground
                )
            } else if (hasHistory) {
                val duration = if (motion) 300 else 0
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically(tween(duration), expandFrom = Alignment.Top) + fadeIn(tween(duration)),
                    exit = shrinkVertically(tween(duration), shrinkTowards = Alignment.Top) + fadeOut(tween(duration))
                ) {
                    PreviewTaskGroups(
                        history.groups,
                        events,
                        false,
                        opening = history.opening,
                        history = true,
                        summaryModifier = summaryTap,
                        background = previewBackground
                    )
                }
            }
        }
        // A resize animation clips to the old row height. Give a new finding its full
        // bounds on the first frame while keeping the live task and icon clocks running.
        val resizeTasks = !delivered && motion && animate && feed.opening == null && feed.groups.none { it.summary != null }
        Box(if (resizeTasks) Modifier.animateContentSize(tween(PREVIEW_RESIZE_MS, easing = FastOutSlowInEasing)) else Modifier) {
            if (input.stepNotices || combined != null) {
                Column { rows() }
            } else {
                UniversalChatActivityFeed(input, animate, debugExpanded, hasError, showOutcome, rows)
            }
        }
    }
    // Keep the answer mounted throughout the transition, including any existing selection.
    val entry = if (merging && !streamed) Modifier.graphicsLayer { alpha = answerEntryAlpha(merge.value) } else Modifier
    val sweep = rememberAnswerSweepArea(delivered && animate && motion && !running && !hasError)
    // A timing tap must not close an expanded history and move the answer under the finger.
    val position = LocalChatAnswerPosition.current?.answer?.takeIf { input.answerVisible } ?: Modifier
    Box(Modifier.fillMaxWidth().then(position).holdHeight(writing = pending || awaitingText).then(entry).then(sweep?.measure ?: Modifier).toggleReplyDuration(tap, consumeUp = expanded)) {
        QuietStarsLayer(stars, Modifier.matchParentSize())
        CompositionLocalProvider(
            LocalGhostDelivery provides delivery,
            LocalAnswerSweepArea provides sweep,
            LocalQuietStars provides stars,
            content = answer
        )
    }
}

// Only project public role names and recorded outcomes. A provider completion is not a verified finding.
internal fun PreviewTaskFeed.withAgentPreviews(
    runId: String,
    invocations: List<ModelInvocation>,
    ultra: Boolean,
    running: Boolean,
    answering: Boolean,
    gatewayActiveAgents: Set<Int> = emptySet(),
    researchInput: PreviewTaskInput? = null
): PreviewTaskFeed {
    if (!ultra) return this
    val researchRows = researchInput?.takeIf { it.runId == runId }?.let {
        ResearchAssignmentPreview.groups(it.copy(active = running && it.active))
    }.orEmpty()
    val scoped = invocations.filter { it.parentRunId == runId }
    val workers = scoped.filter { invocation ->
        invocation.kind.startsWith("ultra-advisor-") || invocation.kind in ultraWorkerKinds
    }.distinctBy { it.id }.sortedWith(compareBy({ it.startedAt }, { it.id }))
    val main = running && (workers.isEmpty() && gatewayActiveAgents.isEmpty() && researchRows.none { it.live } || scoped.any { it.kind in writerKinds && it.status == "RUNNING" })
    val activeTool = groups.lastOrNull { it.live && it.activities.any { step -> step.toolName != null && step.state.live } }.takeIf { running }
    if (workers.isEmpty() && researchRows.isEmpty() && !main && activeTool == null && (!running || gatewayActiveAgents.isEmpty())) return this
    // Keep separate calls even when two workers use the same provider, model and role.
    val rows = workers.mapIndexed { index, call ->
        val role = call.kind.removePrefix("ultra-advisor-")
        val task = when (role) {
            "approach" -> "Reviewing evidence"
            "challenge", "reviewer", "intelligence-review" -> "Checking for gaps"
            "community" -> "Comparing community reports"
            "chronology", "history" -> "Checking the timeline"
            "investigation" -> "Checking the latest reports"
            "document" -> "Checking report pages"
            "editorial" -> "Organizing the answer"
            "visual" -> "Reviewing photo opportunities"
            "analyst" -> "Summarizing findings"
            "github-incident-worker" -> "Investigating the issue"
            "github-source-worker" -> "Reading repository context"
            "github-evidence-verifier" -> "Checking repository evidence"
            "intelligence-plan" -> "Planning the work"
            "intelligence-repair" -> "Revising the answer"
            else -> "Thinking"
        }
        val state = when (call.status) {
            "RUNNING" -> if (running) PreviewTaskState.ACTIVE else PreviewTaskState.INTERRUPTED
            "COMPLETED" -> PreviewTaskState.COMPLETED
            "FAILED" -> PreviewTaskState.FAILED
            "CANCELLED" -> PreviewTaskState.CANCELLED
            else -> PreviewTaskState.INTERRUPTED
        }
        val id = "ultra:$runId:${call.id}"
        val label = "Agent ${index + 2}"
        val outcome = when (state) {
            PreviewTaskState.COMPLETED -> "Response received"
            PreviewTaskState.ACTIVE -> task
            PreviewTaskState.CANCELLED -> "Stopped"
            else -> "No finished response"
        }
        val summary = if (state == PreviewTaskState.COMPLETED && call.outputTokens > 0) {
            val text = when (role) {
                "approach" -> "The evidence review is ready for the main answer."
                "challenge", "reviewer" -> "The second review is ready to compare with the first."
                "document" -> "The report page review is ready."
                "analyst" -> "The analyst returned a summary of the available evidence."
                "visual" -> "The visual review is ready. Photo availability is checked separately."
                "community" -> "The community review is ready for comparison."
                "history", "chronology" -> "The timeline review is ready."
                else -> null
            }
            text?.let { PreviewSummary("$id:summary", id, it, emptyList(), it) }
        } else {
            null
        }
        PreviewTaskGroup(
            id = id,
            runId = runId,
            title = "$label: $outcome",
            activeText = if (state.live) "$label: $task" else null,
            operation = PreviewOperation.MODEL_CONSULTATION,
            activeOperation = if (state.live) PreviewOperation.MODEL_CONSULTATION else null,
            state = state,
            activities = emptyList(),
            summary = summary,
            live = state.live
        )
    }
    // Preserve tool milestones, waits and grounded summaries from the ordinary projector.
    val writer = if (main || activeTool != null) {
        val action = activeTool?.headline ?: if (answering) "Writing the answer" else "Thinking"
        val title = "Agent 1: $action"
        val operation = activeTool?.activeOperation ?: activeTool?.operation
            ?: if (answering) PreviewOperation.FINAL_ANSWER else PreviewOperation.THINKING
        listOf(
            PreviewTaskGroup(
                id = "ultra:$runId:writer",
                runId = runId,
                title = title,
                activeText = title,
                operation = operation,
                activeOperation = operation,
                state = PreviewTaskState.ACTIVE,
                activities = activeTool?.activities.orEmpty(),
                summary = activeTool?.summary,
                live = true
            )
        )
    } else {
        emptyList()
    }
    val working = main || rows.any { it.live } || researchRows.any { it.live } || running && gatewayActiveAgents.isNotEmpty()
    val retained = groups.filterNot {
        // An empty draft groups under ORGANIZING while its live phase is THINKING.
        // Keep explicit waits, tool milestones and summaries, even during delegation.
        working &&
            it.runId == runId &&
            it.live &&
            it.state == PreviewTaskState.ACTIVE &&
            (it.activeOperation ?: it.operation) == PreviewOperation.THINKING &&
            it.activities.isEmpty() &&
            it.summary == null
    }
    val gatewayRows = if (running) {
        gatewayActiveAgents.sorted().map { index ->
            // Gateway numbers start at one and must survive local worker arrivals.
            val title = "Gateway reviewer $index: Checking findings"
            PreviewTaskGroup(
                id = "ultra:$runId:gateway:$index",
                runId = runId,
                title = title,
                activeText = title,
                operation = PreviewOperation.MODEL_CONSULTATION,
                activeOperation = PreviewOperation.MODEL_CONSULTATION,
                state = PreviewTaskState.ACTIVE,
                activities = emptyList(),
                live = true
            )
        }
    } else {
        emptyList()
    }
    return copy(groups = retained.filterNot { it.id == activeTool?.id } + writer + rows + researchRows + gatewayRows)
}

private val writerKinds = setOf("primary", "synthesis", "answer_contract_rewrite", "provider_output_limit_continuation")

private val ultraWorkerKinds = setOf(
    "delegate",
    "reviewer",
    "github-incident-worker",
    "github-source-worker",
    "github-evidence-verifier",
    "intelligence-plan",
    "intelligence-review",
    "intelligence-repair"
)
