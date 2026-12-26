package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelPack
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.RecognitionModelRegistry
import dev.chungjungsoo.gptmobile.data.voice.RecognitionModelStore
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionDefaults
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.localStore
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val STANDARD_SPEECH_RATE = 1f

internal data class VoicePreferences(
    val language: String = SpeechLanguages.recognitionDefault(),
    val online: Boolean = false,
    val captions: Boolean = true,
    val quickReplies: Boolean = true,
    val translationTextSize: Int = 36,
    val bilingualTranslation: Boolean = true,
    val review: Boolean = false,
    val automatic: Boolean = true,
    val rate: Float = STANDARD_SPEECH_RATE,
    val voice: String = "",
    val recognitionBackend: VoiceRecognitionBackend = SpeechLanguages.recognitionBackend(language),
    val recognitionModel: VoiceRecognitionModel = VoiceRecognitionModel.DEFAULT,
    val recognitionCompute: VoiceRecognitionCompute = VoiceRecognitionCompute.CPU,
    val recognitionComputeAutomatic: Boolean = true,
    val recognitionThreads: Int = 0,
    val kokoroVoice: KokoroVoice? = null,
    val spokenReplies: Boolean = true,
    val kokoroThreads: Int = VoiceCpuSchedulingPolicy.AUTO,
    val buttonSounds: Boolean = true,
    val pause: VoicePauseDuration = VoicePauseDuration.NATURAL,
    val performance: VoicePerformanceMode = VoicePerformanceMode.AUTO,
    val speakWhileGenerating: Boolean = true,
    val kokoroBucket: MediaPipeKokoroBucket = MediaPipeKokoroBucket.AUTO,
    val incrementalSpeech: Boolean = true,
    val nativeModelVariant: KokoroModelVariant = KokoroModelVariant.INT8,
    val tuning: VoiceTuningPreferences = VoiceTuningPreferences(),
    val synthesis: VoiceSynthesisPreferences = VoiceSynthesisPreferences().selectLanguage(language),
    val translationMode: Boolean = false,
    val translationPair: VoiceTranslationPair = VoiceTranslationPair(),
    val translationSetupNotice: String? = null,
    val setupSelection: VoiceSetupSelection = VoiceSetupSelection.REQUIRED,
    val setupOperationId: String? = null,
    val setupForcedAlignment: Boolean = false,
    val setupInstallPlan: String? = null,
    val replyLanguage: String = VoiceLanguageIdentity.reply(synthesis.language) ?: "en-US",
    val replyOutput: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(replyLanguage),
    val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    val replyLanguageExplicit: Boolean = false,
    val introduction: VoiceIntroductionProgress = VoiceIntroductionProgress()
) {
    val recognitionConfiguration: VoiceRecognitionConfiguration
        get() = VoiceRecognitionConfiguration(recognitionModel, recognitionCompute, recognitionThreads.coerceIn(0, 8), recognitionComputeAutomatic).supported()
}

internal data class VoiceModelStores(
    val moonshine: LocalVoiceModelStore,
    val kokoro: LocalVoiceModelStore,
    val defaultStreaming: LocalVoiceModelStore,
    val kokoroVariant: KokoroModelVariant,
    val recognition: RecognitionModelRegistry
)

