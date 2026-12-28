package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.voice.GatewayVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.HttpsVoiceAssetSource
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.PocketCaptionModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentMemoryPolicy
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.PortugueseVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.QualcommVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.SpeechVoiceEvidence
import dev.chungjungsoo.gptmobile.data.voice.UnavailableVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.isSm8750SpeechDevice
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class VoiceBackendSettings(
    val backend: VoiceSpeechBackend = VoiceSpeechBackend.DEFAULT,
    val gatewayUid: String = "",
    val gateways: List<ProviderConnection> = emptyList(),
    val status: String = "Loading speech settings…",
    val factory: VoicePhraseEngineFactory = UnavailableVoicePhraseEngineFactory("Loading speech settings…"),
    val loaded: Boolean = false,
    val streamingModels: Map<MediaPipeSpeechEngine, LocalVoiceModelState> = emptyMap(),
    val preparingNpuBase: Boolean = false,
    val npuBaseError: String? = null,
    val streamingVoiceId: String? = null,
    val compiledPocketModel: LocalVoiceModelState? = null,
    val pocketCaptionModel: LocalVoiceModelState? = null,
    val pocketForcedAlignmentModel: LocalVoiceModelState? = null,
    val removingPocketForcedAlignment: Boolean = false,
    val removingCompiledPocket: Boolean = false,
    val pocketPortugalModel: LocalVoiceModelState? = null,
    val portugueseModel: LocalVoiceModelState? = null,
    val portugueseModels: Map<String, LocalVoiceModelState> = emptyMap(),
    val removingPortugueseModel: Boolean = false
)

/** The transcript can offer replay when a saved voice's pack remains installed. */
internal fun portugueseReplayPackAvailable(models: Map<String, LocalVoiceModelState>, legacy: LocalVoiceModelState?): Boolean =
    if (models.isEmpty()) {
        legacy?.status == LocalVoiceModelStatus.READY
    } else {
        PortugueseSpeechCatalog.VOICES.any { models[it]?.status == LocalVoiceModelStatus.READY }
    }

/** A legacy installed pack cannot make a different graph's voice appear ready. */
internal fun VoiceBackendSettings.portugueseModelForVoice(voiceId: String): LocalVoiceModelState? =
    portugueseModels[voiceId] ?: portugueseModel.takeIf {
        portugueseModels.isEmpty() &&
            voiceId in PortugueseSpeechCatalog.VOICES &&
            PortugueseSpeechCatalog.model(voiceId) == PortugueseSpeechCatalog.Model.LEGACY
    }

internal fun portugueseSettingsVoiceId(translationMode: Boolean, pair: VoiceTranslationPair, ordinaryVoiceId: String): String {
    val selected = if (!translationMode) {
        ordinaryVoiceId
    } else if (pair.baseLanguage == "pt-PT") {
        pair.baseVoiceId
    } else if (pair.translationLanguage == "pt-PT") {
        pair.translationVoiceId
    } else {
        ordinaryVoiceId
    }
    return selected.takeIf { it in PortugueseSpeechCatalog.VOICES } ?: ordinaryVoiceId
}

internal fun VoiceSpeechBackend.streamingEngine(): MediaPipeSpeechEngine? = when (this) {
    VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_NPU -> MediaPipeSpeechEngine.KOKORO
    VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED -> MediaPipeSpeechEngine.KOKORO_GPU
    VoiceSpeechBackend.LITERT_KOKORO_SM8750 -> MediaPipeSpeechEngine.KOKORO_SM8750
    VoiceSpeechBackend.PHONON_CPU -> MediaPipeSpeechEngine.PHONON
    VoiceSpeechBackend.POCKET_CPU -> MediaPipeSpeechEngine.POCKET
    VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU -> MediaPipeSpeechEngine.POCKET_MULTILINGUAL
    else -> null
}

internal val VoiceSpeechBackend.usesKokoroVoices: Boolean get() = !isStreamingLocal || streamingEngine()?.isKokoro == true

internal fun VoiceBackendSettings.synthesisProfile(synthesis: VoiceSynthesisPreferences): SpeechLanguage =
    if (backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
        PortugueseSpeechCatalog.profile
    } else if (backend.isCompiledPocket) {
        SpeechLanguage("en-US", "Hello. This is your selected voice. I am ready when you are.", PocketCompiledSpeechCatalog.VOICES)
    } else {
        backend.streamingEngine()?.takeUnless { it.isKokoro }?.let { engine ->
            MediaPipeSpeechVoices.profile(engine, MediaPipeSpeechVoices.selected(engine, streamingVoiceId))
        } ?: synthesis.profile
    }

internal fun VoiceBackendSettings.replyLanguageProfiles(synthesis: VoiceSynthesisPreferences): List<SpeechLanguage> {
    val available = if (backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
        VoiceReplyLanguages.translationProfiles
    } else if (backend.isCompiledPocket) {
        listOf(synthesisProfile(synthesis))
    } else {
        backend.streamingEngine()?.takeUnless { it.isKokoro }?.let(MediaPipeSpeechVoices::profiles) ?: SpeechLanguages.synthesis
    }
    return (available + PortugueseSpeechCatalog.profile).distinctBy { it.tag }
}

internal fun VoiceBackendSettings.selectReplyLanguage(
    tag: String,
    synthesis: VoiceSynthesisPreferences,
    selectStreamingVoice: (String) -> Unit,
    selectSynthesis: (VoiceSynthesisPreferences) -> Unit
) = selectReplyLanguage(tag, synthesis, selectStreamingVoice, selectSynthesis, {})

