package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlights
import dev.chungjungsoo.gptmobile.data.workspace.voiceRefreshBlocker

internal fun AssistPreferences.voiceAlerts(enabled: Boolean) = copy(
    voiceHighlights = enabled,
    showHighlights = enabled || showHighlights,
    showBubbles = enabled && voicePopups || showBubbles,
    voiceOverlay = enabled && voiceOverlay,
    voiceRemoteSpeech = enabled && voiceRemoteSpeech
)

internal fun AssistPreferences.voicePopupDelivery(enabled: Boolean) = copy(
    voicePopups = enabled,
    showBubbles = enabled || showBubbles,
    voiceOverlay = enabled && voiceOverlay
)

internal fun AssistPreferences.voiceTopic(id: String, enabled: Boolean) = copy(
    voiceMuted = if (enabled) voiceMuted - id else (voiceMuted + id).distinct().takeLast(20)
)

@Composable
internal fun VoiceHighlightSettings(vm: VirtualAssistViewModel, feed: AssistFeedState, options: AssistOptions, topic: String? = null, done: (() -> Unit)? = null) {
    val p = feed.preferences
    val active = p.voiceHighlights && p.voicePopups && p.showBubbles && p.showHighlights
    var advanced by rememberSaveable { mutableStateOf(false) }
    AssistGroup("Virtual Assistant") {
        AssistToggle(
            "Voice highlights",
            "Listen to short updates from Today’s brief",
            p.voiceHighlights
        ) { on -> vm.preferences { it.voiceAlerts(on) } }
        if (p.voiceHighlights) {
            if (!p.showHighlights) {
                AssistToggle("Home highlights", "Show Today’s brief on Home", false) { on ->
                    vm.preferences { it.copy(showHighlights = on) }
                }
            }
            AssistToggle(
                "Right-edge alerts",
                if (active) "Show a silent Nexus logo for new stories" else "Listen on demand in Today’s brief",
                active,
                p.showHighlights
            ) { on -> vm.preferences { it.voicePopupDelivery(on) } }
            AssistToggle("Auto-play summary", "Use your Voice Chat voice on the next page", p.voiceAutoPlay) { on ->
                vm.preferences { it.copy(voiceAutoPlay = on) }
            }
            AssistToggle("Show captions", "Follow the words as they play", p.voiceCaptions) { on ->
                vm.preferences { it.copy(voiceCaptions = on) }
            }
            for (follow in feed.follows.filter { !it.paused && (topic == null || it.id == topic) }) {
                AssistToggle(follow.name, "Include in voice alerts", follow.id !in p.voiceMuted) { on ->
                    vm.preferences { it.voiceTopic(follow.id, on) }
                }
            }
        }
    }
    if (active) AssistNote("Tap the logo to listen or open Today’s brief to replay a missed clip.")
    if (p.voiceHighlights) {
        val now = System.currentTimeMillis()
        val blocker = feed.voiceRefreshBlocker(now)
        if (blocker != null) {
            AssistNote(blocker)
        } else {
            if (active && VoiceHighlights.quiet(p, options, now)) AssistNote("Quiet hours are active. You can still listen in Today’s brief.")
            if (feed.status.isNotBlank()) AssistNote(feed.status)
            if (options.unmetered) AssistNote("Updates wait for an unmetered connection.")
            TextButton(onClick = { vm.refreshFeed() }) { Text("Check for updates") }
        }
        TextButton(onClick = { advanced = !advanced }, modifier = Modifier.testTag("voice_highlight_limits")) {
            Text(if (advanced) "Hide timing and permissions" else "Timing and permissions")
        }
        if (advanced) {
            VoiceHighlightLimits(vm, p, options)
            VoiceHighlightPermissions(vm, p, active)
        }
    }
    if (done != null) Button(onClick = done, modifier = Modifier.fillMaxWidth()) { Text("Done") }
}

