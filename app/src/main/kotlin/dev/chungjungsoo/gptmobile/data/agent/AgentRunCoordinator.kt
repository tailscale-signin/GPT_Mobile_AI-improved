package dev.chungjungsoo.gptmobile.data.agent

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore
import dev.chungjungsoo.gptmobile.data.context.withCombinedOutcome
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunTerminalError
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.resetActiveRevision
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.ProviderFailureReceipt
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResultDisposition
import dev.chungjungsoo.gptmobile.data.network.gateway.hasClientOwnedExecutionProof
import dev.chungjungsoo.gptmobile.data.network.gateway.matchesRequestedModel
import dev.chungjungsoo.gptmobile.data.network.gateway.recoverableContent
import dev.chungjungsoo.gptmobile.data.network.gateway.recoveryDisposition
import dev.chungjungsoo.gptmobile.data.network.gateway.savedFailure
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchBackgroundRuns
import dev.chungjungsoo.gptmobile.data.research.readableWorkCount
import dev.chungjungsoo.gptmobile.presentation.service.AgentRunForegroundService
import dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome
import dev.chungjungsoo.gptmobile.util.LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS
import dev.chungjungsoo.gptmobile.util.LenientJson
import dev.chungjungsoo.gptmobile.util.collectApiStateUpdates
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

data class AgentRunRequest(
    val runId: String,
    val chatId: Int,
    val assistantMessage: MessageV2,
    val platform: PlatformV2,
    val userMessages: List<MessageV2>,
    val assistantMessages: List<List<MessageV2>>,
    val chatToolConfig: ChatMcpToolConfig? = null,
    val stage: AgentStageRequest? = null,
    val researchParticipantUids: List<String> = emptyList(),
    val providerWaitAuthority: dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority? = null,
    val providerGitHubCheckpoint: dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint? = null,
    /** A live master-tool change can revoke an unsubmitted host command. */
    val gatewayAdmissionAllowed: (() -> Boolean)? = null,
    val providerWaitClaimId: String? = null,
    val providerGitHubTransportCheckpoint: dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint? = null,
    val localMemoryResume: LocalMemoryWaitCheckpoint? = null,
    val gatewayCapabilityResume: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityWaitCheckpoint? = null
)

data class ActiveAgentRun(
    val runId: String,
    val chatId: Int,
    val profileUid: String,
    val assistantMessageId: Int? = null,
    val phase: LocalInferencePhase? = null,
    val nativeProgress: dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress? = null,
    val gatewayStage: String? = null,
    val combinedStage: CombinedDeliveryPhase? = null,
    val gatewayMessage: String? = null,
    val gatewayCheckpoint: Int? = null,
    val gatewayRound: Int? = null,
    val gatewayToolCalls: Int? = null,
    val gatewayUsefulToolCalls: Int? = null,
    val gatewayRepositoryToolCalls: Int? = null,
    val gatewayNoProgress: Int? = null,
    val gatewayCurrentTool: String? = null,
    val gatewayRoute: String? = null,
    val gatewayResultQuality: String? = null,
    val gatewayWorkflowProfile: String? = null,
    val gatewayFullToolCount: Int? = null,
    val gatewaySelectedToolCount: Int? = null,
    val gatewayRecoveryAttempt: Int? = null,
    val gatewayWorkState: GatewayWorkState = GatewayWorkState.STARTING,
    val gatewayActivity: List<GatewayActivitySample> = emptyList(),
    val intelligenceEstimate: IntelligenceLatencyEstimate? = null,
    val intelligenceEstimateStartedNanos: Long? = null,
    val acceptedIntelligenceEffort: IntelligenceEffort? = null,
    val intelligenceForecast: IntelligenceLatencyForecast? = null,
    val intelligenceControl: IntelligenceRunControlSnapshot? = null,
    val researchRootWorkId: String? = null,
    val gatewayActiveAgents: Set<Int> = emptySet()
)

data class AgentRunNotice(
    val chatId: Int,
    val runId: String,
    val message: String,
    val persistent: Boolean = false
)