/** Select a physical voice only when one exists; requested text language is owned separately. */
internal fun VoiceBackendSettings.selectReplyLanguage(
    tag: String,
    synthesis: VoiceSynthesisPreferences,
    selectStreamingVoice: (String) -> Unit,
    selectSynthesis: (VoiceSynthesisPreferences) -> Unit,
    selectBackend: (VoiceSpeechBackend) -> Unit
) {
    val requested = VoiceReplyLanguages.canonicalLanguage(tag) ?: return
    if (requested == "pt-PT" && backend != VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU) {
        selectBackend(VoiceSpeechBackend.PORTUGUESE_CPU)
        return
    }
    if (backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
        val profile = VoiceReplyLanguages.profile(requested) ?: return
        if (profile.voices.isEmpty()) return
        selectBackend(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU)
        selectStreamingVoice(profile.voices.first())
        return
    }
    val profile = replyLanguageProfiles(synthesis).firstOrNull { VoiceReplyLanguages.canonicalLanguage(it.tag) == requested } ?: return
    if (profile.voices.isEmpty()) return
    if (backend.isCompiledPocket) return
    val streaming = backend.streamingEngine()?.takeUnless { it.isKokoro }
    if (streaming != null) {
        if (streamingVoiceId !in profile.voices) selectStreamingVoice(profile.voices.first())
    } else {
        selectSynthesis(synthesis.selectLanguage(profile.tag))
    }
}

internal fun VoiceBackendSettings.translationModelReady(language: String, voiceId: String? = null): Boolean =
    if (voiceId == PocketPortugal.VOICE) {
        pocketPortugalModel?.status == LocalVoiceModelStatus.READY
    } else if (VoiceReplyLanguages.canonicalLanguage(language) == "pt-PT") {
        portugueseModelForVoice(voiceId ?: PortugueseSpeechCatalog.DEFAULT_VOICE)?.status == LocalVoiceModelStatus.READY
    } else {
        streamingModels[MediaPipeSpeechEngine.POCKET_MULTILINGUAL]?.status == LocalVoiceModelStatus.READY
    }

internal fun VoiceSynthesisPreferences.nativeVoice(previous: KokoroVoice?): KokoroVoice =
    KokoroVoice.fromStreamingId(voiceId) ?: previous ?: KokoroVoice.HEART

internal fun VoiceSpeechBackend.forSynthesis(synthesis: VoiceSynthesisPreferences): VoiceSpeechBackend {
    if (synthesis.profile.tag.startsWith("en-") || isStreamingLocal) return this
    return when (this) {
        VoiceSpeechBackend.QNN_GPU -> VoiceSpeechBackend.LITERT_KOKORO_GPU
        VoiceSpeechBackend.QNN_HTP -> VoiceSpeechBackend.LITERT_KOKORO_NPU
        else -> VoiceSpeechBackend.LITERT_KOKORO_CPU
    }
}

