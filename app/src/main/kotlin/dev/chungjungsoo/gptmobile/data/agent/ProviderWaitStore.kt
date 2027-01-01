package dev.chungjungsoo.gptmobile.data.agent

import android.content.Context
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitSchedulingResult.NoWaitReason
import dev.chungjungsoo.gptmobile.data.chat.decodedArchiveText
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import dev.chungjungsoo.gptmobile.data.network.bindAuthority
import dev.chungjungsoo.gptmobile.data.network.providerPreflightLimit
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchDeferredStage
import dev.chungjungsoo.gptmobile.data.research.researchHash
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Entity(tableName = "provider_waits", foreignKeys = [ForeignKey(entity = AgentRun::class, parentColumns = ["run_id"], childColumns = ["runId"], onDelete = ForeignKey.CASCADE)], indices = [Index("scope"), Index("retryAt")])
data class ProviderWait(@PrimaryKey val runId: String, val fence: Long, val scope: String, val retryAt: Long, val checkpoint: String)

@Serializable
internal enum class ProviderWaitMode { INITIAL, RESEARCH_STAGE, COMBINED_APPEND, TEXT_CONTINUATION, GITHUB_STEP, GITHUB_TRANSPORT, LOCAL_MEMORY }

@Serializable
internal data class ProviderContinuationCheckpoint(val rootWorkId: String, val sourceMessageId: Int, val prefixDigest: String)

@Serializable
internal data class ProviderWaitInterval(val startMillis: Long, val endMillis: Long)

@Serializable
internal data class ProviderWaitCheckpoint(
    val version: Int = 2,
    val chatId: Int,
    val platform: PlatformV2,
    val registeredRevision: String,
    val policyRevision: String,
    val permissionRevision: String,
    val users: List<Int>,
    val replies: List<List<Int>>,
    val inputDigest: String,
    val tools: ChatMcpToolConfig?,
    val stage: AgentStageRequest?,
    val participants: List<String>,
    val mode: ProviderWaitMode = ProviderWaitMode.INITIAL,
    val decision: ProviderLimitDecision? = null,
    val deferredStage: ResearchDeferredStage? = null,
    val limitPlatform: PlatformV2? = null,
    val limitRegisteredRevision: String = "",
    val limitPolicyRevision: String = "",
    val limitPermissionRevision: String = "",
    val continuation: ProviderContinuationCheckpoint? = null,
    val resumeClaimId: String? = null,
    val resumeOwnerId: String? = null,
    val resumeClaimedAtMillis: Long? = null,
    val lastResumedAtMillis: Long? = null,
    val resumeCount: Int = 0,
    val recoveryFailure: kotlinx.serialization.json.JsonObject? = null,
    val waitStartedAtMillis: Long? = null,
    val accumulatedProviderWaitMillis: Long? = null,
    val closedWaitIntervals: List<ProviderWaitInterval> = emptyList(),
    val closedWaitIntervalsComplete: Boolean = false,
    val localMemory: LocalMemoryWaitCheckpoint? = null,
    /** A quota wait before resumed inference must not erase its original capability fence/deadline. */
    val gatewayCapability: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityWaitCheckpoint? = null,
    val gatewayToolCheckpoint: MemoryToolCheckpoint? = null,
    val observedOutcome: kotlinx.serialization.json.JsonObject? = null
) {
    /** Version 3 cannot be replayed by a version-2 reader that ignores new JSON fields. */
    fun supportsResumeSchema(scope: String): Boolean {
        val capability = decision?.gatewayCapabilityCheckpoint
        val gatewayScope = scope.startsWith("gateway-capability:") || decision?.scope?.startsWith("gateway-capability:") == true
        return when (version) {
            2 -> gatewayCapability == null && capability == null && gatewayToolCheckpoint == null && !gatewayScope
            3 ->
                mode == ProviderWaitMode.INITIAL &&
                    gatewayCapability?.valid(0) == true &&
                    gatewayToolCheckpoint != null &&
                    decision != null &&
                    decision.scope == scope &&
                    (capability == null || capability == gatewayCapability) &&
                    (!gatewayScope || capability != null && capability.scope == scope)
            else -> false
        }
    }

    fun closeWait(nowMillis: Long): ProviderWaitCheckpoint {
        if (waitStartedAtMillis == null) return this
        val elapsed = waitStartedAtMillis?.let { start -> runCatching { Math.subtractExact(nowMillis, start) }.getOrNull()?.takeIf { it >= 0 } }
        val total = accumulatedProviderWaitMillis?.takeIf { it >= 0 }?.let { previous -> elapsed?.let { runCatching { Math.addExact(previous, it) }.getOrNull() } }
        val interval = elapsed?.takeIf { waitStartedAtMillis >= 0 }?.let { ProviderWaitInterval(waitStartedAtMillis, nowMillis) }
        val history = closedWaitIntervals + listOfNotNull(interval)
        return copy(
            waitStartedAtMillis = null,
            accumulatedProviderWaitMillis = total,
            closedWaitIntervals = history.takeLast(128),
            closedWaitIntervalsComplete = closedWaitIntervalsComplete && total != null && interval != null && history.size <= 128
        )
    }
}

internal data class ProviderWaitResume(val request: AgentRunRequest, val saved: ProviderWaitCheckpoint, val row: ProviderWait)

internal class GitHubProviderResumeContext(val checkpoint: dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint, val claimId: String? = null, val fence: Long? = null) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<GitHubProviderResumeContext>
}

internal class GitHubTransportResumeContext(val checkpoint: dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint, val claimId: String? = null, val fence: Long? = null) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<GitHubTransportResumeContext>
}

