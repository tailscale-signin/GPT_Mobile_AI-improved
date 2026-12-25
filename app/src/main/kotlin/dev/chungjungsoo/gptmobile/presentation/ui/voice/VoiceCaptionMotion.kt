package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** Settled typography and the entering/leaving edge are functions of the same continuous position. */
internal fun captionLineScale(distance: Float): Float = 2f - abs(distance).coerceAtMost(2f) * .5f

internal fun captionLineAlpha(distance: Float): Float = when (val offset = abs(distance)) {
    in 0f..2f -> 1f - offset * .25f
    else -> (2.5f - offset).coerceIn(0f, .5f)
}

/** Continuous leading covers the scale kink's maximum 1/16-line spacing deficit without a velocity discontinuity. */
internal fun captionLineDisplacement(distance: Float): Float {
    val offset = abs(distance)
    val integratedScale = if (offset <= 2f) 2f * offset - .25f * offset * offset else offset + 1f
    val magnitude = integratedScale + offset / 16f
    return if (distance < 0f) -magnitude else magnitude
}

internal data class VoiceCaptionMotionSample(val position: Float, val velocity: Float)

/** Live animation cannot use an expired audio observation as permission to keep moving. */
internal class VoiceCaptionAnimationLease(private val setPlaying: (Boolean, Long) -> Unit) {
    private var deadlineNanos: Long? = null
    private var lastFrameNanos: Long? = null

    fun observe(playing: Boolean, observedAtNanos: Long?, nowNanos: Long) {
        // A fresh callback may arrive after a UI stall. Settle the old lease first so
        // missed wall-clock time is not added to either the scroll or colour envelope.
        expire(nowNanos)
        deadlineNanos = if (playing) observedAtNanos?.plus(VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS) else null
        val deadline = deadlineNanos
        when {
            !playing -> pauseAt(observedAtNanos ?: nowNanos, nowNanos)
            deadline != null && nowNanos >= deadline -> pauseAt(deadline, nowNanos)
            else -> setPlaying(true, nowNanos)
        }
    }

    fun frame(nowNanos: Long) {
        expire(nowNanos)
        lastFrameNanos = nowNanos
    }

    private fun expire(nowNanos: Long) {
        val deadline = deadlineNanos ?: return
        if (nowNanos >= deadline) pauseAt(deadline, nowNanos)
    }

    private fun pauseAt(boundaryNanos: Long, nowNanos: Long) {
        // A late pause cannot rewind a frame already presented to the reader.
        setPlaying(false, maxOf(lastFrameNanos ?: Long.MIN_VALUE, minOf(boundaryNanos, nowNanos)))
    }
}

/**
 * A cosmetic line transition. Pocket Sync never borrows a word's duration or the
 * previous transition's velocity; missed lines are placed directly, without a queue.
 */
internal class VoiceCaptionMotion(position: Float, private val fixedTransition: Boolean = false) {
    private var from = position
    private var velocity = 0f
    private var startedNanos = 0L
    private var durationNanos = 0.0
    private var pausedNanos: Long? = null
    var target: Float = position
        private set

    fun sample(nowNanos: Long): VoiceCaptionMotionSample {
        if (durationNanos == 0.0) return VoiceCaptionMotionSample(target, 0f)
        val elapsed = ((pausedNanos ?: nowNanos) - startedNanos).coerceAtLeast(0L)
        if (elapsed >= durationNanos) return VoiceCaptionMotionSample(target, 0f)
        val t = elapsed.toDouble() / durationNanos
        val seconds = durationNanos / 1_000_000_000.0
        val t2 = t * t
        val t3 = t2 * t
        val position = (2 * t3 - 3 * t2 + 1) * from + (t3 - 2 * t2 + t) * seconds * velocity + (-2 * t3 + 3 * t2) * target
        val speed = ((6 * t2 - 6 * t) * from + (3 * t2 - 4 * t + 1) * seconds * velocity + (-6 * t2 + 6 * t) * target) / seconds
        return VoiceCaptionMotionSample(position.toFloat(), speed.toFloat())
    }

