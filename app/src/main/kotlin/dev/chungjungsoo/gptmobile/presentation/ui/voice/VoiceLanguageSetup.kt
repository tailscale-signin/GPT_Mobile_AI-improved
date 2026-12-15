package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import dev.chungjungsoo.gptmobile.presentation.common.DetailsSection
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.util.Locale

/** Browsing and selecting a card is local UI state; only Continue accepts an exact install plan. */
@Composable
internal fun VoiceLanguageSetup(
    selected: VoiceSetupPlan?,
    recognition: LocalVoiceModelState?,
    speech: LocalVoiceModelState?,
    installation: VoiceInstallState,
    applying: Boolean,
    ready: Boolean,
    error: String?,
    select: (VoiceSetupPlan) -> Unit,
    retry: () -> Unit,
    cancel: () -> Unit,
    advanced: () -> Unit,
    report: () -> Unit = {},
    recognitionLanguage: String? = null,
    replyLanguage: String? = null,
    preparationMessage: String? = null,
    forcedAlignmentModel: LocalVoiceModelState? = null,
    plans: Map<VoiceSetupPreset, VoiceSetupPlan>? = null,
    portugalModel: LocalVoiceModelState? = null,
    preview: (() -> Unit)? = null,
    previewState: VoiceSetupPreviewState = VoiceSetupPreviewState(),
    stopPreview: () -> Unit = {},
    recommended: VoiceSetupPreset? = null
) {
    var changeSelection by rememberSaveable(selected?.install?.identity) { mutableStateOf(false) }
    var choicePreset by rememberSaveable { mutableStateOf<String?>(null) }
    var choiceIdentity by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmedIdentity by rememberSaveable(error) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val choice = VoiceSetupPreset.entries.firstOrNull { it.name == choicePreset }?.let { preset -> choiceIdentity?.let { VoiceSetupChoice(preset, it) } }
    val previewPlan = choice?.resolve(plans)
    Surface(color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().testTag("voice_language_setup"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selected == null || changeSelection) {
                Text("Choose your voice languages", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Spoken replies, on your phone.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                VoiceSetupPreset.entries.forEach { preset ->
                    val plan = plans?.get(preset)
                    val checked = previewPlan?.preset == preset
                    OutlinedCard(
                        onClick = {
                            if (plan != null && !applying) {
                                choicePreset = preset.name
                                choiceIdentity = plan.install.identity
                                confirmedIdentity = null
                            }
                        },
                        enabled = !applying && plan != null,
                        modifier = Modifier.fillMaxWidth().testTag("voice_setup_${preset.name.lowercase()}").semantics { this.selected = checked },
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(preset.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                if (preset == recommended) Text(stringResource(R.string.voice_intro_suggested), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                if (checked) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            }
                            if (plan != null) {
                                VoiceSetupLanguages(plan)
                            } else {
                                Text("Checking available packs…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                previewPlan?.let { plan ->
                    Text("${plan.install.packs.size} packs · ${Formatter.formatShortFileSize(context, plan.downloadBytes)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text("Installed packs are reused. Microphone access is requested when you start voice chat.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    DetailsSection("Download details") {
                        Text("Recognition: ${plan.recognition.model.supportedLanguages.size} languages", style = MaterialTheme.typography.labelLarge)
                        Text(plan.recognition.model.supportedLanguages.joinToString { Locale.forLanguageTag(it).displayLanguage }, style = MaterialTheme.typography.bodySmall)
                        plan.progress(null, null, null, null).packs.forEach { Text(it.title, style = MaterialTheme.typography.bodySmall) }
                        Text("Only the selected processor pack is downloaded.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (choice != null && previewPlan == null) Text("Available packs changed. Select a language option again to review its download.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    onClick = {
                        previewPlan?.takeIf { !applying && confirmedIdentity != it.install.identity }?.let {
                            confirmedIdentity = it.install.identity
                            changeSelection = false
                            select(it)
                        }
                    },
                    enabled = !applying && previewPlan != null && confirmedIdentity != previewPlan.install.identity,
                    modifier = Modifier.fillMaxWidth().testTag("voice_setup_continue")
                ) { Text("Continue") }
                if (selected != null) TextButton(onClick = { changeSelection = false }) { Text("Back to current download") }
            } else {
                val progress = selected.progress(recognition, speech, forcedAlignmentModel, portugalModel)
                val active = progress.active
                val message = error ?: progress.error
                Text(selected.preset.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                VoiceSetupLanguages(selected)
                Text("${progress.readyCount} of ${progress.packs.size} packs verified", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                when {
                    applying -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Saving your voice setup…")
                    }
                    error != null -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        Button(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Retry voice setup") }
                    }
                    ready && progress.ready -> {
                        Text("Voice is ready", color = MaterialTheme.colorScheme.primary)
                        if (preview != null) {
                            TextButton(onClick = if (previewState.playing) stopPreview else preview, modifier = Modifier.testTag("voice_setup_preview")) {
                                Text(if (previewState.playing) "Stop sample" else "Play a sample")
                            }
                            if (previewState.completed) Text("Sample playback completed on this phone.", style = MaterialTheme.typography.bodySmall)
                            previewState.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    progress.ready -> {
                        Text("Preparing your selected voice…")
                        TextButton(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Retry voice setup") }
                    }
                    active != null -> {
                        VoiceTransferProgress(active.state?.transferStage, progress.receivedBytes, progress.totalBytes)
                        Text("${Formatter.formatShortFileSize(context, progress.receivedBytes)} of ${Formatter.formatShortFileSize(context, progress.totalBytes)}")
                        TextButton(onClick = cancel, modifier = Modifier.testTag("voice_setup_cancel")) { Text("Cancel download") }
                    }
                    installation.pending -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(installation.waitingMessage())
                        TextButton(onClick = cancel, modifier = Modifier.testTag("voice_setup_cancel")) { Text("Cancel download") }
                    }
                    progress.checking && message == null -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Checking your selected voice packs…")
                    }
                    else -> {
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (installation.failure != null && message == null) Text("The download did not finish. Resume to reuse verified files.", color = MaterialTheme.colorScheme.error)
                        if (installation.phase == "CANCELLED") Text("Download paused. Your verified files are kept.")
                        progress.packs.firstOrNull { !it.ready }?.let { Text("${it.title} still needs to be installed.", style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Resume download") }
                    }
                }
                DetailsSection("Download details") {
                    Text("${Formatter.formatShortFileSize(context, progress.totalBytes)} total", style = MaterialTheme.typography.labelLarge)
                    progress.packs.forEach { VoiceSetupPackStatus(it.title, it.state) }
                    Text("Recognition: ${recognitionLanguage?.let { Locale.forLanguageTag(it).displayName } ?: "${selected.recognition.model.supportedLanguages.size} languages"}", style = MaterialTheme.typography.bodySmall)
                    replyLanguage?.let { Text("Spoken replies: ${Locale.forLanguageTag(it).displayName}", style = MaterialTheme.typography.bodySmall) }
                    preparationMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                if (!ready && (installation.failure != null || installation.pending || active != null)) TextButton(onClick = report) { Text("Report download problem") }
                TextButton(onClick = {
                    stopPreview()
                    changeSelection = true
                }, enabled = !applying) { Text("Change language support") }
            }
            if (error != null && selected == null) Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = {
                stopPreview()
                advanced()
            }, enabled = !applying) { Text("Voice settings") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSetupLanguages(plan: VoiceSetupPlan) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        plan.spokenLanguages().forEach { language ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = language.label }
            ) {
                Text(voiceLanguageFlag(language.tag), modifier = Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.bodyMedium)
                Text(language.tag, modifier = Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun VoiceSetupPackStatus(title: String, state: LocalVoiceModelState?) {
    val status = when (state?.status) {
        LocalVoiceModelStatus.READY -> "Verified and installed"
        LocalVoiceModelStatus.DOWNLOADING -> voiceTransferLabel(state.transferStage)
        LocalVoiceModelStatus.FAILED -> "Download needs attention"
        LocalVoiceModelStatus.NOT_INSTALLED -> "Not installed"
        LocalVoiceModelStatus.CHECKING, null -> "Checking files…"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