@Singleton
class AgentRunCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val chatRepository: ChatRepository,
    private val gatewayAPI: GatewayAPI,
    private val settingRepository: SettingRepository,
    private val completionStore: GenerationCompletionStore,
    private val synthesisPlanner: CombinedSynthesisPlanner? = null,
    private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null,
    private val providerWaits: ProviderWaitStore? = null,
    private val collectionDecisions: CombinedCollectionDecisionStore? = null,
    private val gatewayChatSubmission: GatewayChatSubmission? = null,
    private val gatewayQueue: dev.chungjungsoo.gptmobile.data.queue.GatewayQueueStore? = null,
    private val researchRuntimeFactory: dev.chungjungsoo.gptmobile.data.research.ResearchRuntimeFactory? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val providerTransfers = ConcurrentHashMap<String, Job>()
    private val checkpointWriteGate = CheckpointWriteGate()
    private val cancellationContexts = ConcurrentHashMap<String, dev.chungjungsoo.gptmobile.data.delegation.DelegationCancellationContext>()
    private val intelligenceControls = ConcurrentHashMap<String, IntelligenceRunControlScope>()
    private val combinedRoots = ConcurrentHashMap<String, String>()
    private val researchLifecycles = ConcurrentHashMap<String, dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle>()
    private val recoveryLock = Mutex()
    private val gatewayRecoveryAttemptAtMs = ConcurrentHashMap<String, Long>()
    private var gatewayRecoveryNetworkEpoch = -1L
    private val gatewayRecoveryFailures = ConcurrentHashMap<String, Int>()
    private val chatLocks = ConcurrentHashMap<Int, Mutex>()
    private val interruptingRunIds = ConcurrentHashMap.newKeySet<String>()
    private val excludedRunIds = ConcurrentHashMap.newKeySet<String>()
    private val _streamMessages = MutableStateFlow<Map<Int, MessageV2>>(emptyMap())
    val streamMessages = _streamMessages.asStateFlow()
    private val _activeRuns = MutableStateFlow<Map<String, ActiveAgentRun>>(emptyMap())
    private val _notices = MutableSharedFlow<AgentRunNotice>(extraBufferCapacity = 8)

    internal val isHighMemoryDevice by lazy {
        try {
            val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager?.getMemoryInfo(memInfo)
            memInfo.totalMem >= 10L * 1024 * 1024 * 1024
        } catch (_: Exception) {
            false
        }
    }

    internal val publishIntervalMillis: Long
        get() {
            return try {
                resolvePublishInterval(DeviceHardwareGovernor.inspectHardwareState(context), isHighMemoryDevice)
            } catch (_: Exception) {
                resolvePublishInterval(null, isHighMemoryDevice)
            }
        }

    val activeRuns = _activeRuns.asStateFlow()
    val notices = _notices.asSharedFlow()

    internal fun activeResearchAttemptId(rootWorkId: String): String? =
        researchLifecycles.values
            .filter { it.rootWorkId == rootWorkId && jobs[it.runId]?.isActive == true }
            .maxByOrNull { it.attempt.generation }?.attempt?.attemptId

    fun start(requests: List<AgentRunRequest>) {
        scope.launch {
            withChatGate(requests.map { it.chatId }) {
                startUnlocked(requests)
            }
        }
    }

    suspend fun resumeCombinedCollection(chatId: Int, userId: Int, rootBudgetId: String, trigger: String = "RESTORE_OR_STATE_CHANGE") = withChatGate(chatId) {
        synthesisPlanner?.prepare(chatId, userId, rootBudgetId, trigger)?.let { startUnlocked(listOf(it)) }
    }

    suspend fun removeCombinedProfile(chatId: Int, profileUid: String) {
        val ids = _activeRuns.value.values.filter { it.chatId == chatId && it.profileUid == profileUid }.mapTo(hashSetOf()) { it.runId } + deferredStarts.values.filter { it.chatId == chatId && it.platform.uid == profileUid }.map { it.runId }
        terminalizeAndCancel(ids + providerWaits?.pendingIds(chatId, profileUid).orEmpty() + remoteWaitingIds(chatId, profileUid), false, dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.SUPERSEDED_GENERATION)
    }

    suspend fun tryAnotherCombinedWriter(chatId: Int, runId: String): Boolean = withChatGate(chatId) {
        val next = synthesisPlanner?.prepareFallback(chatId, runId, userRequested = true) ?: return@withChatGate false
        startUnlocked(listOf(next))
        true
    }

    private val deferredStarts = ConcurrentHashMap<String, AgentRunRequest>()

    private fun deferUntilForeground(requests: List<AgentRunRequest>) {
        val waiting = requests.filter { deferredStarts.putIfAbsent(it.runId, it) == null }
        if (waiting.isEmpty()) return
        waiting.forEach { _notices.tryEmit(AgentRunNotice(it.chatId, it.runId, "App execution paused. Return to the app to continue; no provider request has been sent.", true)) }
        scope.launch {
            try {
                dev.chungjungsoo.gptmobile.presentation.AppForegroundTracker.visibility.first { it }
                withChatGate(waiting.map { it.chatId }) {
                    val pending = waiting.filter { request ->
                        val run = chatRepository.observeAgentRuns(request.chatId).first().firstOrNull { it.runId == request.runId }
                        run?.status == AgentRunStatus.QUEUED && (request.chatToolConfig?.combined?.let { !chatRepository.isCombinedTurnCancelled(it.rootBudgetId) } ?: true)
                    }
                    waiting.forEach { deferredStarts.remove(it.runId) }
                    startUnlocked(pending)
                }
            } finally {
                waiting.forEach { deferredStarts.remove(it.runId) }
            }
        }
    }

    suspend fun reconcileProviderWaits() {
        providerWaits?.reconcile()
    }

    /** The caller's chat gate prevents a Retry from preparing a competing owner. */
    suspend fun reattachProviderWait(message: MessageV2): Boolean = providerWaits?.reattach(message) != null

    internal suspend fun resumeProviderWaits(actions: List<ProviderWaitResume>) = withChatGate(actions.map { it.request.chatId }) {
        val requests = actions.mapNotNull { action ->
            val request = action.request
            if (jobs.containsKey(request.runId) || deferredStarts.containsKey(request.runId) || providerTransfers.containsKey(request.runId)) return@mapNotNull null
            if (stopExcludedContributor(request)) return@mapNotNull null
            val root = request.chatToolConfig?.combined?.rootBudgetId
            if (root != null && chatRepository.isCombinedTurnCancelled(root)) {
                chatRepository.finishActiveAgentRun(request.runId, AgentRunStatus.CANCELED, currentEpochSeconds(), "TURN_CANCELLED")
                return@mapNotNull null
            }
            try {
                if (action.saved.mode == ProviderWaitMode.LOCAL_MEMORY) {
                    withContext(NonCancellable) {
                        val claimed = providerWaits?.resumeMemory(action)
                        if (claimed != null) transferProviderWait(claimed)
                    }
                    return@mapNotNull null
                }
                val decision = requireNotNull(action.saved.decision) { "PROVIDER_WAIT_DECISION_UNAVAILABLE" }
                val authority = requireNotNull(decision.authority) { "PROVIDER_WAIT_AUTHORITY_UNAVAILABLE" }
                authority.validate(settingRepository)
                if (action.saved.mode in setOf(ProviderWaitMode.GITHUB_STEP, ProviderWaitMode.GITHUB_TRANSPORT)) {
                    // A worker can be replaced immediately after committing the
                    // claim. Install an independent owner before cancellation can
                    // return control; preparation stays outside this local handoff.
                    withContext(NonCancellable) {
                        val claimed = (if (action.saved.mode == ProviderWaitMode.GITHUB_TRANSPORT) providerWaits?.resumeGitHubTransport(action) else providerWaits?.resumeGitHubStep(action))?.copy(providerWaitAuthority = authority)
                        if (claimed == null) providerWaits?.blockIfCurrent(action, "PROVIDER_WAIT_REVIEW_REQUIRED") else transferProviderWait(claimed)
                    }
                    return@mapNotNull null
                }
                when (action.saved.mode) {
                    ProviderWaitMode.INITIAL -> request
                    ProviderWaitMode.LOCAL_MEMORY -> null // Claimed above, using its local resource authority.
                    ProviderWaitMode.GITHUB_STEP -> providerWaits?.resumeGitHubStep(action)
                    ProviderWaitMode.GITHUB_TRANSPORT -> providerWaits?.resumeGitHubTransport(action)
                    ProviderWaitMode.TEXT_CONTINUATION -> providerWaits?.resumeTextContinuation(action)
                    ProviderWaitMode.RESEARCH_STAGE -> providerWaits?.resumeResearch(action)
                    ProviderWaitMode.COMBINED_APPEND -> synthesisPlanner?.prepareAppendResume(request.chatId, request.runId, decision)
                }?.copy(providerWaitAuthority = authority).also { resumed ->
                    if (resumed == null) providerWaits?.blockIfCurrent(action, "PROVIDER_WAIT_REVIEW_REQUIRED")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (changed: Exception) {
                providerWaits?.blockIfCurrent(action, "PROVIDER_WAIT_REVIEW_REQUIRED")
                _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, "Saved work needs review before it can resume. Its evidence and answer are retained.", true))
                null
            }
        }
        if (requests.isNotEmpty()) startUnlocked(requests)
    }

    private fun transferProviderWait(request: AgentRunRequest) {
        val transfer = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withChatGate(request.chatId) { startUnlocked(listOf(request)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogRecorder.record("ProviderRetry", "RESUME_TRANSFER_PENDING · runId=${request.runId} · cause=${failure.javaClass.simpleName}", "W")
            }
        }
        transfer.invokeOnCompletion {
            if (providerTransfers.remove(request.runId, transfer)) {
                scope.launch {
                    withChatGate(request.chatId) {
                        if (!jobs.containsKey(request.runId) && !deferredStarts.containsKey(request.runId) && !providerTransfers.containsKey(request.runId)) providerWaits?.releaseUnstarted(request)
                    }
                }
            }
        }
        if (providerTransfers.putIfAbsent(request.runId, transfer) == null) transfer.start() else transfer.cancel()
    }

    suspend fun resumeProviderRequests(requests: List<AgentRunRequest>) = withChatGate(requests.map { it.chatId }) {
        val eligible = requests.filter { request ->
            val root = request.chatToolConfig?.combined?.rootBudgetId
            if (root != null && chatRepository.isCombinedTurnCancelled(root)) {
                chatRepository.finishActiveAgentRun(request.runId, AgentRunStatus.CANCELED, currentEpochSeconds(), "TURN_CANCELLED")
                false
            } else {
                true
            }
        }
        startUnlocked(eligible)
    }

    private fun observeProviderWaitDecision(request: AgentRunRequest, decision: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision?, result: ProviderWaitSchedulingResult) {
        val observation = mutableMapOf<String, Any?>(
            "run_id" to request.runId,
            "profile_id" to (decision?.profileUid ?: request.platform.uid),
            "model" to (decision?.model ?: request.platform.model),
            "stage" to "provider_wait",
            "provider_wait_checkpoint_hash" to dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("provider-wait-checkpoint", decision?.gitHubCheckpoint?.digest ?: decision?.gitHubTransportCheckpoint?.digest),
            "recovery_observation" to when {
                result.waiting && result.schedulerState == "ENQUEUED" -> "RETRY_SCHEDULED"
                result.waiting -> "WAITING_RETRY"
                result.persisted == null -> "RECONCILIATION_REQUIRED"
                else -> "TERMINAL"
            },
            "recovery_authority" to if (result.waiting) "VALID" else "UNVERIFIED"
        )
        observation.putAll(result.fields())
        decision?.let {
            observation["retry_delay_ms"] = dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy.remainingMillis(it.retryAt, System.currentTimeMillis())
            observation["retry_delay_source"] = when (it.retrySource) {
                "RETRY_AFTER", "RATE_LIMIT_RESET" -> "PROVIDER_HEADER"
                "APP_BACKOFF", "CONNECTIVITY_BACKOFF" -> "LOCAL_BACKOFF"
                else -> "UNKNOWN"
            }
        }
        runCatching { dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents.providerRecoveryObservation(observation) }
    }

    private suspend fun createIntelligenceControl(request: AgentRunRequest, authority: kotlin.coroutines.CoroutineContext): IntelligenceRunControlScope? {
        val config = request.chatToolConfig
        val userId = request.userMessages.lastOrNull()?.id ?: return null
        if (request.chatId <= 0 ||
            userId <= 0 ||
            request.assistantMessage.id <= 0 ||
            request.researchParticipantUids.singleOrNull() != request.platform.uid ||
            config?.github != null ||
            config?.combined != null ||
            config?.research?.researchToggle == true ||
            config?.voiceResponsePolicy != null ||
            request.stage != null ||
            request.providerWaitClaimId != null ||
            request.localMemoryResume != null
        ) {
            return null
        }
        val room = chatRepository.fetchChatRoom(request.chatId) ?: return null
        if (room.conversationMode != dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.STANDARD || room.activePlatform.singleOrNull() != request.platform.uid) return null
        val owner = IntelligenceRunIdentity(request.runId, request.chatId, userId, request.assistantMessage.id, request.platform.uid, request.assistantMessage.ownershipFence)
        return IntelligenceRunControlScope(
            owner,
            config?.intelligenceEffort,
            persist = chatRepository::persistIntelligenceRunRevision,
            resolve = chatRepository::resolveIntelligenceRunRevision,
            validate = {
                jobs[owner.runId]?.isActive == true &&
                    owner.runId !in interruptingRunIds &&
                    owner.runId !in excludedRunIds &&
                    chatRepository.researchPersistenceAllowed(owner.chatId) &&
                    chatRepository.conversationPrivacyLocked(owner.chatId) == false &&
                    chatRepository.fetchChatRoom(owner.chatId)?.let { current ->
                        current.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.STANDARD && current.activePlatform.singleOrNull() == owner.profileUid
                    } == true &&
                    run {
                        authority[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
                        true
                    }
            },
            changed = { control ->
                _activeRuns.update { runs ->
                    runs[owner.runId]?.takeIf { it.assistantMessageId == owner.assistantMessageId }?.let { active ->
                        runs + (owner.runId to active.copy(intelligenceControl = control))
                    } ?: runs
                }
            }
        )
    }

    suspend fun requestIntelligenceControl(expected: IntelligenceRunControlSnapshot, action: IntelligenceRunAction): Boolean = withChatGate(expected.owner.chatId) {
        intelligenceControls[expected.owner.runId]?.request(expected, action) == true
    }

    private suspend fun startUnlocked(incoming: List<AgentRunRequest>) {
        // Persisted quotas and the device identity must be restored before preflight
        // or a worker may calculate a new scope and bypass a previous cooldown.
        dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
        suspend fun backgroundEnabled(): Boolean = try {
            settingRepository.getFeatureSettings().backgroundGeneration
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        // All callers hold the chat gate. A due wait may have been claimed before
        // that gate; exclusion must win before preflight can defer or dispatch it.
        val included = incoming.filterNot { stopExcludedContributor(it) }
        val participantsBeforeWait = included.groupBy { rootWorkId(it.userMessages, it.runId) }.mapValues { (_, runs) -> runs.map { it.platform.uid }.distinct() }
        val requests = included.map { it.copy(researchParticipantUids = it.researchParticipantUids.ifEmpty { participantsBeforeWait[rootWorkId(it.userMessages, it.runId)].orEmpty() }) }.filter { request ->
            // Gallery requests use provider-specific web limits and cannot dispatch a model.
            val cooldown = if (request.providerGitHubTransportCheckpoint != null || request.chatToolConfig?.galleryOnly == true) {
                null
            } else {
                dev.chungjungsoo.gptmobile.data.network.providerPreflightLimit(request.platform)
            }
            val deadline = cooldown?.retryAt
            val deferred = if (deadline != null && deadline > System.currentTimeMillis()) {
                val result = providerWaits?.deferResult(request) ?: ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.WAIT_STORE_UNAVAILABLE)
                observeProviderWaitDecision(request, cooldown, result)
                if (result.failure != null) {
                    // Admission may fail before execute() owns the coroutine.
                    // Publish only through the original message fence; a wait
                    // that actually committed cannot be overwritten as QUEUED.
                    withContext(NonCancellable) {
                        val error = "The provider wait needs review before this work can resume."
                        val failure = result.retain(providerWaitFailureRecord(error, cooldown))
                        val completedAt = currentEpochSeconds()
                        val message = terminalAgentMessage(request.assistantMessage, error, completedAt, failure).withCombinedOutcome(AgentRunStatus.BLOCKED)
                        runCatching { chatRepository.commitAgentRun(message, request.runId, AgentRunStatus.BLOCKED, completedAt, error) }
                            .onFailure { AppLogRecorder.record("ProviderRetry", "WAIT_DECISION_PUBLICATION_PENDING · runId=${request.runId} · reason=${result.noWaitReason}", "W") }
                    }
                    true
                } else {
                    result.waiting
                }
            } else {
                false
            }
            !deferred
        }
        if (requests.isNotEmpty() && !AgentRunForegroundService.canStartNow() && backgroundEnabled()) {
            deferUntilForeground(requests)
            return
        }
        val participants = requests.groupBy { rootWorkId(it.userMessages, it.runId) }.mapValues { (_, runs) -> runs.map { it.platform.uid }.distinct() }
        val pending = mutableListOf<Pair<AgentRunRequest, Job>>()
        var submitted = false
        try {
            requests.distinctBy(AgentRunRequest::runId).forEach { original ->
                val request = original.copy(researchParticipantUids = original.researchParticipantUids.ifEmpty { participants[rootWorkId(original.userMessages, original.runId)].orEmpty() })
                val rootMessage = resolveTaskRecovery(request.userMessages)?.sourceMessageId ?: request.userMessages.lastOrNull()?.id
                val cancellation = dev.chungjungsoo.gptmobile.data.delegation.DelegationCancellationContext("${request.chatId}:$rootMessage", request.runId)
                val waitAuthority = request.providerWaitAuthority?.requestGuard(settingRepository)
                val savedAuthority = gatewayQueue?.guard(request, waitAuthority) ?: waitAuthority ?: kotlin.coroutines.EmptyCoroutineContext
                val checkpointContext = request.providerGitHubCheckpoint?.let { GitHubProviderResumeContext(it, request.providerWaitClaimId, request.assistantMessage.ownershipFence) } ?: kotlin.coroutines.EmptyCoroutineContext
                val transportContext = request.providerGitHubTransportCheckpoint?.let { GitHubTransportResumeContext(it, request.providerWaitClaimId, request.assistantMessage.ownershipFence) } ?: kotlin.coroutines.EmptyCoroutineContext
                val memoryScope = LocalMemoryWaitScope(request.runId).also {
                    it.taskDeadlineMillis = listOfNotNull(request.localMemoryResume?.taskDeadlineMillis, request.gatewayCapabilityResume?.taskDeadlineMillis).minOrNull()
                    it.continuationRevision = request.localMemoryResume?.continuationRevision
                    it.outputCheckpoint = request.localMemoryResume?.outputCheckpoint
                }
                val memoryResume = request.localMemoryResume?.let(::LocalMemoryResumeContext) ?: kotlin.coroutines.EmptyCoroutineContext
                val capabilityResume = request.gatewayCapabilityResume?.let { dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityResumeContext(it) } ?: kotlin.coroutines.EmptyCoroutineContext
                val acceptedEffort = AcceptedIntelligenceEffortScope(
                    request.chatToolConfig?.takeUnless { it.voiceResponsePolicy?.translationOnly == true }?.let { tools ->
                        tools.research?.takeIf { it.researchToggle && it.depth > 0 }?.effortPreset ?: tools.intelligenceEffort
                    },
                    request.chatToolConfig?.profileReasoningPreferences
                )
                val activeControl = createIntelligenceControl(request, savedAuthority)
                val job = scope.launch(context = cancellation + savedAuthority + checkpointContext + transportContext + memoryScope + memoryResume + capabilityResume + acceptedEffort + (activeControl ?: kotlin.coroutines.EmptyCoroutineContext), start = CoroutineStart.LAZY) {
                    execute(request)
                }
                if (jobs.putIfAbsent(request.runId, job) == null) {
                    cancellationContexts[request.runId] = cancellation
                    activeControl?.let { intelligenceControls[request.runId] = it }
                    request.chatToolConfig?.combined?.let { combinedRoots[request.runId] = it.rootBudgetId }
                    job.invokeOnCompletionCleanup {
                        runCatching {
                            if (!jobs.remove(request.runId, job)) return@runCatching
                            cancellationContexts.remove(request.runId)
                            intelligenceControls.remove(request.runId)?.retire()
                            combinedRoots.remove(request.runId)
                            researchLifecycles.remove(request.runId)
                            _streamMessages.update { current ->
                                if (current[request.assistantMessage.id]?.currentRunId == request.runId) current - request.assistantMessage.id else current
                            }
                            interruptingRunIds.remove(request.runId)
                            excludedRunIds.remove(request.runId)
                            _activeRuns.update { it - request.runId }
                        }
                    }
                    pending += request to job
                } else {
                    job.cancel()
                }
            }
            if (pending.isEmpty()) return

            _activeRuns.update { active ->
                active + pending.associate { (request, _) ->
                    request.runId to ActiveAgentRun(
                        runId = request.runId,
                        chatId = request.chatId,
                        profileUid = request.platform.uid,
                        assistantMessageId = request.assistantMessage.id.takeIf { it > 0 },
                        researchRootWorkId = if (request.chatToolConfig?.research?.researchToggle == true || request.chatToolConfig?.combined?.requested?.acceptedResearch != null) {
                            request.stage?.acceptedTask?.rootWorkId ?: rootWorkId(request.userMessages, request.runId)
                        } else {
                            null
                        },
                        combinedStage = request.chatToolConfig?.combined?.let { if (it.role.finalization) CombinedDeliveryPhase.VALIDATING else CombinedDeliveryPhase.COLLECTING },
                        acceptedIntelligenceEffort = request.chatToolConfig?.intelligenceEffort
                    )
                }
            }
            val backgroundGenerationEnabled = backgroundEnabled()

            if (backgroundGenerationEnabled) {
                try {
                    // Service start and stop decisions share the main thread to close the idle-stop race.
                    withContext(Dispatchers.Main.immediate) { AgentRunForegroundService.start(context) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: RuntimeException) {
                    pending.forEach { (_, job) -> job.cancel() }
                    _activeRuns.update { active -> active - pending.map { it.first.runId }.toSet() }
                    if (error is android.app.ForegroundServiceStartNotAllowedException && dev.chungjungsoo.gptmobile.presentation.AppForegroundTracker.isBackgrounded) {
                        deferUntilForeground(pending.map { it.first })
                    } else {
                        failQueuedStarts(pending.map { it.first }, error)
                    }
                    return
                }
            }
            pending.forEach { (_, job) -> job.start() }
            submitted = true
        } finally {
            // Until start(), these are only local registrations. Cancellation must
            // release them without marking the saved work as a service failure.
            if (!submitted) pending.forEach { (_, job) -> job.cancel() }
        }
    }

    /** Called under the chat gate, including after a wait was claimed outside it. */
    private suspend fun stopExcludedContributor(request: AgentRunRequest): Boolean {
        val combined = request.chatToolConfig?.combined ?: return false
        if (combined.role != CombinedRunRole.CONTRIBUTOR || request.platform.uid !in collectionDecisions?.excludedProfiles(combined.rootBudgetId).orEmpty()) return false
        deferredStarts.remove(request.runId)
        chatRepository.finishActiveAgentRun(request.runId, AgentRunStatus.CANCELED, currentEpochSeconds(), "EXCLUDED_FROM_COMBINED_TURN")
        return true
    }

    /**
     * The caller already holds the chat gate. A stale alert may identify the
     * predecessor of a newly claimed successor, so follow the same answer slot.
     * Cancel only local work; an accepted remote request cannot be undone here.
     */
    suspend fun cancelExcludedProviderWait(run: AgentRun, rootBudgetId: String) {
        if (run.profileUid !in collectionDecisions?.excludedProfiles(rootBudgetId).orEmpty()) return
        val current = chatRepository.observeAgentRuns(run.chatId).first().filter { candidate ->
            candidate.assistantMessageId == run.assistantMessageId &&
                candidate.profileUid == run.profileUid &&
                candidate.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT) &&
                CombinedAcceptedTurn.context(candidate.synthesisSnapshot)?.let { it.rootBudgetId == rootBudgetId && it.role == CombinedRunRole.CONTRIBUTOR } == true
        }
        withContext(NonCancellable) {
            current.forEach { candidate ->
                deferredStarts.remove(candidate.runId)
                providerTransfers.remove(candidate.runId)?.cancel()
                cancellationContexts[candidate.runId]?.mark(dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.SUPERSEDED_GENERATION)
                // Cancellation cleanup publishes retained partial text and does not
                // acquire the chat gate. A queued owner instead fails markRunning.
                excludedRunIds += candidate.runId
                try {
                    cancelAndJoinAgentRun(jobs[candidate.runId]) {
                        chatRepository.finishActiveAgentRun(candidate.runId, AgentRunStatus.CANCELED, currentEpochSeconds(), "EXCLUDED_FROM_COMBINED_TURN")
                    }
                } finally {
                    excludedRunIds.remove(candidate.runId)
                }
            }
        }
    }

    fun cancelChat(chatId: Int) {
        val runIds = _activeRuns.value.values
            .filter { it.chatId == chatId }
            .mapTo(mutableSetOf(), ActiveAgentRun::runId) + deferredStarts.values.filter { it.chatId == chatId }.map { it.runId }
        scope.launch { terminalizeAndCancel(runIds + providerWaits?.pendingIds(chatId).orEmpty() + remoteWaitingIds(chatId), isInterrupted = false) }
    }

    fun cancelRuns(runIds: Set<String>) {
        requestCancellation(runIds, isInterrupted = false)
    }

    fun cancelAll() {
        scope.launch { terminalizeAndCancel(jobs.keys.toSet() + providerTransfers.keys + deferredStarts.keys + providerWaits?.pendingIds().orEmpty() + remoteWaitingIds(), isInterrupted = false) }
    }

    fun interruptAll() {
        requestCancellation(jobs.keys.toSet() + providerTransfers.keys + deferredStarts.keys, isInterrupted = true)
    }

    suspend fun cancelChatAndJoin(chatId: Int, origin: dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin = dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.USER_WHOLE_RUN) {
        val runIds = _activeRuns.value.values
            .filter { it.chatId == chatId }
            .mapTo(mutableSetOf(), ActiveAgentRun::runId) + deferredStarts.values.filter { it.chatId == chatId }.map { it.runId }
        withContext(NonCancellable) {
            terminalizeAndCancel(runIds + providerWaits?.pendingIds(chatId).orEmpty() + remoteWaitingIds(chatId), isInterrupted = false, origin = origin)
        }
    }

    fun hasActiveRuns(chatId: Int): Boolean = _activeRuns.value.values.any { it.chatId == chatId } || deferredStarts.values.any { it.chatId == chatId }

    suspend fun <T> withChatGate(chatId: Int, block: suspend () -> T): T = withChatGate(listOf(chatId), block)

    suspend fun <T> withChatGate(chatIds: List<Int>, block: suspend () -> T): T {
        val locks = locksFor(chatIds)
        locks.forEach { it.lock() }
        return try {
            block()
        } finally {
            locks.asReversed().forEach { it.unlock() }
        }
    }

    private fun locksFor(chatIds: List<Int>): List<Mutex> = chatIds.distinct().sorted().map { chatLocks.computeIfAbsent(it) { Mutex() } }

    private fun requestCancellation(runIds: Set<String>, isInterrupted: Boolean) {
        runIds.forEach { intelligenceControls[it]?.retire() }
        if (runIds.isEmpty()) return
        scope.launch {
            terminalizeAndCancel(runIds, isInterrupted)
        }
    }

    suspend fun hasUnconfirmedGatewayAdmission(chatId: Int, profileUid: String): Boolean =
        gatewayChatSubmission?.hasUnconfirmedAdmission(chatId, profileUid) == true

    suspend fun gatewayOwnsConversation(chatId: Int): Boolean = gatewayChatSubmission?.ownsConversation(chatId) == true

    suspend fun gatewayConversationWriteBlocker(chatId: Int): String? = gatewayChatSubmission?.conversationWriteBlocker(chatId)

    suspend fun pendingGatewayClientHandoff(chatId: Int, profileUid: String, endpoint: String, model: String) = gatewayChatSubmission?.pendingClientHandoff(chatId, profileUid, endpoint, model)

    suspend fun gatewayOwnsRequest(runId: String): Boolean = try {
        gatewayChatSubmission?.ownsRequest(runId) == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        AppLogRecorder.record("Agent", "GATEWAY_OWNERSHIP_READ_UNAVAILABLE · run=$runId · reason=${failure.javaClass.simpleName}", "W")
        true
    }

    private suspend fun remoteWaitingRuns(): List<AgentRun> = try {
        chatRepository.waitingRemoteAgentRuns()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // A broken durable-wait journal must not prevent Stop from cancelling live jobs.
        AppLogRecorder.record("Agent", "REMOTE_WAIT_JOURNAL_READ_FAILED · reason=${failure.javaClass.simpleName}", "W")
        emptyList()
    }

    private suspend fun remoteWaitingIds(chatId: Int? = null, profileUid: String? = null): Set<String> = remoteWaitingRuns()
        .filter { (chatId == null || it.chatId == chatId) && (profileUid == null || it.profileUid == profileUid) }
        .mapTo(linkedSetOf()) { it.runId }

    private suspend fun terminalizeAndCancel(runIds: Set<String>, isInterrupted: Boolean, origin: dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin = dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.USER_WHOLE_RUN) {
        runIds.forEach { intelligenceControls[it]?.retire() }
        if (runIds.isEmpty()) return
        val gatewayOwned = runIds.filter { !jobs.containsKey(it) && !providerTransfers.containsKey(it) && !deferredStarts.containsKey(it) && gatewayOwnsRequest(it) }.toSet()
        if (gatewayOwned.isNotEmpty()) {
            if (requestsRemoteGatewayCancellation(origin, isInterrupted)) {
                try {
                    gatewayChatSubmission?.cancel(gatewayOwned)?.forEach { _notices.tryEmit(it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AppLogRecorder.record("Gateway", "CANCELLATION_CONFIRMATION_UNAVAILABLE · reason=${failure.javaClass.simpleName}", "W")
                }
            }
            // Detached host work keeps its authoritative state until a server receipt.
            terminalizeAndCancel(runIds - gatewayOwned, isInterrupted, origin)
            return
        }
        val waitingRemote = remoteWaitingRuns().filter { it.runId in runIds }.associateBy { it.runId }
        val researchRoots = runIds.mapNotNull { researchLifecycles[it] }.distinctBy { it.rootWorkId }
        val cancelCombined = !isInterrupted &&
            origin in setOf(
                dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.USER_WHOLE_RUN,
                dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.CHAT_DELETED,
                dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.PERMISSION_REVOKED
            )
        cancelCombinedRootsAndRuns(
            roots = if (cancelCombined) runIds.mapNotNull { combinedRoots[it] ?: deferredStarts[it]?.chatToolConfig?.combined?.rootBudgetId ?: CombinedAcceptedTurn.context(waitingRemote[it]?.synthesisSnapshot)?.rootBudgetId } + providerWaits?.combinedRoots(runIds).orEmpty() else emptyList(),
            cancelRoot = chatRepository::cancelCombinedTurn,
            onRootFailure = { root, failure -> AppLogRecorder.record("Combined", "CANCELLATION_JOURNAL_FAILED · root=$root · reason=${failure.javaClass.simpleName}", "W") }
        ) {
            if (isInterrupted) interruptingRunIds += runIds
            val completedAt = currentEpochSeconds()
            runIds.forEach { runId ->
                deferredStarts.remove(runId)
                // Remove first so the completion hook cannot release and enqueue
                // a claim that Stop is terminalizing. Do not join a preparation
                // coroutine that may be waiting for the caller's chat gate.
                providerTransfers.remove(runId)?.cancel()
                AppLogRecorder.record("Agent", "RUN_CANCELLATION_REQUESTED · run=$runId · origin=${if (isInterrupted) dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.PROCESS_INTERRUPTION else origin} · interrupted=$isInterrupted · workerPresent=${jobs[runId] != null}")
                cancellationContexts[runId]?.mark(if (isInterrupted) dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.PROCESS_INTERRUPTION else origin)
                runCatching {
                    cancelAndJoinAgentRun(jobs[runId]) {
                        chatRepository.finishActiveAgentRun(
                            runId = runId,
                            status = if (isInterrupted) AgentRunStatus.INTERRUPTED else AgentRunStatus.CANCELED,
                            completedAt = completedAt,
                            terminalError = when {
                                isInterrupted -> AgentRunTerminalError.SERVICE_STOPPED
                                runId in waitingRemote -> "LOCAL_WAIT_CANCELLED_REMOTE_TERMINATION_UNCONFIRMED"
                                else -> null
                            }
                        )
                    }
                }
            }
            if (!isInterrupted) {
                waitingRemote.values.distinctBy { it.chatId }.forEach { run ->
                    _notices.tryEmit(AgentRunNotice(run.chatId, run.runId, "Stopped waiting locally. The remote provider has not confirmed cancellation; the saved job receipt is retained.", true))
                }
            }
            if (isInterrupted || cancelCombined) {
                researchRoots.forEach { lifecycle ->
                    runCatching {
                        ResearchBackgroundRuns.clear(lifecycle.rootWorkId, lifecycle.attempt.attemptId)
                        lifecycle.terminal(if (isInterrupted) dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.INTERRUPTED else dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.CANCELLED, origin.name)
                    }.onFailure { AppLogRecorder.record("Research", "TERMINAL_JOURNAL_PENDING · root=${lifecycle.rootWorkId} · reason=${it.javaClass.simpleName}", "W") }
                }
            }
            if (requestsRemoteGatewayCancellation(origin, isInterrupted)) {
                // Join the local worker before reading its final saved job binding.
                // This path is never entered by observer or platform interruption.
                try {
                    gatewayChatSubmission?.cancel(runIds)?.forEach { _notices.tryEmit(it) }
                    val remoteRuns = chatRepository.gatewayRunsForCancellation(runIds)
                    if (remoteRuns.isNotEmpty()) {
                        val profiles = settingRepository.fetchPlatformV2s().associateBy { it.uid }
                        remoteRuns.forEach { run ->
                            dev.chungjungsoo.gptmobile.data.privacy.requireUnprotectedConversationPrivacy(run.chatId, chatRepository::conversationPrivacyLocked)
                            val receipt = stopSavedGatewayRun(run, profiles[run.profileUid], gatewayAPI) {
                                requireNotNull(gatewayChatSubmission) { "The saved gateway authority verifier is unavailable." }
                                    .ordinaryCancellationConfig(run)
                            }
                            chatRepository.recordGatewayCancellation(run.runId, requireNotNull(run.gatewayJobId), receipt.retainedError)
                            _notices.tryEmit(AgentRunNotice(run.chatId, run.runId, receipt.message, persistent = true))
                        }
                    }
                } catch (failure: Exception) {
                    AppLogRecorder.record("Gateway", "CANCELLATION_CONFIRMATION_UNAVAILABLE · reason=${failure.javaClass.simpleName}", "W")
                }
            }
        }
    }

    private suspend fun failQueuedStarts(requests: List<AgentRunRequest>, error: RuntimeException) {
        withContext(NonCancellable) {
            val completedAt = currentEpochSeconds()
            val message = "APP_EXECUTION_SERVICE_START: " + (
                error.message?.takeIf { it.isNotBlank() }
                    ?: "Android did not allow the foreground agent service to start."
                )
            requests.forEach { request ->
                runCatching {
                    chatRepository.commitAgentRun(
                        terminalAgentMessage(request.assistantMessage, message, completedAt),
                        request.runId,
                        AgentRunStatus.FAILED,
                        completedAt,
                        message
                    )
                }
            }
        }
    }

    /**
     * Attempts recovery of interrupted or uncompleted runs that have an associated gateway job.
     */
    suspend fun recoverInterruptedGatewayRuns() = recoveryLock.withLock {
        recoverSavedGatewayRuns()
    }

    private suspend fun recoverSavedGatewayRuns() {
        val profiles = settingRepository.fetchPlatformV2s().associateBy { it.uid }
        val githubConversations = settingRepository.getFeatureSettings().conversationGitHub.keys
        val nowSeconds = currentEpochSeconds()
        val nowMillis = System.currentTimeMillis()
        val networkEpoch = dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.networkEpoch.value
        if (networkEpoch != gatewayRecoveryNetworkEpoch) {
            gatewayRecoveryNetworkEpoch = networkEpoch
            gatewayRecoveryAttemptAtMs.clear()
        }
        val reconnectedConversations = mutableSetOf<Int>()
        for (run in chatRepository.getRecoverableGatewayRuns()) {
            if (gatewayOwnsRequest(run.runId)) {
                if (reconnectedConversations.add(run.chatId)) {
                    try {
                        gatewayChatSubmission?.refresh(run.chatId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        AppLogRecorder.record("Agent", "GATEWAY_CONVERSATION_RECONNECT_PENDING · chat=${run.chatId} · reason=${failure.javaClass.simpleName}", "W")
                    }
                }
                continue
            }
            // A live stream remains the owner of its answer. Recovery only adopts interrupted work.
            if (!GatewayOutcomeRecovery.canReadSavedResult(run) || jobs.containsKey(run.runId)) continue
            val jobId = run.gatewayJobId ?: continue
            val baseUrl = run.gatewayBaseUrl ?: continue
            val profile = profiles[run.profileUid] ?: continue
            if (!profile.enabled || !sameGatewayEndpoint(profile.apiUrl, baseUrl)) continue

            recoverSavedGatewayRun(run, profile, jobId, baseUrl, nowSeconds, nowMillis, githubConversations)
        }
    }

    private class GatewayRecoveryAttempt(val run: AgentRun, val jobId: String, val nowSeconds: Long) {
        val diagnosticEpoch = AppLogRecorder.diagnosticCaptureEpoch()
        var localStatus = run.status
        var outcome = "READ_UNAVAILABLE"
        var remoteStatus = "unobserved"
        var resultCommitted = false
        var observation: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobObservation? = null
    }

    private suspend fun parkUnavailableGatewayResult(attempt: GatewayRecoveryAttempt) {
        val run = attempt.run
        if (run.status == AgentRunStatus.BLOCKED || !gatewayRecoveryExpired(run, attempt.nowSeconds)) return
        val reason = "${GatewayOutcomeRecovery.PARKED_RESULT_PREFIX}. The saved job could not be reconciled. Its identifier and evidence remain saved; recovery will check that job again when connectivity returns."
        if (chatRepository.finishInterruptedAgentRun(run.runId, AgentRunStatus.BLOCKED, attempt.nowSeconds, reason)) {
            attempt.localStatus = AgentRunStatus.BLOCKED
            gatewayRecoveryFailures.remove(run.runId)
            _notices.tryEmit(AgentRunNotice(run.chatId, run.runId, reason, persistent = true))
        }
    }

    private suspend fun recoverSavedGatewayRun(
        run: AgentRun,
        profile: PlatformV2,
        jobId: String,
        baseUrl: String,
        nowSeconds: Long,
        nowMillis: Long,
        githubConversations: Set<Int>
    ) {
        val lastAttempt = gatewayRecoveryAttemptAtMs[run.runId]
        val interval = if (run.status == AgentRunStatus.BLOCKED) GATEWAY_PARKED_RECOVERY_MIN_INTERVAL_MS else GATEWAY_RECOVERY_MIN_INTERVAL_MS
        if (lastAttempt != null && nowMillis - lastAttempt < interval) return
        gatewayRecoveryAttemptAtMs[run.runId] = nowMillis
        AppLogRecorder.record("CombinedRetry", "RECOVERY_INSPECTION · initiator=AUTOMATIC_RECOVERY · runId=${run.runId} · profileUid=${run.profileUid} · jobId=$jobId · action=INSPECT_SAVED_JOB")
        val attempt = GatewayRecoveryAttempt(run, jobId, nowSeconds)
        try {
            inspectSavedGatewayResult(attempt, profile, baseUrl, githubConversations)
        } catch (cancellation: CancellationException) {
            if (!attempt.resultCommitted) attempt.outcome = "INSPECTION_CANCELLED"
            throw cancellation
        } catch (error: Exception) {
            if (attempt.resultCommitted) {
                // Publication is already atomic and durable. Notification failure cannot undo it.
                attempt.outcome = "ANSWER_PUBLISHED_NOTIFICATION_PENDING"
            } else {
                attempt.outcome = "READ_FAILED"
                val failures = gatewayRecoveryFailures.merge(run.runId, 1, Int::plus) ?: 1
                AppLogRecorder.record("Gateway", "Recovery failed · run=${run.runId} · job=$jobId · failures=$failures · reason=${error.javaClass.simpleName}", "W")
                parkUnavailableGatewayResult(attempt)
                _notices.tryEmit(AgentRunNotice(run.chatId, run.runId, "Gateway recovery is unavailable. The original job and its evidence remain saved; no new request was submitted."))
            }
        } finally {
            retainGatewayRecoveryOutcome(attempt)
        }
    }

    private suspend fun inspectSavedGatewayResult(
        attempt: GatewayRecoveryAttempt,
        profile: PlatformV2,
        baseUrl: String,
        githubConversations: Set<Int>
    ) {
        val run = attempt.run
        dev.chungjungsoo.gptmobile.data.privacy.requireUnprotectedConversationPrivacy(run.chatId, chatRepository::conversationPrivacyLocked)
        val token = dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
            .keysForNewRequest(profile.providerConnectionUid ?: profile.uid, profile.token).firstOrNull()
        val config = ProviderRequestConfig(baseUrl, token, profileUid = profile.uid)
        // Replay is capability-gated and bounded. Its only fallback reads this same saved job.
        val result = try {
            gatewayAPI.observeSavedJobResult(attempt.jobId, run.gatewayLastSequence, config) {
                dev.chungjungsoo.gptmobile.data.privacy.requireUnprotectedConversationPrivacy(run.chatId, chatRepository::conversationPrivacyLocked)
                val current = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == profile.uid }
                check(current != null && current.enabled && current.token == profile.token && current.model == profile.model && current.providerConnectionUid == profile.providerConnectionUid && sameGatewayEndpoint(current.apiUrl, baseUrl)) {
                    "The saved gateway connection changed while observing its retained job."
                }
            }
        } finally {
            attempt.observation = gatewayAPI.jobObservation(attempt.jobId, config)
        }
        if (result == null) {
            if (attempt.observation?.resultReadDeferred == true) {
                attempt.outcome = "WAITING_FOR_OBSERVATION_DEADLINE"
                return
            }
            gatewayRecoveryFailures.merge(run.runId, 1, Int::plus)
            parkUnavailableGatewayResult(attempt)
            return
        }
        if (result.jobId != attempt.jobId) {
            attempt.outcome = "JOB_IDENTITY_MISMATCH"
            parkUnavailableGatewayResult(attempt)
            return
        }
        attempt.remoteStatus = result.status.lowercase().takeIf { it in setOf("queued", "pending", "running", "resuming", "waiting_for_client_tool", "completed", "failed", "interrupted", "cancelled", "canceled") } ?: "unknown"
        val disposition = result.recoveryDisposition
        if (disposition == GatewayResultDisposition.WAITING) {
            attempt.outcome = if (attempt.remoteStatus == "waiting_for_client_tool") "WAITING_FOR_CLIENT_TOOL" else "WAITING_FOR_SAVED_RESULT"
            return
        }
        if (!result.matchesRequestedModel(run.modelSnapshot)) {
            attempt.outcome = "MODEL_IDENTITY_UNVERIFIED"
            parkUnavailableGatewayResult(attempt)
            return
        }
        if (disposition == GatewayResultDisposition.UNAVAILABLE) {
            attempt.outcome = "RESULT_CONTRACT_UNVERIFIED"
            parkUnavailableGatewayResult(attempt)
            return
        }
        // Current settings cannot erase the saved verification boundary.
        val requiresVerification = run.chatId in githubConversations ||
            run.synthesisSnapshot != null ||
            result.hasClientOwnedExecutionProof ||
            chatRepository.hasSavedGitHubTask(run)
        val status = recoveredGatewayRunStatus(disposition, requiresVerification)
        publishSavedGatewayResult(attempt, result, status, savedGatewayRecoveryError(run, result, status, requiresVerification))
    }

    private fun savedGatewayRecoveryError(
        run: AgentRun,
        result: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult,
        status: String,
        requiresVerification: Boolean
    ): String? {
        val disposition = result.recoveryDisposition
        val isolatedCompletion = disposition == GatewayResultDisposition.COMPLETE && result.hasClientOwnedExecutionProof
        val uncertainty = if (GatewayOutcomeRecovery.requiresReconciliation(run.terminalError.orEmpty()) && status != AgentRunStatus.COMPLETED) "${GatewayOutcomeRecovery.ERROR_CODE}: " else ""
        return when {
            status == AgentRunStatus.COMPLETED -> null
            disposition == GatewayResultDisposition.FAILED ->
                "${uncertainty}GATEWAY_SAVED_RESULT_FAILED: " +
                    (result.savedFailure()?.let { "${it.code}: ${it.message}" } ?: "GATEWAY_JOB_${result.status.uppercase()}")
            requiresVerification && isolatedCompletion -> "${GatewayOutcomeRecovery.ISOLATED_RESULT_PREFIX} The saved generation was isolated from server tools. Task acceptance and answer verification remain pending; resume from the retained client operation receipts."
            requiresVerification -> "${uncertainty}GATEWAY_RECOVERED_RESULT_UNVERIFIED: Saved gateway output was recovered. Task acceptance and answer verification remain pending; continue from the retained receipts."
            disposition == GatewayResultDisposition.PARTIAL -> "${uncertainty}GATEWAY_SAVED_RESULT_PARTIAL: The saved answer is incomplete. Resume only the unfinished work."
            else -> "${uncertainty}GATEWAY_SAVED_RESULT_FAILED: GATEWAY_JOB_${result.status.uppercase()}"
        }
    }

    private suspend fun publishSavedGatewayResult(
        attempt: GatewayRecoveryAttempt,
        result: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult,
        status: String,
        error: String?
    ) {
        val run = attempt.run
        val content = result.recoverableContent
        if (content == null) {
            val finished = chatRepository.finishInterruptedAgentRun(run.runId, AgentRunStatus.FAILED, attempt.nowSeconds, error)
            attempt.outcome = if (finished) "TERMINAL_FAILURE_RECONCILED" else "OWNERSHIP_FENCED"
            attempt.resultCommitted = finished
            if (finished) attempt.localStatus = AgentRunStatus.FAILED
            gatewayRecoveryAttemptAtMs.remove(run.runId)
            gatewayRecoveryFailures.remove(run.runId)
            return
        }
        val completedAt = result.completedAt ?: attempt.nowSeconds
        if (!chatRepository.restoreGatewayAnswer(run.runId, attempt.jobId, content, completedAt, status, error)) {
            attempt.outcome = "OWNERSHIP_FENCED"
            return
        }
        attempt.resultCommitted = true
        attempt.localStatus = status
        attempt.outcome = if (status == AgentRunStatus.COMPLETED) "ANSWER_PUBLISHED" else "PARTIAL_EVIDENCE_PUBLISHED"
        gatewayRecoveryAttemptAtMs.remove(run.runId)
        gatewayRecoveryFailures.remove(run.runId)
        notifyRecoveredGatewayResult(attempt, completedAt, error)
    }

    private suspend fun notifyRecoveredGatewayResult(attempt: GatewayRecoveryAttempt, completedAt: Long, error: String?) {
        val run = attempt.run
        if (attempt.localStatus == AgentRunStatus.COMPLETED) {
            completionStore.record(run.runId, run.chatId, run.assistantMessageId, completedAt)
        } else {
            _notices.tryEmit(AgentRunNotice(run.chatId, run.runId, requireNotNull(error), persistent = true))
        }
    }

    private fun retainGatewayRecoveryOutcome(attempt: GatewayRecoveryAttempt) {
        val run = attempt.run
        dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.recovery(run, attempt.jobId, attempt.remoteStatus)
            ?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
        AppLogRecorder.recordCaptured(attempt.diagnosticEpoch, "CombinedRetry", "RECOVERY_OUTCOME · initiator=AUTOMATIC_RECOVERY · runId=${run.runId} · profileUid=${run.profileUid} · jobId=${attempt.jobId} · outcome=${attempt.outcome} · remoteStatus=${attempt.remoteStatus} · localStatus=${attempt.localStatus} · ownershipFence=${run.ownershipFence} · newInferenceDispatched=false")
        attempt.observation?.let { observation ->
            AppLogRecorder.recordCapturedEvent(
                attempt.diagnosticEpoch,
                "Gateway",
                "SAVED_JOB_OBSERVATION",
                mapOf(
                    "job_hash" to dev.chungjungsoo.gptmobile.data.research.researchHash(attempt.jobId),
                    "progress_revision" to observation.progressRevision,
                    "generation_hash" to observation.generationHash,
                    "heartbeat_age_ms" to observation.heartbeatAgeMillis,
                    "progress_age_ms" to observation.progressAgeMillis,
                    "wait_reason" to observation.waitReason.name,
                    "stream_state" to observation.streamState.name,
                    "next_observation_delay_ms" to observation.nextObservationDelayMillis,
                    "next_observation_at_ms" to observation.nextObservationAtMillis,
                    "result_read_deferred" to observation.resultReadDeferred,
                    "terminal" to observation.terminal
                )
            )
        }
    }
    private fun updateGatewayProgress(runId: String, progress: GatewayProgress) {
        _activeRuns.update { runs ->
            val current = runs[runId] ?: return@update runs
            runs + (runId to current.withGatewayProgress(progress))
        }
    }

    private companion object {
        const val GATEWAY_RECOVERY_MAX_AGE_SECONDS = DEFAULT_GATEWAY_RECOVERY_MAX_AGE_SECONDS
        const val GATEWAY_RECOVERY_MIN_INTERVAL_MS = 60_000L
        const val GATEWAY_PARKED_RECOVERY_MIN_INTERVAL_MS = 5 * 60_000L
    }
    private suspend fun prepareResearchLifecycle(request: AgentRunRequest, ineligibleReason: String? = null): dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle? {
        val store = researchSessions ?: return null
        val selection = request.chatToolConfig?.research
        val combined = request.chatToolConfig?.combined
        if (selection?.researchToggle != true && combined?.requested?.acceptedResearch == null) return null
        val original = request.userMessages.lastOrNull() ?: return null
        val recovery = resolveTaskRecovery(request.userMessages)
        val root = request.stage?.acceptedTask?.rootWorkId ?: rootWorkId(request.userMessages, request.runId)
        val persistent = chatRepository.researchPersistenceAllowed(request.chatId)
        val features = settingRepository.getFeatureSettings()
        val profiles = settingRepository.fetchPlatformV2s()
        val policy = kotlinx.serialization.json.Json.encodeToString(ChatMcpToolConfig.serializer(), request.chatToolConfig ?: ChatMcpToolConfig())
        val featurePolicy = kotlinx.serialization.json.Json.encodeToString(dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings.serializer(), features)
        val existing = store.execution(root, persistent)
        val participants = existing?.accepted?.participantUids ?: combined?.requested?.participantUids ?: request.researchParticipantUids.ifEmpty { listOf(request.platform.uid) }
        val authority = dev.chungjungsoo.gptmobile.data.research.researchHash(profiles.joinToString { "${it.uid}:${it.compatibleType}:${it.apiUrl}:${it.model}:${it.secretRef}:${it.disableAllTools}:${it.disableRemoteTools}" })
        val research = selection?.applyTo(features.delegationFor(request.platform.uid))?.deepResearch ?: features.delegationFor(request.platform.uid).deepResearch
        val sourceGoal = combined?.requested?.acceptedResearch?.sourceGoal?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: research.customSourceTarget ?: dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings.targetForEffort(selection?.depth ?: research.effort)
        val intelligencePolicy = existing?.accepted?.researchIntelligencePolicyJson ?: if (existing == null) researchRuntimeFactory?.freeze(request.platform, features, profiles, request.chatId, request.chatToolConfig ?: ChatMcpToolConfig(), sourceGoal, authority)?.serializedJson() else null
        store.acceptTask(
            request.chatId, root, request.stage?.acceptedTask?.originatingUserMessageId ?: recovery?.sourceMessageId ?: original.id,
            recovery?.originalRequest ?: original.content, participants, combined?.requested?.preferredOwnerUid ?: request.platform.uid,
            dev.chungjungsoo.gptmobile.data.research.researchHash(featurePolicy + policy), authority, persistent,
            acceptedPolicyJson = kotlinx.serialization.json.JsonObject(mapOf("features" to kotlinx.serialization.json.Json.parseToJsonElement(featurePolicy), "chat" to kotlinx.serialization.json.Json.parseToJsonElement(policy))).toString(),
            sourceScope = combined?.requested?.acceptedResearch?.contentScope ?: selection?.scope?.name ?: research.contentScope.name,
            targetSources = sourceGoal,
            requestedModels = combined?.requested?.requestedModels ?: profiles.filter { it.uid in participants }.associate { it.uid to it.model },
            researchIntelligencePolicyJson = intelligencePolicy,
            acceptedTools = request.chatToolConfig
        )
        val accepted = store.execution(root, persistent) ?: error("RESEARCH_ACCEPTANCE_UNAVAILABLE")
        val authorityGuard = if (ineligibleReason == null) {
            dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.capture(settingRepository, request.platform, request.chatId)
        } else {
            dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("incompatible-role") {
                throw dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected(ineligibleReason)
            }
        }
        val savedFeatures = runCatching {
            val envelope = kotlinx.serialization.json.Json.parseToJsonElement(accepted.accepted.acceptedPolicyJson) as? kotlinx.serialization.json.JsonObject
            envelope?.get("features")?.let { LenientJson.decodeFromJsonElement(dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings.serializer(), it) }
        }.getOrNull()
        val frozenPolicyRevision = savedFeatures?.takeIf { accepted.attempt.generation == 0L }?.let { dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.policyRevision(it, request.platform.uid, request.chatId) }
        // Claim the row for this attempt before queueing, including recovered answers that
        // need no new physical dispatch. Startup cannot borrow a previous attempt's success.
        store.updateExecution(
            root,
            accepted.attempt,
            dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.ACCEPTED,
            persistent,
            reason = "RUN_ACCEPTED",
            runId = request.runId,
            profileUid = request.platform.uid
        )
        return dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle(store, root, accepted.attempt, persistent, request.runId, request.platform.uid) {
            authorityGuard.validate()
            check(frozenPolicyRevision == null || frozenPolicyRevision == dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.policyRevision(settingRepository.getFeatureSettings(), request.platform.uid, request.chatId)) { "RESEARCH_CONFIGURATION_CHANGED: accepted Research settings changed; review and resume the task before dispatch." }
        }
    }

    private suspend fun settleResearchOutcome(
        request: AgentRunRequest,
        lifecycle: dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle?,
        message: MessageV2,
        status: String,
        reason: String?,
        contributorsExhausted: Boolean = false
    ) {
        val store = researchSessions ?: return
        if (lifecycle == null || !contributorsExhausted && request.chatToolConfig?.combined?.role == CombinedRunRole.CONTRIBUTOR) return
        try {
            val execution = store.execution(lifecycle.rootWorkId, lifecycle.persistent) ?: return
            val accepted = execution.accepted
            val ownedIds = execution.attempt.dispatchedRunIds + execution.receipts.filter { it.attemptId == lifecycle.attempt.attemptId && it.generation == lifecycle.attempt.generation }.mapNotNull { it.runId }
            val turnRuns = chatRepository.observeAgentRuns(request.chatId).first().filter { it.userMessageId == accepted.originatingUserMessageId || it.runId in ownedIds }
            val active = turnRuns.any { it.runId != request.runId && it.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_REMOTE_JOB, "STOPPING") }
            val currentRuns = turnRuns.filter { it.runId in ownedIds }
            val allBlocked = currentRuns.isNotEmpty() &&
                currentRuns.all { run ->
                    run.status == AgentRunStatus.FAILED && run.terminalError?.let { ProfileFailureRecord.classify(it).category in setOf("INCOMPATIBLE_CONFIGURATION", "TOOL_CHOICE_MISMATCH") } == true
                }
            if (active) return
            val retained = store.exportTurn(request.chatId, setOf(lifecycle.rootWorkId))
            val readable = retained.flatMap { it.snapshot.sources }.readableWorkCount()
            val receipt = message.timeline.mapNotNull { it.researchDeliveryReceipt }.lastOrNull { it.matchesRevision(message.content) }
            val combined = message.timeline.mapNotNull { it.combinedQuality }.lastOrNull { it.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(message.content) }
            val checkpoint = receipt?.revisionId ?: combined?.answerDigest
            val policy = accepted.researchIntelligencePolicyJson?.let(dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy::decode)
                ?.takeUnless { it.provenance == dev.chungjungsoo.gptmobile.data.model.ResearchPolicyProvenance.LEGACY_UNKNOWN }
            val projections = retained.map { store.deliveryProjection(request.chatId, lifecycle.rootWorkId, it.snapshot) }
            val aggregate = projections.lastOrNull()?.let { dev.chungjungsoo.gptmobile.data.research.mergeResearchSnapshots(projections.dropLast(1), it) }
            val reportAccepted = receipt?.accepted == true || combined?.let { it.complete && !it.correctionRequired && it.deliveredScopeStatus in setOf("COMPLETED", "COMPLETED_WITH_LIMITS") } == true
            val completion = dev.chungjungsoo.gptmobile.data.research.assessResearchCompletion(
                aggregate,
                accepted.targetSources,
                policy?.reviewRequirement == dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement.REQUIRED_INDEPENDENT,
                reportAccepted,
                message.id > 0 && checkpoint != null && message.content.isNotBlank(),
                automaticSourceGoal = policy?.automaticEffortFor(accepted.taskText) != null
            )
            if (receipt != null && message.id > 0) store.acknowledgeReport(lifecycle.rootWorkId, request.runId, lifecycle.attempt, message.id, receipt.revisionId, drawn = false, persistent = lifecycle.persistent)
            val state = when {
                status == AgentRunStatus.CANCELED -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.CANCELLED
                status == AgentRunStatus.INTERRUPTED -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.INTERRUPTED
                !contributorsExhausted && readable > 0 && status == AgentRunStatus.COMPLETED && reportAccepted && (policy == null || completion.complete) -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.COMPLETED
                !contributorsExhausted && readable > 0 && checkpoint != null && message.content.isNotBlank() && (receipt?.evidenceAvailable == true || combined != null) -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.PARTIAL
                allBlocked -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.BLOCKED_CONFIGURATION
                readable > 0 -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.FAILED_DELIVERY
                else -> dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.FAILED_NO_EVIDENCE
            }
            val deliveryReason = receipt?.takeIf { it.partial }?.issueCodes?.firstOrNull {
                dev.chungjungsoo.gptmobile.data.research.delivery.ResearchStatusReport.recoveryMessage(it) != null
            }
            val terminalReason = when {
                allBlocked -> "ALL_SELECTED_PROFILES_INCOMPATIBLE"
                state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.PARTIAL && receipt?.retryEligible == true ->
                    deliveryReason ?: "RESEARCH_RETRY_WRITING_AVAILABLE"
                state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.FAILED_NO_EVIDENCE ||
                    state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.FAILED_DELIVERY ||
                    state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.PARTIAL -> deliveryReason ?: reason
                else -> reason
            }
            val settled = lifecycle.terminal(state, terminalReason, checkpoint, readable)
            val background = AgentRunForegroundService.isResearchInBackground(lifecycle)
            if (settled != null && checkpoint != null && !contributorsExhausted) {
                try {
                    store.retainPublishedReport(settled, lifecycle, message, receipt, aggregate, completion.complete, request.chatToolConfig?.research?.continuation?.reportId, unread = background)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AppLogRecorder.record("Research", "REPORT_LIBRARY_WRITE_FAILED · reason=${failure.javaClass.simpleName}", "W")
                }
            }
            AgentRunForegroundService.publishResearchCompletion(context, lifecycle, settled, message, checkpoint, chatRepository, settingRepository, background)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogRecorder.record("Research", "TERMINAL_JOURNAL_PENDING · root=${lifecycle.rootWorkId} · reason=${failure.javaClass.simpleName}", "W")
        }
    }

    private fun combinedEligibilityFailure(request: AgentRunRequest): String? =
        if (request.chatToolConfig?.combined?.role == CombinedRunRole.CONTRIBUTOR) {
            CombinedProviderEligibility.unavailableReason(request.platform, request.userMessages.lastOrNull()?.content.orEmpty())
        } else {
            null
        }

    private suspend fun recoveredCombinedAnswer(request: AgentRunRequest): String? =
        if (request.chatToolConfig?.combined?.requested?.singlePass == true) {
            chatRepository.observeAgentRuns(request.chatId).first().firstOrNull { it.runId == request.runId }
                ?.let { CombinedAcceptedTurn.decode(it.synthesisSnapshot)?.recoveredProviderAnswer }
        } else {
            null
        }

    private suspend fun execute(request: AgentRunRequest) = coroutineScope {
        RunExecution(request, this).run()
    }

    /** Keep each run's mutable publication state isolated while bounding its suspend phases. */
    private inner class RunExecution(
        private val request: AgentRunRequest,
        private val executionScope: CoroutineScope
    ) {
        private val eligibilityFailure = combinedEligibilityFailure(request)
        private val startedAt = currentEpochSeconds()
        private val executionStartNanos = System.nanoTime()
        private var intelligenceLatencyAdmission: IntelligenceLatencyHistory.Admission? = null

        private fun latencyCohort(): String? {
            val config = request.chatToolConfig ?: return null
            if (config.intelligenceEffort == null || config.combined != null || config.github != null || config.research?.researchToggle == true || config.voiceResponsePolicy != null || request.stage != null || request.researchParticipantUids.size > 1 || request.providerWaitClaimId != null || request.providerGitHubCheckpoint != null || request.providerGitHubTransportCheckpoint != null || request.localMemoryResume != null) return null
            if (request.userMessages.any { it.attachments.isNotEmpty() } || request.assistantMessages.flatten().any { it.attachments.isNotEmpty() }) return null
            val characters = request.userMessages.sumOf { it.content.length.toLong() } + request.assistantMessages.sumOf { row -> row.sumOf { it.content.length.toLong() } }
            val profile = dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(request.platform)
            val policy = kotlinx.serialization.json.Json.encodeToString(ChatMcpToolConfig.serializer(), config)
            return dev.chungjungsoo.gptmobile.data.research.researchHash("$profile:$policy:${IntelligenceLatencyHistory.sizeBucket(characters)}")
        }

        init {
            AppLogRecorder.record("Agent", "RUN_EXECUTION_STARTED · runId=${request.runId} · chatId=${request.chatId} · phase=PREPARATION · providerDispatched=unknown")
        }

        private var assistantMessage = request.assistantMessage
        private val recoveryMarkers = request.assistantMessage.timeline.filter { it.recovery?.generationId == request.runId || it.combinedTurn != null || it.writerIdentity != null || it.generation?.responseSource != null }
        private var committedPrefix = request.assistantMessage.content.takeIf { request.runId.startsWith("combined-synthesis:") }.orEmpty()
        private var lastCheckpointAt = 0L
        private var firstAnswerCheckpoint = false
        private var committedForHandoff = false
        private var completedCombinedPublication = false
        private var gatewayPreflightKnownUnsent = false
        private var researchLifecycle: dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle? = null
        private var latestPublishedOutput: Pair<String, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage>? = null
        private suspend fun traceReducedOutput(message: MessageV2) {
            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.let { journal ->
                val published = latestPublishedOutput
                val lineage = if (published != null && message.content === published.first) published.second else dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()
                withContext(Dispatchers.Default) { journal.traceOutput(request.runId, dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceBoundary.REDUCER, message.content, fence = message.ownershipFence, invocationId = lineage.invocationId, outputOrigin = lineage.origin) }
            }
        }

        private fun newCheckpoints() = ConflatedCheckpointWriter<MessageV2>(executionScope, minimumIntervalMillis = 500, writeGate = checkpointWriteGate) { snapshot ->
            traceReducedOutput(snapshot)
            chatRepository.updateAgentMessage(snapshot)
        }

        private suspend fun finishUnavailablePolicy(error: Throwable, status: String = AgentRunStatus.FAILED): Boolean {
            val policyError = generateSequence(error) { it.cause }.filterIsInstance<dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotException>().firstOrNull() ?: return false
            // The usual message commit hydrates the missing policy and would fail again. The
            // raw terminal update checks current run ownership without replacing any saved text.
            val finished = chatRepository.finishActiveAgentRun(request.runId, status, currentEpochSeconds(), policyError.message)
            if (finished) {
                committedForHandoff = false
                settleResearchOutcome(request, researchLifecycle, assistantMessage.copy(timeline = emptyList()), status, policyError.message, contributorsExhausted = true)
                _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, requireNotNull(policyError.message), true))
            }
            return true
        }

        private var checkpoints = newCheckpoints()
        private var providerWaitScheduling: ProviderWaitSchedulingResult? = null
        private fun retainWaitDecision(decision: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision?, result: ProviderWaitSchedulingResult) {
            providerWaitScheduling = result
            val index = assistantMessage.timeline.indexOfLast { it.profileFailure != null }
            if (index >= 0) {
                assistantMessage = assistantMessage.copy(
                    timeline = assistantMessage.timeline.mapIndexed { itemIndex, item ->
                        if (itemIndex == index) item.copy(profileFailure = result.retain(requireNotNull(item.profileFailure))) else item
                    }
                )
            } else if (!result.waiting) {
                val failure = providerWaitFailureRecord("The provider step could not be scheduled.", decision).copy(retryAllowed = false)
                assistantMessage = assistantMessage.copy(
                    timeline = assistantMessage.timeline + dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                        dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                        profileFailure = result.retain(failure)
                    )
                )
            }
            observeProviderWaitDecision(request, decision, result)
        }

        private suspend fun retainRecoveryFailure(failure: ProfileFailureRecord?) {
            try {
                providerWaits?.recordRecoveryFailure(request, failure?.category, failure?.recoveryDetails)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogRecorder.record("ProviderRetry", "RECOVERY_RECEIPT_PENDING · runId=${request.runId} · cause=${error.javaClass.simpleName}", "W")
            }
        }

        private fun observeClaimedProviderWait(status: String? = null) {
            val claim = request.providerWaitClaimId ?: return
            if (request.localMemoryResume != null) {
                AppLogRecorder.record("Memory", "MEMORY_RESUME · runId=${request.runId} · operation=${request.localMemoryResume.operation} · status=${status ?: "RUNNING"}")
                return
            }
            val checkpointDigest = request.providerGitHubCheckpoint?.digest ?: request.providerGitHubTransportCheckpoint?.digest
            val report = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
            runCatching {
                dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents.providerRecoveryObservation(
                    mapOf(
                        "run_id" to request.runId,
                        "profile_id" to request.platform.uid,
                        "model" to request.platform.model,
                        "stage" to "provider_wait",
                        "provider_wait_state" to "RESUMED",
                        "provider_wait_persisted" to true,
                        "provider_wait_checkpoint_hash" to report.identifierHash("provider-wait-checkpoint", checkpointDigest),
                        "provider_wait_claim_hash" to report.identifierHash("provider-wait-claim", claim),
                        "provider_wait_terminal_status" to status,
                        "recovery_observation" to when (status) {
                            null -> "RETRY_ATTEMPTED"
                            AgentRunStatus.COMPLETED -> "RECOVERED"
                            else -> "TERMINAL"
                        }
                    )
                )
            }
        }

        private suspend fun pauseForProvider(decision: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision, stage: dev.chungjungsoo.gptmobile.data.research.ResearchDeferredStage? = null): Boolean {
            if (!decision.mayWait) {
                retainWaitDecision(decision, ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.REJECTION_NOT_REPLAY_SAFE))
                return false
            }
            val savedStage = stage ?: researchLifecycle?.let { lifecycle ->
                dev.chungjungsoo.gptmobile.data.research.ResearchDeferredStage(lifecycle.rootWorkId, "PRIMARY", dev.chungjungsoo.gptmobile.data.research.researchHash(request.userMessages.lastOrNull()?.content.orEmpty()), decision)
            }
            return withContext(NonCancellable) {
                try {
                    checkpoints.drain()
                    chatRepository.updateAgentMessage(assistantMessage)
                } catch (failure: Exception) {
                    val refused = ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.MESSAGE_CHECKPOINT_FAILED, failure)
                    retainWaitDecision(decision, refused)
                    if (decision.gitHubTransportCheckpoint != null) providerWaits?.reconcileUnscheduledTransportWait(request, decision, refused)
                    throw failure
                }
                val result = try {
                    providerWaits?.deferRunningResult(request, decision, savedStage) ?: ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.WAIT_STORE_UNAVAILABLE)
                } catch (failure: Exception) {
                    // The store normally returns typed evidence. If its boundary
                    // itself fails, persistence is unknown until reconciliation.
                    ProviderWaitSchedulingResult.uncertain(failure)
                }
                retainWaitDecision(decision, result)
                if (decision.gitHubTransportCheckpoint != null) providerWaits?.reconcileUnscheduledTransportWait(request, decision, result)
                val waiting = result.valueOrThrow()
                AppLogRecorder.record(
                    "ProviderRetry",
                    "JOB_WAIT · runId=${request.runId} · provider=${decision.provider} · scope=${decision.scope} · retryAtMs=${decision.retryAt} · source=${decision.retrySource ?: "PROVIDER_POLICY"} · count=${decision.consecutiveRejections} · githubCheckpoint=${decision.gitHubCheckpoint != null} · persisted=$waiting"
                )
                if (waiting) {
                    val pauseReason = if (decision.gitHubTransportCheckpoint != null) "GITHUB_TOOL_TRANSPORT:${decision.category}:${decision.retryAt}" else "PROVIDER_LIMIT:${decision.retryAt}"
                    researchLifecycle?.terminal(dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.WAITING_PROVIDER_LIMIT, pauseReason)
                    val notice = if (result.schedulerState != "ENQUEUED") {
                        "Work saved. The retry scheduler needs recovery; the saved step will be reconciled before resuming."
                    } else if (decision.gatewayCapabilityCheckpoint != null) {
                        "Work saved. Waiting for fresh Gateway capabilities before any inference is sent."
                    } else if (decision.gitHubTransportCheckpoint != null) {
                        "Work saved. The GitHub read will resume automatically after its transport wait."
                    } else {
                        "Work saved. The provider step will resume automatically when it is eligible."
                    }
                    _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, notice, true))
                }
                waiting
            }
        }

        suspend fun run() {
            try {
                if (!executeRequest()) return
            } catch (error: CancellationException) {
                cancelRun()
                throw error
            } catch (error: Throwable) {
                failRun(error)
            } finally {
                intelligenceLatencyAdmission?.let(IntelligenceLatencyHistory.shared::abandon)
                withContext(NonCancellable) {
                    checkpoints.cancelAndJoin()
                    providerWaits?.reconcileTerminalCheckpointSafely(request.runId)
                }
            }
            handoffSuccessors()
        }

        private suspend fun executeRequest(): Boolean {
            val locked = checkNotNull(chatRepository.conversationPrivacyLocked(request.chatId)) {
                "CONVERSATION_POLICY_UNAVAILABLE: The saved conversation is no longer available."
            }
            val privacy = dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(request.chatId, locked, taskBinding = request.runId)
            return withContext(privacy) {
                privacy.requireKnownAuthority()
                executeUnderConversationPrivacy(locked)
            }
        }

        private suspend fun executeUnderConversationPrivacy(locked: Boolean): Boolean {
            // Resolve privacy before recording diagnostics or transient timing observations.
            val persistenceAllowed = try {
                chatRepository.researchPersistenceAllowed(request.chatId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            RunDiagnostics.journal?.setRunPrivacy(request.runId, isTemporary = locked || persistenceAllowed != true)
            currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
            request.providerWaitAuthority?.validate(settingRepository)
            researchLifecycle = prepareResearchLifecycle(request, eligibilityFailure)
            researchLifecycle?.let { researchLifecycles[request.runId] = it }
            if (eligibilityFailure != null) {
                val completedAt = currentEpochSeconds()
                committedForHandoff = withContext(NonCancellable) {
                    chatRepository.finishQueuedAgentRun(request.runId, AgentRunStatus.FAILED, completedAt, eligibilityFailure)
                }
                if (committedForHandoff) assistantMessage = terminalAgentMessage(assistantMessage, eligibilityFailure, completedAt).withCombinedOutcome(AgentRunStatus.FAILED)
                return true
            }
            val ownsExecution = withContext(NonCancellable) {
                if (request.providerWaitClaimId != null) providerWaits?.startClaimed(request) == true else chatRepository.markAgentRunRunning(request.runId, startedAt)
            }
            if (!ownsExecution) return false
            observeClaimedProviderWait()
            val gatewayHandoff = try {
                gatewayChatSubmission?.takeUnless { locked }?.submitIfSupported(request) { decision ->
                    val retained = assistantMessage.timeline.filterNot { it.gatewayRoute?.runId == request.runId }
                    assistantMessage = assistantMessage.copy(timeline = retained + dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, gatewayRoute = decision))
                    chatRepository.updateAgentMessage(assistantMessage)
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "ROUTE_DECISION · runId=${decision.runId} · policy=${decision.policy} · scope=${decision.scope} · owner=${decision.owner} · reason=${decision.reason} · capabilityVerified=${decision.capabilityVerified} · dispatched=${decision.dispatched}")
                }
            } catch (failure: dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException) {
                if (failure.phase == dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionPhase.PRECHECK &&
                    failure.dispatchState == dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionDispatchState.NOT_DISPATCHED
                ) {
                    gatewayPreflightKnownUnsent = try {
                        gatewayChatSubmission?.ownsRequest(request.runId) == false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (gatewayPreflightKnownUnsent) {
                        val prior = assistantMessage.timeline.lastOrNull { it.gatewayRoute?.runId == request.runId }?.gatewayRoute
                        prior?.copy(owner = "BLOCKED_PRECHECK", reason = failure.reason.name, dispatched = false)?.let { decision ->
                            assistantMessage = assistantMessage.copy(timeline = assistantMessage.timeline.filterNot { it.gatewayRoute?.runId == request.runId } + dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, gatewayRoute = decision))
                            chatRepository.updateAgentMessage(assistantMessage)
                            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "ROUTE_PRECHECK_REJECTED · runId=${request.runId} · reason=${failure.reason.name} · surface=${failure.surface.name} · dispatched=false")
                        }
                    }
                }
                throw failure
            }
            gatewayHandoff?.let { handoff ->
                val transferred = withContext(NonCancellable) {
                    chatRepository.commitAgentRun(
                        assistantMessage,
                        request.runId,
                        AgentRunStatus.WAITING_REMOTE_JOB,
                        currentEpochSeconds(),
                        if (handoff.accepted) null else "GATEWAY_ADMISSION_UNCONFIRMED"
                    )
                }
                if (transferred) {
                    _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, handoff.message, true))
                    try {
                        gatewayChatSubmission?.refresh(request.chatId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // The server owns execution; losing this observer retains the handoff.
                    }
                }
                return false
            }
            // Only locally owned execution belongs to the local timing population.
            // Gateway prechecks and remote handoffs must not allocate or invalidate a cohort.
            intelligenceLatencyAdmission = IntelligenceLatencyHistory.shared.beginLocalExecution(
                localExecutionOwned = ownsExecution && gatewayHandoff == null,
                allowed = {
                    !locked &&
                        persistenceAllowed == true &&
                        chatRepository.researchPersistenceAllowed(request.chatId) &&
                        chatRepository.conversationPrivacyLocked(request.chatId) == false
                },
                cohortKey = ::latencyCohort
            )
            authorizedLatencyAdmission()?.let { admission ->
                val forecast = IntelligenceLatencyHistory.shared.forecast(admission)
                if (forecast != null) {
                    _activeRuns.update { runs ->
                        runs[request.runId]?.let { active ->
                            val updated = active.copy(
                                intelligenceEstimate = forecast.initialEstimate,
                                intelligenceEstimateStartedNanos = executionStartNanos,
                                intelligenceForecast = forecast
                            )
                            runs + (request.runId to updated)
                        } ?: runs
                    }
                }
            }
            return finishResponse(collectResponse())
        }

        private val searchDelivery = SearchDelivery(request.runId)

        private suspend fun collectResponse(): ApiStateFlowOutcome {
            val recovered = recoveredCombinedAnswer(request)
            val response = if (recovered != null) {
                kotlinx.coroutines.flow.flowOf(dev.chungjungsoo.gptmobile.data.dto.ApiState.Success(recovered), dev.chungjungsoo.gptmobile.data.dto.ApiState.Done)
            } else {
                chatRepository.completeChat(
                    request.userMessages,
                    request.assistantMessages,
                    request.platform,
                    request.runId,
                    request.chatToolConfig,
                    request.stage
                )
            }
            val forecast = authorizedLatencyAdmission()?.let(IntelligenceLatencyHistory.shared::forecast)
            val writerHint = forecast?.let(::WriterLatencyHint) ?: kotlin.coroutines.EmptyCoroutineContext
            val researchRoot = researchLifecycle?.let { researchRuntimeFactory?.context(it.rootWorkId, it.persistent) }
            val selection = request.chatToolConfig?.research
            val writingRetry = request.assistantMessage.timeline.mapNotNull { it.recovery }.singleOrNull {
                it.generationId == request.runId && it.rootWorkId == researchRoot?.runtime?.rootWorkId
            }?.action == TaskRecoveryAction.RETRY_WRITING
            val writingWindow = if (researchRoot != null && selection?.researchToggle == true && writingRetry) {
                val lifecycle = requireNotNull(researchLifecycle)
                researchSessions?.execution(researchRoot.runtime.rootWorkId, lifecycle.persistent)
                    ?.takeIf { it.attempt.attemptId == lifecycle.attempt.attemptId && it.attempt.generation == lifecycle.attempt.generation }
                    ?.writingRetryAtMillis()?.let { researchRoot.runtime.writingWindow(it) }
            } else {
                null
            }
            val timed = if (recovered == null && researchRoot != null && selection?.researchToggle == true && (selection.effortPreset != null || writingWindow != null)) {
                researchRoot.runtime.limitToDeadline(
                    response,
                    terminal = { it == dev.chungjungsoo.gptmobile.data.dto.ApiState.Done || it is dev.chungjungsoo.gptmobile.data.dto.ApiState.Error },
                    expired = {
                        dev.chungjungsoo.gptmobile.data.dto.ApiState.Error(
                            "Research reached the time limit. Any saved sources and partial results are still available.",
                            errorCode = "RESEARCH_DEADLINE_REACHED"
                        )
                    }
                )
            } else {
                response
            }
            return timed.flowOn((researchLifecycle ?: kotlin.coroutines.EmptyCoroutineContext) + writerHint + searchDelivery + (researchRoot ?: kotlin.coroutines.EmptyCoroutineContext) + (writingWindow ?: kotlin.coroutines.EmptyCoroutineContext)).collectApiStateUpdates(
                restoredTimeline = assistantMessage.timeline,
                diagnosticRunId = request.runId,
                diagnosticProvider = request.platform.compatibleType.name,
                onOutputPublication = { content, lineage, first ->
                    if (content.isNotEmpty()) {
                        latestPublishedOutput = content to lineage
                    }
                    val elapsed = ((System.nanoTime() - executionStartNanos) / 1_000_000).coerceAtLeast(0)
                    if (first.isNotEmpty()) {
                        withContext(Dispatchers.Default) {
                            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.let { journal ->
                                if (content.isNotEmpty()) journal.traceOutput(request.runId, dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceBoundary.REDUCER, content, fence = assistantMessage.ownershipFence, invocationId = lineage.invocationId, outputOrigin = lineage.origin)
                                first.forEach { publication ->
                                    journal.record(request.runId, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.valueOf(publication.kind.name), invocationId = publication.lineage.invocationId, fence = assistantMessage.ownershipFence, elapsedMillis = elapsed, outputOrigin = publication.lineage.origin)
                                }
                            }
                        }
                    }
                    first.forEach { publication ->
                        AppLogRecorder.record("Agent", "RUN_${publication.kind.name} · runId=${request.runId} · elapsedMs=$elapsed · visibleCharacters=${publication.characters} · outputOrigin=${publication.lineage.origin} · invocationId=${publication.lineage.invocationId ?: "not_recorded"} · timingKind=${publication.kind.name} · observedBoundary=REDUCER_PUBLICATION · measuredDraw=false")
                    }
                },
                onUpdate = { content, thoughts, timeline ->
                    val retained = if (content.isEmpty() && committedPrefix.isNotEmpty()) committedPrefix else content
                    require(retained.startsWith(committedPrefix)) { "A resumed Combined stream attempted to replace its committed prefix." }
                    assistantMessage = assistantMessage.copy(
                        content = retained,
                        thoughts = thoughts,
                        timeline = recoveryMarkers + timeline
                    )
                    _streamMessages.update { current ->
                        val owner = current[assistantMessage.id]
                        if (owner != null && owner.ownershipFence > assistantMessage.ownershipFence) current else current + (assistantMessage.id to assistantMessage)
                    }
                    val now = SystemClock.elapsedRealtime()
                    val firstAnswer = !firstAnswerCheckpoint && dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.hasAnswer(retained)
                    if (firstAnswer || now - lastCheckpointAt >= 500L) {
                        dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(request.runId, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REDUCER_CHECKPOINT, fence = assistantMessage.ownershipFence, visibleBytes = content.toByteArray(Charsets.UTF_8).size.toLong(), reasoningBytes = thoughts.toByteArray(Charsets.UTF_8).size.toLong())
                        checkpoints.offer(assistantMessage)
                        firstAnswerCheckpoint = firstAnswerCheckpoint || firstAnswer
                        lastCheckpointAt = now
                    }
                },
                onNotice = { notice, persistent ->
                    CombinedDeliveryPhase.entries.firstOrNull { it.label == notice }?.let { stage ->
                        _activeRuns.update { runs -> runs[request.runId]?.let { runs + (request.runId to it.copy(combinedStage = stage)) } ?: runs }
                    }
                    _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, notice, persistent))
                },
                onResearchReplacement = { digest, text ->
                    checkpoints.offer(assistantMessage)
                    checkpoints.drain()
                    val replaced = withContext(NonCancellable) { chatRepository.replaceResearchDraft(request.runId, assistantMessage.ownershipFence, digest, text) }
                    checkpoints = newCheckpoints()
                    if (replaced != null) {
                        assistantMessage = replaced
                        _streamMessages.update { it + (replaced.id to replaced) }
                    }
                    replaced != null
                },
                onCombinedReplacement = { candidate ->
                    checkpoints.offer(assistantMessage)
                    checkpoints.drain()
                    val replaced = withContext(NonCancellable) {
                        chatRepository.replaceCombinedAnswer(request.runId, assistantMessage.ownershipFence, candidate)
                    }
                    checkpoints = newCheckpoints()
                    if (replaced != null) {
                        assistantMessage = replaced
                        committedPrefix = replaced.content
                        _streamMessages.update { it + (replaced.id to replaced) }
                    }
                    replaced != null
                },
                onCombinedAnswer = { content, thoughts, timeline ->
                    require(content.startsWith(committedPrefix)) { "A final Combined bundle attempted to replace its committed prefix." }
                    // Drain drafts before the final transaction so an older conflated
                    // checkpoint cannot subsequently overwrite the attribution bundle.
                    checkpoints.drain()
                    val bundled = assistantMessage.copy(content = content, thoughts = thoughts, timeline = recoveryMarkers + timeline)
                    val report = timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality
                    val checkedFinal = report?.let { it.finalAssessment && it.complete && it.protocolComplete && !it.correctionRequired && it.semanticCoverageVerified } == true
                    // The writer is already terminal and all checks have finished. Commit
                    // the checked body and COMPLETED status together before making it visible.
                    val publicationTime = currentEpochSeconds()
                    val publication = if (checkedFinal) terminalAgentMessage(bundled, null, publicationTime).withCombinedOutcome(AgentRunStatus.COMPLETED) else bundled
                    val contributors = publication.combinedSources.mapTo(hashSetOf()) { it.platformUid }
                    require(report?.passages.orEmpty().all { contributors.containsAll(it.profileUids) && it.links.all { link -> contributors.containsAll(link.profileUids) } }) { "COMBINED_FINAL_CONTRIBUTOR_REFERENCE_MISSING" }
                    val committed = withContext(NonCancellable) {
                        if (checkedFinal) {
                            chatRepository.commitAgentRun(publication, request.runId, AgentRunStatus.COMPLETED, publicationTime, null)
                        } else {
                            chatRepository.checkpointCombinedAnswer(bundled)
                        }
                    }
                    if (committed && checkedFinal) completedCombinedPublication = true
                    checkpoints = newCheckpoints()
                    if (committed) {
                        assistantMessage = publication
                        firstAnswerCheckpoint = true
                        lastCheckpointAt = SystemClock.elapsedRealtime()
                    }
                    committed
                },
                onPhaseChanged = { phase ->
                    _activeRuns.update { runs ->
                        val current = runs[request.runId]
                        if (current != null) {
                            runs + (request.runId to current.copy(phase = phase))
                        } else {
                            runs
                        }
                    }
                },
                onNativeProgress = { progress ->
                    _activeRuns.update { runs ->
                        val current = runs[request.runId]
                        if (current == null) runs else runs + (request.runId to current.copy(nativeProgress = progress))
                    }
                },
                onGatewayProgress = { progress ->
                    updateGatewayProgress(request.runId, progress)
                },
                publishIntervalMillis = publishIntervalMillis
            )
        }

        private suspend fun authorizedLatencyAdmission(): IntelligenceLatencyHistory.Admission? {
            val admission = intelligenceLatencyAdmission ?: return null
            val stillAllowed = IntelligenceLatencyHistory.shared.revalidateOwnedPrivacy(admission) {
                chatRepository.researchPersistenceAllowed(request.chatId) &&
                    chatRepository.conversationPrivacyLocked(request.chatId) == false
            }
            if (stillAllowed) return admission
            intelligenceLatencyAdmission = null
            _activeRuns.update { runs ->
                runs[request.runId]?.let { active ->
                    val updated = active.copy(
                        intelligenceEstimate = null,
                        intelligenceEstimateStartedNanos = null,
                        intelligenceForecast = null
                    )
                    runs + (request.runId to updated)
                } ?: runs
            }
            return null
        }

        private suspend fun recordLatencyOutcome(status: String, usefulCompletion: Boolean = false) {
            val admission = authorizedLatencyAdmission() ?: return
            IntelligenceLatencyHistory.shared.recordCommittedOutcome(
                admission,
                status,
                usefulCompletion,
                ((System.nanoTime() - executionStartNanos) / 1_000_000L).coerceAtLeast(0L)
            )
        }

        private suspend fun finishResponse(outcome: ApiStateFlowOutcome): Boolean {
            val failedOutcome = outcome as? ApiStateFlowOutcome.Failed
            val limit = failedOutcome?.providerLimit
            if (limit != null && pauseForProvider(limit)) return false
            val profileFailure = assistantMessage.timeline.lastOrNull { it.profileFailure != null }?.profileFailure
            if (limit == null && failedOutcome != null && providerWaitDecisionRequired(failedOutcome.errorCode, profileFailure)) {
                val reason = if (ProviderWaitSchedulingResult.claimExtractionCheckpoint(profileFailure?.recoveryDetails)) {
                    ProviderWaitSchedulingResult.NoWaitReason.CLAIM_EXTRACTION_CHECKPOINT_REQUIRED
                } else {
                    ProviderWaitSchedulingResult.retainedNoWaitReason(profileFailure?.recoveryDetails)
                        ?: ProviderWaitSchedulingResult.NoWaitReason.DECISION_UNAVAILABLE
                }
                retainWaitDecision(null, ProviderWaitSchedulingResult.refused(reason))
            }
            checkpoints.drain()
            request.providerWaitAuthority?.validate(settingRepository)
            AppLogRecorder.record("Streaming", "CHECKPOINT_WRITER · queueAgeMs=${checkpoints.lastQueueAgeMillis} · writeMs=${checkpoints.lastWriteMillis}")
            val objective = searchDelivery.outcome(request.userMessages.lastOrNull()?.content.orEmpty(), assistantMessage.content)
            val terminal = outcome.toTerminalUpdate().let { update ->
                if (update.status == AgentRunStatus.COMPLETED &&
                    request.chatToolConfig?.combined == null &&
                    request.chatToolConfig?.github == null &&
                    request.chatToolConfig?.voiceResponsePolicy?.translationOnly != true &&
                    objective in setOf(SearchDelivery.Outcome.EVIDENCE_UNAVAILABLE, SearchDelivery.Outcome.ANSWER_MISMATCH)
                ) {
                    if (objective == SearchDelivery.Outcome.ANSWER_MISMATCH) {
                        AgentRunTerminalUpdate(AgentRunStatus.PARTIAL, "SEARCH_ANSWER_MISMATCH: The reported value differs from the retrieved reading.")
                    } else {
                        AgentRunTerminalUpdate(AgentRunStatus.EVIDENCE_MISSING, "SEARCH_EVIDENCE_UNAVAILABLE: The response was delivered but the requested evidence is missing.")
                    }
                } else if (limit?.mayWait == true) {
                    val guidance = ProviderWaitReview.guidance(limit.category, providerWaitScheduling?.noWaitReason?.name)
                    AgentRunTerminalUpdate(AgentRunStatus.BLOCKED, "PROVIDER_WAIT_REVIEW_REQUIRED: $guidance")
                } else if (update.status == AgentRunStatus.FAILED && assistantMessage.timeline.lastOrNull { it.profileFailure != null }?.profileFailure?.isUnsentSetup == true) {
                    update.copy(status = AgentRunStatus.BLOCKED)
                } else {
                    update
                }
            }
            retainRecoveryFailure(assistantMessage.timeline.lastOrNull { it.profileFailure != null }?.profileFailure)
            if (terminal.status == AgentRunStatus.FAILED && assistantMessage.content.isBlank()) {
                val fallback = chatRepository.publishCombinedRetainedFallback(request.runId, terminal.error.orEmpty())
                if (fallback != null) {
                    assistantMessage = fallback
                    _streamMessages.update { it + (fallback.id to fallback) }
                    committedForHandoff = true
                    return false
                }
            }
            val completedAt = currentEpochSeconds()
            val waitingRemote = terminal.status == AgentRunStatus.WAITING_REMOTE_JOB
            val terminalMessage = terminalAgentMessage(assistantMessage, terminal.error.takeUnless { waitingRemote }, completedAt).withCombinedOutcome(terminal.status)
            val committed = withContext(NonCancellable + searchDelivery) {
                traceReducedOutput(terminalMessage)
                if (completedCombinedPublication && terminal.status == AgentRunStatus.COMPLETED) {
                    true
                } else {
                    chatRepository.commitAgentRun(terminalMessage, request.runId, terminal.status, completedAt, terminal.error)
                }
            }
            if (committed && terminal.status != AgentRunStatus.COMPLETED) recordLatencyOutcome(terminal.status)
            if (committed && waitingRemote) {
                _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, "The remote job is still waiting. Its job ID and any answer are saved; check its status or continue without this profile.", true))
                return false
            }
            committedForHandoff = committed
            if (committed) {
                observeClaimedProviderWait(terminal.status)
                settleResearchOutcome(request, researchLifecycle, terminalMessage, terminal.status, terminal.error)
            }
            if (committed && terminal.status == AgentRunStatus.COMPLETED && terminalMessage.id > 0) {
                completionStore.record(request.runId, request.chatId, terminalMessage.id, completedAt)
                recordLatencyOutcome(terminal.status, firstAnswerCheckpoint && terminalMessage.content.isNotBlank())
            } else if (committed && terminal.status == AgentRunStatus.COMPLETED) {
                recordLatencyOutcome(terminal.status)
            }
            return true
        }

        private suspend fun cancelRun() {
            withContext(NonCancellable) {
                checkpoints.cancelAndJoin()
                val completedAt = currentEpochSeconds()
                val platformInterrupted = interruptingRunIds.remove(request.runId)
                val excluded = excludedRunIds.remove(request.runId)
                val origin = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.DelegationCancellationContext]?.record?.origin
                val cancellationReason = when {
                    platformInterrupted -> AgentRunTerminalError.SERVICE_STOPPED
                    excluded -> "EXCLUDED_FROM_COMBINED_TURN"
                    origin == dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.USER_WHOLE_RUN -> "USER_CANCELLED"
                    origin == dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.CHAT_DELETED -> "CHAT_DELETED"
                    else -> origin?.name ?: "EXECUTION_INTERRUPTED"
                }
                val isInterrupted = !excluded && cancellationReason !in setOf("USER_CANCELLED", "CHAT_DELETED")
                runCatching {
                    traceReducedOutput(assistantMessage)
                    val retainedBody = if (isInterrupted && assistantMessage.content.isBlank()) interruptedConversationReport(assistantMessage.timeline) else assistantMessage.content
                    val cancelledMessage = assistantMessage.copy(content = retainedBody, createdAt = completedAt).resetActiveRevision().withCombinedOutcome(if (isInterrupted) AgentRunStatus.INTERRUPTED else AgentRunStatus.CANCELED)
                    val committed = chatRepository.commitAgentRun(
                        cancelledMessage,
                        request.runId,
                        if (isInterrupted) AgentRunStatus.INTERRUPTED else AgentRunStatus.CANCELED,
                        completedAt,
                        cancellationReason
                    )
                    if (committed) {
                        val status = if (isInterrupted) AgentRunStatus.INTERRUPTED else AgentRunStatus.CANCELED
                        recordLatencyOutcome(status)
                        settleResearchOutcome(request, researchLifecycle, cancelledMessage, status, cancellationReason)
                    }
                }.onFailure { failure -> finishUnavailablePolicy(failure, if (isInterrupted) AgentRunStatus.INTERRUPTED else AgentRunStatus.CANCELED) }
            }
        }

        private suspend fun failRun(error: Throwable) {
            withContext(NonCancellable) {
                var terminalFailure = error
                val memoryFailure = memoryDeferred(error)
                var memoryScheduling: ProviderWaitSchedulingResult? = null
                if (memoryFailure != null) {
                    try {
                        checkpoints.drain()
                        chatRepository.updateAgentMessage(assistantMessage)
                        val result = providerWaits?.deferMemory(request.copy(assistantMessage = assistantMessage), memoryFailure, currentCoroutineContext()[LocalMemoryWaitScope]) ?: ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.WAIT_STORE_UNAVAILABLE)
                        memoryScheduling = result
                        if (result.waiting) {
                            dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("run_memory_wait", force = true)
                            _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, if (result.schedulerState == "ENQUEUED") "Waiting for memory. Saved work will resume when capacity is available." else "Work is saved while memory recovers. The saved wait will be reconciled before resuming.", true))
                            return@withContext
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        memoryScheduling = ProviderWaitSchedulingResult.uncertain(failure)
                        // A failed pause must not erase the original local cause or
                        // turn an uncertain previous operation into a replay grant.
                    }
                }
                val deferredStage = (error as? dev.chungjungsoo.gptmobile.data.research.ResearchProviderDeferred)?.checkpoint
                val caughtLimit = deferredStage?.limit ?: (error as? Exception)?.let {
                    dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(it, assistantMessage.content.isNotBlank() || assistantMessage.thoughts.isNotBlank())?.providerLimit
                }
                if (caughtLimit != null && providerWaitScheduling == null) {
                    try {
                        if (pauseForProvider(caughtLimit, deferredStage)) return@withContext
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (pauseFailure: Exception) {
                        // A stale grant or failed durable pause must still terminalize the
                        // active owner with its retained partial instead of escaping cleanup.
                        terminalFailure = pauseFailure
                    }
                }
                checkpoints.cancelAndJoin()
                val completedAt = currentEpochSeconds()
                val message = terminalFailure.message ?: "Unknown provider error."
                val revokedWait = terminalFailure is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged
                val recoveryFailure = (terminalFailure as? ProviderRecoveryFailure) ?: ProviderRecoveryFailure("PROVIDER_WAIT_REVIEW_REQUIRED").takeIf { revokedWait }
                if (recoveryFailure != null) terminalFailure = providerWaits?.localRecoveryFailure(request, recoveryFailure) ?: recoveryFailure
                val originalFailure = coordinatorFailureRecord(assistantMessage, terminalFailure, gatewayPreflightKnownUnsent)
                    ?: assistantMessage.timeline.lastOrNull { it.profileFailure != null }?.profileFailure?.takeIf { providerWaitScheduling != null }
                if (providerWaitScheduling == null && providerWaitDecisionRequired(null, originalFailure)) {
                    retainWaitDecision(null, ProviderWaitSchedulingResult.refused(ProviderWaitSchedulingResult.NoWaitReason.DECISION_UNAVAILABLE))
                }
                val typedFailure = originalFailure?.let { failure ->
                    if (memoryFailure != null) {
                        val result = memoryScheduling
                        val nextAction = if (failure.category in setOf("TOOL_OUTCOME_UNKNOWN", GatewayOutcomeRecovery.ERROR_CODE)) {
                            "RECONCILE_TOOL_RECEIPTS"
                        } else if (result?.persisted == null) {
                            "RECONCILE_WAIT_OWNERSHIP"
                        } else {
                            "REVIEW_SAVED_RECOVERY"
                        }
                        failure.copy(
                            recoveryActions = listOf(nextAction),
                            recoveryDetails = kotlinx.serialization.json.JsonObject(
                                memoryFailure.details() + failure.recoveryDetails.orEmpty() + kotlinx.serialization.json.buildJsonObject {
                                    put("task_state", JsonPrimitive("BLOCKED"))
                                    put("recovery_state", JsonPrimitive("BLOCKED"))
                                    put("next_action", JsonPrimitive(nextAction))
                                    result?.persisted?.let { put("memory_wait_persisted", JsonPrimitive(it)) }
                                    put("memory_wait_scheduler_state", JsonPrimitive(result?.schedulerState ?: "NOT_SCHEDULED"))
                                    result?.noWaitReason?.let { put("memory_wait_no_wait_reason", JsonPrimitive(it.name)) }
                                }
                            )
                        )
                    } else {
                        providerWaitScheduling?.retain(failure) ?: failure
                    }
                }
                val status = when {
                    memoryFailure != null -> AgentRunStatus.BLOCKED
                    revokedWait -> AgentRunStatus.INTERRUPTED
                    terminalFailure is dev.chungjungsoo.gptmobile.data.github.GatewayRouteRequiredException -> AgentRunStatus.BLOCKED
                    providerWaitScheduling?.persisted == null && providerWaitScheduling != null -> AgentRunStatus.BLOCKED
                    typedFailure?.category in ProviderRecoveryFailure.CODES -> AgentRunStatus.BLOCKED
                    typedFailure?.isUnsentSetup == true -> AgentRunStatus.BLOCKED
                    else -> acceptanceFailureStatus(message)
                }
                if (finishUnavailablePolicy(terminalFailure, status)) return@withContext
                retainRecoveryFailure(typedFailure)
                if (assistantMessage.content.isBlank() && memoryFailure == null && !revokedWait && typedFailure?.category !in ProviderRecoveryFailure.CODES) {
                    val fallback = runCatching { chatRepository.publishCombinedRetainedFallback(request.runId, message) }.getOrNull()
                    if (fallback != null) {
                        assistantMessage = fallback
                        _streamMessages.update { it + (fallback.id to fallback) }
                        committedForHandoff = true
                        return@withContext
                    }
                }
                runCatching {
                    val terminalMessage = terminalAgentMessage(assistantMessage, message, completedAt, typedFailure).withCombinedOutcome(status)
                    traceReducedOutput(terminalMessage)
                    val committed = chatRepository.commitAgentRun(terminalMessage, request.runId, status, completedAt, message)
                    committedForHandoff = committed && !revokedWait
                    val admission = terminalFailure as? dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException
                    if (committed && typedFailure != null && typedFailure.invocationId == null) {
                        runCatching { recordSetupFailureReceipt(request, typedFailure, terminalFailure, assistantMessage.content.isNotBlank() || assistantMessage.thoughts.isNotBlank()) }
                    }
                    val preparation = terminalFailure as? dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationException
                    val operationId = admission?.operationId ?: preparation?.state?.operationId?.let { dev.chungjungsoo.gptmobile.data.research.researchHash(it) }
                    if (committed && operationId != null && typedFailure?.category !in setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN")) {
                        AppLogRecorder.record("Agent", "ADMISSION_FAILURE_LINK · runId=${request.runId} · causalIncidentId=$operationId · operation_id=$operationId · dependentDispatch=${typedFailure?.dispatched} · preparationPost=${admission?.preparationPost ?: (preparation != null)}")
                    }
                    if (committed) {
                        recordLatencyOutcome(status)
                        observeClaimedProviderWait(status)
                        settleResearchOutcome(request, researchLifecycle, terminalMessage, status, message)
                    }
                    if (committed && revokedWait) _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, "Saved work needs review before it can resume. Its evidence and answer are retained.", true))
                }.onFailure { failure -> finishUnavailablePolicy(failure) }
            }
        }

        private suspend fun handoffSuccessors() {
            if (committedForHandoff && request.chatToolConfig?.combined?.role?.finalization == true) {
                try {
                    withChatGate(request.chatId) {
                        synthesisPlanner?.prepareFallback(request.chatId, request.runId)?.let { next -> startUnlocked(listOf(next)) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AppLogRecorder.record("Combined", "SUCCESSOR_NOT_STARTED · run=${request.runId} · reason=${failure.javaClass.simpleName}", "W")
                }
            }
            if (committedForHandoff && request.chatToolConfig?.combined?.role == CombinedRunRole.CONTRIBUTOR) {
                val combined = requireNotNull(request.chatToolConfig.combined)
                val userId = request.userMessages.lastOrNull()?.id ?: return
                try {
                    // Keep the final contributor registered and its foreground service alive through
                    // durable synthesis preparation. Publish the new writer before releasing this one.
                    withChatGate(request.chatId) {
                        synthesisPlanner?.prepare(request.chatId, userId, combined.rootBudgetId, "CONTRIBUTORS_TERMINAL")?.let { next ->
                            withContext(NonCancellable) {
                                if (chatRepository.isCombinedTurnCancelled(combined.rootBudgetId)) {
                                    chatRepository.finishActiveAgentRun(next.runId, AgentRunStatus.CANCELED, currentEpochSeconds(), null)
                                } else {
                                    startUnlocked(listOf(next))
                                }
                            }
                        }
                        settleResearchOutcome(request, researchLifecycle, assistantMessage, AgentRunStatus.FAILED, "FINAL_DELIVERY_NOT_STARTED", contributorsExhausted = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    chatRepository.markCombinedMergeUnavailable(request.chatId, userId, combined.rootBudgetId)
                    _notices.tryEmit(AgentRunNotice(request.chatId, request.runId, "The Combined handoff could not finish. Saved contributions remain available for explicit retry.", true))
                    AppLogRecorder.record("Combined", "HANDOFF_FAILED · root=${combined.rootBudgetId} · reason=${failure.javaClass.simpleName}", "W")
                }
            }
        }
    }

    private fun recordSetupFailureReceipt(
        request: AgentRunRequest,
        failure: ProfileFailureRecord,
        error: Throwable,
        partialOutput: Boolean
    ) {
        val journal = RunDiagnostics.journal ?: return
        val event = coordinatorSetupFailureEvent(failure, error, partialOutput) ?: return
        journal.record(request.runId, RunDiagnosticKind.FAILURE_RECEIPT, successful = false, providerFailure = ProviderFailureReceipt.from(request.platform, "primary", event))
    }
}

internal const val DEFAULT_GATEWAY_RECOVERY_MAX_AGE_SECONDS = 10 * 60L

/** A saved model response cannot certify GitHub acceptance or a combined synthesis. */
internal fun recoveredGatewayRunStatus(disposition: GatewayResultDisposition, requiresVerification: Boolean): String = when {
    disposition == GatewayResultDisposition.FAILED -> AgentRunStatus.FAILED
    requiresVerification -> AgentRunStatus.EVIDENCE_MISSING
    disposition == GatewayResultDisposition.COMPLETE -> AgentRunStatus.COMPLETED
    disposition == GatewayResultDisposition.PARTIAL -> AgentRunStatus.PARTIAL
    else -> AgentRunStatus.FAILED
}

internal fun gatewayRecoveryAgeSeconds(run: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun, nowSeconds: Long): Long =
    (nowSeconds - (run.startedAt ?: run.createdAt)).coerceAtLeast(0)

internal fun gatewayRecoveryExpired(
    run: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun,
    nowSeconds: Long,
    maxAgeSeconds: Long = DEFAULT_GATEWAY_RECOVERY_MAX_AGE_SECONDS
): Boolean = gatewayRecoveryAgeSeconds(run, nowSeconds) >= maxAgeSeconds

internal data class AgentRunTerminalUpdate(val status: String, val error: String?)

// Keep long agent transcripts bounded even when the hardware query fails.
private const val AGENT_PUBLISH_FLOOR_MILLIS = 33L

internal fun resolvePublishInterval(
    hardwareState: dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState?,
    isHighMemoryDevice: Boolean
): Long {
    if (hardwareState == null) return if (isHighMemoryDevice) AGENT_PUBLISH_FLOOR_MILLIS else LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS
    val policy = DeviceHardwareGovernor.computeThrottlingPolicy(hardwareState, isHighMemoryDevice)
    return policy.streamPublishIntervalMillis.coerceAtLeast(AGENT_PUBLISH_FLOOR_MILLIS)
}

/** Response delivery never upgrades missing task acceptance to success or a generic transport error. */
internal fun acceptanceFailureStatus(message: String): String = when (ProfileFailureRecord.classify(message).category) {
    "EVIDENCE_REQUIRED" -> AgentRunStatus.EVIDENCE_MISSING
    "TASK_INCOMPLETE" -> AgentRunStatus.PARTIAL
    "REVIEW_INPUT_REQUIRED" -> AgentRunStatus.BLOCKED
    else -> AgentRunStatus.FAILED
}

internal fun terminalAgentMessage(message: MessageV2, error: String?, completedAt: Long, failure: ProfileFailureRecord? = null): MessageV2 {
    if (error == null) return message.copy(createdAt = completedAt).resetActiveRevision()

    return message.copy(
        timeline = message.timeline + dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, runError = error, profileFailure = failure),
        createdAt = completedAt
    ).resetActiveRevision()
}

/** The initial saved-job precheck can qualify an unsent run only without older execution evidence. */
internal fun coordinatorFailureRecord(message: MessageV2, error: Throwable, gatewayPreflightKnownUnsent: Boolean): ProfileFailureRecord? {
    val priorFailures = message.timeline.mapNotNull { it.profileFailure ?: it.runError?.let { error -> ProfileFailureRecord.classify(error) } }
    priorFailures.lastOrNull { it.category in setOf(GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN") }?.let {
        return it.copy(retryAllowed = false, recoveryDetails = (error as? ProviderRecoveryFailure)?.event()?.failureDetails?.let(ProviderRecoveryFailure::retainedDetails) ?: it.recoveryDetails)
    }
    memoryDeferred(error)?.let { failure ->
        return ProfileFailureRecord(category = "LOCAL_MEMORY_WAIT", retryAllowed = false, phase = failure.operation, requestReplayAllowed = false, recoveryActions = listOf("WAIT_FOR_MEMORY"), recoveryDetails = failure.details())
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GatewayRouteRequiredException) {
        return ProfileFailureRecord(category = "INCOMPATIBLE_CONFIGURATION", retryAllowed = false, dispatched = false, remoteAcceptance = RemoteRequestAcceptance.NO, phase = "gateway_routing", requestReplayAllowed = false)
    }
    val partial = message.content.isNotBlank() || message.thoughts.isNotBlank()
    val bindingFailure = AgentFailureEvidence.exception(error, partial)
    val detail = (error as? Exception)?.let { dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(it, partial) }
    if (bindingFailure == null && detail == null) return null
    val pristine = message.content.isBlank() &&
        message.thoughts.isBlank() &&
        message.timeline.all {
            (it.gatewayRoute?.dispatched == false || it.profileFailure?.let { failure -> failure.dispatched == false && failure.remoteAcceptance == RemoteRequestAcceptance.NO } == true) &&
                it.content.isBlank() &&
                it.generation == null &&
                it.toolSequence == null &&
                it.recovery == null
        }
    val details = kotlinx.serialization.json.JsonObject(
        (bindingFailure?.failureDetails ?: detail?.failureDetails).orEmpty() + if (gatewayPreflightKnownUnsent && pristine && (error as? dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequestRejected)?.commandOutcomeUnknown != true) {
            mapOf("dispatched" to JsonPrimitive(false), "dispatch_state" to JsonPrimitive("PRECHECK_REJECTED"))
        } else {
            emptyMap()
        }
    )
    val failure = ProfileFailureRecord.fromProvider(bindingFailure?.message ?: detail?.message.orEmpty(), bindingFailure?.errorCode ?: detail?.code, details)
    val priorDispatch = priorFailures.lastOrNull { it.dispatched == true }
    return if (priorDispatch == null || error is ProviderRecoveryFailure) {
        failure
    } else {
        failure.copy(
            dispatched = true,
            dispatchState = "DISPATCHED",
            remoteAcceptance = priorDispatch.remoteAcceptance,
            requestReplayAllowed = if (priorDispatch.requestReplayAllowed == false) false else failure.requestReplayAllowed
        )
    }
}

internal fun ApiStateFlowOutcome.toTerminalUpdate(): AgentRunTerminalUpdate = when (this) {
    ApiStateFlowOutcome.Completed -> AgentRunTerminalUpdate(AgentRunStatus.COMPLETED, null)

    is ApiStateFlowOutcome.Failed -> AgentRunTerminalUpdate(
        when {
            errorCode == "QUEUE_JOB_PENDING" -> AgentRunStatus.WAITING_REMOTE_JOB
            errorCode == "WAITING_FOR_APPROVAL" || taskOutcome == "WAITING_FOR_APPROVAL" -> AgentRunStatus.WAITING_FOR_APPROVAL
            taskOutcome == "BLOCKED" || errorCode in setOf("GITHUB_REVIEW_BLOCKED", "REVIEW_INPUT_REQUIRED") -> AgentRunStatus.BLOCKED
            errorCode in setOf("GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_RETENTION_INCOMPLETE") -> AgentRunStatus.EVIDENCE_MISSING
            taskOutcome == "PARTIAL" -> AgentRunStatus.PARTIAL
            else -> AgentRunStatus.FAILED
        },
        message
    )

    ApiStateFlowOutcome.Incomplete -> AgentRunTerminalUpdate(
        AgentRunStatus.FAILED,
        "Provider stream ended without completion."
    )
}

internal suspend fun commitTerminalAgentRun(
    finishRun: suspend () -> Boolean,
    persistMessage: suspend () -> Unit
): Boolean = withContext(NonCancellable) {
    if (!finishRun()) return@withContext false
    persistMessage()
    true
}

internal suspend fun cancelAndJoinAgentRun(job: Job?, finishActiveRun: suspend () -> Unit) {
    job?.cancelAndJoin()
    finishActiveRun()
}

/** A broken budget journal must never prevent the user's Stop action from cancelling provider jobs. */
internal suspend fun cancelCombinedRootsAndRuns(
    roots: Collection<String>,
    cancelRoot: suspend (String) -> Unit,
    onRootFailure: (String, Exception) -> Unit,
    cancelRuns: suspend () -> Unit
) = withContext(NonCancellable) {
    try {
        roots.distinct().forEach { root ->
            try {
                cancelRoot(root)
            } catch (failure: Exception) {
                onRootFailure(root, failure)
            }
        }
    } finally {
        cancelRuns()
    }
}

internal fun Job.invokeOnCompletionCleanup(cleanup: () -> Unit) {
    invokeOnCompletion { cleanup() }
}

private fun currentEpochSeconds(): Long = System.currentTimeMillis() / 1000

/** Never forward a current profile's credentials to an endpoint saved by a different connection. */
internal fun sameGatewayEndpoint(current: String, saved: String): Boolean = runCatching {
    val a = java.net.URI(current.trim().trimEnd('/')).normalize()
    val b = java.net.URI(saved.trim().trimEnd('/')).normalize()
    a.scheme in setOf("http", "https") && a.host != null && a.userInfo == null && a == b
}.getOrDefault(false)
