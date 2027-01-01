package dev.chungjungsoo.gptmobile.data.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import dev.chungjungsoo.gptmobile.data.agent.liveRevisionId
import dev.chungjungsoo.gptmobile.data.agent.localMemoryRecoveryReport
import dev.chungjungsoo.gptmobile.data.agent.withPersistedAnswerDelivery
import dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole
import dev.chungjungsoo.gptmobile.data.chat.decodedArchiveText
import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.appendChronologicalText
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.snapshotLatestAssistantRevision
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
import dev.chungjungsoo.gptmobile.util.LenientJson
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// Discovery and publication must agree on which run still owns a blank, local reply.
private const val INTERRUPTED_REPLY_OWNER = """
    FROM agent_runs r
    JOIN messages_v2 m ON m.message_id = r.assistant_message_id
    JOIN messages_v2 u ON u.message_id = r.user_message_id
    JOIN chats_v2 c ON c.chat_id = r.chat_id
    WHERE r.status = 'INTERRUPTED' AND r.display_role = 'DIRECT_REPLY'
    AND r.gateway_job_id IS NULL AND r.gateway_base_url IS NULL
    AND r.synthesis_key IS NULL AND r.synthesis_snapshot IS NULL
    AND COALESCE(r.terminal_error, '') != 'BACKUP_RESTORED'
    AND c.conversation_mode = 'STANDARD' AND c.is_archived = 0
    AND m.current_run_id = r.run_id AND m.ownership_fence = r.ownership_fence
    AND m.chat_id = r.chat_id AND m.platform_type = r.profile_uid
    AND m.linked_message_id = r.user_message_id AND u.chat_id = r.chat_id AND u.platform_type IS NULL
    AND m.combined_manifest IS NULL AND trim(m.content, char(9, 10, 11, 12, 13, 32)) = ''
    AND NOT EXISTS (SELECT 1 FROM gateway_submissions s WHERE s.chatId = r.chat_id AND s.runId = r.run_id)
"""

