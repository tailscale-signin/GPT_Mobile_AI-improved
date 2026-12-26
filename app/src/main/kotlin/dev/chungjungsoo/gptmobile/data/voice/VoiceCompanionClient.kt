package dev.chungjungsoo.gptmobile.data.voice

import ai.moonshine.voice.Transcript
import ai.moonshine.voice.TranscriptLine
import ai.moonshine.voice.WordTiming
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import dev.chungjungsoo.gptmobile.CompanionUpdates
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.melo.gptmobile.plugin.PluginProtocol
import dev.melo.gptmobile.plugin.VoiceProtocol as Wire
import dev.melo.kokoro.KokoroFrontend
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The existing capture/synthesis workers remain in control of the model lease and timeout. */
private class VoiceCompanionSession private constructor(private val context: Context) :
    ServiceConnection,
    AutoCloseable {
    private val connected = CountDownLatch(1)
    private val closed = AtomicBoolean(false)
    private val token = Binder()
    private val component = ComponentName(PluginProtocol.VOICE_PACKAGE, PluginProtocol.VOICE_SERVICE)

    @Volatile private var service: IBinder? = null
    private lateinit var session: IBinder

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (component == name) service = binder
        connected.countDown()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        service = null
        connected.countDown()
    }

    override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
    override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

    private fun connect(operation: Int, files: List<File>, configure: Parcel.() -> Unit) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Voice Engine must be opened on a voice worker" }
        val expected = checkNotNull(CompanionUpdates.endpoint(context, CompanionUpdates.Kind.VOICE)) { RuntimePlugin.VOICE.guidance }
        try {
            check(context.bindService(Intent().setComponent(component), this, Context.BIND_AUTO_CREATE)) { RuntimePlugin.VOICE.guidance }
            check(connected.await(8, TimeUnit.SECONDS)) { "Voice Engine did not connect in time" }
            val endpoint = checkNotNull(service) { "Voice Engine disconnected" }
            check(expected == CompanionUpdates.endpoint(context, CompanionUpdates.Kind.VOICE)) { "Voice Engine changed while connecting" }
            session = endpoint.request(operation, {
                writeStrongBinder(token)
                configure()
                var remaining = Wire.MAX_MODEL_BYTES
                for (file in files) {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                        remaining = Wire.validateSize(descriptor.statSize, remaining)
                        writeTypedObject(descriptor, 0)
                    }
                }
            }) { checkNotNull(readStrongBinder()) }
        } catch (failure: Throwable) {
            runCatching { context.unbindService(this) }
            throw failure
        }
    }

    private fun <T> IBinder.request(operation: Int, write: Parcel.() -> Unit, read: Parcel.() -> T): T {
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(Wire.DESCRIPTOR)
            input.writeInt(PluginProtocol.VERSION)
            input.write()
            check(transact(operation, input, output, 0)) { "Voice Engine did not accept this operation" }
            output.readException()
            return output.read()
        } finally {
            output.recycle()
            input.recycle()
        }
    }

    fun <T> call(operation: Int, write: Parcel.() -> Unit = {}, read: Parcel.() -> T): T {
        check(!closed.get())
        return session.request(operation, write, read)
    }

    fun cancel() {
        if (closed.get()) return
        val input = Parcel.obtain()
        try {
            input.writeInterfaceToken(Wire.DESCRIPTOR)
            input.writeInt(PluginProtocol.VERSION)
            runCatching { session.transact(Wire.CANCEL, input, null, IBinder.FLAG_ONEWAY) }
        } finally {
            input.recycle()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            session.request(Wire.CLOSE, {}, {})
        } catch (_: android.os.DeadObjectException) {
            // The remote process already released its native memory.
        } finally {
            context.unbindService(this)
        }
    }

    companion object {
        fun open(operation: Int, files: List<File>, configure: Parcel.() -> Unit = {}): VoiceCompanionSession =
            VoiceCompanionSession(checkNotNull(RuntimePlugin.companionContext)).apply { connect(operation, files, configure) }
    }
}

