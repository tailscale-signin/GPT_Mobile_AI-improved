package dev.chungjungsoo.gptmobile.data.benchmark

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BenchmarkExecutionCoordinatorTest {
    private fun emptyStore() = mockk<BenchmarkStore>(relaxed = true) {
        every { batches } returns MutableStateFlow(emptyList())
        coEvery { batch(any()) } returns null
    }

    @Test fun stalledRecoveryReleasesTheLaunchWithoutStartingWorkAndAFreshRunCanRetry() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = emptyStore()
        val recoveryEntered = CompletableDeferred<Unit>()
        val releaseRecovery = CompletableDeferred<Unit>()
        val recoveryFinished = CompletableDeferred<Unit>()
        coEvery { store.markInterruptedRuns() } coAnswers {
            recoveryEntered.complete(Unit)
            releaseRecovery.await()
        }
        coEvery { store.recoverBatches() } coAnswers {
            recoveryFinished.complete(Unit)
            Unit
        }
        val coordinator = BenchmarkExecutionCoordinator(context, store)
        var preparations = 0
        var executions = 0
        try {
            withTimeout(5000) { recoveryEntered.await() }
            val first = requireNotNull(coordinator.launch("stalled-recovery", prepare = { preparations++ }) { executions++ })
            assertTrue(coordinator.serviceReady("stalled-recovery"))
            withTimeout(15_000) {
                first.join()
                coordinator.sessionId.first { it == null }
            }
            assertTrue(first.isCancelled)
            assertFalse(coordinator.isRunning)
            assertEquals(0, preparations)
            assertEquals(0, executions)
            assertFalse(recoveryFinished.isCompleted)
            assertTrue(coordinator.errorMutable.value.orEmpty().contains("recover saved results within 10 seconds"))
            assertEquals("FAILED", context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getString("status", null))

            releaseRecovery.complete(Unit)
            withTimeout(5000) { recoveryFinished.await() }
            val retry = requireNotNull(coordinator.launch("recovered-retry", prepare = { preparations++ }) { executions++ })
            assertTrue(coordinator.serviceReady("recovered-retry"))
            withTimeout(5000) {
                retry.join()
                coordinator.sessionId.first { it == null }
            }
            assertFalse(retry.isCancelled)
            assertEquals(1, preparations)
            assertEquals(1, executions)
            assertNull(coordinator.errorMutable.value)
        } finally {
            releaseRecovery.complete(Unit)
        }
    }

    @Test fun storageFailurePausesDurablyWithoutEscapingToTheProcessCrashHandler() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("benchmark_v2.db")
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = BenchmarkStore(context)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val escaped = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            if (failure is BenchmarkStorageFailure) escaped.set(failure) else previousHandler?.uncaughtException(thread, failure)
        }
        try {
            val profiles = listOf("A", "B").map { PlatformV2(uid = it, name = it, model = "model") }
            val batch = BenchmarkBatch("storage-failure", BenchmarkMode.QUICK, 1, profiles.mapIndexed { index, profile -> BenchmarkQueueItem(index, profile, "run-$index", benchmarkConfigKey(profile), if (index == 0) BenchmarkQueueState.RUNNING else BenchmarkQueueState.QUEUED) }, state = BenchmarkBatchState.RUNNING, activeOrdinal = 0)
            val run = BenchmarkRun("run-0", "A", "A", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1, batchId = batch.id, state = "RUNNING")
            val coordinator = BenchmarkExecutionCoordinator(context, store)
            var dispatches = 0
            val job = requireNotNull(
                coordinator.launch(batch.id, prepare = { store.checkpoint(batch, run) }) {
                    dispatches++
                    throw BenchmarkStorageFailure(java.io.IOException("Disk unavailable"))
                }
            )
            assertTrue(coordinator.serviceReady(batch.id))
            withTimeout(5000) {
                job.join()
                coordinator.sessionId.first { it == null }
            }
            val saved = checkNotNull(store.batch(batch.id))
            assertEquals(BenchmarkBatchState.STORAGE_PAUSED, saved.state)
            assertEquals(BenchmarkQueueState.INTERRUPTED, saved.items[0].state)
            assertEquals("STORAGE_CHECKPOINT_FAILED", saved.items[0].failure?.code)
            assertEquals(listOf("B"), saved.pending.map { it.profile.uid })
            assertEquals("INTERRUPTED", store.history.value.single().state)
            assertTrue(store.history.value.single().finished)
            assertEquals("STORAGE_PAUSED", context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getString("status", null))
            assertTrue(coordinator.errorMutable.value.orEmpty().contains("storage is unavailable"))
            assertEquals(1, dispatches)
            assertTrue(job.isCancelled)
            assertNull(escaped.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
            store.close()
            context.deleteDatabase("benchmark_v2.db")
        }
    }

    @Test fun workWaitsForForegroundAndFastCompletionStopsOnlyAfterPromotion() = runBlocking {
        var stops = 0
        val stopped = CompletableDeferred<Unit>()
        lateinit var coordinator: BenchmarkExecutionCoordinator
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun stopService(service: Intent): Boolean {
                assertTrue(coordinator.isRunning)
                assertNull(coordinator.launch { error("Cleanup still owns the service") })
                assertEquals("FINISHED", getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getString("status", null))
                stops++
                stopped.complete(Unit)
                return true
            }
        }
        val ran = CompletableDeferred<Unit>()
        coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        val job = requireNotNull(coordinator.launch { ran.complete(Unit) })
        assertNull(withTimeoutOrNull(100) { ran.await() })
        assertFalse(ran.isCompleted)
        assertEquals(0, stops)
        assertFalse(coordinator.serviceReady("stale-session"))
        assertFalse(ran.isCompleted)
        assertTrue(coordinator.serviceReady(coordinator.sessionId.value))
        withTimeout(5000) {
            job.join()
            stopped.await()
            coordinator.sessionId.first { it == null }
        }
        assertTrue(ran.isCompleted)
        assertEquals(1, stops)
    }

    @Test fun cancellationBeforePromotionLetsTheServiceAcknowledgeAndroidBeforeStopping() = runBlocking {
        var stops = 0
        val stopped = CompletableDeferred<Unit>()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun stopService(service: Intent): Boolean {
                stops++
                stopped.complete(Unit)
                return true
            }
        }
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        val first = requireNotNull(coordinator.launch { error("Cancelled work must not execute") })
        val firstId = coordinator.sessionId.value
        coordinator.cancel()
        withTimeout(5000) {
            first.join()
            coordinator.sessionId.first { it == null }
        }
        assertEquals(0, stops)
        val second = requireNotNull(coordinator.launch { awaitCancellation() })
        assertFalse(coordinator.serviceReady(firstId))
        assertTrue(coordinator.serviceReady(coordinator.sessionId.value))
        coordinator.cancel()
        withTimeout(5000) {
            second.join()
            stopped.await()
            coordinator.sessionId.first { it == null }
        }
        assertEquals(1, stops)
    }

    @Test fun foregroundStartRejectionReleasesReservedOwnership() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? = throw IllegalStateException("Service rejected")
        }
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        assertNull(coordinator.launch { error("Rejected work must not execute") })
        assertNull(coordinator.sessionId.value)
        assertFalse(coordinator.isRunning)
        assertFalse(context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getBoolean("running", false))
    }

    @Test fun pendingSkipKeepsItsExecutionReservedUntilItsFailureIsHandled() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val runner = mockk<BenchmarkBatchRunner>(relaxed = true)
        val skipEntered = CompletableDeferred<Unit>()
        val releaseSkip = CompletableDeferred<Unit>()
        coEvery { runner.requestStop("shared", BenchmarkStopOrigin.USER_SKIP) } coAnswers {
            skipEntered.complete(Unit)
            releaseSkip.await()
            throw java.io.IOException("Original skip checkpoint failed")
        }
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore(), runner)
        val releaseFirst = CompletableDeferred<Unit>()
        val first = requireNotNull(coordinator.launch("shared") { releaseFirst.await() })
        try {
            assertTrue(coordinator.serviceReady("shared"))
            coordinator.skipProfile("shared")
            withTimeout(5000) { skipEntered.await() }
            releaseFirst.complete(Unit)
            withTimeout(5000) { first.join() }
            assertNull(
                withTimeoutOrNull(500) {
                    coordinator.sessionId.first { it == null }
                    true
                }
            )
            assertTrue(coordinator.isRunning)
            assertEquals("shared", coordinator.sessionId.value)
            assertNull(coordinator.launch("shared") { error("Pending control still owns this batch") })
            assertNull(coordinator.launch("another") { error("Pending control still owns execution") })
            releaseSkip.complete(Unit)
            withTimeout(5000) { coordinator.sessionId.first { it == null } }
            val second = requireNotNull(coordinator.launch("shared") { awaitCancellation() })
            assertTrue(coordinator.serviceReady("shared"))
            assertNull(coordinator.errorMutable.value)
            assertTrue(second.isActive)
            coordinator.cancel(id = "shared")
            withTimeout(5000) {
                second.join()
                coordinator.sessionId.first { it == null }
            }
        } finally {
            releaseFirst.complete(Unit)
            releaseSkip.complete(Unit)
            coordinator.cancel(id = "shared")
        }
    }

    @Test fun admittedStopSurvivesWorkerCancellationAndPreventsSameBatchReuse() = runBlocking {
        assertAdmittedStopSurvivesIndependentWorkerCompletion(cancelWorker = true)
    }

    @Test fun admittedStopSurvivesWorkerFailureAndPreventsSameBatchReuse() = runBlocking {
        assertAdmittedStopSurvivesIndependentWorkerCompletion(cancelWorker = false)
    }

    private suspend fun assertAdmittedStopSurvivesIndependentWorkerCompletion(cancelWorker: Boolean) {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val saved = MutableStateFlow(listOf(BenchmarkBatch("shared", BenchmarkMode.APP_AUDIT, 1, emptyList(), state = BenchmarkBatchState.RUNNING)))
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val store = emptyStore()
        every { store.batches } returns saved
        coEvery { store.batch("shared") } coAnswers {
            readEntered.complete(Unit)
            releaseRead.await()
            saved.value.single()
        }
        coEvery { store.checkpoint(any(), any(), any(), any()) } coAnswers {
            saved.value = listOf(firstArg())
            written.complete(Unit)
            Unit
        }
        val coordinator = BenchmarkExecutionCoordinator(context, store)
        val workerEntered = CompletableDeferred<Unit>()
        val failWorker = CompletableDeferred<Unit>()
        val first = requireNotNull(
            coordinator.launch("shared") {
                workerEntered.complete(Unit)
                failWorker.await()
                throw java.io.IOException("Worker failed independently")
            }
        )
        try {
            assertTrue(coordinator.serviceReady("shared"))
            withTimeout(5000) { workerEntered.await() }
            coordinator.cancel(id = "shared")
            withTimeout(5000) { readEntered.await() }
            if (cancelWorker) first.cancel() else failWorker.complete(Unit)
            withTimeout(5000) { first.join() }
            assertNull(
                withTimeoutOrNull(500) {
                    coordinator.sessionId.first { it == null }
                    true
                }
            )
            assertTrue(coordinator.isRunning)
            assertNull(coordinator.launch("shared") { error("Original Stop receipt must settle before resume") })
            releaseRead.complete(Unit)
            withTimeout(5000) {
                written.await()
                coordinator.sessionId.first { it == null }
            }
            assertEquals(BenchmarkBatchState.STOPPED, saved.value.single().state)
            assertEquals(BenchmarkStopOrigin.USER_STOP, saved.value.single().stopOrigin)
            val resumed = CompletableDeferred<Unit>()
            val second = requireNotNull(
                coordinator.launch("shared") {
                    saved.value = listOf(saved.value.single().copy(state = BenchmarkBatchState.RUNNING, stopOrigin = null, endedAt = null))
                    resumed.complete(Unit)
                    awaitCancellation()
                }
            )
            assertTrue(coordinator.serviceReady("shared"))
            withTimeout(5000) { resumed.await() }
            assertTrue(second.isActive)
            assertEquals(BenchmarkBatchState.RUNNING, saved.value.single().state)
            assertNull(saved.value.single().stopOrigin)
            assertNull(coordinator.errorMutable.value)
            coordinator.cancel(id = "shared")
            withTimeout(5000) {
                second.join()
                coordinator.sessionId.first { it == null }
            }
        } finally {
            releaseRead.complete(Unit)
            first.cancel()
            coordinator.cancel(id = "shared")
        }
    }

    @Test fun aSkipSaveDeadlinePausesItsOwnerInsteadOfReportingSuccess() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val runner = mockk<BenchmarkBatchRunner>(relaxed = true)
        val skipEntered = CompletableDeferred<Unit>()
        val skipRetired = CompletableDeferred<Unit>()
        coEvery { runner.requestStop("deadline", BenchmarkStopOrigin.USER_SKIP) } coAnswers {
            skipEntered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                skipRetired.complete(Unit)
            }
        }
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore(), runner)
        val job = requireNotNull(coordinator.launch("deadline") { awaitCancellation() })
        assertTrue(coordinator.serviceReady("deadline"))
        coordinator.skipProfile("deadline")
        withTimeout(7000) {
            skipEntered.await()
            skipRetired.await()
            job.join()
            coordinator.sessionId.first { it == null }
        }
        assertTrue(job.isCancelled)
        assertTrue(coordinator.errorMutable.value.orEmpty().contains("Could not save Skip"))
        assertFalse(coordinator.isRunning)
    }

    @Test fun retiringExecutionCannotReopenControlsThroughSynchronousServiceCallbacks() = runBlocking {
        lateinit var coordinator: BenchmarkExecutionCoordinator
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun stopService(service: Intent): Boolean {
                assertTrue(coordinator.isRunning)
                coordinator.skipProfile("retiring")
                coordinator.cancel(id = "retiring")
                coordinator.serviceUnavailable("Already retired service", "retiring")
                assertNull(coordinator.stopReason)
                assertNull(coordinator.errorMutable.value)
                return true
            }
        }
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        val job = requireNotNull(coordinator.launch("retiring") {})
        assertTrue(coordinator.serviceReady("retiring"))
        withTimeout(5000) {
            job.join()
            coordinator.sessionId.first { it == null }
        }
        assertNull(coordinator.errorMutable.value)
        assertNull(coordinator.stopReason)
    }

    @Test fun serviceFailureDuringRetirementCannotChangeTheCompletedDisposition() = runBlocking {
        val cleanupEntered = CompletableDeferred<Unit>()
        val releaseCleanup = java.util.concurrent.CountDownLatch(1)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun stopService(service: Intent): Boolean {
                cleanupEntered.complete(Unit)
                check(releaseCleanup.await(5, java.util.concurrent.TimeUnit.SECONDS))
                return true
            }
        }
        context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        val job = requireNotNull(coordinator.launch("retiring") {})
        try {
            assertTrue(coordinator.serviceReady("retiring"))
            withTimeout(5000) { cleanupEntered.await() }
            val reportEntered = CompletableDeferred<Unit>()
            val report = async(Dispatchers.Default) {
                reportEntered.complete(Unit)
                coordinator.serviceUnavailable("Retired foreground notification failed", "retiring")
            }
            withTimeout(5000) { reportEntered.await() }
            assertNull(withTimeoutOrNull(500) { report.await() })
            releaseCleanup.countDown()
            withTimeout(5000) {
                job.join()
                coordinator.sessionId.first { it == null }
                report.await()
            }
            assertNull(coordinator.errorMutable.value)
            assertNull(coordinator.stopReason)
            assertEquals("FINISHED", context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getString("status", null))
        } finally {
            releaseCleanup.countDown()
        }
    }

    @Test fun immediateCancellationClearsTheSessionAndAllowsASecondRun() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val coordinator = BenchmarkExecutionCoordinator(context, emptyStore())
        val first = requireNotNull(coordinator.launch { awaitCancellation() })
        assertNull(coordinator.launch { error("Only one run can own the service") })
        coordinator.cancel()
        withTimeout(5000) {
            first.join()
            coordinator.sessionId.first { it == null }
        }
        assertNull(coordinator.sessionId.value)
        assertFalse(coordinator.isRunning)
        assertEquals("STOPPED", context.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE).getString("status", null))
        assertTrue(first.isCancelled)
        val second = requireNotNull(coordinator.launch { awaitCancellation() })
        coordinator.cancel()
        withTimeout(5000) {
            second.join()
            coordinator.sessionId.first { it == null }
        }
        assertNull(coordinator.sessionId.value)
    }
}