@Dao
interface AgentPersistenceDao :
    RunPolicySnapshotAccess,
    CombinedDocumentDao {
    @Insert
    suspend fun insertChatRoom(chatRoom: ChatRoomV2): Long

    @Query("SELECT * FROM combined_final_messages WHERE chatId = :chatId AND userMessageId = :userId")
    suspend fun combinedFinalMessage(chatId: Int, userId: Int): dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage?

    @Insert
    suspend fun insertCombinedFinalMessage(row: dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage)

    @Query("SELECT w.* FROM provider_waits w JOIN agent_runs r ON r.run_id = w.runId WHERE r.status IN ('WAITING_PROVIDER_LIMIT', 'WAITING_MEMORY', 'QUEUED', 'RUNNING')")
    suspend fun providerWaits(): List<dev.chungjungsoo.gptmobile.data.agent.ProviderWait>

    @Query("SELECT w.runId, w.fence, w.retryAt, NULL AS scheduledRetryAt, CASE WHEN r.status = 'WAITING_MEMORY' THEN 'LOCAL_MEMORY' ELSE 'PROVIDER' END AS kind FROM provider_waits w JOIN agent_runs r ON r.run_id = w.runId JOIN messages_v2 m ON m.message_id = r.assistant_message_id WHERE r.chat_id = :chatId AND r.status IN ('WAITING_PROVIDER_LIMIT', 'WAITING_MEMORY') AND r.ownership_fence = w.fence AND m.current_run_id = r.run_id AND m.ownership_fence = w.fence ORDER BY w.runId")
    fun observeProviderWaitDeadlines(chatId: Int): Flow<List<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline>>

    @Query("SELECT * FROM provider_waits WHERE runId IN (:runIds) ORDER BY runId")
    fun observeProviderWaitRows(runIds: List<String>): Flow<List<dev.chungjungsoo.gptmobile.data.agent.ProviderWait>>

    @Upsert
    suspend fun saveProviderWait(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait)

    @Query("SELECT * FROM provider_waits WHERE runId = :runId")
    suspend fun rawProviderWait(runId: String): dev.chungjungsoo.gptmobile.data.agent.ProviderWait?

    @Query("SELECT w.runId FROM provider_waits w JOIN agent_runs r ON r.run_id = w.runId JOIN messages_v2 m ON m.message_id = r.assistant_message_id WHERE r.status IN ('COMPLETED', 'FAILED', 'CANCELED', 'INTERRUPTED', 'PARTIAL', 'EVIDENCE_MISSING', 'BLOCKED', 'WAITING_FOR_APPROVAL') AND r.ownership_fence = w.fence AND m.current_run_id = r.run_id AND m.ownership_fence = w.fence")
    suspend fun terminalProviderWaitIds(): List<String>

    @Query("UPDATE agent_runs SET status = 'WAITING_PROVIDER_LIMIT', terminal_error = NULL WHERE run_id = :runId AND ownership_fence = :fence AND status = 'RUNNING' AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun markRunningProviderWaiting(runId: String, fence: Long): Int

    @Transaction
    suspend fun deferRunningProvider(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait): Boolean {
        val saved = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint)
        require(saved.version == 2 && saved.decision?.mayWait == true && saved.decision.scope == row.scope && saved.decision.retryAt == row.retryAt)
        if (saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.TEXT_CONTINUATION) {
            val prior = recoveryRun(row.runId) ?: return false
            val message = recoveryMessage(prior.assistantMessageId) ?: return false
            val continuation = saved.continuation ?: return false
            if (prior.synthesisKey != null || saved.platform.uid != prior.profileUid || saved.platform.model != prior.modelSnapshot || saved.decision.profileUid != prior.profileUid || saved.decision.model != prior.modelSnapshot) return false
            if (message.content.isBlank() || continuation.prefixDigest != saved.decision.continuationPrefixDigest || dev.chungjungsoo.gptmobile.data.research.researchHash(message.content) != continuation.prefixDigest) return false
        }
        if (markRunningProviderWaiting(row.runId, row.fence) != 1) return false
        saveProviderWait(row)
        return true
    }

    @Query("UPDATE agent_runs SET status = 'WAITING_MEMORY', terminal_error = NULL WHERE run_id = :runId AND ownership_fence = :fence AND status = 'RUNNING' AND gateway_job_id IS NULL AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun markRunningMemoryWaiting(runId: String, fence: Long): Int

    @Transaction
    suspend fun deferRunningMemory(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait): Boolean {
        val saved = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint)
        require(saved.version == 2 && saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.LOCAL_MEMORY && saved.decision == null)
        require(row.scope == dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitCheckpoint.SCOPE_PREFIX + row.runId && saved.localMemory?.valid(System.currentTimeMillis()) == true)
        if (markRunningMemoryWaiting(row.runId, row.fence) != 1) return false
        saveProviderWait(row)
        return true
    }

    @Transaction
    suspend fun blockCurrentMemoryWait(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, details: kotlinx.serialization.json.JsonObject): Boolean {
        if (rawProviderWait(row.runId) != row) return false
        val run = rawRecoveryRun(row.runId) ?: return false
        val message = rawRecoveryMessage(run.assistantMessageId) ?: return false
        if (run.status !in setOf("WAITING_MEMORY", "WAITING_PROVIDER_LIMIT", "QUEUED") || run.ownershipFence != row.fence || message.currentRunId != row.runId || message.ownershipFence != row.fence) return false
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = runCatching { codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull()
        if (run.status != "WAITING_MEMORY" && saved?.mode != dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.LOCAL_MEMORY && !row.scope.startsWith(dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitCheckpoint.SCOPE_PREFIX)) return false
        updateRunStatus(row.runId, "BLOCKED", run.startedAt, System.currentTimeMillis() / 1000, "LOCAL_MEMORY_RESUME_BLOCKED")
        // The worker, unlike the foreground coordinator, has no final answer stream.
        // Fill an empty owned reply in this transaction without touching partial output.
        if (message.chatId == run.chatId &&
            message.platformType != null &&
            message.combinedManifest == null &&
            message.content.isBlank() &&
            message.timeline.none { it.type == AssistantTimelineItemType.TEXT && it.content.isNotBlank() }
        ) {
            val reason = (details["memory_resume_reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val tools = message.timeline.asSequence().filter { it.type == AssistantTimelineItemType.TOOL }.mapNotNull { it.toolSequence }.distinct().count()
            val report = localMemoryRecoveryReport(reason, tools)
            rawUpdateMessage(message.copy(content = report, timeline = message.timeline.appendChronologicalText(report)).withPersistedAnswerDelivery(row.runId, "BLOCKED"))
        }
        if (saved == null) return true
        saveProviderWait(row.copy(checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), saved.copy(recoveryFailure = details))))
        return true
    }

    /** A known rejected stage gets a new owner while preserving the complete previous revision. */
    @Transaction
    suspend fun persistProviderResearchRetry(expected: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, request: PersistAgentRetryRequest): PersistAgentRetryResult? {
        val waiting = rawProviderWait(expected.runId) ?: return null
        if (waiting != expected || waiting.retryAt > System.currentTimeMillis()) return null
        val prior = recoveryRun(waiting.runId) ?: return null
        val message = recoveryMessage(prior.assistantMessageId) ?: return null
        if (prior.status != "WAITING_PROVIDER_LIMIT" || prior.ownershipFence != waiting.fence || message.currentRunId != prior.runId || message.ownershipFence != waiting.fence) return null
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(waiting.checkpoint)
        require(saved.version == 2 && saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.RESEARCH_STAGE && saved.decision?.knownNotAccepted == true && saved.deferredStage?.limit == saved.decision)
        require(saved.decision.scope == waiting.scope && saved.decision.retryAt == waiting.retryAt)
        require(request.run.profileUid == prior.profileUid && request.run.modelSnapshot == prior.modelSnapshot && request.userMessage.id == prior.userMessageId && request.run.synthesisKey == null && prior.synthesisKey == null)
        require(request.recovery?.rootWorkId == saved.deferredStage?.rootWorkId && request.assistantMessage.id == message.id)
        val inputIds = saved.users + saved.replies.flatten()
        val inputs = inputIds.mapNotNull { recoveryMessage(it) }
        require(inputs.size == inputIds.size && inputs.all { it.chatId == saved.chatId }) { "PROVIDER_WAIT_INPUT_CHANGED" }
        val completeUser = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, request.userMessage.decodedArchiveText()).copy(activeRevisionIndex = -1)
        require(dev.chungjungsoo.gptmobile.data.agent.providerWaitInputDigest(this, inputs) == saved.inputDigest && inputs.any { it.copy(activeRevisionIndex = -1) == completeUser }) { "PROVIDER_WAIT_INPUT_CHANGED" }
        require(request.assistantMessage.currentRunId == prior.runId && request.assistantMessage.ownershipFence == waiting.fence) { "PROVIDER_WAIT_OWNER_CHANGED" }
        val now = System.currentTimeMillis() / 1000
        updateRunStatus(prior.runId, "INTERRUPTED", prior.startedAt, now, "KNOWN_PROVIDER_REJECTION_RESUMED")
        val result = persistAgentRetry(request)
        val ready = saved.closeWait(System.currentTimeMillis()).copy(mode = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.INITIAL, deferredStage = null)
        saveProviderWait(waiting.copy(runId = result.run.runId, fence = result.run.ownershipFence, checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), ready)))
        return result
    }

    /** Resume only the text request rejected before acceptance, retaining its exact prefix. */
    @Transaction
    suspend fun persistProviderContinuationRetry(expected: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, request: PersistAgentRetryRequest): PersistAgentRetryResult? {
        val waiting = rawProviderWait(expected.runId) ?: return null
        if (waiting != expected || waiting.retryAt > System.currentTimeMillis()) return null
        val prior = recoveryRun(waiting.runId) ?: return null
        val message = recoveryMessage(prior.assistantMessageId) ?: return null
        if (prior.status != "WAITING_PROVIDER_LIMIT" || prior.ownershipFence != waiting.fence || message.currentRunId != prior.runId || message.ownershipFence != waiting.fence) return null
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(waiting.checkpoint)
        val continuation = requireNotNull(saved.continuation) { "PROVIDER_WAIT_CONTINUATION_UNAVAILABLE" }
        require(saved.version == 2 && saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.TEXT_CONTINUATION && saved.decision?.knownNotAccepted == true)
        require(saved.decision.scope == waiting.scope && saved.decision.retryAt == waiting.retryAt && saved.decision.continuationPrefixDigest == continuation.prefixDigest)
        require(request.run.profileUid == prior.profileUid && request.run.modelSnapshot == prior.modelSnapshot && request.userMessage.id == prior.userMessageId && request.run.synthesisKey == null && prior.synthesisKey == null)
        require(request.assistantMessage.id == message.id && request.assistantMessage.currentRunId == prior.runId && request.assistantMessage.ownershipFence == waiting.fence) { "PROVIDER_WAIT_OWNER_CHANGED" }
        require(message.content.isNotBlank() && dev.chungjungsoo.gptmobile.data.research.researchHash(message.content) == continuation.prefixDigest) { "PROVIDER_WAIT_PREFIX_CHANGED" }
        val recovery = requireNotNull(request.recovery)
        require(recovery.rootWorkId == continuation.rootWorkId && recovery.sourceMessageId == continuation.sourceMessageId && recovery.continuationPrefixDigest == continuation.prefixDigest && recovery.action == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN)
        val inputIds = saved.users + saved.replies.flatten()
        val inputs = inputIds.mapNotNull { recoveryMessage(it) }
        require(inputs.size == inputIds.size && inputs.all { it.chatId == saved.chatId }) { "PROVIDER_WAIT_INPUT_CHANGED" }
        val completeUser = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, request.userMessage.decodedArchiveText()).copy(activeRevisionIndex = -1)
        require(dev.chungjungsoo.gptmobile.data.agent.providerWaitInputDigest(this, inputs) == saved.inputDigest && inputs.any { it.copy(activeRevisionIndex = -1) == completeUser }) { "PROVIDER_WAIT_INPUT_CHANGED" }
        require(continuation.rootWorkId == "${saved.chatId}:${continuation.sourceMessageId}" && inputs.any { it.id == continuation.sourceMessageId && it.platformType == null }) { "PROVIDER_WAIT_TASK_CHANGED" }
        val now = System.currentTimeMillis() / 1000
        updateRunStatus(prior.runId, "INTERRUPTED", prior.startedAt, now, "KNOWN_PROVIDER_REJECTION_RESUMED")
        val result = persistAgentRetry(request)
        // Discovery after a crash must dispatch this never-started successor, never
        // re-claim the predecessor or lose the typed text-only recovery descriptor.
        val ready = saved.closeWait(System.currentTimeMillis()).copy(mode = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.INITIAL, deferredStage = null)
        saveProviderWait(waiting.copy(runId = result.run.runId, fence = result.run.ownershipFence, checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), ready)))
        return result
    }

    @Query("UPDATE agent_runs SET status = 'WAITING_PROVIDER_LIMIT', terminal_error = NULL WHERE run_id = :runId AND ownership_fence = :fence AND status = 'QUEUED' AND started_at IS NULL AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun markProviderWaiting(runId: String, fence: Long): Int

    @Transaction
    suspend fun deferProvider(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait): Boolean {
        if (markProviderWaiting(row.runId, row.fence) != 1) return false
        saveProviderWait(row)
        return true
    }

    @Query("UPDATE agent_runs SET status = 'QUEUED' WHERE run_id = :runId AND ownership_fence = :fence AND status IN ('WAITING_PROVIDER_LIMIT', 'WAITING_MEMORY') AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun claimProviderWait(runId: String, fence: Long): Int

    @Transaction
    suspend fun claimCurrentProviderWait(expected: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, claimed: dev.chungjungsoo.gptmobile.data.agent.ProviderWait): Boolean {
        require(expected.runId == claimed.runId && expected.fence == claimed.fence && expected.scope == claimed.scope && expected.retryAt == claimed.retryAt)
        if (rawProviderWait(expected.runId) != expected || expected.retryAt > System.currentTimeMillis()) return false
        val run = recoveryRun(expected.runId) ?: return false
        val message = recoveryMessage(run.assistantMessageId) ?: return false
        if (run.ownershipFence != expected.fence || message.currentRunId != run.runId || message.ownershipFence != expected.fence) return false
        val saved = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(expected.checkpoint)
        val waitingStatus = if (saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.LOCAL_MEMORY) "WAITING_MEMORY" else "WAITING_PROVIDER_LIMIT"
        if (run.status == waitingStatus) {
            if (claimProviderWait(run.runId, expected.fence) != 1) return false
        } else if (run.status != "QUEUED") {
            return false
        }
        saveProviderWait(claimed)
        return true
    }

    @Query("UPDATE agent_runs SET status = 'WAITING_PROVIDER_LIMIT', terminal_error = NULL WHERE run_id = :runId AND ownership_fence = :fence AND status = 'QUEUED' AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun markClaimedProviderWaiting(runId: String, fence: Long): Int

    @Transaction
    suspend fun redeferClaimedProvider(expected: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, claimId: String? = null): Boolean {
        if (expected.runId != row.runId || expected.fence != row.fence || rawProviderWait(row.runId) != expected) return false
        val saved = runCatching { LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(expected.checkpoint) }.getOrNull() ?: return false
        if (saved.resumeClaimId != claimId) return false
        if (markClaimedProviderWaiting(row.runId, row.fence) != 1) return false
        saveProviderWait(row)
        return true
    }

    @Query("UPDATE agent_runs SET status = 'RUNNING', started_at = COALESCE(started_at, :startedAt), completed_at = NULL, terminal_error = NULL WHERE run_id = :runId AND ownership_fence = :fence AND status = 'QUEUED' AND EXISTS (SELECT 1 FROM messages_v2 m WHERE m.message_id = agent_runs.assistant_message_id AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = :fence)")
    suspend fun markProviderResumeRunning(runId: String, fence: Long, startedAt: Long): Int

    @Transaction
    suspend fun startClaimedProviderWait(runId: String, claimId: String, resumedAtMillis: Long): Boolean {
        val row = rawProviderWait(runId) ?: return false
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint)
        if (saved.resumeClaimId != claimId || markProviderResumeRunning(runId, row.fence, resumedAtMillis / 1000) != 1) return false
        saveProviderWait(row.copy(checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), saved.copy(lastResumedAtMillis = resumedAtMillis))))
        return true
    }

    @Transaction
    suspend fun releaseUnstartedProviderWait(runId: String, claimId: String): dev.chungjungsoo.gptmobile.data.agent.ProviderWait? {
        val row = rawProviderWait(runId) ?: return null
        val run = recoveryRun(runId) ?: return null
        val message = recoveryMessage(run.assistantMessageId) ?: return null
        if (run.status != "QUEUED" || run.ownershipFence != row.fence || message.currentRunId != runId || message.ownershipFence != row.fence) return null
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint)
        if (saved.resumeClaimId != claimId) return null
        val released = row.copy(checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), saved.copy(resumeClaimId = null, resumeOwnerId = null, resumeClaimedAtMillis = null, waitStartedAtMillis = System.currentTimeMillis())))
        updateRunStatus(runId, if (saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.LOCAL_MEMORY) "WAITING_MEMORY" else "WAITING_PROVIDER_LIMIT", run.startedAt, null, null)
        saveProviderWait(released)
        return released
    }

    @Query("UPDATE agent_runs SET status = 'INTERRUPTED', terminal_error = :reason, completed_at = :completedAt WHERE run_id = :runId AND status IN ('WAITING_PROVIDER_LIMIT', 'QUEUED') AND EXISTS (SELECT 1 FROM provider_waits w JOIN messages_v2 m ON m.message_id = agent_runs.assistant_message_id WHERE w.runId = agent_runs.run_id AND w.fence = agent_runs.ownership_fence AND m.current_run_id = agent_runs.run_id AND m.ownership_fence = w.fence)")
    suspend fun blockProviderWait(runId: String, reason: String, completedAt: Long = System.currentTimeMillis() / 1000): Int

    @Transaction
    suspend fun blockCurrentProviderWait(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, reason: String, original: kotlinx.serialization.json.JsonObject? = null, correlation: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap())): Boolean {
        if (rawProviderWait(row.runId) != row || blockProviderWait(row.runId, reason) != 1) return false
        recordCurrentProviderRecovery(row, dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure(reason, original, correlation).event().failureDetails!!)
        return true
    }

    @Transaction
    suspend fun recordCurrentProviderRecovery(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait, failure: kotlinx.serialization.json.JsonObject): Boolean {
        if (rawProviderWait(row.runId) != row) return false
        val run = recoveryRun(row.runId) ?: return false
        val message = recoveryMessage(run.assistantMessageId) ?: return false
        if (run.ownershipFence != row.fence || message.currentRunId != row.runId || message.ownershipFence != row.fence) return false
        val codec = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val saved = runCatching { codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return false
        val retained = kotlinx.serialization.json.JsonObject(failure + dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.correlation(saved.decision?.gitHubCheckpoint, saved.resumeClaimId, row.fence, row.runId))
        saveProviderWait(row.copy(checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), saved.closeWait(System.currentTimeMillis()).copy(recoveryFailure = retained))))
        return true
    }

    @Update
    suspend fun rawUpdateChatRoom(chatRoom: ChatRoomV2)

    @Transaction
    suspend fun updateChatRoom(chatRoom: ChatRoomV2) {
        val current = getChatRoom(chatRoom.id)
        rawUpdateChatRoom(
            chatRoom.copy(
                privacyModeEnabled = chatRoom.privacyModeEnabled || current?.privacyModeEnabled == true,
                privacyModeLocked = chatRoom.privacyModeLocked || current?.privacyModeLocked == true
            )
        )
    }

    @Insert
    suspend fun insertMessage(message: MessageV2): Long

    @Query("UPDATE chats_v2 SET privacy_mode_enabled = 1 WHERE chat_id = :chatId AND privacy_mode_enabled = 0")
    suspend fun markPrivacyModeUsed(chatId: Int)

    /** Update evidence against the saved body, never an edited or guessed historical message. */
    @Transaction
    suspend fun recordPrivacyProtection(message: MessageV2, receipt: dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt) {
        val raw = rawRecoveryMessage(message.id) ?: return
        val saved = raw.decodedArchiveText()
        if (saved.chatId != message.chatId || !receipt.validFor(message.content)) return
        fun retainedTimeline(text: String, items: List<dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem>): List<dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem> {
            val prior = items.lastOrNull { it.privacyProtection != null }?.privacyProtection ?: return items
            if (!prior.validFor(text)) return items.filterNot { it.privacyProtection != null }
            // A prepared/truncated body cannot establish new evidence for the stored original.
            // Clearing on a mismatch is conservative when that earlier body was sent again.
            val retained = if (text == message.content) prior.intersect(text, receipt) else dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(text, emptyList())
            if (retained == prior) return items
            return items.filterNot { it.privacyProtection != null } +
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    privacyProtection = retained
                )
        }
        val next = saved.copy(
            timeline = retainedTimeline(saved.content, saved.timeline),
            revisions = saved.revisions.map { revision -> revision.copy(timeline = retainedTimeline(revision.content, revision.timeline)) }
        )
        if (next != saved) rawUpdateMessage(raw.copy(timeline = next.timeline, revisions = next.revisions))
    }

    /** Terminal playback metadata shares the original message's privacy and deletion lifetime. */
    @Transaction
    suspend fun recordVoicePlayback(receipt: dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipt): Boolean {
        val raw = rawRecoveryMessage(receipt.owner.messageId) ?: return false
        if (raw.chatId != receipt.owner.chatId || getChatRoom(raw.chatId) == null) return false
        val saved = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, raw.decodedArchiveText())
        val next = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.append(saved, receipt) ?: return false
        if (next != saved) rawUpdateMessage(dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.ontoStored(next, raw))
        return true
    }

    @Transaction
    suspend fun insertRun(run: AgentRun) = writePolicyRun(run, upsert = false)

    @Insert
    suspend fun insertToolEvent(event: ToolEvent)

    @Query("SELECT MAX(sequence) FROM tool_events WHERE run_id = :runId")
    suspend fun rawMaxToolEventSequence(runId: String): Int?

    /** A resumed collection has a fresh caller counter, but retains this run's event rows. */
    @Transaction
    suspend fun startToolEvent(event: ToolEvent): ToolEvent {
        rawGetToolEventByCall(event.runId, event.callId)?.let { return it }
        val previousMaximum = rawMaxToolEventSequence(event.runId)
        val next = maxOf(event.sequence.toLong(), (previousMaximum?.toLong() ?: -1L) + 1L, 0L)
        if (next > Int.MAX_VALUE) {
            throw dev.chungjungsoo.gptmobile.data.database.ToolEventPersistenceFailure.sequenceExhausted(event.sequence, previousMaximum)
        }
        val assigned = event.copy(sequence = next.toInt())
        try {
            insertToolEvent(assigned)
        } catch (failure: android.database.sqlite.SQLiteConstraintException) {
            throw dev.chungjungsoo.gptmobile.data.database.ToolEventPersistenceFailure.constraint(failure, event.sequence, assigned.sequence, previousMaximum)
        }
        return assigned
    }

    @Delete
    suspend fun deleteMessages(messages: List<MessageV2>)

    @Upsert
    suspend fun upsertModels(models: List<ChatPlatformModelV2>)

    @Query("SELECT * FROM chats_v2 WHERE chat_id = :chatId")
    suspend fun getChatRoom(chatId: Int): ChatRoomV2?

    @Query("SELECT * FROM messages_v2 WHERE chat_id = :chatId ORDER BY created_at, message_id")
    suspend fun rawGetMessages(chatId: Int): List<MessageV2>

    @Query("SELECT * FROM chat_platform_model_v2 WHERE chat_id = :chatId")
    suspend fun getModels(chatId: Int): List<ChatPlatformModelV2>

    @Query("DELETE FROM chat_platform_model_v2 WHERE chat_id = :chatId AND platform_uid IN (:profileUids)")
    suspend fun deleteCombinedModels(chatId: Int, profileUids: List<String>)

    /** Own only first-tab fields. Immediate privacy, tool, draft and archive changes survive. */
    @Transaction
    suspend fun applyCombinedSettings(
        previous: dev.chungjungsoo.gptmobile.data.model.CombinedChatSettingsDraft,
        next: dev.chungjungsoo.gptmobile.data.model.CombinedChatSettingsDraft
    ): ChatRoomV2 {
        require(previous.chatId == next.chatId && previous.conversationIdentity == next.conversationIdentity)
        val current = requireNotNull(getChatRoom(next.chatId)) { "The conversation was deleted." }
        val models = getModels(next.chatId).associate { it.platformUid to it.model }
        val affected = previous.models.keys + next.models.keys
        val nextPrimary = next.primaryProfileUid?.takeIf { it in next.participantUids }
            ?: current.combinedPrimaryUid?.takeIf { it in next.participantUids } ?: next.participantUids.firstOrNull()
        val alreadyApplied = current.activePlatform == next.participantUids &&
            current.combinedPrimaryUid == nextPrimary &&
            affected.all { uid ->
                models[uid] == next.models[uid] || models[uid] == null && next.models[uid] == previous.models[uid]
            }
        if (alreadyApplied) return current
        check(current.activePlatform == previous.participantUids) { "Conversation participants changed during save." }
        check(affected.all { uid -> models[uid] == null || models[uid] == previous.models[uid] }) { "Conversation models changed during save." }
        val updated = current.copy(
            enabledPlatform = (current.enabledPlatform + next.participantUids).distinct(),
            activePlatform = next.participantUids,
            combinedPrimaryUid = nextPrimary,
            updatedAt = System.currentTimeMillis() / 1000
        )
        require(updated.activePlatform.isNotEmpty()) { "Select at least one AI profile." }
        updateChatRoom(updated)
        val removed = (previous.models.keys - next.models.keys).toList()
        if (removed.isNotEmpty()) deleteCombinedModels(next.chatId, removed)
        upsertModels(next.models.map { (uid, model) -> ChatPlatformModelV2(chatId = next.chatId, platformUid = uid, model = model) })
        return updated
    }

    @Query("SELECT * FROM agent_runs WHERE chat_id = :chatId AND user_message_id = :userId AND synthesis_key IS NOT NULL")
    suspend fun rawSynthesisRunsForTurn(chatId: Int, userId: Int): List<AgentRun>

    @Query("SELECT * FROM agent_runs WHERE chat_id = :chatId AND status = 'COMPLETED' ORDER BY created_at, run_id")
    suspend fun rawGetCompletedRuns(chatId: Int): List<AgentRun>

    @Query("SELECT failed.* FROM agent_runs failed WHERE failed.chat_id = :chatId AND failed.user_message_id IN (:userMessageIds) AND failed.status IN ('FAILED', 'CANCELED', 'INTERRUPTED', 'PARTIAL', 'EVIDENCE_MISSING', 'BLOCKED') AND NOT EXISTS (SELECT 1 FROM agent_runs done WHERE done.assistant_message_id = failed.assistant_message_id AND done.status = 'COMPLETED' AND done.created_at > failed.created_at) ORDER BY failed.created_at, failed.run_id")
    suspend fun rawGetIncompleteRuns(chatId: Int, userMessageIds: List<Int>): List<AgentRun>

    @Query("SELECT * FROM tool_events WHERE run_id IN (:runIds) ORDER BY run_id, sequence")
    suspend fun rawGetToolEvents(runIds: List<String>): List<ToolEvent>

    // One additional group preserves the first 32 real failures when the legacy
    // github_decide/FAILED group contains only bound user waits.
    @Query("SELECT tool_name AS toolName, status, COUNT(*) AS count FROM tool_events WHERE run_id IN (:runIds) AND status != 'WAITING_FOR_USER' AND (is_error = 1 OR status IN ('FAILED', 'CANCELED')) GROUP BY tool_name, status ORDER BY count DESC, tool_name LIMIT 33")
    suspend fun rawSessionAuditToolFailures(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolFailure>

    @Query("SELECT event_id FROM tool_events WHERE run_id IN (:runIds) AND tool_name = 'github_decide' AND model_tool_name = 'github_decide' AND status = 'FAILED' AND is_error = 1 AND result_type = 'CHECKPOINT_V1' AND (:afterEventId IS NULL OR event_id > :afterEventId) ORDER BY event_id LIMIT 32")
    suspend fun sessionAuditLegacyChoiceFailureIds(runIds: List<String>, afterEventId: String?): List<String>

    @Transaction
    suspend fun sessionAuditToolFailures(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolFailure> {
        val failures = rawSessionAuditToolFailures(runIds)
        val choices = failures.singleOrNull { it.toolName == "github_decide" && it.status == "FAILED" }
            ?: return failures.take(32)
        var waiting = 0
        var afterEventId: String? = null
        do {
            // Only candidate identities are paged. Decode one scoped receipt at a
            // time through the existing archive-aware read; never load all logs.
            val ids = sessionAuditLegacyChoiceFailureIds(runIds, afterEventId)
            for (id in ids) {
                val event = getToolEventById(id) ?: continue
                if (event.runId in runIds && event.status == "FAILED" && dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.waitingForUserChoice(event)) waiting++
            }
            afterEventId = ids.lastOrNull() ?: break
        } while (ids.size == 32)
        return failures.map { failure ->
            if (failure == choices) failure.copy(count = (failure.count - waiting).coerceAtLeast(0)) else failure
        }.filter { it.count > 0 }.sortedWith(compareByDescending<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolFailure> { it.count }.thenBy { it.toolName }).take(32)
    }

    // Run identity is authoritative even when a recovered task uses a different turn key.
    @Query(
        """
        SELECT kind, COUNT(*) AS count,
            SUM(CASE WHEN estimated = 0 AND status = 'COMPLETED' AND inputTokenSource IN ('provider_reported', 'runtime_reported', 'gateway_reported', 'mixed_reported')
                AND outputTokenSource IN ('provider_reported', 'runtime_reported', 'gateway_reported', 'mixed_reported')
                THEN 1 ELSE 0 END) AS measuredCount,
            SUM(CASE WHEN estimated = 0 AND status = 'COMPLETED' AND inputTokenSource IN ('provider_reported', 'runtime_reported', 'gateway_reported', 'mixed_reported')
                AND outputTokenSource IN ('provider_reported', 'runtime_reported', 'gateway_reported', 'mixed_reported')
                THEN inputTokens + outputTokens ELSE NULL END) AS measuredTokens,
            SUM(CASE WHEN LOWER(finishReason) IN ('tool_calls', 'tool_use', 'function_call') THEN 1 ELSE 0 END) AS toolBoundaries,
            SUM(CASE WHEN LOWER(finishReason) IN ('length', 'max_tokens', 'max_output_tokens', 'token_limit', 'output_limit') THEN 1 ELSE 0 END) AS lengthBoundaries
        FROM model_invocations
        WHERE parentRunId IN (:runIds)
            AND kind IN ('primary', 'github-output-continuation', 'github-evidence-resume', 'github-execution-continuation',
                         'github-visible-output-continuation', 'github-claim-extraction', 'github-task-resume')
        GROUP BY kind
        """
    )
    suspend fun sessionAuditInvocationCounts(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionInvocationCount>

    @Query("SELECT tool_name AS toolName, COUNT(*) AS count FROM tool_events WHERE run_id = :runId GROUP BY tool_name ORDER BY count DESC, tool_name")
    suspend fun sessionAuditToolCounts(runId: String): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolCount>

    @Query("SELECT * FROM tool_events WHERE run_id = :runId ORDER BY sequence")
    suspend fun rawGetToolEventsForRun(runId: String): List<ToolEvent>

    @Query("SELECT DISTINCT r.profile_uid AS profileUid, e.tool_name AS toolName, e.connection_uid_snapshot AS connectionUid FROM tool_events e JOIN agent_runs r ON r.run_id = e.run_id WHERE r.chat_id = :chatId AND e.status != 'PENDING' LIMIT 2049")
    suspend fun personalDataToolSources(chatId: Int): List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataToolSource>

    @Query(
        """
        SELECT tool_events.*
        FROM tool_events
        INNER JOIN agent_runs ON agent_runs.run_id = tool_events.run_id
        WHERE agent_runs.chat_id = :chatId
        ORDER BY agent_runs.created_at, agent_runs.run_id, tool_events.sequence
        """
    )
    fun rawObserveToolEventsForChat(chatId: Int): Flow<List<ToolEvent>>

    @Query("SELECT * FROM tool_events WHERE event_id = :eventId")
    suspend fun rawGetToolEventById(eventId: String): ToolEvent?

    @Query("SELECT * FROM tool_events WHERE run_id = :runId AND call_id = :callId ORDER BY started_at LIMIT 1")
    suspend fun rawGetToolEventByCall(runId: String, callId: String): ToolEvent?

    @Query("SELECT * FROM tool_events ORDER BY COALESCE(completed_at, started_at, 0) DESC, sequence DESC LIMIT :limit")
    fun rawObserveRecentToolEvents(limit: Int = 100): Flow<List<ToolEvent>>

    @Query(
        """
        UPDATE tool_events
        SET result = :result,
            result_type = :resultType,
            status = :status,
            is_error = :isError,
            completed_at = :completedAt,
            error = :error
        WHERE event_id = :eventId
            AND call_id = :callId
            AND (status IN ('PENDING', 'RUNNING') OR
                (:expectedWaitingResult IS NOT NULL AND result = :expectedWaitingResult
                 AND status IN ('WAITING_FOR_USER', 'FAILED')
                 AND tool_name = 'github_decide' AND model_tool_name = 'github_decide'))
        """
    )
    suspend fun finishToolEvent(
        eventId: String,
        callId: String,
        result: String,
        resultType: String,
        status: String,
        isError: Boolean,
        completedAt: Long,
        error: String?,
        expectedWaitingResult: String? = null
    ): Int

    @Query("UPDATE tool_events SET status = 'CANCELED', completed_at = :completedAt WHERE run_id = :runId AND status IN ('PENDING', 'RUNNING')")
    suspend fun cancelActiveToolEvents(runId: String, completedAt: Long)

    @Query(
        """
        UPDATE tool_events
        SET status = 'CANCELED',
            completed_at = :completedAt,
            error = COALESCE(error, 'INTERRUPTED_APP_STOPPED')
        WHERE status IN ('PENDING', 'RUNNING')
            AND run_id IN (SELECT run_id FROM agent_runs WHERE status = 'INTERRUPTED')
        """
    )
    suspend fun cancelInterruptedToolEvents(completedAt: Long)

    @Query("SELECT r.run_id " + INTERRUPTED_REPLY_OWNER)
    suspend fun blankInterruptedReplies(): List<String>

    @Query("SELECT m.* " + INTERRUPTED_REPLY_OWNER + " AND r.run_id = :runId")
    suspend fun ownedInterruptedReply(runId: String): MessageV2?

    /** Startup may have stopped between marking a run interrupted and saving its public summary. */
    @Transaction
    suspend fun restoreInterruptedReply(runId: String): Boolean {
        // Re-evaluate all ownership checks in the write transaction. A Gateway
        // submission can claim a turn before the remote job ID is available.
        val message = ownedInterruptedReply(runId) ?: return false
        if (message.content.isNotBlank() ||
            message.combinedSources.isNotEmpty() ||
            message.timeline.any { it.type == AssistantTimelineItemType.TEXT && it.content.isNotBlank() }
        ) {
            return false
        }
        val report = dev.chungjungsoo.gptmobile.data.agent.interruptedConversationReport(message.timeline)
        val timeline = message.timeline.filterNot { it.type == AssistantTimelineItemType.TEXT && it.content.isBlank() }
        rawUpdateMessage(message.copy(content = report, timeline = timeline.appendChronologicalText(report)).withPersistedAnswerDelivery(runId, "INTERRUPTED"))
        return true
    }

    @Query("SELECT * FROM combined_delivery_checkpoints WHERE runId = :runId AND revisionId = :revisionId")
    suspend fun rawCombinedDeliveryCheckpoint(runId: String, revisionId: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint?

    suspend fun combinedDeliveryCheckpoint(runId: String, revisionId: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint? =
        rawCombinedDeliveryCheckpoint(runId, revisionId)?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedCheckpointStorage.restore(this, it) }

    @Upsert
    suspend fun upsertCombinedDeliveryCheckpoint(row: dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint)

    @Transaction
    suspend fun commitCombinedDeliveryCheckpoint(row: dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint, expectedGeneration: Long, synthesisKey: String, expectedRunStatus: String = "RUNNING"): Boolean {
        require(expectedRunStatus in setOf("RUNNING", "WAITING_REMOTE_JOB"))
        val run = recoveryRun(row.runId) ?: return false
        if (run.status != expectedRunStatus || run.ownershipFence != row.fence || run.synthesisKey != synthesisKey || !validCombinedPublication(run)) return false
        val message = rawRecoveryMessage(run.assistantMessageId) ?: return false
        if (message.currentRunId != row.runId || message.ownershipFence != row.fence) return false
        val old = rawCombinedDeliveryCheckpoint(row.runId, row.revisionId)
        if ((old?.generation ?: 0L) != expectedGeneration || row.generation != Math.addExact(expectedGeneration, 1)) return false
        val state = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedRecordCheckpoint>(row.stateJson)
        require(state.revisionId == row.revisionId && state.snapshotDigest == row.snapshotDigest)
        if (row.storageVersion == 2) {
            require(row.snapshotJson.isEmpty() && row.renderedAnswer.isEmpty() && row.attributionJson.isEmpty() && state.records.isEmpty() && state.pending.isEmpty() && state.recoveredFragments.isEmpty())
            val references = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedCheckpointPayloads>(row.payloadsJson)
            require(dev.chungjungsoo.gptmobile.data.agent.CombinedPayload.reference(references.snapshot).digest == synthesisKey) { "COMBINED_CHECKPOINT_SNAPSHOT" }
            val expectedCount = if (old?.storageVersion == 2) old.recordCount else 0
            val expectedDigest = if (old?.storageVersion == 2) old.recordsDigest else ""
            require(references.previousRecordCount == expectedCount && references.previousRecordsDigest == expectedDigest && row.recordCount >= expectedCount)
            require(old == null || old.snapshotDigest == row.snapshotDigest && old.fence == row.fence)
            if (row.recordCount == 0) {
                require(row.recordsDigest.isEmpty())
            } else {
                val last = requireNotNull(combinedDeliveryRecord(row.runId, row.revisionId, row.fence, row.recordsDigest))
                require(last.sequence == row.recordCount && last.chainDigest == dev.chungjungsoo.gptmobile.data.agent.CombinedCheckpointStorage.digest(last))
            }
            upsertCombinedDeliveryCheckpoint(row)
            return true
        }
        require(row.storageVersion == 1)
        val sealed = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(row.snapshotJson)
        require(sealed.inputDigest == row.snapshotDigest && sealed.contentDigest() == row.snapshotDigest)
        old?.let {
            require(it.snapshotDigest == row.snapshotDigest && it.fence == row.fence)
            val previous = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedRecordCheckpoint>(dev.chungjungsoo.gptmobile.data.agent.CombinedCheckpointStorage.restore(this, it).stateJson)
            require(state.records.take(previous.records.size) == previous.records) { "A committed record cannot be rewritten" }
        }
        val quality = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport>(row.attributionJson)
        require(quality.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(row.renderedAnswer) && quality.passages.all { it.matches(row.renderedAnswer) })
        upsertCombinedDeliveryCheckpoint(row)
        return true
    }

    @Query("SELECT * FROM answer_segments WHERE runId = :runId ORDER BY sequence")
    suspend fun rawAnswerSegments(runId: String): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment>

    suspend fun answerSegments(runId: String): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment> {
        val run = rawRecoveryRun(runId)
        val message = run?.let { rawRecoveryMessage(it.assistantMessageId) }
        if (message?.currentRunId == runId && message.combinedManifest != null) {
            val complete = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, message)
            return dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain.append(emptyList(), runId, message.ownershipFence, complete.content, complete.timeline)
        }
        return rawAnswerSegments(runId)
    }

    @Query("SELECT answer_segments.* FROM answer_segments JOIN agent_runs ON agent_runs.run_id = answer_segments.runId WHERE agent_runs.chat_id = :chatId ORDER BY answer_segments.runId, answer_segments.sequence")
    suspend fun answerSegmentsForChat(chatId: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment>

    @Insert
    suspend fun insertAnswerSegments(segments: List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment>)

    @Query("DELETE FROM answer_segments WHERE runId = :runId")
    suspend fun clearAnswerSegments(runId: String)

    @Query("UPDATE answer_segments SET runId = :archivedRunId WHERE runId = :runId")
    suspend fun archiveCombinedSegments(runId: String, archivedRunId: String)

    @Query("UPDATE agent_runs SET ownership_fence = :nextFence WHERE run_id = :runId AND ownership_fence = :expectedFence AND status = 'RUNNING'")
    suspend fun advanceCombinedFence(runId: String, expectedFence: Long, nextFence: Long): Int

    /** A Research fallback replaces one exact draft under the live run's ownership fence. */
    @Transaction
    suspend fun replaceResearchDraft(runId: String, expectedFence: Long, previousDigest: String, text: String): MessageV2? {
        val run = recoveryRun(runId) ?: return null
        if (run.status != "RUNNING" || run.ownershipFence != expectedFence || runId.startsWith("combined-synthesis:")) return null
        val current = rawRecoveryMessage(run.assistantMessageId) ?: return null
        if (current.currentRunId != runId || current.ownershipFence != expectedFence || dev.chungjungsoo.gptmobile.data.research.researchHash(current.content) != previousDigest) return null
        require(text.isNotBlank())
        val nextFence = Math.addExact(expectedFence, 1L)
        check(advanceCombinedFence(runId, expectedFence, nextFence) == 1)
        val now = System.currentTimeMillis() / 1000
        val previous = current.snapshotLatestAssistantRevision(now)
        val timeline = current.timeline.filterNot { it.type == dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT } +
            dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = text)
        val replacement = current.copy(content = text, timeline = timeline, ownershipFence = nextFence, revisions = listOfNotNull(previous) + current.revisions, activeRevisionIndex = ACTIVE_REVISION_LATEST)
        // The old draft is retained in the message revision. Its segment chain
        // belongs to the old fence and cannot be reused by the replacement.
        clearAnswerSegments(runId)
        preserveCombinedPrefix(replacement)
        updateMessage(replacement, dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.PREPEND.takeIf { previous != null })
        return replacement
    }

    /** Archive old bytes and citations, advance ownership, and replace the live revision together. */
    @Transaction
    suspend fun replaceCombinedAnswer(
        runId: String,
        expectedFence: Long,
        candidate: dev.chungjungsoo.gptmobile.data.agent.CombinedReplacementCandidate
    ): MessageV2? {
        val run = recoveryRun(runId) ?: return null
        if (!runId.startsWith("combined-synthesis:") || run.status != "RUNNING" || run.ownershipFence != expectedFence) return null
        val current = rawRecoveryMessage(run.assistantMessageId) ?: return null
        if (current.currentRunId != runId || current.ownershipFence != expectedFence) return null
        val report = current.timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality ?: return null
        if (report.revisionId != candidate.previousRevisionId || dev.chungjungsoo.gptmobile.data.research.researchHash(current.content) != candidate.previousDigest) return null
        require(candidate.text.isNotBlank() && candidate.revisionId.isNotBlank() && candidate.revisionId != candidate.previousRevisionId)
        require(candidate.report.revisionId == candidate.revisionId && candidate.report.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(candidate.text))
        val nextFence = Math.addExact(expectedFence, 1L)
        val archiveId = "combined-synthesis:revision:${candidate.previousRevisionId}:${java.util.UUID.randomUUID()}"
        val now = System.currentTimeMillis() / 1000
        insertRun(
            run.copy(
                runId = archiveId,
                status = "COMPLETED",
                completedAt = now,
                terminalError = "REVISION_REPLACED",
                gatewayJobId = null,
                gatewayBaseUrl = null,
                gatewayLastSequence = -1,
                inputTokens = null,
                outputTokens = null,
                totalTokens = null,
                displayRole = "INTERNAL"
            )
        )
        archiveCombinedSegments(runId, archiveId)
        check(advanceCombinedFence(runId, expectedFence, nextFence) == 1)
        val timeline = current.timeline.filterNot {
            it.type == dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT || it.combinedQuality != null
        } + listOf(
            dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = candidate.text),
            dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, combinedQuality = candidate.report)
        )
        val previous = current.snapshotLatestAssistantRevision(now)?.copy(runId = archiveId)
        val replaced = current.copy(
            content = candidate.text,
            timeline = timeline,
            ownershipFence = nextFence,
            revisions = listOfNotNull(previous) + current.revisions,
            activeRevisionIndex = ACTIVE_REVISION_LATEST,
            createdAt = now
        )
        updateMessage(replaced, dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.PREPEND.takeIf { previous != null })
        preserveCombinedPrefix(replaced)
        return replaced
    }

    suspend fun preserveCombinedPrefix(message: MessageV2, final: Boolean = false) {
        val runId = message.currentRunId ?: return
        if (message.combinedManifest != null || message.content.isBlank()) return
        val combined = runId.startsWith("combined-synthesis:")
        val segments = rawAnswerSegments(runId)
        // A stale or replaced draft cannot extend a committed chain. Ordinary
        // checkpoints may contain transient provider text before a fenced repair.
        if (segments.any { it.fence != message.ownershipFence }) return
        val prefix = dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain.text(segments, runId, message.ownershipFence)
        if (!message.content.startsWith(prefix)) return
        val additions = dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain.append(
            segments,
            runId,
            message.ownershipFence,
            message.content,
            message.timeline,
            documentAware = !combined,
            final = combined || final
        )
        if (additions.isNotEmpty()) insertAnswerSegments(additions)
    }

    @Query("SELECT * FROM agent_runs WHERE run_id = :runId")
    suspend fun rawRecoveryRun(runId: String): AgentRun?

    @Query("SELECT * FROM messages_v2 WHERE message_id = :messageId")
    suspend fun rawRecoveryMessage(messageId: Int): MessageV2?

    @Query(
        """SELECT m.content, r.status FROM messages_v2 m JOIN agent_runs r ON r.run_id = m.current_run_id
            WHERE m.chat_id = :chatId AND m.message_id = :messageId AND r.run_id = :runId
            AND r.chat_id = m.chat_id AND r.assistant_message_id = m.message_id AND m.platform_type IS NOT NULL
            AND m.ownership_fence = :fence AND r.ownership_fence = :fence"""
    )
    fun observeSpeakingReply(chatId: Int, messageId: Int, runId: String, fence: Long): Flow<dev.chungjungsoo.gptmobile.data.voice.SpeakingReplyRow?>

    /** UI collectors may publish message and run changes at different times. */
    @Transaction
    suspend fun terminalVoiceReply(chatId: Int, messageId: Int, runId: String, expectedFence: Long): dev.chungjungsoo.gptmobile.data.voice.VoiceTerminalReply? {
        if (chatId <= 0 || messageId <= 0 || expectedFence < 0) return null
        val run = rawRecoveryRun(runId) ?: return null
        if (run.chatId != chatId || run.assistantMessageId != messageId || run.ownershipFence != expectedFence || run.status !in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal) return null
        val message = rawRecoveryMessage(messageId) ?: return null
        if (message.chatId != chatId || message.currentRunId != runId || message.ownershipFence != expectedFence || message.platformType == null) return null
        return dev.chungjungsoo.gptmobile.data.voice.VoiceTerminalReply(message.decodedArchiveText(), run)
    }

    @Transaction
    suspend fun restoreCombinedCandidate(runId: String): MessageV2? {
        val run = recoveryRun(runId) ?: return null
        if (run.status !in (dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal - "COMPLETED")) return null
        val current = recoveryMessage(run.assistantMessageId) ?: return null
        if (current.currentRunId != runId || current.ownershipFence != run.ownershipFence || current.content.isNotBlank()) return current
        val selected = current.revisions.getOrNull(current.activeRevisionIndex)
        val assessment = current.timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality
        val emptyWriter = assessment?.issues?.contains("NO_FINAL_OUTPUT_FROM_WRITER") == true
        // Keep a previous synthesis selected. A contributor must not masquerade
        // as the unified answer when the writer returned no answer at all.
        if (selected?.content?.isNotBlank() == true && (!emptyWriter || selected.runId?.startsWith("combined-synthesis:") == true)) return current
        val raw = run.synthesisSnapshot ?: return current
        if (run.synthesisKey != dev.chungjungsoo.gptmobile.data.research.researchHash(raw)) return current
        val snapshot = runCatching { LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw) }.getOrNull() ?: return current
        val checkpoint = if (snapshot.deliveryProtocol == "PASSAGES_V3") combinedDeliveryCheckpoint(runId, snapshot.liveRevisionId(runId)) else null
        if (checkpoint != null && checkpoint.renderedAnswer.isNotBlank()) {
            require(checkpoint.fence == run.ownershipFence && checkpoint.snapshotDigest == snapshot.inputDigest && checkpoint.snapshotJson == raw) { "COMBINED_CHECKPOINT_RECOVERY_OWNER_MISMATCH" }
            val savedReport = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport>(checkpoint.attributionJson)
            val owners = snapshot.sources.mapTo(hashSetOf()) { it.platformUid }
            require(savedReport.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(checkpoint.renderedAnswer)) { "COMBINED_CHECKPOINT_RECOVERY_DIGEST_MISMATCH" }
            require(savedReport.passages.all { owners.containsAll(it.profileUids) && it.links.all { link -> owners.containsAll(link.profileUids) } }) { "COMBINED_CHECKPOINT_RECOVERY_ATTRIBUTION_MISMATCH" }
            val report = dev.chungjungsoo.gptmobile.data.agent.CombinedCommittedDraft.report(checkpoint.renderedAnswer, checkpoint.revisionId, savedReport.passages, owners)
                .copy(status = run.status, issues = listOf("RECOVERED_COMMITTED_DRAFT"))
            dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPublication.validate(checkpoint.renderedAnswer, report)
            val restored = current.copy(
                content = checkpoint.renderedAnswer,
                activeRevisionIndex = ACTIVE_REVISION_LATEST,
                timeline = current.timeline.filter { it.type != dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT && it.combinedQuality == null } + listOf(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = checkpoint.renderedAnswer),
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, content = "Saved Combined draft restored. The answer is unfinished and has not passed final checks.", combinedQuality = report)
                )
            )
            // Recovery must restore the same prefix used by the retry integrity
            // check, including when no streaming UI checkpoint was published.
            preserveCombinedPrefix(restored)
            updateMessage(restored)
            return restored
        }
        if (emptyWriter && assessment != null) {
            val notice = dev.chungjungsoo.gptmobile.data.agent.deterministicCombinedFallback(snapshot.sources, Int.MAX_VALUE, snapshot.answerContract?.maximumWords)
            if (notice != null && assessment.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(notice)) {
                dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPublication.validate(notice, assessment)
                val restored = current.copy(
                    content = notice,
                    activeRevisionIndex = ACTIVE_REVISION_LATEST,
                    timeline = current.timeline.filter { it.type != dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT } +
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = notice)
                )
                preserveCombinedPrefix(restored)
                updateMessage(restored)
                return restored
            }
        }
        val source = snapshot.sources.firstOrNull { it.platformUid == current.platformType && it.content.isNotBlank() } ?: return current
        val existing = current.revisions.indexOfFirst { revision ->
            revision.runId == source.attemptId && (source.rawContentDigest.ifBlank { source.sourceDigest } == dev.chungjungsoo.gptmobile.data.research.researchHash(revision.content) || source.content == revision.content)
        }
        val restored = if (existing >= 0) {
            current.copy(activeRevisionIndex = existing)
        } else {
            current.copy(
                revisions = current.revisions + dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision(source.content, createdAt = source.createdAt ?: run.createdAt, runId = source.attemptId),
                activeRevisionIndex = current.revisions.size
            )
        }
        updateMessage(restored, dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.APPEND.takeIf { existing < 0 })
        return restored
    }

    suspend fun publishLocalCombinedAssembly(runId: String, expectedFence: Long): MessageV2? {
        val run = recoveryRun(runId) ?: return null
        val expected = rawRecoveryMessage(run.assistantMessageId) ?: return null
        val current = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, expected.decodedArchiveText())
        if (run.status != "QUEUED" || current.currentRunId != runId || current.ownershipFence != expectedFence || run.ownershipFence != expectedFence) return null
        val raw = run.synthesisSnapshot ?: return null
        if (run.synthesisKey != dev.chungjungsoo.gptmobile.data.research.researchHash(raw)) return null
        val snapshot = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw)
        if (snapshot.localAssemblyReason == null || snapshot.version < 6 || snapshot.inputDigest != snapshot.contentDigest() || snapshot.sources.isEmpty()) return null
        if (recoveryMessage(run.userMessageId) != snapshot.userMessage) return null
        val assembled = dev.chungjungsoo.gptmobile.data.agent.deterministicCombinedFallback(
            snapshot.sources,
            maxCharacters = Int.MAX_VALUE,
            maximumWords = snapshot.answerContract?.maximumWords
        ) ?: return null
        val owners = snapshot.sources.mapTo(hashSetOf()) { it.platformUid }
        val report = dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport(
            version = 6,
            answerDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(assembled), complete = false,
            status = "SYNTHESIS_UNAVAILABLE", deliveredScopeStatus = "PARTIAL", correctionRequired = true,
            wordCount = dev.chungjungsoo.gptmobile.data.agent.visibleWordCount(assembled), displayedCharacters = assembled.length,
            issues = listOf(snapshot.localAssemblyReason, "NO_UNIFIED_ANSWER_PUBLISHED"),
            consideredProfileUids = owners, includedProfileUids = owners,
            revisionId = snapshot.revisionId, displayableDraft = true, sourceLinkStatus = "NOT_ASSESSED",
            finalAssessment = true, assessmentStage = "FINAL_DISPLAY"
        )
        val published = current.copy(
            content = assembled,
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = assembled),
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, content = "No unified answer was published. Original contributor responses remain available for retry.", combinedQuality = report)
            )
        )
        val staged = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.stage(this, published, run, "FAILED")
        return commitLocalCombinedAssembly(published, runId, expectedFence, expected, staged)
    }

    @Transaction
    suspend fun commitLocalCombinedAssembly(
        published: MessageV2,
        runId: String,
        expectedFence: Long,
        expectedCurrent: MessageV2,
        staged: dev.chungjungsoo.gptmobile.data.agent.StagedCombinedDocument?
    ): MessageV2? {
        val run = recoveryRun(runId) ?: return null
        val current = rawRecoveryMessage(run.assistantMessageId) ?: return null
        if (run.status != "QUEUED" || run.ownershipFence != expectedFence || current != expectedCurrent || current.currentRunId != runId || current.ownershipFence != expectedFence) return null
        if (!validCombinedPublication(run)) return null
        val at = System.currentTimeMillis() / 1000
        val persisted = staged?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.commit(this, it, run, published) } ?: published
        preserveCombinedPrefix(persisted)
        rawUpdateMessage(persisted)
        publishReply(run, published, "FAILED", at)
        updateRunStatus(runId, "FAILED", run.startedAt, at, "NO_UNIFIED_ANSWER_PUBLISHED")
        if (getChatRoom(run.chatId)?.isArchived == true) setArchivedWithCompression(run.chatId, true)
        return published
    }

    /** A failed writer can expose an owned, public-source compilation without another provider request. */
    suspend fun publishRetainedCombinedFallback(runId: String, expectedFence: Long, maxCharacters: Int, reason: String): MessageV2? {
        if (!dev.chungjungsoo.gptmobile.data.agent.CombinedFallbackEligibility.allows(reason)) return null
        val run = recoveryRun(runId) ?: return null
        if (run.displayRole != "COMBINED_FINAL" || run.status !in setOf("RUNNING", "QUEUED")) return null
        val current = recoveryMessage(run.assistantMessageId) ?: return null
        if (current.currentRunId != runId || current.ownershipFence != expectedFence || current.content.isNotBlank()) return null
        val raw = run.synthesisSnapshot ?: return null
        if (run.synthesisKey != dev.chungjungsoo.gptmobile.data.research.researchHash(raw)) return null
        val snapshot = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw)
        if (snapshot.version < 6 || snapshot.inputDigest != snapshot.contentDigest() || snapshot.committedPrefix.isNotBlank() || snapshot.sources.any { it.localOnly }) return null
        val text = dev.chungjungsoo.gptmobile.data.agent.deterministicCombinedFallback(snapshot.sources, maxCharacters, (snapshot.answerContract ?: dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPolicy.from(snapshot.userMessage.content)).maximumWords) ?: return null
        val mapping = dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerMappings.get(text, snapshot.sources)
        val account = dev.chungjungsoo.gptmobile.data.agent.CombinedSourcePreservation.account(text, snapshot.sources)
        val owners = snapshot.sources.mapTo(linkedSetOf()) { it.platformUid }
        val report = dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport(
            version = 6, answerDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(text), complete = false,
            status = "FALLBACK_SOURCE_COMPILATION", deliveredScopeStatus = "PARTIAL", correctionRequired = true,
            issues = listOf("WRITER_ADMISSION_FAILED_LOCAL_COMPILATION", "NO_FINAL_OUTPUT_FROM_WRITER"),
            wordCount = dev.chungjungsoo.gptmobile.data.agent.visibleWordCount(text), displayedCharacters = text.length,
            passages = emptyList(), sourceDispositions = account.dispositions, claimMapping = mapping,
            consideredProfileUids = owners, includedProfileUids = owners, representedProfileUids = mapping.links.flatMapTo(linkedSetOf()) { it.profileUids },
            revisionId = snapshot.liveRevisionId(runId), finalAssessment = true, assessmentStage = "FINAL_DISPLAY", displayableDraft = true,
            fullyLinkedClaims = mapping.claims.count { it.fullyLinked }, partialSourceLinks = mapping.claims.count { it.status == "PARTIAL" },
            unresolvedSourceLinks = mapping.claims.count { it.status in setOf("UNMATCHED", "NOT_EVALUATED") }
        )
        dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPublication.validate(text, report)
        val published = current.copy(
            content = text,
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = text),
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, content = "Saved contributions; final writing requires resume.", combinedQuality = report)
            )
        )
        return published.takeIf { finishRunningWithMessage(it, runId, "FAILED", System.currentTimeMillis() / 1000, reason) }
    }

    @Transaction
    suspend fun publishCombinedFallback(runId: String, expectedFence: Long, sourceProfileUid: String? = null): MessageV2? {
        val prior = recoveryRun(runId) ?: return null
        val current = recoveryMessage(prior.assistantMessageId) ?: return null
        if (current.currentRunId != runId || current.ownershipFence != expectedFence || prior.ownershipFence != expectedFence) return null
        if (sourceProfileUid != null && prior.status !in (dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal - "CANCELED")) return null
        if (sourceProfileUid == null && prior.status != "QUEUED") return null
        val raw = prior.synthesisSnapshot ?: return null
        if (prior.synthesisKey != dev.chungjungsoo.gptmobile.data.research.researchHash(raw)) return null
        val snapshot = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw)
        if (snapshot.version >= 6 && snapshot.inputDigest != snapshot.contentDigest()) return null
        val original = recoveryMessage(prior.userMessageId) ?: return null
        if (original != snapshot.userMessage) return null
        val source = sourceProfileUid?.let { uid -> snapshot.sources.singleOrNull { it.platformUid == uid && it.content.isNotBlank() } ?: return null }
        val evidenceAvailable = snapshot.evidence.records.any { it.readable }
        val retainedFindings = evidenceAvailable || snapshot.sources.any { it.content.isNotBlank() }
        val text = source?.content ?: if (retainedFindings) {
            "A unified answer could not be completed. Evidence remains saved for retry; it has not been assembled into a checked answer."
        } else if (snapshot.combined?.requested?.acceptedResearch != null) {
            "Research could not complete a checked answer. No usable findings reached final delivery. Review the recorded stage failures and resume the saved task after its blocker is resolved."
        } else {
            "A unified answer could not be completed. No usable contributor response reached final delivery. Review the recorded failures before resuming the saved task."
        }
        val at = System.currentTimeMillis() / 1000
        val target = if (source != null) {
            val resumed = snapshot.copy(resumeFromRunId = runId, committedPrefix = "", deliveryResumeFromRevisionId = if (snapshot.deliveryProtocol == "PASSAGES_V3") snapshot.liveRevisionId(runId) else null)
            val resumedRaw = resumed.encode()
            persistAgentRetry(PersistAgentRetryRequest(original, current, dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft("combined-synthesis:" + UUID.randomUUID(), prior.profileUid, prior.providerSnapshot, prior.modelSnapshot, at, dev.chungjungsoo.gptmobile.data.research.researchHash(resumedRaw), resumedRaw), resumeCombinedFrom = runId)).assistantMessage
        } else {
            current
        }
        val receipt = dev.chungjungsoo.gptmobile.data.agent.CombinedFallbackReceipt(if (source != null) "USE_REPLY" else "EVIDENCE_ONLY", source?.platformUid, source?.attemptId, source?.completionStatus, dev.chungjungsoo.gptmobile.data.research.researchHash(text), snapshot.snapshotId, runId)
        val report = dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport(
            version = 6,
            answerDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(text),
            status = "PARTIAL",
            deliveredScopeStatus = "PARTIAL",
            wordCount = dev.chungjungsoo.gptmobile.data.agent.visibleWordCount(text),
            displayedCharacters = text.length,
            revisionId = UUID.randomUUID().toString(),
            issues = listOf(if (source != null) "EXPLICIT_CONTRIBUTOR_FALLBACK" else "NO_AUTHORIZED_WRITER"),
            finalAssessment = true,
            assessmentStage = "FINAL_DISPLAY",
            displayableDraft = true
        )
        val published = target.copy(
            content = text,
            activeRevisionIndex = ACTIVE_REVISION_LATEST,
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = text),
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    content = if (source != null) {
                        "This is one selected contributor response, not a combined synthesis."
                    } else if (retainedFindings) {
                        "No unified answer was completed. Evidence remains saved for retry."
                    } else {
                        "No unified answer was completed. Stage failures remain available for review."
                    },
                    combinedQuality = report,
                    combinedFallback = receipt,
                    researchDeliveryReceipt = if (source == null) {
                        dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt(
                            reportValidity = if (retainedFindings) dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.EVIDENCE_ONLY else dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.INCOMPLETE,
                            evidenceAvailable = evidenceAvailable,
                            packetDigest = snapshot.inputDigest,
                            revisionId = dev.chungjungsoo.gptmobile.data.research.researchHash(text),
                            issueCodes = listOf("NO_AUTHORIZED_WRITER"),
                            sourceIds = snapshot.evidence.records.filter { it.readable }.map { it.id },
                            retryEligible = true
                        )
                    } else {
                        null
                    }
                )
            )
        )
        return if (finishRunningWithMessage(published, requireNotNull(target.currentRunId), "FAILED", at, if (source != null) "EXPLICIT_CONTRIBUTOR_FALLBACK" else "NO_AUTHORIZED_WRITER")) published else null
    }

    /** A canceled job or superseded assistant revision must never be resurrected. */
    @Transaction
    suspend fun restoreGatewayAnswer(runId: String, jobId: String, content: String, completedAt: Long, terminalStatus: String = "COMPLETED", terminalError: String? = null): Boolean {
        require(terminalStatus in setOf("COMPLETED", "PARTIAL", "FAILED", "EVIDENCE_MISSING"))
        require(content.isNotBlank())
        require(terminalStatus != "COMPLETED" || terminalError == null)
        val run = recoveryRun(runId) ?: return false
        if (run.gatewayJobId != jobId || !dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.canReadSavedResult(run) || run.terminalError == "BACKUP_RESTORED") return false
        val message = recoveryMessage(run.assistantMessageId) ?: return false
        if (message.currentRunId != runId || message.chatId != run.chatId || message.ownershipFence != run.ownershipFence) return false
        val supersededStatus = message.timeline.any {
            it.runError != null ||
                it.profileFailure != null ||
                it.progressCheckpoint ||
                it.progressDeadline != null ||
                it.recoveryBlock != null ||
                it.recovery != null ||
                it.combinedFailure?.remoteJobStatus == "PENDING"
        }
        val source = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(
            transport = dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY,
            profileUid = run.profileUid,
            modelId = run.modelSnapshot,
            gatewayVerified = true
        )
        val restored = message.copy(
            content = content,
            createdAt = completedAt,
            revisions = if (supersededStatus || message.content.isNotBlank() && !content.startsWith(message.content)) listOfNotNull(message.snapshotLatestAssistantRevision(completedAt)) + message.revisions else message.revisions,
            activeRevisionIndex = ACTIVE_REVISION_LATEST,
            // Old failure and resume controls belong to the retained revision,
            // not the newly published answer. Confirmed tool history survives.
            timeline = message.timeline.filterNot {
                it.type == dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT ||
                    it.runError != null ||
                    it.profileFailure != null ||
                    it.progressCheckpoint ||
                    it.progressDeadline != null ||
                    it.recoveryBlock != null ||
                    it.recovery != null ||
                    it.combinedFailure?.remoteJobStatus == "PENDING"
            } +
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT, content = content, responseSource = source) +
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    content = "The saved Gateway answer was recovered without starting a new request.",
                    generation = dev.chungjungsoo.gptmobile.data.database.entity.GenerationReceipt(finishReason = "gateway_saved_result", responseSource = source),
                    runError = terminalError
                )
        )
        updateMessage(restored, dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.PREPEND.takeIf { restored.revisions.size == message.revisions.size + 1 })
        publishReply(run, restored, terminalStatus, completedAt)
        updateRunStatus(runId, terminalStatus, run.startedAt, completedAt, terminalError)
        cancelActiveToolEvents(runId, completedAt)
        return true
    }

    @Query("SELECT * FROM reply_publications WHERE logicalReplyKey = :key")
    suspend fun publication(key: String): dev.chungjungsoo.gptmobile.data.chat.ReplyPublication?

    @Query("SELECT COALESCE(MAX(publicationSequence), 0) + 1 FROM reply_publications")
    suspend fun nextPublicationSequence(): Long

    @Upsert
    suspend fun savePublication(row: dev.chungjungsoo.gptmobile.data.chat.ReplyPublication)

    suspend fun publishReply(run: AgentRun, message: MessageV2, status: String, at: Long) {
        if (!dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.visible(run.displayRole)) return
        if (status != "COMPLETED" && status !in (dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal - "COMPLETED")) return
        val answerText = dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote(message.content)
        // A host-created error message alone is not a partial answer publication.
        if (status != "COMPLETED" && answerText == message.content && dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage(message.content)) return
        val content = dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(answerText)
        if (content.isBlank()) return
        val channel = if (run.displayRole == dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.COMBINED) "combined" else run.profileUid
        val key = "${run.chatId}:${run.userMessageId}:$channel"
        val previous = publication(key)
        if (previous != null && previous.ownerFence > run.ownershipFence) return
        val quality = message.timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality
        val limitedCombinedDelivery = run.displayRole == dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.COMBINED &&
            quality?.let {
                !it.correctionRequired &&
                    it.complete &&
                    it.deliveredScopeStatus in setOf("COMPLETED", "COMPLETED_WITH_LIMITS") &&
                    it.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(message.content) &&
                    it.issues.none { issue -> issue in dev.chungjungsoo.gptmobile.data.agent.COMBINED_FRAMING_FAILURES }
            } != true
        val kind = if (status == "COMPLETED" && !limitedCombinedDelivery) "FINAL" else "PARTIAL"
        val digest = dev.chungjungsoo.gptmobile.data.research.researchHash(content)
        if (previous?.contentDigest == digest && previous.deliveryKind == kind && previous.ownerFence == run.ownershipFence) return
        savePublication(
            dev.chungjungsoo.gptmobile.data.chat.ReplyPublication(
                key, run.chatId, message.id, run.userMessageId, run.profileUid, run.displayRole, run.ownershipFence,
                (previous?.committedRevision ?: 0L) + 1, at, nextPublicationSequence(),
                previous?.acknowledgedRevision ?: 0L, kind, digest
            )
        )
    }

    @Query("SELECT * FROM pending_prompts WHERE id = :id AND userMessageId IS NULL")
    suspend fun pendingPrompt(id: String): dev.chungjungsoo.gptmobile.data.queue.PendingPrompt?

    @Query("SELECT * FROM workspace_records WHERE id = :id AND kind = 'github_checks'")
    suspend fun queuedGitHubCheckWatch(id: String): dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord?

    @Query("UPDATE pending_prompts SET userMessageId = :messageId WHERE id = :id AND userMessageId IS NULL")
    suspend fun consumePrompt(id: String, messageId: Int): Int

    @Query("SELECT id FROM pending_prompts WHERE chatId = :chatId AND userMessageId IS NULL ORDER BY position, id LIMIT 1")
    suspend fun firstPendingId(chatId: Int): String?

    @Transaction
    suspend fun markCombinedMergeUnavailable(chatId: Int, userMessageId: Int, rootBudgetId: String, reason: String? = null): Boolean {
        val rows = rawGetMessages(chatId).filter { it.linkedMessageId == userMessageId && it.platformType != null }
        val rowOwners = rows.associate { row -> row.id to row.currentRunId?.let { recoveryRun(it) } }
        val unfinishedOrCancelled = setOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "WAITING_REMOTE_JOB", "WAITING_FOR_APPROVAL", "CANCELED", "CANCELLED")
        if (rowOwners.values.any { it?.status in unfinishedOrCancelled }) return false
        val finalIdentity = combinedFinalMessage(chatId, userMessageId)
        val existingFinal = finalIdentity?.let { recoveryMessage(it.finalMessageId) }
        if (finalIdentity != null && (existingFinal == null || existingFinal.content.isNotBlank())) return false
        if (existingFinal != null && (existingFinal.chatId != chatId || existingFinal.linkedMessageId != userMessageId || existingFinal.platformType == null)) return false
        val matching = rows.filter { row -> row.timeline.any { it.combinedTurn?.rootBudgetId == rootBudgetId } }
        if (matching.isEmpty()) return false
        val owners = matching.mapNotNull { row -> rowOwners[row.id] }
        if (matching.any { row ->
                val owner = rowOwners[row.id]
                owner == null || owner.chatId != chatId || owner.userMessageId != userMessageId || owner.assistantMessageId != row.id || owner.profileUid != row.platformType || owner.ownershipFence != row.ownershipFence
            }
        ) {
            return false
        }
        val accepted = owners.firstOrNull()?.synthesisSnapshot?.let(dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn::decode)
        val user = recoveryMessage(userMessageId)?.takeIf { it.chatId == chatId && it.platformType == null } ?: return false
        val emptyResearch = accepted?.takeIf { it.context.requested.acceptedResearch != null && matching.all { row -> row.content.isBlank() } }
        if (emptyResearch != null && existingFinal?.currentRunId != null) return false
        if (emptyResearch != null &&
            (
                emptyResearch.context.chatId != chatId ||
                    emptyResearch.context.requested.userPrompt != user.content ||
                    matching.mapNotNull { it.platformType }.toSet() != emptyResearch.context.requested.participantUids.toSet() ||
                    matching.size != emptyResearch.context.requested.participantUids.size ||
                    runCatching {
                        emptyResearch.acceptedTask?.validate(user)
                        emptyResearch.context.acceptedTask?.validate(user)
                    }.isFailure ||
                    owners.any { owner ->
                        owner.status !in setOf("FAILED", "INTERRUPTED", "BLOCKED", "EVIDENCE_MISSING", "PARTIAL", "COMPLETED") ||
                            dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(owner.synthesisSnapshot)?.context?.let {
                                it.rootBudgetId == rootBudgetId && it.chatId == chatId && it.requested == emptyResearch.context.requested && it.acceptedTask == emptyResearch.context.acceptedTask
                            } != true
                    }
                )
        ) {
            return false
        }
        matching.forEach { row ->
            updateMessage(
                row.copy(
                    timeline = row.timeline.map { item ->
                        item.combinedTurn?.takeIf { it.rootBudgetId == rootBudgetId }?.let { marker ->
                            item.copy(combinedTurn = marker.copy(deliveryStatus = "MERGE_UNAVAILABLE", deliveryReason = reason?.take(500)))
                        } ?: item
                    }
                )
            )
        }
        // Terminal, empty Research contributors still need one owned status reply.
        // Reuse the existing final-slot transaction and partial publication path;
        // this does not elect a model, infer evidence, or dispatch another request.
        if (emptyResearch != null && existingFinal?.currentRunId == null) {
            val context = emptyResearch.context
            val owner = owners.firstOrNull { it.profileUid == context.requested.preferredOwnerUid } ?: owners.first()
            val raw = dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot(
                version = 6, userMessage = user, history = emptyList(), replies = emptyList(), sources = emptyList(),
                prompt = "", profileUid = owner.profileUid, model = owner.modelSnapshot, systemPrompt = "", configKey = "local-research-status",
                combined = context.forRole(dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.SYNTHESIS, owner.profileUid),
                acceptedTools = emptyResearch.tools, snapshotId = UUID.randomUUID().toString(), acceptedTask = emptyResearch.acceptedTask
            ).seal().encode()
            val runId = "combined-synthesis:" + UUID.randomUUID()
            val slot = existingFinal ?: MessageV2(chatId = chatId, linkedMessageId = userMessageId, platformType = owner.profileUid, content = "")
                .let { it.copy(id = insertMessage(it).toInt()) }
            if (finalIdentity == null) insertCombinedFinalMessage(dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage(chatId, userMessageId, slot.id))
            persistAgentRetry(
                PersistAgentRetryRequest(
                    user,
                    slot,
                    dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft(runId, owner.profileUid, owner.providerSnapshot, owner.modelSnapshot, synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(raw), synthesisSnapshot = raw)
                )
            ).let { check(publishCombinedFallback(it.run.runId, it.run.ownershipFence) != null) { "RESEARCH_STATUS_PUBLICATION_REJECTED" } }
        }
        return true
    }

    // Match observeActive at the transaction boundary. A suspended answer still owns the turn.
    @Query("SELECT COUNT(*) FROM agent_runs WHERE chat_id = :chatId AND status IN ('QUEUED', 'RUNNING', 'WAITING_PROVIDER_LIMIT', 'WAITING_MEMORY', 'WAITING_REMOTE_JOB')")
    suspend fun activeRunCount(chatId: Int): Int

    @Query("SELECT * FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NOT NULL AND linked_message_id = (SELECT message_id FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NULL ORDER BY created_at DESC, message_id DESC LIMIT 1)")
    suspend fun rawLatestAssistantMessages(chatId: Int): List<MessageV2>

    /** Keep the handoff from primary replies to synthesis ahead of queued input. */
    @Transaction
    suspend fun queuedTurnReady(chatId: Int, pausedProfiles: Set<String> = emptySet()): Boolean {
        if (activeRunCount(chatId) > 0) return false
        val room = getChatRoom(chatId) ?: return false
        if (room.conversationMode != dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED) return true
        val latest = latestAssistantMessages(chatId)
        val accepted = latest.asSequence().flatMap { it.timeline.asSequence() }.mapNotNull { it.combinedTurn }.firstOrNull()
        if (latest.any { it.timeline.any { item -> item.combinedTurn?.deliveryStatus == "MERGE_UNAVAILABLE" } }) return true
        if (accepted != null &&
            latest.filter { it.timeline.any { item -> item.combinedTurn != null } }.all {
                it.timeline.any { item -> item.combinedTurn?.deliveryStatus == "CANDIDATE_CANCELED" }
            }
        ) {
            return true
        }
        val participants = accepted?.participantUids?.toSet() ?: (room.activePlatform.toSet() - pausedProfiles)
        if (participants.isEmpty()) return true
        val replies = latest.filter { it.platformType in participants }
        if (replies.mapNotNull { it.platformType }.toSet() != participants) return true
        val runIds = replies.map { it.currentRunId }
        if (runIds.any { it.isNullOrBlank() || it.startsWith("combined-synthesis:") }) return true
        // With one unpaused profile a direct gallery fills the whole roster, but has no synthesis step.
        val gallery = latest.singleOrNull()?.takeIf { reply ->
            accepted == null &&
                reply.timeline.any { item ->
                    item.type == AssistantTimelineItemType.TEXT &&
                        item.outputLineage?.origin == OutputOrigin.APPLICATION_REPORT &&
                        item.photoGroups.any { it.photos.isNotEmpty() }
                }
        }
        for (id in runIds) {
            val run = recoveryRun(id!!) ?: return true
            if (gallery != null &&
                run.displayRole == ReplyDisplayRole.DIRECT &&
                run.assistantMessageId == gallery.id &&
                run.ownershipFence == gallery.ownershipFence
            ) {
                return true
            }
        }
        return replies.none {
            val content = it.effectiveContent().trim()
            content.isNotEmpty() && !dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage(content)
        }
    }

    /** Fresh user-authorized scope, without copying any saved response/evidence/attachments. */
    @Transaction
    suspend fun createEvidenceFreeRetry(sourceChatId: Int, question: String, profileUid: String, model: String, now: Long): ChatRoomV2 {
        val source = requireNotNull(getChatRoom(sourceChatId)) { "The source conversation was deleted." }
        require(question.isNotBlank() && profileUid.isNotBlank())
        val draft = ChatRoomV2(
            title = question.replace('\n', ' ').take(50),
            enabledPlatform = listOf(profileUid),
            activePlatform = listOf(profileUid),
            createdAt = now,
            updatedAt = now,
            isTemporary = source.isTemporary,
            privacyModeLocked = source.privacyModeLocked
        )
        val room = draft.copy(id = insertChatRoom(draft).toInt())
        val user = insertMessage(MessageV2(chatId = room.id, content = question, platformType = null, createdAt = now)).toInt()
        insertMessage(MessageV2(chatId = room.id, content = "", platformType = profileUid, linkedMessageId = user, createdAt = now))
        upsertModels(listOf(ChatPlatformModelV2(room.id, profileUid, model, now)))
        return room
    }

    @Transaction
    suspend fun persistAgentTurn(request: PersistAgentTurnRequest): PersistAgentTurnResult {
        var queuedRecovery: dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor? = null
        var queuedRecoveryNotice = "Reconciling the saved GitHub approval from its original task."
        request.queuedPromptId?.let { id ->
            val pending = requireNotNull(pendingPrompt(id)) { "Queued input has already been dispatched or removed." }
            require(pending.chatId == request.chatRoom.id && !pending.paused)
            val currentRoom = requireNotNull(getChatRoom(pending.chatId))
            val accepted = pending.details().tools.combined
            val permitted = accepted?.requested?.participantUids ?: currentRoom.activePlatform
            require(request.runs.isNotEmpty() && request.runs.all { it.profileUid in permitted && it.profileUid !in request.queuedPausedProfiles }) { "A queued profile was removed or paused. Review the queued input before resuming it." }
            if (accepted != null) {
                require(
                    request.runs.all { draft ->
                        val frozen = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.context(draft.synthesisSnapshot)
                        frozen?.requested == accepted.requested && draft.modelSnapshot == accepted.requested.requestedModels[draft.profileUid]
                    }
                ) { "Queued Combined policy changed during dispatch." }
            }
            require(firstPendingId(pending.chatId) == id) { "Queue order changed." }
            require(queuedTurnReady(pending.chatId, request.queuedPausedProfiles)) { "Conversation is still running or awaiting its combined answer." }
            require(pending.text == request.userMessage.content && pending.details().attachments == request.userMessage.attachments) { "Queued input was edited." }
            val ciContinuation = pending.details().githubCiWatch
            require(ciContinuation == null || pending.details().recovery != null) { "The queued CI continuation has lost its original task." }
            pending.details().recovery?.let { descriptor ->
                val original = requireNotNull(rawRecoveryMessage(descriptor.sourceMessageId)) { "The queued continuation's original task is unavailable." }
                val github = pending.details().tools.github
                val typedContinuationMatches = if (ciContinuation == null) {
                    val handoff = pending.details().gatewayHandoff
                    if (handoff == null) {
                        dev.chungjungsoo.gptmobile.data.github.GitHubNativeContinuation.matches(pending.text)
                    } else {
                        val owner = recoveryRun(handoff.runId)
                        owner != null &&
                            owner.chatId == pending.chatId &&
                            owner.gatewayJobId == handoff.jobId &&
                            owner.profileUid == handoff.profileUid &&
                            owner.modelSnapshot == handoff.model &&
                            owner.status != "CANCELED" &&
                            request.runs.singleOrNull()?.let { it.profileUid == handoff.profileUid && it.modelSnapshot == handoff.model && it.providerSnapshot == owner.providerSnapshot } == true &&
                            handoff.matchesRecovery(pending.text, descriptor)
                    }
                } else {
                    val watch = dev.chungjungsoo.gptmobile.data.github.GitHubCiWatchContinuation.decode(queuedGitHubCheckWatch(ciContinuation.watchId))
                    val prior = recoveryRun(descriptor.generationId)
                    watch != null &&
                        prior != null &&
                        request.runs.singleOrNull()?.modelSnapshot == prior.modelSnapshot &&
                        request.runs.singleOrNull()?.providerSnapshot == prior.providerSnapshot &&
                        ciContinuation.matches(pending, watch, prior, original, currentRoom)
                }
                require(
                    github != null &&
                        accepted == null &&
                        request.runs.singleOrNull()?.profileUid == github.mainProfileUid &&
                        original.chatId == pending.chatId &&
                        original.platformType == null &&
                        descriptor.rootWorkId == "${pending.chatId}:${original.id}" &&
                        descriptor.action == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN &&
                        !descriptor.allowNewToolBudget &&
                        !descriptor.allowUndispatchedBudgetRetry &&
                        typedContinuationMatches
                ) { "The queued approval continuation no longer matches its original task." }
                queuedRecovery = descriptor
                if (ciContinuation != null) queuedRecoveryNotice = "Continuing the saved GitHub diagnosis after its watched checks finished."
                if (pending.details().gatewayHandoff != null) queuedRecoveryNotice = "Returning the original Gateway task's saved tool results before starting the queued instruction."
            }
        }
        val pinnedRequestRoom = request.chatRoom.let { original ->
            val room = original.copy(privacyModeEnabled = original.privacyModeEnabled || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active())
            if (room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED && room.combinedPrimaryUid == null) room.copy(combinedPrimaryUid = room.activePlatform.firstOrNull()) else room
        }
        val chatRoom = if (request.chatRoom.id == 0) {
            pinnedRequestRoom.copy(id = insertChatRoom(pinnedRequestRoom).toInt())
        } else {
            val current = requireNotNull(getChatRoom(request.chatRoom.id))
            val submittedDraft = request.queuedPromptId == null &&
                current.draftText.orEmpty() == request.userMessage.content &&
                runCatching { kotlinx.serialization.json.Json.decodeFromString<List<dev.chungjungsoo.gptmobile.data.model.ChatAttachment>>(current.draftAttachments) }.getOrNull() == request.userMessage.attachments
            // A queue worker may have read this room before the user changed membership.
            val roomSnapshot = (if (request.queuedPromptId == null) pinnedRequestRoom else current).let { room ->
                if (room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED) room.copy(combinedPrimaryUid = current.combinedPrimaryUid ?: room.combinedPrimaryUid ?: room.activePlatform.firstOrNull()) else room
            }
            val merged = roomSnapshot.copy(draftText = if (submittedDraft) null else current.draftText, draftAttachments = if (submittedDraft) "[]" else current.draftAttachments, draftUpdatedAt = if (submittedDraft) null else current.draftUpdatedAt, lastShareToken = current.lastShareToken, privacyModeEnabled = roomSnapshot.privacyModeEnabled || current.privacyModeEnabled || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active(), privacyModeLocked = roomSnapshot.privacyModeLocked || current.privacyModeLocked)
            updateChatRoom(merged)
            merged
        }
        val userMessage = request.userMessage.copy(chatId = chatRoom.id).let { message ->
            if (message.id == 0) {
                val recorded = message.copy(
                    timeline = message.timeline.filterNot { it.privacyProtection != null } +
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                            type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                            privacyProtection = dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(
                                message.content,
                                emptyList(),
                                confirmed = !chatRoom.privacyModeLocked && !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
                            )
                        )
                )
                recorded.copy(id = insertMessage(recorded).toInt())
            } else {
                val saved = requireNotNull(rawRecoveryMessage(message.id)?.decodedArchiveText())
                require(saved.chatId == chatRoom.id && saved.platformType == null) { "The saved user message changed." }
                val evidence = if (saved.content == message.content) {
                    saved.timeline.filter { it.privacyProtection != null }
                } else {
                    listOf(
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                            type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                            privacyProtection = dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(
                                message.content,
                                emptyList(),
                                confirmed = !chatRoom.privacyModeLocked && !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
                            )
                        )
                    )
                }
                val retained = message.copy(timeline = message.timeline.filterNot { it.privacyProtection != null } + evidence)
                updateMessage(retained)
                retained
            }
        }
        val assistantMessages = request.runs.map { draft ->
            MessageV2(
                chatId = chatRoom.id,
                content = "",
                linkedMessageId = userMessage.id,
                platformType = draft.profileUid,
                currentRunId = draft.runId,
                createdAt = draft.createdAt,
                timeline = listOfNotNull(
                    queuedRecovery?.let { descriptor ->
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                            type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                            content = queuedRecoveryNotice,
                            recovery = descriptor.copy(generationId = draft.runId)
                        )
                    },
                    dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.context(draft.synthesisSnapshot)?.let { context ->
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                            type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                            combinedTurn = dev.chungjungsoo.gptmobile.data.context.CombinedTurnHistory.accepted(context.copy(chatId = chatRoom.id, profileUid = draft.profileUid))
                        )
                    }
                )
            ).let { it.copy(id = insertMessage(it).toInt()) }
        }
        val runs = request.runs.zip(assistantMessages) { draft, assistantMessage ->
            AgentRun(
                runId = draft.runId,
                chatId = chatRoom.id,
                userMessageId = userMessage.id,
                assistantMessageId = assistantMessage.id,
                profileUid = draft.profileUid,
                providerSnapshot = draft.providerSnapshot,
                modelSnapshot = draft.modelSnapshot,
                createdAt = draft.createdAt,
                synthesisKey = draft.synthesisKey,
                synthesisSnapshot = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(draft.synthesisSnapshot)?.let { accepted ->
                    val task = dev.chungjungsoo.gptmobile.data.agent.AcceptedTaskRef.from(userMessage)
                    val rebound = accepted.context.copy(chatId = chatRoom.id, acceptedTask = task)
                    accepted.copy(context = rebound, tools = accepted.tools.copy(combined = rebound), acceptedTask = task).encode()
                } ?: draft.synthesisSnapshot,
                displayRole = draft.displayRole ?: when {
                    chatRoom.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED -> "COMBINED_CONTRIBUTOR"
                    request.runs.size > 1 -> "MULTI_REPLY"
                    else -> "DIRECT_REPLY"
                }
            ).also { insertRun(it) }
        }
        upsertModels(
            request.chatPlatformModels.map { (profileUid, model) ->
                ChatPlatformModelV2(chatId = chatRoom.id, platformUid = profileUid, model = model)
            }
        )
        request.queuedPromptId?.let { check(consumePrompt(it, userMessage.id) == 1) }
        return PersistAgentTurnResult(chatRoom, userMessage, assistantMessages, runs)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM messages_v2 WHERE chat_id = :chatId)")
    suspend fun hasAcceptedChatMessages(chatId: Int): Boolean

    /** No transcript replacement: the empty-room check and configuration change share one transaction. */
    @Transaction
    suspend fun configureEmptyChat(chatRoom: ChatRoomV2, chatPlatformModels: Map<String, String>): ChatRoomV2 {
        require(chatRoom.id >= 0)
        val selected = chatRoom.activePlatform.filter(String::isNotBlank).distinct()
        val current = if (chatRoom.id == 0) {
            chatRoom
        } else {
            require(!hasAcceptedChatMessages(chatRoom.id)) { "This conversation has started. Its existing messages and settings are kept." }
            requireNotNull(getChatRoom(chatRoom.id)) { "This draft is no longer available." }
        }
        val configured = current.copy(
            // An autosaved draft can be upgraded by the picker. A stale editor cannot unlock it.
            privacyModeLocked = current.privacyModeLocked || chatRoom.privacyModeLocked,
            enabledPlatform = selected,
            activePlatform = selected,
            conversationMode = dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.normalize(chatRoom.conversationMode),
            combinedPrimaryUid = chatRoom.combinedPrimaryUid?.takeIf { it in selected && chatRoom.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED },
            updatedAt = chatRoom.updatedAt
        )
        val saved = if (configured.id == 0) {
            configured.copy(id = insertChatRoom(configured).toInt())
        } else {
            updateChatRoom(configured)
            configured
        }
        upsertModels(chatPlatformModels.filterKeys { it in selected }.map { (uid, model) -> ChatPlatformModelV2(chatId = saved.id, platformUid = uid, model = model) })
        return saved
    }

    @Transaction
    suspend fun saveChatSnapshot(
        chatRoom: ChatRoomV2,
        messages: List<MessageV2>,
        chatPlatformModels: Map<String, String>
    ) {
        require(chatRoom.id > 0)
        val current = requireNotNull(getChatRoom(chatRoom.id))
        val privacyLocked = chatRoom.privacyModeLocked || current.privacyModeLocked
        updateChatRoom(chatRoom.copy(draftText = current.draftText, draftAttachments = current.draftAttachments, draftUpdatedAt = current.draftUpdatedAt, lastShareToken = current.lastShareToken, privacyModeEnabled = chatRoom.privacyModeEnabled || current.privacyModeEnabled, privacyModeLocked = privacyLocked))

        val incomingIds = messages.asSequence().map(MessageV2::id).filter { it > 0 }.toSet()
        val removedMessages = getMessages(chatRoom.id).filter { it.id !in incomingIds }
        if (removedMessages.isNotEmpty()) deleteMessages(removedMessages)

        messages.forEach { message ->
            val saved = if (message.id > 0) requireNotNull(rawRecoveryMessage(message.id)?.decodedArchiveText()) { "The saved message was deleted." } else null
            require(saved == null || saved.chatId == chatRoom.id && saved.platformType == message.platformType) { "The saved message belongs to another conversation or role." }
            val persisted = retainSnapshotPrivacy(message.copy(chatId = chatRoom.id), saved, privacyLocked)
            if (persisted.id == 0) {
                insertMessage(persisted)
            } else {
                updateMessage(persisted)
            }
        }
        upsertModels(
            chatPlatformModels.map { (profileUid, model) ->
                ChatPlatformModelV2(chatId = chatRoom.id, platformUid = profileUid, model = model)
            }
        )
    }

    /** A reply edit owns one row. New turns and streamed answers elsewhere in the room remain independently owned. */
    @Transaction
    suspend fun saveTranscriptReply(userId: Int, before: MessageV2, after: MessageV2): Boolean {
        if (before.id != after.id || before.chatId != after.chatId || before.platformType == null || before.platformType != after.platformType) return false
        val parent = rawRecoveryMessage(userId) ?: return false
        if (parent.chatId != before.chatId || parent.platformType != null || before.linkedMessageId > 0 && before.linkedMessageId != userId) return false
        val room = getChatRoom(before.chatId) ?: return false
        if (before.id == 0) {
            if (rawGetMessages(room.id).any { it.linkedMessageId == userId && it.platformType == before.platformType }) return false
            insertMessage(retainSnapshotPrivacy(after.copy(linkedMessageId = userId), null, room.privacyModeLocked))
            return true
        }
        val raw = rawRecoveryMessage(before.id) ?: return false
        if (raw.chatId != room.id || raw.platformType != before.platformType || raw.ownershipFence != before.ownershipFence || raw.currentRunId != before.currentRunId) return false
        val saved = raw.decodedArchiveText()
        if (after == before.copy(activeRevisionIndex = after.activeRevisionIndex)) {
            if (saved.revisions.map { it.runId to it.createdAt } != before.revisions.map { it.runId to it.createdAt }) return false
            rawUpdateMessage(raw.copy(activeRevisionIndex = after.activeRevisionIndex))
            return true
        }
        val resolved = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, saved)
        if (before != saved && before != resolved) return false
        updateMessage(retainSnapshotPrivacy(after, resolved, room.privacyModeLocked))
        return true
    }

    /** A UI snapshot cannot restore or widen evidence changed by a later provider dispatch. */
    private fun retainSnapshotPrivacy(message: MessageV2, saved: MessageV2?, privacyLocked: Boolean): MessageV2 {
        fun timeline(
            text: String,
            incoming: List<AssistantTimelineItem>,
            priorText: String?,
            prior: List<AssistantTimelineItem>,
            pendingInput: Boolean = false
        ): List<AssistantTimelineItem> {
            val receipt = if (text == priorText) {
                prior.lastOrNull { it.type == AssistantTimelineItemType.NOTICE && it.privacyProtection != null }
                    ?.privacyProtection?.takeIf { it.validFor(text) }
            } else {
                PrivacyProtectionReceipt.create(text, emptyList(), confirmed = !pendingInput)
            }
            return incoming.filterNot { it.privacyProtection != null } + listOfNotNull(
                receipt?.let { AssistantTimelineItem(type = AssistantTimelineItemType.NOTICE, privacyProtection = it) }
            )
        }
        val sameOwner = saved?.currentRunId == message.currentRunId && saved?.ownershipFence == message.ownershipFence
        return message.copy(
            timeline = timeline(message.content, message.timeline, saved?.content?.takeIf { sameOwner }, saved?.timeline.orEmpty(), message.platformType == null && (privacyLocked || PrivacyModeStore.active())),
            revisions = message.revisions.map { revision ->
                val previous = saved?.revisions?.singleOrNull { it.runId == revision.runId && it.createdAt == revision.createdAt }
                val fromLatest = previous == null && revision.runId != null && revision.runId == saved?.currentRunId && revision.content == saved.content
                revision.copy(
                    timeline = timeline(
                        revision.content,
                        revision.timeline,
                        if (fromLatest) saved.content else previous?.content,
                        if (fromLatest) saved.timeline else previous?.timeline.orEmpty()
                    )
                )
            }
        )
    }

    @Transaction
    suspend fun regenerateCombinedTurn(
        userMessage: MessageV2,
        expectedOwner: MessageV2,
        drafts: List<dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft>,
        accepted: dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn
    ): PersistAgentTurnResult {
        val room = requireNotNull(getChatRoom(userMessage.chatId)) { "The conversation was deleted." }
        require(room.conversationMode == "COMBINED" && accepted.context.chatId == room.id && accepted.context.plan != null)
        require(accepted.context.requested.userPrompt == userMessage.content)
        require(drafts.map { it.profileUid } == accepted.context.requested.participantUids && drafts.map { it.runId }.distinct().size == drafts.size)
        require(drafts.all { it.modelSnapshot == accepted.context.requested.requestedModels[it.profileUid] && it.synthesisKey == null })
        val messages = rawGetMessages(room.id)
        val user = requireNotNull(messages.singleOrNull { it.id == userMessage.id && it.platformType == null })
        require(user.content == userMessage.content && user.attachments == userMessage.attachments) { "The original question changed before regeneration." }
        val rows = messages.filter { it.linkedMessageId == user.id && it.platformType != null }
        val finalId = combinedFinalMessage(room.id, user.id)?.finalMessageId
        val owner = requireNotNull(rows.singleOrNull { it.id == expectedOwner.id })
        require(owner.currentRunId == expectedOwner.currentRunId && owner.ownershipFence == expectedOwner.ownershipFence) { "The answer changed before regeneration." }
        accepted.revisionOf?.let { target ->
            val selectedRun = requireNotNull(recoveryRun(target.runId)) { "The selected answer run is unavailable." }
            target.validate(owner.decodedArchiveText(), selectedRun, requireDisplayedSelection = false)
            target.manifest?.let { reference ->
                val manifest = requireNotNull(combinedFinalManifest(reference.id)) { "The selected answer document is unavailable." }
                require(manifest.finalMessageId == owner.id && manifest.reference() == reference) { "The selected answer document owner changed." }
            }
            val selectedRoot = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.context(selectedRun.synthesisSnapshot)?.rootBudgetId
            val currentRoot = owner.currentRunId?.let { recoveryRun(it) }?.synthesisSnapshot?.let(dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn::context)?.rootBudgetId
            require(accepted.parentRootBudgetId == selectedRoot && target.parentRootBudgetId == selectedRoot) { "The selected answer lineage changed." }
            require(accepted.context.rootBudgetId.isNotBlank() && accepted.context.rootBudgetId != selectedRoot && accepted.context.rootBudgetId != currentRoot) { "An answer revision requires a newly accepted turn." }
        }
        require(rows.none { row -> row.currentRunId?.let { recoveryRun(it)?.status } in setOf("RUNNING", "QUEUED", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY") }) { "Stop all current contributors before regenerating." }
        require(drafts.all { it.profileUid in room.activePlatform }) { "Combined participants changed before regeneration." }
        val selected = drafts.mapTo(hashSetOf()) { it.profileUid }
        rows.filter { it.platformType !in selected || it.id == finalId }.forEach { old ->
            updateMessage(
                old.copy(
                    content = "", thoughts = "", timeline = emptyList(), combinedSources = emptyList(), attachments = emptyList(),
                    currentRunId = null, ownershipFence = Math.addExact(old.ownershipFence, 1L),
                    activeRevisionIndex = ACTIVE_REVISION_LATEST,
                    revisions = listOfNotNull(old.snapshotLatestAssistantRevision()) + old.revisions
                ),
                dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.PREPEND
            )
        }
        val record = accepted.encode()
        val created = drafts.map { draft ->
            val prior = rows.singleOrNull { it.platformType == draft.profileUid && it.id != finalId } ?: MessageV2(
                chatId = room.id,
                platformType = draft.profileUid,
                linkedMessageId = user.id,
                content = ""
            ).let { it.copy(id = insertMessage(it).toInt()) }
            persistAgentRetry(
                PersistAgentRetryRequest(
                    userMessage = user,
                    assistantMessage = prior.copy(combinedSources = emptyList()),
                    run = draft.copy(synthesisSnapshot = record, displayRole = "COMBINED_CONTRIBUTOR")
                )
            )
        }
        return PersistAgentTurnResult(room, user, created.map { it.assistantMessage }, created.map { it.run })
    }

    @Transaction
    suspend fun persistAgentRetry(request: PersistAgentRetryRequest): PersistAgentRetryResult {
        require(request.userMessage.id > 0 && request.assistantMessage.id > 0)
        require(request.userMessage.chatId == request.assistantMessage.chatId)

        if (request.freezeCombinedSources && request.run.synthesisKey != null) {
            var identity = combinedFinalMessage(request.userMessage.chatId, request.userMessage.id)
            if (identity == null) {
                val original = requireNotNull(recoveryMessage(request.assistantMessage.id))
                val historical = original.combinedSources.isNotEmpty() || original.currentRunId?.let { recoveryRun(it)?.synthesisKey } != null
                val slot = if (historical) {
                    original
                } else {
                    MessageV2(
                        chatId = original.chatId,
                        linkedMessageId = request.userMessage.id,
                        platformType = request.run.profileUid,
                        content = "",
                        createdAt = original.createdAt
                    ).let { it.copy(id = insertMessage(it).toInt()) }
                }
                identity = dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage(original.chatId, request.userMessage.id, slot.id)
                insertCombinedFinalMessage(identity)
            }
            if (identity.finalMessageId != request.assistantMessage.id) {
                val slot = requireNotNull(recoveryMessage(identity.finalMessageId))
                return persistAgentRetry(request.copy(assistantMessage = slot.copy(combinedSources = request.assistantMessage.combinedSources)))
            }
        }
        val current = requireNotNull(recoveryMessage(request.assistantMessage.id)) { "The answer slot was deleted." }
        val priorOwner = current.currentRunId?.let { recoveryRun(it) }
        val activeWait = priorOwner?.takeIf { it.status in setOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "QUEUED", "RUNNING") }
            ?.let { owner -> rawProviderWait(owner.runId)?.takeIf { it.fence == owner.ownershipFence && it.fence == current.ownershipFence } }
        check(activeWait == null || request.automaticAppendDecision != null) {
            "PROVIDER_WAIT_ALREADY_SCHEDULED: Saved work already owns this answer and will resume when the provider is eligible."
        }
        if (request.run.synthesisKey != null) {
            val decoder = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val incoming = request.run.synthesisSnapshot?.let { raw -> runCatching { decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw) }.getOrNull() }
            if (incoming != null && incoming.dispatchIdentity.isNotBlank()) {
                if (request.freezeCombinedSources) {
                    val membership = requireNotNull(getChatRoom(current.chatId)).activePlatform.toSet()
                    val expected = incoming.combined?.requested?.participantUids.orEmpty().filter { it in membership }.toSet()
                    val included = incoming.sources.map { it.platformUid }.toSet()
                    require(included.size == incoming.sources.size && included.all { it in expected }) { "COMBINED_MEMBERSHIP_CHANGED: Recheck the remaining input before dispatch." }
                    val quorum = incoming.collectionQuorum
                    if (quorum != null) {
                        require(quorum.matches(requireNotNull(incoming.combined).requested, incoming.acceptedTools?.allToolsDisabled == true, expected, included)) { "COMBINED_QUORUM_CHANGED: Recheck the accepted collection scope before dispatch." }
                        require(incoming.sources.all { it.completionStatus == "COMPLETED" && it.disposition != dev.chungjungsoo.gptmobile.data.database.entity.ContributionDisposition.USABLE_PARTIAL }) { "COMBINED_QUORUM_CHANGED: A majority requires completed usable replies." }
                    }
                    val rows = rawGetMessages(current.chatId).filter { it.linkedMessageId == request.userMessage.id && it.platformType != null && it.id != combinedFinalMessage(current.chatId, request.userMessage.id)?.finalMessageId }
                    (expected - included).forEach { uid ->
                        val omitted = requireNotNull(rows.singleOrNull { it.platformType == uid }) { "A Combined contributor changed." }
                        val omittedRun = omitted.currentRunId?.let { recoveryRun(it) }
                        if (quorum != null) {
                            val acceptedTurn = omittedRun?.synthesisSnapshot?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(it) }
                            require(
                                quorum.matchesDeferred(uid, omitted.currentRunId, omittedRun?.status) &&
                                    omittedRun?.profileUid == uid &&
                                    omittedRun.chatId == current.chatId &&
                                    omittedRun.userMessageId == request.userMessage.id &&
                                    acceptedTurn?.context?.rootBudgetId == incoming.combined?.rootBudgetId &&
                                    acceptedTurn?.context?.requested?.requestedPolicyDigest == incoming.combined?.requested?.requestedPolicyDigest &&
                                    acceptedTurn?.tools?.allToolsDisabled == true
                            ) { "COMBINED_QUORUM_CHANGED: A deferred contributor settled or changed; recheck its current attempt." }
                        } else {
                            require(omittedRun?.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal && omitted.currentRunId in incoming.acknowledgedFailureAttempts) { "COMBINED_FAILURE_DECISION_REQUIRED: A skipped contributor needs an acknowledgement for its current attempt." }
                        }
                    }
                }
                val existing = synthesisRunsForTurn(current.chatId, request.userMessage.id).firstOrNull { run ->
                    run.synthesisSnapshot?.let { raw ->
                        runCatching { decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw) }.getOrNull()?.let { candidate ->
                            candidate.dispatchIdentity == incoming.dispatchIdentity && candidate.resumeFromRunId == incoming.resumeFromRunId
                        }
                    } == true
                }
                if (existing != null) return PersistAgentRetryResult(requireNotNull(recoveryMessage(existing.assistantMessageId)), existing)
            }
        }
        if (request.run.synthesisKey != null && priorOwner?.synthesisKey == request.run.synthesisKey) {
            return PersistAgentRetryResult(current, priorOwner)
        }
        require(current.currentRunId == request.assistantMessage.currentRunId && current.ownershipFence == request.assistantMessage.ownershipFence) { "The answer slot changed; reload before retrying." }
        val automaticWait = request.automaticAppendDecision?.let { decision ->
            val prior = requireNotNull(priorOwner) { "COMBINED_APPEND_WAIT_OWNER_CHANGED" }
            val waiting = requireNotNull(rawProviderWait(prior.runId)) { "COMBINED_APPEND_WAIT_UNAVAILABLE" }
            val saved = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(waiting.checkpoint)
            require(waiting.fence == prior.ownershipFence && waiting.scope == decision.scope && waiting.retryAt == decision.retryAt && saved.version == 2 && saved.mode == dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.COMBINED_APPEND && saved.decision == decision && decision.knownNotAccepted) { "COMBINED_APPEND_WAIT_CHANGED" }
            waiting
        }
        val previousRun = request.automaticAppendDecision?.let { decision ->
            val prior = requireNotNull(priorOwner) { "COMBINED_APPEND_WAIT_OWNER_CHANGED" }
            require(request.resumeCombinedFrom == prior.runId && request.successorOfRunId == null && !request.freezeCombinedSources && !request.replaceCombinedCorpus) { "COMBINED_APPEND_WAIT_OWNER_CHANGED" }
            val decoder = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val saved = decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(requireNotNull(prior.synthesisSnapshot))
            val checkpoint = requireNotNull(combinedDeliveryCheckpoint(prior.runId, saved.liveRevisionId(prior.runId))) { "COMBINED_APPEND_CURSOR_UNAVAILABLE" }
            dev.chungjungsoo.gptmobile.data.agent.CombinedAppendResume.validate(prior, current, checkpoint, decision)
            // The complete wait/cursor check and new owner are committed by this transaction.
            // A strict single-request writer can never pass the accepted append validation.
            val now = System.currentTimeMillis() / 1000
            automaticWait?.let { waiting ->
                val waitCodec = kotlinx.serialization.json.Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = true
                }
                val waitState = waitCodec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(waiting.checkpoint)
                saveProviderWait(waiting.copy(checkpoint = waitCodec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), waitState.closeWait(System.currentTimeMillis()))))
            }
            updateRunStatus(prior.runId, "INTERRUPTED", prior.startedAt, now, "KNOWN_PROVIDER_REJECTION_RESUMED")
            prior.copy(status = "INTERRUPTED", completedAt = now, terminalError = "KNOWN_PROVIDER_REJECTION_RESUMED")
        } ?: priorOwner
        require(request.run.synthesisKey == null || previousRun?.status !in setOf("QUEUED", "RUNNING")) { "A Combined writer still owns this answer. Stop it before replacing the corpus." }
        require(request.run.synthesisKey == null || previousRun?.synthesisKey == null || request.resumeCombinedFrom != null || request.replaceCombinedCorpus || request.successorOfRunId != null) {
            "The Combined answer already owns a frozen corpus. Late source updates cannot replace it automatically."
        }
        request.successorOfRunId?.let { predecessorId ->
            require(previousRun != null && previousRun.runId == predecessorId && previousRun.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal) { "COMBINED_SUCCESSOR_OWNER_CHANGED" }
            val decoder = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val previousRaw = requireNotNull(previousRun.synthesisSnapshot)
            val successorRaw = requireNotNull(request.run.synthesisSnapshot)
            require(previousRun.synthesisKey == dev.chungjungsoo.gptmobile.data.research.researchHash(previousRaw) && request.run.synthesisKey == dev.chungjungsoo.gptmobile.data.research.researchHash(successorRaw)) { "COMBINED_SUCCESSOR_INTEGRITY_FAILED" }
            val original = decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(previousRaw)
            val successor = decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(successorRaw)
            if (original.combined?.requested?.singlePass == true) {
                require(successor.combined?.rootBudgetId != original.combined.rootBudgetId && successor.dispatchIdentity != original.dispatchIdentity) { "COMBINED_EXPLICIT_WRITER_REQUIRES_FRESH_ROOT" }
            } else {
                require(previousRun.status in setOf("FAILED", "INTERRUPTED")) { "COMBINED_SUCCESSOR_OWNER_CHANGED" }
            }
            dev.chungjungsoo.gptmobile.data.agent.CombinedSuccessorSnapshot.validate(original, successor, predecessorId)
        }
        // Initial source freezing may replace the primary contributor revision. A later
        // same-writer final retry instead needs a new root and an unchanged accepted corpus.
        if (request.replaceCombinedCorpus && !request.freezeCombinedSources && request.successorOfRunId == null && request.resumeCombinedFrom == null && previousRun?.synthesisKey != null) {
            val decoder = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val previousRaw = requireNotNull(previousRun.synthesisSnapshot)
            val retryRaw = requireNotNull(request.run.synthesisSnapshot)
            require(previousRun.synthesisKey == dev.chungjungsoo.gptmobile.data.research.researchHash(previousRaw) && request.run.synthesisKey == dev.chungjungsoo.gptmobile.data.research.researchHash(retryRaw)) { "COMBINED_RETRY_INTEGRITY_FAILED" }
            val original = decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(previousRaw)
            val retry = decoder.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(retryRaw)
            if (original.combined?.requested?.singlePass == true) {
                require(previousRun.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal && request.run.runId != previousRun.runId) { "COMBINED_RETRY_OWNER_CHANGED" }
                require(request.assistantMessage.combinedSources == original.sources && retry.profileUid == request.run.profileUid && retry.model == request.run.modelSnapshot) { "COMBINED_RETRY_CORPUS_CHANGED" }
                dev.chungjungsoo.gptmobile.data.agent.CombinedWriterRetrySnapshot.validate(original, retry)
            }
        }
        if (request.freezeCombinedSources) {
            val rows = rawGetMessages(current.chatId).filter { it.linkedMessageId == request.userMessage.id && it.platformType != null && it.id != combinedFinalMessage(current.chatId, request.userMessage.id)?.finalMessageId }
            require(request.assistantMessage.combinedSources.isNotEmpty()) { "Combined sources are missing." }
            request.assistantMessage.combinedSources.forEach { source ->
                val row = requireNotNull(rows.singleOrNull { it.platformType == source.platformUid }) { "A Combined contributor changed." }
                val currentRun = row.currentRunId?.let { recoveryRun(it) }
                val selectedAttempt = source.selectedContributionAttemptId ?: source.attemptId ?: row.currentRunId
                val sourceRun = selectedAttempt?.let { recoveryRun(it) } ?: currentRun
                val retainedBodies = listOf(row.currentRunId to row.content) + row.revisions.map { it.runId to it.content }
                val selectedBody = retainedBodies.firstOrNull { (attempt, body) ->
                    attempt == selectedAttempt &&
                        if (source.rawContentDigest.isNotBlank()) {
                            source.rawContentDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(body)
                        } else {
                            dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote(body).trim() == dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote(source.content).trim()
                        }
                }
                require(
                    row.combinedSources.isEmpty() &&
                        (row.currentRunId == null || currentRun?.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal) &&
                        (source.latestAttemptId == null || source.latestAttemptId == row.currentRunId) &&
                        sourceRun?.synthesisKey == null &&
                        source.completionStatus == (sourceRun?.status ?: source.completionStatus) &&
                        source.content.isNotBlank() &&
                        selectedBody != null
                ) {
                    "A Combined contribution is still settling. The inputs will be checked again before dispatch."
                }
            }
        }
        val resumedPrefix = request.resumeCombinedFrom?.let { priorId ->
            val priorRun = requireNotNull(previousRun)
            require(priorId == priorRun.runId && priorRun.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal) { "The Combined recovery owner changed." }
            val snapshot = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(requireNotNull(request.run.synthesisSnapshot))
            require(snapshot.resumeFromRunId == priorId && request.run.synthesisKey == dev.chungjungsoo.gptmobile.data.research.researchHash(requireNotNull(request.run.synthesisSnapshot)))
            val original = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(requireNotNull(priorRun.synthesisSnapshot))
            require(snapshot.copy(version = original.version, resumeFromRunId = original.resumeFromRunId, committedPrefix = original.committedPrefix, deliveryResumeFromRevisionId = original.deliveryResumeFromRevisionId) == original) { "Recovery cannot replace the frozen input." }
            val prefix = if (priorRun.status == "COMPLETED") "" else dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain.text(answerSegments(priorId), priorId, priorRun.ownershipFence)
            val resumed = if (snapshot.deliveryProtocol in setOf("PASSAGES_V2", "PASSAGES_V3")) "" else prefix
            require(snapshot.committedPrefix == resumed && (priorRun.status == "COMPLETED" || current.content == prefix)) { "The committed Combined prefix changed." }
            resumed
        }.orEmpty()
        val nextFence = Math.addExact(current.ownershipFence, 1L)
        val previousRevision = current.snapshotLatestAssistantRevision(request.run.createdAt)
        val selectedPrior = current.revisions.getOrNull(current.activeRevisionIndex)
        val preserveVisibleRevision = (request.resumeCombinedFrom != null || request.freezeCombinedSources || request.successorOfRunId != null || request.replaceCombinedCorpus || dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(request.run.synthesisSnapshot)?.context?.requested?.singlePass == true) && resumedPrefix.isEmpty() && (selectedPrior?.content ?: current.content).isNotBlank()
        val retainedRevisionIndex = if (selectedPrior != null) current.activeRevisionIndex + if (previousRevision != null) 1 else 0 else 0
        val assistantMessage = request.assistantMessage.copy(
            content = resumedPrefix,
            thoughts = "",
            timeline = listOfNotNull(
                request.run.synthesisKey?.let {
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                        writerIdentity = dev.chungjungsoo.gptmobile.data.database.entity.CombinedWriterIdentity(current.platformType, request.run.profileUid, request.run.modelSnapshot, request.assistantMessage.combinedSources.map { it.platformUid })
                    )
                },
                request.recovery?.let { descriptor ->
                    require(descriptor.generationId == request.run.runId && descriptor.rootWorkId == "${request.userMessage.chatId}:${descriptor.sourceMessageId}")
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                        type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                        content = "Resuming unfinished work from saved evidence.",
                        recovery = descriptor
                    )
                },
                dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(request.run.synthesisSnapshot)?.let { accepted ->
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                        type = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                        combinedTurn = dev.chungjungsoo.gptmobile.data.context.CombinedTurnHistory.accepted(accepted.context.copy(profileUid = request.run.profileUid))
                    )
                }
            ),
            attachments = emptyList(),
            revisions = previousRevision
                ?.let { listOf(it) + request.assistantMessage.revisions }
                ?: request.assistantMessage.revisions,
            activeRevisionIndex = if (preserveVisibleRevision) retainedRevisionIndex else ACTIVE_REVISION_LATEST,
            currentRunId = request.run.runId,
            ownershipFence = nextFence,
            createdAt = request.run.createdAt
        )
        val run = AgentRun(
            runId = request.run.runId,
            chatId = request.userMessage.chatId,
            userMessageId = request.userMessage.id,
            assistantMessageId = assistantMessage.id,
            profileUid = request.run.profileUid,
            providerSnapshot = request.run.providerSnapshot,
            modelSnapshot = request.run.modelSnapshot,
            ownershipFence = nextFence,
            synthesisKey = request.run.synthesisKey,
            synthesisSnapshot = request.run.synthesisSnapshot,
            displayRole = request.run.displayRole ?: if (request.run.synthesisKey != null) {
                "COMBINED_FINAL"
            } else {
                previousRun?.displayRole?.takeIf { it != "INTERNAL" } ?: when {
                    getChatRoom(request.userMessage.chatId)?.conversationMode == "COMBINED" -> "COMBINED_CONTRIBUTOR"
                    getChatRoom(request.userMessage.chatId)?.enabledPlatform.orEmpty().size > 1 -> "MULTI_REPLY"
                    else -> "DIRECT_REPLY"
                }
            },
            createdAt = request.run.createdAt
        )
        insertRun(run)
        // The normalized document writer must see the successor owner before it
        // externalizes the selected archived revision and its frozen sources.
        updateMessage(assistantMessage, dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion.PREPEND.takeIf { previousRevision != null })
        automaticWait?.let { waiting ->
            val codec = kotlinx.serialization.json.Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
            val saved = codec.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint>(waiting.checkpoint)
            val ready = saved.closeWait(System.currentTimeMillis()).copy(mode = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitMode.INITIAL, deferredStage = null)
            // A crash after insertion keeps this queued generation discoverable. The new
            // run restores the predecessor cursor before any possible physical dispatch.
            saveProviderWait(waiting.copy(runId = run.runId, fence = run.ownershipFence, checkpoint = codec.encodeToString(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitCheckpoint.serializer(), ready)))
        }
        preserveCombinedPrefix(assistantMessage)
        return PersistAgentRetryResult(assistantMessage, run)
    }

    @Transaction
    suspend fun finishAgentRun(
        assistantMessage: MessageV2,
        runId: String,
        status: String,
        startedAt: Long?,
        completedAt: Long?,
        terminalError: String?
    ) {
        val current = recoveryMessage(assistantMessage.id) ?: return
        val run = recoveryRun(runId) ?: return
        if (current.currentRunId != runId || current.ownershipFence != run.ownershipFence || assistantMessage.ownershipFence != run.ownershipFence) return
        if (!validCombinedPublication(run)) return
        val selected = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.preserve(current, dev.chungjungsoo.gptmobile.data.agent.preserveCombinedRetrySelection(current, assistantMessage, run, status))
        updateMessage(selected)
        publishReply(run, selected, status, completedAt ?: System.currentTimeMillis() / 1000)
        updateRunStatus(runId, status, startedAt, completedAt, terminalError)
        if (run.synthesisKey != null && status != "COMPLETED") restoreCombinedCandidate(runId)
        if (getChatRoom(assistantMessage.chatId)?.isArchived == true) setArchivedWithCompression(assistantMessage.chatId, true)
    }

    /** Recheck the sealed original at publication, after any asynchronous provider work. */
    private suspend fun validCombinedPublication(run: AgentRun): Boolean {
        if (run.synthesisKey == null) return true
        val raw = run.synthesisSnapshot ?: return false
        if (run.synthesisKey != dev.chungjungsoo.gptmobile.data.research.researchHash(raw)) return false
        return try {
            val snapshot = LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw)
            val stage = dev.chungjungsoo.gptmobile.data.agent.AcceptedTaskRef.from(snapshot.userMessage)
            val original = recoveryMessage(run.userMessageId) ?: return false
            stage.validate(original)
            snapshot.acceptedTask?.validate(original)
            (snapshot.version < 6 || snapshot.inputDigest == snapshot.contentDigest()) && snapshot.profileUid == run.profileUid && run.chatId == original.chatId
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** Commit the complete accumulated answer and terminal status under the same ownership check. */
    @Transaction
    suspend fun finishQueuedWithFailure(runId: String, status: String, completedAt: Long, terminalError: String?): Boolean {
        require(status in (dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal - "COMPLETED"))
        val run = recoveryRun(runId)?.takeIf { it.status == "QUEUED" } ?: return false
        val message = recoveryMessage(run.assistantMessageId) ?: return false
        val updated = if (status == "FAILED" && !terminalError.isNullOrBlank()) {
            val failure = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(terminalError).copy(
                dispatched = false,
                remoteAcceptance = dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.NO,
                phase = "PRE_DISPATCH"
            )
            message.copy(
                timeline = message.timeline + dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    runError = terminalError,
                    profileFailure = failure
                )
            )
        } else {
            message
        }
        return finishRunningWithMessage(updated, runId, status, completedAt, terminalError)
    }

    /** Stage bounded immutable payloads before the small fenced publication transaction. */
    suspend fun finishRunningWithMessage(
        assistantMessage: MessageV2,
        runId: String,
        status: String,
        completedAt: Long,
        terminalError: String?,
        expectedRunStatus: String = "RUNNING"
    ): Boolean {
        require(expectedRunStatus in setOf("RUNNING", "WAITING_REMOTE_JOB"))
        val run = recoveryRun(runId) ?: return false
        if (run.status != expectedRunStatus && !(expectedRunStatus == "RUNNING" && run.status == "QUEUED" && status != "COMPLETED")) return false
        val expected = rawRecoveryMessage(run.assistantMessageId) ?: return false
        if (expected.currentRunId != runId || expected.ownershipFence != run.ownershipFence || assistantMessage.ownershipFence != run.ownershipFence) return false
        val current = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, expected.decodedArchiveText(), recoverLinks = false)
        val selected = dev.chungjungsoo.gptmobile.data.agent.preserveCombinedRetrySelection(current, assistantMessage, run, status)
            .withPersistedAnswerDelivery(runId, status)
        require(status != "COMPLETED" || selected.content.isNotBlank()) { "NO_VISIBLE_ANSWER: A terminal success requires an answer body." }
        if (expected.combinedManifest != null && selected.content.isNotBlank()) require(selected.content.startsWith(current.content)) { "A continuation cannot replace a committed answer prefix." }
        val staged = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.stage(this, selected, run, status)
        return dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.measure(
            "database_publication",
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(messageId = selected.id, runId = runId, revisionId = staged?.manifest?.revisionId, digest = staged?.manifest?.bodyDigest)
        ) { commitFinishedMessage(selected, runId, status, completedAt, terminalError, expected, staged, expectedRunStatus) }
    }

    @Transaction
    suspend fun commitFinishedMessage(
        assistantMessage: MessageV2,
        runId: String,
        status: String,
        completedAt: Long,
        terminalError: String?,
        expectedCurrent: MessageV2,
        staged: dev.chungjungsoo.gptmobile.data.agent.StagedCombinedDocument?,
        expectedRunStatus: String = "RUNNING"
    ): Boolean {
        require(status in (dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal + "WAITING_REMOTE_JOB"))
        require(expectedRunStatus in setOf("RUNNING", "WAITING_REMOTE_JOB"))
        val run = recoveryRun(runId) ?: return false
        if (run.status != expectedRunStatus && !(expectedRunStatus == "RUNNING" && run.status == "QUEUED" && status != "COMPLETED")) return false
        val current = rawRecoveryMessage(run.assistantMessageId) ?: return false
        if (
            current != expectedCurrent &&
            !dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.sameExceptPlayback(current, expectedCurrent) &&
            !dev.chungjungsoo.gptmobile.data.agent.AnswerCheckpointFence.compatibleProgress(expectedCurrent, current, assistantMessage)
        ) {
            return false
        }
        if (current.ownershipFence != run.ownershipFence ||
            assistantMessage.ownershipFence != run.ownershipFence ||
            current.currentRunId != runId ||
            assistantMessage.currentRunId != runId ||
            assistantMessage.id != run.assistantMessageId ||
            assistantMessage.chatId != run.chatId
        ) {
            return false
        }
        if (!validCombinedPublication(run)) return false
        val selected = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.preserve(current, assistantMessage).withPersistedAnswerDelivery(runId, status)
        require(status != "COMPLETED" || selected.content.isNotBlank()) { "NO_VISIBLE_ANSWER: A terminal success requires an answer body." }
        val committed = staged?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.commit(this, it, run, selected) } ?: selected
        val persisted = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.ontoStored(selected, committed)
        preserveCombinedPrefix(persisted, final = status != "WAITING_REMOTE_JOB")
        rawUpdateMessage(persisted)
        publishReply(run, selected, status, completedAt)
        updateRunStatus(runId, status, run.startedAt, completedAt.takeUnless { status == "WAITING_REMOTE_JOB" }, terminalError)
        if (run.synthesisKey != null && status !in setOf("COMPLETED", "WAITING_REMOTE_JOB")) restoreCombinedCandidate(runId)
        cancelActiveToolEvents(runId, completedAt)
        if (getChatRoom(run.chatId)?.isArchived == true) setArchivedWithCompression(run.chatId, true)
        return true
    }

    /** A late streaming checkpoint cannot replace a terminal or newer revision. */
    suspend fun checkpointRunningMessage(message: MessageV2): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        checkpointRunningMessageOffMain(message)
    }

    private suspend fun checkpointRunningMessageOffMain(message: MessageV2): Boolean {
        val runId = message.currentRunId ?: return false
        val run = recoveryRun(runId) ?: return false
        val expected = rawRecoveryMessage(message.id) ?: return false
        if (run.status != "RUNNING" || expected.currentRunId != runId || expected.ownershipFence != run.ownershipFence || message.ownershipFence != run.ownershipFence) return false
        val current = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, expected.decodedArchiveText(), recoverLinks = false)
        val selected = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.preserve(current, dev.chungjungsoo.gptmobile.data.agent.preserveCombinedRetrySelection(current, message, run, null))
        if (selected == current) return true
        if (expected.combinedManifest != null && selected.content.isNotBlank()) require(selected.content.startsWith(current.content)) { "A continuation cannot replace a committed answer prefix." }
        val staged = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.stage(this, selected, run, "WRITING")
        return dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.measure(
            "database_checkpoint",
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(messageId = selected.id, runId = runId, revisionId = staged?.manifest?.revisionId, digest = staged?.manifest?.bodyDigest)
        ) { commitRunningMessageCheckpoint(selected, expected, staged) }
    }

    @Transaction
    suspend fun commitRunningMessageCheckpoint(message: MessageV2, expectedCurrent: MessageV2, staged: dev.chungjungsoo.gptmobile.data.agent.StagedCombinedDocument?): Boolean {
        val runId = message.currentRunId ?: return false
        val run = recoveryRun(runId) ?: return false
        if (run.status != "RUNNING" || run.assistantMessageId != message.id || run.chatId != message.chatId) return false
        val current = rawRecoveryMessage(message.id) ?: return false
        if (current != expectedCurrent && !dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.sameExceptPlayback(current, expectedCurrent)) return false
        if (current.currentRunId != runId || current.ownershipFence != run.ownershipFence || message.ownershipFence != run.ownershipFence) return false
        if (!validCombinedPublication(run)) return false
        val selected = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.preserve(current, message)
        val committed = staged?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.commit(this, it, run, message) } ?: message
        val persisted = dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.ontoStored(selected, committed)
        preserveCombinedPrefix(persisted)
        rawUpdateMessage(persisted)
        return true
    }

    @Query(
        "UPDATE agent_runs SET status = :status, started_at = :startedAt, " +
            "completed_at = :completedAt, terminal_error = :terminalError WHERE run_id = :runId"
    )
    suspend fun updateRunStatus(
        runId: String,
        status: String,
        startedAt: Long?,
        completedAt: Long?,
        terminalError: String?
    )

    @Query("INSERT INTO knowledge_project_chats(chatId, projectId) SELECT :duplicateId, projectId FROM knowledge_project_chats WHERE chatId = :sourceId")
    suspend fun copyProjectMembership(sourceId: Int, duplicateId: Int)

    @Transaction
    suspend fun duplicateChatWithHistory(
        sourceChatId: Int,
        title: String,
        timestamp: Long,
        editedUser: MessageV2? = null
    ): ChatRoomV2 {
        val sourceChat = requireNotNull(getChatRoom(sourceChatId))
        val allMessages = getMessages(sourceChatId).map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.inlinePortable(it) }
        require(editedUser == null || allMessages.any { it.id == editedUser.id && it.platformType == null }) { "The edited source message is unavailable." }
        val sourceMessages = if (editedUser == null) allMessages else allMessages.takeWhile { it.id != editedUser.id } + editedUser
        val sourceIds = sourceMessages.map { it.id }.toSet()
        val completedRuns = getCompletedRuns(sourceChatId).filter { it.userMessageId in sourceIds && it.assistantMessageId in sourceIds }
        val sourceEvents = if (completedRuns.isEmpty()) {
            emptyList()
        } else {
            getToolEvents(completedRuns.map { it.runId })
        }

        val duplicate = sourceChat.copy(
            id = 0,
            title = title,
            createdAt = timestamp,
            updatedAt = timestamp,
            parentChatId = if (editedUser != null) sourceChatId else sourceChat.parentChatId,
            branchMessageId = editedUser?.id ?: sourceChat.branchMessageId,
            draftText = null,
            draftAttachments = "[]",
            lastShareToken = null,
            draftUpdatedAt = null
        ).let { it.copy(id = insertChatRoom(it).toInt()) }

        if (!sourceChat.isTemporary) copyProjectMembership(sourceChatId, duplicate.id)
        val messageIdMap = sourceMessages.associate { source ->
            val insertedId = insertMessage(
                source.copy(
                    id = 0,
                    chatId = duplicate.id,
                    linkedMessageId = 0,
                    currentRunId = null
                )
            ).toInt()
            source.id to insertedId
        }
        val runIdMap = completedRuns.associate { it.runId to ((if (it.runId.startsWith("combined-synthesis:")) "combined-synthesis:copy:" else "") + UUID.randomUUID().toString()) }

        sourceMessages.forEach { source ->
            updateMessage(
                source.copy(
                    id = messageIdMap.getValue(source.id),
                    chatId = duplicate.id,
                    linkedMessageId = messageIdMap[source.linkedMessageId] ?: 0,
                    currentRunId = source.currentRunId?.let(runIdMap::get),
                    revisions = source.revisions.map { revision ->
                        revision.copy(runId = revision.runId?.let(runIdMap::get))
                    }
                )
            )
        }

        completedRuns.forEach { source ->
            insertRun(
                source.copy(
                    runId = runIdMap.getValue(source.runId),
                    chatId = duplicate.id,
                    userMessageId = messageIdMap.getValue(source.userMessageId),
                    assistantMessageId = messageIdMap.getValue(source.assistantMessageId)
                )
            )
        }
        // Rebind normalized bodies only after their new run/message owners exist.
        sourceMessages.filter { it.currentRunId in runIdMap && dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.needsDocument(it) }.forEach { source ->
            updateMessage(
                source.copy(
                    id = messageIdMap.getValue(source.id),
                    chatId = duplicate.id,
                    linkedMessageId = messageIdMap[source.linkedMessageId] ?: 0,
                    currentRunId = source.currentRunId?.let(runIdMap::get),
                    revisions = source.revisions.map { it.copy(runId = it.runId?.let(runIdMap::get)) }
                )
            )
        }
        sourceEvents.forEach { source ->
            insertToolEvent(
                source.copy(
                    eventId = UUID.randomUUID().toString(),
                    runId = runIdMap.getValue(source.runId)
                )
            )
        }
        upsertModels(
            getModels(sourceChatId).map { model ->
                model.copy(chatId = duplicate.id, updatedAt = timestamp)
            }
        )
        if (editedUser != null) {
            duplicate.activePlatform.forEach { uid ->
                insertMessage(MessageV2(chatId = duplicate.id, content = "", linkedMessageId = messageIdMap.getValue(editedUser.id), platformType = uid, createdAt = timestamp))
            }
        }
        return duplicate
    }

    @Query("SELECT run_id FROM agent_runs WHERE chat_id=:chatId")
    suspend fun archiveRunIds(chatId: Int): List<String>

    @Query("UPDATE messages_v2 SET content=:content, thoughts=:thoughts, revisions=:revisions, timeline=:timeline, combined_sources=:sources WHERE message_id=:id")
    suspend fun updateArchiveMessage(id: Int, content: String, thoughts: String, revisions: String, timeline: String, sources: String)

    @Query("UPDATE tool_events SET arguments=:arguments, result=:result, error=:error WHERE event_id=:id")
    suspend fun updateArchiveTool(id: String, arguments: String, result: String?, error: String?)

    @Query("UPDATE chats_v2 SET is_archived=:archived WHERE chat_id=:chatId")
    suspend fun updateArchiveFlag(chatId: Int, archived: Boolean)

    @Query("DELETE FROM messages_search WHERE docid IN (SELECT message_id FROM messages_v2 WHERE chat_id=:chatId)")
    suspend fun removeArchiveSearchIndex(chatId: Int)

    @Transaction
    suspend fun compactArchivedConversation(chatId: Int) {
        if (getChatRoom(chatId)?.isArchived == true) setArchivedWithCompression(chatId, true)
    }

    @Transaction
    suspend fun setArchivedWithCompression(chatId: Int, archived: Boolean) {
        fun stored(value: String): String = if (archived) dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec.encode(value) else value
        rawGetMessages(chatId).forEach { raw ->
            // Referenced blocks already avoid large message rows and must stay lightweight.
            if (raw.combinedManifest != null) return@forEach
            val message = raw.decodedArchiveText()
            updateArchiveMessage(
                message.id,
                stored(message.content),
                stored(message.thoughts),
                stored(dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevisionListConverter().fromList(message.revisions)),
                stored(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineListConverter().fromList(message.timeline)),
                stored(dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponseListConverter().fromList(message.combinedSources))
            )
        }
        val runs = archiveRunIds(chatId)
        if (runs.isNotEmpty()) {
            getToolEvents(runs).forEach { event ->
                updateArchiveTool(event.eventId, stored(event.arguments), event.result?.let(::stored), event.error?.let(::stored))
            }
        }
        updateArchiveFlag(chatId, archived)
        // Archived text is searched lazily after decompression; compressed text needs no FTS index.
        if (archived) removeArchiveSearchIndex(chatId)
    }

    @Update
    suspend fun rawUpdateMessage(message: MessageV2)

    suspend fun updateMessage(message: MessageV2, playbackRevisionInsertion: dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion? = null) {
        val previous = rawRecoveryMessage(message.id)?.decodedArchiveText()
        val selected = if (dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.hasPlayback(message) || previous?.let(dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts::hasPlayback) == true) {
            val observed = previous?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it) }
            val unchangedDocument = message.combinedManifest != null &&
                previous != null &&
                message.currentRunId == previous.currentRunId &&
                message.ownershipFence == previous.ownershipFence &&
                message.content == previous.content &&
                message.combinedManifest.copy(materialized = false) == previous.combinedManifest?.copy(materialized = false)
            // Materialize proof, then copy only validated delivery metadata back onto
            // the chosen update. A regeneration's blank new body must stay blank.
            val proof = if (unchangedDocument) {
                dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, message)
            } else {
                message.copy(revisions = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolveArchivedRevisions(this, message))
            }
            dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.ontoStored(
                dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.preserve(observed ?: proof, proof, playbackRevisionInsertion),
                message
            )
        } else {
            message
        }
        val run = selected.currentRunId?.let { rawRecoveryRun(it) }
        val staged = if (run != null && run.ownershipFence == selected.ownershipFence) dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.stage(this, selected, run, run.status) else null
        rawUpdateMessage(if (staged == null) selected.copy(combinedManifest = null) else dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.commit(this, staged, requireNotNull(run), selected))
    }

    suspend fun getMessages(chatId: Int): List<MessageV2> = rawGetMessages(chatId).map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    suspend fun getToolEvents(runIds: List<String>): List<ToolEvent> = rawGetToolEvents(runIds).map { it.decodedArchiveText() }

    suspend fun getToolEventsForRun(runId: String): List<ToolEvent> = rawGetToolEventsForRun(runId).map { it.decodedArchiveText() }

    fun observeToolEventsForChat(chatId: Int): Flow<List<ToolEvent>> = rawObserveToolEventsForChat(chatId).map { messages -> messages.map { it.decodedArchiveText() } }

    suspend fun getToolEventById(eventId: String): ToolEvent? = rawGetToolEventById(eventId)?.decodedArchiveText()

    fun observeRecentToolEvents(limit: Int = 100): Flow<List<ToolEvent>> = rawObserveRecentToolEvents(limit).map { messages -> messages.map { it.decodedArchiveText() } }

    suspend fun recoveryMessage(messageId: Int): MessageV2? = rawRecoveryMessage(messageId)?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    suspend fun latestAssistantMessages(chatId: Int): List<MessageV2> = rawLatestAssistantMessages(chatId).map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    suspend fun synthesisRunsForTurn(chatId: Int, userId: Int): List<AgentRun> = hydratePolicyRuns(rawSynthesisRunsForTurn(chatId, userId))
    suspend fun getCompletedRuns(chatId: Int): List<AgentRun> = hydratePolicyRuns(rawGetCompletedRuns(chatId))
    suspend fun getIncompleteRuns(chatId: Int, userMessageIds: List<Int>): List<AgentRun> = hydratePolicyRuns(rawGetIncompleteRuns(chatId, userMessageIds))
    suspend fun recoveryRun(runId: String): AgentRun? = hydratePolicyRun(rawRecoveryRun(runId))
}
