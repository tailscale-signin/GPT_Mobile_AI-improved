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
import androidx.work.await
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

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
        val cachedOnly = inputData.getBoolean("cached_only", false)
        return try {
            var next = preparation.runBatch(key, plan, cachedOnly)
            if (next.deferred && preparation.awaitAvailable()) next = preparation.runBatch(key, plan, cachedOnly)
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
                "RepositoryIndex",
                "WARMUP_BATCH_OUTCOME",
                mapOf("selection_hash" to key, "plan_hash" to plan, "outcome" to next.name, "next_eligible_condition" to next.condition, "deferral_is_failure" to false, "cached_only" to cachedOnly)
            )
            when (next) {
                PhoneRepositoryWarmupQueue.Next.STOP -> Result.success()
                PhoneRepositoryWarmupQueue.Next.RETRY -> Result.retry()
                PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND,
                PhoneRepositoryWarmupQueue.Next.DEFERRED_EXPORT,
                PhoneRepositoryWarmupQueue.Next.DEFERRED_CAPACITY -> {
                    preparation.deferWork(key, plan, cachedOnly)
                    Result.success(workDataOf("outcome" to next.name, "condition" to next.condition))
                }
                PhoneRepositoryWarmupQueue.Next.CONTINUE -> {
                    // A successful bounded slice is not a failed retry. A fresh child
                    // keeps large repositories from exponential retry backoff.
                    preparation.continueWork(key, plan, cachedOnly)
                    Result.success()
                }
                PhoneRepositoryWarmupQueue.Next.NETWORK -> {
                    preparation.continueWork(key, plan, cachedOnly = false)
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
        internal suspend fun schedule(context: Context, key: String, plan: String, replace: Boolean, continuation: Boolean, cachedOnly: Boolean = false, deferred: Boolean = false) {
            val constraints = Constraints.Builder().setRequiredNetworkType(if (cachedOnly) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
            val policy = when {
                replace -> ExistingWorkPolicy.REPLACE
                continuation -> ExistingWorkPolicy.APPEND_OR_REPLACE
                else -> ExistingWorkPolicy.KEEP
            }
            val work = OneTimeWorkRequestBuilder<PhoneRepositoryWarmupWorker>()
                .setInputData(workDataOf("selection" to key, "plan" to plan, "cached_only" to cachedOnly))
                .setConstraints(constraints)
                .setInitialDelay(
                    if (deferred) {
                        60
                    } else if (cachedOnly || !continuation) {
                        0
                    } else {
                        1
                    },
                    TimeUnit.SECONDS
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            val accepted = withTimeoutOrNull(10_000L) {
                WorkManager.getInstance(context).enqueueUniqueWork("github-phone-source-$key", policy, work).await()
            }
            check(accepted != null) { "Repository warmup scheduling was not acknowledged within its budget." }
        }

        internal fun cancel(context: Context, key: String) {
            WorkManager.getInstance(context).cancelUniqueWork("github-phone-source-$key")
        }
    }
}
