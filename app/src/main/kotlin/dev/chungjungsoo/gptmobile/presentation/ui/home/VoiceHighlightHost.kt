package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightEvent
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlights
import dev.chungjungsoo.gptmobile.data.workspace.voiceRefreshBlocker
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VoiceHighlightSettings
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceHighlightEnvironment
import dev.chungjungsoo.gptmobile.presentation.ui.voice.rememberVoiceHighlightPlayer
import dev.chungjungsoo.gptmobile.util.VoiceHighlightTap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class VoiceHighlightInbox {
    var visible by mutableStateOf(false)
    var request by mutableStateOf<VoiceHighlightTap.Tap?>(null)

    fun show() {
        visible = true
    }

    fun listen(item: AssistHighlight) {
        visible = false
        request = VoiceHighlightTap.inApp(item.deliveryKey)
    }
}

private enum class VoicePage { IDLE, ALERT, PLAYER, STORY }

/** Owned by Home rather than a recycled list item. Only the opaque delivery key survives rotation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceHighlightHost(home: AssistHomeState, inbox: VoiceHighlightInbox, open: (Int) -> Unit) {
    val vm = home.vm
    val feed by vm.feed.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val p = feed.preferences
    if (!options.enabled || !p.voiceHighlights || !p.showHighlights) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val window = LocalWindowInfo.current
    val focused = window.isWindowFocused && lifecycleState == Lifecycle.State.RESUMED
    // A worker can publish a headline between minute ticks.
    val now = remember(home.now, feed.highlights) { System.currentTimeMillis() }
    val environment: VoiceHighlightEnvironment = hiltViewModel()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var delivery by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf(VoicePage.IDLE) }
    var settings by remember { mutableStateOf(false) }
    val forward by VoiceHighlightTap.pending.collectAsStateWithLifecycle()
    val selected = remember(delivery, feed, now) {
        feed.highlights.firstOrNull { it.deliveryKey == delivery }?.let { VoiceHighlights.prepare(feed, it, now) }
    }
    var start by remember { mutableStateOf<VoiceHighlightTap.Tap?>(null) }
    fun close() {
        start = null
        delivery = null
        page = VoicePage.IDLE
        settings = false
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        start = null
        inbox.request = null
    }

    fun overlayAllowed(item: AssistHighlight): Boolean {
        val live = vm.feed.value.preferences
        return live.voiceOverlay &&
            live.voicePopups &&
            live.showBubbles &&
            live.publicChecks &&
            item.followId !in live.voiceMuted &&
            Settings.canDrawOverlays(context) &&
            !VoiceHighlights.quiet(live, vm.options.value, System.currentTimeMillis())
    }

    LaunchedEffect(forward, focused, feed.highlights) {
        if (!focused) return@LaunchedEffect
        val tap = forward ?: return@LaunchedEffect
        // The feed can still be loading when the activity receives a tap.
        // Keep the tap pending until its matching highlight is available.
        val item = feed.highlights.firstOrNull { it.deliveryKey == tap.delivery } ?: return@LaunchedEffect
        if (!VoiceHighlightTap.consume(tap)) return@LaunchedEffect
        if (overlayAllowed(item) && !environment.busy() && !settings) {
            inbox.visible = false
            inbox.request = tap
        }
    }

    // A successful reservation updates feed history. Keying this effect to history would cancel
    // the coroutine between committing the receipt and actually showing the alert.
    LaunchedEffect(focused, page, inbox.visible, inbox.request, feed.highlights, p, options, now, settings) {
        if (!focused || settings || inbox.visible || inbox.request != null || page != VoicePage.IDLE || !p.voicePopups || !p.showBubbles) return@LaunchedEffect
        val candidate = withContext(Dispatchers.Default) {
            VoiceHighlights.next(feed, options, System.currentTimeMillis())
        } ?: return@LaunchedEffect
        delay(350)
        if (environment.busy() || !environment.permitted(false) || page != VoicePage.IDLE) return@LaunchedEffect
        if (vm.recordVoiceEvent(candidate.item, VoiceHighlightEvent.SHOWN)) {
            delivery = candidate.item.deliveryKey
            page = VoicePage.ALERT
        }
    }

    LaunchedEffect(inbox.request, focused) {
        val request = inbox.request ?: return@LaunchedEffect
        if (!focused) return@LaunchedEffect
        inbox.request = null
        if (!VoiceHighlightTap.fresh(request) || settings) return@LaunchedEffect
        delivery = request.delivery
        start = request
        page = VoicePage.PLAYER
    }

    // Evaluate against one frame. An inbox tap can arm a player before a previous
    // frame's effect runs, while that frame still has a null selection.
    val suppressAlert = page == VoicePage.ALERT &&
        (
            !focused ||
                !p.voicePopups ||
                !p.publicChecks ||
                !p.showBubbles ||
                selected?.item?.followId in p.voiceMuted ||
                VoiceHighlights.quiet(p, options, now) ||
                environment.busy()
            )
    if (page != VoicePage.IDLE && (selected == null || inbox.visible || suppressAlert)) {
        LaunchedEffect(delivery, page) { close() }
    }
    if (inbox.visible) {
        val stories = remember(feed, now) {
            feed.highlights.mapNotNull { VoiceHighlights.prepare(feed, it, now) }.sortedByDescending { it.saved }
        }
        val blocker = feed.voiceRefreshBlocker(now)
        VoiceBriefSheet(stories, feed.opened, blocker ?: feed.status.ifBlank { "No current voice highlights." }, if (blocker == null) vm::refreshFeed else null, {
            inbox.visible = false
        }, inbox::listen, {
            inbox.visible = false
            settings = true
        }) { story ->
            inbox.visible = false
            delivery = story.item.deliveryKey
            page = VoicePage.STORY
        }
    }
    if (settings) {
        ModalBottomSheet(onDismissRequest = { settings = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp)) {
                item {
                    Text("Voice highlights", style = MaterialTheme.typography.headlineSmall)
                    VoiceHighlightSettings(vm, feed, options, selected?.item?.followId) { settings = false }
                }
            }
        }
    }
    val story = selected ?: return
    val item = story.item
    val player = key(item.deliveryKey) { rememberVoiceHighlightPlayer(p.voiceRemoteSpeech) }
    val scopeKey = item.deliveryKey
    // A restored player is paused. A genuine tap arms exactly one playback.
    var authorized by remember(scopeKey, page, player) { mutableStateOf(false) }
    val text = if (page == VoicePage.STORY) story.summary else story.teaser
    var heard by remember(scopeKey) { mutableStateOf(false) }
    LaunchedEffect(scopeKey, player.state.playing) {
        if (!heard && player.state.playing) {
            heard = true
            vm.voiceEvent(item, VoiceHighlightEvent.LISTENED)
        }
    }
    LaunchedEffect(scopeKey, page, player) {
        if (page == VoicePage.ALERT) {
            player.warm()
        } else if (page == VoicePage.PLAYER || page == VoicePage.STORY) {
            val event = if (page == VoicePage.PLAYER) VoiceHighlightEvent.CHECK else VoiceHighlightEvent.EXPLORED
            if (!vm.recordVoiceEvent(item, event)) {
                close()
                return@LaunchedEffect
            }
            authorized = true
            // The vault check can suspend. Do not let a late result speak through a
            // settings dialog, a revoked overlay grant or a subsequent app visit.
            val tap = start
            start = null
            if (tap != null &&
                tap.delivery == scopeKey &&
                VoiceHighlightTap.fresh(tap) &&
                (!tap.overlay || overlayAllowed(item)) &&
                !settings &&
                !inbox.visible &&
                window.isWindowFocused &&
                lifecycle.currentState == Lifecycle.State.RESUMED &&
                !environment.busy()
            ) {
                player.play(text)
            } else {
                player.cue(text)
            }
        }
    }
    fun stop() {
        start = null
        player.stop()
    }
    fun toggle() {
        if (!authorized || !focused || settings) return
        if (player.state.durationMs == 0L && !player.state.preparing && !player.state.playing) player.play(text) else player.toggle()
    }
    fun dismiss() {
        stop()
        vm.voiceEvent(item, VoiceHighlightEvent.DISMISSED)
        close()
    }
    fun captions() = vm.preferences { it.copy(voiceCaptions = !it.voiceCaptions) }
    val bounds = Modifier.fillMaxSize().zIndex(5f).safeDrawingPadding()
    if (page == VoicePage.PLAYER || page == VoicePage.STORY) {
        BackHandler(enabled = !settings) {
            stop()
            close()
        }
    }
    key(scopeKey) {
        when (page) {
            VoicePage.ALERT -> VoiceHighlightAlert(
                story.topic, story.clipSeconds, p.voiceTimeoutSeconds, p.voicePosition,
                onMove = { y -> vm.preferences { it.copy(voicePosition = y) } },
                onPlay = {
                    start = VoiceHighlightTap.inApp(scopeKey)
                    page = VoicePage.PLAYER
                },
                onDismiss = ::dismiss,
                modifier = bounds.padding(top = 72.dp, bottom = 116.dp),
                onTimeout = ::close
            )
            VoicePage.PLAYER -> VoiceHighlightMini(
                story, player.state, p.voiceCaptions, ::captions, ::toggle, player::seek,
                onLearnMore = {
                    player.cue(story.summary)
                    start = if (p.voiceAutoPlay) VoiceHighlightTap.inApp(scopeKey) else null
                    page = VoicePage.STORY
                },
                onDismiss = ::dismiss,
                modifier = bounds
            )
            VoicePage.STORY -> VoiceHighlightDetail(
                story, player.state, p.voiceCaptions, story.saved, ::captions, ::toggle, player::seek,
                onBack = {
                    stop()
                    close()
                },
                onSave = { vm.voiceEvent(item, if (story.saved) VoiceHighlightEvent.UNSAVED else VoiceHighlightEvent.SAVED) },
                onSettings = {
                    stop()
                    settings = true
                },
                onSource = {
                    stop()
                    try {
                        uriHandler.openUri(item.url)
                    } catch (_: RuntimeException) {
                        Toast.makeText(context, "Could not open this source.", Toast.LENGTH_SHORT).show()
                    }
                },
                onAsk = {
                    stop()
                    vm.ask(item) { id ->
                        close()
                        open(id)
                    }
                },
                modifier = bounds
            )
            VoicePage.IDLE -> Unit
        }
    }
    LaunchedEffect(vm.error) {
        if (vm.error.isNotBlank()) Toast.makeText(context, vm.error, Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceBriefSheet(
    stories: List<VoiceHighlightBrief>,
    opened: List<String>,
    emptyMessage: String,
    refresh: (() -> Unit)?,
    close: () -> Unit,
    listen: (AssistHighlight) -> Unit,
    preferences: () -> Unit,
    read: (VoiceHighlightBrief) -> Unit
) {
    val saved = stories.filter { it.saved }
    var savedOnly by rememberSaveable { mutableStateOf(false) }
    val filtered = if (savedOnly && saved.isNotEmpty()) saved else stories
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Today’s brief", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            if (refresh != null) IconButton(onClick = refresh) { Icon(Icons.Rounded.Refresh, "Check for new updates") }
            IconButton(onClick = preferences) { Icon(Icons.Rounded.Tune, "Voice highlight settings") }
        }
        if (saved.isNotEmpty()) {
            FilterChip(
                selected = savedOnly,
                onClick = { savedOnly = !savedOnly },
                label = { Text("Saved (${saved.size})") },
                modifier = Modifier.padding(horizontal = 20.dp).testTag("voice.highlight.savedOnly")
            )
        }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().testTag("voice_highlight_inbox")) {
            if (stories.isEmpty()) {
                item { Text(emptyMessage, Modifier.padding(20.dp)) }
            }
            items(filtered, key = { it.item.deliveryKey }) { brief ->
                Row(
                    Modifier.fillMaxWidth().clickable { read(brief) }.padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VoiceHighlightLogo(Modifier.size(40.dp))
                    Column(Modifier.weight(1f)) {
                        Text(brief.title, style = MaterialTheme.typography.titleMedium)
                        val viewed = if (brief.item.deliveryKey in opened) " · Opened" else ""
                        Text("${brief.topic} · ${brief.clipSeconds}s$viewed", style = MaterialTheme.typography.bodySmall)
                        Text(brief.item.source.removePrefix("www."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (brief.saved) Icon(Icons.Rounded.Bookmark, "Saved", tint = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = { listen(brief.item) }) { Icon(Icons.Rounded.PlayArrow, "Play ${brief.title}") }
                }
            }
        }
    }
}