/** Main-thread orchestration; only credential and preference I/O leaves the owning dispatcher. */
@HiltViewModel
internal class VoiceBackendViewModel internal constructor(
    private val context: Context,
    private val settings: SettingRepository,
    private val preferences: VoiceBackendPreferenceStore,
    private val io: CoroutineDispatcher,
    private val createCompiledPocketStore: (Context) -> PocketCompiledSpeechModelStore = ::PocketCompiledSpeechModelStore,
    private val createPocketCaptionStore: (Context) -> PocketCaptionModelStore = ::PocketCaptionModelStore,
    private val createPocketForcedAlignmentStore: (Context) -> PocketForcedAlignmentModelStore = ::PocketForcedAlignmentModelStore,
    private val createPortugueseStore: (Context) -> PortugueseSpeechModelStore = ::PortugueseSpeechModelStore,
    private val createStreamingStore: (Context, CoroutineScope) -> MediaPipeSpeechModelStore = ::MediaPipeSpeechModelStore
) : ViewModel() {
    @Inject constructor(
        @ApplicationContext context: Context,
        settings: SettingRepository,
        preferences: VoiceBackendPreferenceStore
    ) : this(context, settings, preferences, Dispatchers.IO)

    private val mutable = MutableStateFlow(VoiceBackendSettings())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var update: Job? = null
    private var catalog: Job? = null
    private var saved: VoiceBackendPreferenceState? = null
    private var catalogLoaded = false
    private var catalogError: String? = null
    private var backendStatus = "Loading speech settings…"
    private data class Configuration(val preference: VoiceBackendPreference, val connection: ProviderConnection?, val voice: KokoroVoice, val rate: Float, val bucket: MediaPipeKokoroBucket, val incremental: Boolean, val nativeModelVariant: KokoroModelVariant, val synthesis: VoiceSynthesisPreferences, val portugueseProfile: VoicePortugueseProfile)
    private var configuration: Configuration? = null
    private var voice = KokoroVoice.HEART
    private var synthesis = VoiceSynthesisPreferences()
    private var portugueseProfile = VoicePortugueseProfile()
    private var speechRate = STANDARD_SPEECH_RATE
    private var kokoroBucket = MediaPipeKokoroBucket.AUTO
    private var incrementalSpeech = true
    private var nativeModelVariant = KokoroModelVariant.INT8
    private val streamingStoreLock = Mutex()
    private var streamingStore: MediaPipeSpeechModelStore? = null
    private var compiledPocketStore: PocketCompiledSpeechModelStore? = null
    private var pocketCaptionStore: PocketCaptionModelStore? = null
    private var pocketCaptionInstall: Job? = null
    private var pocketForcedAlignmentStore: PocketForcedAlignmentModelStore? = null
    private var pocketForcedAlignmentInstall: Job? = null
    private var pocketForcedAlignmentRemoval: Job? = null
    private val forcedAlignmentMemory = PocketForcedAlignmentMemoryPolicy(context)
    private var compiledPocketInstall: Job? = null
    private var compiledPocketRemoval: Job? = null
    private var portugueseStore: PortugueseSpeechModelStore? = null
    private var portugueseInstall: Job? = null
    private var portugueseRemoval: Job? = null
    private var portugalInstall: Job? = null
    private val streamingInstalls = mutableMapOf<MediaPipeSpeechEngine, Job>()
    private var npuBaseSource: HttpsVoiceAssetSource? = null
    private val refreshedStreamingModels = ConcurrentHashMap.newKeySet<MediaPipeSpeechEngine>()

    init {
        viewModelScope.launch {
            preferences.state.filterNotNull().collect { value ->
                saved = value
                reconcile()
            }
        }
        observeConnections()
    }

    private fun observeConnections() {
        catalog?.cancel()
        catalog = viewModelScope.launch {
            try {
                settings.observeProviderConnections().collect { connections ->
                    catalogLoaded = true
                    catalogError = null
                    val eligible = connections.filter { it.compatibleType in setOf(ClientType.LLAMA, ClientType.OLLAMA) }
                    mutable.value = mutable.value.copy(gateways = eligible)
                    reconcile()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                catalogLoaded = true
                catalogError = "Gateway connections could not be loaded. Select a backend to retry."
                mutable.value = mutable.value.copy(gateways = emptyList())
                reconcile()
            }
        }
    }

    fun refreshRuntime() = reconcile(force = true)

    fun selectBackend(backend: VoiceSpeechBackend) {
        // A region change can already be preparing an engine. The new explicit
        // backend supersedes that generation once preferences are hydrated.
        if (saved == null) return
        val value = (saved?.value ?: VoiceBackendPreference()).copy(backend = backend, gatewayUid = mutable.value.gatewayUid)
        preferences.save(value)
        saved = preferences.state.value
        if (catalogError != null) observeConnections()
        reconcile(force = true)
    }

    fun selectStreamingVoice(voiceId: String) {
        // A language selection may have just started preparing its backend. The
        // saved backend already owns this requested voice; no old engine is changed.
        if (!mutable.value.loaded && saved?.value?.backend != mutable.value.backend) return
        if (mutable.value.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
            if (voiceId !in PortugueseSpeechCatalog.VOICES) return
            val previous = saved?.value ?: return
            if (previous.portugueseVoiceId == voiceId) return
            preferences.save(previous.copy(portugueseVoiceId = voiceId))
            saved = preferences.state.value
            reconcile(force = true)
            return
        }
        if (mutable.value.backend.isCompiledPocket) {
            if (voiceId !in PocketCompiledSpeechCatalog.VOICES) return
            val previous = saved?.value ?: return
            if (previous.compiledPocketVoiceId == voiceId) return
            preferences.save(previous.copy(compiledPocketVoiceId = voiceId))
            saved = preferences.state.value
            reconcile(force = true)
            return
        }
        val engine = mutable.value.backend.streamingEngine()?.takeUnless { it.isKokoro } ?: return
        if (MediaPipeSpeechVoices.profile(engine, voiceId) == null) return
        val previous = saved?.value ?: return
        if (previous.streamingVoice(engine) == voiceId) return
        preferences.save(previous.copy(streamingVoices = previous.streamingVoices + (engine.name to voiceId)))
        saved = preferences.state.value
        reconcile(force = true)
    }

    /** Portuguese voice ownership is independent of the ordinary backend's transient streaming voice. */
    fun selectedPortugueseVoiceId(): String = saved?.value?.portugueseVoiceId ?: PortugueseSpeechCatalog.DEFAULT_VOICE

    fun configurePortuguese(profile: VoicePortugueseProfile) {
        val next = profile.normalized()
        if (portugueseProfile == next) return
        portugueseProfile = next
        reconcile()
    }

    fun configureSpeech(voice: KokoroVoice?, rate: Float, bucket: MediaPipeKokoroBucket = kokoroBucket, incremental: Boolean = incrementalSpeech, modelVariant: KokoroModelVariant = nativeModelVariant, synthesis: VoiceSynthesisPreferences? = null) {
        voice ?: return
        val selected = synthesis ?: if (this.voice != voice) {
            val legacy = VoiceSynthesisPreferences.restore(null, null, voice.streamingVoiceId)
            this.synthesis.selectLanguage(legacy.language).selectVoice(legacy.voiceId)
        } else {
            this.synthesis
        }
        val bounded = rate.takeIf(Float::isFinite)?.coerceIn(.5f, 2f) ?: STANDARD_SPEECH_RATE
        val nativeVoice = selected.nativeVoice(voice)
        if (this.voice == nativeVoice && speechRate == bounded && kokoroBucket == bucket && incrementalSpeech == incremental && nativeModelVariant == modelVariant && this.synthesis == selected) return
        this.synthesis = selected
        this.voice = nativeVoice
        speechRate = bounded
        kokoroBucket = bucket
        incrementalSpeech = incremental
        nativeModelVariant = modelVariant
        reconcile()
    }

    /** Audition a catalog voice with the current route; it never writes the selected voice or downloads a pack. */
    suspend fun previewSettings(voiceId: String, voicePreferences: VoicePreferences): VoiceBackendSettings {
        val current = mutable.value
        val original = saved ?: throw IOException("Wait for voice settings to finish loading.")
        check(current.loaded) { "Wait for your voice to finish preparing." }
        val epoch = generation
        val engine = current.backend.streamingEngine()
        val synthesis = if (current.backend.usesKokoroVoices) {
            require(voiceId in voicePreferences.synthesis.profile.voices) { "Choose a voice for the selected language." }
            voicePreferences.synthesis.selectVoice(voiceId)
        } else {
            voicePreferences.synthesis
        }
        val selection = when {
            current.backend == VoiceSpeechBackend.PORTUGUESE_CPU -> {
                require(voiceId in PortugueseSpeechCatalog.VOICES) { "Choose an available Portuguese voice." }
                original.value.copy(portugueseVoiceId = voiceId)
            }
            current.backend.isCompiledPocket -> {
                require(voiceId in dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog.VOICES) { "Choose an available English voice." }
                original.value.copy(compiledPocketVoiceId = voiceId)
            }
            engine != null && !engine.isKokoro -> {
                require(MediaPipeSpeechVoices.profile(engine, voiceId) != null) { "Choose a voice supported by this setup." }
                original.value.copy(streamingVoices = original.value.streamingVoices + (engine.name to voiceId))
            }
            else -> original.value
        }.copy(backend = current.backend, gatewayUid = current.gatewayUid)
        val preview = withContext(io) {
            prepare(
                selection, {}, false, synthesis.nativeVoice(voicePreferences.kokoroVoice), voicePreferences.rate,
                voicePreferences.kokoroBucket, voicePreferences.incrementalSpeech, voicePreferences.nativeModelVariant,
                synthesis.voiceId, voicePreferences.portugueseProfile
            )
        }
        currentCoroutineContext().ensureActive()
        check(epoch == generation && saved == original) { "Voice settings changed. Play the sample again." }
        return current.copy(factory = preview.factory, streamingVoiceId = voiceId.takeUnless { current.backend.usesKokoroVoices })
    }

    /** Prepare a turn-owned voice without changing the selected backend or active playback. */
    suspend fun translationFactory(targetLanguage: String, voiceId: String, portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(), outputRate: Float? = null): VoicePhraseEngineFactory {
        val engine = MediaPipeSpeechEngine.POCKET_MULTILINGUAL
        val target = VoiceTranslationPair.canonicalLanguage(targetLanguage)
        if (target == "pt-PT" && voiceId != PocketPortugal.VOICE) {
            require(voiceId in PortugueseSpeechCatalog.VOICES) { "Choose a Portuguese (Portugal) voice." }
            val models = portugueseModels()
            val profile = portugueseProfile.normalized()
            return withContext(io) {
                if (models.stateForVoice(voiceId).value.status != LocalVoiceModelStatus.DOWNLOADING) models.refreshVoice(voiceId, forceVerification = false)
                if (!models.isReady(voiceId)) throw IOException("Download the selected Portuguese (Portugal) voice pack in Language settings, then retry the saved text.")
                PortugueseVoicePhraseEngineFactory(models, voiceId, profile)
            }
        }
        require(target != null && MediaPipeSpeechVoices.profile(engine, voiceId)?.tag == target) {
            "Choose a Pocket Multilingual voice that matches the translation language."
        }
        val rate = outputRate?.takeIf { it.isFinite() && it in 0.5f..2f } ?: speechRate
        val bucket = kokoroBucket
        val incremental = incrementalSpeech
        val models = streamingModels()
        val captions = pocketForcedAlignmentModels()
        return withContext(io) {
            val regional = voiceId == PocketPortugal.VOICE
            val selected = if (regional) models.portugal else models.localStore(engine)
            if (selected.state.value.status != LocalVoiceModelStatus.DOWNLOADING) selected.refresh(forceVerification = false)
            if (!selected.isInstalled()) {
                val pack = if (regional) "Tugão (Portugal)" else "Pocket Multilingual"
                throw IOException("Install the $pack voice pack in Translation languages, then retry the saved text.")
            }
            val evidence = runCatching { SpeechVoiceEvidence(context, models.acceleratorEnvironment) }.getOrNull()
            MediaPipeVoicePhraseEngineFactory(
                models,
                engine,
                VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU,
                rate,
                voiceId,
                kokoroBucket = bucket,
                incrementalInput = incremental,
                portugueseProfile = portugueseProfile,
                forcedAlignmentModelStore = captions,
                forcedAlignmentAdmission = forcedAlignmentMemory::admit,
                onValidatedSynthesis = { id, configured -> evidence?.record(MediaPipeSpeechCatalog.model(engine), configured, id) }
            )
        }
    }

    /** Inspection never downloads or replaces the user's ordinary speech settings. */
    fun refreshTranslationModel() {
        val engine = MediaPipeSpeechEngine.POCKET_MULTILINGUAL
        viewModelScope.launch {
            portugueseModels()
            pocketForcedAlignmentModels()
            if (!refreshedStreamingModels.add(engine)) return@launch
            val models = streamingModels()
            models.refreshForPlayback(engine)
        }
    }

    private suspend fun portugueseModels(): PortugueseSpeechModelStore = withContext(Dispatchers.Main.immediate) {
        streamingStoreLock.withLock {
            portugueseStore ?: withContext(io) { createPortugueseStore(context) }.also { store ->
                portugueseStore = store
                viewModelScope.launch {
                    combine(store.state, store.enhancedState, preferences.state) { legacy, enhanced, preference ->
                        val models = PortugueseSpeechCatalog.VOICES.associateWith { voiceId ->
                            if (PortugueseSpeechCatalog.model(voiceId) == PortugueseSpeechCatalog.Model.LEGACY) legacy else enhanced
                        }
                        models to models[preference?.value?.portugueseVoiceId ?: PortugueseSpeechCatalog.DEFAULT_VOICE]
                    }.collect { (models, selected) ->
                        mutable.value = mutable.value.copy(portugueseModel = selected, portugueseModels = models)
                    }
                }
                viewModelScope.launch { store.refresh(forceVerification = false) }
            }
        }
    }

    fun refreshPortugueseModel() {
        viewModelScope.launch {
            val models = portugueseModels()
            if (models.state.value.status != LocalVoiceModelStatus.DOWNLOADING && models.enhancedState.value.status != LocalVoiceModelStatus.DOWNLOADING) models.refresh(forceVerification = false)
        }
    }

    fun installPortugueseModel() = installPortugueseVoiceModel(selectedPortugueseVoiceId())

    fun installPortugueseVoiceModel(voiceId: String) {
        if (voiceId !in PortugueseSpeechCatalog.VOICES) return
        if (portugueseInstall?.isCompleted == false || portugueseRemoval?.isCompleted == false) return
        portugueseInstall = viewModelScope.launch { portugueseModels().install(voiceId) }
    }

    fun cancelPortugueseModel() {
        portugueseInstall?.cancel()
        portugueseStore?.cancelInstall()
    }

    /** Playback must retire first; the store also keeps every acquired native lease. */
    fun removePortugueseModel() = removePortugueseVoiceModel(selectedPortugueseVoiceId())

    fun removePortugueseVoiceModel(voiceId: String) {
        if (voiceId !in PortugueseSpeechCatalog.VOICES) return
        if (portugueseRemoval?.isCompleted == false) return
        val installing = portugueseInstall
        cancelPortugueseModel()
        mutable.value = mutable.value.copy(removingPortugueseModel = true)
        portugueseRemoval = viewModelScope.launch {
            try {
                installing?.join()
                portugueseModels().remove(voiceId)
            } finally {
                mutable.value = mutable.value.copy(removingPortugueseModel = false)
            }
        }
    }

    fun installTranslationModel() {
        val engine = MediaPipeSpeechEngine.POCKET_MULTILINGUAL
        if (streamingInstalls[engine]?.isCompleted == false) return
        streamingInstalls[engine] = viewModelScope.launch { streamingModels().installPack(engine) }
    }

    fun installPocketPortugal() {
        if (portugalInstall?.isActive == true) return
        portugalInstall = viewModelScope.launch { streamingModels().portugal.install() }
    }

    fun cancelPocketPortugal() {
        portugalInstall?.cancel()
        streamingStore?.portugal?.cancelInstall()
    }

    fun cancelTranslationModel() {
        val engine = MediaPipeSpeechEngine.POCKET_MULTILINGUAL
        streamingInstalls[engine]?.cancel()
        streamingStore?.cancelInstall(engine)
    }

    fun recheckBackend() {
        val state = mutable.value
        if (state.loaded && state.backend != VoiceSpeechBackend.GATEWAY_CUDA && !state.backend.isStreamingLocal) {
            rebuild(VoiceBackendPreference(state.backend, state.gatewayUid), retest = true)
        }
    }

    private suspend fun streamingModels(): MediaPipeSpeechModelStore = streamingStoreLock.withLock {
        streamingStore ?: withContext(io) {
            createStreamingStore(context, viewModelScope)
        }.also { store ->
            streamingStore = store
            viewModelScope.launch { store.portugal.state.collect { mutable.value = mutable.value.copy(pocketPortugalModel = it) } }
            viewModelScope.launch {
                store.state.collect { models -> mutable.value = mutable.value.copy(streamingModels = models) }
            }
        }
    }

    private suspend fun compiledPocketModels(): PocketCompiledSpeechModelStore = streamingStoreLock.withLock {
        compiledPocketStore ?: withContext(io) { createCompiledPocketStore(context) }.also { store ->
            compiledPocketStore = store
            viewModelScope.launch {
                store.state.collect { model -> mutable.value = mutable.value.copy(compiledPocketModel = model) }
            }
            viewModelScope.launch { store.refresh() }
        }
    }

    private suspend fun pocketCaptionModels(): PocketCaptionModelStore = streamingStoreLock.withLock {
        pocketCaptionStore ?: withContext(io) { createPocketCaptionStore(context) }.also { store ->
            pocketCaptionStore = store
            viewModelScope.launch {
                store.state.collect { model -> mutable.value = mutable.value.copy(pocketCaptionModel = model) }
            }
            viewModelScope.launch { store.refresh() }
        }
    }

    private suspend fun pocketForcedAlignmentModels(): PocketForcedAlignmentModelStore = streamingStoreLock.withLock {
        pocketForcedAlignmentStore ?: withContext(io) { createPocketForcedAlignmentStore(context) }.also { store ->
            pocketForcedAlignmentStore = store
            viewModelScope.launch {
                store.state.collect { model ->
                    val wasReady = mutable.value.pocketForcedAlignmentModel?.status == LocalVoiceModelStatus.READY
                    mutable.value = mutable.value.copy(pocketForcedAlignmentModel = model)
                    if ((mutable.value.backend == VoiceSpeechBackend.POCKET_CPU || mutable.value.backend.isCompiledPocket) &&
                        wasReady != (model.status == LocalVoiceModelStatus.READY)
                    ) {
                        // A new factory identity retires a CPU/compiled English engine opened before the
                        // shared pack was installed; existing warm keys stay immutable.
                        reconcile(force = true)
                    }
                }
            }
            viewModelScope.launch { store.refresh() }
        }
    }

    fun installPocketForcedAlignmentModel() {
        if (pocketForcedAlignmentInstall?.isCompleted == false || pocketForcedAlignmentRemoval?.isCompleted == false) return
        pocketForcedAlignmentInstall = viewModelScope.launch {
            val captions = pocketForcedAlignmentModels()
            currentCoroutineContext().ensureActive()
            captions.install()
        }
    }

    fun cancelPocketForcedAlignmentModel() {
        pocketForcedAlignmentInstall?.cancel()
        pocketForcedAlignmentStore?.cancelInstall()
    }

    /** Playback is retired by the caller; store leases also prevent removal during native use. */
    fun removePocketForcedAlignmentModel() {
        if (pocketForcedAlignmentRemoval?.isCompleted == false) return
        val installing = pocketForcedAlignmentInstall
        val installation = VoicePluginInstall.state.value
        if (installation.pending && VoiceInstallPlan.restore(installation.planId)?.forcedAlignment == true) VoicePluginInstall.cancel(context)
        cancelPocketForcedAlignmentModel()
        mutable.value = mutable.value.copy(removingPocketForcedAlignment = true)
        pocketForcedAlignmentRemoval = viewModelScope.launch {
            try {
                installing?.join()
                pocketForcedAlignmentModels().remove()
            } finally {
                mutable.value = mutable.value.copy(removingPocketForcedAlignment = false)
            }
        }
    }

    fun installPocketCaptionModel() {
        if (pocketCaptionInstall?.isCompleted == false || compiledPocketInstall?.isCompleted == false || compiledPocketRemoval?.isCompleted == false) return
        pocketCaptionInstall = viewModelScope.launch {
            val captions = pocketCaptionModels()
            currentCoroutineContext().ensureActive()
            captions.install()
        }
    }

    fun cancelPocketCaptionInstall() {
        val installing = pocketCaptionInstall?.takeIf { it.isActive } ?: return
        installing.cancel()
        pocketCaptionStore?.cancelInstall()
    }

    fun installStreamingModel() {
        if (mutable.value.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
            installPortugueseModel()
            return
        }
        if (mutable.value.backend.isCompiledPocket) {
            if (compiledPocketInstall?.isCompleted == false || compiledPocketRemoval?.isCompleted == false || pocketCaptionInstall?.isCompleted == false) return
            compiledPocketInstall = viewModelScope.launch {
                val speech = compiledPocketModels()
                speech.install()
                currentCoroutineContext().ensureActive()
                if (speech.isReady() && !pocketForcedAlignmentModels().isReady()) {
                    val captions = pocketCaptionModels()
                    currentCoroutineContext().ensureActive()
                    captions.install()
                }
            }
            return
        }
        val engine = mutable.value.backend.streamingEngine() ?: return
        if (streamingInstalls[engine]?.isCompleted == false) return
        streamingInstalls[engine] = viewModelScope.launch {
            val models = streamingModels()
            if (engine == MediaPipeSpeechEngine.KOKORO_SM8750) {
                if (!isSm8750SpeechDevice()) return@launch
                val standard = models.localStore(MediaPipeSpeechEngine.KOKORO)
                val source = HttpsVoiceAssetSource()
                npuBaseSource = source
                mutable.value = mutable.value.copy(preparingNpuBase = true, npuBaseError = null)
                try {
                    // Join a first-launch transfer when present. Only a transfer started by this
                    // request uses our source, so cancelling it leaves the shared owner alone.
                    standard.install(waitForOwner = true, sourceOverride = { source })
                    val result = standard.state.value
                    if (result.status != LocalVoiceModelStatus.READY) {
                        mutable.value = mutable.value.copy(npuBaseError = result.message ?: "Could not install standard Kokoro. Try again.")
                        return@launch
                    }
                } finally {
                    npuBaseSource = null
                    mutable.value = mutable.value.copy(preparingNpuBase = false)
                }
            }
            models.installPack(engine)
        }
    }

    fun importSm8750Model(uri: android.net.Uri) {
        val engine = MediaPipeSpeechEngine.KOKORO_SM8750
        if (uri.scheme != "content" || !isSm8750SpeechDevice() || streamingInstalls[engine]?.isCompleted == false) return
        mutable.value = mutable.value.copy(npuBaseError = null)
        streamingInstalls[engine] = viewModelScope.launch {
            streamingModels().importCompiledVocoder {
                context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Could not open the selected voice pack.")
            }
        }
    }

    fun cancelStreamingInstall() {
        if (mutable.value.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
            cancelPortugueseModel()
            return
        }
        if (mutable.value.backend.isCompiledPocket) {
            cancelPocketCaptionInstall()
            compiledPocketInstall?.cancel()
            compiledPocketStore?.cancelInstall()
            pocketCaptionStore?.cancelInstall()
            return
        }
        val engine = mutable.value.backend.streamingEngine() ?: return
        if (engine == MediaPipeSpeechCatalog.DEFAULT_ENGINE) VoicePluginInstall.cancel(context)
        val prerequisite = npuBaseSource.takeIf { engine == MediaPipeSpeechEngine.KOKORO_SM8750 }
        streamingInstalls[engine]?.cancel()
        if (prerequisite != null) {
            prerequisite.cancel()
        } else {
            streamingStore?.cancelInstall(engine)
        }
    }

    /** The caller retires playback first; the model store also holds a native-use lease. */
    fun removeStreamingModel() {
        if (mutable.value.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
            removePortugueseModel()
            return
        }
        if (mutable.value.backend.isCompiledPocket) {
            if (compiledPocketRemoval?.isCompleted == false) return
            val installing = compiledPocketInstall
            val installingCaptions = pocketCaptionInstall
            cancelPocketCaptionInstall()
            installing?.cancel()
            compiledPocketStore?.cancelInstall()
            pocketCaptionStore?.cancelInstall()
            mutable.value = mutable.value.copy(removingCompiledPocket = true)
            compiledPocketRemoval = viewModelScope.launch {
                try {
                    // The combined owner cannot begin the second transfer after removal.
                    installing?.join()
                    installingCaptions?.join()
                    compiledPocketModels().remove()
                    pocketCaptionModels().remove()
                } finally {
                    mutable.value = mutable.value.copy(removingCompiledPocket = false)
                }
            }
            return
        }
        val engine = mutable.value.backend.streamingEngine() ?: return
        if (engine == MediaPipeSpeechCatalog.DEFAULT_ENGINE) VoicePluginInstall.cancel(context)
        viewModelScope.launch { streamingModels().remove(engine) }
    }

    fun selectGateway(uid: String) {
        if (!mutable.value.loaded || mutable.value.gateways.none { it.uid == uid }) return
        preferences.save((saved?.value ?: VoiceBackendPreference()).copy(backend = mutable.value.backend, gatewayUid = uid))
        saved = preferences.state.value
        reconcile(force = true)
    }

    private fun reconcile(force: Boolean = false) {
        val requested = saved?.value ?: return
        val effective = requested.backend.forSynthesis(synthesis)
        val preference = requested.copy(backend = effective)
        val engine = preference.backend.streamingEngine()
        mutable.value = mutable.value.copy(
            backend = preference.backend,
            gatewayUid = preference.gatewayUid,
            streamingVoiceId = when {
                preference.backend == VoiceSpeechBackend.PORTUGUESE_CPU -> preference.portugueseVoiceId
                preference.backend.isCompiledPocket -> preference.compiledPocketVoiceId
                else -> engine?.takeUnless { it.isKokoro }?.let(preference::streamingVoice)
            }
        )
        if (preference.backend == VoiceSpeechBackend.GATEWAY_CUDA && !catalogLoaded) {
            backendStatus = "Loading Gateway connections…"
            publishStatus()
            return
        }
        val connection = mutable.value.gateways.firstOrNull { it.uid == preference.gatewayUid }
            .takeIf { preference.backend == VoiceSpeechBackend.GATEWAY_CUDA }
        val next = Configuration(preference, connection, voice, speechRate, kokoroBucket, incrementalSpeech, nativeModelVariant, synthesis, portugueseProfile)
        if (!force && configuration == next) {
            publishStatus()
            return
        }
        configuration = next
        rebuild(preference, retest = false)
    }

    private fun rebuild(preference: VoiceBackendPreference, retest: Boolean) {
        val epoch = ++generation
        val capturedVoice = voice
        val capturedRate = speechRate
        val capturedBucket = kokoroBucket
        val capturedIncremental = incrementalSpeech
        val capturedVariant = nativeModelVariant
        val capturedSynthesis = synthesis
        val capturedPortuguese = portugueseProfile
        update?.cancel()
        backendStatus = "Preparing speech settings…"
        mutable.value = mutable.value.copy(loaded = false)
        publishStatus()
        val report: (String) -> Unit = { message ->
            viewModelScope.launch {
                if (generation == epoch) {
                    backendStatus = message
                    publishStatus()
                }
            }
        }
        update = viewModelScope.launch {
            try {
                val prepared = withContext(io) {
                    if (retest && RuntimePlugin.VOICE.bundled) QualcommVoicePhraseEngineFactory.requestRetest(context, preference.backend)
                    prepare(preference, report, retest, capturedVoice, capturedRate, capturedBucket, capturedIncremental, capturedVariant, capturedSynthesis.voiceId, capturedPortuguese)
                }
                if (generation == epoch) {
                    backendStatus = prepared.status
                    mutable.value = mutable.value.copy(factory = prepared.factory, loaded = true)
                    publishStatus()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == epoch) {
                    backendStatus = "Speech connection could not be loaded. Select a backend to retry."
                    mutable.value = mutable.value.copy(factory = UnavailableVoicePhraseEngineFactory("Speech connection unavailable."), loaded = true)
                    publishStatus()
                }
            }
        }
    }

    private data class Prepared(val factory: VoicePhraseEngineFactory, val status: String)

    private suspend fun prepare(value: VoiceBackendPreference, report: (String) -> Unit, retest: Boolean, voice: KokoroVoice, rate: Float, bucket: MediaPipeKokoroBucket, incremental: Boolean, modelVariant: KokoroModelVariant, streamingVoiceId: String, portugueseProfile: VoicePortugueseProfile): Prepared {
        if (!RuntimePlugin.VOICE.available) return Prepared(UnavailableVoicePhraseEngineFactory(RuntimePlugin.VOICE.guidance), RuntimePlugin.VOICE.guidance)
        if (!RuntimePlugin.VOICE.bundled && value.backend == VoiceSpeechBackend.CPU) {
            return Prepared(dev.chungjungsoo.gptmobile.data.voice.TimedKokoroPhraseEngineFactory.forVariant(modelVariant), "Voice Engine runs Kokoro on the phone’s CPU.")
        }
        if (value.backend !in VoiceRuntimeChoices.speech(RuntimePlugin.VOICE.bundled)) {
            val reason = "Your saved engine requires the bundled speech runtime. Choose Kokoro CPU or Gateway CUDA."
            return Prepared(UnavailableVoicePhraseEngineFactory(reason), reason)
        }
        return prepareBackend(value, report, retest, voice, rate, bucket, incremental, modelVariant, streamingVoiceId, portugueseProfile)
    }

    private suspend fun prepareBackend(value: VoiceBackendPreference, report: (String) -> Unit, retest: Boolean, voice: KokoroVoice, rate: Float, bucket: MediaPipeKokoroBucket, incremental: Boolean, modelVariant: KokoroModelVariant, streamingVoiceId: String, portugueseProfile: VoicePortugueseProfile): Prepared = when (value.backend) {
        VoiceSpeechBackend.PORTUGUESE_CPU -> Prepared(
            PortugueseVoicePhraseEngineFactory(portugueseModels(), value.portugueseVoiceId, portugueseProfile),
            "Portuguese speech runs on this phone's CPU once its voice pack is installed. São Miguel pronunciation is experimental. Translation also works offline when the selected AI model and recognition model run locally."
        )
        VoiceSpeechBackend.CPU -> Prepared(QualcommVoicePhraseEngineFactory(context, value.backend, report, voice = voice, speechRate = rate, modelVariant = modelVariant), "Speech runs on this phone's CPU.")
        VoiceSpeechBackend.AUTO -> Prepared(
            QualcommVoicePhraseEngineFactory(context, value.backend, report, calibrateAll = retest, voice = voice, speechRate = rate, modelVariant = modelVariant),
            if (retest) {
                "The next reply compares CPU, GPU and NPU with the selected voice and rate across varied phrase lengths. This may take several minutes; playback starts after the comparison. You can cancel while it runs."
            } else {
                "Auto uses the fastest verified measurement on this phone, or CPU until you compare engines."
            }
        )
        VoiceSpeechBackend.QNN_GPU, VoiceSpeechBackend.QNN_HTP -> Prepared(
            QualcommVoicePhraseEngineFactory(context, value.backend, report, calibrateAll = retest, voice = voice, speechRate = rate, modelVariant = modelVariant),
            if (retest) {
                "The next reply compares this accelerator with CPU using the selected voice and rate. This may take several minutes; you can cancel while it runs."
            } else {
                "Speech uses this accelerator only after its audio passes a CPU-reference comparison for this voice, rate, model, runtime and phone. Recheck qualifies it; CPU is used until then."
            }
        )
        VoiceSpeechBackend.GATEWAY_CUDA -> {
            val connection = settings.getProviderConnection(value.gatewayUid)
            if (connection == null || connection.compatibleType !in setOf(ClientType.LLAMA, ClientType.OLLAMA)) {
                Prepared(UnavailableVoicePhraseEngineFactory("Choose a Gateway connection for speech."), "Choose the existing connection for your Gateway PC. Enable CUDA speech on that PC first.")
            } else {
                Prepared(
                    GatewayVoicePhraseEngineFactory(connection.apiUrl, settings.getProviderCredentials(connection.uid), report),
                    "Reply pronunciation tokens will be sent to ${connection.name}. CUDA readiness is checked before playback."
                )
            }
        }
        VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU -> Prepared(
            PocketCompiledVoicePhraseEngineFactory(
                context,
                compiledPocketModels(),
                value.backend,
                rate,
                value.compiledPocketVoiceId,
                pocketCaptionModels(),
                pocketForcedAlignmentModels(),
                forcedAlignmentMemory::admit
            ),
            "Pocket streams English audio from a separate compiled pack. Live captions use the installed shared word timing pack, or the legacy English pack when it is the only one available. The selected accelerator is requested for the language model and vocoder; the decoder transformer uses CPU. Processor placement has not been verified on this phone."
        )
        VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_NPU,
        VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED, VoiceSpeechBackend.LITERT_KOKORO_SM8750,
        VoiceSpeechBackend.PHONON_CPU, VoiceSpeechBackend.POCKET_CPU, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU -> {
            val engine = requireNotNull(value.backend.streamingEngine())
            val descriptor = MediaPipeSpeechCatalog.model(engine)
            val models = streamingModels()
            val captions = if (engine == MediaPipeSpeechEngine.POCKET) pocketCaptionModels() else null
            val forcedCaptions = if (engine == MediaPipeSpeechEngine.POCKET || engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) pocketForcedAlignmentModels() else null
            // Only inspect the selected pack. Voice/rate changes reuse the verified generation
            // instead of hashing every installed model or starting unrelated downloads.
            if (refreshedStreamingModels.add(engine)) viewModelScope.launch { models.refreshForPlayback(engine) }
            if (engine in setOf(MediaPipeSpeechEngine.KOKORO_SM8750, MediaPipeSpeechEngine.KOKORO_GPU) && refreshedStreamingModels.add(MediaPipeSpeechEngine.KOKORO)) {
                viewModelScope.launch { models.refresh(MediaPipeSpeechEngine.KOKORO, forceVerification = false) }
            }
            val accelerated = engine.isKokoro && value.backend != VoiceSpeechBackend.LITERT_KOKORO_CPU
            val status = if (accelerated) {
                "Kokoro requests the selected accelerator for its vocoder. The runtime does not report which processor ran it. If an optimized vocoder cannot open, playback can try the standard pack on the same accelerator. CPU recovery is available before audio is delivered."
            } else {
                "Audio streams on this phone using ${descriptor.title}. It works offline once its voice pack is installed."
            }
            val selectedId = if (engine.isKokoro) streamingVoiceId else value.streamingVoice(engine)
            val evidence = runCatching { SpeechVoiceEvidence(context, models.acceleratorEnvironment) }.getOrNull()
            fun modelUsed(configured: VoiceSpeechBackend) = MediaPipeSpeechCatalog.model(requireNotNull(configured.streamingEngine()))
            fun evidenceStatus(configured: VoiceSpeechBackend, usedId: String = selectedId): String {
                val message = if (configured == value.backend) status else "${value.backend.label} was unavailable during playback. Using ${configured.label}."
                val voiceNotice = if (usedId != selectedId) "$selectedId is unavailable in this pack. Using $usedId for the same language. " else ""
                return if (evidence?.has(modelUsed(configured), configured, usedId) == true) {
                    "$message $voiceNotice$usedId produced valid, non-silent audio samples on this phone with ${configured.label} configured."
                } else {
                    "$message $selectedId has no successful synthesis recorded here for this configuration."
                }
            }
            val recorded = java.util.concurrent.atomic.AtomicReference<Pair<String, VoiceSpeechBackend>?>()
            Prepared(
                MediaPipeVoicePhraseEngineFactory(
                    models,
                    engine,
                    value.backend,
                    rate,
                    selectedId,
                    kokoroBucket = bucket,
                    incrementalInput = incremental,
                    portugueseProfile = portugueseProfile,
                    captionModelStore = captions,
                    forcedAlignmentModelStore = forcedCaptions,
                    forcedAlignmentAdmission = forcedAlignmentMemory::admit,
                    onPlaybackDelegate = { configured ->
                        report(evidenceStatus(configured))
                    },
                    onValidatedSynthesis = { id, configured ->
                        val actual = id to configured
                        if (recorded.getAndSet(actual) != actual && evidence != null) {
                            evidence.record(modelUsed(configured), configured, id)
                            report(evidenceStatus(configured, id))
                        }
                    }
                ),
                evidenceStatus(value.backend)
            )
        }
    }

    private fun publishStatus() {
        val fallback = saved?.value?.backend?.takeIf { it != mutable.value.backend }?.let {
            "Using ${mutable.value.backend.label} for ${synthesis.profile.label}."
        }
        mutable.value = mutable.value.copy(status = listOfNotNull(saved?.error, catalogError, fallback, backendStatus).joinToString(" "))
    }
}
