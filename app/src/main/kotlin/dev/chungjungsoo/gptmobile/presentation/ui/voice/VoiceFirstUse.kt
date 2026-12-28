package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState

/** No model readiness, microphone permission or active profile is inferred from tutorial progress. */
internal class VoiceFirstUse(
    val name: String,
    val language: String,
    val ready: Boolean,
    val applying: Boolean,
    val setupError: String?,
    val installation: VoiceInstallState,
    val progress: VoiceSetupProgress?,
    val downloadBytes: Long?,
    val offerPacks: Boolean,
    val previewState: VoiceSetupPreviewState,
    val play: (() -> Unit)?,
    val stop: () -> Unit,
    val download: () -> Unit,
    val retry: () -> Unit,
    val pause: () -> Unit,
    val type: () -> Unit
) {
    val stage: VoiceFirstUseStage
        get() = when {
            applying -> VoiceFirstUseStage.SAVING
            ready -> VoiceFirstUseStage.READY
            !offerPacks -> VoiceFirstUseStage.OPTIONS
            progress == null -> if (downloadBytes == null) VoiceFirstUseStage.CHECKING else VoiceFirstUseStage.INSTALL
            setupError != null -> VoiceFirstUseStage.RETRY
            progress.ready -> VoiceFirstUseStage.PREPARING
            installation.phase == "CANCELLED" || installation.failure != null -> VoiceFirstUseStage.RETRY
            progress.active != null || installation.pending -> VoiceFirstUseStage.DOWNLOADING
            progress.checking && progress.error == null -> VoiceFirstUseStage.CHECKING
            else -> VoiceFirstUseStage.RETRY
        }
}

internal enum class VoiceFirstUseStage {
    INSTALL,
    SAVING,
    CHECKING,
    DOWNLOADING,
    PREPARING,
    RETRY,
    OPTIONS,
    READY
}
