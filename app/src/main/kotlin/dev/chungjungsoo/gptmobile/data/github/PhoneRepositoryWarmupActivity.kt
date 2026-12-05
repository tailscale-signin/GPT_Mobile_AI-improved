package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLease
import dev.chungjungsoo.gptmobile.data.voice.VoiceNativeEngineGate
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackWork

/** Voice's native workers do not use the coroutine inference scheduler. */
internal object PhoneRepositoryWarmupActivity {
    fun foregroundBusy(hasForegroundReads: Boolean): Boolean =
        hasForegroundReads ||
            !DiagnosticExportGate.preparationAllowed ||
            InferenceAdmission.hasLocalRuntimeWork ||
            InferenceAdmission.isExclusiveBusy ||
            VoiceMicrophoneLease.isHeld() ||
            VoiceNativeEngineGate.hasActiveWork ||
            VoicePlaybackWork.hasActiveWork()
}
