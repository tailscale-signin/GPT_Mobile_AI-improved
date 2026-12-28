package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState
import dev.chungjungsoo.gptmobile.data.model.aiProfileDisplayName
import dev.chungjungsoo.gptmobile.data.voice.VoiceTransferStage
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayModelPreparationContent
import java.util.Locale

private enum class SetupPanel { PROFILE, VOICE, SETTINGS, SAMPLE }

@Composable
internal fun VoiceFirstUseScreen(
    voice: VoiceFirstUse,
    state: VoiceEntryState,
    select: (String) -> Unit,
    start: () -> Unit,
    back: () -> Unit,
    skip: () -> Unit,
    connect: () -> Unit,
    modelPreparation: GatewayModelPreparationState?,
    recheckModel: () -> Unit,
    personalize: () -> Unit,
    gatewaySpeech: Boolean,
    setup: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val profile = state.profiles.firstOrNull { it.uid == state.selected }
    val stage = voice.stage
    var panel by rememberSaveable { mutableStateOf<SetupPanel?>(null) }
    fun show(next: SetupPanel?) {
        voice.stop()
        panel = next
    }
    fun chooseProfile() {
        if (state.profiles.isEmpty()) {
            show(null)
            connect()
        } else {
            show(SetupPanel.PROFILE)
        }
    }
    fun type() {
        show(null)
        if (profile == null) chooseProfile() else voice.type()
    }
    val primary = when (stage) {
        VoiceFirstUseStage.READY -> when {
            state.profiles.isEmpty() -> "Connect your AI"
            profile == null -> "Choose AI profile"
            else -> "Continue"
        }
        VoiceFirstUseStage.OPTIONS -> "Choose voice settings"
        VoiceFirstUseStage.DOWNLOADING -> "Pause download"
        VoiceFirstUseStage.RETRY -> if (voice.setupError != null) "Retry voice setup" else "Resume download"
        VoiceFirstUseStage.PREPARING -> "Retry voice setup"
        VoiceFirstUseStage.INSTALL -> "Continue"
        VoiceFirstUseStage.SAVING -> "Saving…"
        VoiceFirstUseStage.CHECKING -> "Checking files…"
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        val available = maxHeight
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = available).padding(vertical = 8.dp).testTag("voice_first_use"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        voice.stop()
                        back()
                    },
                    modifier = Modifier.background(colors.surfaceContainerHigh, CircleShape).testTag("voice_setup_close")
                ) { Icon(Icons.Rounded.Close, stringResource(R.string.voice_intro_close), tint = colors.onSurface) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { show(SetupPanel.SETTINGS) }, enabled = !voice.applying, modifier = Modifier.testTag("voice_intro_advanced")) {
                    Icon(Icons.Rounded.Tune, "Voice settings", tint = colors.onSurface)
                }
            }
            Spacer(Modifier.weight(.55f))
            VoiceSetupWave(Modifier.height(if (available < 660.dp) 92.dp else 142.dp))
            Text(
                "Set up voice",
                Modifier.padding(horizontal = 20.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                "Speak or type in the same chat.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                VoiceSetupChoices(
                    voice = voice,
                    profileName = profile?.let { aiProfileDisplayName(it.name) } ?: if (state.profiles.isEmpty()) "Connect your AI" else "Choose profile",
                    chooseProfile = ::chooseProfile,
                    chooseVoice = {
                        if (voice.ready) personalize() else show(SetupPanel.VOICE)
                    },
                    sample = {
                        when {
                            voice.previewState.playing || voice.previewState.preparing -> voice.stop()
                            voice.play != null -> voice.play.invoke()
                            else -> show(SetupPanel.SAMPLE)
                        }
                    }
                )
                modelPreparation?.let { GatewayModelPreparationContent(it, recheckModel) }
                listOfNotNull(state.error, voice.setupError, voice.previewState.error).distinct().forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.error)
                }
            }
            Spacer(Modifier.weight(1f))
            Column(
                Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                VoiceSetupStatus(voice)
                Spacer(Modifier.height(16.dp))
                if (stage == VoiceFirstUseStage.DOWNLOADING) {
                    Button(onClick = ::type, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("voice_setup_type")) {
                        Text("Continue with text", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = voice.pause, modifier = Modifier.testTag("voice_setup_cancel")) { Text(primary) }
                } else {
                    Button(
                        onClick = {
                            when (stage) {
                                VoiceFirstUseStage.READY -> if (profile == null) chooseProfile() else start()
                                VoiceFirstUseStage.OPTIONS -> show(SetupPanel.VOICE)
                                VoiceFirstUseStage.INSTALL -> voice.download()
                                VoiceFirstUseStage.RETRY, VoiceFirstUseStage.PREPARING -> voice.retry()
                                else -> Unit
                            }
                        },
                        enabled = !voice.applying && stage != VoiceFirstUseStage.CHECKING,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(
                            when (stage) {
                                VoiceFirstUseStage.READY -> "voice_enable_start"
                                VoiceFirstUseStage.RETRY, VoiceFirstUseStage.PREPARING -> "voice_setup_retry"
                                else -> "voice_intro_recommended"
                            }
                        )
                    ) {
                        Text(primary, style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 10.dp).size(20.dp))
                    }
                    if (voice.ready) {
                        TextButton(onClick = skip, modifier = Modifier.testTag("voice_intro_skip")) { Text("Not now") }
                    } else {
                        TextButton(onClick = ::type, enabled = !voice.applying, modifier = Modifier.testTag("voice_setup_type")) { Text("Continue with text") }
                    }
                }
            }
        }
    }
    panel?.let { visible ->
        Dialog(onDismissRequest = { show(null) }) {
            Surface(shape = RoundedCornerShape(26.dp), color = colors.surface, contentColor = colors.onSurface) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when (visible) {
                                SetupPanel.PROFILE -> "AI profile"
                                SetupPanel.VOICE -> "Voice and language"
                                SetupPanel.SETTINGS -> "Voice settings"
                                SetupPanel.SAMPLE -> "Preview voice"
                            },
                            Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge
                        )
                        IconButton(onClick = { show(null) }) { Icon(Icons.Rounded.Close, "Close", tint = colors.onSurface) }
                    }
                    when (visible) {
                        SetupPanel.PROFILE -> {
                            state.profiles.forEach { option ->
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) {
                                        select(option.uid)
                                        show(null)
                                    }.padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(aiProfileDisplayName(option.name), Modifier.weight(1f))
                                    if (option.uid == state.selected) Icon(Icons.Rounded.Check, "Selected", tint = colors.primary)
                                }
                            }
                            TextButton(onClick = {
                                show(null)
                                connect()
                            }) { Text("Manage profiles") }
                        }
                        SetupPanel.VOICE -> setup()
                        SetupPanel.SETTINGS -> {
                            if (voice.ready) {
                                TextButton(onClick = {
                                    show(null)
                                    personalize()
                                }) { Text("Voice and captions") }
                            }
                            OutlinedButton(onClick = { show(SetupPanel.VOICE) }) { Text("Language and downloads") }
                            Text(stringResource(R.string.voice_intro_routing_title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(if (gatewaySpeech) R.string.voice_intro_routing_gateway else R.string.voice_intro_routing_local), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = {
                                show(null)
                                skip()
                            }, enabled = !voice.applying) { Text("Not now") }
                        }
                        SetupPanel.SAMPLE -> {
                            Text(
                                if (voice.ready) "Enable spoken replies to hear a preview." else "Finish setting up the voice on this phone to hear a sample. No microphone is needed."
                            )
                            Button(onClick = { show(SetupPanel.VOICE) }) { Text("Voice options") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceSetupChoices(
    voice: VoiceFirstUse,
    profileName: String,
    chooseProfile: () -> Unit,
    chooseVoice: () -> Unit,
    sample: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val active = voice.previewState.playing || voice.previewState.preparing
    val language = Locale.forLanguageTag(voice.language)
    val localeName = if (language.country.isEmpty()) language.displayName else "${language.displayLanguage.replaceFirstChar(Char::uppercaseChar)} (${language.country})"
    Surface(shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = sample,
                    enabled = !voice.applying,
                    modifier = Modifier.background(colors.primary, CircleShape).testTag("voice_setup_preview")
                ) {
                    Icon(
                        if (active) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        if (active) "Stop sample" else "Preview ${voice.name}",
                        Modifier.size(28.dp),
                        tint = colors.onPrimary
                    )
                }
                Row(
                    Modifier.weight(1f).clickable(enabled = !voice.applying, role = Role.Button, onClick = chooseVoice)
                        .padding(horizontal = 16.dp, vertical = 18.dp).testTag("voice_intro_personalize"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(voice.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(localeName, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(start = 80.dp, end = 18.dp), color = colors.outlineVariant)
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = chooseProfile)
                    .padding(horizontal = 16.dp, vertical = 18.dp).testTag("voice_setup_profile"),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Person, null, Modifier.size(28.dp), tint = colors.primary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("AI profile", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(profileName, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun VoiceSetupStatus(voice: VoiceFirstUse) {
    val colors = MaterialTheme.colorScheme
    val progress = voice.progress
    val stage = voice.stage
    if (stage == VoiceFirstUseStage.DOWNLOADING && progress != null) {
        val transfer = progress.active?.state?.transferStage
        val amount = if (progress.totalBytes > 0) (progress.receivedBytes.toFloat() / progress.totalBytes).coerceIn(0f, 1f) else 0f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    progress.active == null -> voice.installation.waitingMessage()
                    transfer == VoiceTransferStage.TRANSFERRING -> "Downloading voice"
                    else -> voiceTransferLabel(transfer)
                },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall
            )
            Text("${(amount * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, color = colors.primary)
        }
        LinearProgressIndicator(progress = { amount }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("voice_setup_progress"))
        return
    }
    val message = when (stage) {
        VoiceFirstUseStage.SAVING -> "Preparing your voice…"
        VoiceFirstUseStage.CHECKING -> "Checking available voice files…"
        VoiceFirstUseStage.PREPARING -> "Preparing your selected voice…"
        VoiceFirstUseStage.RETRY -> when {
            voice.installation.phase == "CANCELLED" -> "Download paused. Verified files are kept."
            voice.setupError != null -> null
            else -> progress?.error ?: "Download interrupted. Resume to reuse verified files."
        }
        else -> null
    }
    if (message != null) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (stage == VoiceFirstUseStage.INSTALL || stage == VoiceFirstUseStage.READY || stage == VoiceFirstUseStage.OPTIONS) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.Mic, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            Text("Mic access is only needed to speak.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        voice.downloadBytes?.takeIf { it > 0L && stage == VoiceFirstUseStage.INSTALL }?.let { size ->
            Text(
                "Continue to download ${Formatter.formatShortFileSize(LocalContext.current, size)}.",
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.primary
            )
        }
    }
}
