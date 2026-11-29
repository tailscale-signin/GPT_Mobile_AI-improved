package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import java.util.Locale

/** Existing preferences never acquire a new preset merely because the application was updated. */
internal enum class VoiceSetupSelection {
    REQUIRED,
    EXISTING,
    ENGLISH,
    MULTILINGUAL;

    val preset: VoiceSetupPreset?
        get() = when (this) {
            ENGLISH -> VoiceSetupPreset.ENGLISH
            MULTILINGUAL -> VoiceSetupPreset.MULTILINGUAL
            else -> null
        }

    companion object {
        fun restore(saved: Map<String, *>, hasSavedBackend: Boolean): VoiceSetupSelection =
            entries.firstOrNull { it.name == saved["voice_setup_selection"] }
                ?: if (saved.isNotEmpty() || hasSavedBackend) EXISTING else REQUIRED
    }
}

/** Each choice names available recognition and speech packs; new multilingual choices include word alignment. */
internal enum class VoiceSetupPreset(
    val title: String,
    val recognition: VoiceRecognitionConfiguration,
    val speechBackend: VoiceSpeechBackend,
    val engine: MediaPipeSpeechEngine,
    val voiceId: String
) {
    ENGLISH(
        "English only",
        VoiceRecognitionConfiguration(VoiceRecognitionModel.DEFAULT, VoiceRecognitionCompute.CPU, automaticCompute = true),
        VoiceSpeechBackend.POCKET_CPU,
        MediaPipeSpeechEngine.POCKET,
        "alba"
    ),
    MULTILINGUAL(
        "Multiple languages",
        VoiceRecognitionConfiguration(VoiceRecognitionModel.DEFAULT, VoiceRecognitionCompute.CPU, automaticCompute = true),
        VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU,
        MediaPipeSpeechEngine.POCKET_MULTILINGUAL,
        "azelma"
    );

    val language: String get() = "en-US"
    val selection: VoiceSetupSelection get() = VoiceSetupSelection.valueOf(name)

    fun plan(compute: VoiceRecognitionCompute = VoiceRecognitionCompute.CPU, forcedAlignment: Boolean = this == MULTILINGUAL): VoiceSetupPlan =
        VoiceSetupPlan(this, VoiceInstallPlan.models(recognition.copy(compute = compute), engine, forcedAlignment))

    val downloadBytes: Long
        get() = requireNotNull(VoiceRecognitionModelCatalog.pack(recognition.model, recognition.compute)).downloadBytes +
            MediaPipeSpeechCatalog.model(engine).downloadBytes + if (this == MULTILINGUAL) PocketForcedAlignmentModelStore.TOTAL_BYTES else 0

    fun outputLanguageTag(recognitionLanguage: String): String = outputProfile(recognitionLanguage).tag

    fun outputVoiceId(recognitionLanguage: String): String {
        val profile = outputProfile(recognitionLanguage)
        return voiceId.takeIf { it in profile.voices } ?: profile.voices.first()
    }

    private fun outputProfile(recognitionLanguage: String) = MediaPipeSpeechVoices.profiles(engine).let { profiles ->
        val spoken = Locale.forLanguageTag(recognitionLanguage.replace('_', '-')).language
        profiles.firstOrNull { Locale.forLanguageTag(it.tag).language == spoken }
            ?: profiles.first { it.tag == language }
    }

    fun preferences(current: VoicePreferences, operationId: String, forcedAlignment: Boolean = this == MULTILINGUAL): VoicePreferences {
        require(!forcedAlignment || this == MULTILINGUAL)
        val recognitionLanguage = current.language.takeIf { this == MULTILINGUAL && recognition.model.supportsLanguage(it) } ?: language
        return current.copy(
            language = recognitionLanguage,
            online = false,
            spokenReplies = true,
            translationMode = false,
            recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE,
            recognitionModel = recognition.model,
            recognitionCompute = recognition.compute,
            recognitionComputeAutomatic = recognition.automaticCompute,
            recognitionThreads = recognition.threads,
            synthesis = current.synthesis.selectLanguage(outputLanguageTag(recognitionLanguage)),
            setupSelection = selection,
            setupOperationId = operationId,
            setupForcedAlignment = forcedAlignment
        )
    }

    fun backendPreferences(current: VoiceBackendPreference, recognitionLanguage: String = language): VoiceBackendPreference = current.copy(
        backend = speechBackend,
        streamingVoices = current.streamingVoices + (engine.name to outputVoiceId(recognitionLanguage))
    )
}

internal fun voiceSetupOperationId(value: Any?, selection: VoiceSetupSelection): String? =
    (value as? String)?.takeIf {
        selection.preset != null && it.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    }
