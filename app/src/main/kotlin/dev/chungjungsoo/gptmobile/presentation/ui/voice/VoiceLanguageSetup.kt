package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import java.util.Locale

/** Opening setup only describes the choices. A deliberate selection owns the download. */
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
    plans: Map<VoiceSetupPreset, VoiceSetupPlan>? = null
) {
    var changeSelection by rememberSaveable(selected) { mutableStateOf(false) }
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().testTag("voice_language_setup"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selected == null || changeSelection) {
                Text("Choose your voice languages", style = MaterialTheme.typography.titleLarge)
                Text("Choose English or seven-language speech. Both include captions, and any voice packs already installed are reused.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                VoiceSetupPreset.entries.forEach { preset ->
                    val plan = plans?.get(preset)
                    OutlinedCard(
                        onClick = {
                            plan?.let {
                                changeSelection = false
                                select(it)
                            }
                        },
                        enabled = !applying && plan != null,
                        modifier = Modifier.fillMaxWidth().testTag("voice_setup_${preset.name.lowercase()}"),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, contentColor = MaterialTheme.colorScheme.onSurface)
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(preset.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                plan?.let { "${it.recognition.model.title} · ${it.recognition.compute.title} recognition" }
                                    ?: "Checking recognition processor…",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                if (preset == VoiceSetupPreset.ENGLISH) "Pocket streaming · CPU voice" else "Pocket Multilingual streaming · CPU voice",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (preset == VoiceSetupPreset.MULTILINGUAL) {
                                Text("Recognizes 28 languages. Spoken replies support English, French, German, Spanish, Italian, Brazilian Portuguese and Dutch.", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Word captions included", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            plan?.let {
                                Text("Download · ${Formatter.formatShortFileSize(context, it.downloadBytes)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                Text("Recognition uses NPU on supported phones with the required Qualcomm runtime, or CPU on other phones. Only the selected processor pack is downloaded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (selected != null) TextButton(onClick = { changeSelection = false }) { Text("Back to current download") }
            } else {
                Text(selected.preset.title, style = MaterialTheme.typography.titleLarge)
                if (!applying && error == null && recognitionLanguage != null && replyLanguage != null) {
                    Text("Recognition: ${Locale.forLanguageTag(recognitionLanguage).displayName}", style = MaterialTheme.typography.bodySmall)
                    Text("Spoken replies: ${Locale.forLanguageTag(replyLanguage).displayName}", style = MaterialTheme.typography.bodySmall)
                }
                VoiceSetupPackStatus("${selected.recognition.model.title} · ${selected.recognition.compute.title} recognition", recognition)
                VoiceSetupPackStatus(if (selected.preset == VoiceSetupPreset.ENGLISH) "Pocket streaming" else "Pocket Multilingual streaming", speech)
                val alignmentSelected = selected.forcedAlignment
                if (alignmentSelected) VoiceSetupPackStatus("Pocket word timing", forcedAlignmentModel)
                val models = listOfNotNull(recognition, speech, forcedAlignmentModel.takeIf { alignmentSelected })
                val expectedModels = if (alignmentSelected) 3 else 2
                val active = models.firstOrNull { it.status == LocalVoiceModelStatus.DOWNLOADING }
                val checking = models.size < expectedModels || models.any { it.status == LocalVoiceModelStatus.CHECKING }
                val message = error ?: models.firstNotNullOfOrNull { it.message }
                when {
                    applying -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Saving your voice setup…")
                    }
                    error != null -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        Button(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Retry voice setup") }
                    }
                    ready && models.size == expectedModels && models.all { it.status == LocalVoiceModelStatus.READY } -> Text(if (alignmentSelected) "All three model packs are installed." else "Both voice packs are ready.", color = MaterialTheme.colorScheme.primary)
                    models.size == expectedModels && models.all { it.status == LocalVoiceModelStatus.READY } -> {
                        Text(preparationMessage ?: "Applying the selected speech engine…")
                        TextButton(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Retry voice setup") }
                    }
                    active != null -> {
                        val total = models.sumOf { it.totalBytes }
                        val received = models.sumOf { it.downloadedBytes }
                        VoiceTransferProgress(active.transferStage, received, total)
                        Text("${Formatter.formatShortFileSize(context, received)} of ${Formatter.formatShortFileSize(context, total)}")
                        TextButton(onClick = cancel, modifier = Modifier.testTag("voice_setup_cancel")) { Text("Cancel download") }
                    }
                    installation.pending -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(installation.waitingMessage())
                        TextButton(onClick = cancel, modifier = Modifier.testTag("voice_setup_cancel")) { Text("Cancel download") }
                    }
                    checking && message == null -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Checking your selected voice packs…")
                    }
                    else -> {
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (installation.failure != null && message == null) {
                            Text("The download did not finish. Resume to reuse verified files.", color = MaterialTheme.colorScheme.error)
                        }
                        if (installation.phase == "CANCELLED") Text("Download paused. Your verified files are kept.")
                        Button(onClick = retry, modifier = Modifier.testTag("voice_setup_retry")) { Text("Resume download") }
                    }
                }
                if (!ready && (installation.failure != null || installation.pending || active != null)) {
                    TextButton(onClick = report) { Text("Report download problem") }
                }
                TextButton(onClick = { changeSelection = true }, enabled = !applying) { Text("Change language support") }
            }
            if (error != null && selected == null) Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = advanced, enabled = !applying) { Text("Voice settings") }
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
