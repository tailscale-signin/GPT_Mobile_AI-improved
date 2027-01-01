package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.ACCESS_CHECK
import dev.chungjungsoo.gptmobile.data.workspace.AssistCheck
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistOutcome
import dev.chungjungsoo.gptmobile.data.workspace.AssistPublicChecks
import dev.chungjungsoo.gptmobile.data.workspace.LOCAL_CHECK
import dev.chungjungsoo.gptmobile.data.workspace.eligible
import dev.chungjungsoo.gptmobile.data.workspace.hasLocalSource
import dev.chungjungsoo.gptmobile.data.workspace.latestCheckLabel
import dev.chungjungsoo.gptmobile.data.workspace.nextLocal
import dev.chungjungsoo.gptmobile.data.workspace.nextWake
import dev.chungjungsoo.gptmobile.data.workspace.visibleHighlight
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AssistCadence
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AssistNextCheck
import dev.chungjungsoo.gptmobile.presentation.ui.setting.statusLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AssistImage(path: String) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1280) {
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            }
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(path, options)
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), "Completed Studio image", Modifier.fillMaxWidth().heightIn(max = 480.dp), contentScale = ContentScale.Fit)
    }
}

private fun networkWait(context: Context, wifi: Boolean): String? = try {
    val service = context.getSystemService(ConnectivityManager::class.java)
    val caps = service?.getNetworkCapabilities(service.activeNetwork)
    when {
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true -> "Waiting for internet"
        wifi && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> "Waiting for an unmetered connection"
        else -> null
    }
} catch (_: SecurityException) {
    "Check network access"
}

private fun AssistFeedState.sourceLabel(source: String): String =
    if (source == LOCAL_CHECK) "Nearby" else follows.find { it.id == source }?.name ?: "Virtual Assist"

@Composable
private fun briefStatus(state: AssistHomeState, feed: AssistFeedState): String {
    val context = LocalContext.current
    val options by state.vm.options.collectAsStateWithLifecycle()
    val checking by state.vm.checking.collectAsStateWithLifecycle()
    val access by state.vm.blocker.collectAsStateWithLifecycle(initialValue = null)
    val now = state.now.toInstant().toEpochMilli()
    val next = feed.nextWake(now)
    val latest = feed.activity.firstOrNull()
    val wait by produceState<String?>(null, state.now, next, options.unmetered) {
        value = if (next == null || next > now) null else withContext(Dispatchers.IO) { networkWait(context, options.unmetered) }
    }
    return when {
        checking -> {
            val progress by state.vm.progress.collectAsStateWithLifecycle()
            progress?.let { "Checking ${it.position} of ${it.total} · ${feed.sourceLabel(it.source)}" } ?: "Checking for changes…"
        }
        !feed.preferences.publicChecks -> "Public checks are off · Reminders still work"
        feed.follows.isEmpty() && !feed.hasLocalSource -> "Follow a topic or team to get updates"
        next == null -> "No active sources · Review Following"
        access != null -> access.orEmpty()
        wait != null -> wait.orEmpty()
        latest?.outcome == AssistOutcome.BLOCKED && latest.source == ACCESS_CHECK -> feed.status
        feed.automaticResumeAt > now && feed.requested.isEmpty() -> "Automatic checks resume after ${AssistPublicChecks.date(feed.automaticResumeAt)}"
        feed.requested.isNotEmpty() && next > now -> "Waiting to retry · ${AssistPublicChecks.date(next)}"
        next <= now -> "Queued · Android schedules the check"
        else -> "${feed.latestCheckLabel()} · Next after ${AssistPublicChecks.date(next)}"
    }
}