    fun retarget(position: Float, nowNanos: Long, animate: Boolean, durationMs: Int = 320) {
        require(position.isFinite())
        if (!animate) {
            seek(position, nowNanos)
            return
        }
        if (position == target) return
        val current = sample(nowNanos)
        // A new adjacent line may arrive before the previous transition settles.
        // Only skip when the source target itself skipped lines.
        if (fixedTransition && abs(position - target) > 1f) {
            seek(position, nowNanos)
            return
        }
        from = current.position
        velocity = if (fixedTransition) 0f else current.velocity
        target = position
        startedNanos = pausedNanos ?: nowNanos
        if (fixedTransition) {
            durationNanos = 140_000_000.0
            return
        }
        val requestedNanos = durationMs.coerceIn(60, 420) * 1_000_000.0
        val distance = position.toDouble() - current.position
        // With zero arrival velocity, a forward Hermite curve is monotonic when |v| * T <= 3 * |distance|.
        // Shorten the curve instead of changing its inherited velocity. Fractional nanoseconds avoid
        // rounding a very close target's duration above that bound while retaining continuity at t = 0.
        durationNanos = if (distance * current.velocity > 0.0) {
            minOf(requestedNanos, 3.0 * abs(distance) / abs(current.velocity.toDouble()) * 1_000_000_000.0)
        } else {
            requestedNanos
        }
    }

    /** A newer presentation clock can bring arrival forward without restarting a settled line. */
    fun refreshClock(nowNanos: Long, remainingWordMs: Int) {
        if (fixedTransition) return
        val now = pausedNanos ?: nowNanos
        val remaining = durationNanos - (now - startedNanos).coerceAtLeast(0)
        val requested = remainingWordMs.coerceIn(60, 420) * 1_000_000.0
        if (durationNanos == 0.0 || remaining <= 0.0 || requested >= remaining) return
        val current = sample(now)
        from = current.position
        velocity = current.velocity
        startedNanos = now
        val distance = target.toDouble() - current.position
        durationNanos = if (distance * current.velocity > 0.0) {
            minOf(requested, 3.0 * abs(distance) / abs(current.velocity.toDouble()) * 1_000_000_000.0)
        } else {
            requested
        }
    }

    fun seek(position: Float, nowNanos: Long) {
        require(position.isFinite())
        from = position
        target = position
        velocity = 0f
        durationNanos = 0.0
        startedNanos = pausedNanos ?: nowNanos
    }

    fun playing(playing: Boolean, nowNanos: Long) {
        if (!playing && pausedNanos == null) pausedNanos = nowNanos
        if (playing) {
            pausedNanos?.let { startedNanos += (nowNanos - it).coerceAtLeast(0) }
            pausedNanos = null
        }
    }

    /** Reflow changes the line number of a source anchor, never its position within the viewport. */
    fun reanchor(delta: Float) {
        from += delta
        target += delta
    }

    fun moving(nowNanos: Long): Boolean = pausedNanos == null && durationNanos > 0 && nowNanos - startedNanos < durationNanos
}

internal fun captionReflowPosition(previous: List<VoiceCaptionLine>, current: List<VoiceCaptionLine>, position: Float): Float {
    if (previous.isEmpty() || current.isEmpty()) return position.coerceAtLeast(0f)
    val index = floor(position).toInt().coerceIn(previous.indices)
    val fraction = (position - index).coerceIn(0f, 1f)
    return (current.lineForOffset(previous[index].start) + fraction).coerceIn(0f, current.lastIndex.toFloat())
}

internal data class VoiceCaptionHighlight(val range: IntRange, val active: Boolean, val colour: Float)

/** A snapshot replaces emphasis in one draw; there is no queue of historical words. */
internal fun captionReplyHighlights(active: IntRange?, phrase: IntRange?, completed: IntRange?, estimated: Boolean = false): List<VoiceCaptionHighlight> = when {
    active != null && estimated -> listOf(VoiceCaptionHighlight(active, false, .82f))
    active != null -> listOf(VoiceCaptionHighlight(active, true, 1f))
    phrase != null -> listOf(VoiceCaptionHighlight(phrase, false, .65f))
    completed != null -> listOf(VoiceCaptionHighlight(completed, false, .4f))
    else -> emptyList()
}

/** Fast speech and late UI observations must not spend another quarter second catching up. */
internal fun captionWordMotionDurationMs(startFrame: Long, endFrame: Long, presentedFrame: Long, sampleRate: Int): Int {
    if (sampleRate <= 0 || startFrame < 0 || endFrame <= startFrame) return 320
    val remaining = (endFrame - maxOf(startFrame, presentedFrame)).coerceAtLeast(0)
    return (remaining * 1_000 / sampleRate).coerceIn(60, 420).toInt()
}

/** Colour envelopes are cosmetic. Only the exact current speech range owns bold emphasis. */
internal class VoiceCaptionHighlights {
    private data class Envelope(val range: IntRange, var onset: Long, val attack: Long, val tail: Long, var release: Long? = null)
    private val envelopes = linkedMapOf<IntRange, Envelope>()
    private var active: IntRange? = null
    private var animated = true
    private var pausedNanos: Long? = null

