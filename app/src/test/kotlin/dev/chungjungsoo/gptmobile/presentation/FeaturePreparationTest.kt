package dev.chungjungsoo.gptmobile.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FeaturePreparationTest {
    @Test fun foregroundLaunchDefersScansButAnExplicitRequestNeverWaitsForDisplay() = runTest {
        val display = StartupDisplay()
        val coordinator = FeaturePreparationCoordinator(this) {}
        val actions = mutableListOf<StartupFeature>()
        coordinator.register(StartupFeature.LOCAL_MODELS) { actions += StartupFeature.LOCAL_MODELS }
        coordinator.register(StartupFeature.DOWNLOADS) {
            coordinator.await(StartupFeature.LOCAL_MODELS)
            actions += StartupFeature.DOWNLOADS
        }
        val launch = async {
            display.awaitIfVisible(true)
            coordinator.start()
        }
        runCurrent()
        assertTrue(actions.isEmpty())
        coordinator.await(StartupFeature.LOCAL_MODELS)
        assertEquals(listOf(StartupFeature.LOCAL_MODELS), actions)
        assertFalse(launch.isCompleted)
        display.onDrawn()
        launch.await()
        coordinator.await(StartupFeature.DOWNLOADS)
        assertEquals(listOf(StartupFeature.LOCAL_MODELS, StartupFeature.DOWNLOADS), actions)
    }

    @Test fun passiveStartupCannotRetryAnEarlyConsumerFailure() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val coordinator = FeaturePreparationCoordinator(scope) {}
            var attempts = 0
            coordinator.register(StartupFeature.LOCAL_MODELS) { if (++attempts == 1) error("early failure") }
            assertTrue(runCatching { coordinator.await(StartupFeature.LOCAL_MODELS) }.isFailure)
            coordinator.start()
            runCurrent()
            assertEquals(1, attempts)
            assertEquals(PreparationStatus.FAILED, coordinator.states.value.single().status)
            coordinator.retry(StartupFeature.LOCAL_MODELS)
            coordinator.await(StartupFeature.LOCAL_MODELS)
            assertEquals(2, attempts)
        } finally {
            scope.cancel()
        }
    }

    @Test fun coreCompletesBeforeSlowFeatureAndFeatureConsumerWaits() = runTest {
        val core = CompletableDeferred<Unit>()
        val local = CompletableDeferred<Unit>()
        val coordinator = FeaturePreparationCoordinator(this) { core.await() }
        var workStarted = false
        coordinator.register(StartupFeature.LOCAL_MODELS) {
            workStarted = true
            local.await()
        }
        coordinator.start()
        val consumer = async { coordinator.await(StartupFeature.LOCAL_MODELS) }
        runCurrent()
        assertFalse(workStarted)
        core.complete(Unit)
        runCurrent()
        assertTrue(core.isCompleted)
        assertTrue(workStarted)
        assertFalse(consumer.isCompleted)
        assertEquals(PreparationStatus.PREPARING, coordinator.states.value.single().status)
        local.complete(Unit)
        consumer.await()
        assertEquals(PreparationStatus.READY, coordinator.states.value.single().status)
    }

    @Test fun featureFailureIsIsolatedAndRetryClicksHaveOneOwner() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val coordinator = FeaturePreparationCoordinator(scope) {}
        var attempts = 0
        coordinator.register(StartupFeature.LOCAL_MODELS) { if (++attempts == 1) error("private/path") }
        coordinator.register(StartupFeature.DOWNLOADS) {}
        coordinator.start()
        assertTrue(runCatching { coordinator.await(StartupFeature.LOCAL_MODELS) }.isFailure)
        coordinator.await(StartupFeature.DOWNLOADS)
        assertEquals(PreparationStatus.READY, coordinator.states.value.last().status)
        assertEquals("IllegalStateException", coordinator.states.value.first().failure)
        coordinator.retry(StartupFeature.LOCAL_MODELS)
        coordinator.retry(StartupFeature.LOCAL_MODELS)
        coordinator.await(StartupFeature.LOCAL_MODELS)
        assertEquals(2, attempts)
        assertTrue(coordinator.states.value.all { it.status == PreparationStatus.READY })
        scope.cancel()
    }
}