internal fun companionSpeechEngine(directory: File, lexicon: String, variant: KokoroModelVariant, threads: Int): VoicePhraseEngine {
    val files = listOf(variant.modelFile, KokoroModelPack.VOICES, KokoroModelPack.TOKENS, lexicon).map { File(directory, it) }
    val session = VoiceCompanionSession.open(Wire.OPEN_SPEECH, files) { writeInt(threads) }
    return object : VoicePhraseEngine {
        override fun generate(text: String, speaker: Int, speed: Float): VoicePhraseAudio {
            Wire.validateSynthesis(text, speaker, speed)
            return session.call(Wire.SYNTHESIZE, {
                writeString(text)
                writeInt(speaker)
                writeFloat(speed)
            }) {
                val samples = checkNotNull(readTypedObject(SharedMemory.CREATOR)).use { pcm ->
                    require(pcm.size in Float.SIZE_BYTES..Wire.MAX_SAMPLES * Float.SIZE_BYTES && pcm.size % Float.SIZE_BYTES == 0)
                    val buffer = pcm.mapReadOnly()
                    try {
                        FloatArray(pcm.size / Float.SIZE_BYTES).also { buffer.asFloatBuffer().get(it) }
                    } finally {
                        SharedMemory.unmap(buffer)
                    }
                }
                check(samples.all(Float::isFinite))
                VoicePhraseAudio(samples, checkNotNull(createLongArray()), checkNotNull(createIntArray()))
            }
        }
        override fun warmFirstInference(speaker: Int, speed: Float): Boolean {
            generate(VoiceSilentWarmup.PHRASE, speaker, speed)
            return true
        }
        override fun resetCancellation() = session.call(Wire.RESET) {}
        override fun cancel() = session.cancel()
        override fun close() = session.close()
    }
}

/** Gateway credentials stay in the host. Only the pronunciation frontend lives in the plugin. */
internal data class GatewayPronunciation(val tokenIds: LongArray, val wordTokens: IntArray)

internal class GatewayPronunciationEngine(directory: File, lexicon: String) : AutoCloseable {
    private val files = listOf(File(directory, KokoroModelPack.TOKENS), File(directory, lexicon))
    private val local = if (RuntimePlugin.VOICE.bundled) KokoroFrontend(files[0].absolutePath, files[1].absolutePath) else null
    private val companion = if (local == null) VoiceCompanionSession.open(Wire.OPEN_FRONTEND, files) else null

    fun encode(text: String): GatewayPronunciation {
        local?.encode(text)?.let { return GatewayPronunciation(it.tokenIds, it.wordTokens) }
        Wire.validatePhrase(text)
        return checkNotNull(companion).call(Wire.ENCODE, { writeString(text) }) {
            GatewayPronunciation(checkNotNull(createLongArray()), checkNotNull(createIntArray()))
        }
    }

    override fun close() {
        local?.close()
        companion?.close()
    }
}

/** Moonshine stream handles are private to the service. Unchanged decoder logic still owns
 * cadence, partial/final reconciliation, vocabulary and absolute word timestamps. */
internal class VoiceCompanionRecognition(private val architecture: Int, private val wordTimings: Boolean) : MoonshineNativeApi {
    private lateinit var session: VoiceCompanionSession

    override fun load(directory: File, style: VoiceListeningStyle): Int {
        val files = Wire.listeningFiles(wordTimings).map { File(directory, it) }
        session = VoiceCompanionSession.open(Wire.OPEN_LISTENING, files) {
            writeInt(architecture)
            writeBoolean(wordTimings)
            writeLong(style.updateIntervalMillis)
            writeFloat(style.vadWindowSeconds)
        }
        return 0
    }

    override fun createStream(model: Int) = session.call(Wire.CREATE_STREAM) { readInt() }
    override fun start(model: Int, stream: Int) = session.call(Wire.START_STREAM) { readInt() }
    override fun addAudio(model: Int, stream: Int, samples: FloatArray): Int {
        Wire.validateCapture(samples)
        return session.call(Wire.ADD_AUDIO, { writeFloatArray(samples) }) { readInt() }
    }
    override fun setKeyterms(model: Int, terms: String) = session.call(Wire.KEYTERMS, { writeString(terms) }) { readInt() }
    override fun stop(model: Int, stream: Int) = session.call(Wire.STOP_STREAM) { readInt() }
    override fun freeStream(model: Int, stream: Int) = session.call(Wire.FREE_STREAM) { readInt() }
    override fun freeModel(model: Int) = session.close()

    override fun transcribe(model: Int, stream: Int, force: Boolean): Transcript = session.call(Wire.TRANSCRIBE, { writeBoolean(force) }) {
        require(dataAvail() <= Wire.MAX_TRANSCRIPT_BYTES)
        val count = readInt()
        require(count in 0..Wire.MAX_LINES)
        val lines = MutableList(count) {
            val line = TranscriptLine()
            line.id = readLong()
            line.isNew = readBoolean()
            line.hasTextChanged = readBoolean()
            line.isComplete = readBoolean()
            line.text = readString().orEmpty()
            val words = readInt()
            require(words in 0..Wire.MAX_WORDS)
            line.words = MutableList(words) {
                WordTiming().also { word ->
                    word.word = readString().orEmpty()
                    word.start = readFloat()
                    word.end = readFloat()
                }
            }
            line
        }
        Transcript().also { it.lines = lines }
    }
}