    fun update(range: IntRange?, onsetNanos: Long, nowNanos: Long, animate: Boolean, wordDurationNanos: Long? = null) {
        val now = pausedNanos ?: nowNanos
        val next = range?.takeUnless(IntRange::isEmpty)
        animated = animate
        val duration = wordDurationNanos?.takeIf { it > 0 }
        val attack = duration?.let { (it * .45).toLong().coerceIn(16_000_000L, ATTACK_NANOS) } ?: ATTACK_NANOS
        val tail = duration?.let { (it / 2).coerceIn(16_000_000L, RELEASE_NANOS) } ?: RELEASE_NANOS
        if (!animate) {
            envelopes.clear()
            active = next
            next?.let { envelopes[it] = Envelope(it, onsetNanos.coerceAtMost(now), attack, tail) }
            return
        }
        if (next != active) {
            active?.let { previous ->
                envelopes[previous]?.let { it.release = max(now, it.onset + it.attack) }
            }
            active = next
            next?.let { envelopes[it] = Envelope(it, onsetNanos.coerceAtMost(now), attack, tail) }
        }
        prune(now)
    }

    /** Retain the same bold owner and envelope; an observed clock never replays already shown colour. */
    fun refreshClock(range: IntRange?, onsetNanos: Long, nowNanos: Long) {
        if (range == null || range != active) return
        val envelope = envelopes[range] ?: return
        val now = pausedNanos ?: nowNanos
        val observedOnset = (onsetNanos - (nowNanos - now).coerceAtLeast(0)).coerceAtMost(now)
        envelope.onset = minOf(envelope.onset, observedOnset)
    }

    fun visible(nowNanos: Long): List<VoiceCaptionHighlight> = envelopes.values.mapNotNull {
        val now = pausedNanos ?: nowNanos
        val attack = if (animated) ((now - it.onset).toDouble() / it.attack).coerceIn(0.0, 1.0).toFloat() else 1f
        val release = it.release?.let { ended -> (1.0 - (now - ended).coerceAtLeast(0).toDouble() / it.tail).coerceIn(0.0, 1.0).toFloat() } ?: 1f
        val colour = attack * release
        if (it.range == active || colour > 0f) VoiceCaptionHighlight(it.range, it.range == active, colour) else null
    }

    fun animating(nowNanos: Long): Boolean = animated &&
        pausedNanos == null &&
        envelopes.values.any {
            nowNanos < it.onset + it.attack || it.release?.let { ended -> nowNanos < ended + it.tail } == true
        }

    fun playing(playing: Boolean, nowNanos: Long) {
        if (!playing && pausedNanos == null) pausedNanos = nowNanos
        if (playing) {
            pausedNanos?.let { paused ->
                val elapsed = (nowNanos - paused).coerceAtLeast(0)
                envelopes.values.forEach {
                    it.onset += elapsed
                    it.release = it.release?.plus(elapsed)
                }
            }
            pausedNanos = null
        }
    }

    private fun prune(nowNanos: Long) {
        envelopes.entries.removeAll { (_, value) -> value.release?.let { nowNanos >= it + value.tail } == true }
        // Even an unusually dense callback burst cannot retain an unbounded transcript.
        while (envelopes.size > 12) envelopes.remove(envelopes.keys.first { it != active })
    }

    companion object {
        const val ATTACK_NANOS = 250_000_000L
        const val RELEASE_NANOS = 120_000_000L
    }
}

/** Interpolate only inside measured, buffered word audio. A UI frame cannot invent future speech. */
internal fun captionWordOnsetNanos(startFrame: Long, endFrame: Long, presentedFrame: Long, bufferedEndFrame: Long, sampleRate: Int, observedAtNanos: Long, nowNanos: Long, playing: Boolean): Long {
    if (sampleRate <= 0 || startFrame < 0 || endFrame <= startFrame || observedAtNanos <= 0) return nowNanos
    val available = minOf(endFrame, bufferedEndFrame).coerceAtLeast(startFrame)
    val elapsed = if (playing) (nowNanos - observedAtNanos).coerceIn(0, VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS) else 0L
    val extraFrames = elapsed * sampleRate / 1_000_000_000L
    val presented = (presentedFrame.coerceAtLeast(0) + extraFrames).coerceIn(startFrame, available)
    return nowNanos - (presented - startFrame) * 1_000_000_000L / sampleRate
}
