package dev.chungjungsoo.gptmobile.data.openrouter

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A short-lived, device-authenticated grant for local recovery. Never use this to authorize network access. */
internal class PreviousBatchAccess private constructor(val uid: String, val revision: String) {
    @Volatile
    var valid = true
        private set

    fun close() {
        valid = false
    }

    companion object {
        suspend fun unlock(activity: Activity, uid: String, revision: String): PreviousBatchAccess? = suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle("Unlock previous Private Batch results")
                .setSubtitle("Includes older jobs saved on this device without a connection ID.")
                .setAllowedAuthenticators(allowed)
                .build()
            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.isActive) continuation.resume(PreviousBatchAccess(uid, revision))
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            prompt.authenticate(signal, activity.mainExecutor, callback)
        }
    }
}

@Singleton
class PrivateBatchQueue @Inject constructor(@ApplicationContext private val context: Context) {
    internal val vault: SecretVault = AndroidSecretVault(context, "nexus-batch-workspace-v1", "batch-workspace")
    internal val store = PrivateBatchStore(AndroidSecretVault(context, "nexus-private-batch-v1", "private-batch"))
    internal val slots = Semaphore(2)
    private val work get() = WorkManager.getInstance(context)

    internal suspend fun enqueue(uid: String, review: BatchModeReview, text: String): BatchMeta = withContext(Dispatchers.IO + NonCancellable) {
        PrivacyModeStore.requireUnprotectedTransport()
        val job = store.create(review, text, connectionId = uid)
        try {
            schedule(uid, job.id)
            job.meta()
        } catch (failure: Exception) {
            store.stop(review.revision, job.id, "Queue unavailable.")
            store.forget(review.revision, job.id)
            throw failure
        }
    }

