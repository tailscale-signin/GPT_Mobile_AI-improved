package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistProject
import dev.chungjungsoo.gptmobile.data.workspace.AssistProjectsView
import dev.chungjungsoo.gptmobile.data.workspace.feedPriority
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistPanel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistViewModel
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

internal data class AssistHomeCard(val item: AssistHighlight, val follow: AssistFollow? = null, val reminder: AssistItem? = null, val project: AssistProject? = null) {
    val key: String get() = follow?.let { "follow:${it.id}" } ?: item.id

    val isDelivery: Boolean get() = reminder == null &&
        project == null &&
        item.deliveryId.isNotBlank() &&
        !item.savedOnly &&
        item.kind in setOf("topic", "news", "score", "deal", "opening")

    /** Never compose a score, related news, link title or spoiler-bearing accessibility text while hidden. */
    fun display(hideScores: Boolean): AssistHighlight {
        if (!hideScores || item.kind !in setOf("score", "news")) return item
        return item.copy(
            title = follow?.name ?: "Team update",
            detail = "Open to reveal this update.",
            source = "Spoilers hidden",
            url = "",
            briefing = "",
            news = "",
            newsUrl = "",
            previousTitle = "",
            previousDetail = "",
            previousUrl = "",
            previousDate = "",
            why = "You follow this team and have chosen to hide scores."
        )
    }
}

internal fun assistHomeCards(state: AssistFeedState, tasks: List<AssistItem>, now: ZonedDateTime): List<AssistHomeCard> {
    val preferences = state.preferences
    if (!preferences.showHighlights) return emptyList()
    val epoch = now.toInstant().toEpochMilli()
    val follows = state.follows.associateBy { it.id }
    val reminders = tasks.filter { it.task.unread && it.task.routineMemoryId.isBlank() && (it.task.chat != null || it.task.homeOnly || it.task.routineDay > 0) }.map { item ->
        val briefing = item.task.search
        AssistHomeCard(
            AssistHighlight(
                id = item.id,
                kind = if (briefing) "briefing" else "reminder",
                title = if (briefing) "Your briefing is ready" else "Your reminder",
                detail = item.text,
                source = "Virtual Assist",
                url = "",
                at = item.task.deliveredAt,
                expires = Long.MAX_VALUE,
                why = if (briefing) "You scheduled this follow-up." else "You set this reminder."
            ),
            reminder = item
        )
    }
    val updates = state.highlights.filter { !it.savedOnly && it.expires > epoch && it.id !in state.dismissed }
        .sortedWith(
            compareByDescending<AssistHighlight> {
                follows[it.followId]?.feedPriority(epoch, preferences.learning, state.preferredInterest) ?: 0
            }.thenByDescending { it.at }.thenByDescending { it.checkedAt }
        )
        .mapNotNull { item ->
            val follow = follows[item.followId]
            if (item.followId.isNotBlank() && (follow == null || follow.paused)) return@mapNotNull null
            if (item.kind == "news" && !preferences.news) return@mapNotNull null
            if (item.kind == "opening" && !(preferences.nearby && preferences.stores)) return@mapNotNull null
            if (item.kind == "deal" && !(preferences.nearby && preferences.deals)) return@mapNotNull null
            AssistHomeCard(item, follow)
        }
        .distinctBy { it.key }
    val occasion = AssistCalendar.next(preferences, now.toLocalDate(), now.zone, state.dismissed)
    return reminders + updates.filter { it.item.kind == "score" } +
        listOfNotNull(occasion?.let { AssistHomeCard(it) }) +
        updates.filter { it.item.kind != "score" }
}

/** Freeze only opaque delivery IDs. A fresh result cannot replace a card mid-read or inherit its read receipt. */
internal fun assistCatchUp(cards: List<AssistHomeCard>, opened: List<String>): List<String> =
    cards.filter { it.isDelivery && it.item.deliveryId !in opened }.map { it.item.deliveryId }.distinct().take(24)

internal fun assistReadingList(keys: List<String>, cards: List<AssistHomeCard>): List<AssistHomeCard> {
    val live = cards.filter { it.isDelivery }.associateBy { it.item.deliveryId }
    return keys.mapNotNull(live::get)
}

internal fun assistShelfCards(cards: List<AssistHomeCard>): List<AssistHomeCard> {
    val firstDeal = cards.firstOrNull { it.item.kind == "deal" }
    return cards.filter { it.item.kind != "deal" || it == firstDeal }.take(4)
}

internal fun assistBubble(cards: List<AssistHomeCard>, preferences: AssistPreferences, opened: List<String>, now: Long = System.currentTimeMillis(), preferredInterest: String = ""): AssistHomeCard? {
    if (!preferences.showHighlights || !preferences.showBubbles) return null
    return cards.asSequence()
        .filter { card ->
            card.reminder?.task?.unread == true ||
                (card.item.deliveryId.isNotBlank() && card.item.deliveryKey !in opened)
        }
        .maxWithOrNull(
            compareBy<AssistHomeCard> { it.reminder != null }
                .thenBy { it.follow?.feedPriority(now, preferences.learning, preferredInterest) ?: 0 }
                .thenBy { it.item.at }
        )
}

