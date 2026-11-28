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
    enabled: Boolean = true
) {
    val pack = requireNotNull(VoiceRecognitionModelCatalog.pack(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU))
    val current = model ?: LocalVoiceModelState(totalBytes = pack.downloadBytes)
    val selected = recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE &&
        recognitionConfiguration.model == VoiceRecognitionModel.NEMOTRON_3_5 &&
        recognitionConfiguration.compute == VoiceRecognitionCompute.CPU
    Column(modifier.testTag("voice_translation_recognition_pack"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Local translation recognition", style = MaterialTheme.typography.titleSmall)
        Text("Nemotron 3.5 · CPU · Recognize either language on this phone.", style = MaterialTheme.typography.bodySmall)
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
                    Text("Download local translation recognition · ${(pack.downloadBytes + 524_288) / 1_048_576} MiB")
                }
            }
        }
        current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
