package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLease
import dev.chungjungsoo.gptmobile.data.voice.VoiceNativeEngineGate
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackWork
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** Voice's native workers do not use the coroutine inference scheduler. */
internal object PhoneRepositoryWarmupActivity {
    fun foregroundBusy(hasForegroundReads: Boolean): Boolean =
        hasForegroundReads ||
            dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.active.value > 0 ||
            !DiagnosticExportGate.preparationAllowed ||
            InferenceAdmission.hasLocalRuntimeWork ||
            InferenceAdmission.isExclusiveBusy ||
            VoiceMicrophoneLease.isHeld() ||
            VoiceNativeEngineGate.hasActiveWork ||
            VoicePlaybackWork.hasActiveWork()

    fun deferred(hasForegroundReads: Boolean): PhoneRepositoryWarmupQueue.Next? = when {
        DiagnosticExportGate.isActive -> PhoneRepositoryWarmupQueue.Next.DEFERRED_EXPORT
        !DiagnosticExportGate.preparationAllowed -> PhoneRepositoryWarmupQueue.Next.DEFERRED_CAPACITY
        foregroundBusy(hasForegroundReads) -> PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND
        else -> null
    }

    /** Sleep without a polling loop; releases wake the worker, and a deadline bounds ownership. */
    suspend fun awaitAvailable(waitMillis: Long = 30_000, available: () -> Boolean): Boolean =
        withTimeoutOrNull(waitMillis.coerceIn(1, 30_000)) {
            merge(InferenceAdmission.availability, dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changes, dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.active)
                .first { available() }
            true
        } ?: false
}