/** Durable scheduling only for a never-sent request or a typed, known rejection. */
@Singleton
class ProviderWaitStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: ChatDatabaseV2,
    private val settings: SettingRepository,
    private val workspace: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository? = null
) {
    private val ownerId = PROCESS_OWNER_ID
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun defer(request: AgentRunRequest): Boolean = deferResult(request).valueOrThrow()

    internal suspend fun deferResult(request: AgentRunRequest): ProviderWaitSchedulingResult = prepareWait {
        // This owner has a saved tool read, not an unsent provider generation.
        if (request.providerGitHubTransportCheckpoint != null) return@prepareWait refused(NoWaitReason.REJECTION_NOT_REPLAY_SAFE)
        val rawDecision = providerPreflightLimit(request.platform) ?: return@prepareWait refused(NoWaitReason.DECISION_UNAVAILABLE)
        val guard = try {
            // A renewed quota wait retains the original grant across wake/launch.
            // Capturing current settings alone could authorize a revoked saved wait.
            kotlinx.coroutines.withContext(request.providerWaitAuthority?.requestGuard(settings) ?: kotlin.coroutines.EmptyCoroutineContext) {
                ConfiguredDispatchAuthority.capture(settings, request.platform, request.chatId)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@prepareWait refused(NoWaitReason.AUTHORITY_CHANGED)
        }
        val decision = rawDecision.copy(gitHubCheckpoint = request.providerGitHubCheckpoint).bindAuthority(guard)
        // The caller's preflight and this read can straddle a wall/monotonic clock
        // sample. Persist this freshly admitted deadline without rewriting evidence.
        if (decision.retryAt <= System.currentTimeMillis()) return@prepareWait refused(NoWaitReason.DEADLINE_EXPIRED)
        save(request, decision, if (decision.gitHubCheckpoint == null) ProviderWaitMode.INITIAL else ProviderWaitMode.GITHUB_STEP, null, running = false)
    }

    internal suspend fun deferRunning(request: AgentRunRequest, decision: ProviderLimitDecision, stage: ResearchDeferredStage? = null): Boolean =
        deferRunningResult(request, decision, stage).valueOrThrow()

    internal suspend fun deferRunningResult(request: AgentRunRequest, decision: ProviderLimitDecision, stage: ResearchDeferredStage? = null): ProviderWaitSchedulingResult = prepareWait {
        if (!decision.mayWait) return@prepareWait refused(NoWaitReason.REJECTION_NOT_REPLAY_SAFE)
        if (decision.consecutiveRejections >= 9 && decision.retrySource == "APP_BACKOFF") return@prepareWait refused(NoWaitReason.RETRY_LIMIT_REACHED)
        val combined = request.chatToolConfig?.combined
        if (decision.gitHubTransportCheckpoint != null && combined != null) return@prepareWait refused(NoWaitReason.REJECTION_NOT_REPLAY_SAFE)
        val mode = when {
            decision.gitHubTransportCheckpoint != null -> ProviderWaitMode.GITHUB_TRANSPORT
            combined?.role?.finalization == true -> ProviderWaitMode.COMBINED_APPEND
            decision.gitHubCheckpoint != null && combined == null -> ProviderWaitMode.GITHUB_STEP
            decision.continuationPrefixDigest != null -> ProviderWaitMode.TEXT_CONTINUATION
            stage != null -> ProviderWaitMode.RESEARCH_STAGE
            else -> ProviderWaitMode.INITIAL
        }
        if (decision.retrySource == "CONNECTIVITY_BACKOFF" && (mode != ProviderWaitMode.INITIAL || combined != null)) return@prepareWait refused(NoWaitReason.CONNECTIVITY_RESUME_UNSAFE)
        if (decision.gatewayCapabilityCheckpoint != null && (mode != ProviderWaitMode.INITIAL || combined != null)) return@prepareWait refused(NoWaitReason.CONNECTIVITY_RESUME_UNSAFE)
        if (mode == ProviderWaitMode.RESEARCH_STAGE && (stage == null || stage.limit != decision || stage.stage.isBlank() || stage.promptDigest.isBlank())) return@prepareWait refused(NoWaitReason.RESEARCH_CHECKPOINT_INVALID)
        if (mode != ProviderWaitMode.RESEARCH_STAGE && (decision.profileUid != request.platform.uid || decision.model != request.platform.model)) return@prepareWait refused(NoWaitReason.ROUTE_MISMATCH)
        val dao = database.agentPersistenceDao()
        val run = database.agentRunDao().getById(request.runId) ?: return@prepareWait refused(NoWaitReason.RUN_UNAVAILABLE)
        val message = dao.recoveryMessage(run.assistantMessageId) ?: return@prepareWait refused(NoWaitReason.MESSAGE_UNAVAILABLE)
        if (run.assistantMessageId != request.assistantMessage.id || run.ownershipFence != request.assistantMessage.ownershipFence || message.currentRunId != request.runId || message.ownershipFence != run.ownershipFence) return@prepareWait refused(NoWaitReason.OWNER_CHANGED)
        var capabilityToolCheckpoint: MemoryToolCheckpoint? = null
        if (decision.gatewayCapabilityCheckpoint != null) {
            if (!decision.gatewayCapabilityCheckpoint.valid(System.currentTimeMillis())) return@prepareWait refused(NoWaitReason.DEADLINE_EXPIRED)
            if (run.gatewayJobId != null) return@prepareWait refused(NoWaitReason.REMOTE_JOB_PRESENT)
            if (database.gatewayJobDao().latestSubmissionForRun(run.runId) != null) return@prepareWait refused(NoWaitReason.GATEWAY_COMMAND_PRESENT)
            if (message.timeline.any { it.profileFailure?.category in setOf("TOOL_OUTCOME_UNKNOWN", GatewayOutcomeRecovery.ERROR_CODE) }) return@prepareWait refused(NoWaitReason.REMOTE_OUTCOME_UNKNOWN)
            val journal = kotlinx.coroutines.currentCoroutineContext()[LocalMemoryWaitScope]?.toolCheckpoint ?: return@prepareWait refused(NoWaitReason.CHECKPOINT_UNAVAILABLE)
            // The turn journal can retain older attempts that are absent from this
            // run's timeline. Current admission rejection cannot erase those effects.
            capabilityToolCheckpoint = journal.capabilityWaitCheckpointIfUnstarted() ?: return@prepareWait refused(NoWaitReason.INITIAL_OUTPUT_PRESENT)
        }
        if (mode == ProviderWaitMode.GITHUB_STEP) {
            if (run.gatewayJobId != null) return@prepareWait refused(NoWaitReason.REMOTE_JOB_PRESENT)
            val expected = requireNotNull(decision.gitHubCheckpoint)
            val checkpoint = workspace?.protectedSynthesisCheckpoint("github-output:${expected.binding}") ?: return@prepareWait refused(NoWaitReason.CHECKPOINT_UNAVAILABLE)
            if (!expected.matches(checkpoint)) return@prepareWait refused(NoWaitReason.CHECKPOINT_CHANGED)
        }
        if (mode == ProviderWaitMode.GITHUB_TRANSPORT) {
            if (run.gatewayJobId != null) return@prepareWait refused(NoWaitReason.REMOTE_JOB_PRESENT)
            if (!validTransportCheckpoint(decision, run.runId, run.ownershipFence)) return@prepareWait refused(NoWaitReason.CHECKPOINT_CHANGED)
        }
        if (mode == ProviderWaitMode.INITIAL && (message.content.isNotBlank() || message.thoughts.isNotBlank() || dao.rawGetToolEventsForRun(run.runId).isNotEmpty())) return@prepareWait refused(NoWaitReason.INITIAL_OUTPUT_PRESENT)
        if (mode == ProviderWaitMode.TEXT_CONTINUATION && (message.content.isBlank() || researchHash(message.content) != decision.continuationPrefixDigest || run.synthesisKey != null)) return@prepareWait refused(NoWaitReason.CONTINUATION_PREFIX_CHANGED)
        if (mode == ProviderWaitMode.COMBINED_APPEND) {
            val raw = run.synthesisSnapshot ?: return@prepareWait refused(NoWaitReason.COMBINED_SNAPSHOT_INVALID)
            if (researchHash(raw) != run.synthesisKey) return@prepareWait refused(NoWaitReason.COMBINED_SNAPSHOT_INVALID)
            val frozen = runCatching { json.decodeFromString<CombinedInputSnapshot>(raw) }.getOrNull() ?: return@prepareWait refused(NoWaitReason.COMBINED_SNAPSHOT_INVALID)
            if (frozen.combined?.requested?.appendContinuations != true || frozen.deliveryProtocol != "PASSAGES_V3") return@prepareWait refused(NoWaitReason.COMBINED_RESUME_UNSAFE)
            var checkpoint = dao.combinedDeliveryCheckpoint(run.runId, frozen.liveRevisionId(run.runId))
            val previous = checkpoint?.let { runCatching { json.decodeFromString<CombinedRecordCheckpoint>(it.stateJson) }.getOrNull() }
            if (previous == null || previous.lastAttemptOutcome != "KNOWN_PROVIDER_REJECTION" || previous.retryAtMillis != decision.retryAt) {
                // Main admission can discover a new local cooldown before opening the
                // record session. Bind that never-sent attempt only at a safe cursor.
                val authority = decision.authority ?: return@prepareWait refused(NoWaitReason.AUTHORITY_UNAVAILABLE)
                authority.validate(settings)
                val maxCharacters = settings.getFeatureSettings().tokenBudget.responseCharacterLimit.takeIf { it > 0 } ?: 1_048_576
                checkpoint = CombinedAppendPreflight.save(dao, run, frozen, decision, maxCharacters)
            }
            val savedCheckpoint = checkpoint ?: return@prepareWait refused(NoWaitReason.CHECKPOINT_UNAVAILABLE)
            val state = runCatching { json.decodeFromString<CombinedRecordCheckpoint>(savedCheckpoint.stateJson) }.getOrNull() ?: return@prepareWait refused(NoWaitReason.CHECKPOINT_CHANGED)
            if (savedCheckpoint.fence != run.ownershipFence || !state.appendReady || state.ended || state.noProgressAttempts >= 2 || state.lastAttemptOutcome != "KNOWN_PROVIDER_REJECTION" || state.retryAtMillis != decision.retryAt) return@prepareWait refused(NoWaitReason.COMBINED_RESUME_UNSAFE)
        }
        save(request, decision, mode, stage, running = true, capabilityToolCheckpoint = capabilityToolCheckpoint)
    }

    /** Park only the locally rejected allocation. Existing receipts retain execution ownership. */
    internal suspend fun deferMemory(request: AgentRunRequest, failure: dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred, scope: LocalMemoryWaitScope?): ProviderWaitSchedulingResult = prepareWait {
        val dao = database.agentPersistenceDao()
        val run = dao.rawRecoveryRun(request.runId) ?: return@prepareWait refused(NoWaitReason.RUN_UNAVAILABLE)
        if (run.status != "RUNNING" || run.assistantMessageId != request.assistantMessage.id || run.ownershipFence != request.assistantMessage.ownershipFence) return@prepareWait refused(NoWaitReason.OWNER_CHANGED)
        if (run.gatewayJobId != null || request.providerGitHubTransportCheckpoint != null) return@prepareWait refused(NoWaitReason.REMOTE_JOB_PRESENT)
        if (database.gatewayJobDao().latestSubmissionForRun(run.runId) != null) return@prepareWait refused(NoWaitReason.GATEWAY_COMMAND_PRESENT)
        if (request.assistantMessage.timeline.any { it.profileFailure?.category in setOf("TOOL_OUTCOME_UNKNOWN", GatewayOutcomeRecovery.ERROR_CODE) }) return@prepareWait refused(NoWaitReason.REMOTE_OUTCOME_UNKNOWN)
        // These protocols have distinct durable continuation owners. An allocation
        // refusal cannot manufacture a safe provider/stage replay grant for them.
        if (request.chatToolConfig?.combined != null) return@prepareWait refused(NoWaitReason.COMBINED_MEMORY_CHECKPOINT_REQUIRED)
        if (localMemoryWaitNeedsResearchCheckpoint(request.platform.uid, request.researchParticipantUids, request.stage != null, request.chatToolConfig?.research != null)) return@prepareWait refused(NoWaitReason.RESEARCH_MEMORY_CHECKPOINT_REQUIRED)
        val authority = failure.authority ?: return@prepareWait refused(NoWaitReason.AUTHORITY_UNAVAILABLE)
        if (!authority.matches(request.platform)) return@prepareWait refused(NoWaitReason.AUTHORITY_CHANGED)
        authority.validate(settings)
        val registered = settings.fetchPlatformV2s().singleOrNull { it.uid == request.platform.uid } ?: return@prepareWait refused(NoWaitReason.PROFILE_UNAVAILABLE)
        if (request.userMessages.any { it.id <= 0 }) return@prepareWait refused(NoWaitReason.INPUT_UNAVAILABLE)
        val checkpoint = scope?.takeIf { it.runId == request.runId }?.toolCheckpoint?.memoryWaitCheckpoint() ?: request.localMemoryResume?.toolCheckpoint
        if (checkpoint != null && request.chatToolConfig?.github == null) return@prepareWait refused(NoWaitReason.LOCAL_MEMORY_TOOL_CHECKPOINT_REQUIRED)
        if (checkpoint == null && (request.assistantMessage.content.isNotBlank() || request.assistantMessage.thoughts.isNotBlank() || dao.rawMaxToolEventSequence(run.runId) != null)) return@prepareWait refused(NoWaitReason.INITIAL_OUTPUT_PRESENT)
        val previousRow = dao.rawProviderWait(request.runId)?.takeIf { it.fence == run.ownershipFence }
        val previous = previousRow?.let { runCatching { json.decodeFromString<ProviderWaitCheckpoint>(it.checkpoint) }.getOrNull() }
        val now = System.currentTimeMillis()
        // Repeated admission attempts never renew the accepted task's deadline.
        val deadline = minOf(request.localMemoryResume?.taskDeadlineMillis ?: Long.MAX_VALUE, previous?.localMemory?.taskDeadlineMillis ?: Long.MAX_VALUE, scope?.taskDeadlineMillis ?: (now + 30 * 60_000L))
        val retained = LocalMemoryWaitCheckpoint(failure.operation, failure.requiredHeadroomBytes, failure.estimatedAllocationBytes, failure.observedHeadroomBytes, authority, checkpoint, deadline, now, previous?.resumeCount ?: 0, scope?.continuationRevision, scope?.outputCheckpoint)
        if (!retained.valid(now)) return@prepareWait refused(NoWaitReason.DEADLINE_EXPIRED)
        val replies = providerWaitReplies(request, run.assistantMessageId)
        val saved = ProviderWaitCheckpoint(
            chatId = request.chatId, platform = request.platform.copy(token = null),
            registeredRevision = ConfiguredDispatchAuthority.profileRevision(registered),
            policyRevision = ConfiguredDispatchAuthority.policyRevision(settings.getFeatureSettings(), registered.uid, request.chatId),
            permissionRevision = settings.providerPermissionRevision(request.platform),
            users = request.userMessages.map { it.id }, replies = replies.map { row -> row.map { it.id } },
            inputDigest = memoryWaitInputDigest(request.userMessages + replies.flatten()), tools = request.chatToolConfig,
            stage = request.stage, participants = request.researchParticipantUids, mode = ProviderWaitMode.LOCAL_MEMORY,
            localMemory = retained, resumeCount = previous?.resumeCount ?: 0, recoveryFailure = failure.details()
        )
        val row = ProviderWait(run.runId, run.ownershipFence, LocalMemoryWaitCheckpoint.SCOPE_PREFIX + run.runId, minOf(now + LocalMemoryWaitCheckpoint.WAKE_INTERVAL_MILLIS, deadline), json.encodeToString(saved))
        authority.validate(settings)
        persistProviderWaitSafely(
            persist = { dao.deferRunningMemory(row) },
            observeOwned = {
                database.withTransaction {
                    val current = dao.rawRecoveryRun(row.runId)
                    val owner = current?.let { dao.rawRecoveryMessage(it.assistantMessageId) }
                    val owned = current?.ownershipFence == row.fence && owner?.currentRunId == row.runId && owner.ownershipFence == row.fence
                    when {
                        dao.rawProviderWait(row.runId) == row && owned && current?.status == "WAITING_MEMORY" -> true
                        dao.rawProviderWait(row.runId) == previousRow && owned && current?.status == "RUNNING" -> false
                        else -> null
                    }
                }
            },
            enqueue = { ProviderLimitResumeWorker.enqueueConfirmed(context, row.scope, row.retryAt) }
        )
    }

    private suspend fun prepareWait(block: suspend () -> ProviderWaitSchedulingResult): ProviderWaitSchedulingResult = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged) {
        refused(NoWaitReason.AUTHORITY_CHANGED, failure)
    } catch (failure: Exception) {
        refused(NoWaitReason.WAIT_PREPARATION_FAILED, failure)
    }

    private fun refused(reason: NoWaitReason, failure: Exception? = null) = ProviderWaitSchedulingResult.refused(reason, failure)

    private suspend fun save(request: AgentRunRequest, decision: ProviderLimitDecision, mode: ProviderWaitMode, stage: ResearchDeferredStage?, running: Boolean, capabilityToolCheckpoint: MemoryToolCheckpoint? = null): ProviderWaitSchedulingResult {
        val profiles = settings.fetchPlatformV2s()
        val registered = profiles.singleOrNull { it.uid == request.platform.uid } ?: return refused(NoWaitReason.PROFILE_UNAVAILABLE)
        val limitProfile = profiles.singleOrNull { it.uid == decision.profileUid } ?: return refused(NoWaitReason.PROFILE_UNAVAILABLE)
        val run = database.agentRunDao().getById(request.runId) ?: return refused(NoWaitReason.RUN_UNAVAILABLE)
        if (run.assistantMessageId != request.assistantMessage.id || run.ownershipFence != request.assistantMessage.ownershipFence || run.status != (if (running) "RUNNING" else "QUEUED") || !running && run.startedAt != null && request.providerWaitAuthority == null) return refused(NoWaitReason.OWNER_CHANGED)
        if (!decision.mayWait) return refused(NoWaitReason.REJECTION_NOT_REPLAY_SAFE)
        if (request.userMessages.any { it.id <= 0 }) return refused(NoWaitReason.INPUT_UNAVAILABLE)
        val continuation = if (mode == ProviderWaitMode.TEXT_CONTINUATION) {
            val inherited = request.assistantMessage.timeline.mapNotNull { it.recovery }.firstOrNull { it.generationId == request.runId }
            val recovered = inherited?.let { resolveTaskRecovery(request.userMessages, it) } ?: resolveTaskRecovery(request.userMessages)
            val sourceId = request.stage?.acceptedTask?.originatingUserMessageId ?: recovered?.sourceMessageId ?: run.userMessageId
            val source = request.userMessages.singleOrNull { it.id == sourceId && it.chatId == request.chatId && it.platformType == null } ?: return refused(NoWaitReason.TASK_SOURCE_UNAVAILABLE)
            if (TaskRecoveryAction.fromText(source.content) != null) return refused(NoWaitReason.TASK_SOURCE_INVALID)
            ProviderContinuationCheckpoint("${request.chatId}:$sourceId", sourceId, requireNotNull(decision.continuationPrefixDigest))
        } else {
            null
        }
        val replies = providerWaitReplies(request, run.assistantMessageId)
        val limited = limitProfile.copy(model = decision.model)
        val previousRow = database.agentPersistenceDao().rawProviderWait(run.runId)?.takeIf { it.fence == run.ownershipFence }
        val previous = previousRow?.let { runCatching { json.decodeFromString<ProviderWaitCheckpoint>(it.checkpoint) }.getOrNull() }
        if (previousRow != null && previous?.supportsResumeSchema(previousRow.scope) != true) return refused(NoWaitReason.CHECKPOINT_CHANGED)
        val originalTransport = previous?.decision?.gitHubTransportCheckpoint
        val nextTransport = decision.gitHubTransportCheckpoint
        if (originalTransport != null &&
            nextTransport != null &&
            (originalTransport.binding != nextTransport.binding || originalTransport.taskDeadlineMillis?.let { nextTransport.taskDeadlineMillis == null || nextTransport.taskDeadlineMillis > it } == true)
        ) {
            return refused(NoWaitReason.CHECKPOINT_CHANGED)
        }
        val scheduledDecision = if (decision.gatewayCapabilityCheckpoint != null) {
            val next = decision.gatewayCapabilityCheckpoint
            val earlier = previous?.decision?.gatewayCapabilityCheckpoint
            if (earlier != null && (earlier.scope != next.scope || next.taskDeadlineMillis > earlier.taskDeadlineMillis)) return refused(NoWaitReason.CHECKPOINT_CHANGED)
            val count = (previous?.decision?.takeIf { it.scope == decision.scope }?.consecutiveRejections ?: 0) + 1
            if (count > 6) return refused(NoWaitReason.RETRY_LIMIT_REACHED)
            val retryAt = maxOf(decision.retryAt, System.currentTimeMillis() + (5_000L shl (count - 1)).coerceAtMost(120_000L))
            if (retryAt >= next.taskDeadlineMillis) return refused(NoWaitReason.DEADLINE_EXPIRED)
            decision.copy(retryAt = retryAt, consecutiveRejections = count)
        } else if (decision.retrySource == "CONNECTIVITY_BACKOFF") {
            val earlier = previous?.decision?.takeIf { it.retrySource == decision.retrySource && it.scope == decision.scope }
            val count = (earlier?.consecutiveRejections ?: 0) + 1
            if (count > 6) return refused(NoWaitReason.RETRY_LIMIT_REACHED)
            val backoff = (5_000L shl (count - 1)).coerceAtMost(120_000L)
            decision.copy(retryAt = maxOf(decision.retryAt, System.currentTimeMillis() + backoff), consecutiveRejections = count)
        } else {
            decision
        }
        val gatewayCapability = (decision.gatewayCapabilityCheckpoint ?: request.gatewayCapabilityResume ?: previous?.gatewayCapability).takeIf { mode == ProviderWaitMode.INITIAL }
        val checkpoint = ProviderWaitCheckpoint(
            version = if (gatewayCapability != null) 3 else 2,
            chatId = request.chatId, platform = request.platform.copy(token = null),
            registeredRevision = ConfiguredDispatchAuthority.profileRevision(registered),
            policyRevision = ConfiguredDispatchAuthority.policyRevision(settings.getFeatureSettings(), registered.uid, request.chatId),
            permissionRevision = settings.providerPermissionRevision(request.platform),
            users = request.userMessages.map { it.id }, replies = replies.map { row -> row.map { it.id } },
            inputDigest = inputDigest(request.userMessages + replies.flatten()), tools = request.chatToolConfig, stage = request.stage,
            participants = request.researchParticipantUids, mode = mode, decision = scheduledDecision, deferredStage = stage,
            limitPlatform = limited.copy(token = null), limitRegisteredRevision = ConfiguredDispatchAuthority.profileRevision(limitProfile),
            limitPolicyRevision = ConfiguredDispatchAuthority.policyRevision(settings.getFeatureSettings(), limited.uid, request.chatId),
            limitPermissionRevision = settings.providerPermissionRevision(limited), continuation = continuation,
            lastResumedAtMillis = previous?.lastResumedAtMillis, resumeCount = previous?.resumeCount ?: 0,
            waitStartedAtMillis = System.currentTimeMillis(), accumulatedProviderWaitMillis = if (previousRow == null) 0L else previous?.accumulatedProviderWaitMillis,
            closedWaitIntervals = previous?.closedWaitIntervals.orEmpty(), closedWaitIntervalsComplete = previous?.closedWaitIntervalsComplete ?: (previousRow == null),
            // A real provider cooldown can follow a memory wake before dispatch.
            // Carry the original journal only for that still-unstarted attempt;
            // a later typed provider checkpoint owns any newly written receipts.
            localMemory = request.localMemoryResume?.let { retained ->
                if (!running && mode == ProviderWaitMode.INITIAL) retained else retained.copy(toolCheckpoint = null, outputCheckpoint = null, continuationRevision = null)
            },
            gatewayCapability = gatewayCapability,
            gatewayToolCheckpoint = (capabilityToolCheckpoint ?: previous?.gatewayToolCheckpoint).takeIf { gatewayCapability != null },
            observedOutcome = decision.gatewayCapabilityCheckpoint?.observedWait(previous?.observedOutcome) ?: previous?.observedOutcome
        )
        val row = ProviderWait(request.runId, run.ownershipFence, scheduledDecision.scope, scheduledDecision.retryAt, json.encodeToString(checkpoint))
        val acceptedAuthority = decision.authority ?: return refused(NoWaitReason.AUTHORITY_UNAVAILABLE)
        if (!acceptedAuthority.matches(limited)) return refused(NoWaitReason.AUTHORITY_CHANGED)
        // Read the checkpoint first, then validate the authority captured before the
        // rejected operation. A settings change cannot become a new scheduling grant.
        acceptedAuthority.validate(settings)
        val dao = database.agentPersistenceDao()
        return persistProviderWaitSafely(
            persist = {
                when {
                    running -> dao.deferRunningProvider(row)
                    request.providerWaitClaimId != null || run.startedAt != null -> previousRow?.let { dao.redeferClaimedProvider(it, row, request.providerWaitClaimId) } == true
                    else -> dao.deferProvider(row)
                }
            },
            observeOwned = {
                // A transaction may have committed before its result was lost.
                // Only an atomic read of the exact row and both owners can prove it.
                database.withTransaction {
                    val currentRow = dao.rawProviderWait(row.runId)
                    val currentRun = dao.rawRecoveryRun(row.runId)
                    val currentMessage = currentRun?.let { dao.rawRecoveryMessage(it.assistantMessageId) }
                    val owned = currentRun?.ownershipFence == row.fence && currentMessage?.currentRunId == row.runId && currentMessage?.ownershipFence == row.fence
                    when {
                        currentRow == row && owned && currentRun?.status == "WAITING_PROVIDER_LIMIT" -> true
                        currentRow == previousRow && owned && currentRun?.status == run.status -> false
                        else -> null
                    }
                }
            },
            enqueue = {
                val retryAt = dao.providerWaits().filter { it.scope == row.scope }.minOfOrNull { it.retryAt } ?: row.retryAt
                ProviderLimitResumeWorker.enqueueConfirmed(context, row.scope, retryAt)
            }
        )
    }

    suspend fun pendingIds(chatId: Int? = null, profileUid: String? = null): Set<String> = database.agentPersistenceDao().providerWaits().mapNotNullTo(hashSetOf()) { row ->
        val run = database.agentRunDao().getById(row.runId)
        row.runId.takeIf { run != null && (chatId == null || run.chatId == chatId) && (profileUid == null || run.profileUid == profileUid) }
    }

    /** Retry reattaches to the durable slot owner before preparing a new action. */
    internal suspend fun reattach(message: MessageV2): ProviderWaitDeadline? = reattach(message, null)

    /** A workflow control may only reschedule the exact run and fence shown to the user. */
    internal suspend fun reattachOwned(message: MessageV2, expected: AgentRun): ProviderWaitDeadline? = reattach(message, expected)

    private suspend fun reattach(message: MessageV2, expected: AgentRun?): ProviderWaitDeadline? {
        val dao = database.agentPersistenceDao()
        return ProviderWaitReattachment.reattach(
            message,
            expected,
            dao::recoveryMessage,
            dao::recoveryRun,
            dao::rawProviderWait,
            project = { row -> ProviderWaitSchedule.prepare(listOf(row), settings::fetchPlatformV2s).single().project() },
            enqueue = { scope, retryAt -> ProviderLimitResumeWorker.enqueueConfirmed(context, scope, retryAt) }
        )
    }

    /** Live scheduler observations remain bound to the saved wait, never to a historical verdict. */
    internal fun observeRecoveryOwners(rows: List<ProviderWait>): kotlinx.coroutines.flow.Flow<List<ProviderWaitOwnership>> =
        observeProviderWaitOwners(rows) { scope ->
            androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("provider-limit:$scope")
                .map { work -> work.map { it.state.name } }
        }

    suspend fun combinedRoots(runIds: Set<String>): List<String> = database.agentPersistenceDao().providerWaits().filter { it.runId in runIds }.mapNotNull { row ->
        runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint).tools?.combined?.rootBudgetId }.getOrNull()
    }

    suspend fun reconcile() {
        database.agentPersistenceDao().terminalProviderWaitIds().forEach { reconcileTerminalCheckpointSafely(it) }
        // A crash between the atomic claim and dispatch leaves the same QUEUED owner.
        database.agentPersistenceDao().providerWaits().groupBy { it.scope }.forEach { (scope, rows) ->
            rows.mapNotNull { runCatching { json.decodeFromString<ProviderWaitCheckpoint>(it.checkpoint).decision }.getOrNull() }
                .filter { it.gatewayCapabilityCheckpoint == null }
                .forEach(dev.chungjungsoo.gptmobile.data.network.ProviderCooldown::restore)
            val safe = rows.filter { row -> database.agentRunDao().getById(row.runId)?.let { it.ownershipFence == row.fence && it.status in setOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "QUEUED") } == true }
            safe.minOfOrNull { it.retryAt }?.let { ProviderLimitResumeWorker.enqueue(context, scope, it) }
        }
    }

    suspend fun ready(scope: String): List<AgentRunRequest> = readyActions(scope).filter { it.saved.mode == ProviderWaitMode.INITIAL }.map { it.request }

    /** Inspect only the owned checkpoint; no profile, input, receipt or model is prepared. */
    internal suspend fun expireLocalMemoryWait(scope: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!scope.startsWith(LocalMemoryWaitCheckpoint.SCOPE_PREFIX)) return false
        dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
        val runId = scope.removePrefix(LocalMemoryWaitCheckpoint.SCOPE_PREFIX).takeIf { it.isNotBlank() } ?: return false
        val dao = database.agentPersistenceDao()
        return database.withTransaction {
            val row = dao.rawProviderWait(runId)?.takeIf { it.scope == scope } ?: return@withTransaction false
            val run = dao.rawRecoveryRun(runId) ?: return@withTransaction false
            // A claimed or running continuation keeps its existing dispatch owner.
            if (run.status != "WAITING_MEMORY" || run.ownershipFence != row.fence) return@withTransaction false
            val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return@withTransaction false
            val memory = saved.localMemory ?: return@withTransaction false
            if (saved.version != 2 ||
                saved.mode != ProviderWaitMode.LOCAL_MEMORY ||
                saved.decision != null ||
                memory.createdAtMillis < 0 ||
                memory.taskDeadlineMillis !in memory.createdAtMillis..nowMillis
            ) {
                return@withTransaction false
            }
            blockMemory(row, saved, "DEADLINE_EXPIRED")
        }
    }

    internal suspend fun readyActions(scope: String): List<ProviderWaitResume> {
        dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
        val dao = database.agentPersistenceDao()
        val result = mutableListOf<ProviderWaitResume>()
        var nextDeadline: Long? = null
        for (initialRow in dao.providerWaits().filter { it.scope == scope }) {
            var row = initialRow
            val run = database.agentRunDao().getById(row.runId) ?: continue
            if (run.ownershipFence != row.fence || run.status !in setOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "QUEUED")) continue
            val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull()
            if (saved == null) {
                if (run.status == "WAITING_MEMORY" || row.scope.startsWith(LocalMemoryWaitCheckpoint.SCOPE_PREFIX)) {
                    dao.blockCurrentMemoryWait(
                        row,
                        buildJsonObject {
                            put("failure_origin", "LOCAL_RESOURCE")
                            put("code", "LOCAL_MEMORY_RESUME_BLOCKED")
                            put("memory_resume_reason", "CHECKPOINT_INVALID")
                        }
                    )
                    continue
                }
                blockRow(row, "PROVIDER_WAIT_CHECKPOINT_INVALID")
                continue
            }
            if ((run.status == "WAITING_MEMORY" || row.scope.startsWith(LocalMemoryWaitCheckpoint.SCOPE_PREFIX)) && saved.mode != ProviderWaitMode.LOCAL_MEMORY) {
                blockMemory(row, saved, "WAIT_MODE_CHANGED")
                continue
            }
            if (saved.mode == ProviderWaitMode.LOCAL_MEMORY) {
                memoryWake(row, saved) { readyMemory(row, run, saved) }?.let(result::add)
                continue
            }
            var resultSaved: ProviderWaitCheckpoint = saved
            // A queued claim belongs to one live process. A restart can recover
            // its unsent owner; a competing wake cannot replace a live claim.
            if (run.status == "QUEUED" && saved.resumeClaimId != null && saved.resumeOwnerId == ownerId) continue
            val profiles = settings.fetchPlatformV2s()
            val current = profiles.singleOrNull { it.uid == saved.platform.uid }
            val limited = profiles.singleOrNull { it.uid == saved.limitPlatform?.uid }
            val room = dao.getChatRoom(saved.chatId)
            val decision = saved.decision
            suspend fun valid(profile: PlatformV2?, model: String, registered: String, policy: String, permission: String, participant: Boolean): Boolean =
                profile?.enabled == true &&
                    (!participant || profile.uid in room?.activePlatform.orEmpty()) &&
                    ConfiguredDispatchAuthority.profileRevision(profile) == registered &&
                    ConfiguredDispatchAuthority.matchesPolicyRevision(policy, settings.getFeatureSettings(), profile.uid, saved.chatId) &&
                    settings.providerPermissionRevision(profile.copy(model = model)) == permission &&
                    !settings.providerActivationRequired(profile.copy(model = model))
            val capturedAuthorityValid = try {
                val authority = decision?.authority
                authority?.validate(settings)
                authority != null && saved.limitPlatform?.let { authority.matches(it) } == true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            val authorized = saved.supportsResumeSchema(row.scope) &&
                capturedAuthorityValid &&
                decision?.mayWait == true &&
                decision.scope == row.scope &&
                decision.retryAt == row.retryAt &&
                valid(current, saved.platform.model, saved.registeredRevision, saved.policyRevision, saved.permissionRevision, participant = true) &&
                // A configured Research worker/reviewer may be outside the chat participants.
                // Its original role, route and permissions remain bound by captured authority.
                valid(limited, saved.limitPlatform?.model.orEmpty(), saved.limitRegisteredRevision, saved.limitPolicyRevision, saved.limitPermissionRevision, participant = false)
            if (!authorized) {
                blockRow(row, "PROVIDER_WAIT_REVIEW_REQUIRED")
                continue
            }
            val gatewayCapability = decision?.gatewayCapabilityCheckpoint ?: saved.gatewayCapability
            if (gatewayCapability != null && (saved.mode != ProviderWaitMode.INITIAL || !gatewayCapability.valid(System.currentTimeMillis()))) {
                blockRow(row, "GATEWAY_CAPABILITY_WAIT_DEADLINE_OR_CHECKPOINT_CHANGED")
                continue
            }
            if (gatewayCapability != null) {
                val expected = saved.gatewayToolCheckpoint
                val unchanged = expected != null && ToolBatchCheckpoint.forTurn(context.filesDir, saved.chatId, expected.binding, persistent = true, expectedProviderEvidenceDigest = expected.evidenceDigest, expectedProviderJournalDigest = expected.journalDigest).matchesMemoryWait(expected)
                if (!unchanged) {
                    blockRow(row, "GATEWAY_CAPABILITY_WAIT_PRIOR_OPERATION_CHANGED")
                    continue
                }
            }
            val retainedMemory = saved.localMemory
            if (retainedMemory != null) {
                if (!retainedMemory.valid(System.currentTimeMillis())) {
                    blockRow(row, "PROVIDER_WAIT_TASK_CHANGED")
                    continue
                }
                if (!retainedMemory.hasHeadroom()) {
                    nextDeadline = minOf(nextDeadline ?: Long.MAX_VALUE, minOf(System.currentTimeMillis() + LocalMemoryWaitCheckpoint.WAKE_INTERVAL_MILLIS, retainedMemory.taskDeadlineMillis))
                    continue
                }
                val journalValid = try {
                    validMemoryJournal(saved)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!journalValid) {
                    blockRow(row, "PROVIDER_WAIT_CHECKPOINT_CHANGED")
                    continue
                }
            }
            val platform = saved.platform.copy(token = current?.token)
            val limitedPlatform = requireNotNull(saved.limitPlatform).copy(token = limited?.token)
            val transport = saved.mode == ProviderWaitMode.GITHUB_TRANSPORT
            if (transport && !validTransportCheckpoint(requireNotNull(decision), run.runId, row.fence)) {
                blockRow(row, "PROVIDER_WAIT_CHECKPOINT_CHANGED")
                continue
            }
            // Resuming an already authorized GitHub read does not consume a provider
            // quota. Any later model generation still crosses normal admission.
            val blocked = if (transport) null else FreeProviderPreflight.check(limitedPlatform)
            val deadline = if (transport) row.retryAt else effectiveProviderRetryAt(row.retryAt, dev.chungjungsoo.gptmobile.data.network.ProviderCooldown.blockedUntil(row.scope), blocked?.retryAt)
            if (deadline > System.currentTimeMillis()) {
                nextDeadline = minOf(nextDeadline ?: deadline, deadline)
                continue
            }
            if (blocked != null) {
                blockRow(row, "PROVIDER_WAIT_REVIEW_REQUIRED")
                continue
            }
            val ids = (saved.users + saved.replies.flatten() + run.assistantMessageId).distinct()
            val all = ids.mapNotNull { dao.recoveryMessage(it) }.associateBy { it.id }
            val users = saved.users.mapNotNull(all::get)
            val replies = saved.replies.map { ids -> ids.mapNotNull(all::get) }
            val answer = all[run.assistantMessageId]
            if (answer == null || answer.currentRunId != row.runId || answer.ownershipFence != row.fence || users.size != saved.users.size || replies.map { it.size } != saved.replies.map { it.size } || inputDigest(users + replies.flatten()) != saved.inputDigest) {
                blockRow(row, "PROVIDER_WAIT_INPUT_CHANGED")
                continue
            }
            if (gatewayCapability != null && (answer.content.isNotBlank() || answer.thoughts.isNotBlank() || dao.rawGetToolEventsForRun(run.runId).isNotEmpty() || run.gatewayJobId != null || database.gatewayJobDao().latestSubmissionForRun(run.runId) != null || answer.timeline.any { it.profileFailure?.category in setOf("TOOL_OUTCOME_UNKNOWN", GatewayOutcomeRecovery.ERROR_CODE) })) {
                blockRow(row, "GATEWAY_CAPABILITY_WAIT_PRIOR_OPERATION_PRESENT")
                continue
            }
            if (saved.mode == ProviderWaitMode.TEXT_CONTINUATION && (saved.continuation?.prefixDigest != decision.continuationPrefixDigest || answer.content.isBlank() || researchHash(answer.content) != saved.continuation?.prefixDigest)) {
                blockRow(row, "PROVIDER_WAIT_PREFIX_CHANGED")
                continue
            }
            if (saved.mode == ProviderWaitMode.INITIAL && run.status == "WAITING_PROVIDER_LIMIT") {
                val timed = saved.closeWait(System.currentTimeMillis())
                val claimed = row.copy(checkpoint = json.encodeToString(timed))
                if (!dao.claimCurrentProviderWait(row, claimed)) continue
                row = claimed
                resultSaved = timed
            }
            if (saved.mode == ProviderWaitMode.GITHUB_STEP && !validGitHubCheckpoint(requireNotNull(decision))) {
                blockRow(row, "PROVIDER_WAIT_CHECKPOINT_CHANGED")
                continue
            }
            if (saved.mode !in setOf(ProviderWaitMode.INITIAL, ProviderWaitMode.GITHUB_STEP, ProviderWaitMode.GITHUB_TRANSPORT) && run.status != "WAITING_PROVIDER_LIMIT") continue
            val contextReplies = replies.mapIndexed { index, messages -> if (index == replies.lastIndex) messages + answer else messages }
                .ifEmpty { listOf(listOf(answer)) }
            result += ProviderWaitResume(AgentRunRequest(row.runId, saved.chatId, answer, platform, users, contextReplies, saved.tools, saved.stage, saved.participants, requireNotNull(decision.authority), localMemoryResume = retainedMemory, gatewayCapabilityResume = gatewayCapability), resultSaved, row)
        }
        nextDeadline?.let { ProviderLimitResumeWorker.enqueue(context, scope, it, append = true) }
        return result
    }

    /** A heap refusal while validating the saved work is a wait, even at the final claim boundary. */
    private suspend fun <T> memoryWake(row: ProviderWait, saved: ProviderWaitCheckpoint, check: suspend () -> T?): T? = try {
        check()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val memory = saved.localMemory
        val now = System.currentTimeMillis()
        if (memoryDeferred(failure) != null && memory?.valid(now) == true) {
            // Recheck the durable row after a failed transaction. Only the original,
            // unclaimed checkpoint may schedule another wake under its existing deadline.
            if (database.agentPersistenceDao().rawProviderWait(row.runId) == row) {
                dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("memory_wait")
                ProviderLimitResumeWorker.enqueue(context, row.scope, minOf(now + LocalMemoryWaitCheckpoint.WAKE_INTERVAL_MILLIS, memory.taskDeadlineMillis), append = true)
            }
        } else {
            val reason = if (failure is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged) "AUTHORITY_CHANGED" else "CHECKPOINT_UNAVAILABLE"
            blockMemory(row, saved, reason)
        }
        null
    }

    private suspend fun blockMemory(row: ProviderWait, saved: ProviderWaitCheckpoint, reason: String): Boolean {
        val details = buildJsonObject {
            put("failure_origin", "LOCAL_RESOURCE")
            put("code", "LOCAL_MEMORY_RESUME_BLOCKED")
            put("failed_stage", saved.localMemory?.operation ?: "memory_recovery")
            put("task_state", "BLOCKED")
            put("recovery_state", "BLOCKED")
            put("memory_resume_reason", reason)
            put("request_replay_allowed", false)
            put("next_action", "REVIEW_SAVED_RECOVERY")
            saved.recoveryFailure?.let { put("original_interruption", it) }
        }
        return database.agentPersistenceDao().blockCurrentMemoryWait(row, details)
    }

    private suspend fun validMemoryJournal(saved: ProviderWaitCheckpoint): Boolean {
        saved.localMemory?.outputCheckpoint?.let { expected ->
            val observed = workspace?.protectedSynthesisCheckpoint(expected.key) ?: return false
            if (memoryOutputDigest(observed) != expected.digest) return false
        }
        val checkpoint = saved.localMemory?.toolCheckpoint ?: return true
        return ToolBatchCheckpoint.forTurn(context.filesDir, saved.chatId, checkpoint.binding, persistent = true, expectedProviderEvidenceDigest = checkpoint.evidenceDigest, expectedProviderJournalDigest = checkpoint.journalDigest).matchesMemoryWait(checkpoint)
    }

    /** Headroom is checked before loading any conversation history or receipt body. */
    private suspend fun readyMemory(row: ProviderWait, run: AgentRun, saved: ProviderWaitCheckpoint): ProviderWaitResume? {
        val memory = saved.localMemory
        val now = System.currentTimeMillis()
        if (saved.version != 2 || memory == null || saved.decision != null || row.scope != LocalMemoryWaitCheckpoint.SCOPE_PREFIX + row.runId || !memory.valid(now)) {
            val expired = memory != null && memory.taskDeadlineMillis in memory.createdAtMillis..now
            blockMemory(row, saved, if (expired) "DEADLINE_EXPIRED" else "DEADLINE_OR_CHECKPOINT_INVALID")
            return null
        }
        if (run.status !in setOf("WAITING_MEMORY", "QUEUED")) {
            blockMemory(row, saved, "WAIT_OWNER_STATE_CHANGED")
            return null
        }
        if (run.status == "QUEUED" && saved.resumeClaimId != null && saved.resumeOwnerId == ownerId) return null
        val profiles = settings.fetchPlatformV2s()
        val profile = profiles.singleOrNull { it.uid == saved.platform.uid }
        val dao = database.agentPersistenceDao()
        memory.authority.validate(settings)
        val authorized = memory.authority.matches(saved.platform) &&
            profile?.enabled == true &&
            profile.uid in dao.getChatRoom(saved.chatId)?.activePlatform.orEmpty() &&
            ConfiguredDispatchAuthority.profileRevision(profile) == saved.registeredRevision &&
            ConfiguredDispatchAuthority.matchesPolicyRevision(saved.policyRevision, settings.getFeatureSettings(), profile.uid, saved.chatId) &&
            settings.providerPermissionRevision(profile.copy(model = saved.platform.model)) == saved.permissionRevision &&
            !settings.providerActivationRequired(profile.copy(model = saved.platform.model))
        if (!authorized) {
            blockMemory(row, saved, "AUTHORITY_CHANGED")
            return null
        }
        if (row.retryAt > now || !memory.hasHeadroom()) {
            dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("memory_wait")
            ProviderLimitResumeWorker.enqueue(context, row.scope, minOf(maxOf(row.retryAt, now + LocalMemoryWaitCheckpoint.WAKE_INTERVAL_MILLIS), memory.taskDeadlineMillis), append = true)
            return null
        }
        if (!validMemoryJournal(saved)) {
            blockMemory(row, saved, "TOOL_JOURNAL_CHANGED")
            return null
        }
        val ids = (saved.users + saved.replies.flatten() + run.assistantMessageId).distinct()
        val all = ids.mapNotNull { dao.recoveryMessage(it) }.associateBy { it.id }
        val users = saved.users.mapNotNull(all::get)
        val replies = saved.replies.map { group -> group.mapNotNull(all::get) }
        val answer = all[run.assistantMessageId]
        // recoveryMessage already resolves archived text and combined documents.
        val complete = users + replies.flatten()
        if (answer == null || answer.currentRunId != row.runId || answer.ownershipFence != row.fence || users.size != saved.users.size || replies.map { it.size } != saved.replies.map { it.size } || memoryWaitInputDigest(complete) != saved.inputDigest) {
            blockMemory(row, saved, "INPUT_CHANGED")
            return null
        }
        if (memory.toolCheckpoint == null && (answer.content.isNotBlank() || answer.thoughts.isNotBlank() || dao.rawMaxToolEventSequence(row.runId) != null)) {
            blockMemory(row, saved, "INITIAL_OUTPUT_PRESENT")
            return null
        }
        val contextReplies = replies.mapIndexed { index, messages -> if (index == replies.lastIndex) messages + answer else messages }.ifEmpty { listOf(listOf(answer)) }
        val request = AgentRunRequest(row.runId, saved.chatId, answer, saved.platform.copy(token = profile.token), users, contextReplies, saved.tools, saved.stage, saved.participants, memory.authority, localMemoryResume = memory)
        return ProviderWaitResume(request, saved, row)
    }

    internal suspend fun resumeMemory(action: ProviderWaitResume): AgentRunRequest? {
        if (action.saved.mode != ProviderWaitMode.LOCAL_MEMORY) return null
        return memoryWake(action.row, action.saved) { claimMemory(action) }
    }

    private suspend fun claimMemory(action: ProviderWaitResume): AgentRunRequest? {
        val memory = action.saved.localMemory ?: return null
        val now = System.currentTimeMillis()
        memory.authority.validate(settings)
        if (!memory.valid(now)) {
            blockMemory(action.row, action.saved, "DEADLINE_EXPIRED")
            return null
        }
        if (!memory.hasHeadroom()) {
            ProviderLimitResumeWorker.enqueue(context, action.row.scope, minOf(now + LocalMemoryWaitCheckpoint.WAKE_INTERVAL_MILLIS, memory.taskDeadlineMillis), append = true)
            return null
        }
        if (!validMemoryJournal(action.saved)) {
            blockMemory(action.row, action.saved, "TOOL_JOURNAL_CHANGED")
            return null
        }
        val dao = database.agentPersistenceDao()
        if (dao.rawProviderWait(action.row.runId) != action.row || action.row.retryAt > now) return null
        val run = dao.recoveryRun(action.row.runId) ?: return null
        if (run.ownershipFence != action.row.fence || run.status !in setOf("WAITING_MEMORY", "QUEUED")) return null
        if (run.status == "QUEUED" && action.saved.resumeClaimId != null && action.saved.resumeOwnerId == ownerId) return null
        val claim = java.util.UUID.randomUUID().toString()
        val count = Math.addExact(action.saved.resumeCount, 1)
        if (count > 8) {
            blockMemory(action.row, action.saved, "RESUME_LIMIT_REACHED")
            return null
        }
        val saved = action.saved.copy(resumeClaimId = claim, resumeOwnerId = ownerId, resumeClaimedAtMillis = now, resumeCount = count, localMemory = memory.copy(attempts = count))
        val claimed = action.row.copy(checkpoint = json.encodeToString(saved))
        val accepted = database.withTransaction {
            if (dao.rawProviderWait(action.row.runId) != action.row) return@withTransaction false
            val ids = action.saved.users + action.saved.replies.flatten()
            // The prepared request already holds the conversation. Never load a second
            // full copy to validate it under the claim transaction.
            val digest = memoryWaitInputDigest(ids) { id -> dao.recoveryMessage(id)?.takeIf { it.chatId == action.saved.chatId } }
            if (digest != action.saved.inputDigest) {
                blockMemory(action.row, action.saved, "INPUT_CHANGED")
                return@withTransaction false
            }
            if (!memory.valid(System.currentTimeMillis())) {
                blockMemory(action.row, action.saved, "DEADLINE_EXPIRED")
                return@withTransaction false
            }
            dao.claimCurrentProviderWait(action.row, claimed)
        }
        if (!accepted) return null
        return action.request.copy(providerWaitClaimId = claim, localMemoryResume = saved.localMemory)
    }

    private suspend fun validGitHubCheckpoint(decision: ProviderLimitDecision): Boolean {
        val expected = decision.gitHubCheckpoint ?: return false
        val checkpoint = workspace?.protectedSynthesisCheckpoint("github-output:${expected.binding}") ?: return false
        return expected.matches(checkpoint)
    }

    private suspend fun validTransportCheckpoint(decision: ProviderLimitDecision, runId: String, fence: Long): Boolean {
        val expected = decision.gitHubTransportCheckpoint ?: return false
        if (expected.expired(System.currentTimeMillis()) || expected.taskDeadlineMillis?.let { decision.retryAt >= it } == true) return false
        val checkpoint = workspace?.protectedSynthesisCheckpoint(expected.key) ?: return false
        return expected.matches(checkpoint) &&
            checkpoint["owner_run_id"] == JsonPrimitive(runId) &&
            checkpoint["owner_fence"] == JsonPrimitive(fence) &&
            checkpoint["retry_not_before_ms"] == JsonPrimitive(decision.retryAt)
    }

    /** A prepared descriptor alone must not advertise a wake that scheduling declined. */
    internal suspend fun reconcileUnscheduledTransportWait(request: AgentRunRequest, decision: ProviderLimitDecision, scheduling: ProviderWaitSchedulingResult): Boolean {
        if (scheduling.waiting) return false
        val expected = decision.gitHubTransportCheckpoint ?: return false
        val store = workspace ?: return false
        return try {
            val dao = database.agentPersistenceDao()
            val owned = database.withTransaction {
                val row = dao.rawProviderWait(request.runId)
                val run = dao.rawRecoveryRun(request.runId)
                val owner = run?.let { dao.rawRecoveryMessage(it.assistantMessageId) }
                if (run == null || run.ownershipFence != request.assistantMessage.ownershipFence || owner?.currentRunId != request.runId || owner.ownershipFence != run.ownershipFence) return@withTransaction null
                val saved = row?.let { runCatching { json.decodeFromString<ProviderWaitCheckpoint>(it.checkpoint) }.getOrNull() }
                row?.fence == run.ownershipFence && saved?.decision?.gitHubTransportCheckpoint == expected && run.status in setOf("WAITING_PROVIDER_LIMIT", "QUEUED")
            }
            // A lost save response can still leave a real owner. Do not revoke it,
            // nor guess ownership when the current fence or storage cannot be read.
            if (owned != false) return false
            val previous = store.protectedSynthesisCheckpoint(expected.key)?.takeIf(expected::matches) ?: return false
            val failure = ProviderRecoveryFailure("PROVIDER_WAIT_REVIEW_REQUIRED", ProviderRecoveryFailure.interruption(previous))
            val blocked = JsonObject(
                failure.block(previous) + buildJsonObject {
                    put("automatic_wake", false)
                    put("wake_owner_state", if (scheduling.persisted == null) "RECONCILIATION_REQUIRED" else "NOT_PERSISTED")
                    put("wait_scheduling", scheduling.fields())
                    if (scheduling.persisted == null) put("next_action", "RECONCILE_WAIT_OWNERSHIP")
                }
            )
            store.saveProtectedSynthesisCheckpoint(expected.key, request.chatId, request.runId, blocked, expectedDigest = expected.digest, expectedRunFence = request.assistantMessage.ownershipFence)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ProviderRetry", "TRANSPORT_WAIT_RECONCILIATION_PENDING · runId=${request.runId} · cause=${failure.javaClass.simpleName}", "W")
            false
        }
    }

    internal suspend fun blockIfCurrent(action: ProviderWaitResume, reason: String) {
        if (action.saved.mode == ProviderWaitMode.LOCAL_MEMORY) blockMemory(action.row, action.saved, reason) else blockRow(action.row, reason)
    }

    private suspend fun blockRow(row: ProviderWait, reason: String) {
        val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull()
        val refusal = ProviderRecoveryFailure(reason)
        val failure = saved?.let { recoveryForWait(row, it, refusal) } ?: refusal
        if (database.agentPersistenceDao().blockCurrentProviderWait(row, reason, failure.original, failure.correlation)) synchronizeRecoveryCheckpointSafely(row, reason)
    }

    internal suspend fun localRecoveryFailure(request: AgentRunRequest, failure: ProviderRecoveryFailure): ProviderRecoveryFailure {
        val row = database.agentPersistenceDao().rawProviderWait(request.runId)?.takeIf { it.fence == request.assistantMessage.ownershipFence } ?: return failure
        val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return failure
        if (saved.resumeClaimId != request.providerWaitClaimId) return failure
        return recoveryForWait(row, saved, failure)
    }

    /** Retain the local failure before the coordinator releases its current owner. */
    internal suspend fun recordRecoveryFailure(request: AgentRunRequest, code: String?, details: kotlinx.serialization.json.JsonObject? = null) {
        if (code !in ProviderRecoveryFailure.CODES) return
        val row = database.agentPersistenceDao().rawProviderWait(request.runId) ?: return
        if (row.fence != request.assistantMessage.ownershipFence) return
        val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return
        if (saved.resumeClaimId != request.providerWaitClaimId) return
        val failure = recoveryForWait(row, saved, ProviderRecoveryFailure(requireNotNull(code), details?.get("original_interruption") as? JsonObject, ProviderRecoveryFailure.retainedDetails(details) ?: JsonObject(emptyMap())))
        if (database.agentPersistenceDao().recordCurrentProviderRecovery(row, requireNotNull(failure.event().failureDetails))) synchronizeRecoveryCheckpointSafely(row, code)
    }

    private suspend fun recoveryForWait(row: ProviderWait, saved: ProviderWaitCheckpoint, failure: ProviderRecoveryFailure): ProviderRecoveryFailure {
        saved.decision?.gitHubTransportCheckpoint?.let { expected ->
            val observed = try {
                workspace?.protectedSynthesisCheckpoint(expected.key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val original = failure.original ?: (saved.recoveryFailure?.get("original_interruption") as? JsonObject) ?: observed?.takeIf(expected::matches)?.let(ProviderRecoveryFailure::interruption)
            return ProviderRecoveryFailure(failure.code, original, JsonObject(failure.correlation + transportCorrelation(expected, saved, row)))
        }
        val expected = saved.decision?.gitHubCheckpoint
        var observedCheckpoint: JsonObject? = null
        var checkpointRead = false
        if (expected != null && (failure.original == null || failure.code == "PROVIDER_WAIT_CHECKPOINT_CHANGED")) {
            try {
                observedCheckpoint = workspace?.protectedSynthesisCheckpoint("github-output:${expected.binding}")
                checkpointRead = workspace != null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A local refusal remains reportable when its earlier bytes cannot be read.
            }
        }
        val original = failure.original ?: expected?.let { checkpoint ->
            val digest = JsonPrimitive(checkpoint.digest)
            val recorded = saved.recoveryFailure?.takeIf { it["checkpoint_digest"] == digest }
            (recorded?.get("original_interruption") as? JsonObject) ?: observedCheckpoint?.takeIf {
                checkpoint.matches(it) || (it["latest_recovery_failure"] as? JsonObject)?.get("checkpoint_digest") == digest
            }?.let(ProviderRecoveryFailure::interruption)
        }
        val observation = JsonObject(
            ProviderRecoveryFailure.retainedDetails(saved.recoveryFailure).orEmpty() +
                (if (expected != null && failure.code == "PROVIDER_WAIT_CHECKPOINT_CHANGED" && checkpointRead) ProviderRecoveryFailure.checkpointCorrelation(expected, observedCheckpoint) else emptyMap()) +
                failure.correlation
        )
        return ProviderRecoveryFailure(failure.code, ProviderRecoveryFailure.retainedInterruption(original), JsonObject(observation + ProviderRecoveryFailure.correlation(expected, saved.resumeClaimId, row.fence, row.runId)))
    }

    private suspend fun synchronizeRecoveryCheckpointSafely(row: ProviderWait, code: String) {
        try {
            synchronizeRecoveryCheckpoint(row, code)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The fenced wait receipt remains authoritative when workspace
            // storage is unavailable; do not strand terminal publication.
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ProviderRetry", "RECOVERY_CHECKPOINT_PENDING · runId=${row.runId} · code=$code · cause=${failure.javaClass.simpleName}", "W")
        }
    }

    private suspend fun synchronizeRecoveryCheckpoint(row: ProviderWait, code: String) {
        val previousWait = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return
        val current = database.agentPersistenceDao().rawProviderWait(row.runId)?.takeIf { it.fence == row.fence } ?: return
        val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(current.checkpoint) }.getOrNull() ?: return
        saved.decision?.gitHubTransportCheckpoint?.let { expected ->
            if (saved.resumeClaimId != previousWait.resumeClaimId || expected != previousWait.decision?.gitHubTransportCheckpoint) return
            val store = workspace ?: return
            val previous = store.protectedSynthesisCheckpoint(expected.key)?.takeIf(expected::matches) ?: return
            val failure = ProviderRecoveryFailure(code, ProviderRecoveryFailure.interruption(previous), transportCorrelation(expected, saved, row))
            store.saveProtectedSynthesisCheckpoint(expected.key, saved.chatId, row.runId, failure.block(previous), expectedDigest = expected.digest, expectedRunFence = row.fence)
            return
        }
        if (saved.resumeClaimId != previousWait.resumeClaimId || saved.decision?.gitHubCheckpoint != previousWait.decision?.gitHubCheckpoint) return
        val expected = saved.decision?.gitHubCheckpoint ?: return
        val store = workspace ?: return
        val key = "github-output:${expected.binding}"
        val previous = store.protectedSynthesisCheckpoint(key) ?: return
        // A newer checkpoint belongs to its own outcome. Never rewrite it merely
        // because this wait was blocked after its original authority changed.
        if (!expected.matches(previous)) return
        val failure = ProviderRecoveryFailure(code, ProviderRecoveryFailure.interruption(previous), JsonObject(ProviderRecoveryFailure.retainedDetails(saved.recoveryFailure).orEmpty() + ProviderRecoveryFailure.correlation(expected, saved.resumeClaimId, row.fence, row.runId)))
        store.saveProtectedSynthesisCheckpoint(key, saved.chatId, row.runId, failure.block(previous), expectedDigest = expected.digest, expectedRunFence = row.fence)
    }

    internal suspend fun reconcileTerminalCheckpointSafely(runId: String): Boolean = try {
        reconcileTerminalCheckpoint(runId)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Readiness", "PROVIDER_CHECKPOINT_RECONCILIATION_PENDING · run=$runId · reason=${failure.javaClass.simpleName}", "W")
        false
    }

    internal suspend fun reconcileTerminalCheckpoint(runId: String): Boolean {
        val repository = workspace ?: return false
        val dao = database.agentPersistenceDao()
        val run = dao.rawRecoveryRun(runId) ?: return false
        if (run.status !in GitHubProviderTerminalCheckpoint.terminalStatuses) return false
        val row = dao.rawProviderWait(runId)?.takeIf { it.fence == run.ownershipFence } ?: return false
        val saved = runCatching { json.decodeFromString<ProviderWaitCheckpoint>(row.checkpoint) }.getOrNull() ?: return false
        saved.decision?.gitHubTransportCheckpoint?.let { expected ->
            if (saved.mode != ProviderWaitMode.GITHUB_TRANSPORT || saved.chatId != run.chatId) return false
            val checkpoint = repository.protectedSynthesisCheckpoint(expected.key) ?: return false
            val terminal = GitHubProviderTerminalCheckpoint.reconcile(checkpoint, expected, run.status, run.terminalError, saved.recoveryFailure, transportCorrelation(expected, saved, row)) ?: return false
            return repository.finishProviderCheckpoint(expected.key, run.chatId, runId, row.fence, expected.digest, run.status, terminal)
        }
        val expected = saved.decision?.gitHubCheckpoint ?: return false
        if (saved.mode != ProviderWaitMode.GITHUB_STEP || saved.chatId != run.chatId) return false
        val id = "github-output:${expected.binding}"
        val checkpoint = repository.protectedSynthesisCheckpoint(id) ?: return false
        val terminal = GitHubProviderTerminalCheckpoint.reconcile(checkpoint, expected, run.status, run.terminalError, saved.recoveryFailure, ProviderRecoveryFailure.correlation(expected, saved.resumeClaimId, row.fence, row.runId)) ?: return false
        return repository.finishProviderCheckpoint(id, run.chatId, runId, row.fence, expected.digest, run.status, terminal)
    }

    internal suspend fun resumeGitHubStep(action: ProviderWaitResume): AgentRunRequest? {
        val decision = action.saved.decision ?: return null
        if (action.saved.mode != ProviderWaitMode.GITHUB_STEP || !validGitHubCheckpoint(decision)) return null
        return claimGitHubWait(action, decision)
    }

    internal suspend fun resumeGitHubTransport(action: ProviderWaitResume): AgentRunRequest? {
        val decision = action.saved.decision ?: return null
        if (action.saved.mode != ProviderWaitMode.GITHUB_TRANSPORT || !validTransportCheckpoint(decision, action.row.runId, action.row.fence)) return null
        // Revalidate at the claim boundary as well as while enumerating ready work.
        val authority = decision.authority ?: return null
        authority.validate(settings)
        return claimGitHubWait(action, decision)
    }

    private suspend fun claimGitHubWait(action: ProviderWaitResume, decision: ProviderLimitDecision): AgentRunRequest? {
        val dao = database.agentPersistenceDao()
        val now = System.currentTimeMillis()
        if (dao.rawProviderWait(action.row.runId) != action.row || action.row.retryAt > now) return null
        val run = dao.recoveryRun(action.row.runId) ?: return null
        if (run.ownershipFence != action.row.fence) return null
        if (run.status !in setOf("WAITING_PROVIDER_LIMIT", "QUEUED")) return null
        if (run.status == "QUEUED" && action.saved.resumeClaimId != null && action.saved.resumeOwnerId == ownerId) return null
        val claim = java.util.UUID.randomUUID().toString()
        val timed = if (run.status == "WAITING_PROVIDER_LIMIT") action.saved.closeWait(now) else action.saved
        val claimed = action.row.copy(checkpoint = json.encodeToString(timed.copy(resumeClaimId = claim, resumeOwnerId = ownerId, resumeClaimedAtMillis = now, resumeCount = Math.addExact(action.saved.resumeCount, 1))))
        if (!dao.claimCurrentProviderWait(action.row, claimed)) return null
        return action.request.copy(providerGitHubCheckpoint = decision.gitHubCheckpoint, providerGitHubTransportCheckpoint = decision.gitHubTransportCheckpoint, providerWaitClaimId = claim)
    }

    private fun transportCorrelation(expected: dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint, saved: ProviderWaitCheckpoint, row: ProviderWait): JsonObject = buildJsonObject {
        put("checkpoint_binding", expected.binding)
        put("checkpoint_digest", expected.digest)
        saved.resumeClaimId?.let { put("resume_claim_id", it) }
        put("ownership_fence", row.fence)
        put("run_id", row.runId)
    }

    internal suspend fun startClaimed(request: AgentRunRequest): Boolean =
        request.providerWaitClaimId?.let { database.agentPersistenceDao().startClaimedProviderWait(request.runId, it, System.currentTimeMillis()) } == true

    /** Called only after the coordinator proves no live job or deferred launch owns this claim. */
    internal suspend fun releaseUnstarted(request: AgentRunRequest): Boolean {
        val claim = request.providerWaitClaimId ?: return false
        val row = database.agentPersistenceDao().releaseUnstartedProviderWait(request.runId, claim) ?: return false
        ProviderLimitResumeWorker.enqueue(context, row.scope, row.retryAt, append = true)
        return true
    }

    internal suspend fun resumeResearch(action: ProviderWaitResume): AgentRunRequest? {
        val request = action.request
        val saved = action.saved
        val deferred = saved.deferredStage ?: return null
        if (saved.mode != ProviderWaitMode.RESEARCH_STAGE || !deferred.limit.knownNotAccepted || deferred.limit != saved.decision) return null
        requireNotNull(saved.decision.authority) { "PROVIDER_WAIT_AUTHORITY_UNAVAILABLE" }.validate(settings)
        val sourceId = deferred.rootWorkId.substringAfterLast(':').toIntOrNull() ?: return null
        if (deferred.rootWorkId != "${request.chatId}:$sourceId" || request.userMessages.none { it.id == sourceId }) return null
        val runId = "provider-resume:" + researchHash("${request.runId}:${action.row.fence}:${action.row.checkpoint}")
        val source = request.userMessages.lastOrNull() ?: return null
        val prior = database.agentRunDao().getById(request.runId) ?: return null
        val persisted = database.agentPersistenceDao().persistProviderResearchRetry(
            action.row,
            PersistAgentRetryRequest(
                source,
                request.assistantMessage,
                AgentRunDraft(runId, request.platform.uid, prior.providerSnapshot, request.platform.model, System.currentTimeMillis() / 1000, synthesisSnapshot = prior.synthesisSnapshot),
                recovery = TaskResumeDescriptor(deferred.rootWorkId, sourceId, runId, TaskRecoveryAction.RETRY_FAILED_STAGE)
            )
        ) ?: return null
        val replies = request.assistantMessages.mapIndexed { index, row -> if (index == request.assistantMessages.lastIndex) row.filter { it.id != persisted.assistantMessage.id } + persisted.assistantMessage else row }
            .ifEmpty { listOf(listOf(persisted.assistantMessage)) }
        return request.copy(runId = runId, assistantMessage = persisted.assistantMessage, assistantMessages = replies)
    }

    internal suspend fun resumeTextContinuation(action: ProviderWaitResume): AgentRunRequest? {
        val request = action.request
        val saved = action.saved
        val continuation = saved.continuation ?: return null
        if (saved.mode != ProviderWaitMode.TEXT_CONTINUATION || saved.decision?.knownNotAccepted != true || saved.decision.continuationPrefixDigest != continuation.prefixDigest) return null
        requireNotNull(saved.decision.authority) { "PROVIDER_WAIT_AUTHORITY_UNAVAILABLE" }.validate(settings)
        val runId = "provider-continuation:" + researchHash("${request.runId}:${action.row.fence}:${action.row.checkpoint}")
        val source = request.userMessages.lastOrNull() ?: return null
        val prior = database.agentRunDao().getById(request.runId) ?: return null
        val persisted = database.agentPersistenceDao().persistProviderContinuationRetry(
            action.row,
            PersistAgentRetryRequest(
                source,
                request.assistantMessage,
                AgentRunDraft(runId, request.platform.uid, prior.providerSnapshot, request.platform.model, System.currentTimeMillis() / 1000, synthesisSnapshot = prior.synthesisSnapshot),
                recovery = TaskResumeDescriptor(continuation.rootWorkId, continuation.sourceMessageId, runId, TaskRecoveryAction.CONTINUE_RUN, continuation.prefixDigest)
            )
        ) ?: return null
        val replies = request.assistantMessages.mapIndexed { index, row -> if (index == request.assistantMessages.lastIndex) row.filter { it.id != persisted.assistantMessage.id } + persisted.assistantMessage else row }
            .ifEmpty { listOf(listOf(persisted.assistantMessage)) }
        return request.copy(runId = runId, assistantMessage = persisted.assistantMessage, assistantMessages = replies)
    }

    private suspend fun inputDigest(messages: List<MessageV2>): String = providerWaitInputDigest(database.agentPersistenceDao(), messages)

    private companion object {
        val PROCESS_OWNER_ID: String = java.util.UUID.randomUUID().toString()
    }
}

/** ContextBuilder never sends the current response row as provider input. */
internal fun providerWaitReplies(request: AgentRunRequest, assistantMessageId: Int): List<List<MessageV2>> =
    request.assistantMessages.mapIndexed { index, row ->
        // Sibling contributors keep streaming while this profile is paused. Binding
        // those mutable outputs would invalidate an otherwise unchanged request.
        if (index >= request.userMessages.lastIndex) emptyList() else row.filter { it.id > 0 && it.id != assistantMessageId }
    }

/** Every wait mode compares the same complete archive/document projection on save and wake. */
internal suspend fun providerWaitInputDigest(dao: dev.chungjungsoo.gptmobile.data.database.dao.CombinedDocumentDao, messages: List<MessageV2>): String {
    val complete = messages.map { CombinedDocuments.resolve(dao, it.decodedArchiveText()).copy(activeRevisionIndex = -1) }
    return researchHash(Json { encodeDefaults = true }.encodeToString(complete))
}
