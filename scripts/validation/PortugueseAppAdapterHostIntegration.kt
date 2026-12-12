package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.TinyVocaPortuguese
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking

/**
 * Host integration of production Kotlin -> Java -> JNI -> the real pinned ONNX model.
 * Inputs are fixed public test phrases. An injected file source exercises the production
 * installer/verifier without claiming Android download scheduling or device playback.
 * Run with the companion Python launcher and the qualified native host library.
 */
internal object PortugueseAppAdapterHostIntegration {
    private var assertions = 0
    private val results = mutableListOf<Result>()
    private lateinit var audioDirectory: File

    private data class Invocation(val tokens: LongArray, val stress: LongArray, val voice: Int, val frames: Int, val gain: Float)
    private class ObservedSession(model: String, threads: Int) : PortugueseSpeechSession {
        private val delegate = NativePortugueseSpeechSession(TinyVocaPortuguese(model, threads))
        val invocations = mutableListOf<Invocation>()
        override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio {
            val audio = delegate.generate(tokens, stress, voice)
            invocations += Invocation(tokens.copyOf(), stress.copyOf(), voice, audio.samples.size, audio.appliedGain)
            return audio
        }
        override fun cancel() = delegate.cancel()
        override fun resetCancellation() = delegate.resetCancellation()
        override fun close() = delegate.close()
    }

    private data class Result(
        val id: String,
        val voice: String,
        val speed: Float,
        val sourceSha256: String,
        val tokenSha256: String,
        val pcmSha256: String,
        val wavFile: String,
        val wavSha256: String,
        val modelChunks: Int,
        val modelTokens: Int,
        val modelFrames: Long,
        val playbackFrames: Long,
        val words: Int,
        val callbacks: Int,
        val rms: Double,
        val peak: Double,
        val minimumGain: Float,
        val elapsedMs: Long,
        val rules: Set<String>
    ) {
        fun json(): String = """{"id":"$id","voice":"$voice","speed":$speed,"sourceSha256":"$sourceSha256","tokenSha256":"$tokenSha256","pcmSha256":"$pcmSha256","wavFile":"$wavFile","wavSha256":"$wavSha256","modelChunks":$modelChunks,"modelTokens":$modelTokens,"modelFrames":$modelFrames,"playbackFrames":$playbackFrames,"words":$words,"callbacks":$callbacks,"rms":$rms,"peak":$peak,"minimumGain":$minimumGain,"elapsedMs":$elapsedMs,"appliedRules":[${rules.sorted().joinToString(",") { "\"$it\"" }}]}"""
    }