    private suspend fun schedule(uid: String, id: String, retryAtMillis: Long? = null, append: Boolean = false) {
        // WorkManager's database only receives opaque identifiers. Prompts, results and keys stay out.
        val delay = retryAtMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L
        val request = OneTimeWorkRequestBuilder<PrivateBatchWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("connection" to uid, "job" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // Resume can race the previous worker's exit. KEEP could discard the only wake-up.
        val policy = if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        work.enqueueUniqueWork(id, policy, request).await()
    }

    // Recover the gap between committing the encrypted job and handing it to WorkManager.
    internal suspend fun resume(uid: String, revision: String) = withContext(Dispatchers.IO) {
        for (job in store.jobs(revision)) {
            if (!job.finished && job.status != "paused") schedule(uid, job.id, job.retryAtMillis)
        }
    }

    internal suspend fun pause(revision: String, id: String): Unit = withContext(Dispatchers.IO) {
        store.pause(revision, id)
        Unit
    }

    internal suspend fun resumeJob(uid: String, revision: String, id: String): Unit = withContext(Dispatchers.IO + NonCancellable) {
        val job = store.resumeJob(revision, id) ?: return@withContext
        try {
            // An existing delayed worker already owns any cooldown. The store rechecks it on every wake.
            schedule(uid, job.id, append = true)
        } catch (failure: Exception) {
            store.pause(revision, id)
            throw failure
        }
    }

    internal suspend fun continueAfterRateLimit(uid: String, job: PrivateJob) {
        schedule(uid, job.id, checkNotNull(job.retryAtMillis), append = true)
    }

    internal suspend fun cancel(revision: String, id: String) = withContext(Dispatchers.IO) {
        val job = store.stop(revision, id, "Cancelled before sending.") ?: return@withContext
        if (job.cancelled) work.cancelUniqueWork(id).await()
    }
}

internal fun PrivateJob.matches(uid: String, key: String, settings: OpenRouterSettings): Boolean =
    settings.revision == settingsRevision &&
        OpenRouterIdentity.revision(uid, settings.baseUrl, key) == revision &&
        executionBlock(settings, BatchExecution.PRIVATE) == null

internal fun privateBatchForegroundInfo(context: Context, notificationId: Int): ForegroundInfo {
    val channel = "private_batch_processing"
    val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    manager.createNotificationChannel(NotificationChannel(channel, "Private Batch", NotificationManager.IMPORTANCE_LOW))
    val notification = NotificationCompat.Builder(context, channel)
        .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
        .setContentTitle("Private Batch in progress")
        .setContentText("Open Batch Mode to review or cancel.")
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(0, 0, true)
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
        notification.setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    }
    return ForegroundInfo(if (notificationId == 0) 1 else notificationId, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

// Let WorkManager back off on transient denials. If Android keeps blocking the
// service, leave all unsent prompts paused for the user's existing Resume action.
internal suspend fun startPrivateBatchForeground(attempt: Int, promote: suspend () -> Unit): Boolean = try {
    promote()
    true
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (blocked: Exception) {
    if (attempt < 3) throw blocked
    false
}

@HiltWorker
class PrivateBatchWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val accounts: OpenRouterSettingsRepository,
    private val settings: SettingRepository,
    private val privacy: PrivacyModeStore,
    private val queue: PrivateBatchQueue,
    private val receipts: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptStore
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        StartupRecoveryGate.await()
        val uid = inputData.getString("connection") ?: return@withContext Result.failure()
        val jobId = inputData.getString("job") ?: return@withContext Result.failure()
        try {
            val job = queue.slots.withPermit {
                // A resume appended while the previous worker was exiting may find the job complete.
                if (queue.store.get(jobId)?.done != false) return@withPermit null
                queue.store.execute(
                    jobId,
                    onInterrupted = { notifyIfAllowed(uid, it) },
                    beforeDispatch = {
                        startPrivateBatchForeground(runAttemptCount) {
                            setForeground(privateBatchForegroundInfo(applicationContext, id.hashCode()))
                        }
                    }
                ) { current -> prepare(uid, current) }
            } ?: return@withContext Result.success()
            if (!job.done && !job.paused && job.retryAtMillis != null) queue.continueAfterRateLimit(uid, job)
            if (job.done || job.backgroundBlocked) notifyIfAllowed(uid, job)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (runAttemptCount < 3) return@withContext Result.retry()
            val current = queue.store.get(jobId)
            if (current != null && !current.done && !current.paused) {
                queue.store.stop(current.revision, jobId, "Queue unavailable. Review the connection before retrying.")?.let { notifyIfAllowed(uid, it) }
            }
            Result.failure()
        }
    }

    // Notification errors must never schedule a second attempt at a paid job.
    private suspend fun notifyIfAllowed(uid: String, job: PrivateJob) {
        if (!job.alerts || PrivacyModeStore.active()) return
        try {
            if (!settings.getFeatureSettings().responseNotifications) return
            val current = accounts.loadSettings(uid)
            val key = ApiCredentialRotator.parseKeys(current.apiKey).firstOrNull() ?: return
            if (!job.matches(uid, key, current) || queue.store.get(job.id) != job) return
            if (PrivacyModeStore.active() || privacy.snapshot().enabled) return
            notifyBatchCompletion(applicationContext, job.meta(), batchNotificationKey(job.revision, job.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The encrypted status and Resume action remain visible in Jobs.
        }
    }

    private suspend fun prepare(uid: String, job: PrivateJob): (suspend (String) -> String)? {
        val features = settings.getFeatureSettings()
        if (!features.openRouterBatchProcessing || features.spendBudget.enforced || (job.level == 5 && !features.ultraIntelligenceEnabled)) return null
        val account = accounts.loadSettings(uid)
        val key = ApiCredentialRotator.parseKeys(account.apiKey).firstOrNull() ?: return null
        if (!job.matches(uid, key, account)) return null
        val effective = account.forBatch(BatchExecution.PRIVATE)
        val client = OpenRouterBatchClient(
            key,
            timeoutMs = 180_000,
            baseUrl = effective.baseUrl,
            policy = requireNotNull(effective.routing),
            noRemoteStorage = effective.noRemoteResponseStorage,
            onRemoteResponse = privateQueueReceipt(receipts, uid, effective.baseUrl, job)
        )
        return { prompt -> client.privateCompletion(job.model, prompt) }
    }
}
