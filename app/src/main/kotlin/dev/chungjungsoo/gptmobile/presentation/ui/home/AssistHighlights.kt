package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SportsBasketball
import androidx.compose.material.icons.rounded.SportsHockey
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.memoryComparison
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

@Composable
internal fun AssistHomeWelcome(state: AssistHomeState, open: (Int) -> Unit, compact: Boolean = state.preferences.compact, newChat: () -> Unit) {
    val preferences = state.preferences
    Column(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (preferences.greeting) {
            AssistHomeSkyline(
                preferences,
                state.now.toLocalDateTime(),
                Modifier.clickable(onClickLabel = "Personalize Virtual Assist", onClick = state.settings),
                openBrief = state.voice?.let { inbox -> inbox::show }
            )
        }
        if (preferences.showHighlights) {
            AssistHighlights(state, compact, open, stacked = true)
            if (!compact && state.cards.isEmpty()) TextButton(onClick = newChat) { Text("Start a conversation") }
        }
    }
}

private val AssistHighlight.isHeadline: Boolean get() = kind == "news" || kind == "topic"

internal fun assistSourceLabel(item: AssistHighlight, now: ZonedDateTime): String {
    val source = item.source.removePrefix("www.")
    val stamp = assistSourceStamp(item, now) ?: return source
    return "$source · $stamp"
}

private fun assistSourceStamp(item: AssistHighlight, now: ZonedDateTime): String? {
    if (item.kind == "calendar") return null
    // A source's calendar day has no time zone. Midnight conversion could show the day before.
    if (item.isHeadline && item.publishedDate.isNotBlank()) {
        val day = try {
            LocalDate.parse(item.publishedDate)
        } catch (_: DateTimeParseException) {
            null
        }
        if (day != null) return day.format(DateTimeFormatter.ofPattern("MMM d"))
    }
    if (item.at <= 0) return null
    val stamp = Instant.ofEpochMilli(item.at).atZone(now.zone)
    val format = if (stamp.toLocalDate() == now.toLocalDate()) "HH:mm" else "MMM d"
    val time = stamp.format(DateTimeFormatter.ofPattern(format))
    return if (item.isHeadline) "Checked $time" else time
}

