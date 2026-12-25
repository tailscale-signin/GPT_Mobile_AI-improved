package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Bounded observation of gateway-owned work, subject to Android background scheduling. */
@HiltWorker
class GatewayEngineeringSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val engineering: GatewayEngineeringRepository,
    private val repositoryIndexes: GatewayIndexSyncService
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val started = System.nanoTime()
        val observation = try {
            withTimeoutOrNull(GatewayObservationPolicy.SLICE_MILLIS) {
                dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.awaitReady()
                engineering.observePassive()
            } ?: GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, GatewayObservationPolicy.NORMAL_INTERVAL_MILLIS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogRecorder.record("GatewayObserver", "OBSERVATION_FAILED · reason=${failure.javaClass.simpleName} · action=saved_jobs_retained", "W")
            GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, GatewayObservationPolicy.NORMAL_INTERVAL_MILLIS)
        }
        try {
            withTimeoutOrNull(15_000) { repositoryIndexes.synchronizeKnownRepositories() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogRecorder.record("RepositoryIndex", "BACKGROUND_SYNC_DEFERRED · reason=${failure.javaClass.simpleName}", "W")
        }
        val next = GatewayObservationPolicy.next(observation, runAttemptCount)
        val generation = inputData.getString(GatewayEngineeringRepository.OBSERVER_GENERATION_KEY)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: "unavailable"
        AppLogRecorder.record("GatewayObserver", "OBSERVATION_SLICE · workId=$id · generation=$generation · attempt=$runAttemptCount · outcome=$next · reason=${observation.reason} · observedJobs=${observation.attempted} · owner=GATEWAY · elapsedMs=${(System.nanoTime() - started) / 1_000_000}")
        return when (next) {
            GatewayObservationPolicy.Next.OBSERVED -> Result.success()
            GatewayObservationPolicy.Next.RETRY -> Result.retry()
            // The durable job and its cursor remain authoritative. The next
            // periodic slice or explicit UI reconnect observes that same job.
            GatewayObservationPolicy.Next.KEEP_CHECKPOINT -> Result.success(androidx.work.workDataOf("observation" to "PENDING", "executionOwner" to "GATEWAY"))
        }
    }
}
