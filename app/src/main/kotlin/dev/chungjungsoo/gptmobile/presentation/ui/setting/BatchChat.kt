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

internal const val BATCH_CHAT_PREFIX = "batch-chat:"

/** Keep an imported reply selected, but never select its empty history slot on a follow-up. */
internal fun batchReplyIndex(row: List<MessageV2>, selected: Int, active: List<String>): Int {
    val slot = row.getOrNull(selected) ?: return selected
    if (slot.platformType?.startsWith(BATCH_CHAT_PREFIX) != true || slot.id > 0 || slot.content.isNotEmpty()) return selected
    val answered = row.indexOfFirst { it.id > 0 || it.currentRunId != null || it.content.isNotEmpty() }
    if (answered >= 0) return answered
    return row.indexOfFirst { it.platformType in active }.takeIf { it >= 0 } ?: selected
}

/** After job grouping expires, each remaining job is identified by its account-scoped job key. */
internal fun BatchRun.jobChatKeys(revision: String): Set<String> =
    if (info == null) emptySet() else jobs.mapTo(hashSetOf()) { batchNotificationKey(revision, "run:job:${it.id}") }

internal data class BatchChatTurn(val prompt: String, val answer: String)

/** Only the collector's original row IDs define order, including gaps, repeated prompts and split jobs. */
internal fun BatchRunExport.chatTurns(expected: Int): List<BatchChatTurn>? {
    if (partial) return null
    val outputs = batchOutputs(json)
    if (expected > 0 && outputs.size != expected || history.prompts.size != outputs.size) return null
    val turns = outputs.map { row ->
        val prompt = history.prompts[row.id]?.let(::batchPromptText) ?: return null
        if (prompt.isBlank() || row.failed || row.text.isBlank()) return null
        // Do not interpret arbitrary provider output as a local archive or create an unreadable Room row.
        if (prompt.startsWith(ArchivedTextCodec.PREFIX) || row.text.startsWith(ArchivedTextCodec.PREFIX)) return null
        val answer = if (row.text.encodeToByteArray().size > 1_000_000) ArchivedTextCodec.encode(row.text) else row.text
        if (answer.encodeToByteArray().size > 1_000_000) return null
        BatchChatTurn(prompt, answer)
    }
    return turns.withResearchReport(outputs, sources)
}

internal fun batchChatProfile(profiles: List<PlatformV2>, connectionUid: String, model: String?): PlatformV2? {
    val eligible = profiles.filter {
        it.providerConnectionUid == connectionUid && it.enabled && !it.batchMode && it.compatibleType == ClientType.OPENROUTER
    }
    val matching = eligible.filter { it.model == model }.ifEmpty { eligible }
    return matching.singleOrNull { it.isFavorite } ?: matching.singleOrNull()
        ?: matching.firstOrNull { it.model == model && !model.isNullOrBlank() }
}

private suspend fun ChatDatabaseV2.linkBatchJobs(record: WorkspaceRecord, jobKeys: Set<String>) {
    for (jobKey in jobKeys) {
        val alias = BATCH_CHAT_PREFIX + jobKey
        if (workspaceDao().get(alias) == null) workspaceDao().save(record.copy(id = alias))
    }
}

/** Backfill links for earlier imports while the run manifest is still available. */
internal suspend fun ChatDatabaseV2.savedBatchConversation(key: String, jobKeys: Set<String> = emptySet()): BatchChatDestination? =
    withTransaction {
        val record = workspaceDao().get(BATCH_CHAT_PREFIX + key) ?: return@withTransaction null
        check(record.kind == "batch_chat")
        val id = checkNotNull(record.chatId)
        linkBatchJobs(record, jobKeys)
        BatchChatDestination(id, messageDao().userAfter(id, 0, 0))
    }

/** One atomic, encrypted standard conversation per account and run. No provider, draft or queue work. */
internal suspend fun ChatDatabaseV2.openBatchConversation(
    key: String,
    connectionUid: String,
    name: String?,
    modelId: String?,
    expected: Int,
    export: BatchRunExport,
    jobKeys: Set<String> = emptySet(),
    current: () -> Boolean
): BatchChatDestination? = withContext(Dispatchers.IO) {
    val turns = export.chatTurns(expected) ?: return@withContext null
    val model = (export.history.modelId ?: modelId)?.removeSuffix(":batch")?.takeIf { it.isNotBlank() }
    val title = name?.takeUnless { it.isBlank() || it == "New batch" }
        ?: turns.first().prompt.trim().lineSequence().first().take(80)
    val link = BATCH_CHAT_PREFIX + key
    withTransaction {
        check(current())
        savedBatchConversation(key, jobKeys)?.let { return@withTransaction it }

        // If no linked text profile is available, use a historical slot. Never send to another account.
        val profile = batchChatProfile(platformDao().enabledPlatforms(), connectionUid, model)
        val slot = profile?.uid ?: link
        val room = ChatRoomV2(
            title = title,
            enabledPlatform = listOf(slot),
            activePlatform = listOfNotNull(profile?.uid),
            isTitleCustomized = true
        )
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
        val record = WorkspaceRecord(link, "batch_chat", "Batch chat", "{}", id)
        workspaceDao().save(record)
        linkBatchJobs(record, jobKeys)
        check(current())
        BatchChatDestination(id, first)
    }
}