internal fun assistStackCards(state: AssistHomeState, open: (Int) -> Unit, details: (String) -> Unit): List<AssistWelcomeCard> {
    val latest = state.bubble
    val ordered = if (latest == null) state.cards else listOf(latest) + state.cards.filterNot { it.key == latest.key }
    return assistShelfCards(ordered).map { card ->
        val item = card.display(state.preferences.hideScores)
        val hidden = item !== card.item
        val headline = !hidden && item.isHeadline
        val direct = !hidden && card == latest
        val reminder = card.reminder
        AssistWelcomeCard(
            key = card.key,
            icon = if (hidden) Icons.Rounded.VisibilityOff else style(card).icon,
            title = if (reminder == null) item.title else item.detail,
            subtitle = when {
                reminder != null -> item.title
                headline -> assistSourceLabel(item, state.now)
                else -> item.detail.ifBlank { item.source }
            },
            action = if (reminder != null && reminder.task.chat == null) {
                "Mark done"
            } else if (direct) {
                "Open in chat"
            } else {
                "View highlight"
            },
            titleLines = if (headline) 2 else 1
        ) {
            when {
                !direct -> details(item.id)
                reminder == null -> state.vm.ask(item, open)
                reminder.task.chat == null -> state.vm.dismiss(reminder)
                else -> reminder.task.chat?.let { id ->
                    state.vm.dismiss(reminder)
                    open(id)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistHighlights(state: AssistHomeState, compact: Boolean, open: (Int) -> Unit, stacked: Boolean = false) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val feed = state.snapshot
    val saved = remember(feed, state.now) {
        feed.highlights.filter { it.deliveryKey in feed.bookmarks && it.expires > state.now.toInstant().toEpochMilli() }
            .map { item -> AssistHomeCard(item, feed.follows.find { it.id == item.followId }) }
    }
    val queue = assistReadingList(reading, state.cards)
    val selected = if (reading.isEmpty()) {
        (state.cards + saved).firstOrNull { it.item.id == selectedId }
    } else {
        queue.firstOrNull { it.item.deliveryId == selectedId }
    }
    fun details(id: String) {
        reading = emptyList()
        selectedId = id
    }
    val exitDetails = {
        selectedId = null
        reading = emptyList()
    }
    val close = {
        exitDetails()
        showAll = false
    }
    val settings = {
        close()
        state.settings()
    }
    if (state.cards.isEmpty() || compact) {
        AssistSummary(state, feed) { showAll = true }
    } else if (stacked) {
        Column(Modifier.fillMaxWidth().testTag("assist_home_highlights"), horizontalAlignment = Alignment.CenterHorizontally) {
            if (state.voice != null && !state.preferences.greeting) {
                TextButton(onClick = state.voice::show) { Text("Today’s brief") }
            }
            AssistWelcomeStack(assistStackCards(state, open, ::details).take(3))
            if (state.vm.error.isNotBlank()) {
                Text(state.vm.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = { showAll = true }) { Text(if (compact) "See all highlights" else "See all") }
        }
    } else {
        ClassicHighlights(state, compact, open, settings, { showAll = true }, ::details)
    }

    if (showAll || selected != null) {
        val briefState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        ModalBottomSheet(
            onDismissRequest = close,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            if (selected == null) {
                briefState.SaveableStateProvider("brief") {
                    AssistBrief(state, feed, saved, ::details, settings, close) { keys ->
                        reading = ArrayList(keys)
                        selectedId = keys.firstOrNull()
                    }
                }
            } else {
                androidx.compose.runtime.key(selected.item.deliveryKey) {
                    HighlightDetails(
                        selected,
                        state,
                        queue,
                        onSelect = { selectedId = it.item.deliveryId },
                        onClose = exitDetails,
                        onPlay = {
                            close()
                            state.voice?.listen(selected.item)
                        },
                        onSettings = settings,
                        open = { id ->
                            close()
                            open(id)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistUpdateBubble(card: AssistHomeCard, state: AssistHomeState, open: (Int) -> Unit, reveal: () -> Unit) {
    val item = card.display(state.preferences.hideScores)
    val reminder = card.reminder
    val shift = with(LocalDensity.current) { 10.dp.roundToPx() }
    val enter = remember(item.deliveryKey, reminder?.task?.chat) { MutableTransitionState(false).apply { targetState = true } }
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visibleState = enter,
        enter = fadeIn(tween(280)) + slideInVertically(tween(280)) { shift }
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("assist_update_bubble"),
            shape = RoundedCornerShape(24.dp),
            color = colors.tertiaryContainer,
            contentColor = colors.onTertiaryContainer,
            onClick = {
                when {
                    item !== card.item -> reveal()
                    reminder == null -> state.vm.ask(card.item, open)
                    reminder.task.chat == null -> state.vm.dismiss(reminder)
                    else -> reminder.task.chat?.let { id ->
                        state.vm.dismiss(reminder)
                        open(id)
                    }
                }
            }
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.horizontalGradient(listOf(colors.tertiary.copy(alpha = .09f), Color.Transparent)))
                    .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(style(card).icon, null, Modifier.size(22.dp))
                Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                    val caption = if (item === card.item && item.isHeadline) assistSourceLabel(item, state.now) else "Virtual Assist · " + style(card).caption
                    Text(caption, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (reminder == null) item.title else item.detail,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = {
                    if (reminder == null) state.vm.dismissHighlight(card.item.id) else state.vm.dismiss(reminder)
                }) { Icon(Icons.Rounded.Close, "Dismiss update") }
            }
        }
    }
}

private data class HighlightStyle(val caption: String, val color: Color, val icon: ImageVector)

private fun style(card: AssistHomeCard): HighlightStyle = when (card.item.kind) {
    "github" -> HighlightStyle("GitHub checks", Color(0xFF235374), Icons.Rounded.AutoAwesome)
    "video" -> HighlightStyle("Saved video", Color(0xFF305F83), Icons.Rounded.AutoAwesome)
    "studio" -> HighlightStyle("Studio", Color(0xFF624684), Icons.Rounded.AutoAwesome)
    "opening" -> HighlightStyle("New nearby", Color(0xFF12665D), Icons.Rounded.Storefront)
    "deal" -> HighlightStyle("Local deal", Color(0xFF9C414F), Icons.Rounded.LocalOffer)
    "calendar" -> HighlightStyle("Important dates", Color(0xFF67459D), Icons.Rounded.CalendarMonth)
    "reminder" -> HighlightStyle("Reminder", Color(0xFF85531B), Icons.Rounded.Notifications)
    "briefing" -> HighlightStyle("Briefing", Color(0xFF305F83), Icons.Rounded.AutoAwesome)
    "score", "news" -> HighlightStyle(
        if (card.item.kind == "score") "Final score" else "Team news",
        Color(0xFF315899),
        when {
            card.follow?.id?.contains("nhl", true) == true -> Icons.Rounded.SportsHockey
            card.follow?.id?.contains("nba", true) == true -> Icons.Rounded.SportsBasketball
            else -> Icons.Rounded.AutoAwesome
        }
    )
    else -> HighlightStyle("Following", Color(0xFF356284), Icons.Rounded.AutoAwesome)
}

@Composable
internal fun HighlightCard(card: AssistHomeCard, state: AssistHomeState, modifier: Modifier, onClick: () -> Unit) {
    val item = card.display(state.preferences.hideScores)
    val style = style(card)
    val color = lerp(style.color, MaterialTheme.colorScheme.primary, 0.11f)
    val source = if (item === card.item) assistSourceLabel(item, state.now) else item.source
    Surface(modifier = modifier, shape = RoundedCornerShape(22.dp), contentColor = Color.White, onClick = onClick) {
        Box(Modifier.background(Brush.linearGradient(listOf(lerp(Color(0xFF10192D), color, 0.33f), color)))) {
            Canvas(Modifier.matchParentSize()) {
                val step = size.height / 13
                repeat(15) {
                    val x = size.width - step * it
                    drawLine(Color.White.copy(alpha = 0.075f), Offset(x, size.height), Offset(x + size.height * 0.88f, 0f), step / 4)
                }
            }
            AssistArtwork(card, item !== card.item, style.icon, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 90.dp, top = 13.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val unread = card.isDelivery && card.item.deliveryId !in state.snapshot.opened
                Text(
                    when {
                        item.savedOnly -> "Saved copy · ${style.caption}"
                        unread -> "New · ${style.caption}"
                        else -> style.caption
                    },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    color = Color.White.copy(alpha = 0.88f)
                )
                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.detail.isNotBlank()) Text(item.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(source, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = 0.87f))
            }
        }
    }
}

@Composable
private fun HighlightDetails(
    card: AssistHomeCard,
    state: AssistHomeState,
    queue: List<AssistHomeCard>,
    onSelect: (AssistHomeCard) -> Unit,
    onClose: () -> Unit,
    onPlay: () -> Unit,
    onSettings: () -> Unit,
    open: (Int) -> Unit
) {
    var revealed by remember(card.item, state.preferences.hideScores) { mutableStateOf(false) }
    var managing by rememberSaveable(card.key) { mutableStateOf(false) }
    val vm = state.vm
    val item = card.display(state.preferences.hideScores && !revealed)
    val hidden = item !== card.item
    LaunchedEffect(card.item.deliveryId, hidden) {
        if (!hidden && card.item.deliveryId.isNotBlank() && card.item.deliveryId !in state.snapshot.opened) vm.visit(card.item)
    }
    val reminder = card.reminder
    val follow = card.follow
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(follow?.name ?: style(card).caption, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close highlight") }
        }
        val position = queue.indexOf(card)
        if (position >= 0) {
            Column(Modifier.fillMaxWidth().testTag("assist_catch_up")) {
                LinearProgressIndicator(progress = { (position + 1f) / queue.size }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Catch up · ${position + 1} of ${queue.size}",
                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (position > 0) TextButton(onClick = { onSelect(queue[position - 1]) }) { Text("Previous") }
                    val next = queue.getOrNull(position + 1)
                    if (next == null) {
                        TextButton(onClick = onClose) { Text(if (hidden) "Close" else "Finish") }
                    } else {
                        TextButton(onClick = { onSelect(next) }) { Text(if (hidden) "Skip" else "Next") }
                    }
                }
            }
        }
        if (item.savedOnly) {
            Text("Saved copy · A newer update arrived after this one.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (hidden) {
            Button(onClick = { revealed = true }, modifier = Modifier.fillMaxWidth()) { Text("Reveal update") }
        } else {
            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (item.isHeadline) Text("What changed", style = MaterialTheme.typography.titleMedium)
            if (state.voice != null && item.deliveryId.isNotBlank() && card.display(state.preferences.hideScores) === card.item) {
                val feed by vm.feed.collectAsStateWithLifecycle()
                val available = remember(feed, item, state.now) {
                    dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlights.prepare(feed, item, System.currentTimeMillis()) != null
                }
                if (available) {
                    OutlinedButton(onClick = onPlay) { Text("Play voice highlight") }
                }
            }
            card.project?.image?.let { AssistImage(it) }
            card.project?.video?.let { AssistVideo(it) }
            if (item.aiWritten && item.briefing.isNotBlank()) Text(item.briefing, style = MaterialTheme.typography.bodyLarge)
            if (item.detail.isNotBlank()) Text(item.detail, style = MaterialTheme.typography.bodyLarge)
            if (item.previousTitle.isNotEmpty()) {
                Text("Previous report", style = MaterialTheme.typography.titleMedium)
                Text(item.previousTitle)
                if (item.previousDetail.isNotBlank()) Text(item.previousDetail, style = MaterialTheme.typography.bodyMedium)
                ViewSource(item.previousUrl, item.previousDate.takeIf { it.isNotBlank() })
            }
            item.memoryComparison(state.preferences.gpuMemoryGB)?.let { comparison ->
                Text("On this device", style = MaterialTheme.typography.titleMedium)
                Text(comparison)
            }
            if (item.deliveryId.isNotBlank()) {
                TextButton(onClick = { vm.bookmark(item) }) {
                    Text(if (item.deliveryKey in state.snapshot.bookmarks) "Remove from Saved" else "Save until expiry")
                }
            }
            if (item.isHeadline && item.checkedAt > 0L) {
                val checked = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(item.checkedAt))
                Text((if (item.aiWritten) "AI summary" else "Source excerpt") + " · Checked $checked", style = MaterialTheme.typography.labelMedium)
            }
            if (item.url.isNotBlank()) ViewSource(item.url, if (item.isHeadline) assistSourceStamp(item, state.now) else null)
            if (item.news.isNotBlank() && state.preferences.news) {
                Text("Team news", style = MaterialTheme.typography.titleMedium)
                Text(item.news)
                ViewSource(item.newsUrl)
            }
        }
        if (follow != null && follow.team) FollowProgress(follow)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Why this?", style = MaterialTheme.typography.titleMedium)
                Text(item.why, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (vm.error.isNotBlank()) Text(vm.error, color = MaterialTheme.colorScheme.error)
        if (!hidden) {
            Button(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !vm.adding,
                onClick = {
                    if (card.project != null) {
                        open(card.project.chat)
                    } else if (reminder == null) {
                        vm.ask(card.item, open)
                    } else {
                        reminder.task.chat?.let(open)
                        vm.dismiss(reminder)
                    }
                }
            ) {
                Text(
                    if (card.project != null) {
                        "Open original chat"
                    } else if (reminder == null) {
                        "Ask in chat"
                    } else if (reminder.task.chat == null) {
                        "Mark done"
                    } else {
                        "Open in chat"
                    }
                )
            }
        }
        if (follow != null) {
            if (!hidden && item.isHeadline) dev.chungjungsoo.gptmobile.presentation.ui.setting.AssistStoryFeedback(vm, item, onClose)
            OutlinedButton(onClick = { managing = !managing }, modifier = Modifier.fillMaxWidth()) {
                Text(if (managing) "Hide controls" else "Manage follow")
            }
            if (managing) {
                if (!follow.pinned) {
                    TextButton(onClick = {
                        vm.keepFollowing(follow.id)
                        managing = false
                    }) { Text("Keep following") }
                }
                if (!follow.finished) {
                    TextButton(onClick = {
                        vm.pauseFollow(follow.id)
                        onClose()
                    }) { Text("Pause updates") }
                }
                TextButton(onClick = {
                    vm.removeFollow(follow.id)
                    onClose()
                }) { Text("Remove follow") }
                TextButton(onClick = {
                    vm.muteFollow(follow.id)
                    onClose()
                }) { Text("Not interested · mute this topic") }
            }
        }
        TextButton(onClick = onSettings) { Text("Virtual Assist settings") }
        TextButton(onClick = {
            if (reminder == null) vm.dismissHighlight(card.item.id) else vm.dismiss(reminder)
            onClose()
        }) { Text("Dismiss this card") }
    }
}

@Composable
private fun FollowProgress(follow: AssistFollow) {
    if (follow.pinned) {
        Text("Following until you stop", color = MaterialTheme.colorScheme.primary)
        return
    }
    val limit = follow.limit.coerceIn(1, 5)
    val count = follow.finals.size.coerceAtMost(limit)
    val left = limit - count
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(limit) { index ->
            val color = if (index < count) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            Box(Modifier.weight(1f).heightIn(min = 5.dp).background(color, RoundedCornerShape(5.dp)))
        }
    }
    Text(if (left == 0) "Follow finished · $count of $limit finals" else "$count of $limit finals · $left ${if (left == 1) "game" else "games"} left")
}

@Composable
private fun ViewSource(url: String, stamp: String? = null) {
    val uri = remember(url) { runCatching { URI(url) }.getOrNull() } ?: return
    if (uri.scheme != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null) return
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    TextButton(onClick = {
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "Could not open this source", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, "This source was blocked", Toast.LENGTH_SHORT).show()
        }
    }) {
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
        val label = if (stamp == null) uri.host else "${uri.host.removePrefix("www.")} · $stamp"
        Text("View source · $label", Modifier.padding(start = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ClassicHighlights(
    state: AssistHomeState,
    compact: Boolean,
    open: (Int) -> Unit,
    settings: () -> Unit,
    seeAll: () -> Unit,
    details: (String) -> Unit
) {
    val cards = remember(state.cards) { assistShelfCards(state.cards) }
    val list = rememberLazyListState()

    Column(Modifier.fillMaxWidth().testTag("assist_home_highlights")) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(
                "Highlights",
                Modifier.padding(start = 8.dp).weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.voice != null) TextButton(onClick = state.voice::show) { Text("Listen") }
            TextButton(onClick = seeAll) { Text("See all", maxLines = 1) }
            IconButton(onClick = settings) { Icon(Icons.Rounded.Tune, "Virtual Assist settings") }
        }
        val latest = state.bubble
        if (latest != null) {
            AssistUpdateBubble(latest, state, open) { details(latest.item.id) }
            if (state.vm.error.isNotBlank()) {
                Text(state.vm.error, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        } else if (!compact) {
            LazyRow(
                state = list,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                flingBehavior = rememberSnapFlingBehavior(lazyListState = list)
            ) {
                items(cards, key = { it.key }) { card ->
                    HighlightCard(
                        card,
                        state,
                        modifier = Modifier.fillParentMaxWidth(if (cards.size == 1) 1f else 0.91f),
                        onClick = { details(card.item.id) }
                    )
                }
            }
        }
    }
}
