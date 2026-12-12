package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Phone preparation is separate from the existing Gateway synchronization path. */
@Singleton
class PhoneRepositoryWarmupService @Inject constructor(
    state: GitHubRepositoryStateStore,
    settings: SettingRepository,
    rooms: ChatRoomV2Dao,
    connections: ToolConnectionRepository,
    authentication: GitHubPublicAuthCoordinator,
    maps: PhoneRepositoryGraphRepository,
    @ApplicationContext application: Context
) {
    private val queue = PhoneRepositoryWarmupQueue(
        state,
        authority = { context, chatId ->
            PhoneRepositoryWarmupAdmission.authority(context, chatId, settings, rooms, connections, authentication)
        },
        foregroundBusy = { PhoneRepositoryWarmupActivity.foregroundBusy(maps.hasForegroundReads) },
        index = { context -> maps.executeForMap(context, buildJsonObject { put("action", "index") }).result },
        schedule = { key, id, replace, continuation -> PhoneRepositoryWarmupWorker.schedule(application, key, id, replace, continuation) },
        cancel = { key -> PhoneRepositoryWarmupWorker.cancel(application, key) },
        cachedIndex = maps::prepareCached,
        scheduleCached = { key, id, replace, continuation -> PhoneRepositoryWarmupWorker.schedule(application, key, id, replace, continuation, cachedOnly = true) },
        status = { context -> maps.executeForMap(context, buildJsonObject { put("action", "status") }).result },
        deferredReason = { PhoneRepositoryWarmupActivity.deferred(maps.hasForegroundReads) },
        scheduleDeferred = { key, id, cached -> PhoneRepositoryWarmupWorker.schedule(application, key, id, replace = false, continuation = true, cachedOnly = cached, deferred = true) }
    )

    suspend fun selected(previous: GitHubConversationContext?, context: GitHubConversationContext?, chatId: Int, privacyLocked: Boolean?, isCurrent: () -> Boolean = { true }) =
        withContext(Dispatchers.IO) { queue.select(previous, context, chatId, privacyLocked, isCurrent) }

    suspend fun prioritize(context: GitHubConversationContext, paths: Collection<String>): Boolean = withContext(Dispatchers.IO) { queue.prioritize(context, paths) }

    internal suspend fun runBatch(key: String, id: String, cachedOnly: Boolean = false) =
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.whileForegroundIdle { queue.runBatch(key, id, cachedOnly) }
            ?: PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND
    internal suspend fun continueWork(key: String, id: String, cachedOnly: Boolean = false) = queue.continueWork(key, id, cachedOnly)
    internal suspend fun deferWork(key: String, id: String, cachedOnly: Boolean) = queue.deferWork(key, id, cachedOnly)
    internal suspend fun awaitAvailable() = PhoneRepositoryWarmupActivity.awaitAvailable { queue.canResume }
}
