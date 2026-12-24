package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.withCombinedOutcome
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.free.FreeQueueJobs
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.util.LenientJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Reads the saved result of a hosted queue job. It never submits the generation again. */
internal class QueuedAnswerInspection(
    private val persistence: AgentPersistenceDao,
    private val settings: SettingRepository,
    private val openAI: OpenAIAPI,
    private val combinedStages: CombinedStageSettlement
) {
    suspend fun inspect(runId: String): String = withContext(Dispatchers.IO) {
        val run = requireNotNull(persistence.recoveryRun(runId))
        val room = checkNotNull(persistence.getChatRoom(run.chatId)) { "CONVERSATION_POLICY_UNAVAILABLE: The queued conversation is no longer available." }
        check(!room.privacyModeLocked) { "PRIVACY_SERVICE_UNVERIFIED: External jobs cannot resume in private text chats." }
        val snapshot = run.synthesisSnapshot?.takeIf { run.synthesisKey != null }?.let { raw ->
            require(researchHash(raw) == run.synthesisKey)
            LenientJson.decodeFromString<CombinedInputSnapshot>(raw).also { it.bindAcceptedStage() }
        }
        val profile = settings.fetchPlatformV2s().single { it.uid == run.profileUid && it.enabled }
        val provider = FreeAiProvider.fromApiUrl(profile.apiUrl)
        require(profile.compatibleType == ClientType.FREE && provider in setOf(FreeAiProvider.AI_HORDE, FreeAiProvider.HUGGING_FACE))
        require(snapshot == null || snapshot.writerAuthorityRevisions[profile.uid] == ConfiguredDispatchAuthority.profileRevision(profile)) { "The saved writer authority changed." }
        val authority = ConfiguredDispatchAuthority.capture(settings, profile.copy(model = run.modelSnapshot), run.chatId)
        authority.validate()
        val result = withContext(authority) {
            openAI.checkSavedHordeJob(runId, run.chatId, ProviderRequestConfig(profile.apiUrl, null, freeProvider = provider, profileUid = profile.uid, queuePersistent = persistence.getChatRoom(run.chatId)?.isTemporary == false))
        }
        authority.validate()
        val receipt = FreeQueueJobs.forRun(runId, run.chatId, run.profileUid, persistence.getChatRoom(run.chatId)?.isTemporary == false)
            ?: return@withContext result
        if (run.status != AgentRunStatus.WAITING_REMOTE_JOB || receipt.state !in setOf("COMPLETE", "COMPLETED", "FAILED", "CANCELLED", "EXPIRED")) return@withContext result
        val current = persistence.recoveryMessage(run.assistantMessageId) ?: return@withContext result
        if (current.currentRunId != runId || current.ownershipFence != run.ownershipFence) return@withContext "$result\n\nA newer answer owns this message. The inspected receipt was retained without replacing it."
        val now = System.currentTimeMillis() / 1000
        var status = when (receipt.state) {
            "COMPLETE", "COMPLETED" -> AgentRunStatus.COMPLETED
            "CANCELLED" -> AgentRunStatus.CANCELED
            else -> AgentRunStatus.FAILED
        }
        var failure: String? = when (receipt.state) {
            "FAILED" -> "HOSTED_GENERATION_FAILED: The saved remote job ended without a usable answer."
            "CANCELLED" -> if (receipt.cleanup?.remoteTerminalConfirmed == true) "REMOTE_JOB_CANCELLED" else "LOCAL_WAIT_CANCELLED_REMOTE_TERMINATION_UNCONFIRMED"
            "EXPIRED" -> "QUEUE_RECEIPT_EXPIRED: The locally retained result is unavailable; remote expiry is unverified."
            else -> null
        }
        val updated = if (status == AgentRunStatus.COMPLETED) {
            val recovered = try {
                val answer = requireNotNull(receipt.answer?.takeIf(String::isNotBlank)) { "QUEUE_RESULT_EMPTY: The remote job returned no visible answer." }
                if (snapshot != null) {
                    val checkpoint = persistence.combinedDeliveryCheckpoint(runId, snapshot.liveRevisionId(runId))
                    val records = checkpoint?.let { Json.decodeFromString<CombinedRecordCheckpoint>(it.stateJson) }
                    QueuedAnswerRecovery.combined(answer, current.content, receipt.continuationPrefixDigest, snapshot, runId, records) { authority.validate() }
                } else {
                    QueuedAnswerRecoveryResult(QueuedAnswerRecovery.plain(current.content, answer, receipt.continuationPrefixDigest))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                authority.validate()
                QueuedAnswerRecoveryResult(current.content, failure = error.message ?: "QUEUE_RESULT_REVIEW_REQUIRED")
            } catch (error: IllegalStateException) {
                authority.validate()
                QueuedAnswerRecoveryResult(current.content, failure = error.message ?: "QUEUE_RESULT_REVIEW_REQUIRED")
            }
            recovered.recordCheckpoint?.let { records ->
                authority.validate()
                val frozen = requireNotNull(snapshot)
                val store = CombinedRecordStore.open(persistence, runId, frozen, frozen.liveRevisionId(runId), Int.MAX_VALUE, resume = false, expectedRunStatus = AgentRunStatus.WAITING_REMOTE_JOB)
                store.save(records)
            }
            failure = recovered.failure
            if (failure != null) status = if (failure!!.startsWith("QUEUE_RESULT_REVIEW_REQUIRED")) AgentRunStatus.INTERRUPTED else AgentRunStatus.FAILED
            if (recovered.text == current.content && recovered.report == null && failure != null) current else QueuedAnswerRecovery.message(current, recovered)
        } else {
            current
        }
        authority.validate()
        val terminal = terminalAgentMessage(QueuedAnswerRecovery.clearPending(updated), failure, now).withCombinedOutcome(status)
        val committed = persistence.finishRunningWithMessage(terminal, runId, status, now, failure, expectedRunStatus = AgentRunStatus.WAITING_REMOTE_JOB)
        if (!committed) return@withContext "$result\n\nThe saved result was not applied because this answer's owner or state changed."
        combinedStages.settle(runId, terminal, status, failure)
        AppLogRecorder.record("FreeProviders", "QUEUED_RESULT_SETTLED · runId=$runId · invocationId=${receipt.invocationId.orEmpty()} · jobId=${receipt.id.orEmpty()} · status=$status · originalPollTimingRetained=true · generationResubmitted=false")
        if (status == AgentRunStatus.COMPLETED) "$result\n\nThe saved result is now part of this conversation. This job was not resubmitted." else "$result\n\n${failure.orEmpty()} The saved answer and receipt remain available."
    }
}
