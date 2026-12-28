package dev.chungjungsoo.gptmobile.data.openrouter

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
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
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PREFIX = "batch_rows_"
private const val CHUNK = 60 * 1024
private const val CHANNEL = "batch_completion"

internal fun batchNotificationKey(revision: String, id: String) = OpenRouterIdentity.digest("$revision|$id")

private fun identity(revision: String, id: String) = batchNotificationKey(revision, id)

/** The account revision binds retry material and downloaded results to the validated key and endpoint. */
@Singleton
class BatchFollowUp @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: SecretVault
) {
    private val lock = Mutex()
    internal val archive by lazy {
        DiscountedBatchArchive(AndroidSecretVault(context, "nexus-discount-batch-v1", "discount-batch"))
    }

    internal suspend fun canTrackDiscounted(revision: String, jobs: Int) = archive.hasSpace(revision, jobs)
    internal suspend fun archived(revision: String) = archive.archived(revision)
    internal suspend fun savedExport(revision: String, id: String) = archive.savedExport(revision, id)
    internal suspend fun remoteDeleted(revision: String, id: String) = archive.remoteDeleted(revision, id)

    /** A cleanup failure must never make a good download inaccessible or cause resubmission. */
    internal suspend fun archiveDiscounted(revision: String, result: BatchStatusResponse, client: OpenRouterBatchClient): Boolean = try {
        archive.finish(revision, result.meta.id, { result }, client::delete)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun retained(): Set<String> {
        val records = vault.references().filter { it.startsWith(PREFIX) }.groupBy { it.substringBeforeLast('_') }
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
        val keep = records.keys.filter { (it.removePrefix(PREFIX).substringBefore('_').toLongOrNull() ?: 0L) >= cutoff }
            .sortedDescending().take(MAX_BATCH_JOBS).toSet()
        for ((ref, pieces) in records) if (ref !in keep) pieces.forEach { vault.delete(it) }
        return keep
    }

    internal suspend fun record(
        uid: String,
        revision: String,
        id: String,
        text: String,
        alerts: Boolean,
        review: BatchModeReview? = null,
        discounted: Boolean = false,
        acknowledgement: BatchMeta? = null
    ) = withContext(Dispatchers.IO) {
        val token = identity(revision, id)
        if (discounted) {
            require(review != null && review.execution == BatchExecution.DISCOUNTED && review.revision == revision)
            archive.track(revision, id, review.model.id, batchOriginals(text).keys, alerts, acknowledgement)
        }
        try {
            lock.withLock {
                val bytes = if (review == null) text.encodeToByteArray() else encodeBatchHistory(text, review)
                val version = if (review == null) "" else "v2_"
                val pieces = (bytes.size + CHUNK - 1) / CHUNK
                val prefix = "$PREFIX${System.currentTimeMillis()}_${version}${token}_$pieces"
                try {
                    for (index in 0 until pieces) {
                        val piece = bytes.copyOfRange(index * CHUNK, minOf(bytes.size, (index + 1) * CHUNK))
                        try {
                            vault.put("${prefix}_$index", piece)
                        } finally {
                            piece.fill(0)
                        }
                    }
                    retained()
                } finally {
                    bytes.fill(0)
                }
            }
        } finally {
            if (discounted || alerts && review?.execution != BatchExecution.PRIVATE) {
                schedule(uid, id, token, discounted, alerts)
            }
        }
    }

    internal suspend fun resumeDiscounted(uid: String, revision: String) = withContext(Dispatchers.IO) {
        for ((id, alerts) in archive.pending(revision)) {
            schedule(uid, id, identity(revision, id), discounted = true, alerts = alerts)
        }
    }

    private suspend fun schedule(uid: String, id: String, token: String, discounted: Boolean, alerts: Boolean) {
        val request = OneTimeWorkRequestBuilder<BatchCompletionWorker>()
            .setInputData(workDataOf("connection" to uid, "job" to id, "identity" to token, "discounted" to discounted, "alerts" to alerts))
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("batch_$token", ExistingWorkPolicy.KEEP, request).await()
    }

    internal suspend fun originals(revision: String, id: String): Map<String, String> = history(revision, id).prompts

    internal suspend fun history(revision: String, id: String): BatchHistory = withContext(Dispatchers.IO) {
        lock.withLock {
            val token = identity(revision, id)
            val prefix = retained().firstOrNull { it.substringBeforeLast('_').endsWith("_$token") } ?: return@withLock BatchHistory()
            val pieces = prefix.substringAfterLast('_').toInt()
            require(pieces in 1..4)
            val bytes = java.io.ByteArrayOutputStream()
            for (i in 0 until pieces) {
                val piece = vault.read("${prefix}_$i") ?: return@withLock BatchHistory()
                bytes.write(piece)
                piece.fill(0)
            }
            decodeBatchHistory(bytes.toString("UTF-8"), prefix.contains("_v2_"))
        }
    }

    internal suspend fun forget(revision: String, id: String) = withContext(Dispatchers.IO) {
        val token = identity(revision, id)
        WorkManager.getInstance(context).cancelUniqueWork("batch_$token")
        archive.forget(revision, id)
        lock.withLock {
            vault.references().filter { it.startsWith(PREFIX) && it.contains("_${token}_") }.forEach { vault.delete(it) }
        }
    }
}

@HiltWorker
class BatchCompletionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val settings: SettingRepository,
    private val accounts: OpenRouterSettingsRepository,
    private val privacy: PrivacyModeStore,
    private val followUp: BatchFollowUp
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        StartupRecoveryGate.await()
        val uid = inputData.getString("connection") ?: return Result.failure()
        val id = inputData.getString("job") ?: return Result.failure()
        val token = inputData.getString("identity") ?: return Result.failure()
        val discounted = inputData.getBoolean("discounted", false)
        val alerts = inputData.getBoolean("alerts", true)

        // Linear backoff spans longer than the 96h window of the slowest native provider.
        fun later() = if (runAttemptCount < 120) Result.retry() else Result.failure()

        // Cleanup only transfers a previously submitted batch. Never use a chat's privacy preference
        // to resubmit prompts, alter connection defaults, or prevent removal of a remote copy.
        suspend fun enabled() = settings.getFeatureSettings().openRouterBatchProcessing &&
            !PrivacyModeStore.active() &&
            (discounted || !privacy.snapshot().enabled)
        suspend fun shouldNotify() = alerts && settings.getFeatureSettings().responseNotifications && !privacy.snapshot().enabled
        return try {
            if (!enabled()) return if (discounted) later() else Result.success()
            if (!discounted && !shouldNotify()) return Result.success()
            val account = accounts.loadSettings(uid)
            val key = ApiCredentialRotator.parseKeys(account.apiKey).firstOrNull() ?: return Result.success()
            val revision = OpenRouterIdentity.revision(uid, account.baseUrl, key)
            if (identity(revision, id) != token) return Result.success()
            suspend fun stillEnabled(): Boolean {
                if (!enabled()) return false
                val current = accounts.loadSettings(uid)
                return current.apiKey == account.apiKey && current.baseUrl == account.baseUrl
            }
            val client = OpenRouterBatchClient(key, baseUrl = account.baseUrl)
            val status = if (discounted) {
                followUp.archive.finish(revision, id, { client.status(id) }) { job ->
                    check(stillEnabled())
                    client.delete(job)
                } ?: return Result.success()
            } else {
                client.list(MAX_BATCH_JOBS).firstOrNull { it.id == id } ?: client.status(id).meta
            }
            if (status.id != id || !status.finished) return later()
            if (shouldNotify() && stillEnabled()) notifyBatchCompletion(applicationContext, status, token)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            later()
        }
    }
}

internal fun batchNotificationText(status: BatchMeta): String = when {
    status.backgroundBlocked -> "Android paused Private Batch. Open Runs to resume."
    status.privateBatch && status.uncertainRequests > 0 -> "Check OpenRouter usage before retrying interrupted prompts."
    else -> "Open Batch Mode to review your jobs."
}

internal fun notifyBatchCompletion(context: Context, status: BatchMeta, token: String) {
    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Batch jobs", NotificationManager.IMPORTANCE_DEFAULT))
    val notification = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
        .setContentTitle(if (status.status == "completed" && status.failedRequests == 0) "Batch complete" else "Batch needs attention")
        .setContentText(batchNotificationText(status))
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setAutoCancel(true)
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
        intent.putExtra("batch_target", token)
        intent.action = "dev.chungjungsoo.gptmobile.OPEN_BATCH.$token"
        notification.setContentIntent(PendingIntent.getActivity(context, token.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE))
    }
    manager.notify(token, 310, notification.build())
}
