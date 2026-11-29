package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel

/** The displayed choice and restart journal share exactly one selected recognition pack. */
internal data class VoiceSetupPlan(val preset: VoiceSetupPreset, val install: VoiceInstallPlan) {
    init {
        require(install.streamingEngine == preset.engine && install.nativeVariant == null)
        require(!install.forcedAlignment || preset == VoiceSetupPreset.MULTILINGUAL)
        require(
            install.recognitionModel == VoiceRecognitionModel.DEFAULT ||
                preset == VoiceSetupPreset.ENGLISH &&
                install.recognitionModel == VoiceRecognitionModel.MOONSHINE_TINY
        )
        require(install.recognitionCompute in setOf(VoiceRecognitionCompute.CPU, VoiceRecognitionCompute.NPU))
    }

    val recognition: VoiceRecognitionConfiguration
        get() = VoiceRecognitionConfiguration(install.recognitionModel, install.recognitionCompute, automaticCompute = true)
    val forcedAlignment: Boolean get() = install.forcedAlignment
    val downloadBytes: Long get() = install.downloadBytes

    fun withForcedAlignment(enabled: Boolean): VoiceSetupPlan = copy(install = install.copy(forcedAlignment = enabled))

    fun matchesRecognition(configuration: VoiceRecognitionConfiguration): Boolean =
        configuration.model == recognition.model && configuration.compute == recognition.compute && configuration.threads == recognition.threads

    fun preferences(current: VoicePreferences, operationId: String): VoicePreferences =
        preset.preferences(current, operationId, forcedAlignment).copy(
            recognitionModel = recognition.model,
            recognitionCompute = recognition.compute,
            recognitionComputeAutomatic = true,
            setupInstallPlan = install.identity
        )

    companion object {
        fun restore(preferences: VoicePreferences): VoiceSetupPlan? {
            val preset = preferences.setupSelection.preset ?: return null
            val identity = preferences.setupInstallPlan
            val install = if (identity != null) {
                VoiceInstallPlan.restore(identity) ?: return null
            } else {
                // Older setup journals selected CPU only. Preserve their model, including
                // the historical English Tiny preset, rather than applying new defaults.
                if (preferences.recognitionCompute != VoiceRecognitionCompute.CPU || preferences.recognitionThreads != 0) return null
                VoiceInstallPlan.models(preferences.recognitionConfiguration, preset.engine, preferences.setupForcedAlignment)
            }
            if (install.forcedAlignment != preferences.setupForcedAlignment) return null
            return runCatching { VoiceSetupPlan(preset, install) }.getOrNull()
        }
    }
}

/** Invalid supplied identities stay invalid; they cannot silently become a reconstructed CPU plan. */
internal fun voiceSetupPlanIdentity(value: Any?): String? =
    if (value == null) null else (value as? String)?.takeIf { it.length <= 512 } ?: ""
