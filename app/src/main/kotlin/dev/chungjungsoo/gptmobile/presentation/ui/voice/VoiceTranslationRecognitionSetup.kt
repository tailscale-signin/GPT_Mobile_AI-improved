package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog

@Composable
internal fun VoiceTranslationRecognitionSetup(
    model: LocalVoiceModelState?,
    recognitionBackend: VoiceRecognitionBackend,
    recognitionConfiguration: VoiceRecognitionConfiguration,
    useLocal: () -> Unit,
    cancel: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    targetConfiguration: VoiceRecognitionConfiguration? = VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU)
) {
    val pack = targetConfiguration?.let { VoiceRecognitionModelCatalog.pack(it.model, it.compute) }
    val current = model.takeIf { pack != null } ?: LocalVoiceModelState(totalBytes = pack?.downloadBytes ?: 0)
    val selected = targetConfiguration != null &&
        recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE &&
        recognitionConfiguration.model == targetConfiguration.model &&
        recognitionConfiguration.compute == targetConfiguration.compute
    Column(modifier.testTag("voice_translation_recognition_pack"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Local translation recognition", style = MaterialTheme.typography.titleSmall)
        if (targetConfiguration != null) {
            Text("Nemotron 3.5 · ${targetConfiguration.compute.title} · Recognize either language on this phone.", style = MaterialTheme.typography.bodySmall)
            if (targetConfiguration.automaticCompute) {
                Text("Automatically selected for this phone. Only this processor's recognition pack is used.", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Text("Checking recognition processor…", style = MaterialTheme.typography.bodySmall)
        }
        when (current.status) {
            LocalVoiceModelStatus.CHECKING -> Text("Checking the local recognition pack…")
            LocalVoiceModelStatus.DOWNLOADING -> {
                VoiceTransferProgress(current.transferStage, current.downloadedBytes, current.totalBytes)
                TextButton(onClick = cancel, enabled = enabled, modifier = Modifier.testTag("voice_translation_recognition_cancel")) {
                    Text("Cancel recognition download")
                }
            }
            LocalVoiceModelStatus.READY -> {
                if (selected) {
                    Text("Using local translation recognition", color = MaterialTheme.colorScheme.primary)
                } else {
                    Text("Installed and verified", color = MaterialTheme.colorScheme.primary)
                    Button(onClick = useLocal, enabled = enabled, modifier = Modifier.testTag("voice_translation_recognition_use")) {
                        Text("Use local translation")
                    }
                }
            }
            LocalVoiceModelStatus.NOT_INSTALLED, LocalVoiceModelStatus.FAILED -> {
                Text("This recognition pack works with your translation languages and keeps your selected voices.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = useLocal, enabled = enabled, modifier = Modifier.testTag("voice_translation_recognition_use")) {
                    Text("Download local translation recognition · ${((pack?.downloadBytes ?: 0) + 524_288) / 1_048_576} MiB")
                }
            }
        }
        current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
