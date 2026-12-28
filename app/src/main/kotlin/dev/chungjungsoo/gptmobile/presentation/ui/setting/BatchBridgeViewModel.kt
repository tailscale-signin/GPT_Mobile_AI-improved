package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal fun AppFeatureSettings.batchResearchEnabled(): Boolean =
    openRouterBatchProcessing && isToolPluginEnabled(ToolPluginId.DEEP_RESEARCH) && researchFeature.enabled

internal fun ChatRoomV2.acceptsBatchDraft(): Boolean =
    !isTemporary &&
        !privacyModeLocked &&
        !privacyModeEnabled &&
        !isArchived &&
        conversationMode in setOf(ConversationMode.STANDARD, ConversationMode.COMBINED)

internal data class BatchChatChoice(val id: Int, val title: String)

@HiltViewModel
internal class BatchBridgeViewModel @Inject constructor(
    private val settings: SettingRepository,
    private val chats: ChatRepository,
    private val database: ChatDatabaseV2
) : ViewModel() {
    val features = settings.observeFeatureSettings()

    suspend fun savedConversation(key: String, jobKeys: Set<String>): BatchChatDestination? = database.savedBatchConversation(key, jobKeys)

    suspend fun openCompleted(
        key: String,
        jobKeys: Set<String>,
        connectionUid: String,
        run: dev.chungjungsoo.gptmobile.data.openrouter.BatchRun,
        export: dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport,
        current: () -> Boolean
    ): BatchChatDestination? {
        if (!run.completedForChat) return null
        return database.openBatchConversation(key, connectionUid, run.info?.name, run.first.model, run.total, export, jobKeys, current)
    }

    suspend fun destinations(): List<BatchChatChoice> = withContext(Dispatchers.IO) {
        val github = settings.getFeatureSettings().conversationGitHub.keys
        val remote = database.gatewayJobDao().observeAttachedConversations().first().mapNotNull { it.localChatId }.toSet()
        chats.fetchChatListV2().asSequence()
            .filter { it.id > 0 && it.id !in github && it.id !in remote && it.acceptsBatchDraft() }
            .map { BatchChatChoice(it.id, it.title) }
            .toList()
    }
}
