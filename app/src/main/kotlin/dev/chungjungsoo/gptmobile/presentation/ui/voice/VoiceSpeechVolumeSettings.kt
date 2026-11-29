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
    if (volume != VoiceSpeechVolume.DEFAULT) OutlinedButton(onClick = { change(VoiceSpeechVolume.DEFAULT) }) { Text("Reset to 100%") }
    Text("Boost quiet voices up to 200% without changing their pitch.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Android system voices apply up to 100%. Device volume is separate.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
