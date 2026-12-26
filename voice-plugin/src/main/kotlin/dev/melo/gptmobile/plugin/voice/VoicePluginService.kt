package dev.melo.gptmobile.plugin.voice

import ai.moonshine.voice.JNI
import ai.moonshine.voice.TranscriberOption
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.system.OsConstants
import dev.melo.gptmobile.plugin.PluginProtocol
import dev.melo.gptmobile.plugin.VoiceProtocol as Wire
import dev.melo.kokoro.KokoroFrontend
import dev.melo.kokoro.TimedKokoro
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * No microphone, network, persisted transcript or host directory access. Native work runs on
 * Binder workers. A returned binder is an unguessable session capability bound to the host UID.
 */
class VoicePluginService : Service() {
    private val sessions = ConcurrentHashMap.newKeySet<Session>()
    private val slots = Semaphore(4)
    private val workspace by lazy {
        File(cacheDir, "sessions").also { root ->
            root.deleteRecursively() // recover files left by a process death
            check(root.mkdirs())
        }
    }

    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in Wire.OPEN_SPEECH..Wire.OPEN_FRONTEND || reply == null) return super.onTransact(code, data, reply, flags)
            val uid = getCallingUid()
            val signed = packageManager.checkSignatures(uid, applicationInfo.uid) == PackageManager.SIGNATURE_MATCH
            if (packageManager.getPackagesForUid(uid)?.any { PluginProtocol.acceptsCaller(it, signed) } != true) {
                throw SecurityException("Untrusted voice client")
            }
            data.checkProtocol()
            val token = requireNotNull(data.readStrongBinder())
            check(slots.tryAcquire()) { "Voice Engine is busy" }
            val session = Session(uid, token)
            sessions.add(session)
            try {
                session.open(code, data)
                reply.writeNoException()
                reply.writeStrongBinder(session)
            } catch (failure: Throwable) {
                session.close()
                if (failure is VirtualMachineError) throw failure
                throw IllegalStateException("Voice model could not be opened")
            }
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint

    override fun onDestroy() {
        // A dead client may abandon a long call. Never wait for its native worker on main.
        val active = sessions.toList()
        if (active.isNotEmpty()) Thread({ active.forEach { it.binderDied() } }, "VoicePluginRelease").start()
        super.onDestroy()
    }

    private inner class Session(private val uid: Int, private val token: IBinder) :
        Binder(),
        IBinder.DeathRecipient {
        private var directory: File? = null

        @Volatile private var speech: TimedKokoro? = null
        private var frontend: KokoroFrontend? = null
        private var model = -1
        private var stream = -1
        private var closed = false

        @Synchronized
        fun open(code: Int, data: Parcel) {
            check(!closed)
            token.linkToDeath(this, 0)
            val root = Files.createTempDirectory(workspace.toPath(), "voice").toFile()
            directory = root
            when (code) {
                Wire.OPEN_SPEECH -> {
                    val threads = data.readInt()
                    require(threads in 1..32)
                    val files = data.receiveFiles(root, Wire.speechFiles)
                    speech = TimedKokoro(files[0], files[1], files[2], files[3], threads)
                }
                Wire.OPEN_FRONTEND -> {
                    val files = data.receiveFiles(root, Wire.frontendFiles)
                    frontend = KokoroFrontend(files[0], files[1])
                }
                Wire.OPEN_LISTENING -> {
                    val architecture = data.readInt()
                    val timings = data.readBoolean()
                    val interval = data.readLong()
                    val vad = data.readFloat()
                    require(architecture in listOf(JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING, JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING, JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING))
                    require(timings == (architecture != JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING))
                    require(interval in 100..1_000 && vad in .1f..1f)
                    data.receiveFiles(root, Wire.listeningFiles(timings))
                    JNI.ensureLibraryLoaded()
                    val options = mutableListOf(
                        TranscriberOption("return_audio_data", "false"),
                        TranscriberOption("log_output_text", "false"),
                        TranscriberOption("identify_speakers", "false"),
                        TranscriberOption("word_timestamps", timings.toString()),
                        TranscriberOption("transcription_interval", (interval / 1000.0).toString()),
                        TranscriberOption("vad_max_segment_duration", "30"),
                        TranscriberOption("vad_window_duration", vad.toString())
                    )
                    if (timings) options += TranscriberOption("use_speculative_decoding", "false")
                    model = JNI.moonshineLoadTranscriberFromFiles(root.absolutePath, architecture, options.toTypedArray())
                    check(model >= 0)
                }
            }
            require(data.dataAvail() == 0)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in Wire.SYNTHESIZE..Wire.CLOSE) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != uid) throw SecurityException("Voice session belongs to another caller")
            data.checkProtocol()
            // Native cancellation is thread safe and must bypass the synthesis monitor.
            if (code == Wire.CANCEL) {
                speech?.cancel()
                return true
            }
            requireNotNull(reply)
            synchronized(this) {
                check(!closed)
                reply.writeNoException()
                when (code) {
                    Wire.CLOSE -> close()
                    Wire.RESET -> checkNotNull(speech).resetCancellation()
                    Wire.SYNTHESIZE -> {
                        val text = requireNotNull(data.readString())
                        val speaker = data.readInt()
                        val speed = data.readFloat()
                        Wire.validateSynthesis(text, speaker, speed)
                        val audio = checkNotNull(speech).generate(text, speaker, speed)
                        require(audio.samples.size in 1..Wire.MAX_SAMPLES)
                        SharedMemory.create("voice-pcm", audio.samples.size * Float.SIZE_BYTES).use { pcm ->
                            val buffer = pcm.mapReadWrite()
                            try {
                                buffer.asFloatBuffer().put(audio.samples)
                            } finally {
                                SharedMemory.unmap(buffer)
                            }
                            check(pcm.setProtect(OsConstants.PROT_READ))
                            reply.writeTypedObject(pcm, 0)
                        }
                        reply.writeLongArray(audio.durations)
                        reply.writeIntArray(audio.wordTokens)
                    }
                    Wire.ENCODE -> {
                        val text = requireNotNull(data.readString())
                        Wire.validatePhrase(text)
                        val phrase = checkNotNull(frontend).encode(text)
                        reply.writeLongArray(phrase.tokenIds)
                        reply.writeIntArray(phrase.wordTokens)
                    }
                    else -> recognize(code, data, reply)
                }
            }
            return true
        }

        private fun recognize(code: Int, data: Parcel, reply: Parcel) {
            check(model >= 0)
            if (code !in Wire.KEYTERMS..Wire.CREATE_STREAM) check(stream >= 0)
            when (code) {
                Wire.KEYTERMS -> {
                    val terms = requireNotNull(data.readString())
                    require(terms.length <= Wire.MAX_TERMS && terms.none(Char::isISOControl))
                    reply.writeInt(JNI.moonshineTranscriberSetKeyterms(model, terms))
                }
                Wire.CREATE_STREAM -> {
                    check(stream < 0)
                    stream = JNI.moonshineCreateStream(model, 0)
                    // Native handles never leave this process.
                    reply.writeInt(if (stream >= 0) 0 else stream)
                }
                Wire.START_STREAM -> reply.writeInt(JNI.moonshineStartStream(model, stream))
                Wire.ADD_AUDIO -> {
                    val samples = requireNotNull(data.createFloatArray())
                    Wire.validateCapture(samples)
                    reply.writeInt(JNI.moonshineAddAudioToStream(model, stream, samples, 16_000, 0))
                }
                Wire.STOP_STREAM -> reply.writeInt(JNI.moonshineStopStream(model, stream))
                Wire.FREE_STREAM -> {
                    val status = JNI.moonshineFreeStream(model, stream)
                    if (status == JNI.MOONSHINE_ERROR_NONE) stream = -1
                    reply.writeInt(status)
                }
                Wire.TRANSCRIBE -> {
                    val flag = if (data.readBoolean()) JNI.MOONSHINE_FLAG_FORCE_UPDATE else 0
                    val transcript = checkNotNull(JNI.moonshineTranscribeStream(model, stream, flag))
                    val lines = transcript.lines.filter { it.isNew || it.hasTextChanged || it.isComplete }
                    require(lines.size <= Wire.MAX_LINES)
                    reply.writeInt(lines.size)
                    for (line in lines) {
                        reply.writeLong(line.id)
                        reply.writeBoolean(line.isNew)
                        reply.writeBoolean(line.hasTextChanged)
                        reply.writeBoolean(line.isComplete)
                        reply.writeString(line.text.orEmpty())
                        val words = line.words.orEmpty()
                        require(words.size <= Wire.MAX_WORDS)
                        reply.writeInt(words.size)
                        for (word in words) {
                            reply.writeString(word.word.orEmpty())
                            reply.writeFloat(word.start)
                            reply.writeFloat(word.end)
                        }
                        check(reply.dataSize() <= Wire.MAX_TRANSCRIPT_BYTES)
                    }
                }
                else -> throw IllegalArgumentException("Unknown listening operation")
            }
        }

        override fun binderDied() {
            runCatching { speech?.cancel() }
            close()
        }

        @Synchronized
        fun close() {
            if (closed) return
            closed = true
            runCatching { token.unlinkToDeath(this, 0) }
            runCatching { speech?.close() }
            speech = null
            runCatching { frontend?.close() }
            if (stream >= 0) runCatching { JNI.moonshineFreeStream(model, stream) }
            if (model >= 0) runCatching { JNI.moonshineFreeTranscriber(model) }
            directory?.deleteRecursively()
            sessions.remove(this)
            slots.release()
        }
    }
}

private fun Parcel.checkProtocol() {
    enforceInterface(Wire.DESCRIPTOR)
    require(PluginProtocol.acceptsProtocol(readInt()))
}

/** A bounded private staging area is required because Moonshine opens files by basename. */
private fun Parcel.receiveFiles(root: File, names: List<String>): List<String> {
    var remaining = Wire.MAX_MODEL_BYTES
    val buffer = ByteArray(64 * 1024)
    return names.map { name ->
        val target = File(root, name)
        val descriptor = requireNotNull(readTypedObject(ParcelFileDescriptor.CREATOR))
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val length = descriptor.statSize
            remaining = Wire.validateSize(length, remaining)
            target.outputStream().use { output ->
                var left = length
                while (left > 0) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    check(count > 0)
                    output.write(buffer, 0, count)
                    left -= count
                }
            }
        }
        target.absolutePath
    }
}