    @JvmStatic fun main(args: Array<String>) = runBlocking {
        require(args.size in 2..3) { "Expected verified legacy assets, result JSONL path and optional verified enhanced assets." }
        val assetsDirectory = File(args[0])
        val enhancedDirectory = args.getOrNull(2)?.let(::File)
        val output = File(args[1])
        audioDirectory = File(output.absoluteFile.parentFile, "audio").also { it.mkdirs() }
        val temporary = Files.createTempDirectory("portuguese-adapter-").toFile()
        val assets = mapOf(
            "model.onnx" to File(assetsDirectory, "onnx/model.onnx"),
            "config.json" to File(assetsDirectory, "config.json"),
            "MODEL_CARD.md" to File(assetsDirectory, "README.md")
        )
        for (asset in PortugueseSpeechModelStore.MODEL_ASSETS) {
            val file = assets.getValue(asset.name)
            verify(file.length() == asset.bytes, "Pinned asset length")
            verify(digest(file.readBytes()) == asset.sha256, "Pinned asset digest")
        }
        val enhancedAssets = enhancedDirectory?.let { directory ->
            mapOf(
                "model.onnx" to File(directory, "onnx/tiny-voca-pt-pt-2.1.onnx"),
                "config.json" to File(directory, "onnx/tiny-voca-pt-pt-2.1.json"),
                "MODEL_CARD.md" to File(directory, "README.md")
            ).also { selected ->
                for (asset in PortugueseSpeechModelStore.ENHANCED_MODEL_ASSETS) {
                    val file = selected.getValue(asset.name)
                    verify(file.length() == asset.bytes, "Enhanced pinned asset length")
                    verify(digest(file.readBytes()) == asset.sha256, "Enhanced pinned asset digest")
                }
            }
        }
        var reads = 0
        val store = PortugueseSpeechModelStore(
            PortugueseSpeechModelStore.localStore(temporary) {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        reads++
                        val name = url.substringAfterLast('/').let { if (it == "README.md") "MODEL_CARD.md" else it }
                        val file = assets.getValue(name)
                        return LocalVoiceAssetStream(file.inputStream(), file.length())
                    }
                    override fun cancel() = Unit
                }
            },
            enhancedStore = enhancedAssets?.let { selected ->
                PortugueseSpeechModelStore.enhancedLocalStore(temporary) {
                    object : LocalVoiceAssetSource {
                        override fun open(url: String): LocalVoiceAssetStream {
                            reads++
                            val name = PortugueseSpeechModelStore.ENHANCED_MODEL_ASSETS.single { url in it.urls }.name
                            val file = selected.getValue(name)
                            return LocalVoiceAssetStream(file.inputStream(), file.length())
                        }
                        override fun cancel() = Unit
                    }
                }
            }
        )
        try {
            store.refresh()
            verify(!store.isReady() && reads == 0, "Inspection never downloads")
            store.install()
            verify(store.isReady() && reads == 3, "Real verified model installation")
            val text = "Quero comer e passear, cantar e ver o mar."
            val standard = VoicePortugueseProfile()
            val light = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
            val expanded = light.copy(accentStrength = 1f)
            val mainland = withEngine(store, standard) { engine, session ->
                val normal = render("mainland-male", text, engine, session, standard, "portuguese-m1", 1f)
                val previous = engine.executionEvidence
                verify(engine.warmFirstInference(0, 1f), "Actual silent warmup")
                verify(engine.executionEvidence == previous, "Warmup preserves reply evidence")
                engine.selectVoice("portuguese-f3")
                val female = render("mainland-female", text, engine, session, standard, "portuguese-f3", 1f)
                verify(normal.pcmSha256 != female.pcmSha256, "Different actual model speakers produce different PCM")
                engine.selectVoice("portuguese-m1")
                val faster = render("mainland-male-speed150", text, engine, session, standard, "portuguese-m1", 1.5f)
                val slower = render("mainland-male-speed075", text, engine, session, standard, "portuguese-m1", .75f)
                verify(faster.playbackFrames < normal.playbackFrames && faster.playbackFrames > normal.playbackFrames / 2, "Pitch-preserving faster output")
                verify(slower.playbackFrames > normal.playbackFrames && slower.playbackFrames < normal.playbackFrames * 2, "Pitch-preserving slower output")
                verify(faster.tokenSha256 == normal.tokenSha256 && slower.tokenSha256 == normal.tokenSha256, "Tempo does not rewrite pronunciation")
                val before = session.invocations.size
                var callbacks = 0
                val stopped = runCatching {
                    engine.stream("Olá. Estou aqui.", 0, 1f) {
                        callbacks++
                        false
                    }
                }.exceptionOrNull()
                verify(stopped is CancellationException && callbacks == 1, "Actual playback cancellation")
                verify(engine.executionEvidence == null, "Cancelled output has no success evidence")
                val cancelledCalls = session.invocations.size
                verify(cancelledCalls == before + 1, "Stop after the first actual model result")
                verify(runCatching { engine.stream("Olá.", 0, 1f) { error("Stale PCM") } }.exceptionOrNull() is CancellationException, "Cancellation stays sticky")
                verify(session.invocations.size == cancelledCalls, "Sticky cancellation prevents JNI inference")
                engine.resetCancellation()
                render("reset-after-cancel", "Olá.", engine, session, standard, "portuguese-m1", 1f)
                normal
            }
            val lightResult = withEngine(store, light) { engine, session ->
                val male = render("light-male", text, engine, session, light, "portuguese-m1", 1f)
                engine.selectVoice("portuguese-f3")
                render("light-female", text, engine, session, light, "portuguese-f3", 1f)
                male
            }
            val expandedResult = withEngine(store, expanded) { engine, session ->
                val male = render("expanded-male", text, engine, session, expanded, "portuguese-m1", 1f)
                engine.selectVoice("portuguese-f3")
                render("expanded-female", text, engine, session, expanded, "portuguese-f3", 1f)
                render("expanded-unpunctuated-female", "Olá, como estás hoje", engine, session, expanded, "portuguese-f3", 1f)
                render("expanded-question-female", "Queres vir comigo amanhã?", engine, session, expanded, "portuguese-f3", 1f)
                engine.selectVoice("portuguese-m1")
                render("expanded-unpunctuated-male", "Olá, como estás hoje", engine, session, expanded, "portuguese-m1", 1f)
                render("expanded-question-male", "Queres vir comigo amanhã?", engine, session, expanded, "portuguese-m1", 1f)
                male
            }
            verify(mainland.modelTokens - lightResult.modelTokens == 2, "Light coverage removes only two attested final rhotics")
            verify(mainland.modelTokens - expandedResult.modelTokens == 5, "Expanded coverage removes the five stressed final rhotics")
            for ((id, profile) in listOf("sao-miguel-zero" to light.copy(accentStrength = 0f), "terceira-control" to light.copy(island = VoiceAzoresIsland.TERCEIRA))) {
                val result = withEngine(store, profile) { engine, session -> render(id, text, engine, session, profile, "portuguese-m1", 1f) }
                verify(result.tokenSha256 == mainland.tokenSha256 && result.rules.isEmpty(), "Unchanged mainland/control pronunciation")
            }
            withEngine(store, expanded) { engine, session ->
                val unicode = "🙂 Cafe\u0301 às 10h30: 12,50 €."
                render("unicode-numbers-male", unicode, engine, session, expanded, "portuguese-m1", 1f)
                engine.selectVoice("portuguese-f3")
                render("unicode-numbers-female", unicode, engine, session, expanded, "portuguese-f3", 1.25f)
                engine.selectVoice("portuguese-m1")
                val longer = "Hoje vamos passear pelas Furnas e comer pão com queijo. Depois vamos visitar o jardim, ver as flores e conversar com os amigos. Amanhã podemos voltar ao mar e caminhar pela cidade."
                val longResult = render("multiple-model-chunks", longer, engine, session, expanded, "portuguese-m1", 1f)
                verify(longResult.modelChunks > 1, "Multiple bounded JNI calls retain full text and captions")
            }
            if (enhancedAssets != null) {
                verify(!store.isReady(PortugueseSpeechCatalog.ENHANCED_FEMALE) && reads == 3, "Legacy pack cannot qualify enhanced voices")
                store.install(PortugueseSpeechCatalog.ENHANCED_FEMALE)
                verify(store.isReady(PortugueseSpeechCatalog.ENHANCED_MALE) && reads == 6, "Separate verified enhanced installation")
                withEngine(store, standard, PortugueseSpeechCatalog.ENHANCED_FEMALE) { engine, session ->
                    val female = render("v2-mainland-female", text, engine, session, standard, PortugueseSpeechCatalog.ENHANCED_FEMALE, 1f)
                    val previous = engine.executionEvidence
                    verify(engine.warmFirstInference(0, 1f), "Enhanced real native warmup")
                    verify(engine.executionEvidence == previous, "Enhanced warmup preserves reply identity")
                    engine.selectVoice(PortugueseSpeechCatalog.ENHANCED_MALE)
                    val male = render("v2-mainland-male", text, engine, session, standard, PortugueseSpeechCatalog.ENHANCED_MALE, 1f)
                    verify(female.pcmSha256 != male.pcmSha256, "Enhanced speakers produce distinct actual PCM")
                    verify(runCatching { engine.selectVoice("portuguese-m1") }.isFailure, "Wrong graph speaker change rejected")
                    val faster = render("v2-mainland-male-speed150", text, engine, session, standard, PortugueseSpeechCatalog.ENHANCED_MALE, 1.5f)
                    verify(faster.playbackFrames < male.playbackFrames && faster.tokenSha256 == male.tokenSha256, "Enhanced tempo keeps exact phonemes")
                    render("v2-unicode-numbers-male", "🙂 Cafe\u0301 às 10h30: 12,50 €.", engine, session, standard, PortugueseSpeechCatalog.ENHANCED_MALE, 1f)
                }
                withEngine(store, expanded, PortugueseSpeechCatalog.ENHANCED_FEMALE) { engine, session ->
                    render("v2-experimental-sao-miguel-female", text, engine, session, expanded, PortugueseSpeechCatalog.ENHANCED_FEMALE, 1f)
                    render("v2-pronunciation-female", "O padeiro põe o bacalhau de molho de véspera.", engine, session, expanded, PortugueseSpeechCatalog.ENHANCED_FEMALE, 1f)
                }
                store.remove(PortugueseSpeechCatalog.ENHANCED_MALE)
                verify(!store.isReady(PortugueseSpeechCatalog.ENHANCED_FEMALE) && store.isReady(), "Enhanced removal preserves original installed voices")
            }
            store.remove()
            verify(!store.isReady(), "All actual native leases retire before model removal")
            output.parentFile?.mkdirs()
            output.writeText(results.joinToString("\n", postfix = "\n") { it.json() } + """{"summary":true,"renderCases":${results.size},"assertions":$assertions,"failures":0,"kind":"host-production-app-adapter-jni","androidDevicePlaybackTested":false,"nativeAccentListeningValidated":false}""" + "\n")
            println("Actual Kotlin/JNI adapter: ${results.size} render cases; $assertions assertions; zero failures")
        } finally {
            temporary.deleteRecursively()
        }
    }

    private fun <T> withEngine(store: PortugueseSpeechModelStore, profile: VoicePortugueseProfile, voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE, block: (PortugueseVoicePhraseEngine, ObservedSession) -> T): T {
        var observed: ObservedSession? = null
        val factory = PortugueseVoicePhraseEngineFactory(store, voiceId, portugueseProfile = profile, openSession = { model, threads ->
            ObservedSession(model, threads).also { observed = it }
        })
        factory.preloadRuntime()
        verify(factory.isReady(), "Factory admits verified installed model")
        val engine = factory.create(store.modelDirectory(voiceId), "", 2) as PortugueseVoicePhraseEngine
        return engine.use { block(it, requireNotNull(observed)) }
    }

    private fun render(id: String, text: String, engine: PortugueseVoicePhraseEngine, session: ObservedSession, profile: VoicePortugueseProfile, voice: String, speed: Float): Result {
        val plans = if (PortugueseSpeechCatalog.model(voice) == PortugueseSpeechCatalog.Model.LEGACY) {
            PortugueseSpeechFrontend.planForPlayback(text, profile, TinyVocaPortuguese.MAX_INPUT_TOKENS)
        } else {
            PortugueseSpeechFrontend.planForPlaybackV2(text, profile, TinyVocaPortuguese.MAX_INPUT_TOKENS)
        }
        val firstCall = session.invocations.size
        val validation = VoiceStreamFrames(text)
        val finalWords = mutableListOf<Pair<Int, Int>>()
        val pcmDigest = MessageDigest.getInstance("SHA-256")
        val waveSamples = ByteArrayOutputStream()
        var sampleCount = 0L
        var callbacks = 0
        var squares = 0.0
        var peak = 0.0
        val started = System.nanoTime()
        engine.stream(text, 0, speed) { chunk ->
            callbacks++
            verify(chunk.sampleRate == 24_000, "24 kHz mono output")
            validation.accept(chunk)
            verify(chunk.samples.all { it.isFinite() && abs(it) <= 1f }, "Finite bounded PCM")
            val buffer = ByteBuffer.allocate(chunk.samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            val pcm16 = ByteBuffer.allocate(chunk.samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (sample in chunk.samples) {
                squares += sample.toDouble() * sample
                peak = maxOf(peak, abs(sample).toDouble())
                buffer.putFloat(sample)
                pcm16.putShort((sample * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            pcmDigest.update(buffer.array())
            waveSamples.write(pcm16.array())
            sampleCount += chunk.samples.size
            for (cue in chunk.wordCues) {
                verify(cue.provenance == VoiceWordCueProvenance.NATIVE_DURATION, "Model duration provenance retained through tempo")
                if (cue.finalEnd) finalWords += cue.startByte to cue.endByte
            }
            true
        }
        validation.finish()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        val calls = session.invocations.drop(firstCall)
        verify(calls.size == plans.size, "Every planned chunk reaches JNI once")
        for ((call, plan) in calls.zip(plans)) {
            verify(call.tokens.contentEquals(plan.tokens) && call.stress.contentEquals(plan.stress), "Frontend tokens/stress arrive unchanged at real native inference")
            verify(call.voice == PortugueseSpeechCatalog.modelVoice(voice), "Actual requested model speaker")
            verify(call.tokens.size <= TinyVocaPortuguese.MAX_INPUT_TOKENS, "Native token budget")
        }
        val expectedWords = plans.flatMap { it.words }.map { it.startByte to it.endByte }
        verify(expectedWords == finalWords, "All original UTF8 word spans survive real inference and tempo")
        verify(sampleCount > 0 && sqrt(squares / sampleCount) > 1e-5, "Non-silent actual PCM")
        val evidence = requireNotNull(engine.executionEvidence)
        verify(evidence.verifiedAudio && evidence.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU, "Successful actual CPU execution evidence")
        verify(evidence.modelSha256 == PortugueseSpeechModelStore.modelSha256(voice), "Evidence pins actual model")
        verify(evidence.outputFrames == calls.sumOf { it.frames.toLong() }, "Model frame evidence agrees with JNI")
        verify(engine.executionProgress?.stage == VoiceSpeechStage.READY && engine.executionProgress?.active == false, "Native owner is idle after delivery")
        val tokenHash = MessageDigest.getInstance("SHA-256")
        for (call in calls) {
            val bytes = ByteBuffer.allocate(call.tokens.size * 16).order(ByteOrder.LITTLE_ENDIAN)
            for (index in call.tokens.indices) {
                bytes.putLong(call.tokens[index])
                bytes.putLong(call.stress[index])
            }
            tokenHash.update(bytes.array())
        }
        val wave = writeWave(File(audioDirectory, "$id.wav"), waveSamples.toByteArray())
        val result = Result(
            id, voice, speed, digest(text.toByteArray(Charsets.UTF_8)), tokenHash.digest().hex(), pcmDigest.digest().hex(),
            "audio/${wave.name}", digest(wave.readBytes()),
            calls.size, calls.sumOf { it.tokens.size }, calls.sumOf { it.frames.toLong() }, sampleCount, finalWords.size, callbacks,
            sqrt(squares / sampleCount), peak, calls.minOf { it.gain }, elapsedMs, plans.flatMap { it.appliedRules }.toSet()
        )
        results += result
        println("$id: $sampleCount playback frames, ${finalWords.size} words, ${calls.size} model chunks")
        return result
    }

    private fun verify(condition: Boolean, label: String) {
        assertions++
        check(condition) { label }
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    /** Validated emitted PCM, converted only for a standard playable 24 kHz mono PCM16 WAV. */
    private fun writeWave(file: File, samples: ByteArray): File {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + samples.size)
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1)
        header.putInt(24_000).putInt(48_000).putShort(2).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(samples.size)
        file.outputStream().use {
            it.write(header.array())
            it.write(samples)
        }
        return file
    }
}
