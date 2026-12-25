package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class VoiceInterruptionStatus { OFF, STARTING, READY, DETECTED, UNAVAILABLE }
internal data class VoicePreRoll(val samples: FloatArray, val capturedNanos: Long)

internal interface VoiceInterruptionInput {
    val interruptionState: StateFlow<VoiceInterruptionStatus>
    fun startInterruptionMonitoring(outputLevel: () -> Float?, interrupted: () -> Unit)
    fun stopInterruptionMonitoring()
    fun afterInterruptionStopped(released: () -> Unit) {
        stopInterruptionMonitoring()
        released()
    }

    /** Native monitors must report uncertainty instead of leaving capture admission suspended. */
    fun stopInterruptionMonitoring(timeoutMs: Long, released: (Boolean) -> Unit) = afterInterruptionStopped { released(true) }
}

/** Sustained speech-like activity on an echo-cancelled input, not a single level spike. */
internal class VoiceInterruptionDetector {
    private var observedMillis = 0L
    private var candidateMillis = 0L
    private var noise = .003f

    fun observe(samples: FloatArray, outputLevel: Float?): Boolean {
        if (samples.isEmpty()) return false
        val millis = samples.size * 1000L / 16_000
        val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
        val crossings = (1 until samples.size).count { (samples[it - 1] >= 0) != (samples[it] >= 0) }.toFloat() / samples.size
        val floor = maxOf(.009f, noise * 3.2f, (outputLevel ?: 0f).coerceIn(0f, 1f) * .12f)
        val speech = rms > floor && crossings in .008f..0.42f
        observedMillis += millis
        if (!speech) noise = (noise * .96f + rms.coerceAtMost(.02f) * .04f).coerceIn(.001f, .02f)
        // Allow the platform AEC to settle when the output route starts.
        if (observedMillis < 240) return false
        candidateMillis = if (speech) candidateMillis + millis else (candidateMillis - millis * 2).coerceAtLeast(0)
        return candidateMillis >= 200
    }
}

