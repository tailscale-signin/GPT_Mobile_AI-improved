package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Android owns retries; only opaque hashes are stored in its unencrypted work database. */
@HiltWorker
class PhoneRepositoryWarmupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val preparation: PhoneRepositoryWarmupService
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
        val key = inputData.getString("selection") ?: return Result.success()
        val plan = inputData.getString("plan") ?: return Result.success()
        return try {
            when (preparation.runBatch(key, plan)) {
                PhoneRepositoryWarmupQueue.Next.STOP -> Result.success()
                PhoneRepositoryWarmupQueue.Next.RETRY -> Result.retry()
                PhoneRepositoryWarmupQueue.Next.CONTINUE -> {
                    // A successful bounded slice is not a failed retry. A fresh child
                    // keeps large repositories from exponential retry backoff.
                    preparation.continueWork(key, plan)
                    Result.success()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Scheduling/storage failure does not discard the retained frontier.
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    companion object {
        internal fun schedule(context: Context, key: String, plan: String, replace: Boolean, continuation: Boolean) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
            val policy = when {
                replace -> ExistingWorkPolicy.REPLACE
                continuation -> ExistingWorkPolicy.APPEND_OR_REPLACE
                else -> ExistingWorkPolicy.KEEP
            }
            val work = OneTimeWorkRequestBuilder<PhoneRepositoryWarmupWorker>()
                .setInputData(workDataOf("selection" to key, "plan" to plan))
                .setConstraints(constraints)
                .setInitialDelay(10, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("github-phone-source-$key", policy, work).result.get(10, TimeUnit.SECONDS)
        }

        internal fun cancel(context: Context, key: String) {
            WorkManager.getInstance(context).cancelUniqueWork("github-phone-source-$key")
        }
    }
}