@Composable
private fun VoiceHighlightLimits(vm: VirtualAssistViewModel, p: AssistPreferences, options: AssistOptions) {
    AssistGroup("Playback and alerts") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Alert duration")
            AssistChoices(listOf(6, 10, 15, 30).map { it to "${it}s" }, p.voiceTimeoutSeconds) { seconds ->
                vm.preferences { it.copy(voiceTimeoutSeconds = seconds) }
            }
            Text("Voice clip target")
            AssistChoices(listOf(8, 9, 12, 15).map { it to "${it}s" }, p.voiceClipSeconds) { seconds ->
                vm.preferences { it.copy(voiceClipSeconds = seconds) }
            }
            Text("Summary target")
            AssistChoices(listOf(16, 25, 35, 45).map { it to "${it}s" }, p.voiceSummarySeconds) { seconds ->
                vm.preferences { it.copy(voiceSummarySeconds = seconds) }
            }
            Text("Daily limit")
            AssistChoices(listOf(1, 3, 5, 8).map { it to it.toString() }, p.voiceDailyLimit) { count ->
                vm.preferences { it.copy(voiceDailyLimit = count) }
            }
            Text("Minimum interval")
            AssistChoices(listOf(15, 45, 90, 180).map { it to "$it min" }, p.voiceIntervalMinutes) { minutes ->
                vm.preferences { it.copy(voiceIntervalMinutes = minutes) }
            }
            Text("Vertical position")
            AssistChoices(listOf(0f to "Top", 0.5f to "Middle", 1f to "Bottom"), p.voicePosition) { y ->
                vm.preferences { it.copy(voicePosition = y) }
            }
            AssistNote("Drag an alert up or down to position it. Swipe right to dismiss.")
        }
    }
    AssistGroup("Quiet hours") {
        VoiceHour("From", p.voiceQuietStart) { hour -> vm.preferences { it.copy(voiceQuietStart = hour) } }
        VoiceHour("Until", p.voiceQuietEnd) { hour -> vm.preferences { it.copy(voiceQuietEnd = hour) } }
    }
    AssistNote("Use the same start and end time to turn off this interval." + if (options.quiet) " Assistant quiet hours from 9 pm to 8 am also apply." else "")
}

@Composable
private fun VoiceHour(label: String, hour: Int, set: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(onClick = { set(Math.floorMod(hour - 1, 24)) }) { Text("−1 h") }
        Text(hour.toString().padStart(2, '0') + ":00", style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = { set(Math.floorMod(hour + 1, 24)) }) { Text("+1 h") }
    }
}

@Composable
private fun VoiceHighlightPermissions(vm: VirtualAssistViewModel, p: AssistPreferences, active: Boolean) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    LifecycleResumeEffect(context) {
        granted = Settings.canDrawOverlays(context)
        onPauseOrDispose { }
    }
    val overlay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        granted = Settings.canDrawOverlays(context)
        if (granted && vm.options.value.enabled && !vm.privateMode.value) {
            vm.preferences { it.copy(voiceOverlay = it.voiceHighlights && it.voicePopups && it.showBubbles && it.showHighlights) }
        }
    }
    AssistGroup("Optional access") {
        AssistToggle(
            "Display over other apps",
            "Show only the Nexus logo while your device is unlocked. Tap it to open Nexus and listen.",
            p.voiceOverlay && granted,
            active
        ) { on ->
            if (on && !Settings.canDrawOverlays(context)) {
                try {
                    overlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "Overlay settings are unavailable on this device.", Toast.LENGTH_SHORT).show()
                } catch (_: SecurityException) {
                    Toast.makeText(context, "Android blocked overlay access.", Toast.LENGTH_SHORT).show()
                }
            } else {
                vm.preferences { it.copy(voiceOverlay = on && it.voiceHighlights && it.voicePopups && it.showBubbles && it.showHighlights) }
            }
        }
        AssistToggle(
            "Allow Gateway narration",
            "When you choose a Gateway voice, send the spoken text to that Gateway for speech synthesis.",
            p.voiceRemoteSpeech
        ) { on -> vm.preferences { it.copy(voiceRemoteSpeech = on) } }
    }
}
