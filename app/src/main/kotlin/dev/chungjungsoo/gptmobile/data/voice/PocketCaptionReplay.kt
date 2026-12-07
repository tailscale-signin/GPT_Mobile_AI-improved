package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A repeated phrase can use a measured word as soon as that word's exact PCM has been generated again. */
internal class PocketCaptionReplay : AutoCloseable {
    private data class Key(val textHash: ByteBuffer?, val language: String?, val speaker: Int, val speed: Float)
    internal data class Word(val cue: VoiceWordCue, val digest: ByteArray, val sourceHash: ByteArray?)

    private data class Entry(val attempt: Long, val words: MutableMap<Int, Word> = linkedMapOf())

    private val entries = LinkedHashMap<Key, Entry>(16, .75f, true)
    private var nextAttempt = 0L
    private var chat: Int? = null
    private var scope = 0L
    private val verifier = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(16), { job ->
        Thread(job, "PocketCaptionReplay").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    })

    fun begin(text: String?, language: String?, speaker: Int, speed: Float): Phrase? {
        if (text != null && text.length !in 1..PocketCaptionPolicy.MAX_INPUT_CHARACTERS) return null
        val privacy = ConversationPrivacyContext.capture()
        val key = Key(text?.let { ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))) }, language, speaker, speed)
        synchronized(entries) {
            if (chat != privacy?.chatId || privacy?.enabled == true) {
                entries.clear()
                scope++
                chat = privacy?.chatId
            }
            if (privacy?.enabled == true) return null
            val owner = scope
            val attempt = ++nextAttempt
            return Phrase(entries[key]?.words?.values.orEmpty().sortedBy { it.cue.startFrame }, text == null) { words ->
                synchronized(entries) {
                    if (scope == owner && !verifier.isShutdown) {
                        val existing = entries[key]
                        // Never compose one replay timeline out of different synthesis runs.
                        // Keep the old snapshot until the new run produces valid measurements,
                        // then reject late cache writes from all earlier runs of this key.
                        if (existing == null || existing.attempt <= attempt) {
                            val retained = existing?.takeIf { it.attempt == attempt } ?: Entry(attempt).also { entries[key] = it }
                            for (word in words) {
                                // Successive acoustic windows can disagree. Only retain a
                                // source-ordered, non-overlapping timeline within one run.
                                val conflicts = retained.words.values.filterNot { other ->
                                    precedes(other, word) || precedes(word, other)
                                }
                                if (retained.words.size - conflicts.size < PocketCaptionPolicy.MAX_RECOGNIZED_WORDS) {
                                    conflicts.forEach { retained.words.remove(it.cue.startByte) }
                                    retained.words[word.cue.startByte] = word
                                }
                            }
                            if (entries.size > 32) entries.remove(entries.keys.first())
                        }
                    }
                }
            }
        }
    }

    private fun precedes(first: Word, second: Word): Boolean =
        first.cue.endByte <= second.cue.startByte && first.cue.endFrame <= second.cue.startFrame

    internal inner class Phrase(private val previous: List<Word>, incremental: Boolean, private val store: (List<Word>) -> Unit) {
        private val source = if (incremental) ReplaySource() else null
        fun append(text: String) = source?.append(text)

        // All verifier state below is accessed by its single draining thread.
        private var index = 0
        private var nextFrame = 0L
        private var partial: MessageDigest? = null

        /** Called by the acoustic worker while it owns the complete window. No recordings or source text are cached. */
        fun remember(cues: List<VoiceWordCue>, base: Long, samples: FloatArray) {
            val words = cues.mapNotNull { cue ->
                val start = cue.startFrame - base
                val end = cue.endFrame - base
                if (start < 0 ||
                    end <= start ||
                    end > samples.size ||
                    cue.startByte < 0 ||
                    cue.endByte <= cue.startByte ||
                    cue.provenance !in setOf(VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT)
                ) {
                    return@mapNotNull null
                }
                val digest = MessageDigest.getInstance("SHA-256")
                digest.addSamples(samples, start.toInt(), end.toInt())
                val sourceHash = source?.hash(0, cue.endByte)
                if (source != null && sourceHash == null) return@mapNotNull null
                Word(cue, digest.digest(), sourceHash)
            }
            if (words.isNotEmpty()) store(words)
        }

        fun observe(start: Long, samples: FloatArray, current: () -> Boolean, publish: (VoiceWordCue) -> Unit) {
            if (previous.isEmpty() || samples.isEmpty() || samples.size > VoiceStreamFrames.MAX_CHUNK_FRAMES || start >= previous.last().cue.endFrame || !current()) return
            // VoicePcmChunk transfers immutable samples. Only the bounded verifier queue retains a reference.
            try {
                verifier.execute {
                    try {
                        if (current()) verify(start, samples) { cue -> if (current()) publish(cue) }
                    } catch (_: RuntimeException) {
                        // A retired stream or rejected UI update only drops this observation.
                        partial = null
                    } catch (_: OutOfMemoryError) {
                        partial = null
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Skip optional work under pressure. The next block invalidates any incomplete word.
            }
        }

        private fun verify(start: Long, pcm: FloatArray, publish: (VoiceWordCue) -> Unit) {
            val end = start + pcm.size
            if (start != nextFrame) partial = null
            nextFrame = end
            while (index < previous.size) {
                val word = previous[index]
                val cue = word.cue
                if (cue.startFrame >= end) break
                if (cue.endFrame > start && (partial != null || cue.startFrame >= start)) {
                    val digest = partial ?: MessageDigest.getInstance("SHA-256").also { partial = it }
                    digest.addSamples(pcm, (cue.startFrame - start).coerceAtLeast(0).toInt(), (minOf(cue.endFrame, end) - start).toInt())
                    if (end < cue.endFrame) break
                    if (digest.digest().contentEquals(word.digest) &&
                        (source == null || source.hash(0, cue.endByte)?.contentEquals(word.sourceHash) == true)
                    ) {
                        publish(cue)
                    }
                }
                partial = null
                index++
            }
        }
    }

    override fun close() {
        verifier.shutdown()
        synchronized(entries) {
            scope++
            entries.clear()
        }
    }

    private class ReplaySource : ByteArrayOutputStream() {
        private var truncated = false

        @Synchronized fun append(text: String) {
            if (truncated) return
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= VoiceIncrementalStreamLimits.MAX_INPUT_BYTES - count) write(bytes) else truncated = true
        }

        @Synchronized fun hash(start: Int, end: Int): ByteArray? {
            if (start < 0 || end <= start || end > count) return null
            return MessageDigest.getInstance("SHA-256").run {
                update(buf, start, end - start)
                digest()
            }
        }
    }

    private fun MessageDigest.addSamples(pcm: FloatArray, start: Int, end: Int) {
        val bytes = ByteArray(1024)
        var position = start
        while (position < end) {
            var used = 0
            while (used < bytes.size && position < end) {
                val bits = pcm[position++].toRawBits()
                for (shift in 0..24 step 8) bytes[used++] = (bits ushr shift).toByte()
            }
            update(bytes, 0, used)
        }
    }
}
