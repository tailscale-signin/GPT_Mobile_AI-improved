package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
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
    coordinator: Provider<AgentRunCoordinator>,
    @ApplicationContext application: Context
) {
    private val queue = PhoneRepositoryWarmupQueue(
        state,
        authority = { context, chatId ->
            PhoneRepositoryWarmupAdmission.authority(context, chatId, settings, rooms, connections, authentication)
        },
        foregroundBusy = { maps.hasForegroundReads || coordinator.get().activeRuns.value.isNotEmpty() },
        index = { context -> maps.executeForMap(context, buildJsonObject { put("action", "index") }).result },
        schedule = { key, id, replace, continuation -> PhoneRepositoryWarmupWorker.schedule(application, key, id, replace, continuation) },
        cancel = { key -> PhoneRepositoryWarmupWorker.cancel(application, key) }
    )

    suspend fun selected(previous: GitHubConversationContext?, context: GitHubConversationContext?, chatId: Int, privacyLocked: Boolean?, isCurrent: () -> Boolean = { true }) =
        queue.select(previous, context, chatId, privacyLocked, isCurrent)

    internal suspend fun runBatch(key: String, id: String) = queue.runBatch(key, id)
    internal suspend fun continueWork(key: String, id: String) = queue.continueWork(key, id)
}
