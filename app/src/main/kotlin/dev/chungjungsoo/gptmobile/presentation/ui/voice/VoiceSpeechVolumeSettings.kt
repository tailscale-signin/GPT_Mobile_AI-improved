package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechVolume
import kotlin.math.roundToInt

@Composable
internal fun VoiceSpeechVolumeSettings(value: Float, change: (Float) -> Unit) {
    VoiceSettingsSection("Speech volume")
    val volume = VoiceSpeechVolume.normalize(value)
    val percentage = "${(volume * 100).roundToInt()}%"
    Text("Speech volume · $percentage")
    Slider(
        volume,
        { change((it * 20).roundToInt() / 20f) },
        modifier = Modifier.semantics {
            contentDescription = "Speech volume"
            stateDescription = percentage
        },
        valueRange = 0f..VoiceSpeechVolume.MAX,
        steps = 39
    )
    OutlinedButton(onClick = { change(VoiceSpeechVolume.DEFAULT) }, enabled = volume != VoiceSpeechVolume.DEFAULT) { Text("Reset to 100%") }
    Text("100% keeps the original level. Boost quiet voices up to 200% with soft limiting; speech speed and pitch stay the same.", style = MaterialTheme.typography.bodySmall)
    Text("Local and Gateway voices change during playback. Android system voices apply up to 100% when the next speech is queued. Device volume remains separate.", style = MaterialTheme.typography.bodySmall)
}
