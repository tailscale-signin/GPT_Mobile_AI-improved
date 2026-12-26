package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend

/** Never claim support for a native backend absent from this distribution. Stored choices,
 * model downloads and dictionaries survive an uninstall or switch back to bundled delivery. */
internal object VoiceRuntimeChoices {
    fun speech(bundled: Boolean) = VoiceSpeechBackend.entries.filter {
        bundled || it == VoiceSpeechBackend.CPU || it == VoiceSpeechBackend.GATEWAY_CUDA
    }

    fun recognition(bundled: Boolean) = VoiceRecognitionModel.entries.filter {
        bundled || it.engine == VoiceRecognitionEngine.MOONSHINE
    }

    /** Only applied automatically on a fresh installation. Changing an existing setup is explicit. */
    fun select(current: VoicePreferences, plugin: Boolean): VoicePreferences {
        val language = if (plugin && !VoiceRecognitionModel.MOONSHINE_TINY.supportsLanguage(current.language)) "en-US" else current.language
        return current.copy(
            setupSelection = VoiceSetupSelection.EXISTING,
            setupInstallPlan = null,
            setupOperationId = null,
            setupForcedAlignment = false,
            language = language,
            recognitionModel = current.recognitionModel.takeIf { it.engine == VoiceRecognitionEngine.MOONSHINE } ?: VoiceRecognitionModel.MOONSHINE_TINY,
            recognitionCompute = VoiceRecognitionCompute.CPU,
            recognitionComputeAutomatic = true,
            recognitionBackend = if (plugin) VoiceRecognitionBackend.LOCAL_MOONSHINE else VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
            spokenReplies = plugin,
            translationMode = false,
            synthesis = if (plugin) current.synthesis.selectLanguage(language) else current.synthesis,
            replyLanguage = if (plugin) language else current.replyLanguage,
            replyLanguageExplicit = plugin
        )
    }
}
