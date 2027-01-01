package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubChatPresence
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground

private val LocalQuestionHeader = androidx.compose.runtime.compositionLocalOf<(@Composable () -> Unit)?> { null }

/** Keep the editor out of the scrolling notice strip. Its footer must always have a finite viewport. */
@Composable
internal fun GitHubDecisionDock(
    decisions: List<GitHubChatDecision>,
    reopen: Pair<String, Int>?,
    viewportHeight: androidx.compose.ui.unit.Dp,
    content: @Composable (GitHubChatDecision) -> Unit
) {
    if (decisions.isEmpty()) return
    Column(Modifier.fillMaxWidth().heightIn(max = (viewportHeight * 0.5f).coerceIn(96.dp, 440.dp))) {
        GitHubDecisionQueue(decisions, reopen, content)
    }
}

/** Only one card occupies the composer; the complete queue remains directly reachable. */
@Composable
internal fun GitHubDecisionQueue(decisions: List<GitHubChatDecision>, reopen: Pair<String, Int>? = null, content: @Composable (GitHubChatDecision) -> Unit) {
    if (decisions.isEmpty()) return
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(reopen) {
        if (reopen != null && decisions.any { it.id == reopen.first }) selectedId = reopen.first
    }
    val active = decisions.firstOrNull { it.id == selectedId }
        ?: decisions.firstOrNull { it.answer == null }
        ?: decisions.first()
    val index = decisions.indexOf(active)
    Column(Modifier.fillMaxWidth().testTag("github_decision_queue")) {
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1} of ${decisions.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (decisions.size > 1) {
                    IconButton(onClick = { selectedId = decisions[(index - 1 + decisions.size) % decisions.size].id }, modifier = Modifier.testTag("github_decision_previous")) {
                        Icon(Icons.Rounded.ChevronLeft, "Previous choice", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { selectedId = decisions[(index + 1) % decisions.size].id }, modifier = Modifier.testTag("github_decision_next")) {
                        Icon(Icons.Rounded.ChevronRight, "Next choice", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        // Each queued choice owns its editor until the choice leaves the queue.
        decisions.forEach { decision ->
            key(decision.id) {
                val editor = rememberSaveableStateHolder()
                if (decision.id == active.id) {
                    editor.SaveableStateProvider(decision.id) {
                        androidx.compose.runtime.CompositionLocalProvider(LocalQuestionHeader provides header) { content(decision) }
                    }
                }
            }
        }
    }
}

/** An acknowledged choice is a receipt, not another unanswered form. */
@Composable
internal fun GitHubSavedDecisionActions(decisions: List<GitHubChatDecision>, busy: Boolean, onContinue: (String) -> Unit, onStop: (String) -> Unit) {
    decisions.forEach { decision ->
        key(decision.id) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("github_saved_decision_${decision.id}"), verticalAlignment = Alignment.CenterVertically) {
                Text(if (busy) "Continuing" else "Ready to continue", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { onContinue(decision.id) }, enabled = !busy) { Text("Continue") }
                TextButton(onClick = { onStop(decision.id) }) { Text("Stop task") }
            }
        }
    }
}

@Composable
internal fun GitHubDecisionCard(
    decision: GitHubChatDecision,
    waiting: Boolean,
    onAnswer: (Int?, String?) -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    runStartedMs: Long? = null,
    observedWorkMs: Long? = null,
    compact: Boolean = false,
    reopen: Pair<String, Int>? = null,
    reviewClose: (() -> Unit)? = null,
    tint: ReplyTint? = LocalReplyTint.current
) = QuestionTheme(tint) {
    var selected by rememberSaveable(decision.id, decision.options) { mutableStateOf<Int?>(null) }
    var minimized by rememberSaveable(decision.id) { mutableStateOf(false) }
    var seenOpen by remember(decision.id) { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(reopen) {
        if (reopen?.first == decision.id && seenOpen != reopen.second) {
            seenOpen = reopen.second
            minimized = false
        }
    }
    var answer by rememberSaveable(decision.id) { mutableStateOf("") }
    var expanded by rememberSaveable(decision.id) { mutableStateOf(false) }
    val showDetails = !compact || expanded || decision.fixturePlan != null
    val revisionInput = decision.options.any { it.enterValue }
    val validAnswer = if (revisionInput) dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison.acceptsBaselineInput(answer) else answer.isNotBlank()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    var dialog by rememberSaveable(decision.id) { mutableStateOf(false) }
    var readable by remember(decision.id) { mutableStateOf(false) }
    val monitor = compact && decision.requiresAnswer && !minimized && !dialog
    LaunchedEffect(monitor, readable) {
        // Give placement and IME animations a chance to finish. A clipped/zero-height
        // editor or one which never reports placement gets a separate window.
        if (monitor && !readable) {
            kotlinx.coroutines.delay(450)
            dialog = true
        }
    }
    val minimize = {
        dialog = false
        readable = false
        minimized = true
    }
    if (minimized && decision.answer == null) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).questionOutline(16.dp, active = false),
            shape = shape,
            colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                TextButton(onClick = { minimized = false }, modifier = Modifier.fillMaxWidth().testTag("github_decision_reopen")) { Text("Resume question") }
                LocalQuestionHeader.current?.invoke()
            }
        }
        return@QuestionTheme
    }
    val minimumVisible = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    // Hoist the draft, selection and queue above both hosts. Moving to the
    // fallback must never submit, clear or clone the person's answer.
    val form: @Composable () -> Unit = {
        Card(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(horizontal = if (dialog) 4.dp else 12.dp, vertical = 6.dp).testTag("github_decision_${decision.id}").questionOutline(16.dp, active = decision.requiresAnswer),
            shape = shape,
            colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            border = if (tint == null) BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)) else null
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
                    val header = LocalQuestionHeader.current
                    if (header != null) {
                        header()
                    } else {
                        Text(if (decision.answer == null) "1 of 1" else "Choice saved", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                }
                if (compact) {
                    IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("github_decision_details")) {
                        Icon(Icons.Rounded.Info, if (expanded) "Hide details" else "Show details")
                    }
                }
                if (decision.answer == null) {
                    IconButton(onClick = minimize) {
                        Icon(Icons.Rounded.Close, "Minimize question", tint = colors.onSurface)
                    }
                }
            }
            Column(
                Modifier.weight(1f, fill = false)
                    .fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        if (monitor) {
                            val visible = coordinates.boundsInWindow()
                            readable = visible.height >= minimumVisible && visible.width >= minimumVisible
                        }
                    }
                    .testTag("github_decision_body")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    decision.question,
                    modifier = Modifier.testTag("github_decision_question").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurface
                )
                if (showDetails) {
                    decision.offeredAtMillis?.takeIf { !decision.automatic }?.let { started ->
                        val now by produceState(System.currentTimeMillis(), decision.id, decision.answeredAtMillis) {
                            while (decision.answer == null) {
                                value = System.currentTimeMillis()
                                kotlinx.coroutines.delay(1_000)
                            }
                        }
                        val seconds = ((decision.answeredAtMillis ?: now) - started).coerceAtLeast(0) / 1000
                        val label = when {
                            decision.answer != null -> "Decision time"
                            revisionInput -> "Waiting for baseline selection"
                            else -> "Waiting for your choice"
                        }
                        Text("$label · ${seconds / 60}m ${seconds % 60}s", style = MaterialTheme.typography.labelMedium)
                        runStartedMs?.takeIf { it <= started }?.let { beginning ->
                            Text("Elapsed ${dev.chungjungsoo.gptmobile.data.github.githubElapsedTime(beginning, decision.answeredAtMillis ?: now)}", style = MaterialTheme.typography.bodySmall)
                        }
                        observedWorkMs?.let { duration ->
                            Text("Recorded model and tool time before this choice · ${dev.chungjungsoo.gptmobile.data.github.githubElapsedTime(0, duration)}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (decision.answer == null && decision.persistent) Text("This choice remains saved after restart. Waiting does not use model requests, worker capacity or active task time.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (decision.context.isNotBlank()) Text(decision.context, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    decision.fixturePlan?.let { plan -> Text(dev.chungjungsoo.gptmobile.data.github.GitHubFixtureApproval.render(plan), style = MaterialTheme.typography.bodySmall) }
                }
                if (decision.answer == null || reviewClose != null) {
                    Column(Modifier.fillMaxWidth().selectableGroup()) {
                        decision.options.forEachIndexed { index, option ->
                            val checked = (if (reviewClose != null) decision.selectedOption else selected) == index
                            val interaction = if (reviewClose == null) {
                                Modifier.selectable(checked, role = Role.RadioButton, onClick = { selected = index })
                            } else {
                                Modifier.semantics { this.selected = checked }
                            }
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .then(interaction)
                                    .testTag("github_decision_option_$index"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                RadioButton(selected = checked, onClick = null)
                                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                    Text(option.label, style = MaterialTheme.typography.bodyMedium)
                                    if (decision.recommended == index) Text("Suggested", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    if ((showDetails || checked) && option.detail.isNotBlank()) {
                                        Text(option.detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    if (reviewClose != null) {
                        if (decision.selectedOption == null) {
                            Text("Your answer", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            androidx.compose.foundation.text.selection.SelectionContainer { Text(decision.answer.orEmpty()) }
                        }
                        if (decision.automatic) Text("Suggested option selected automatically", style = MaterialTheme.typography.bodySmall)
                        decision.answeredAtMillis?.let {
                            Text("Saved ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))}", style = MaterialTheme.typography.bodySmall)
                        }
                        decision.expectedHeadSha?.let { Text("Source revision ${it.take(12)}", style = MaterialTheme.typography.bodySmall) }
                    } else if (decision.fixturePlan == null) {
                        OutlinedTextField(
                            value = answer,
                            onValueChange = {
                                answer = it.take(2000)
                                selected = null
                            },
                            modifier = Modifier.fillMaxWidth().testTag("github_decision_custom"),
                            label = { Text(if (revisionInput) "Commit, tag or branch" else "Your answer") },
                            minLines = 2,
                            maxLines = 5,
                            supportingText = {
                                Text(
                                    when {
                                        revisionInput -> "Enter one revision, for example main or v1.0."
                                        selected?.let { decision.options.getOrNull(it)?.enterValue == false } == true && answer.isNotBlank() -> "Only the selected option will be sent."
                                        else -> "Waiting for your answer"
                                    }
                                )
                            }
                        )
                    }
                } else {
                    decision.bubble()?.let { GitHubDecisionBubble(it) }
                    if (!waiting && !decision.cancelled) Button(onClick = onResume, modifier = Modifier.fillMaxWidth(), colors = questionButtonColors()) { Text("Continue with my choice") }
                }
                if (reviewClose == null && (showDetails || decision.answer != null)) TextButton(onClick = onStop) { Text("Stop this task") }
            }
            if (reviewClose != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = reviewClose) { Text("Close") }
                }
            } else if (decision.answer == null) {
                val choice = selected?.takeIf { decision.options.getOrNull(it)?.enterValue == false }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (compact && !showDetails) {
                        IconButton(onClick = onStop, modifier = Modifier.testTag("github_decision_stop")) {
                            Icon(Icons.Rounded.StopCircle, "Stop task", tint = colors.onSurfaceVariant)
                        }
                    }
                    TextButton(onClick = minimize) { Text("Later") }
                    Button(
                        onClick = { if (choice != null) onAnswer(choice, null) else onAnswer(null, answer) },
                        enabled = choice != null || (decision.fixturePlan == null && validAnswer),
                        colors = questionButtonColors(),
                        modifier = Modifier.testTag("github_decision_send")
                    ) { Text("Send") }
                }
            }
        }
    }
    if (dialog && decision.requiresAnswer) {
        Dialog(onDismissRequest = minimize) {
            Column(Modifier.testTag("github_decision_dialog")) { form() }
        }
    } else {
        form()
    }
}

@Composable
internal fun PublicActivitySummary(
    text: String,
    animateEntry: Boolean,
    lineIdentity: Any,
    sourceOwned: Boolean,
    background: Color = appBaseBackground()
) {
    val ink = previewSummaryInk(background)
    val entry = rememberGitHubActivityEntry(animateEntry)
    if (dev.chungjungsoo.gptmobile.data.github.GitHubRichSummaryPresentation.isRich(text)) {
        // The normal Markdown renderer already supports headings, bullets and
        // bounded tables. Keep earlier plain summaries on their measured Text path.
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .graphicsLayer { alpha = entry.value }
                .testTag("github_activity_rich_summary")
                .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalCompleteMarkdownContent provides true,
                LocalPreviewSummaryInk provides ink,
                androidx.compose.material3.LocalContentColor provides ink
            ) {
                ChatMarkdown(
                    content = text,
                    contentIdentity = "github-rich-summary:$lineIdentity",
                    streaming = false,
                    animateStreaming = false,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (sourceOwned) GitHubRichSummaryChart(text)
        }
    } else {
        GitHubActivityCrossfade(
            text,
            // Preserve complete historical paragraphs and measured text layouts.
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).graphicsLayer { alpha = entry.value }
        ) { displayed, current ->
            Text(
                displayed,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.5.em),
                color = ink,
                modifier = Modifier.fillMaxWidth().then(
                    if (current) {
                        Modifier.testTag("github_activity_summary")
                            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
                    } else {
                        Modifier
                    }
                )
            )
        }
    }
}

@Composable
internal fun GitHubChatPresenceEffect(chatId: Int?) {
    val owner = remember { java.util.UUID.randomUUID().toString() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle, chatId) {
        fun update() {
            if (chatId != null && chatId > 0 && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) GitHubChatPresence.show(owner, chatId) else GitHubChatPresence.hide(owner)
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer)
        update()
        onDispose {
            lifecycle.removeObserver(observer)
            GitHubChatPresence.hide(owner)
        }
    }
}
