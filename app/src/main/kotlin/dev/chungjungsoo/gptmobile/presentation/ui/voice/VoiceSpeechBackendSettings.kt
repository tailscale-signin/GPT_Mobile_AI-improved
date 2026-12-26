package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend

@Composable
internal fun VoiceSpeechBackendSettings(
    value: VoiceBackendSettings,
    selectBackend: (VoiceSpeechBackend) -> Unit,
    selectGateway: (String) -> Unit,
    recheckBackend: () -> Unit,
    enabled: Boolean
) {
    VoiceSettingsSection("Speech processing")
    VoiceChoice(
        "Speech engine",
        value.backend.name,
        VoiceRuntimeChoices.speech(dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled).map { it.name to it.label },
        { selectBackend(VoiceSpeechBackend.valueOf(it)) },
        enabled = enabled && value.loaded
    )
    if (value.backend == VoiceSpeechBackend.GATEWAY_CUDA) {
        VoiceChoice("Speech Gateway", value.gatewayUid, value.gateways.map { it.uid to it.name }, selectGateway, enabled = enabled && value.loaded)
        Text("Gateway speech sends reply text/tokens to your selected PC.", style = MaterialTheme.typography.bodySmall)
        if (value.gateways.isEmpty()) Text("Add a Gateway connection in Settings to use PC speech.", style = MaterialTheme.typography.bodySmall)
    } else if (value.backend.isStreamingLocal) {
        Text("These engines stream audio locally. Each model has its own voice quality and speed; try a preview on this phone.", style = MaterialTheme.typography.bodySmall)
        value.backend.streamingEngine()?.let(MediaPipeSpeechVoices::processorAvailability)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        when (value.backend) {
            VoiceSpeechBackend.PORTUGUESE_CPU ->
                Text("The Portugal pack provides female and male voices. Select Azores and São Miguel in Language settings for experimental pronunciation adjustments. Other islands retain the mainland pronunciation.", style = MaterialTheme.typography.bodySmall)
            VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU ->
                Text("Install the compiled Pocket pack below. Pocket GPU is available in both app builds. Pocket NPU requires the standard Android build and supported Qualcomm drivers; the GenieX build does not include this NPU runtime. An unavailable accelerator reports an error. Pocket CPU remains available in the engine selector.", style = MaterialTheme.typography.bodySmall)
            VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED ->
                Text("Prepare the GPU vocoder offline from installed standard Kokoro, or download the publisher’s GPU pack.", style = MaterialTheme.typography.bodySmall)
            VoiceSpeechBackend.LITERT_KOKORO_SM8750 ->
                Text("On Snapdragon 8 Elite (SM8750), prepare the compiled NPU vocoder from standard Kokoro or import a verified pack.", style = MaterialTheme.typography.bodySmall)
            VoiceSpeechBackend.LITERT_KOKORO_NPU ->
                Text("This option requests the NPU with the standard Kokoro pack. Snapdragon 8 Elite phones also support a pack compiled for their vocoder.", style = MaterialTheme.typography.bodySmall)
            else -> Unit
        }
    } else if (dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) {
        if (value.backend == VoiceSpeechBackend.AUTO) {
            Text("Auto uses saved measurements from this phone. Compare engines to time CPU, GPU and NPU before the next reply.", style = MaterialTheme.typography.bodySmall)
        } else if (value.backend != VoiceSpeechBackend.CPU) {
            Text("This accelerator is experimental. Supported graph sections can run alongside CPU fallback. Audio must pass the CPU comparison before playback; failed qualification uses CPU for the unplayed phrase.", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = recheckBackend, enabled = enabled && value.loaded) {
            Text(if (value.backend == VoiceSpeechBackend.AUTO) "Compare engines on next reply" else "Recheck engine on next reply")
        }
    }
    Text(value.status, Modifier.testTag("voice_backend_status"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
