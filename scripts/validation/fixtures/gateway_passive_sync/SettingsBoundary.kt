package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings

class SettingRepository {
    @Volatile var features = AppFeatureSettings()
    var profiles = listOf(PlatformV2())
    fun observeFeatureSettings() = kotlinx.coroutines.flow.flowOf(features)
    suspend fun getFeatureSettings() = features
    suspend fun fetchPlatformV2s() = profiles
}
class ChatRepository {
    @Volatile var recoverable = emptyList<AgentRun>()
    suspend fun getRecoverableGatewayRuns() = recoverable
}
