package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus

@Composable
internal fun PortugueseSpeechModelCard(state: LocalVoiceModelState?, enabled: Boolean, install: () -> Unit, cancel: () -> Unit, remove: () -> Unit) {
    val current = state ?: LocalVoiceModelState(totalBytes = 0)
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("portuguese_speech_model"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Portuguese · Portugal", style = MaterialTheme.typography.titleMedium)
            Text("F07 adds a husky female voice and M02 a deep male voice. The original F3 and M1 voices remain available. São Miguel pronunciation is experimental.", style = MaterialTheme.typography.bodySmall)
            when (current.status) {
                LocalVoiceModelStatus.READY -> {
                    Text("Selected voice pack installed and verified", color = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = remove, enabled = enabled, modifier = Modifier.testTag("remove_portuguese_speech")) { Text("Remove selected Portuguese voices") }
                }
                LocalVoiceModelStatus.CHECKING -> Text("Checking Portuguese voices…")
                LocalVoiceModelStatus.DOWNLOADING -> {
                    VoiceTransferProgress(current.transferStage, current.downloadedBytes, current.totalBytes)
                    TextButton(onClick = cancel, modifier = Modifier.testTag("cancel_portuguese_speech")) { Text("Cancel Portuguese download") }
                }
                LocalVoiceModelStatus.NOT_INSTALLED, LocalVoiceModelStatus.FAILED -> {
                    val size = if (current.totalBytes > 0) " · ${(current.totalBytes + 524_288) / 1_048_576} MiB" else ""
                    Button(onClick = install, enabled = enabled, modifier = Modifier.testTag("download_portuguese_speech")) {
                        Text((if (current.status == LocalVoiceModelStatus.FAILED) "Retry selected Portuguese voices" else "Download selected Portuguese voices") + size)
                    }
                }
            }
            Text("Speech stays on this phone. Fully offline translation also needs a local AI model and local recognition.", style = MaterialTheme.typography.bodySmall)
            current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
