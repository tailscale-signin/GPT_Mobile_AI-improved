package dev.chungjungsoo.gptmobile.data.voice

import android.os.Looper
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceInterruptionMonitorTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun recognizerRetirementWaitsForTheInterruptionRecorderToClose() {
        val capture = RetiringCapture()
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) { capture }
        val worker = Executors.newSingleThreadExecutor()
        val recognizer = recognizer(monitor, worker)
        try {
            recognizer.startInterruptionMonitoring({ null }) { error("Retired monitor must not publish speech") }
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            recognizer.close()
            assertTrue(capture.closing.await(3, TimeUnit.SECONDS))
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
            assertFalse(recognizer.isRetired)
            assertFalse(recognizer.awaitClosed(0))
            assertFalse(monitor.isRetired)
            assertFalse(VoiceMicrophoneLease.acquire("monitor-retirement-probe"))
            capture.releaseClose.countDown()
            assertTrue(recognizer.awaitClosed(3000))
            assertTrue(recognizer.isRetired)
            assertTrue(monitor.isRetired)
            assertEquals(1, capture.closes.get())
            assertTrue(VoiceMicrophoneLease.acquire("monitor-retirement-probe"))
        } finally {
            capture.releaseClose.countDown()
            recognizer.close()
            assertTrue(recognizer.awaitClosed(3000))
            VoiceMicrophoneLease.release("monitor-retirement-probe")
        }
    }

    @Test fun modelSelectionCannotReplaceAnOwnerWhileItsInterruptionMonitorRetires() {
        val capture = RetiringCapture()
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) { capture }
        val workers = mutableListOf<java.util.concurrent.ExecutorService>()
        var created = 0
        var permissionChecks = 0
        val directory = files.newFolder()
        val controller = StreamingVoiceRecognizer(
            RuntimeEnvironment.getApplication(),
            RecognitionModelRegistry(directory, LocalVoiceModelStore(File(directory, "legacy"))),
            create = { _, _, _ ->
                val worker = Executors.newSingleThreadExecutor().also(workers::add)
                created++
                recognizer(if (created == 1) monitor else null, worker) { permissionChecks++ }
            }
        ).apply { languageTag = "en-US" }
        val failures = mutableListOf<String>()
        val listener = object : VoiceAudio.Listener {
            override fun ready() = Unit
            override fun level(value: Float) = Unit
            override fun partial(text: String) = Unit
            override fun final(text: String) = Unit
            override fun error(message: String) = Unit
            override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
                failures += code
            }
        }
        try {
            controller.startInterruptionMonitoring({ null }) { error("Retired monitor must not publish speech") }
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            controller.configure(VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_SMALL))
            assertTrue(capture.closing.await(3, TimeUnit.SECONDS))
            assertTrue(workers.single().awaitTermination(3, TimeUnit.SECONDS))
            controller.listen(listener)
            assertEquals(listOf("VOICE_RECOGNIZER_RETIRING"), failures)
            assertEquals(1, created)
            assertEquals(0, permissionChecks)
            assertFalse(VoiceMicrophoneLease.acquire("selection-retirement-probe"))
            capture.releaseClose.countDown()
            assertTrue(monitor.awaitClosed(3000))
            // Explicit retry can now enter the selected recognizer. Its injected
            // denied permission prevents any model or physical recorder from starting.
            controller.listen(listener)
            assertEquals(listOf("VOICE_RECOGNIZER_RETIRING", "VOICE_MICROPHONE_PERMISSION_REQUIRED"), failures)
            assertEquals(2, created)
            assertEquals(1, permissionChecks)
            assertTrue(VoiceMicrophoneLease.acquire("selection-retirement-probe"))
        } finally {
            capture.releaseClose.countDown()
            controller.close()
            assertTrue(controller.awaitClosed(3000))
            assertTrue(monitor.awaitClosed(3000))
            VoiceMicrophoneLease.release("selection-retirement-probe")
        }
    }

    @Test fun failedMonitorDestructionKeepsItsLeaseAndNeverAcknowledgesRelease() {
        assertFailedDestructionRetainsOwnership(failConfigure = false)
    }

    @Test fun aStalledMonitorStopTimesOutOnceWithoutReturningItsLeaseOrRevivingCapture() {
        val capture = RetiringCapture()
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) { capture }
        val results = mutableListOf<Boolean>()
        try {
            monitor.start({ null }) { error("Stopped monitor must not publish speech") }
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            monitor.stopCapture(VoiceCaptureHandoff.TIMEOUT_MILLIS, results::add)
            assertTrue(capture.closing.await(3, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            assertEquals(listOf(false), results)
            assertFalse(VoiceMicrophoneLease.acquire("stalled-monitor-probe"))
            capture.releaseClose.countDown()
            monitor.close()
            assertTrue(monitor.awaitClosed(3000))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            assertEquals(listOf(false), results)
            assertTrue(VoiceMicrophoneLease.acquire("stalled-monitor-probe"))
        } finally {
            capture.releaseClose.countDown()
            monitor.close()
            assertTrue(monitor.awaitClosed(3000))
            VoiceMicrophoneLease.release("stalled-monitor-probe")
        }
    }

    @Test fun confirmedMonitorReleaseIsDeliveredWithoutWaitingForThePollInterval() {
        val capture = RetiringCapture().apply { releaseClose.countDown() }
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) { capture }
        val results = mutableListOf<Boolean>()
        try {
            monitor.start({ null }) { error("Stopped monitor must not publish speech") }
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            monitor.stopCapture(8000, results::add)
            monitor.close()
            assertTrue(monitor.awaitClosed(3000))
            // Run the posted worker acknowledgement, without advancing the 100 ms timer.
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(true), results)
            val alreadyClosed = mutableListOf<Boolean>()
            monitor.stopCapture(0, alreadyClosed::add)
            assertEquals(listOf(true), alreadyClosed)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            assertEquals(listOf(true), results)
            assertEquals(listOf(true), alreadyClosed)
        } finally {
            monitor.close()
            assertTrue(monitor.awaitClosed(3000))
        }
    }

    @Test fun failedPreparationAlsoRetainsTheRecorderWhenDestructionCannotBeConfirmed() {
        assertFailedDestructionRetainsOwnership(failConfigure = true)
    }

    private fun assertFailedDestructionRetainsOwnership(failConfigure: Boolean) {
        val lease = "failed-monitor-retirement"
        val capture = RetiringCapture(failClose = true, failConfigure = failConfigure)
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication(), leaseId = { lease }) { capture }
        val worker = Executors.newSingleThreadExecutor()
        val recognizer = recognizer(monitor, worker)
        var acknowledged = 0
        try {
            recognizer.startInterruptionMonitoring({ null }) { error("Failed monitor must not publish speech") }
            assertTrue((if (failConfigure) capture.closing else capture.started).await(3, TimeUnit.SECONDS))
            monitor.stop { acknowledged++ }
            assertTrue(capture.closing.await(3, TimeUnit.SECONDS))
            capture.releaseClose.countDown()
            recognizer.close()
            assertFalse(recognizer.awaitClosed(3000))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(monitor.retirementUnconfirmed)
            assertTrue(recognizer.retirementUnconfirmed)
            assertFalse(recognizer.isRetired)
            assertEquals(VoiceInterruptionStatus.UNAVAILABLE, monitor.state.value)
            assertEquals(0, acknowledged)
            val confirmed = mutableListOf<Boolean>()
            monitor.stopCapture(8000, confirmed::add)
            assertEquals(listOf(false), confirmed)
            val previousStops = capture.stops.get()
            monitor.stop { acknowledged++ }
            assertEquals(previousStops + 1, capture.stops.get())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, acknowledged)
            assertFalse(VoiceMicrophoneLease.acquire("failed-monitor-probe"))
            val blocker = requireNotNull(VoiceMicrophoneLease.acquireObserved("failed-monitor-probe", VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, 7).blocker)
            assertEquals(VoiceMicrophoneLease.OwnerKind.INTERRUPTION_MONITOR, blocker.ownerKind)
            assertEquals(VoiceMicrophoneLease.ReleaseState.RELEASE_UNCONFIRMED, blocker.releaseState)
            assertEquals(7L, blocker.waiterGeneration)
            assertEquals(1, capture.closes.get())
        } finally {
            capture.releaseClose.countDown()
            recognizer.close()
            worker.awaitTermination(3, TimeUnit.SECONDS)
            monitor.awaitClosed(3000)
            // Test-only process isolation: production never clears an unconfirmed lease.
            VoiceMicrophoneLease.release(lease)
            VoiceMicrophoneLease.release("failed-monitor-probe")
        }
    }

    @Test fun stoppingDuringRecorderCreationNeverStartsTheRetiredMicrophone() {
        val creating = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val started = AtomicBoolean()
        val capture = object : LocalVoiceCapture {
            override fun start() = started.set(true)
            override fun read(): FloatArray = error("Retired microphone was read")
            override fun stop() = Unit
            override fun close() = closed.countDown()
        }
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) {
            creating.countDown()
            check(resume.await(3, TimeUnit.SECONDS))
            capture
        }
        try {
            monitor.start({ null }) { error("Retired microphone detected speech") }
            assertTrue(creating.await(3, TimeUnit.SECONDS))
            monitor.stop()
            resume.countDown()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertFalse(started.get())
            assertEquals(VoiceInterruptionStatus.OFF, monitor.state.value)
        } finally {
            resume.countDown()
            monitor.close()
        }
    }

    @Test fun monitoringReusesRecorderBuffersAndHandsOffOnlyTheLastSecondOfSpeech() {
        val closed = CountDownLatch(1)
        val available = ArrayDeque<FloatArray>()
        var allocated = 0
        var reads = 0
        val capture = object : LocalVoiceCapture {
            override fun start() = Unit
            override fun read(): FloatArray {
                val samples = available.removeFirstOrNull() ?: FloatArray(640).also { allocated++ }
                reads++
                if (reads > 100) {
                    for (i in samples.indices) samples[i] = if ((i / 16) % 2 == 0) .2f else -.2f
                }
                return samples
            }
            override fun recycle(samples: FloatArray) {
                samples.fill(0f)
                available.addLast(samples)
            }
            override fun stop() = Unit
            override fun close() = closed.countDown()
        }
        val monitor = VoiceInterruptionMonitor(RuntimeEnvironment.getApplication()) { capture }
        var speech: List<VoicePreRoll>? = null
        try {
            monitor.start({ null }) { speech = it }
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (speech == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertEquals(105, reads)
            assertEquals(26, allocated)
            assertEquals(allocated, available.size)
            val preRoll = requireNotNull(speech)
            assertEquals(16_000, preRoll.sumOf { it.samples.size })
            assertTrue(preRoll.take(20).all { chunk -> chunk.samples.all { it == 0f } })
            assertTrue(preRoll.takeLast(5).all { it.samples.first() == .2f && it.samples[16] == -.2f })
        } finally {
            monitor.close()
        }
    }

    private fun recognizer(monitor: VoiceInterruptionMonitor?, worker: java.util.concurrent.ExecutorService, permissionChecked: () -> Unit = {}) = MoonshineVoiceRecognizer(
        modelsReady = { error("Retirement tests must not acquire a model") },
        modelDirectory = { error("Retirement tests must not read a model") },
        releaseModel = { error("Retirement tests acquired no model") },
        hasPermission = {
            permissionChecked()
            false
        },
        post = { it() },
        schedule = { _, _ -> error("Retirement tests must not schedule capture") },
        decoderFactory = { error("Retirement tests must not create a decoder") },
        captureFactory = { error("Retirement tests must not create a recognizer recorder") },
        worker = worker,
        interruptionMonitor = monitor
    ).apply { languageTag = "en-US" }

    private class RetiringCapture(private val failClose: Boolean = false, private val failConfigure: Boolean = false) : LocalVoiceCapture {
        val started = CountDownLatch(1)
        private val stopped = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val closes = AtomicInteger()
        val stops = AtomicInteger()
        override fun configure(batchMs: Int) {
            if (failConfigure) error("Injected recorder configuration failure")
        }
        override fun start() = started.countDown()
        override fun read(): FloatArray {
            check(stopped.await(3, TimeUnit.SECONDS))
            return floatArrayOf()
        }
        override fun stop() {
            stops.incrementAndGet()
            stopped.countDown()
        }
        override fun close() {
            closing.countDown()
            check(releaseClose.await(3, TimeUnit.SECONDS))
            closes.incrementAndGet()
            if (failClose) error("Injected recorder close failure")
        }
    }
}
