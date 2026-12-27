package dev.chungjungsoo.gptmobile.data.crawl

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
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Re-resolve the original permissions for both manual controls and background status reads. */
internal suspend fun AgentToolResolver.controlCrawl(job: CrawlJob, action: String): AgentToolResult {
    val parts = job.scope.turnId.split(':')
    val message = MessageV2(
        id = parts.getOrNull(1)?.toIntOrNull() ?: 0,
        chatId = job.scope.chatId,
        content = "Check the accepted crawler job",
        platformType = null,
        createdAt = parts.getOrNull(2)?.toLongOrNull() ?: 0
    )
    val tools = withContext(CrawlerRunContext(job.scope)) {
        resolve(job.scope.profileUid, userMessage = message, cachedCataloguesOnly = true)
    }
    val tool = requireNotNull(tools.firstOrNull { it.modelToolName == "crawler" }) { "Enable Crawlers for the original profile before continuing" }
    return ToolExecutionBudget(AgentRunLimits(maxToolCalls = 32, maxConcurrentTools = 2)).bind(tool.tool).execute(
        "crawler-ui-${UUID.randomUUID()}",
        buildJsonObject {
            put("action", action)
            put("jobId", job.id)
        }
    )
}

/** WorkManager keeps only an opaque local ID. Reconnecting can inspect a job, never restart it. */
@HiltWorker
class GatewayCrawlSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val resolver: AgentToolResolver
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
        val id = inputData.getString("id") ?: return Result.success()
        if (runAttemptCount >= 18) return Result.success()
        return try {
            val store = CrawlStore.forDirectory(applicationContext.filesDir)
            val job = store.read(id) ?: return Result.success()
            if (!job.scope.persistent || job.gateway == null || job.state !in polling) return Result.success()
            resolver.controlCrawl(job, "status")
            if (store.read(id)?.state?.let { it in polling } == true) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private val polling = setOf("RUNNING", "INTERRUPTED")

        internal fun schedule(context: Context, job: CrawlJob) {
            val request = OneTimeWorkRequestBuilder<GatewayCrawlSyncWorker>()
                .setInputData(workDataOf("id" to job.id))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(15, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("gateway-crawl-${job.id}", ExistingWorkPolicy.KEEP, request)
        }
    }
}
