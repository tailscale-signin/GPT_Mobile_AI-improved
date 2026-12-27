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

private fun identity(revision: String, id: String) = OpenRouterIdentity.digest("$revision|$id")

/** Only local retry material. The account revision binds it to the validated key and endpoint. */
@Singleton
class BatchFollowUp @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: SecretVault
) {
    private val lock = Mutex()

    private suspend fun retained(): Set<String> {
        val records = vault.references().filter { it.startsWith(PREFIX) }.groupBy { it.substringBeforeLast('_') }
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
        val keep = records.keys.filter { (it.removePrefix(PREFIX).substringBefore('_').toLongOrNull() ?: 0L) >= cutoff }
            .sortedDescending().take(MAX_BATCH_JOBS).toSet()
        for ((ref, pieces) in records) if (ref !in keep) pieces.forEach { vault.delete(it) }
        return keep
    }

    internal suspend fun record(uid: String, revision: String, id: String, text: String, alerts: Boolean, review: BatchModeReview? = null) = withContext(Dispatchers.IO) {
        val token = identity(revision, id)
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
            if (alerts) {
                val request = OneTimeWorkRequestBuilder<BatchCompletionWorker>()
                    .setInputData(workDataOf("connection" to uid, "job" to id, "identity" to token))
                    .setInitialDelay(1, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork("batch_$token", ExistingWorkPolicy.KEEP, request)
            }
        }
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
    private val privacy: PrivacyModeStore
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        StartupRecoveryGate.await()
        val uid = inputData.getString("connection") ?: return Result.failure()
        val id = inputData.getString("job") ?: return Result.failure()
        val token = inputData.getString("identity") ?: return Result.failure()
        fun later() = if (runAttemptCount < 60) Result.retry() else Result.failure()
        suspend fun enabled(): Boolean {
            val features = settings.getFeatureSettings()
            return features.openRouterBatchProcessing &&
                features.responseNotifications &&
                !privacy.snapshot().enabled &&
                (Build.VERSION.SDK_INT < 33 || applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        }
        return try {
            if (!enabled()) return Result.success()
            val account = accounts.loadSettings(uid)
            val key = ApiCredentialRotator.parseKeys(account.apiKey).firstOrNull() ?: return Result.success()
            if (identity(OpenRouterIdentity.revision(uid, account.baseUrl, key), id) != token) return Result.success()
            val client = OpenRouterBatchClient(key, baseUrl = account.baseUrl)
            val status = client.list(MAX_BATCH_JOBS).firstOrNull { it.id == id } ?: client.status(id).meta
            if (status.id != id || !status.finished) return later()
            if (!enabled() || accounts.loadSettings(uid).apiKey != account.apiKey) return Result.success()
            val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return Result.failure()
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Batch jobs", NotificationManager.IMPORTANCE_DEFAULT))
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(if (status.status == "completed" && status.failedRequests == 0) "Batch complete" else "Batch needs attention")
                .setContentText("Open Batch Mode to review your jobs.")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
            applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)?.let { intent ->
                notification.setContentIntent(PendingIntent.getActivity(applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            }
            manager.notify(token, 310, notification.build())
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            later()
        }
    }
}