/** No preference open/read/write may block composition or microphone startup. */
@HiltViewModel
internal class VoicePreferencesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: VoicePreferenceStore,
    backendPreferences: VoiceBackendPreferenceStore
) : ViewModel() {
    private val _modelStores = MutableStateFlow<VoiceModelStores?>(null)
    val modelStores = _modelStores.asStateFlow()
    private val recognitionInstalls = mutableMapOf<String, Job>()
    private val kokoroInstalls = mutableMapOf<KokoroModelVariant, Job>()
    private var kokoroStores: Map<KokoroModelVariant, LocalVoiceModelStore> = emptyMap()
    val preferences = store.preferences
    val saveError = store.saveError
    private val setup = VoiceSetupCoordinator(store, backendPreferences) { plan ->
        VoicePluginInstall.startPlan(context, plan.install)
    }
    val setupApplying = setup.applying
    val setupError = setup.error
    val setupTarget = setup.target
    val setupForcedAlignmentTarget = setup.forcedAlignmentTarget
    val setupTargetPlan = setup.targetPlan
    private val mutableSetupPlans = MutableStateFlow<Map<VoiceSetupPreset, VoiceSetupPlan>?>(null)
    val setupPlans = mutableSetupPlans.asStateFlow()

    init {
        viewModelScope.launch {
            val compute = defaultRecognitionCompute(VoiceRecognitionModel.DEFAULT)
            mutableSetupPlans.value = VoiceSetupPreset.entries.associateWith { it.plan(compute) }
        }
        viewModelScope.launch {
            // Resolve the saved variant before exposing a runtime. No temporary INT8
            // owner is created merely because preference hydration is asynchronous.
            preferences.filterNotNull().first()
            if (dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) setup.resumePending()
            val saved = preferences.filterNotNull().first()
            val selected = saved.nativeModelVariant
            val stores = withContext(Dispatchers.IO) {
                val directory = File(context.noBackupFilesDir, "voice-models")
                val variants = KokoroModelVariant.entries.associateWith { KokoroModelPack.store(directory, variant = it) }
                kokoroStores = variants
                val tiny = LocalVoiceModelStore(directory)
                VoiceModelStores(tiny, variants.getValue(selected), MediaPipeSpeechCatalog.model(MediaPipeSpeechCatalog.DEFAULT_ENGINE).localStore(directory), selected, RecognitionModelRegistry(directory, tiny))
            }
            _modelStores.value = stores
            coroutineScope {
                launch { stores.moonshine.refresh(forceVerification = false) }
                if (saved.recognitionModel != VoiceRecognitionModel.MOONSHINE_TINY) {
                    launch { stores.recognition.store(saved.recognitionConfiguration).refresh(forceVerification = false) }
                }
                launch { stores.kokoro.refresh(forceVerification = false) }
            }
        }
    }

    suspend fun onVoiceLaunch() {
        val current = preferences.filterNotNull().first()
        if (current.setupSelection == VoiceSetupSelection.REQUIRED || current.setupOperationId != null) return
        val saved = store.refreshRecognitionDefault() ?: return
        modelStores.filterNotNull().first().recognition.store(saved.recognitionConfiguration).refresh(forceVerification = false)
    }

    suspend fun defaultRecognitionCompute(model: VoiceRecognitionModel): VoiceRecognitionCompute = VoiceRecognitionDefaults.compute(context, model)

    fun refreshRecognitionDefault() {
        viewModelScope.launch { store.refreshRecognitionDefault() }
    }

    fun selectSetupPreset(preset: VoiceSetupPreset, forcedAlignment: Boolean = true) {
        val plan = setupPlans.value?.get(preset)?.withForcedAlignment(forcedAlignment) ?: return
        selectSetupPlan(plan)
    }

    fun selectSetupPlan(plan: VoiceSetupPlan) {
        if (setupApplying.value) return
        viewModelScope.launch { setup.select(plan) }
    }

    fun abandonSetup(complete: (Boolean) -> Unit = {}) {
        if (setupApplying.value) {
            complete(false)
            return
        }
        viewModelScope.launch { complete(setup.abandon()) }
    }

    fun save(value: VoicePreferences) {
        val before = preferences.value?.recognitionConfiguration
        store.save(value)
        if (before != value.recognitionConfiguration) {
            _modelStores.value?.recognition?.store(value.recognitionConfiguration)?.let { selected ->
                viewModelScope.launch { selected.refresh(forceVerification = false) }
            }
        }
    }

    /** Use the existing confirmed writer; navigation must not outrun tutorial persistence. */
    fun showIntroductionPage(page: VoiceIntroductionPage) {
        if (setupApplying.value) return
        viewModelScope.launch {
            val current = preferences.value ?: return@launch
            store.saveConfirmed(current.copy(introduction = current.introduction.show(page)), current)
        }
    }

    fun finishIntroduction(complete: (Boolean) -> Unit = {}) {
        if (setupApplying.value) {
            complete(false)
            return
        }
        viewModelScope.launch {
            val current = preferences.value ?: return@launch complete(false)
            complete(store.saveConfirmed(current.copy(introduction = current.introduction.finish()), current))
        }
    }

    private fun selectedRecognition(configuration: VoiceRecognitionConfiguration): RecognitionModelStore? =
        _modelStores.value?.recognition?.store(configuration)

    fun installLocalModel() = installRecognitionModel(preferences.value?.recognitionConfiguration ?: VoiceRecognitionConfiguration())

    fun installRecognitionModel(configuration: VoiceRecognitionConfiguration) {
        val selected = selectedRecognition(configuration) ?: return
        if (recognitionInstalls[selected.pack.id]?.isActive == true) return
        recognitionInstalls[selected.pack.id] = viewModelScope.launch { selected.install() }
    }

    fun cancelLocalModelInstall() = cancelRecognitionModelInstall(preferences.value?.recognitionConfiguration ?: VoiceRecognitionConfiguration())

    fun cancelRecognitionModelInstall(configuration: VoiceRecognitionConfiguration) {
        val selected = selectedRecognition(configuration) ?: return
        if (selected.model == VoiceRecognitionModel.MOONSHINE_TINY) VoicePluginInstall.cancel(context)
        selected.cancelInstall()
        recognitionInstalls[selected.pack.id]?.cancel()
    }

    fun removeLocalModel() = removeRecognitionModel(preferences.value?.recognitionConfiguration ?: VoiceRecognitionConfiguration())

    fun removeRecognitionModel(configuration: VoiceRecognitionConfiguration) {
        val selected = selectedRecognition(configuration) ?: return
        if (selected.model == VoiceRecognitionModel.MOONSHINE_TINY) VoicePluginInstall.cancel(context)
        viewModelScope.launch { selected.remove() }
    }

    fun installKokoroModel() {
        val selected = _modelStores.value ?: return
        if (kokoroInstalls[selected.kokoroVariant]?.isActive == true) return
        kokoroInstalls[selected.kokoroVariant] = viewModelScope.launch { selected.kokoro.install() }
    }

    fun cancelKokoroInstall() {
        VoicePluginInstall.cancel(context)
        val selected = _modelStores.value ?: return
        selected.kokoro.cancelInstall()
        kokoroInstalls[selected.kokoroVariant]?.cancel()
    }

    fun removeKokoroModel() {
        VoicePluginInstall.cancel(context)
        val selected = _modelStores.value?.kokoro ?: return
        viewModelScope.launch { selected.remove() }
    }

    /** The visible runtime must retire before the caller publishes another model store. */
    fun selectKokoroVariant(variant: KokoroModelVariant) {
        val previous = _modelStores.value ?: return
        val selected = kokoroStores.getValue(variant)
        _modelStores.value = previous.copy(kokoro = selected, kokoroVariant = variant)
        viewModelScope.launch { selected.refresh(forceVerification = false) }
    }

    // ViewModel-owned install coroutines cancel with viewModelScope. The shared
    // model store may instead belong to the durable installer; leaving this screen
    // must not cancel that worker's download.
}