/** Microphone-only monitor: never creates an ASR model while synthesis owns native work. */
internal class VoiceInterruptionMonitor(
    context: Context,
    private val leaseId: () -> String = { "voice-interruption:${UUID.randomUUID()}" },
    ownsCommunicationRoute: () -> Boolean = { false },
    private val captureFactory: () -> LocalVoiceCapture = { AndroidVoiceCapture(context.applicationContext, allowPlayback = true, ownsCommunicationRoute = ownsCommunicationRoute) }
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "VoiceInterruption").apply { isDaemon = true } }
    private val generation = AtomicLong()
    private val closed = AtomicBoolean()
    private val releaseUnconfirmed = AtomicBoolean()
    private val mutableState = MutableStateFlow(VoiceInterruptionStatus.OFF)
    val state: StateFlow<VoiceInterruptionStatus> = mutableState.asStateFlow()
    val retirementUnconfirmed: Boolean get() = releaseUnconfirmed.get()
    val isRetired: Boolean get() = closed.get() && worker.isTerminated && !retirementUnconfirmed

    /** Call off main; requesting stop alone does not confirm recorder or microphone release. */
    fun awaitClosed(timeoutMs: Long): Boolean = closed.get() && worker.awaitTermination(timeoutMs.coerceAtLeast(0), TimeUnit.MILLISECONDS) && isRetired

    @Volatile private var capture: LocalVoiceCapture? = null

    @Volatile private var activeLease: String? = null

    fun start(outputLevel: () -> Float?, interrupted: (List<VoicePreRoll>) -> Unit) {
        if (closed.get() || retirementUnconfirmed) return
        stop()
        val ticket = generation.incrementAndGet()
        mutableState.value = VoiceInterruptionStatus.STARTING
        try {
            worker.execute {
                val lease = leaseId()
                var detected: List<VoicePreRoll>? = null
                val leadIn = ArrayDeque<VoicePreRoll>()
                var current: LocalVoiceCapture? = null
                var acquired = false
                try {
                    // Recognition can have delivered its final text just before its final
                    // native cleanup. Only microphone ownership is needed by this monitor.
                    repeat(20) {
                        if (acquired || closed.get() || retirementUnconfirmed || generation.get() != ticket) return@repeat
                        acquired = VoiceMicrophoneLease.acquireObserved(
                            lease,
                            VoiceMicrophoneLease.OwnerKind.INTERRUPTION_MONITOR,
                            ticket,
                            VoiceMicrophoneLease.CaptureIdentity(captureAttempt = ticket)
                        ).acquired
                        if (acquired) activeLease = lease
                        if (!acquired) Thread.sleep(25)
                    }
                    if (!acquired || closed.get() || retirementUnconfirmed || generation.get() != ticket) return@execute
                    current = captureFactory()
                    current.configure(40)
                    capture = current
                    if (closed.get() || generation.get() != ticket) return@execute
                    current.start()
                    if (closed.get() || generation.get() != ticket) return@execute
                    mutableState.value = VoiceInterruptionStatus.READY
                    val detector = VoiceInterruptionDetector()
                    var frames = 0
                    while (!closed.get() && generation.get() == ticket) {
                        val samples = current.read()
                        if (samples.isEmpty()) continue
                        leadIn.addLast(VoicePreRoll(samples, System.nanoTime()))
                        frames += samples.size
                        while (frames > 16_000 && leadIn.size > 1) {
                            val expired = leadIn.removeFirst().samples
                            frames -= expired.size
                            current.recycle(expired)
                        }
                        if (detector.observe(samples, outputLevel())) {
                            // Only the detected second of speech outlives this recorder.
                            detected = leadIn.map { it.copy(samples = it.samples.copyOf()) }
                            break
                        }
                    }
                } catch (_: Exception) {
                    if (generation.get() == ticket) mutableState.value = VoiceInterruptionStatus.UNAVAILABLE
                } finally {
                    if (acquired) VoiceMicrophoneLease.requestRelease(lease)
                    val released = current?.let { recorder ->
                        runCatching { for (chunk in leadIn) recorder.recycle(chunk.samples) }
                        runCatching { recorder.close() }.isSuccess
                    } ?: true
                    if (!released) {
                        // Keep the uncertain recorder and its lease quarantined. Another
                        // screen or model must not turn failed destruction into release.
                        capture = current
                        releaseUnconfirmed.set(true)
                        VoiceMicrophoneLease.releaseUnconfirmed(lease)
                        mutableState.value = VoiceInterruptionStatus.UNAVAILABLE
                    } else if (capture === current) {
                        capture = null
                    }
                    if (acquired && released) VoiceMicrophoneLease.release(lease)
                    if (released && activeLease == lease) activeLease = null
                    val speech = detected
                    if (speech != null && released) {
                        main.post {
                            if (!closed.get() && generation.get() == ticket) {
                                mutableState.value = VoiceInterruptionStatus.DETECTED
                                interrupted(speech)
                            }
                        }
                    } else if (generation.get() == ticket && mutableState.value != VoiceInterruptionStatus.UNAVAILABLE) {
                        mutableState.value = VoiceInterruptionStatus.OFF
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            mutableState.value = VoiceInterruptionStatus.OFF
        }
    }

    fun stop(released: (() -> Unit)? = null) {
        generation.incrementAndGet()
        activeLease?.let(VoiceMicrophoneLease::requestRelease)
        runCatching { capture?.stop() }
        mutableState.value = if (retirementUnconfirmed) VoiceInterruptionStatus.UNAVAILABLE else VoiceInterruptionStatus.OFF
        if (released != null) {
            try {
                // A stop only unblocks AudioRecord. The single worker closes it and
                // returns its microphone lease before admitting the next recognizer.
                worker.execute { main.post { if (!retirementUnconfirmed) released() } }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                if (worker.isTerminated && !retirementUnconfirmed) main.post { released() }
            }
        }
    }

    fun stopCapture(timeoutMs: Long, released: (Boolean) -> Unit) {
        val budget = timeoutMs.coerceIn(0, VoiceCaptureHandoff.TIMEOUT_MILLIS)
        val started = System.nanoTime()
        val returned = AtomicBoolean()
        val completed = AtomicBoolean()
        fun complete(confirmed: Boolean) {
            if (completed.compareAndSet(false, true)) released(confirmed)
        }
        stop {
            returned.set(true)
            // The worker's acknowledgement can finish immediately; polling is only
            // for uncertainty and deadlines, never an added microphone-start delay.
            complete(System.nanoTime() - started <= TimeUnit.MILLISECONDS.toNanos(budget))
        }
        val remaining = (budget - TimeUnit.NANOSECONDS.toMillis((System.nanoTime() - started).coerceAtLeast(0))).coerceAtLeast(0)
        VoiceCaptureHandoff.awaitRelease(
            remaining,
            state = {
                when {
                    retirementUnconfirmed -> false
                    isRetired -> true
                    returned.get() -> true
                    else -> null
                }
            },
            schedule = { delay, check -> main.postDelayed({ check() }, delay) },
            released = ::complete
        )
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        worker.shutdown()
    }
}
