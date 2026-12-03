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
import dev.chungjungsoo.gptmobile.data.voice.PocketCaptionModelStore

@Composable
internal fun PocketCaptionModelCard(state: LocalVoiceModelState?, enabled: Boolean, install: () -> Unit, cancel: () -> Unit) {
    val current = state ?: LocalVoiceModelState(totalBytes = PocketCaptionModelStore.TOTAL_BYTES)
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("pocket_caption_model"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("English word highlights", style = MaterialTheme.typography.titleMedium)
            Text("The optional English pack listens to a copy of the audio during playback. Words are highlighted when the recognized text matches. Existing local recognition files are reused.", style = MaterialTheme.typography.bodySmall)
            when (current.status) {
                LocalVoiceModelStatus.READY -> Text("Installed and verified", color = MaterialTheme.colorScheme.primary)
                LocalVoiceModelStatus.CHECKING -> Text("Checking the caption timing pack…")
                LocalVoiceModelStatus.DOWNLOADING -> {
                    VoiceTransferProgress(current.transferStage, current.downloadedBytes, current.totalBytes)
                    TextButton(onClick = cancel) { Text("Cancel caption download") }
                }
                LocalVoiceModelStatus.NOT_INSTALLED, LocalVoiceModelStatus.FAILED -> {
                    Button(onClick = install, enabled = enabled, modifier = Modifier.testTag("download_pocket_captions")) {
                        Text("Download English word timing · up to ${(PocketCaptionModelStore.TOTAL_BYTES + 524_288) / 1_048_576} MiB")
                    }
                }
            }
            current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
