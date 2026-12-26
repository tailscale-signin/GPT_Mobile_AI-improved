package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.TinyVocaPortuguese
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One actual CPU graph, verified installation lease and immutable pronunciation profile. */
internal class PortugueseVoicePhraseEngineFactory(
    private val modelStore: PortugueseSpeechModelStore,
    private val voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE,
    portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    private val speakingRate: Float = 1f,
    private val openSession: (String, Int) -> PortugueseSpeechSession = { model, threads -> NativePortugueseSpeechSession(TinyVocaPortuguese(model, threads)) }
) : VoicePhraseEngineFactory {
    private val profile = portugueseProfile.normalized()
    private val model = PortugueseSpeechCatalog.model(voiceId)
    private val modelHash = PortugueseSpeechModelStore.modelSha256(voiceId)
    private val implementationIdentity = if (model == PortugueseSpeechCatalog.Model.LEGACY) PortugueseSpeechCatalog.IMPLEMENTATION_ID else PortugueseSpeechCatalog.ENHANCED_IMPLEMENTATION_ID
    private val frontendIdentity = if (model == PortugueseSpeechCatalog.Model.LEGACY) {
        PortugueseSpeechCatalog.FRONTEND_REVISION
    } else {
        "${PortugueseSpeechFrontend.V2_VERSION}:${PortugueseSpeechFrontend.V2_UPSTREAM_COMMIT}"
    }
    private val generation = AtomicLong()
    private val pending = AtomicReference<AtomicBoolean?>()
    private val openingSession = AtomicReference<PortugueseSpeechSession?>()
    private val cleanupFailed = AtomicBoolean()
    private var retainedAfterCleanupFailure: Any? = null

    init {
        PortugueseSpeechCatalog.modelVoice(voiceId)
        require(speakingRate == 1f) { "Portuguese inference stays at 1x; playback owns pitch-preserving tempo." }
    }

    override val selectedBackend = VoiceSpeechBackend.PORTUGUESE_CPU
    override val requiresKokoroAssets = false
    override val cpuCalibrationFactory: VoicePhraseEngineFactory get() = this
    override val preparationTimeoutMs = 30_000L
    override val nativeCleanupPending get() = cleanupFailed.get()
    override val residentIdentity = "$implementationIdentity:${TinyVocaPortuguese.RUNTIME_ID}:$modelHash:$frontendIdentity:${profile.region}:${profile.island}:${profile.accentStrength.toBits()}:tempo=${VoiceTempoProcessor.IMPLEMENTATION_ID}:prosody=${PortugueseSpeechCatalog.PROSODY_REVISION}:pcm=${PortugueseSpeechPcm.REVISION}"
    override val identity = "$residentIdentity:voice=$voiceId"
    override fun isReady() = dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled && !nativeCleanupPending && modelStore.isReady(voiceId)
    override fun prepareForPlayback(engine: VoicePhraseEngine) = engine.selectVoice(voiceId)
    override fun preloadRuntime() {
        if (dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) System.loadLibrary("timed_kokoro")
    }

    override fun cancelPending() {
        generation.incrementAndGet()
        pending.get()?.set(true)
        openingSession.get()?.cancel()
    }

    override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
        check(dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) { "Choose Kokoro CPU for the standalone Voice Engine." }
        check(!nativeCleanupPending) { "Portuguese speech is still releasing its model. Restart the app before another preparation." }
        val ticket = generation.get()
        val cancelled = AtomicBoolean()
        check(pending.compareAndSet(null, cancelled)) { "Portuguese speech preparation is already running." }
        var lease: PortugueseSpeechModelStore.ModelLease? = null
        var session: PortugueseSpeechSession? = null
        fun checkActive() {
            if (cancelled.get() || generation.get() != ticket || Thread.currentThread().isInterrupted) throw CancellationException("Portuguese speech preparation cancelled")
        }
        try {
            checkActive()
            modelStore.requireMemoryForLoad()
            val acquired = requireNotNull(modelStore.acquire(voiceId)) { "Download or repair the selected Portuguese voices before speaking." }.also { lease = it }
            checkActive()
            val opened = openSession(File(acquired.directory, PortugueseSpeechModelStore.MODEL_FILE).absolutePath, threads.coerceIn(1, 4)).also {
                session = it
                openingSession.set(it)
            }
            checkActive()
            return PortugueseVoicePhraseEngine(
                opened,
                acquired,
                voiceId,
                profile,
                onCleanupFailure = { retained ->
                    cleanupFailed.set(true)
                    retainedAfterCleanupFailure = retained
                }
            )
        } catch (error: Throwable) {
            val retired = runCatching { session?.close() }.isSuccess
            if (retired) {
                lease?.close()
            } else {
                cleanupFailed.set(true)
                retainedAfterCleanupFailure = listOf(session, lease, error)
            }
            throw error
        } finally {
            openingSession.compareAndSet(session, null)
            pending.compareAndSet(cancelled, null)
        }
    }
}
