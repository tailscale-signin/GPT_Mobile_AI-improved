package dev.chungjungsoo.gptmobile.data.workspace

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/** The wake timer dispatches a coalesced check and never replaces an active refresh. */
@HiltWorker
class AssistWakeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val feed: AssistFeedStore
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
        feed.restore()
        Result.success()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        if (runAttemptCount < 2) Result.retry() else Result.failure()
    }
}
