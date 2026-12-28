package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.room.withTransaction
import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.batchNotificationKey
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BatchChatDestination(val roomId: Int, val firstPromptId: Int?) {
    val route: String get() = "chat_room/$roomId" + (firstPromptId?.let { "?targetMessageId=$it" } ?: "")
}

internal val BatchRun.completedForChat: Boolean
    get() = missing == 0 &&
        jobs.size == expectedJobs &&
        jobs.all {
            it.status == "completed" && it.failedRequests == 0 && (it.totalRequests == 0 || it.matchesResults(it.totalRequests, it.totalRequests))
        }

internal fun BatchRun.chatKey(revision: String): String = batchNotificationKey(revision, "run:$id")

internal data class BatchChatTurn(val prompt: String, val answer: String)

/** Only the collector's original row IDs define order, including gaps, repeated prompts and split jobs. */
internal fun BatchRunExport.chatTurns(expected: Int): List<BatchChatTurn>? {
    if (partial) return null
    val outputs = batchOutputs(json)
    if (expected > 0 && outputs.size != expected || history.prompts.size != outputs.size) return null
    return outputs.map { row ->
        val prompt = history.prompts[row.id]?.let(::batchPromptText) ?: return null
        if (prompt.isBlank() || row.failed || row.text.isBlank()) return null
        // Do not interpret arbitrary provider output as a local archive or create an unreadable Room row.
        if (prompt.startsWith(ArchivedTextCodec.PREFIX) || row.text.startsWith(ArchivedTextCodec.PREFIX)) return null
        val answer = if (row.text.encodeToByteArray().size > 1_000_000) ArchivedTextCodec.encode(row.text) else row.text
        if (answer.encodeToByteArray().size > 1_000_000) return null
        BatchChatTurn(prompt, answer)
    }
}

internal fun batchChatProfile(profiles: List<PlatformV2>, connectionUid: String, model: String?): PlatformV2? {
    val eligible = profiles.filter {
        it.providerConnectionUid == connectionUid && it.enabled && !it.batchMode && it.compatibleType == ClientType.OPENROUTER
    }
    val matching = eligible.filter { it.model == model }.ifEmpty { eligible }
    return matching.singleOrNull { it.isFavorite } ?: matching.singleOrNull()
        ?: matching.firstOrNull { it.model == model && !model.isNullOrBlank() }
}

/** A reopened conversation is independent of the provider's download window and local job retention. */
internal suspend fun ChatDatabaseV2.savedBatchConversation(key: String): BatchChatDestination? {
    val record = workspaceDao().get("batch-chat:$key") ?: return null
    check(record.kind == "batch_chat")
    val id = checkNotNull(record.chatId)
    return BatchChatDestination(id, messageDao().userAfter(id, 0, 0))
}

/** One atomic, encrypted standard conversation per account and run. No provider, draft or queue work. */
internal suspend fun ChatDatabaseV2.openBatchConversation(
    key: String,
    connectionUid: String,
    name: String?,
    modelId: String?,
    expected: Int,
    export: BatchRunExport,
    current: () -> Boolean
): BatchChatDestination? = withContext(Dispatchers.IO) {
    val turns = export.chatTurns(expected) ?: return@withContext null
    val model = (export.history.modelId ?: modelId)?.removeSuffix(":batch")?.takeIf { it.isNotBlank() }
    val title = name?.takeUnless { it.isBlank() || it == "New batch" }
        ?: turns.first().prompt.trim().lineSequence().first().take(80)
    val link = "batch-chat:$key"
    withTransaction {
        check(current())
        savedBatchConversation(key)?.let { return@withTransaction it }

        // If no linked text profile is available, use a historical slot. Never send to another account.
        val profile = batchChatProfile(platformDao().enabledPlatforms(), connectionUid, model)
        val slot = profile?.uid ?: link
        val room = ChatRoomV2(title = title, enabledPlatform = listOf(slot), isTitleCustomized = true)
        val dao = agentPersistenceDao()
        val id = Math.toIntExact(dao.insertChatRoom(room))
        if (model != null) dao.upsertModels(listOf(ChatPlatformModelV2(id, slot, model)))
        var first: Int? = null
        for ((prompt, answer) in turns) {
            val user = MessageV2(chatId = id, content = prompt, platformType = null, createdAt = room.createdAt)
            val promptId = Math.toIntExact(dao.insertMessage(user))
            if (first == null) first = promptId
            dao.insertMessage(user.copy(content = answer, platformType = slot, linkedMessageId = promptId))
        }
        workspaceDao().save(WorkspaceRecord(link, "batch_chat", "Batch chat", "{}", id))
        check(current())
        BatchChatDestination(id, first)
    }
}
