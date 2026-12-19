package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The displayed plan owns automatic placement; unresolved capability never seeds a CPU choice. */
internal fun voiceAutomaticRecognitionCompute(model: VoiceRecognitionModel, plan: VoiceSetupPlan?): VoiceRecognitionCompute? =
    plan?.let { if (model == it.recognition.model) it.recognition.compute else VoiceRecognitionCompute.CPU }

/** Configuration probes cannot apply after their capture, navigation or selection owner changes. */
internal suspend fun completeVoiceRecognitionSelection(
    resolve: suspend () -> VoiceRecognitionCompute,
    current: () -> Boolean,
    apply: (VoiceRecognitionCompute) -> Unit
) {
    if (!current()) return
    val selected = resolve()
    currentCoroutineContext().ensureActive()
    if (current()) apply(selected)
}
