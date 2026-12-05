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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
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
    private lateinit var coordinator: BenchmarkExecutionCoordinator
    private lateinit var service: BenchmarkForegroundService
    private lateinit var job: Job

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = mockk<BenchmarkStore>(relaxed = true) {
            every { batches } returns MutableStateFlow(emptyList())
            coEvery { batch(any()) } returns null
        }
        coordinator = spyk(BenchmarkExecutionCoordinator(context, store))
        job = requireNotNull(coordinator.launch("current") { awaitCancellation() })
        service = Robolectric.buildService(BenchmarkForegroundService::class.java).get()
        service.coordinatorProvider = Lazy { coordinator }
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
        verify(exactly = 1) { coordinator.serviceReady("previous") }
        verify(exactly = 0) { coordinator.serviceUnavailable(any(), any()) }
    }

    @Test fun aLatePromotionFailureKeepsItsOriginalSessionAndCannotStopTheCurrentService() = runBlocking {
        service.onStartCommand(start("current"), 0, 1)
        mockkStatic(ServiceCompat::class)
        every { ServiceCompat.startForeground(any(), any(), any(), any()) } throws IllegalStateException("Notification rejected")

        service.onStartCommand(start("previous"), 0, 2)

        verify(exactly = 1) { coordinator.serviceUnavailable(any(), "previous") }
        verify(exactly = 0) { coordinator.serviceUnavailable(any(), "current") }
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

        verify(exactly = 1) { coordinator.serviceUnavailable(any(), "current") }
        assertTrue(shadowOf(service).isStoppedBySelf)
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

    private fun start(id: String) = Intent(RuntimeEnvironment.getApplication(), BenchmarkForegroundService::class.java)
        .putExtra(BenchmarkForegroundService.EXTRA_SESSION_ID, id)
}