internal class AssistHomeState(
    val vm: VirtualAssistViewModel,
    val preferences: AssistPreferences,
    val now: ZonedDateTime,
    val cards: List<AssistHomeCard>,
    val bubble: AssistHomeCard?,
    val voice: VoiceHighlightInbox? = null,
    val projects: AssistProjectsView = AssistProjectsView(),
    val snapshot: AssistFeedState = AssistFeedState(),
    val settings: () -> Unit
)

@Composable
internal fun rememberAssistHome(): AssistHomeState? {
    val vm: VirtualAssistViewModel = hiltViewModel()
    val options by vm.options.collectAsStateWithLifecycle()
    if (!options.enabled) return null
    val privateMode by vm.privateMode.collectAsStateWithLifecycle()
    if (privateMode) return null
    val ready by vm.feedReady.collectAsStateWithLifecycle()
    if (!ready) return null
    val feed by vm.feed.collectAsStateWithLifecycle()
    val tasks by vm.items.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    var now by rememberAssistClock()
    val navigation = dev.chungjungsoo.gptmobile.presentation.common.LocalMemoryNavigation.current
    var settings by rememberSaveable { mutableStateOf(false) }
    val blocker by vm.blocker.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(owner, vm, blocker) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (blocker == null) vm.reconcile()
        }
    }
    val p = feed.preferences
    val studio = if (p.showHighlights && p.studioUpdates) dev.chungjungsoo.gptmobile.studio.StudioPreferences.observe() else null
    val projects = if (p.showHighlights && (p.githubUpdates || p.studioUpdates || p.videoUpdates)) {
        val source = remember(vm, p.githubUpdates, p.videoUpdates, studio?.imageEnabled, studio?.meshEnabled) {
            vm.projects?.observe(p.githubUpdates, studio?.imageEnabled == true, studio?.meshEnabled == true, p.videoUpdates)
        }
        androidx.compose.runtime.key(source) {
            source?.collectAsStateWithLifecycle(initialValue = AssistProjectsView())?.value ?: AssistProjectsView()
        }
    } else {
        AssistProjectsView()
    }
    val cards = remember(feed, tasks, now, projects) {
        val regular = assistHomeCards(feed, tasks, now)
        val projectCards = projects.results.filter { it.item.expires > now.toInstant().toEpochMilli() && it.item.id !in feed.dismissed }
            .map { AssistHomeCard(it.item, project = it) }
        regular.filter { it.reminder != null } + projectCards.filter { it.project?.urgent == true } +
            regular.filter { it.reminder == null } + projectCards.filter { it.project?.urgent != true }
    }
    val expiry = cards.minOfOrNull { it.item.expires }
    if (expiry != null && expiry != Long.MAX_VALUE) {
        LaunchedEffect(owner, expiry, now) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay((expiry - System.currentTimeMillis()).coerceAtLeast(1L))
                now = ZonedDateTime.now()
            }
        }
    }
    if (settings) {
        FadingDialog(onDismissRequest = { settings = false }, properties = DialogProperties(usePlatformDefaultWidth = false), fullScreenScene = true) {
            VirtualAssistPanel(onBack = { settings = false }, vm = vm)
        }
    }
    val voice = if (feed.preferences.voiceHighlights && feed.preferences.showHighlights) {
        val features by vm.features.collectAsStateWithLifecycle(initialValue = null)
        if (features?.voiceChatTurnedOff == false) remember(vm) { VoiceHighlightInbox() } else null
    } else {
        null
    }
    val bubble = assistBubble(cards, feed.preferences, feed.opened, now.toInstant().toEpochMilli(), feed.preferredInterest)
    // Retain reminders, calendar events and spoiler-safe cards in the existing surface.
    val regular = bubble?.takeUnless { card ->
        val urgentProject = card.reminder == null && cards.firstOrNull()?.project?.urgent == true
        urgentProject ||
            voice != null &&
            card.reminder == null &&
            card.item.kind in setOf("topic", "news", "score", "deal", "opening") &&
            card.display(feed.preferences.hideScores) === card.item
    }
    return AssistHomeState(vm, feed.preferences, now, cards, regular, voice, projects, feed) {
        if (navigation.available) navigation.assistant() else settings = true
    }
}

@Composable
internal fun rememberAssistClock(): MutableState<ZonedDateTime> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val clock = remember { mutableStateOf(ZonedDateTime.now()) }
    LaunchedEffect(owner, context) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val ticks = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    clock.value = ZonedDateTime.now()
                }
            }
            val filter = IntentFilter(Intent.ACTION_TIME_TICK).apply {
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
            }
            ContextCompat.registerReceiver(context, ticks, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            try {
                clock.value = ZonedDateTime.now()
                kotlinx.coroutines.awaitCancellation()
            } finally {
                context.unregisterReceiver(ticks)
            }
        }
    }
    return clock
}