@Composable
internal fun AssistSummary(state: AssistHomeState, feed: AssistFeedState, open: () -> Unit) {
    val card = state.bubble ?: state.cards.firstOrNull()
    val item = card?.display(state.preferences.hideScores)
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("assist_home_highlights"), shape = RoundedCornerShape(20.dp)) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(colors.primaryContainer.copy(alpha = 0.54f), colors.surfaceContainerHigh))).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text("Today’s brief  ›", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            val title = if (card?.reminder != null) item?.detail else item?.title
            Text(title ?: briefStatus(state, feed), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item != null) Text(assistSourceLabel(item, state.now), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun AssistBrief(
    state: AssistHomeState,
    feed: AssistFeedState,
    saved: List<AssistHomeCard>,
    details: (String) -> Unit,
    settings: () -> Unit,
    close: () -> Unit,
    catchUp: (List<String>) -> Unit
) {
    val vm = state.vm
    val now = state.now.toInstant().toEpochMilli()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val access by vm.blocker.collectAsStateWithLifecycle(initialValue = null)
    val status = briefStatus(state, feed)
    val available = !checking && access == null && feed.preferences.publicChecks
    val review = access != null || feed.activity.firstOrNull()?.outcome == AssistOutcome.BLOCKED
    var tab by rememberSaveable { mutableStateOf("Today") }
    val options by vm.options.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("Your brief", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = settings) { Text("Settings") }
            TextButton(onClick = close) { Text("Close") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (label in listOf("Today", "Following", "Activity", "Saved")) {
                FilterChip(selected = tab == label, onClick = { tab = label }, label = { Text(label) })
            }
        }
        androidx.compose.runtime.key(tab) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                item {
                    if (tab == "Today" && state.cards.isNotEmpty()) {
                        BriefOverview(state, feed, details, catchUp)
                    }
                    if (checking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    if (vm.error.isNotBlank()) Text(vm.error, color = MaterialTheme.colorScheme.error)
                    if (state.projects.unavailable) Text("Project results unavailable · Review access in Settings")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (checking || feed.requested.isNotEmpty()) TextButton(onClick = vm::cancelRefresh) { Text("Cancel check") }
                        if (review || feed.nextWake(now) == null) {
                            TextButton(onClick = settings) { Text(if (review) "Review access" else "Add a source") }
                        }
                        if (available && feed.nextWake(now) != null && feed.requested.isEmpty()) {
                            TextButton(onClick = vm::refreshFeed) { Text("Check now") }
                        }
                        if (state.voice != null) {
                            TextButton(onClick = {
                                close()
                                state.voice.show()
                            }) { Text("Listen") }
                        }
                    }
                }
                when (tab) {
                    "Following" -> {
                        items(feed.follows, key = { it.id }) { follow ->
                            Text(follow.name, style = MaterialTheme.typography.titleMedium)
                            Text(follow.statusLabel(feed.preferences, true, now), style = MaterialTheme.typography.bodySmall)
                            if (follow.lastCheck > 0) Text("Last success · ${AssistPublicChecks.date(follow.lastCheck)}")
                            if (!follow.team && !follow.learned) AssistCadence(follow.intervalHours) { vm.frequency(follow.id, it) }
                            if (follow.eligible(feed.preferences, now)) {
                                if (feed.preferences.publicChecks) AssistNextCheck(feed, follow, now)
                                TextButton(onClick = { vm.checkSource(follow.id) }, enabled = available && follow.retryAt <= now) { Text("Check this source") }
                            }
                            if (!follow.finished) TextButton(onClick = { vm.pauseFollow(follow.id) }) { Text(if (follow.paused) "Resume" else "Pause") }
                        }
                        if (feed.hasLocalSource) {
                            item {
                                Text("Nearby · ${feed.preferences.area}")
                                if (feed.lastLocal > 0) Text("Last success · ${AssistPublicChecks.date(feed.lastLocal)}")
                                if (feed.nextLocal() > now) Text("Eligible after ${AssistPublicChecks.date(feed.nextLocal())}")
                                TextButton(onClick = { vm.checkSource(LOCAL_CHECK) }, enabled = available && feed.localRetryAt <= now) { Text("Check nearby") }
                            }
                        }
                        item { TextButton(onClick = settings) { Text("Manage sources and reminders") } }
                        if (feed.preferences.githubUpdates) item { AssistWatch(state) }
                    }
                    "Activity" -> {
                        item {
                            Text(if (options.unmetered) "Unmetered networks only" else "Any network")
                            val enabled = androidx.core.app.NotificationManagerCompat.from(LocalContext.current).areNotificationsEnabled()
                            if (!options.notifications || !enabled) Text("Alerts off · Highlights still appear here")
                            if (feed.activity.isEmpty()) Text("No public checks recorded yet.")
                        }
                        items(feed.activity) { check ->
                            ActivityEntry(check, feed, state, details)
                        }
                    }
                    else -> {
                        val cards = if (tab == "Saved") saved else state.cards
                        if (cards.isEmpty()) item { Text(if (tab == "Saved") "Save a highlight to keep it here until it expires." else "No current highlights. See Activity for your last check.") }
                        items(cards, key = { it.item.id }) { card ->
                            HighlightCard(card, state, Modifier.fillMaxWidth()) { details(card.item.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefOverview(state: AssistHomeState, feed: AssistFeedState, details: (String) -> Unit, catchUp: (List<String>) -> Unit) {
    val queue = assistCatchUp(state.cards, feed.opened)
    val urgent = state.cards.filter { it.project?.urgent == true }
    val reminder = state.cards.firstOrNull { it.reminder?.task?.unread == true }
    val priority = urgent.firstOrNull() ?: reminder
    val colors = MaterialTheme.colorScheme
    if (priority != null) {
        val title = when {
            urgent.size == 1 -> "One GitHub check needs attention"
            urgent.isNotEmpty() -> "${urgent.size} GitHub updates need attention"
            priority.reminder?.task?.search == true -> "Your scheduled briefing is ready"
            else -> "You have a reminder"
        }
        TextButton(onClick = { details(priority.item.id) }) {
            Text("$title  ›", color = if (urgent.isEmpty()) colors.primary else colors.error)
        }
    }
    if (queue.isEmpty()) {
        if (state.cards.any { it.isDelivery }) {
            Text("You’re caught up on highlights", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    val pending = assistReadingList(queue, state.cards)
    val labels = pending.map { card ->
        card.follow?.name ?: when (card.item.kind) {
            "deal" -> "Nearby offers"
            "opening" -> "New openings"
            else -> card.display(feed.preferences.hideScores).source
        }
    }.distinct()
    val accent = colors.primary
    Surface(
        onClick = { catchUp(queue) },
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("assist_start_catch_up")
    ) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = 0.15f), colors.surfaceContainerHigh))).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(if (queue.size == 1) "One new highlight" else "${queue.size} new highlights", style = MaterialTheme.typography.titleMedium)
            val more = if (labels.size > 3) " · +${labels.size - 3} more" else ""
            Text(labels.take(3).joinToString(" · ") + more, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (queue.size == 1) "View highlight  ›" else "Catch up  ›", style = MaterialTheme.typography.labelLarge, color = accent)
        }
    }
}

@Composable
private fun ActivityEntry(check: AssistCheck, feed: AssistFeedState, state: AssistHomeState, details: (String) -> Unit) {
    val now = state.now.toInstant().toEpochMilli()
    val source = feed.sourceLabel(check.source)
    val visible = check.visibleHighlight(state.cards.map { it.item })
    val latest = feed.activity.firstOrNull { it.source == check.source } == check
    val hint = when (check.outcome) {
        AssistOutcome.FILTERED -> "No result met the relevance and quality checks."
        AssistOutcome.EMPTY -> "The source returned no results."
        AssistOutcome.UNCHANGED -> "No new information since the last update."
        AssistOutcome.FAILED -> "Existing highlights are still available until they expire."
        AssistOutcome.PARTIAL -> "Part of this check succeeded."
        AssistOutcome.BLOCKED -> "Review the source and its permissions in Settings."
        AssistOutcome.CANCELLED -> "The check was stopped."
        AssistOutcome.UPDATED -> if (visible == null) "This update is no longer in your brief." else null
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(AssistPublicChecks.date(check.at), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$source · ${check.outcome.label}", style = MaterialTheme.typography.titleMedium)
            if (check.outcome !in setOf(AssistOutcome.BLOCKED, AssistOutcome.CANCELLED)) {
                val results = if (check.candidates == 1) "1 result" else "${check.candidates} results"
                val highlights = if (check.accepted == 1) "1 highlight" else "${check.accepted} highlights"
                Text("$results · $highlights", style = MaterialTheme.typography.bodySmall)
            }
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium)
            if (latest && check.retryAt > now && feed.preferences.publicChecks) {
                Text("Retry after ${AssistPublicChecks.date(check.retryAt)}", style = MaterialTheme.typography.bodySmall)
            }
            if (visible != null) TextButton(onClick = { details(visible.id) }) { Text("Open highlight") }
        }
    }
}

@Composable
private fun AssistWatch(state: AssistHomeState) {
    val repos = state.projects.repos
    Text("GitHub checks", style = MaterialTheme.typography.titleMedium)
    if (repos.isEmpty()) {
        Text("Choose a repository in a saved chat first.")
        return
    }
    var chat by remember(repos) { mutableStateOf(repos.first().chat) }
    val repo = repos.first { it.chat == chat }
    var number by remember(repo) { mutableStateOf("") }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        repos.forEach { entry ->
            FilterChip(selected = entry == repo, onClick = { chat = entry.chat }, label = { Text("${entry.binding.owner}/${entry.binding.repo} · ${entry.title.take(28)}") })
        }
    }
    OutlinedTextField(number, { number = it.filter(Char::isDigit).take(10) }, singleLine = true, label = { Text("Pull request number") })
    Text("Watch this revision until checks finish or the head changes. GitHub monitors it independently. Stop it in the original chat. No merge or reply.", style = MaterialTheme.typography.bodySmall)
    val pr = number.toLongOrNull() ?: 0
    TextButton(onClick = { state.vm.watch(repo, pr) }, enabled = pr > 0 && state.vm.watchStatus != "Starting…") { Text("Watch checks") }
    if (state.vm.watchStatus.isNotBlank()) Text(state.vm.watchStatus)
}

@Composable
internal fun AssistVideo(file: java.io.File) {
    var playing by remember(file) { mutableStateOf(false) }
    var failed by remember(file) { mutableStateOf(false) }
    val context = LocalContext.current
    if (failed) {
        Text("Preview unavailable · Open the original chat")
    } else if (!playing) {
        TextButton(onClick = { playing = true }) { Text("Play saved video") }
    } else {
        val player = remember(file, context) { android.widget.VideoView(context) }
        androidx.compose.runtime.DisposableEffect(player) {
            player.setOnErrorListener { _, _, _ ->
                failed = true
                true
            }
            player.setOnCompletionListener { playing = false }
            player.setVideoURI(android.net.Uri.fromFile(file))
            player.start()
            onDispose { player.stopPlayback() }
        }
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { player },
            modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)
        )
        TextButton(onClick = { playing = false }) { Text("Stop video") }
    }
}
