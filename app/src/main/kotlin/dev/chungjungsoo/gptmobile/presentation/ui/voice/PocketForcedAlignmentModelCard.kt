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
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore

@Composable
internal fun PocketForcedAlignmentModelCard(state: LocalVoiceModelState?, enabled: Boolean, install: () -> Unit, cancel: () -> Unit, remove: () -> Unit) {
    val current = state ?: LocalVoiceModelState(totalBytes = PocketForcedAlignmentModelStore.TOTAL_BYTES)
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("pocket_forced_alignment_model"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(PocketForcedAlignmentModelStore.MODEL_NAME, style = MaterialTheme.typography.titleMedium)
            Text("Word timing for Pocket Multilingual in English, French, German, Spanish, Italian, Portuguese and Dutch.", style = MaterialTheme.typography.bodySmall)
            Text("Refines captions from the generated audio on this phone during playback without holding speech. Until word timing is available, captions keep the available text or phrase timing.", style = MaterialTheme.typography.bodySmall)
            when (current.status) {
                LocalVoiceModelStatus.READY -> {
                    Text("Pack installed and verified", color = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = remove, enabled = enabled, modifier = Modifier.testTag("remove_pocket_forced_alignment")) {
                        Text("Remove word alignment pack")
                    }
                }
                LocalVoiceModelStatus.CHECKING -> Text("Checking the multilingual word timing pack…")
                LocalVoiceModelStatus.DOWNLOADING -> {
                    VoiceTransferProgress(current.transferStage, current.downloadedBytes, current.totalBytes)
                    TextButton(onClick = cancel, modifier = Modifier.testTag("cancel_pocket_forced_alignment")) {
                        Text("Cancel word timing download")
                    }
                }
                LocalVoiceModelStatus.NOT_INSTALLED, LocalVoiceModelStatus.FAILED -> {
                    val action = if (current.status == LocalVoiceModelStatus.FAILED) "Retry multilingual word timing" else "Download multilingual word timing"
                    Button(onClick = install, enabled = enabled, modifier = Modifier.testTag("download_pocket_forced_alignment")) {
                        Text("$action · ${(PocketForcedAlignmentModelStore.TOTAL_BYTES + 524_288) / 1_048_576} MiB")
                    }
                }
            }
            current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
