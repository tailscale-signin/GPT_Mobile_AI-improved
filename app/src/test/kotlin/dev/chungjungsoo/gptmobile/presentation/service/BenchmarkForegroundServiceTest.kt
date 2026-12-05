package dev.chungjungsoo.gptmobile.presentation.service

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.ServiceCompat
import dagger.Lazy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionCoordinator
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkProgress
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BenchmarkForegroundServiceTest {
    private lateinit var store: BenchmarkStore
    private lateinit var coordinator: BenchmarkExecutionCoordinator
    private lateinit var service: BenchmarkForegroundService
    private lateinit var job: Job
    private lateinit var currentStart: Intent

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        store = mockk<BenchmarkStore>(relaxed = true) {
            every { batches } returns MutableStateFlow(emptyList())
            coEvery { batch(any()) } returns null
        }
        coordinator = spyk(BenchmarkExecutionCoordinator(context, store))
        job = requireNotNull(coordinator.launch("current") { awaitCancellation() })
        currentStart = shadowOf(context).nextStartedService
        service = createService()
    }

    @After fun tearDown() = runBlocking {
        service.onDestroy()
        coordinator.cancel(id = "current")
        withTimeout(5000) {
            job.join()
            coordinator.sessionId.first { it == null }
        }
        unmockkStatic(ServiceCompat::class)
        Dispatchers.resetMain()
    }

    @Test fun aLateStartKeepsTheCurrentNotificationAndCannotStopItsService() {
        service.onStartCommand(start("current"), 0, 1)
        service.onStartCommand(start("previous"), 0, 2)

        val notification = shadowOf(service).lastForegroundNotification
        val stop = shadowOf(notification.actions.single().actionIntent).savedIntent
        assertEquals("current", stop.getStringExtra(BenchmarkForegroundService.EXTRA_SESSION_ID))
        assertFalse(shadowOf(service).isStoppedBySelf)
        verify(exactly = 1) { coordinator.serviceReady("previous", any()) }
        verify(exactly = 0) { coordinator.serviceUnavailable(any(), any(), any()) }
    }

    @Test fun aLatePromotionFailureKeepsItsOriginalSessionAndCannotStopTheCurrentService() = runBlocking {
        service.onStartCommand(start("current"), 0, 1)
        mockkStatic(ServiceCompat::class)
        every { ServiceCompat.startForeground(any(), any(), any(), any()) } throws IllegalStateException("Notification rejected")

        service.onStartCommand(start("previous"), 0, 2)

        verify(exactly = 1) { coordinator.serviceUnavailable(any(), "previous", any()) }
        verify(exactly = 0) { coordinator.serviceUnavailable(any(), "current", any()) }
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertNull(withTimeoutOrNull(500) { job.join() })
        assertTrue(job.isActive)
        assertNull(coordinator.errorMutable.value)
        coordinator.progressMutable.value = BenchmarkProgress("Current", "Still running", 1, 3)
        val manager = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)
        val notification = shadowOf(manager).getNotification(BenchmarkForegroundService.NOTIFICATION_ID)
        assertEquals("Current · Still running · 1/3", notification.extras.getCharSequence(Notification.EXTRA_TEXT))
    }

    @Test fun theCurrentPromotionFailureStillStopsItsOwnService() {
        mockkStatic(ServiceCompat::class)
        every { ServiceCompat.startForeground(any(), any(), any(), any()) } throws IllegalStateException("Notification rejected")

        service.onStartCommand(start("current"), 0, 1)

        verify(exactly = 1) { coordinator.serviceUnavailable(any(), "current", any()) }
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun aPromotionFailureStillStopsWhenItsOwnerRetiresDuringTheStopDecision() {
        val releaseCancellation = CompletableDeferred<Unit>()
        coEvery { store.batch("current") } coAnswers {
            releaseCancellation.await()
            null
        }
        val observedSession = coordinator.sessionId
        every { coordinator.sessionId } returns object : StateFlow<String?> by observedSession {
            override val value: String?
                get() {
                    val beforeRetirement = observedSession.value
                    // Retirement can interleave only outside the coordinator monitor.
                    if (!Thread.holdsLock(coordinator)) {
                        releaseCancellation.complete(Unit)
                        runBlocking {
                            withTimeout(5000) {
                                job.join()
                                observedSession.first { it == null }
                            }
                        }
                    }
                    return beforeRetirement
                }
        }
        mockkStatic(ServiceCompat::class)
        every { ServiceCompat.startForeground(any(), any(), any(), any()) } throws IllegalStateException("Notification rejected")

        try {
            service.onStartCommand(start("current"), 0, 1)

            verify(exactly = 1) { coordinator.serviceUnavailable(any(), "current", any()) }
            assertTrue("Retirement between separate ownership observations must not strand the service", shadowOf(service).isStoppedBySelf)
        } finally {
            releaseCancellation.complete(Unit)
        }
    }

    @Test fun aLateStartWithNoCurrentBenchmarkIsPromotedThenStopped() = runBlocking {
        coordinator.cancel(id = "current")
        withTimeout(5000) {
            job.join()
            coordinator.sessionId.first { it == null }
        }

        service.onStartCommand(start("previous"), 0, 1)

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(BenchmarkForegroundService.NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
    }

    @Test fun anEarlierStartCannotAcknowledgeTheNextExecutionOfTheSameBatch() = runBlocking {
        val oldStart = start("current")
        val entered = CompletableDeferred<Unit>()
        restartSameBatch {
            entered.complete(Unit)
            awaitCancellation()
        }

        service.onStartCommand(oldStart, 0, 1)

        assertNull("A prior execution acknowledged the resumed worker", withTimeoutOrNull(300) { entered.await() })
        service.onStartCommand(start("current"), 0, 2)
        withTimeout(5000) { entered.await() }
        assertTrue(job.isActive)
    }

    @Test fun anEarlierPromotionFailureCannotCancelTheNextExecutionOfTheSameBatch() = runBlocking {
        val oldStart = start("current")
        restartSameBatch { awaitCancellation() }
        service.onStartCommand(start("current"), 0, 1)
        mockkStatic(ServiceCompat::class)
        every { ServiceCompat.startForeground(any(), any(), any(), any()) } throws IllegalStateException("Notification rejected")

        service.onStartCommand(oldStart, 0, 2)

        assertFalse("A prior execution stopped the resumed service", shadowOf(service).isStoppedBySelf)
        assertNull("A prior execution cancelled the resumed worker", withTimeoutOrNull(300) { job.join() })
        assertTrue(job.isActive)
        assertNull(coordinator.errorMutable.value)
    }

    @Test fun anEarlierNotificationCannotStopTheNextExecutionOfTheSameBatch() = runBlocking {
        service.onStartCommand(start("current"), 0, 1)
        val oldStop = shadowOf(service).lastForegroundNotification.actions.single().actionIntent
        restartSameBatch { awaitCancellation() }
        service.onStartCommand(start("current"), 0, 2)

        val oldControl = shadowOf(oldStop).savedIntent
        service.onStartCommand(Intent(oldControl).setAction(BenchmarkForegroundService.ACTION_SKIP), 0, 3)
        verify(exactly = 0) { coordinator.skipProfile(any()) }
        service.onStartCommand(oldControl, 0, 4)

        assertNull("A prior notification cancelled the resumed worker", withTimeoutOrNull(300) { job.join() })
        assertTrue(job.isActive)
        val currentStop = shadowOf(service).lastForegroundNotification.actions.single().actionIntent
        val currentControl = shadowOf(currentStop).savedIntent
        service.onStartCommand(Intent(currentControl).setAction(BenchmarkForegroundService.ACTION_SKIP), 0, 5)
        verify(exactly = 1) { coordinator.skipProfile("current") }
        service.onStartCommand(currentControl, 0, 6)
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
    }

    @Test fun anEarlierServiceTimeoutCannotCancelTheNextExecutionOfTheSameBatch() = runBlocking {
        service.onStartCommand(start("current"), 0, 1)
        val previousService = service
        restartSameBatch { awaitCancellation() }
        service = createService()
        service.onStartCommand(start("current"), 0, 2)

        previousService.onTimeout(1, 0)
        previousService.onDestroy()

        assertNull("A prior service timeout cancelled the resumed worker", withTimeoutOrNull(300) { job.join() })
        assertTrue(job.isActive)
        service.onTimeout(2, 0)
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
    }

    @Test fun aServiceDeliveryWithoutExecutionIdentityCannotAcknowledgeOrStopCurrentWork() = runBlocking {
        val missingOwner = start("current").removeExecutionIdentity()
        service.onStartCommand(missingOwner, 0, 1)
        verify(exactly = 1) { coordinator.serviceReady("current", null) }
        assertFalse(shadowOf(service).isStoppedBySelf)
        service.onStartCommand(start("current"), 0, 2)
        service.onStartCommand(Intent(missingOwner).setAction(BenchmarkForegroundService.ACTION_SKIP), 0, 3)
        service.onStartCommand(Intent(missingOwner).setAction(BenchmarkForegroundService.ACTION_STOP), 0, 4)
        assertNull(withTimeoutOrNull(300) { job.join() })
        verify(exactly = 0) { coordinator.skipProfile(any()) }
        verify(exactly = 0) { coordinator.cancel(any(), any(), any()) }
        assertTrue(job.isActive)
    }

    private fun Intent.removeExecutionIdentity() = apply { removeExtra(BenchmarkForegroundService.EXTRA_EXECUTION_ID) }

    private suspend fun restartSameBatch(block: suspend () -> Unit) {
        job.cancel()
        withTimeout(5000) {
            job.join()
            coordinator.sessionId.first { it == null }
        }
        job = requireNotNull(coordinator.launch("current", block = block))
        currentStart = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
    }

    private fun createService() = Robolectric.buildService(BenchmarkForegroundService::class.java).get().also {
        it.coordinatorProvider = Lazy { coordinator }
    }

    private fun start(id: String) = Intent(currentStart).putExtra(BenchmarkForegroundService.EXTRA_SESSION_ID, id)
}
