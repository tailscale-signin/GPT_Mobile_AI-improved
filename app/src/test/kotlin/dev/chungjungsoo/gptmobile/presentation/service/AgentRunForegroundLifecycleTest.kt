package dev.chungjungsoo.gptmobile.presentation.service

import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import dagger.Lazy
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AgentRunForegroundLifecycleTest {
    private val activeRuns = MutableStateFlow<Map<String, ActiveAgentRun>>(emptyMap())
    private val coordinator = mockk<AgentRunCoordinator>(relaxed = true).also {
        every { it.activeRuns } returns activeRuns
    }

    private fun service(): AgentRunForegroundService =
        Robolectric.buildService(AgentRunForegroundService::class.java).get().apply {
            // Exercise the lifecycle callback without starting Hilt or a process
            // observer. The Android Service methods still use Robolectric.
            coordinatorProvider = Lazy { coordinator }
        }

    @Test fun platformTimeoutInterruptsObservationWithoutIssuingUserCancellation() {
        service().onTimeout(7, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        verify(exactly = 1) { coordinator.interruptAll() }
        verify(exactly = 0) { coordinator.cancelAll() }
    }

    @Test fun serviceDestructionDoesNotCancelAcceptedGatewayWork() {
        service().onDestroy()

        verify(exactly = 0) { coordinator.cancelAll() }
        verify(exactly = 0) { coordinator.interruptAll() }
    }

    @Test fun longRunKeepsTheProcessorAwakePastTheFirstHourAndAnIdleServiceDoesNot() {
        val service = service()
        service.onStartCommand(null, 0, 1)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)

        activeRuns.value = mapOf("run" to mockk(relaxed = true))
        val looper = shadowOf(Looper.getMainLooper())
        repeat(5) { looper.idleFor(AgentRunForegroundService.WAKELOCK_RENEWAL_MS, TimeUnit.MILLISECONDS) }
        assertTrue("A run of two and a half hours must stay awake", lock.isHeld)

        activeRuns.value = emptyMap()
        service.onDestroy()
        assertFalse(lock.isHeld)
    }

    @Test fun workStartedAfterCancelAllReportsItsOwnCompletion() {
        val service = service()
        service.onStartCommand(Intent().setAction(AgentRunForegroundService.ACTION_CANCEL_ALL), 0, 1)
        assertEquals("USER_CANCEL_ALL", service.stopReason())

        service.onStartCommand(null, 0, 2)
        assertTrue(shouldNotifyAgentRunsCompleted(wasActive = true, isActive = false, isAppBackground = true, stopReason = service.stopReason()))
    }

    private fun AgentRunForegroundService.stopReason(): String? =
        AgentRunForegroundService::class.java.getDeclaredField("stopReason").apply { isAccessible = true }.get(this) as String?
}
