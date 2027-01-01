package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchAllowanceFinalization
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits
import dev.chungjungsoo.gptmobile.data.network.RequestByteBudget
import dev.chungjungsoo.gptmobile.data.network.RequestByteBudgetScope
import dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class AgentRunLimits(
    val runTimeoutMillis: Long = Long.MAX_VALUE,
    val maxRounds: Int = Int.MAX_VALUE,
    val maxToolCalls: Int = 50,
    /** Observed contributing ceilings; provenance only, never a grant. */
    val toolCallCeilings: Map<String, Int> = emptyMap(),
    val maxConcurrentTools: Int = 6,
    val toolTimeoutMillis: Long = 45_000L,
    val maxToolOutputBytes: Int = 256 * 1024,
    val contextTokens: Int = Int.MAX_VALUE,
    val initialContextTokens: Int = 0,
    val finalResponseReserveTokens: Int = 2048,
    val finalResponseToolCallReserve: Int = 0,
    /** Maximum replay budget for prior tool exchanges sent on each provider round. */
    val maxReplayTokens: Int = 4_000,
    /** Per-result replay budget when the full evidence exceeds a provider round's allowance. */
    val maxReplayResultTokens: Int = 512,
    val maxObservedToolCalls: Int = 256,
    /** Physical metadata requests share this independent ceiling across catalogue recovery. */
    val maxMetadataRequests: Int = 256,
    val maxToolCallsPerRound: Int = 32,
    val maxRetainedEvidenceTokens: Int = 16_000,
    val allowToolStormFinalization: Boolean = true,
    val maxGeneratedCharacters: Int = 0,
    val detectRepetition: Boolean = false,
    val researchAcquisition: Boolean = false,
    val githubTask: Boolean = false,
    /** Trusted accepted objective; retained tool output never supplies investigation intent. */
    val githubTaskRequest: String? = null,
    /** GitHub retains its full authorized inventory but advertises fitting schemas per round. */
    val githubMode: Boolean = false,
    /** What the model sees of one GitHub result before it needs a saved page. */
    val githubFirstPageBytes: Int = 8 * 1024,
    /** Optional objective for reading a saved batch; this is not an end-to-end recovery target. */
    val checkpointRestoreObjective: CheckpointRestoreObjective? = null,
    val combined: CombinedExecutionContext? = null,
    /** Schemas actually charged in initialContextTokens, before later selection or recovery. */
    val initialGitHubSchemaTokens: Long? = null,
    /** Native attribution only; this never replaces accepted scope or execution authorization. */
    val taskObjective: TaskObjectiveLineage? = null,
    val taskObjectiveRequest: String? = null
) {
    companion object {
        const val DEFAULT_MAX_TOOL_CALLS: Int = 50

        fun defaultMaxConcurrentTools(): Int = 6

        fun defaultMaxToolOutputBytes(): Int = 256 * 1024
    }
}

/**
 * Replay compaction is expected on long tool runs. Report exponential high-water
 * marks and genuinely slow projections instead of writing the same maintenance
 * event on every round and competing with UI/diagnostic persistence locks.
 */
internal class ReplayCompactionLogGate(
    private val slowProjectionMicros: Long = 50_000L
) {
    private var lastLoggedRawTokens = 0
    private var lastLoggedExchangeBucket = 0

    @Synchronized
    fun shouldLog(rawTokens: Int, exchangeCount: Int, compactionMicros: Long): Boolean {
        val bucket = Integer.highestOneBit(exchangeCount.coerceAtLeast(1))
        val first = lastLoggedRawTokens == 0
        val doubled = lastLoggedRawTokens > 0 && rawTokens.toLong() >= lastLoggedRawTokens.toLong() * 2L
        val newExchangeBucket = bucket > lastLoggedExchangeBucket
        val slow = compactionMicros >= slowProjectionMicros
        val log = first || doubled || newExchangeBucket || slow
        if (log) {
            lastLoggedRawTokens = maxOf(lastLoggedRawTokens, rawTokens)
            lastLoggedExchangeBucket = maxOf(lastLoggedExchangeBucket, bucket)
        }
        return log
    }
}

class AgentRunner(
    val limits: AgentRunLimits = AgentRunLimits(),
    private val checkpoint: ToolBatchCheckpoint? = null,
    private val healthCatalog: ProgressiveToolCatalog? = null,
    private val retryUndispatchedBudgetFailures: Boolean = false,
    private val onToolResult: (suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit)? = null,
    private val resumeToolBudget: Boolean = false,
    private val initialToolCallCountOverride: Int? = null,
    private val onToolResultCommitted: (suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit)? = null,
    private val onToolResultsRestored: (suspend (List<AgentToolExchange>) -> Unit)? = null,
    private val remainingTaskMillis: (suspend () -> Long?)? = null,
    private val replayDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val diagnosticRunId: String? = null,
    private val prepareToolSelection: (suspend () -> Unit)? = null,
    private val verificationOnlyRequested: Boolean = false,
    private val taskAdmissionFailure: (suspend () -> ProviderEvent.Failed?)? = null,
    private val replayPriorityCallIds: () -> Set<String> = { emptySet() },
    private val recoveredArgumentRepairReceipts: List<JsonObject> = emptyList(),
    private val recoveredInvestigationExchanges: List<AgentToolExchange> = emptyList(),
    private val gitHubAdmissionContracts: List<AgentToolDefinition>? = null,
    private val gitHubAdmissionBinding: String? = null,
    private val recordGitHubCapabilities: (suspend (JsonObject) -> Unit)? = null,
    private val loopAllowanceOwner: String? = diagnosticRunId,
    private val savedPageRecoveryMemory: GitHubSavedPageRecoveryMemory? = null,
    private val retryClockMillis: () -> Long = System::currentTimeMillis
) {
    private val replayRenderCache = ToolExchangeCompactor.RenderCache()
    private val retryAllowance by lazy {
        dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance(checkpoint?.retryStorageFile, checkpoint?.taskBinding ?: java.util.UUID.randomUUID().toString(), retryClockMillis)
    }
    private val replayIndex = ToolReplayIndex()
    private val replayCompactionLogGate = ReplayCompactionLogGate()
    private val effectiveReplayTokens = if (limits.contextTokens == Int.MAX_VALUE) {
        limits.maxReplayTokens
    } else {
        val promptCapacity = RequestAdmission.maximumEstimatedPrompt(limits.contextTokens.toLong() - limits.finalResponseReserveTokens)
        minOf(limits.maxReplayTokens.toLong(), (promptCapacity - limits.initialContextTokens.coerceAtLeast(0)).coerceAtLeast(0)).toInt()
    }

    /** Serialization, hashing, and replay projection can scan megabytes of evidence. */
    private suspend fun prepareReplay(
        exchanges: List<AgentToolExchange>,
        maxReplayTokens: Int,
        maxResultTokens: Int,
        consumedCallIds: Set<String> = emptySet(),
        deliveredResultDigests: Map<String, String> = emptyMap(),
        requiredSavedPageDigests: Map<String, String?> = emptyMap(),
        retainedControl: ReplayControl? = null
    ): ReplayProjection = withContext(replayDispatcher) {
        val allocation = ToolReplayAllocation.estimate(exchanges, maxReplayTokens, maxResultTokens, limits.githubTask, requiredSavedPageDigests, retainedControl)
        dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("tool_replay", estimatedAllocationBytes = allocation) {
            ToolReplayPreparation.prepare(
                exchanges = exchanges,
                maxReplayTokens = maxReplayTokens,
                maxResultTokens = maxResultTokens,
                githubTask = limits.githubTask,
                taskRequest = limits.githubTaskRequest,
                consumedCallIds = consumedCallIds,
                deliveredResultDigests = deliveredResultDigests,
                requiredSavedPageDigests = requiredSavedPageDigests,
                priorityCallIds = if (limits.githubTask) replayPriorityCallIds() else emptySet(),
                cache = replayRenderCache,
                retainedControl = retainedControl,
                index = replayIndex
            )
        }
    }

    fun run(session: AgentProviderSession, tools: List<AgentTool>, dynamicTools: () -> List<AgentTool> = { emptyList() }, selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition> = { it }): Flow<AgentRunEvent> = flow {
        val metadataBudget = kotlinx.coroutines.currentCoroutineContext()[ToolMetadataBudgetScope]?.budget
            ?: kotlinx.coroutines.currentCoroutineContext()[ToolBudgetScope]?.metadataBudget
        val metadataNow = System.currentTimeMillis()
        listOfNotNull(
            remainingTaskMillis?.invoke(),
            kotlinx.coroutines.currentCoroutineContext()[LocalMemoryResumeContext]?.saved?.taskDeadlineMillis?.minus(metadataNow),
            kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityResumeContext]?.checkpoint?.taskDeadlineMillis?.minus(metadataNow)
        ).minOrNull()?.let { metadataBudget?.narrowDeadline(it) }
        val metadataScope = metadataBudget?.let(::ToolMetadataBudgetScope) ?: kotlin.coroutines.EmptyCoroutineContext
        kotlinx.coroutines.currentCoroutineContext()[LocalMemoryWaitScope]?.takeIf { it.runId == loopAllowanceOwner }?.let { owner ->
            owner.toolCheckpoint = checkpoint
            val remaining = minOf(limits.runTimeoutMillis, remainingTaskMillis?.invoke() ?: Long.MAX_VALUE)
            val now = System.currentTimeMillis()
            val deadline = now + remaining.coerceIn(0, Long.MAX_VALUE - now)
            owner.taskDeadlineMillis = minOf(owner.taskDeadlineMillis ?: Long.MAX_VALUE, deadline)
        }
        val deliverySession = if (limits.githubTask && limits.combined == null) session.withSingleRetainedFailureResponse() else session
        val inheritedObjective = kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]
        val objectiveScope = limits.taskObjective?.let { objective ->
            inheritedObjective?.forObjective(objective, limits.taskObjectiveRequest.orEmpty())
                ?: TaskObjectiveScope.accepted(objective, limits.taskObjectiveRequest.orEmpty())
        } ?: inheritedObjective
        val permittedDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition> = { definitions ->
            val permitted = definitions.filter { objectiveScope?.permits(it) != false }
            selectDefinitions(permitted).filter { objectiveScope?.permits(it) != false }
        }
        val issueReadWidth = if (limits.githubTask &&
            limits.combined == null &&
            dev.chungjungsoo.gptmobile.data.github.GitHubIssueRemediation.requested(limits.githubTaskRequest.orEmpty())
        ) {
            dev.chungjungsoo.gptmobile.data.github.GitHubIssueQueue.evaluateWidth(
                kotlinx.coroutines.currentCoroutineContext()[AcceptedIntelligenceEffortScope]?.effort,
                limits.contextTokens
            )
        } else {
            null
        }
        emitAll(runWithRepairScope(deliverySession, tools, dynamicTools, permittedDefinitions).flowOn(ToolArgumentRepairScope() + RequestByteBudgetScope() + AdaptiveBatchScope(limits.maxConcurrentTools, issueReadWidth) + metadataScope + (objectiveScope ?: kotlin.coroutines.EmptyCoroutineContext)))
    }

    private fun runWithRepairScope(session: AgentProviderSession, tools: List<AgentTool>, dynamicTools: () -> List<AgentTool>, selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>): Flow<AgentRunEvent> = flow {
        if (verificationOnlyRequested && session.handlesToolsInternally) {
            // An opaque backend can execute before exposing a ToolCall event.
            // Verification must use a session whose tool dispatch remains local.
            emit(
                AgentRunEvent.Provider(
                    verificationOnlyFailure(
                        "This session executes tools internally and cannot verify saved results without starting work. Saved evidence and unfinished operations remain retained.",
                        false
                    )
                )
            )
            return@flow
        }
        taskAdmissionFailure?.invoke()?.let { failure ->
            // Admission may publish retained evidence, but cannot restore queued calls or finish their checkpoint.
            session.retainedFailureResponse(failure).collect { emit(AgentRunEvent.Provider(it)) }
            return@flow
        }
        val localMemoryDeadline = listOfNotNull(
            kotlinx.coroutines.currentCoroutineContext()[LocalMemoryResumeContext]?.saved?.taskDeadlineMillis,
            kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityResumeContext]?.checkpoint?.taskDeadlineMillis
        ).minOrNull()
        val acceptedAtEntry = minOf(remainingTaskMillis?.invoke() ?: Long.MAX_VALUE, localMemoryDeadline?.minus(System.currentTimeMillis()) ?: Long.MAX_VALUE).takeUnless { it == Long.MAX_VALUE }
        if (minOf(limits.runTimeoutMillis, acceptedAtEntry ?: Long.MAX_VALUE) <= 0L) {
            // An expired accepted task may deliver retained evidence, but must not
            // restore queued calls or start the model loop. Delivery remains
            // cancellable and is not charged a fabricated five-second work budget.
            // Legacy callers can supply the accepted limit directly. When the task owns a
            // deadline clock, only that clock can expire the durable task.
            if (limits.githubTask && (remainingTaskMillis == null || acceptedAtEntry != null && acceptedAtEntry <= 0L)) {
                deliverExpiredTask(session, GitHubExecutionLimits.DeadlineCheck.BEFORE_TOOL_RESTORE)
            } else {
                emit(
                    AgentRunEvent.Provider(
                        ProviderEvent.Failed(
                            "The time limit for this run has ended. Completed work is saved. Check the run budget before continuing.",
                            errorCode = "RUN_DEADLINE_REACHED",
                            taskOutcome = "PARTIAL",
                            failureDetails = buildJsonObject {
                                put("failed_stage", "admission")
                                put("dispatched", false)
                                put("budget_exhausted", true)
                            }
                        )
                    )
                )
            }
            return@flow
        }
        if (tools.groupBy { it.definition.name }.any { it.value.size > 1 }) {
            emit(failed("AMBIGUOUS_TOOL_ALIAS", "Ambiguous tool aliases: resolve duplicate model-facing names before execution."))
            return@flow
        }
        val guardedSession = session.withGenerationSafety(GenerationSafety(limits.maxGeneratedCharacters, limits.detectRepetition))
        val toolByName = tools.associateBy { it.definition.name }
        var executableToolByName = toolByName
        var exposedDefinitions = tools.map { it.definition }
        val exchanges = mutableListOf<AgentToolExchange>()
        var rounds = session.restoredLoopRounds().also { require(it >= 0) { "Saved tool-round allowance is invalid." } }
        if (!verificationOnlyRequested && retryUndispatchedBudgetFailures) checkpoint?.prepareExplicitBudgetRetry()
        val recovery = checkpoint?.recoverySnapshot(limits.checkpointRestoreObjective)
        if (limits.githubTask && !resumeToolBudget && loopAllowanceOwner != null) {
            rounds = maxOf(rounds, checkpoint?.loopRounds(loopAllowanceOwner) ?: 0)
            if (rounds > 0) session.observeLoopRound(rounds)
        }
        kotlinx.coroutines.currentCoroutineContext()[ToolArgumentRepairScope]?.budget?.restore(
            recoveredArgumentRepairReceipts + (recovery?.completedExchanges.orEmpty() + listOfNotNull(recovery?.pendingCompletedExchange)).flatMap { it.results }.mapNotNull { it.executionReceipt }
        )
        // Reopening an undispatched refusal does not renew the accepted allowance.
        // Only a separate explicit grant may start a new bounded tranche.
        var toolCallCount = initialToolCallCountOverride?.coerceAtLeast(0) ?: if (resumeToolBudget) 0 else recovery?.dispatchedCount ?: 0
        var toolMayHaveExecuted = (recovery?.dispatchedCount ?: 0) > 0
        var retriedWithoutTools = false

        val acceptedRemainingMillis = minOf(remainingTaskMillis?.invoke() ?: Long.MAX_VALUE, localMemoryDeadline?.minus(System.currentTimeMillis()) ?: Long.MAX_VALUE).takeUnless { it == Long.MAX_VALUE }
        val runTimeoutMillis = minOf(limits.runTimeoutMillis, acceptedRemainingMillis ?: Long.MAX_VALUE)
        if (limits.githubTask && runTimeoutMillis <= 0L) {
            deliverExpiredTask(session, GitHubExecutionLimits.DeadlineCheck.BEFORE_MODEL_LOOP)
            return@flow
        }
        val finishedInTime = if (runTimeoutMillis < Long.MAX_VALUE) {
            withTimeoutOrNull(runTimeoutMillis) {
                executeLoop(guardedSession, toolByName, executableToolByName, exposedDefinitions, exchanges, rounds, toolCallCount, toolMayHaveExecuted, retriedWithoutTools, recovery, dynamicTools, selectDefinitions, runTimeoutMillis)
            }
        } else {
            executeLoop(guardedSession, toolByName, executableToolByName, exposedDefinitions, exchanges, rounds, toolCallCount, toolMayHaveExecuted, retriedWithoutTools, recovery, dynamicTools, selectDefinitions)
            true
        }

        if (finishedInTime == null) {
            val activeControl = kotlinx.coroutines.currentCoroutineContext()[IntelligenceRunControlScope]?.takeIf { it.owner.runId == diagnosticRunId }
            if (activeControl?.declineTimedOutReview() == true) {
                emit(AgentRunEvent.Notice("The additional review reached the original run deadline and was not completed. The earlier validated answer is retained.", persistent = true))
                // This completes the already-validated original answer only. No request,
                // renewed allowance or work-checkpoint completion follows the timeout.
                emit(AgentRunEvent.Provider(ProviderEvent.Completed))
                return@flow
            }
            if (limits.githubTask && acceptedRemainingMillis == runTimeoutMillis) {
                deliverExpiredTask(session, GitHubExecutionLimits.DeadlineCheck.MODEL_LOOP_TIMEOUT)
            } else if (limits.githubTask && exchanges.isNotEmpty()) {
                finishFromRetained(guardedSession, GitHubIntegrationFinalization.runTimeout(runTimeoutMillis), true)
            } else {
                emit(failed("TIMEOUT", "Agent run timed out after $runTimeoutMillis ms."))
            }
        }
    }.withGitHubTerminalDelivery(limits.githubTask && limits.combined == null, session::retainedFailureResponse)
        .flowOn(limits.combined?.let(::CombinedRunScope) ?: kotlin.coroutines.EmptyCoroutineContext)

    private data class LoopInitialization(
        val state: LoopState,
        val initialSchemaTokens: Long,
        val retainedUnknownOutcome: Boolean,
        val ciInvestigation: GitHubCiInvestigationRecovery,
        val executionToolCallLimit: Int,
        val completedOperations: MutableSet<String>
    )

    private fun hasRetainedUnknownOutcome(recovery: ToolBatchRecoverySnapshot?, tools: Map<String, AgentTool>): Boolean =
        recovery?.unsettledCalls.orEmpty().any { !replayableRead(it, tools[it.name]) } ||
            (recovery?.completedExchanges.orEmpty() + listOfNotNull(recovery?.pendingCompletedExchange)).any { exchange ->
                val results = exchange.results.associateBy { it.callId }
                exchange.calls.any { call ->
                    results[call.callId]?.let { ToolReconciliationEvidence.requiresRestoredReconciliation(it, replayableRead(call, tools[call.name]), call.name) } == true
                }
            }

    /**
     * Keep recovery, capability admission and replay setup outside the hot dispatch loop.
     * This is also deliberately a separate DEX method: the dispatch loop must remain below
     * ART's pathological-method threshold as repository recovery grows.
     */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.initializeLoop(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        initialExecutableToolByName: Map<String, AgentTool>,
        initialExposedDefinitions: List<AgentToolDefinition>,
        exchanges: MutableList<AgentToolExchange>,
        initialRounds: Int,
        initialToolCallCount: Int,
        initialToolMayHaveExecuted: Boolean,
        initialRetriedWithoutTools: Boolean,
        recovery: ToolBatchRecoverySnapshot?,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>
    ): LoopInitialization? {
        prepareToolSelection?.invoke()
        val initialSelectedDefinitions = selectedForRound(initialExposedDefinitions, selectDefinitions).filter { it.modelVisible }
        val initialSchemaTokens = limits.initialGitHubSchemaTokens ?: initialSelectedDefinitions.sumOf { providerSchemaTokens(it, limits.githubMode) }
        val retainedUnknownOutcome = hasRetainedUnknownOutcome(recovery, toolByName)
        val ciInvestigation = GitHubCiInvestigationRecovery(limits.githubTaskRequest)
        ciInvestigation.restoreAuthorizedHistory(recoveredInvestigationExchanges)
        val state = LoopState(initialExecutableToolByName, initialExposedDefinitions, initialRounds, initialToolCallCount, initialToolMayHaveExecuted, initialRetriedWithoutTools, recovery, retainedUnknownOutcome, diagnosticRunId, limits.githubTaskRequest.orEmpty(), recoveredInvestigationExchanges, savedPageRecoveryMemory)
        state.unknownOutcomes.putAll(ToolReconciliationEvidence.retainedObservations(recovery) { call -> replayableRead(call, toolByName[call.name]) })
        if (state.restoredCalls.isNotEmpty() && recovery != null) {
            AppLogRecorder.record("Recovery", "TOOL_BATCH_RESTORED · checkpointVersion=1 · pendingCalls=${state.restoredCalls.size} · previouslyDispatched=${state.restoredDispatched.size} · completed=${recovery.completedCount} · failed=${recovery.failedCount} · uncertain=${recovery.unknownCount} · queued=${recovery.queuedCount} · rejected=${recovery.rejectedCount} · snapshotLoadMs=${recovery.loadMillis} · objectiveMs=${recovery.objectiveMillis ?: "none"} · objectiveStatus=${recovery.objectiveStatus} · measurement=checkpoint_load_only")
        }
        val executionToolCallLimit = ToolBudgetPolicy.executionLimit(limits)
        if (!restoreCompletedExchanges(recovery, toolByName, exchanges, state)) return null
        state.savedResultRecovery.observeDelivered(exchanges, state.deliveredResultDigests, replayRenderCache)
        savedPageRecoveryMemory?.flush()
        exchanges.forEach(ciInvestigation::observe)
        val completedOperations = linkedSetOf<String>()
        exchanges.forEach { recordCompletedGitHubOperations(it, completedOperations, restoredJournal = true) }
        completedOperations.forEach { healthCatalog?.restoreCompletedPhase(it) }
        val liveContracts by lazy {
            if (limits.githubTask) (initialExecutableToolByName.values + dynamicTools()).map { it.definition } else emptyList()
        }
        if (recordGitHubCapabilities != null && gitHubAdmissionBinding != null) {
            recordGitHubCapabilities.invoke(
                dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.snapshot(
                    gitHubAdmissionBinding,
                    gitHubAdmissionContracts ?: liveContracts,
                    liveContracts,
                    initialSelectedDefinitions
                )
            )
        }
        if (completeFromReceipts(session, exchanges, state)) return null
        // A fresh live repository objective must not enter a text-only model
        // round when the admitted inventory contains no executable repository
        // operation or discovery route. Preserve the accepted task and checkpoint.
        // Completed remote history still owns its continuation when its executor
        // falls outside the initial schema window.
        if (limits.githubTask &&
            limits.combined == null &&
            !verificationOnlyRequested &&
            ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, initialToolCallCount) > 0 &&
            !session.handlesToolsInternally &&
            exchanges.isEmpty() &&
            dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.onlyLocalCatalogHistory(recovery?.completedExchanges.orEmpty()) &&
            state.restoredCalls.isEmpty() &&
            !retainedUnknownOutcome &&
            !limits.githubTaskRequest.isNullOrBlank() &&
            IntelligenceIntent.from(limits.githubTaskRequest, selectedRepository = limits.githubMode).repository &&
            !dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.reportOnly(limits.githubTaskRequest)
        ) {
            dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.initialFailure(
                initialSelectedDefinitions,
                gitHubAdmissionContracts ?: liveContracts,
                liveContracts,
                healthCatalog?.acquisitionReadinessCode(),
                gitHubAdmissionBinding
            )?.let { failure ->
                session.retainedFailureResponse(failure).collect { emit(AgentRunEvent.Provider(it)) }
                return null
            }
        }
        // Authorization can retain hidden compatibility tools or contracts omitted
        // from this request. Only selected schemas or queued work need new receipts.
        if ((initialSelectedDefinitions.isNotEmpty() || state.restoredCalls.isNotEmpty()) && !session.handlesToolsInternally && effectiveReplayTokens <= 0) {
            emit(replayAdmissionFailure(effectiveReplayTokens))
            return null
        }
        state.replayTokens = prepareReplay(exchanges, effectiveReplayTokens, limits.maxReplayResultTokens, state.consumedCallIds, state.deliveredResultDigests).compactedTokens.toLong()
        return LoopInitialization(
            state = state,
            initialSchemaTokens = initialSchemaTokens,
            retainedUnknownOutcome = retainedUnknownOutcome,
            ciInvestigation = ciInvestigation,
            executionToolCallLimit = executionToolCallLimit,
            completedOperations = completedOperations
        )
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.executeLoop(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        initialExecutableToolByName: Map<String, AgentTool>,
        initialExposedDefinitions: List<AgentToolDefinition>,
        exchanges: MutableList<AgentToolExchange>,
        initialRounds: Int,
        initialToolCallCount: Int,
        initialToolMayHaveExecuted: Boolean,
        initialRetriedWithoutTools: Boolean,
        recovery: ToolBatchRecoverySnapshot?,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        runWindowMillis: Long = Long.MAX_VALUE
    ) {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        var previousRoundMillis = 0L
        if (verificationOnlyRequested) {
            verifyRetainedResults(session, toolByName, recovery, exchanges)
            return
        }
        val initialized = initializeLoop(
            session, toolByName, initialExecutableToolByName, initialExposedDefinitions,
            exchanges, initialRounds, initialToolCallCount, initialToolMayHaveExecuted,
            initialRetriedWithoutTools, recovery, dynamicTools, selectDefinitions
        ) ?: return
        val state = initialized.state
        val initialSchemaTokens = initialized.initialSchemaTokens
        val retainedUnknownOutcome = initialized.retainedUnknownOutcome
        val ciInvestigation = initialized.ciInvestigation
        val executionToolCallLimit = initialized.executionToolCallLimit
        val completedOperations = initialized.completedOperations

        state.admittedReplayLimit = effectiveReplayTokens
        state.capacityReplans = 0
        val control = kotlinx.coroutines.currentCoroutineContext()[IntelligenceRunControlScope]
        if (control?.claim(
                diagnosticRunId,
                session.supportsIntelligenceRunControl &&
                    !session.handlesToolsInternally &&
                    !session.isSourceTranslation &&
                    limits.combined == null &&
                    !limits.githubTask &&
                    !limits.researchAcquisition &&
                    loopAllowanceOwner == diagnosticRunId
            ) == true
        ) {
            state.intelligenceControl = control
        }
        try {
            with(state) {
                while (true) {
                    if (!applyIntelligenceBoundary(state, exchanges)) return
                    if (intelligenceRequest == null && intelligenceControl?.snapshot()?.pending == null && completeFromReceipts(session, exchanges, state)) return
                    if (!prepareNextRound(session, exchanges, state, executionToolCallLimit)) return
                    if (limits.githubTask &&
                        limits.combined == null &&
                        !session.handlesToolsInternally &&
                        !finalResponseRequested &&
                        exchanges.isNotEmpty() &&
                        restoredCalls.isEmpty() &&
                        !retainedUnknownOutcome &&
                        unknownOutcomes.isEmpty() &&
                        answerTimeReached(state, exchanges, runWindowMillis, started.elapsedNow().inWholeMilliseconds, previousRoundMillis)
                    ) {
                        finalResponseRequested = true
                        finalResponseReason = GitHubIntegrationFinalization.Reason.RUN_TIME_RESERVE
                        exposedDefinitions = emptyList()
                        executableToolByName = emptyMap()
                        emit(AgentRunEvent.Notice("Using the remaining time to verify and summarize the results so far.", persistent = false))
                    }
                    if (intelligenceRequest == null && publishIntegrationFinalization(session, state, executionToolCallLimit, exchanges)) return
                    rounds += 1
                    if (limits.githubTask && limits.maxRounds < Int.MAX_VALUE && loopAllowanceOwner != null) {
                        checkpoint?.recordLoopRound(loopAllowanceOwner, rounds)
                    }
                    session.observeLoopRound(rounds)
                    if (intelligenceRequest == null) prepareToolSelection?.invoke()
                    val beforeRound = if (limits.githubTask) started.elapsedNow().inWholeMilliseconds else 0L
                    if (!executeLoopRound(session, toolByName, exchanges, state, ciInvestigation, executionToolCallLimit, dynamicTools, selectDefinitions, initialSchemaTokens, completedOperations)) return
                    // A quick round after a slow one does not make the next one quick.
                    if (limits.githubTask) previousRoundMillis = maxOf(started.elapsedNow().inWholeMilliseconds - beforeRound, previousRoundMillis / 2)
                }
            }
        } finally {
            state.intelligenceControl?.retire()
        }
    }

    /**
     * Unread saved pages may use the time estimated for one more round. They cannot use the time kept for the answer:
     * a file read page by page always has the next page waiting, and such a run would end without any answer.
     */
    private fun answerTimeReached(state: LoopState, exchanges: MutableList<AgentToolExchange>, window: Long, elapsed: Long, previousRound: Long): Boolean {
        if (!GitHubIntegrationFinalization.inAnswerWindow(window, elapsed, limits.runTimeoutMillis, previousRound)) return false
        if (state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests).isNotEmpty()) {
            return GitHubIntegrationFinalization.inAnswerWindow(window, elapsed, limits.runTimeoutMillis)
        }
        // A pending page must reach the provider unchanged, so only a settled history carries the instruction.
        instructFinalResponse(exchanges, state.consumedCallIds, ANSWER_TIME_INSTRUCTION)
        return true
    }

    /** Active controls consume the original loop allowance only after settled physical work. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.applyIntelligenceBoundary(state: LoopState, exchanges: List<AgentToolExchange>, answer: RoundResult? = null): Boolean {
        val control = state.intelligenceControl ?: return true
        val unresolved = state.restoredCalls.isNotEmpty() || state.retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty() || state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests).isNotEmpty()
        val decision = control.boundary(
            completedAnswer = answer?.intelligenceAnswer,
            answerComplete = answer?.completed == true,
            unresolvedOperation = unresolved,
            hasRoundAllowance = state.rounds < limits.maxRounds,
            deadlineOpen = (remainingTaskMillis?.invoke() ?: Long.MAX_VALUE) > 0
        )
        return when (decision) {
            is IntelligenceRunControlScope.Boundary.Finalize -> {
                // The next iteration increments/persists the existing round owner and
                // invokes the same metered provider session. No reserve or clock is reset.
                state.intelligenceRequest = decision.request
                if (decision.request.action == IntelligenceRunAction.THINK_DEEPER) state.intelligenceOriginalAnswer = answer
                state.finalResponseRequested = true
                state.exposedDefinitions = emptyList()
                state.executableToolByName = emptyMap()
                emit(AgentRunEvent.Notice(if (decision.request.action == IntelligenceRunAction.FINISH_NOW) "Finishing from the evidence already collected; unfinished requirements remain open." else "Reviewing the same answer and evidence within this run's remaining allowance.", persistent = true))
                emit(AgentRunEvent.Provider(ProviderEvent.TextDelta(decision.request.separator, lineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(origin = OutputOrigin.APPLICATION_REPORT))))
                true
            }
            is IntelligenceRunControlScope.Boundary.Stop -> {
                deliverIntelligenceStop(state, decision.reason, unresolved)
                false
            }
            is IntelligenceRunControlScope.Boundary.ReviewRefused -> {
                if (!control.resolveOutcome(IntelligenceRunOutcome.REVIEW_DECLINED)) {
                    deliverIntelligenceStop(state, "The additional review could not retain its outcome. The earlier answer and work checkpoint remain available.")
                    return false
                }
                if (unresolved) {
                    deliverIntelligenceStop(state, decision.reason, true)
                    false
                } else {
                    emit(AgentRunEvent.Notice(decision.reason, persistent = true))
                    true
                }
            }
            IntelligenceRunControlScope.Boundary.Complete, IntelligenceRunControlScope.Boundary.Continue -> true
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.deliverIntelligenceStop(state: LoopState, reason: String, unresolved: Boolean = false) {
        state.intelligenceControl?.let { control ->
            control.resolveOutcome(if (control.acceptedAction() == IntelligenceRunAction.FINISH_NOW) IntelligenceRunOutcome.FINISHED_PARTIAL else IntelligenceRunOutcome.REVIEW_DECLINED)
        }
        state.intelligenceControl?.retire()
        // The report is application-owned and contains no new claim about tool success.
        // A visible report also prevents an outer wrapper from minting another model stage.
        emit(AgentRunEvent.Provider(ProviderEvent.TextDelta("\n\n$reason", lineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(origin = OutputOrigin.APPLICATION_REPORT))))
        emit(
            AgentRunEvent.Provider(
                ProviderEvent.Failed(
                    reason,
                    errorCode = "INTELLIGENCE_RUN_STOPPED",
                    taskOutcome = "PARTIAL",
                    failureDetails = buildJsonObject {
                        put("failed_stage", "user_finalization")
                        put("dispatched", false)
                        put("requires_reconciliation", unresolved)
                        put("checkpoint_retained", true)
                        put("acceptance_completed", false)
                    }
                )
            )
        )
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.finishIntelligenceRound(session: AgentProviderSession, state: LoopState, round: RoundResult, exchanges: MutableList<AgentToolExchange>): Boolean {
        val request = requireNotNull(state.intelligenceRequest)
        if (round.failure != null) {
            if (request.action == IntelligenceRunAction.THINK_DEEPER && declineIntelligenceReview(session, state, exchanges, round.failure, round.errorCode)) return false
            state.intelligenceControl?.retire()
            // Optional review does not create a new replayable provider-wait owner.
            emit(AgentRunEvent.Provider(ProviderEvent.Failed(round.failure, errorCode = round.errorCode, transportComplete = round.failureTransportComplete, taskOutcome = round.taskOutcome ?: "PARTIAL", failureDetails = round.failureDetails, invocationId = round.invocationId)))
            return false
        }
        if (round.calls.isNotEmpty() || !round.completed || !round.textEmitted || round.savedPageDelivery || round.unacknowledgedSavedPages.isNotEmpty()) {
            if (request.action == IntelligenceRunAction.THINK_DEEPER && declineIntelligenceReview(session, state, exchanges, "The additional review did not produce a complete no-tools answer.", null)) return false
            deliverIntelligenceStop(state, "The final review could not produce a complete no-tools answer. Earlier output and work receipts remain retained.")
            return false
        }
        if (request.action == IntelligenceRunAction.FINISH_NOW) {
            deliverIntelligenceStop(state, "Finished the available explanation. Any unfinished task requirements and verification remain open.")
            return false
        }
        if (!applyIntelligenceBoundary(state, exchanges, round)) return false
        state.intelligenceControl?.retire()
        // A successful deeper review follows the ordinary session's completion guards.
        // It cannot execute a returned call, repeat a mutation, or discard an unknown one.
        if (state.restoredCalls.isNotEmpty() || state.retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty() || state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests).isNotEmpty()) {
            deliverIntelligenceStop(state, "The review is retained, but the original operation still needs reconciliation.", true)
            return false
        }
        if (state.intelligenceControl?.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED) != true) {
            deliverIntelligenceStop(state, "The reviewed answer is retained, but its revision outcome could not be confirmed.")
            return false
        }
        recoverRoundWithoutCalls(session, round, exchanges, state.consumedCallIds, emptyList(), state.recoveryState, state.emptyAnswerRecoveryAttempted, finalResponseRequested = true)
        return false
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.declineIntelligenceReview(session: AgentProviderSession, state: LoopState, exchanges: MutableList<AgentToolExchange>, reason: String, errorCode: String?): Boolean {
        val original = state.intelligenceOriginalAnswer ?: return false
        if (errorCode in ToolFailureMetadata.authorityStopCodes ||
            ToolResultEnvelope.isAuthorizationRejection(errorCode) ||
            state.restoredCalls.isNotEmpty() ||
            state.retainedUnknownOutcome ||
            state.unknownOutcomes.isNotEmpty() ||
            state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests).isNotEmpty() ||
            state.intelligenceControl?.resolveOutcome(IntelligenceRunOutcome.REVIEW_DECLINED) != true
        ) {
            return false
        }
        state.intelligenceControl?.retire()
        emit(AgentRunEvent.Notice("The additional review was not completed: $reason The earlier validated answer is retained.", persistent = true))
        recoverRoundWithoutCalls(session, original, exchanges, state.consumedCallIds, emptyList(), state.recoveryState, state.emptyAnswerRecoveryAttempted, finalResponseRequested = true)
        return true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.prepareIntelligenceRound(session: AgentProviderSession, state: LoopState, exchanges: MutableList<AgentToolExchange>): LoopRoundPreparation {
        val pendingPages = state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests)
        if (state.restoredCalls.isNotEmpty() || state.retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty() || pendingPages.isNotEmpty()) {
            deliverIntelligenceStop(state, "Required source reading or an operation outcome remains unresolved. The original work checkpoint is retained; no additional read or tool was started.", state.retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty())
            return LoopRoundPreparation.Stop
        }
        if (state.intelligenceRequest?.action == IntelligenceRunAction.THINK_DEEPER) state.intelligenceControl?.retainCompletedOriginalForReview()
        val context = kotlinx.coroutines.currentCoroutineContext()
        val physicalBudget = requireNotNull(state.intelligenceRequest).physicalBudget(
            minOf(remainingTaskMillis?.invoke() ?: Long.MAX_VALUE, context[LocalMemoryWaitScope]?.taskDeadlineMillis?.minus(System.currentTimeMillis()) ?: Long.MAX_VALUE),
            context[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
        )
        val round = collectRound(
            session, emptyList(), exchanges, 0, false, emptySet(), state.consumedCallIds, state.deliveredResultDigests,
            false, state.unknownOutcomes, state.admittedReplayLimit, savedPageReading = state.savedPageReading,
            intelligenceRequest = state.intelligenceRequest, captureIntelligenceAnswer = true, physicalBudget = physicalBudget
        )
        return LoopRoundPreparation.Ready(PreparedLoopRound(round, emptyList(), false, null, null, emptyMap(), 0))
    }

    /** Execute one prepared provider/tool round without growing the outer loop coroutine. */
    private data class PreparedLoopRound(
        val round: RoundResult,
        val roundDefinitions: List<AgentToolDefinition>,
        val restoringBatch: Boolean,
        val automaticRead: AutomaticRead?,
        val automaticRecovery: GitHubReplayRecovery.State?,
        val pendingSavedPages: Map<String, String?>,
        val observedLimit: Int
    )

    private sealed class LoopRoundPreparation {
        object Continue : LoopRoundPreparation()
        object Stop : LoopRoundPreparation()
        data class Ready(val round: PreparedLoopRound) : LoopRoundPreparation()
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.executeLoopRound(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        exchanges: MutableList<AgentToolExchange>,
        state: LoopState,
        ciInvestigation: GitHubCiInvestigationRecovery,
        executionToolCallLimit: Int,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        completedOperations: MutableSet<String>
    ): Boolean {
        val preparation = if (state.intelligenceRequest != null) {
            prepareIntelligenceRound(session, state, exchanges)
        } else {
            prepareLoopRound(
                session,
                toolByName,
                exchanges,
                state,
                ciInvestigation,
                executionToolCallLimit,
                dynamicTools,
                selectDefinitions,
                initialSchemaTokens,
                completedOperations
            )
        }
        return when (preparation) {
            LoopRoundPreparation.Continue -> true
            LoopRoundPreparation.Stop -> false
            is LoopRoundPreparation.Ready -> processLoopRound(
                session,
                toolByName,
                exchanges,
                state,
                ciInvestigation,
                executionToolCallLimit,
                dynamicTools,
                selectDefinitions,
                initialSchemaTokens,
                completedOperations,
                preparation.round
            )
        }
    }

    private suspend fun recordFittedGitHubCatalog(
        executors: Collection<AgentTool>,
        definitions: List<AgentToolDefinition>,
        round: Int
    ): JsonObject? {
        val retain = recordGitHubCapabilities ?: return null
        val binding = gitHubAdmissionBinding ?: return null
        val live = executors.map { it.definition }
        val readiness = dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness
        val snapshot = readiness.snapshot(binding, gitHubAdmissionContracts ?: live, live, definitions)
        retain(snapshot)
        retain(readiness.roundEvidence(snapshot, round))
        return snapshot
    }

    private suspend fun spentTools(tools: Map<String, AgentTool>): Set<String> {
        if (limits.combined != null || limits.researchAcquisition || tools.isEmpty()) return emptySet()
        return SearchAllowanceFinalization.spentTools(tools, kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch])
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.prepareLoopRound(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        exchanges: MutableList<AgentToolExchange>,
        state: LoopState,
        ciInvestigation: GitHubCiInvestigationRecovery,
        executionToolCallLimit: Int,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        completedOperations: MutableSet<String>
    ): LoopRoundPreparation = with(state) {
        readingRecoveryPending?.let { recovery ->
            AppLogRecorder.record("Recovery", "SAVED_READING_QUARANTINED · reasons=${recovery.reasons.joinToString(",")} · retainedRawSources=${recovery.authorizedSourceIds.size} · notesAccepted=false · recoveryGrantedDispatch=false")
            emit(AgentRunEvent.Notice("Some saved reading notes need to be rebuilt. Captured evidence and completed work are retained.", persistent = false))
            readingRecoveryPending = null
        }
        // collectRound catches only upstream provider failures. Cancellation and
        // downstream collector errors must leave the run without retrying or emitting.
        // App-assisted acquisition can already have spent the search allowance.
        // A restored batch must still reconcile against its original tool bindings.
        if (restoredCalls.isEmpty()) {
            val spent = spentTools(executableToolByName)
            if (spent.isNotEmpty()) {
                executableToolByName = executableToolByName - spent
                exposedDefinitions = exposedDefinitions.filterNot { it.name in spent }
            }
        }
        val searchContext = searchRoundContext(toolByName, executableToolByName, exchanges)
        val observedLimit = if (limits.combined == null) limits.maxObservedToolCalls.coerceAtLeast(1) else limits.maxObservedToolCalls.coerceAtLeast(0)
        val automaticRecovery = if (limits.githubTask && !session.handlesToolResultRecovery) savedResultRecovery else null
        val pendingSavedPages = automaticRecovery?.pendingSavedPageDeliveries(exchanges, deliveredResultDigests).orEmpty()
        val recoveryPageBudget = minOf(admittedReplayLimit, limits.maxRetainedEvidenceTokens.coerceIn(1024, 262_144))
        if (pendingSavedPages.isNotEmpty() &&
            checkpoint != null &&
            restoredCalls.isEmpty() &&
            !retainedUnknownOutcome &&
            unknownOutcomes.isEmpty() &&
            !session.handlesToolsInternally
        ) {
            automaticRecovery?.restoreJournalPage(pendingSavedPages, exchanges, checkpoint, recoveryPageBudget)
        }
        val sessionActionRequired = prepareAutomaticInvestigation(session, state, exchanges, ciInvestigation, executionToolCallLimit, observedLimit, pendingSavedPages, dynamicTools)
        val authorizedPageTools = if (pendingSavedPages.isEmpty()) emptyList() else exposedDefinitions.filter { it.name in executableToolByName }
        val owedSchema = automaticRecovery?.owedPageSchema(pendingSavedPages, authorizedPageTools, exchanges, replayRenderCache, recoveryPageBudget)
        if (healthCatalog != null && limits.githubTask && limits.contextTokens != Int.MAX_VALUE) {
            val base = (limits.initialContextTokens.toLong() - initialSchemaTokens).coerceAtLeast(0)
            val input = base + replayTokens + SavedPageReading.reservation(savedPageReading, false)
            healthCatalog.schemaRoom(GitHubSchemaBudget(limits.contextTokens, input, limits.finalResponseReserveTokens, minOf(256, limits.contextTokens / 16), wireSafety = true).available)
        }
        val offered = selectedForRound(exposedDefinitions, selectDefinitions)
        // A full authorized contract already admits the pinned read. Preserve its position
        // and its other actions when the entire catalog fits the provider request.
        val selected = pendingInvestigationSchema?.takeIf { required ->
            val executor = executableToolByName[required.name]
            executor != null && (healthCatalog?.stableOffer(required.name) != true || offered.none { it == executor.definition })
        }?.let { required -> listOf(required) + offered.filterNot { it.name == required.name } } ?: offered
        var roundDefinitions = fitRoundDefinitions(state, selected, initialSchemaTokens, completedOperations, owedSchema, exchanges, pendingSavedPages) ?: return@with LoopRoundPreparation.Stop
        reconcileDiscoveryExchange(exchanges, roundDefinitions)
        val restoringBatch = restoredCalls.isNotEmpty()
        val automaticRead = nextAutomaticRead(session, exchanges, roundDefinitions, state, ciInvestigation, admittedReplayLimit, executionToolCallLimit, observedLimit, pendingSavedPages, sessionActionRequired = sessionActionRequired)
        val preparedRound = if (restoringBatch) {
            RoundResult(calls = restoredCalls, completed = true, observedCalls = restoredCalls.size).also { restoredCalls = emptyList() }
        } else if (automaticRead != null) {
            emit(AgentRunEvent.Notice(automaticRead.notice, persistent = false))
            RoundResult(calls = listOf(automaticRead.call), completed = true, observedCalls = 1)
        } else {
            val fitted = recordFittedGitHubCatalog(executableToolByName.values, roundDefinitions, rounds)
            collectRound(session, roundDefinitions, exchanges, (observedLimit - observedToolCalls).coerceAtLeast(0), searchContext.successful, searchContext.names, consumedCallIds, deliveredResultDigests, retainedUnknownOutcome || unknownOutcomes.isNotEmpty(), unknownOutcomes, admittedReplayLimit, pendingSavedPages, savedPageReading, intelligenceRequest = intelligenceRequest, captureIntelligenceAnswer = intelligenceControl != null, answerOnlySynthesis = answerOnlySynthesis, canRecoverSavedPage = { pending, allowance, exceedsAllowance ->
                if (exceedsAllowance) automaticRecovery?.deliveryRefused(pending, allowance)
                automaticRecovery?.restoreMissingPage(pending, exchanges, authorizedPageTools, allowance, reopenAvailable = true) != null
            }).also { observed ->
                savedPageRecoveryMemory?.flush()
                if (fitted != null && observed.invocationId != null) {
                    recordGitHubCapabilities?.invoke(dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.roundEvidence(fitted, rounds, observed.invocationId))
                }
            }
        }
        val round = if (preparedRound.unacknowledgedSavedPages.isNotEmpty()) {
            val latest = checkpoint?.recoverySnapshot()
            if (latest != null && latest.savedPageReading != savedPageReading) {
                val knownCalls = SavedPageReading.fingerprints(savedPageReading) + exchanges.flatMap { it.calls }.associate { it.callId to ToolHandoffReceipt.fingerprint(it) }
                val quarantined = latest.savedPageReadingRecovery?.matches(savedPageReading) == true
                if (!quarantined && !SavedPageReading.canRefresh(savedPageReading, latest.savedPageReading, knownCalls)) {
                    emit(
                        AgentRunEvent.Provider(
                            SavedPageDeliveryRound.blocked("Another runner changed the saved reading context outside the current source history. Resume from the authorized checkpoint.", "planning") {
                                put("replay_missing_record", "CHECKPOINT_IDENTITY")
                            }
                        )
                    )
                    return@with LoopRoundPreparation.Stop
                }
                restoreReadingState(latest)
                return@with LoopRoundPreparation.Continue
            }
            val pending = pendingSavedPages.filterKeys { it in preparedRound.unacknowledgedSavedPages }
            val sourcePageBudget = preparedRound.savedPageSourceAllowance?.let { minOf(recoveryPageBudget, it) } ?: recoveryPageBudget
            val reopenSchema = automaticRecovery?.owedPageSchema(pending, authorizedPageTools, exchanges, replayRenderCache, sourcePageBudget, reopenAvailable = true)
            if (reopenSchema != null && reopenSchema != owedSchema) {
                roundDefinitions = fitRoundDefinitions(state, selected, initialSchemaTokens, completedOperations, reopenSchema, exchanges, pending) ?: return@with LoopRoundPreparation.Stop
            }
            val restore = nextAutomaticRead(session, exchanges, roundDefinitions, state, ciInvestigation, admittedReplayLimit, executionToolCallLimit, observedLimit, pending, reopenAvailable = true, sourcePageBudget = sourcePageBudget)
            if (restore == null) {
                emit(
                    AgentRunEvent.Provider(
                        SavedPageDeliveryRound.blocked("The original source page could not be reopened from this checkpoint. Earlier notes and tool results are saved.", "planning") {
                            put("pending_saved_page_count", pending.size)
                            put("replay_allowance", admittedReplayLimit)
                            put("reopen_schema_available", reopenSchema != null)
                            put("authorized_reopen_tool_count", authorizedPageTools.count { it.modelVisible })
                            val reopenToolAdmitted = reopenSchema?.let { schema ->
                                roundDefinitions.any { tool ->
                                    tool.modelVisible &&
                                        tool.name == schema.name &&
                                        tool.name in executableToolByName
                                }
                            } == true
                            put("reopen_tool_admitted", reopenToolAdmitted)
                            put("observed_tool_calls", observedToolCalls)
                            put("observed_tool_call_limit", observedLimit)
                            ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount)?.let { put("execution_calls_remaining", it) }
                            put("replay_missing_record", "AUTHORIZED_REOPEN")
                            val missing = pending.entries.firstOrNull()
                            replaySource(exchanges, missing?.key, missing?.value)
                        }
                    )
                )
                return@with LoopRoundPreparation.Stop
            }
            emit(AgentRunEvent.Notice(restore.notice, persistent = false))
            RoundResult(calls = listOf(restore.call), completed = true, observedCalls = 1)
        } else {
            preparedRound
        }
        return@with LoopRoundPreparation.Ready(
            PreparedLoopRound(
                round = round,
                roundDefinitions = roundDefinitions,
                restoringBatch = restoringBatch,
                automaticRead = automaticRead,
                automaticRecovery = automaticRecovery,
                pendingSavedPages = pendingSavedPages,
                observedLimit = observedLimit
            )
        )
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.processLoopRound(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        exchanges: MutableList<AgentToolExchange>,
        state: LoopState,
        ciInvestigation: GitHubCiInvestigationRecovery,
        executionToolCallLimit: Int,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        completedOperations: MutableSet<String>,
        prepared: PreparedLoopRound
    ): Boolean = with(state) {
        val round = prepared.round
        val roundDefinitions = prepared.roundDefinitions
        val restoringBatch = prepared.restoringBatch
        val automaticRead = prepared.automaticRead
        val automaticRecovery = prepared.automaticRecovery
        val pendingSavedPages = prepared.pendingSavedPages
        val observedLimit = prepared.observedLimit
        observedToolCalls += round.observedCalls
        if (intelligenceRequest != null) return@with finishIntelligenceRound(session, state, round, exchanges)
        if (answerOnlySynthesis && (round.failure != null || round.calls.isNotEmpty() || round.batchRejected || round.toolDefinitionsRejected || round.savedPageDelivery || round.unacknowledgedSavedPages.isNotEmpty())) {
            emit(
                AgentRunEvent.Provider(
                    ProviderEvent.Failed(
                        round.failure ?: "The answer-only request did not produce a complete answer. Saved work remains available.",
                        progressDeadline = round.progressDeadline,
                        errorCode = round.errorCode ?: "NO_VISIBLE_ANSWER",
                        transportComplete = round.failureTransportComplete,
                        providerLimit = round.providerLimit,
                        failureDetails = round.failureDetails,
                        invocationId = round.invocationId,
                        taskOutcome = round.taskOutcome ?: "PARTIAL"
                    )
                )
            )
            return@with false
        }

        if (round.savedPageDelivery) {
            savedPageReading = requireNotNull(round.savedPageReading)
            answerFromFullReading(state, exchanges)
            return@with true
        }
        if (round.batchRejected) {
            if (!recoverRejectedRound(session, round, state, observedLimit)) return@with false
            return@with true
        }
        if (round.toolDefinitionsRejected) {
            if (!recoverToolDefinitionRejection(round, state)) return@with false
            return@with true
        }
        if (round.failure != null) {
            val recovery = recoverFailedLoopRound(round, session, state, exchanges, admittedReplayLimit, capacityReplans, roundDefinitions, initialSchemaTokens, toolByName) ?: return@with false
            admittedReplayLimit = recovery.replayLimit
            capacityReplans = recovery.capacityReplans
            return@with true
        }
        // Progress measured on an older exchange cannot authorize an extra replan.
        priorCapacityReduction = null
        if (!session.handlesToolsInternally && admittedReplayLimit <= 0 && round.calls.isNotEmpty()) {
            // A plain-answer allowance cannot fund an unadvertised call if
            // a provider ignores its empty schema list. Nothing is dispatched.
            emit(replayAdmissionFailure(admittedReplayLimit))
            return@with false
        }
        if (!restoringBatch && automaticRead == null) retrySchemaNames = null
        // A provider may ignore an empty tool catalog. Offer one correction,
        // then stop instead of spending the observed-call ceiling on refusals.
        if (finalResponseRequested && exposedDefinitions.isEmpty() && round.calls.isNotEmpty()) {
            if (finalizationToolRepairAttempted) {
                finishFromRetained(session, ProviderEvent.Failed("The provider kept requesting tools after finalization. Completed results are retained; no additional action was dispatched.", errorCode = "FINAL_RESPONSE_REQUIRED"), exchanges.isNotEmpty())
                return@with false
            }
            finalizationToolRepairAttempted = true
        }
        savedResultRecovery.observeDelivered(exchanges, deliveredResultDigests, replayRenderCache)
        savedPageRecoveryMemory?.flush()
        val resolvedCalls = resolveRoundCalls(round.calls, restoringBatch, exchanges, executableToolByName, savedResultRecovery, explicitSavedReread)
        resolvedCalls.filterNot { it.callId in restoredCompleted }.forEach { emit(AgentRunEvent.Provider(it)) }
        val calls = routeSearchCalls(resolvedCalls, executableToolByName)
        savedResultRecovery.record(calls)
        calls.filter { CatalogMissRecovery.isRecovery(it.callId) }.forEach { catalogRecoveryAttempts.add(it.callId) }
        if (calls.isEmpty()) {
            if (round.completed && intelligenceControl != null && (round.textEmitted || intelligenceControl?.snapshot()?.pending == IntelligenceRunAction.FINISH_NOW)) {
                val previousRequest = intelligenceRequest
                if (!applyIntelligenceBoundary(state, exchanges, round)) return@with false
                if (previousRequest == null && intelligenceRequest != null) return@with true
            }
            // A successful delivery round may acknowledge the page without
            // choosing another tool. Resume only an already-admitted automatic
            // continuation; failed rounds never establish delivery proof.
            if (pendingSavedPages.isNotEmpty() &&
                round.completed &&
                nextAutomaticRead(session, exchanges, roundDefinitions, state, ciInvestigation, admittedReplayLimit, executionToolCallLimit, observedLimit, savedResultRecovery.pendingSavedPageDeliveries(exchanges, deliveredResultDigests)) != null
            ) {
                return@with true
            }
            // A completed native readback can settle this answer without reopening
            // the original operation. Keep the dispatch and recovery guards intact.
            val tracked = unknownOutcomes.values.toList()
            val settled = limits.githubTask &&
                round.completed &&
                round.textEmitted &&
                !retainedUnknownOutcome &&
                restoredCalls.isEmpty() &&
                pendingSavedPages.isEmpty() &&
                tracked.isNotEmpty() &&
                session.hasReconciledOperations(tracked)
            val recovery = recoverRoundWithoutCalls(session, round, exchanges, consumedCallIds, exposedDefinitions, recoveryState, emptyAnswerRecoveryAttempted, finalResponseRequested, recoveryEligible = rounds < limits.maxRounds && restoredCalls.isEmpty() && !retainedUnknownOutcome && tracked.isEmpty() && pendingSavedPages.isEmpty(), hasUnknownOutcome = retainedUnknownOutcome || tracked.isNotEmpty() && !settled, unknownOperations = tracked) ?: return@with false
            exposedDefinitions = recovery.definitions
            emptyAnswerRecoveryAttempted = recovery.emptyAnswerRecoveryAttempted
            answerOnlySynthesis = recovery.answerOnlySynthesis
            finalResponseRequested = recovery.finalResponseRequested
            rounds += recovery.roundAdjustment
            if (finalResponseRequested) executableToolByName = emptyMap()
            return@with true
        }
        if (!executeToolRound(session, calls, toolByName, roundDefinitions, restoringBatch, exchanges, state, dynamicTools, selectDefinitions, initialSchemaTokens, executionToolCallLimit, automaticRecovery, ciInvestigation, admittedReplayLimit, completedOperations)) return@with false
        if (!restoringBatch && automaticRead != null) {
            val blocker = exchanges.lastOrNull()?.let {
                dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.probeFailure(it, automaticRead.call)
            }
            if (blocker != null) {
                // A diagnostic reply must not finish the original work checkpoint.
                session.retainedFailureResponse(blocker).collect { emit(AgentRunEvent.Provider(it)) }
                return@with false
            }
        }
        true
    }

    /**
     * Private notes share one fixed space. When another page could no longer add a useful note, reading on only
     * shortens the findings that are already there. Answer from them instead and leave the other pages unread.
     */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.answerFromFullReading(state: LoopState, exchanges: MutableList<AgentToolExchange>) = with(state) {
        if (finalResponseRequested ||
            restoredCalls.isNotEmpty() ||
            retainedUnknownOutcome ||
            unknownOutcomes.isNotEmpty() ||
            !SavedPageReading.full(savedPageReading, admittedReplayLimit) ||
            savedResultRecovery.pendingSavedPageDeliveries(exchanges, deliveredResultDigests).isNotEmpty()
        ) {
            return@with
        }
        exposedDefinitions = emptyList()
        executableToolByName = emptyMap()
        finalResponseRequested = true
        emit(AgentRunEvent.Notice(FULL_READING_NOTICE, persistent = true))
        instructFinalResponse(exchanges, consumedCallIds)
    }

    /** Preserve native investigation admission before fitting model-visible schemas. */
    private suspend fun prepareAutomaticInvestigation(
        session: AgentProviderSession,
        state: LoopState,
        exchanges: List<AgentToolExchange>,
        ciInvestigation: GitHubCiInvestigationRecovery,
        executionToolCallLimit: Int,
        observedLimit: Int,
        pendingSavedPages: Map<String, String?>,
        dynamicTools: () -> List<AgentTool>
    ): Boolean = with(state) {
        if (limits.githubTask &&
            restoredCalls.isEmpty() &&
            ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0 &&
            observedToolCalls < observedLimit &&
            pendingSavedPages.isEmpty() &&
            !session.handlesToolsInternally &&
            !retainedUnknownOutcome &&
            unknownOutcomes.isEmpty() &&
            limits.combined?.requested?.singlePass != true &&
            !finalResponseRequested
        ) {
            val authorized by lazy { investigationTools(state, dynamicTools()) }
            val definitions by lazy { authorized.map { it.definition } }
            fun admit(call: ProviderEvent.ToolCall): Boolean =
                authorized.firstOrNull { it.definition.name == call.name }?.let { tool ->
                    admitInvestigationAction(state, tool, GitHubRoundPolicy.recoverySelector(call.name, call.arguments))
                } == true
            // A protected continuation can owe an action that fell out of the
            // model's schema window. Re-admit that exact authorized action before
            // fitting; discovery itself must not consume the continuation budget.
            val required = session.requiredToolAction { definitions }
            if (required != null && admit(required)) {
                val queued = pendingIssueRead
                if (queued?.name == required.name && queued.arguments == required.arguments) return@with false
                // A newly required action supersedes an older recovery proposal.
                pendingIssueRead = null
                return@with true
            }
            if (pendingIssueRead != null || pendingInvestigationSchema != null || !ciInvestigation.needsCatalog && !sessionPreflightRequired(exchanges)) return@with false
            if (ciInvestigation.isActive) {
                ciInvestigation.nextCall(definitions)?.let { admit(it) }
            } else if (!ciInvestigation.bootstrap(definitions, ::admit) && sessionPreflightRequired(exchanges)) {
                dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.statusProbe(definitions, limits.githubTaskRequest.orEmpty())?.let { admit(it) }
            }
        }
        false
    }

    /** Each recovery stage retains the loop's ordered mutations without inlining them into its DEX method. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverRejectedRound(
        session: AgentProviderSession,
        round: RoundResult,
        state: LoopState,
        observedLimit: Int
    ): Boolean = with(state) {
        if (limits.combined?.requested?.singlePass == true) {
            emit(failed("TOOL_BATCH_REJECTED", round.failure ?: "Tool batch rejected. Retry this profile explicitly; no calls from this batch were executed."))
            return@with false
        }
        val recovery = recoverRejectedBatch(session, round, exposedDefinitions, observedToolCalls, observedLimit, rounds, batchRepairAttempted, stormFinalizationAttempted, finalResponseRequested) ?: return@with false
        exposedDefinitions = recovery.definitions
        if (recovery.repair) {
            batchRepairAttempted = true
        } else {
            stormFinalizationAttempted = true
            executableToolByName = emptyMap()
            finalResponseRequested = true
        }
        true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverToolDefinitionRejection(
        round: RoundResult,
        state: LoopState
    ): Boolean = with(state) {
        if (limits.githubMode || limits.githubTask) {
            emit(AgentRunEvent.Provider(ProviderEvent.Failed(round.failure ?: "This model rejected the required GitHub tool catalog.", errorCode = "GITHUB_TOOL_CONTRACT_UNSUPPORTED", failureDetails = round.failureDetails, invocationId = round.invocationId)))
            return@with false
        }
        if (limits.combined?.requested?.singlePass != true && exposedDefinitions.isNotEmpty() && !toolMayHaveExecuted && !retriedWithoutTools && !round.textEmitted) {
            retriedWithoutTools = true
            exposedDefinitions = emptyList()
            executableToolByName = emptyMap()
            rounds -= 1
            emit(AgentRunEvent.Notice(TOOLS_UNAVAILABLE_MESSAGE, persistent = true))
            return@with true
        }
        emit(failed("TOOL_UNAVAILABLE", round.failure ?: "Tools are unavailable for this model."))
        false
    }

    private data class FailedLoopRoundRecovery(val replayLimit: Int, val capacityReplans: Int)

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverFailedLoopRound(
        round: RoundResult,
        session: AgentProviderSession,
        state: LoopState,
        exchanges: MutableList<AgentToolExchange>,
        admittedReplayLimit: Int,
        capacityReplans: Int,
        roundDefinitions: List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        initialTools: Map<String, AgentTool>
    ): FailedLoopRoundRecovery? = with(state) {
        val admission = round.failureDetails
        // Share the durable synthesis reservation with empty-answer and capacity
        // recovery. A failed continuation cannot reopen the tool catalog.
        if (!round.textEmitted &&
            !round.applicationReportEmitted &&
            round.calls.isEmpty() &&
            round.providerLimit == null &&
            round.progressDeadline == null &&
            round.taskOutcome in setOf(null, "PARTIAL") &&
            round.errorCode !in ToolFailureMetadata.authorityInvalidationCodes &&
            !GatewayOutcomeRecovery.requiresReconciliation(round.failure.orEmpty(), round.errorCode) &&
            !retainedUnknownOutcome &&
            unknownOutcomes.isEmpty() &&
            !recoveryState.roundRecoveryAttempted &&
            SettledReadRecovery.eligible(admission) &&
            reserveCapacitySynthesis(session, state, exchanges, initialTools)
        ) {
            recoveryState.roundRecoveryAttempted = true
            val wait = minOf(5_000L, remainingTaskMillis?.invoke() ?: Long.MAX_VALUE)
            val ready = wait > 0 && kotlinx.coroutines.withTimeoutOrNull(wait) { session.awaitRecoveryReady(wait) } == true
            if (!ready || (remainingTaskMillis?.invoke() ?: Long.MAX_VALUE) <= 0L) {
                deliverTerminalFailure(
                    session,
                    ProviderEvent.Failed(
                        round.failure.orEmpty(),
                        errorCode = round.errorCode,
                        taskOutcome = "PARTIAL",
                        failureDetails = JsonObject(requireNotNull(admission) + ("resume_required" to JsonPrimitive(true))),
                        invocationId = round.invocationId
                    ),
                    true,
                    false
                )
                return@with null
            }
            exposedDefinitions = emptyList()
            executableToolByName = emptyMap()
            answerOnlySynthesis = true
            emptyAnswerRecoveryAttempted = true
            finalResponseRequested = true
            emit(AgentRunEvent.Notice("Finishing from saved sources.", persistent = false))
            return@with FailedLoopRoundRecovery(admittedReplayLimit, capacityReplans)
        }
        // Only progressively smaller, safe requests may spend this allowance.
        val replanLimit = when (kotlinx.coroutines.currentCoroutineContext()[AcceptedIntelligenceEffortScope]?.effort) {
            IntelligenceEffort.DEEP -> 3
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 4
            else -> 2
        }
        val payloadRetry = if (capacityReplans < replanLimit && !session.handlesToolsInternally) {
            replanRejectedPayload(round, state, exchanges, admittedReplayLimit, roundDefinitions, initialSchemaTokens)
        } else {
            null
        }
        if (payloadRetry != null) {
            priorCapacityReduction = null
            rounds--
            return@with FailedLoopRoundRecovery(payloadRetry, capacityReplans + 1)
        }
        // Local token replans share the effort ceiling with HTTP 413 recovery.
        // Only a shrinking, unsent serialized request can use another slot.
        if (capacityReplans < replanLimit &&
            (capacityReplans == 0 || priorCapacityReduction != null) &&
            !session.handlesToolsInternally &&
            !retainedUnknownOutcome &&
            unknownOutcomes.isEmpty() &&
            round.taskOutcome !in setOf("BLOCKED", "CONFIGURATION_INVALIDATED", "WAITING_FOR_APPROVAL") &&
            round.providerLimit == null &&
            !round.textEmitted &&
            round.calls.isEmpty() &&
            exchanges.isNotEmpty()
        ) {
            val reduction = UnsentCapacityReplan.plan(round.errorCode, admission, replayTokens, admittedReplayLimit, priorCapacityReduction)
            if (reduction != null) {
                val requested = reduction.target
                if (requested > 0) {
                    val fit = prepareReplay(exchanges, requested, limits.maxReplayResultTokens, consumedCallIds, deliveredResultDigests)
                    if (fit.compactedTokens <= requested && fit.compactedTokens.toLong() < replayTokens) {
                        replayTokens = fit.compactedTokens.toLong()
                        priorCapacityReduction = reduction
                        rounds--
                        return@with FailedLoopRoundRecovery(requested, capacityReplans + 1)
                    }
                }
                // When even the retained result cannot shrink enough, remove the
                // *next* tool schemas and reserve. Keep the original result intact
                // and charge the same one-shot delivery slot as empty-answer recovery.
                if (roundDefinitions.isNotEmpty() && reserveCapacitySynthesis(session, state, exchanges, initialTools)) {
                    exposedDefinitions = emptyList()
                    executableToolByName = emptyMap()
                    answerOnlySynthesis = true
                    emptyAnswerRecoveryAttempted = true
                    finalResponseRequested = true
                    emit(AgentRunEvent.Notice("The next tool request would exceed the context limit. Preparing an answer from the saved sources with tools disabled.", persistent = false))
                    return@with FailedLoopRoundRecovery(admittedReplayLimit, capacityReplans + 1)
                }
            }
        }
        val recovery = recoverFailedRound(round, session, exposedDefinitions, finalResponseRequested, exchanges.isNotEmpty() || round.calls.isNotEmpty(), retainedUnknownOutcome, unknownOutcomes.values.toList(), recoveryState) ?: return@with null
        exposedDefinitions = recovery.definitions
        if (recovery.restoreRound) rounds--
        if (recovery.finalize) {
            executableToolByName = emptyMap()
            finalResponseRequested = true
            instructFinalResponse(exchanges, consumedCallIds)
        }
        FailedLoopRoundRecovery(admittedReplayLimit, capacityReplans)
    }

    private suspend fun reserveCapacitySynthesis(
        session: AgentProviderSession,
        state: LoopState,
        exchanges: List<AgentToolExchange>,
        initialTools: Map<String, AgentTool>
    ): Boolean = with(state) {
        if (limits.githubTask ||
            limits.githubMode ||
            limits.researchAcquisition ||
            verificationOnlyRequested ||
            // At equality prepareNextRound still owns one final delivery slot.
            // This preparation was unsent, so use that slot without resetting rounds.
            rounds > limits.maxRounds ||
            roundLimitFinalizationAttempted ||
            restoredCalls.isNotEmpty() ||
            savedPageReading != null ||
            emptyAnswerRecoveryAttempted ||
            finalResponseRequested ||
            savedResultRecovery.pendingSavedPageDeliveries(exchanges, deliveredResultDigests).isNotEmpty()
        ) {
            return@with false
        }
        if (exchanges.isEmpty() && session.hasPreparedSearchEvidence && !resumeToolBudget) {
            // App-assisted reads precede the tool loop. Reserve against the
            // empty journal and share the same single-use owner as direct replies.
            return@with reserveAnswerSynthesis(session, directReply = true)
        }
        val reads = (initialTools + executableToolByName).values.map { it.definition }.filter {
            AgentToolCapability.WEB_SEARCH in it.capabilities || AgentToolCapability.PAGE_READER in it.capabilities
        }.mapTo(hashSetOf()) { it.name }
        if (reads.isEmpty() || exchanges.any { exchange -> exchange.calls.any { it.name !in reads } }) return@with false
        if (exchanges.none { exchange -> exchange.results.any { !it.isError && it.dispatched } }) return@with false
        reserveAnswerSynthesis(session)
    }

    private suspend fun reserveAnswerSynthesis(session: AgentProviderSession, directReply: Boolean = false): Boolean {
        val owner = loopAllowanceOwner ?: return false
        val deadline = kotlinx.coroutines.currentCoroutineContext()[LocalMemoryWaitScope]?.taskDeadlineMillis
        return limits.combined == null &&
            session.supportsAnswerOnlySynthesis &&
            !session.handlesToolsInternally &&
            !session.handlesToolResultRecovery &&
            !session.isSourceTranslation &&
            (remainingTaskMillis?.invoke() ?: Long.MAX_VALUE) > 0 &&
            (deadline == null || deadline > System.currentTimeMillis()) &&
            (if (directReply) checkpoint?.tryReserveDirectReply(owner) else checkpoint?.tryReserveAnswerSynthesis(owner)) == true
    }

    private fun replayAdmissionFailure(allowance: Int) = AgentRunEvent.Provider(
        ProviderEvent.Failed(
            "No actionable tool receipt fits the replay budget. Reallocate stage output or narrow schemas before starting tool work.",
            errorCode = "REPLAY_EVIDENCE_REQUIRED",
            failureDetails = buildJsonObject {
                put("failed_stage", "planning")
                put("dispatched", false)
                put("failure_origin", "APPLICATION")
                put("replay_budget_state", "NO_INITIAL_ALLOWANCE")
                put("replay_allowance", allowance.coerceAtLeast(0))
            }
        )
    )

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.fitRoundDefinitions(
        state: LoopState,
        selected: List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        completedOperations: Set<String>,
        owedSchema: AgentToolDefinition?,
        exchanges: List<AgentToolExchange>,
        pendingSavedPages: Map<String, String?>
    ): List<AgentToolDefinition>? = with(state) {
        val active = selected.filterNot { it.name in pausedTools }.ifEmpty { selected }
        val candidates = if (owedSchema == null) active else listOf(owedSchema) + active.filterNot { ProgressiveToolCatalog.isGitHubTool(it) }
        val savedPageReserve = SavedPageReading.reservation(savedPageReading, false)

        fun fit(tokens: Long) = fitProviderToolSchemas(
            candidates,
            limits,
            initialSchemaTokens,
            tokens + savedPageReserve,
            discoveryPaused = unproductiveDiscoveryRounds >= 2 && retrySchemaNames == null,
            completedOperations = completedOperations.toList(),
            focusedOperation = pendingInvestigationSchema?.name?.takeIf { name -> candidates.any { it.name == name } } ?: healthCatalog?.focusedOperation(candidates),
            owedOperation = owedSchema?.name
        )

        val available = try {
            fit(replayTokens)
        } catch (capacity: GitHubToolContextBudgetException) {
            // Exact saved-page delivery is indivisible. Ordinary replay may be
            // reprojected once, with the same protected call/result identities.
            val target = capacity.replayReplanTarget(replayTokens, admittedReplayLimit)
                ?.takeIf { limits.githubTask && owedSchema == null && pendingSavedPages.isEmpty() && savedPageReserve == 0 && restoredCalls.isEmpty() }
            if (target == null) {
                emit(AgentRunEvent.Provider(capacity.providerFailure()))
                return@with null
            }
            val compacted = prepareReplay(exchanges, target, limits.maxReplayResultTokens, consumedCallIds, deliveredResultDigests)
            if (compacted.compactedTokens > target || compacted.compactedTokens.toLong() >= replayTokens) {
                emit(AgentRunEvent.Provider(capacity.providerFailure()))
                return@with null
            }
            val replanned = try {
                fit(compacted.compactedTokens.toLong())
            } catch (stillTooLarge: GitHubToolContextBudgetException) {
                emit(AgentRunEvent.Provider(stillTooLarge.providerFailure()))
                return@with null
            }
            replayTokens = compacted.compactedTokens.toLong()
            admittedReplayLimit = target
            emit(AgentRunEvent.Notice("Compacted optional replay to admit the required GitHub action; protected evidence and the response reserve remain intact.", persistent = false))
            replanned
        }
        val fitted = retrySchemaNames?.let { names -> available.filter { it.name in names || it.name == owedSchema?.name } } ?: available
        ToolWireOrder.stabilize(lastRoundDefinitions, afterRepeatedGitHubDiscovery(fitted, unproductiveDiscoveryRounds >= 2)).also { lastRoundDefinitions = it }
    }

    private fun resolveRoundCalls(
        calls: List<ProviderEvent.ToolCall>,
        restoringBatch: Boolean,
        exchanges: List<AgentToolExchange>,
        executableToolByName: Map<String, AgentTool>,
        savedResultRecovery: GitHubReplayRecovery.State?,
        explicitSavedReread: Boolean
    ): List<ProviderEvent.ToolCall> = calls.map { call ->
        // Stamp live calls at the trusted routing boundary; restored journals retain their identity.
        val identified = if (restoringBatch) call else call.captureProviderInvocation()
        val resolved = resolveGitHubReadAlias(GitHubRecoveryCalls.resolve(identified, exchanges, executableToolByName), executableToolByName.keys)
        val canonical = resolved.copy(arguments = dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(resolved.name, resolved.arguments))
        if (restoringBatch) {
            canonical
        } else {
            val repaired = GitHubRecoveryCalls.repairSourceRead(canonical, executableToolByName[canonical.name])
            savedResultRecovery?.advanceSavedRead(repaired, executableToolByName[repaired.name]?.definition, repairRepeatedProviderRead = !explicitSavedReread) ?: repaired
        }
    }

    /** Keep batch dispatch and its ordered state updates out of the loop's DEX method. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.executeToolRound(
        session: AgentProviderSession,
        calls: List<ProviderEvent.ToolCall>,
        toolByName: Map<String, AgentTool>,
        roundDefinitions: List<AgentToolDefinition>,
        restoringBatch: Boolean,
        exchanges: MutableList<AgentToolExchange>,
        state: LoopState,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        executionToolCallLimit: Int,
        automaticRecovery: GitHubReplayRecovery.State?,
        ciInvestigation: GitHubCiInvestigationRecovery,
        admittedReplayLimit: Int,
        completedOperations: MutableSet<String>
    ): Boolean {
        with(state) {
            val roundLimitReached = limits.maxRounds < Int.MAX_VALUE && rounds >= limits.maxRounds

            val remainingCalls = if (executionToolCallLimit == Int.MAX_VALUE) {
                calls.size
            } else {
                ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount)
            }
            val completed = processToolCalls(
                calls, toolByName, executableToolByName, exposedDefinitions, roundDefinitions, restoringBatch, exchanges, dynamicTools, selectDefinitions,
                initialSchemaTokens, replayTokens, toolCallsByName, repeatAdmissionHistory, consecutiveToolFailures, blockedReadScopes,
                remainingCalls, toolCallCount, restoredDispatched, restoredRetained, restoredCompleted, roundLimitReached, finalResponseRequested,
                retriedWithoutTools, executionToolCallLimit, suppressedReadRounds, unproductiveDiscoveryRounds, unknownOutcomes, retainedUnknownOutcome, automaticRecovery, ciInvestigation, investigation,
                admittedReplayLimit, consumedCallIds, deliveredResultDigests
            ) { fresh -> completeFromReceipts(session, exchanges + fresh, state, fresh) } ?: return false
            exchanges.lastOrNull()?.let { recordCompletedGitHubOperations(it, completedOperations) }
            executableToolByName = completed.tools
            exposedDefinitions = completed.definitions
            if (pendingIssueRead != null && calls.any { it.callId == pendingIssueRead?.callId }) {
                pendingIssueRead = null
                pendingInvestigationSchema = null
            }
            pendingInvestigationSchema?.let { required ->
                val latest = exchanges.lastOrNull()
                if (latest?.calls.orEmpty().any { call ->
                        call.name == required.name &&
                            GitHubRoundPolicy.recoverySelector(call.name, call.arguments).isNotEmpty() &&
                            ToolArgumentValidator.errors(call.arguments, required.inputSchema).isEmpty() &&
                            latest?.results.orEmpty().any { it.callId == call.callId && it.dispatched }
                    }
                ) {
                    pendingInvestigationSchema = null
                }
            }
            toolCallCount = completed.toolCallCount
            restoredDispatched = emptySet()
            restoredRetained = emptySet()
            restoredCompleted = emptyMap()
            toolMayHaveExecuted = toolMayHaveExecuted || completed.executedAny
            suppressedReadRounds = completed.suppressedReadRounds
            replayTokens = completed.batch.replayTokens
            unproductiveDiscoveryRounds = completed.batch.discoveryRounds
            finalResponseRequested = completed.batch.finalResponseRequested
            finalResponseReason = finalResponseReason ?: completed.batch.finalResponseReason
            val exhaustedReadPath = finalResponseRequested &&
                finalResponseReason in setOf(
                    GitHubIntegrationFinalization.Reason.UNAVAILABLE_CALLS,
                    GitHubIntegrationFinalization.Reason.REPEATED_READS,
                    GitHubIntegrationFinalization.Reason.DISCOVERY_STALLED
                )
            if (exhaustedReadPath && deferKnownTransport(session, state, exchanges, executionToolCallLimit)) return false
            unsuccessfulGitHubRounds = if (limits.githubTask && !completed.batch.hasSuccessfulResult && !investigation.partialPageAdvanced) unsuccessfulGitHubRounds + 1 else 0
            val localRefusals = exchanges.lastOrNull()?.results.orEmpty()
            localRefusalRounds = if (issueRemediation &&
                unsuccessfulGitHubRounds > 0 &&
                localRefusals.isNotEmpty() &&
                localRefusals.all { it.isError && !it.dispatched && it.errorCode in localRepairErrors }
            ) {
                localRefusalRounds + 1
            } else {
                0
            }
            // Local admission refusals do not establish a physical transport failure.
            // Keep the separate no-progress bound so repeated rejected calls still stop.
            consecutiveGitHubDispatchFailures = if (unsuccessfulGitHubRounds > 0 && exchanges.lastOrNull()?.results.orEmpty().any(::countsTowardToolFailureCircuit)) consecutiveGitHubDispatchFailures + 1 else 0
            if (completed.executedAny && exchanges.lastOrNull()?.results?.any { !it.isError && !it.sharedResult } == true) {
                // Transport recovery is consecutive-outage state. A new successful
                // operation is a progress boundary, not another retry of that outage.
                recoveryState.githubRecoveries = 0
            }
            val stalled = completed.batch.investigationStall
            if ((unsuccessfulGitHubRounds >= 3 || stalled != null) && !finalResponseRequested && limits.combined?.requested?.singlePass != true) {
                // A verified local expiration can be the very result that trips this guard.
                // Keep one execution opportunity for the exact native restart; the next
                // round still applies current schema, authority, and resource admission.
                val observedLimit = if (limits.combined == null) limits.maxObservedToolCalls.coerceAtLeast(1) else limits.maxObservedToolCalls.coerceAtLeast(0)
                val mayReplan = !session.handlesToolsInternally && !retainedUnknownOutcome && unknownOutcomes.isEmpty()
                val mayRead = mayReplan &&
                    !roundLimitReached &&
                    observedToolCalls < observedLimit &&
                    ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0
                if (automaticRecovery != null && mayRead) {
                    val restart = GitHubReplayRecovery.nextExpiredCheckpointRead(exchanges, exposedDefinitions.filter { it.name in executableToolByName }, automaticRecovery)
                    if (investigation.claimExpiredRestartGrace(restart)) {
                        emit(AgentRunEvent.Notice("A verified GitHub pagination checkpoint expired. Preserving one bounded recovery opportunity before finalization.", persistent = false))
                        return true
                    }
                }
                // Native conformance owns a durable operation ledger. A global
                // failure streak is not evidence that an unattempted, authorized
                // operation is unavailable. Preserve one round per exact fresh
                // recipe; no mutation or exhausted/repeated read receives grace.
                val recoverIssue = localRefusalRounds >= 3 && !session.handlesToolResultRecovery && limits.combined == null
                val checklistEligible = limits.githubTask && (session.handlesToolResultRecovery || recoverIssue) && mayRead
                if (checklistEligible) {
                    if (admitFreshChecklistAction(session, exchanges, state, dynamicTools, roundDefinitions, observedLimit, executionToolCallLimit, recoverIssue)) {
                        localRefusalRounds = 0
                        unsuccessfulGitHubRounds = 0
                        consecutiveGitHubDispatchFailures = 0
                        emit(AgentRunEvent.Notice("An authorized GitHub read remains. Continuing the saved checklist within its remaining budget.", persistent = false))
                        return true
                    }
                }
                val replan = if (automaticRecovery != null && mayReplan) {
                    val authorized = investigationTools(state, dynamicTools())
                    resumeGitHubInvestigation(investigation, ciInvestigation, authorized.map { it.definition }, exchanges, consumedCallIds) { definition, action ->
                        authorized.firstOrNull { it.definition.name == definition.name }?.let { admitInvestigationAction(state, it, action) } == true
                    }
                } else {
                    null
                } ?: if (stalled != null && mayRead) pauseStalledTools(state, exchanges, consumedCallIds) else null
                if (replan != null) {
                    unsuccessfulGitHubRounds = 0
                    consecutiveGitHubDispatchFailures = 0
                    emit(AgentRunEvent.Notice(replan, persistent = false))
                } else {
                    // Exhaust independent work before parking a transient outage.
                    // The session owns the verified durable read checkpoint; a
                    // wait does not finish it or authorize replay of a mutation.
                    if (deferKnownTransport(session, state, exchanges, executionToolCallLimit)) return false
                    finalResponseRequested = true
                    // Record only routes actually evaluated. A skipped route is
                    // not proof that a remote operation failed or was attempted.
                    stallRecovery = buildJsonObject {
                        put("expired_cursor_checked", automaticRecovery != null && mayRead)
                        put("independent_read_checked", checklistEligible)
                        put("investigation_replan_checked", automaticRecovery != null && mayReplan)
                        put("transport_deferral_checked", true)
                        put("reconciliation_pending", retainedUnknownOutcome || unknownOutcomes.isNotEmpty())
                        put("read_budget_available", !roundLimitReached && observedToolCalls < observedLimit && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0)
                    }
                    finalResponseReason = if (consecutiveGitHubDispatchFailures >= 3) GitHubIntegrationFinalization.Reason.CONSECUTIVE_OPERATION_FAILURES else GitHubIntegrationFinalization.Reason.NO_PROGRESS
                    exposedDefinitions = emptyList()
                    executableToolByName = emptyMap()
                    instructFinalResponse(exchanges, consumedCallIds)
                    emit(AgentRunEvent.Notice(stalled ?: if (consecutiveGitHubDispatchFailures >= 3) "GitHub operations failed for three consecutive dispatched rounds. Finishing with saved results and the remaining blockers." else "GitHub execution made no admissible progress. Finishing with saved results and the remaining blockers.", persistent = false))
                }
            }
        }
        return true
    }

    /**
     * A read may have fallen out of the projected schema window while its exact
     * page was pending. Ask the checklist against current executable contracts,
     * then pin that one read for the next fit. An already consumed discovery
     * request is not a reason to abandon a different page of the same action.
     */
    private suspend fun admitFreshChecklistAction(
        session: AgentProviderSession,
        exchanges: List<AgentToolExchange>,
        state: LoopState,
        dynamicTools: () -> List<AgentTool>,
        roundDefinitions: List<AgentToolDefinition>,
        observedLimit: Int,
        executionToolCallLimit: Int,
        recoverIssue: Boolean
    ): Boolean = with(state) {
        val objective = kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]
        val dynamic = if (healthCatalog != null) dynamicTools() else emptyList()
        val contracts = investigationTools(state, dynamic).filter { tool ->
            objective?.permits(tool.definition) != false &&
                (toolCallsByName[tool.definition.name] ?: 0) < limits.maxToolCalls
        }
        val independent = session.independentRecoveryAction(contracts.map { it.definition }, exchanges) ?: return@with false
        if (recoverIssue && !dev.chungjungsoo.gptmobile.data.github.GitHubReadFrontier.observation(independent)) return@with false
        val name = independent.name
        val args = independent.arguments
        val tool = contracts.singleOrNull { it.definition.name == name } ?: return@with false
        if (failureScope(independent) in blockedReadScopes ||
            exchanges.any { exchange -> exchange.calls.any { it.callId == independent.callId || it.name == name && it.arguments == args } } ||
            ToolArgumentValidator.errors(args, tool.definition.inputSchema).isNotEmpty() ||
            dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isBranchSelection(name, args)
        ) {
            return@with false
        }
        if (name == ProgressiveToolCatalog.NAME) {
            if (name !in executableToolByName ||
                unproductiveDiscoveryRounds >= 2 ||
                observedLimit - observedToolCalls < 2 ||
                limits.maxRounds - rounds < 2 ||
                ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) < 2
            ) {
                return@with false
            }
        } else {
            if (!dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, args)) return@with false
            val alreadyOffered = name in executableToolByName &&
                roundDefinitions.any {
                    it.name == name && it.modelVisible && ToolArgumentValidator.errors(args, it.inputSchema).isEmpty()
                }
            if (!alreadyOffered) {
                val action = GitHubRoundPolicy.recoverySelector(name, args)
                val projected = GitHubActionSchema.project(tool.definition, action) ?: return@with false
                if (ToolArgumentValidator.errors(args, projected.inputSchema).isNotEmpty() || !admitInvestigationAction(state, tool, action)) return@with false
            }
        }
        val granted = nativeRecoveryGrants.claim(independent, toolCallsByName.entries.sumOf { (tool, count) -> if (tool == ProgressiveToolCatalog.NAME) 0 else count })
        if (granted && recoverIssue) pendingIssueRead = independent
        granted
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.deferKnownTransport(
        session: AgentProviderSession,
        state: LoopState,
        exchanges: List<AgentToolExchange>,
        executionToolCallLimit: Int
    ): Boolean {
        if (!limits.githubTask ||
            limits.combined != null ||
            session.handlesToolsInternally ||
            state.retainedUnknownOutcome ||
            state.unknownOutcomes.isNotEmpty() ||
            state.rounds >= limits.maxRounds ||
            ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, state.toolCallCount) <= 0 ||
            state.admittedReplayLimit < dev.chungjungsoo.gptmobile.data.context.ReplayAllowance.MINIMUM_TOOL_REPLAY ||
            exchanges.lastOrNull()?.results.orEmpty().any {
                it.toolCallBudgetExhausted ||
                    it.exhaustsRunOutputBudget(state.executableToolByName.values.any { tool -> tool.definition.modelVisible && tool.hasIndependentSourceAllowance }) ||
                    it.combinedWorkBudgetExhausted ||
                    it.errorCode == "GITHUB_USER_STOP"
            }
        ) {
            return false
        }
        val deferred = session.deferTransportRecovery(exchanges) ?: return false
        deferred.collect { event ->
            check(event !is ProviderEvent.ToolCall && event !is ProviderEvent.ToolResult && event !is ProviderEvent.Completed) {
                "Transport deferral cannot dispatch or finish a task"
            }
            emit(AgentRunEvent.Provider(event))
        }
        return true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.completeFromReceipts(
        session: AgentProviderSession,
        exchanges: List<AgentToolExchange>,
        state: LoopState,
        freshExchange: AgentToolExchange? = null
    ): Boolean {
        // This batch has not yet recorded its finalResponseReason. A stop from
        // an older, separately resumed run remains history, not a fresh stop.
        if (!limits.githubTask ||
            verificationOnlyRequested ||
            state.intelligenceRequest != null ||
            state.intelligenceControl?.snapshot()?.pending != null ||
            state.finalResponseReason == GitHubIntegrationFinalization.Reason.USER_STOP ||
            freshExchange?.results.orEmpty().any { it.errorCode == "GITHUB_USER_STOP" } ||
            state.restoredCalls.isNotEmpty() ||
            state.retainedUnknownOutcome ||
            state.unknownOutcomes.isNotEmpty()
        ) {
            return false
        }
        val response = session.completeFromReceipts(exchanges) ?: return false
        response.collect { event ->
            check(event !is ProviderEvent.ToolCall && event !is ProviderEvent.ToolResult) { "Receipt completion cannot dispatch operations" }
            if (event is ProviderEvent.Completed) checkpoint?.finish()
            emit(AgentRunEvent.Provider(event))
        }
        return true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.replanRejectedPayload(
        round: RoundResult,
        state: LoopState,
        exchanges: List<AgentToolExchange>,
        admittedReplayLimit: Int,
        definitions: List<AgentToolDefinition>,
        initialSchemaTokens: Long
    ): Int? {
        val admission = round.failureDetails ?: return null
        if (state.retainedUnknownOutcome ||
            state.unknownOutcomes.isNotEmpty() ||
            round.textEmitted ||
            round.calls.isNotEmpty() ||
            admission["logical_continuation_allowed"] == JsonPrimitive(false) ||
            admission["requires_reconciliation"] == JsonPrimitive(true) ||
            round.providerLimit != null ||
            round.taskOutcome in setOf("BLOCKED", "CONFIGURATION_INVALIDATED", "WAITING_FOR_APPROVAL")
        ) {
            return null
        }
        if (admission["http_status"] != JsonPrimitive(413) && round.errorCode != RequestByteBudget.CODE) return null
        if (kotlinx.coroutines.currentCoroutineContext()[RequestByteBudgetScope]?.consumeReplan(admission) != true) return null
        val joint = RequestByteBudget.jointTarget(admission, minOf(state.replayTokens, admittedReplayLimit.toLong()), definitions.sumOf { providerSchemaTokens(it, limits.githubMode) })
        if (joint != null) {
            val compacted = prepareReplay(exchanges, joint.replayTokens, limits.maxReplayResultTokens, state.consumedCallIds, state.deliveredResultDigests)
            val narrower = narrowerSchemaWindow(definitions, admission, initialSchemaTokens, compacted.compactedTokens.toLong(), joint.schemaTokens)
            if (narrower != null && compacted.compactedTokens <= joint.replayTokens && compacted.compactedTokens.toLong() < state.replayTokens) {
                state.retrySchemaNames = narrower
                state.replayTokens = compacted.compactedTokens.toLong()
                emit(AgentRunEvent.Notice("Reduced tool descriptions and replay together to fit the provider's measured request limit.", persistent = false))
                return joint.replayTokens
            }
        }
        val target = RequestByteBudget.replayTarget(admission, state.replayTokens, admittedReplayLimit)
        if (target != null) {
            val fit = prepareReplay(exchanges, target, limits.maxReplayResultTokens, state.consumedCallIds, state.deliveredResultDigests)
            if (fit.compactedTokens <= target && fit.compactedTokens.toLong() < state.replayTokens) {
                state.replayTokens = fit.compactedTokens.toLong()
                emit(AgentRunEvent.Notice("The provider's request-size limit was reached. I have retained the findings and am reducing the tool-result replay before continuing.", persistent = false))
                return target
            }
        }
        state.retrySchemaNames = narrowerSchemaWindow(definitions, admission, initialSchemaTokens, state.replayTokens) ?: return null
        emit(AgentRunEvent.Notice("The provider rejected this request's size. Retained findings and the selected action are preserved while I send fewer optional tool descriptions.", persistent = false))
        return admittedReplayLimit
    }

    /** Defer optional schemas for the rejected model round. Discovery may still select every authorized operation. */
    private fun narrowerSchemaWindow(definitions: List<AgentToolDefinition>, admission: JsonObject?, initialSchemaTokens: Long, replayTokens: Long, targetOverride: Int? = null): Set<String>? {
        if (definitions.none { it.name == ProgressiveToolCatalog.NAME }) return null
        val current = definitions.sumOf { providerSchemaTokens(it, limits.githubMode) }
        val target = targetOverride ?: RequestByteBudget.schemaTarget(admission, current) ?: return null
        val focused = healthCatalog?.focusedOperation(definitions)
        val selected = try {
            fitProviderToolSchemas(definitions, limits, initialSchemaTokens, replayTokens, target, focusedOperation = focused)
        } catch (_: GitHubToolContextBudgetException) {
            return null
        }
        return selected.mapTo(linkedSetOf()) { it.name }.takeIf { (ProgressiveToolCatalog.NAME in it || focused in it) && it.size < definitions.size }
    }

    /** Verification can read settled receipts, but cannot advance the saved execution journal. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.verifyRetainedResults(
        session: AgentProviderSession,
        toolByName: Map<String, AgentTool>,
        recovery: ToolBatchRecoverySnapshot?,
        exchanges: MutableList<AgentToolExchange>
    ) {
        val retainedUnknownOutcome = hasRetainedUnknownOutcome(recovery, toolByName)
        val state = LoopState(emptyMap(), emptyList(), 0, recovery?.dispatchedCount ?: 0, false, false, recovery, retainedUnknownOutcome, diagnosticRunId, limits.githubTaskRequest.orEmpty())
        if (!restoreCompletedExchanges(recovery, toolByName, exchanges, state)) return
        if (recovery?.unsettledCalls.orEmpty().isNotEmpty()) {
            emit(
                AgentRunEvent.Provider(
                    verificationOnlyFailure(
                        "A saved operation has an unresolved outcome. Reconcile it before verifying completion; no operation was dispatched again.",
                        true
                    )
                )
            )
            return
        }
        // A queued batch, saved-result continuation, CI investigation, or provider
        // tool request is execution work. None may precede the verifier's guard.
        val round = collectRound(
            session,
            emptyList(),
            exchanges,
            0,
            false,
            emptySet(),
            state.consumedCallIds,
            state.deliveredResultDigests,
            retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty(),
            state.unknownOutcomes,
            savedPageReading = state.savedPageReading
        )
        if (round.failure != null) {
            emit(
                AgentRunEvent.Provider(
                    ProviderEvent.Failed(
                        round.failure,
                        errorCode = round.errorCode,
                        progressDeadline = round.progressDeadline,
                        transportComplete = round.failureTransportComplete,
                        providerLimit = round.providerLimit,
                        taskOutcome = round.taskOutcome,
                        failureDetails = round.failureDetails,
                        invocationId = round.invocationId
                    )
                )
            )
        } else if (round.completed && round.textEmitted) {
            ToolReconciliationEvidence.completionFailure(retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty(), state.unknownOutcomes.values, transportComplete = true, answerPresent = true)?.let { failure ->
                emit(AgentRunEvent.Provider(failure))
                return
            }
            // Completion belongs to verification only. Pending operations and
            // their original call grouping remain available for reconciliation.
            emit(AgentRunEvent.Provider(ProviderEvent.Completed))
        } else {
            emit(
                AgentRunEvent.Provider(
                    verificationOnlyFailure(
                        "Verification returned no final answer. Saved evidence and unfinished operations remain retained; no tool work was started.",
                        retainedUnknownOutcome || state.unknownOutcomes.isNotEmpty()
                    )
                )
            )
        }
    }

    private fun verificationOnlyFailure(message: String, hasUnknownOutcome: Boolean): ProviderEvent.Failed = ProviderEvent.Failed(
        message,
        errorCode = "GITHUB_TASK_INCOMPLETE",
        taskOutcome = "BLOCKED",
        failureDetails = buildJsonObject {
            put("failed_stage", "verification")
            put("dispatched", false)
            put("resume_allowed", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
            if (hasUnknownOutcome) put("requires_reconciliation", true)
        }
    )

    /** Catalog visibility is a context choice; it is not the inventory of authorized executable reads. */
    private fun investigationTools(state: LoopState, dynamic: List<AgentTool>): List<AgentTool> =
        (state.executableToolByName.values + dynamic).groupBy { it.definition.name }.values.mapNotNull { aliases ->
            val first = aliases.first()
            first.takeIf {
                it.definition.modelVisible &&
                    aliases.all { alias -> alias.definition == first.definition } &&
                    (state.consecutiveToolFailures[it.definition.name] ?: 0) < 2
            }
        }

    private fun admitInvestigationAction(state: LoopState, tool: AgentTool, action: String): Boolean {
        val projected = if (healthCatalog != null) {
            healthCatalog.admitRecoveryAction(tool.definition, action)
        } else {
            GitHubActionSchema.project(tool.definition, action)
        } ?: return false
        // Hard provider-context fitting still occurs before either a model turn or
        // automatic dispatch. This preserves the chosen contract, never a grant.
        state.executableToolByName = state.executableToolByName + (tool.definition.name to tool)
        state.exposedDefinitions = (state.exposedDefinitions + tool.definition).distinctBy { it.name }
        state.pendingInvestigationSchema = projected
        return true
    }

    private fun resumeGitHubInvestigation(
        progress: GitHubInvestigationProgress,
        ci: GitHubCiInvestigationRecovery,
        tools: List<AgentToolDefinition>,
        exchanges: MutableList<AgentToolExchange>,
        consumedCallIds: MutableSet<String>,
        admit: (AgentToolDefinition, String) -> Boolean
    ): String? {
        val instruction = if (ci.activate(tools) { call ->
                tools.firstOrNull { it.name == call.name }?.let { admit(it, (call.arguments["action"] as? JsonPrimitive)?.content.orEmpty()) } == true
            }
        ) {
            progress.resume()
            "Repeated workflow discovery did not inspect executed CI. Continue the accepted diagnosis with bounded, revision-pinned runs, observed run attempts, failed jobs and log ranges. Existing authorization and task budgets still apply. Retain unavailable observations and do not claim unexecuted tests passed."
        } else {
            progress.replan(exchanges, tools, admit) ?: return null
        }
        val last = exchanges.lastOrNull() ?: return null
        val result = last.results.lastOrNull() ?: return null
        exchanges[exchanges.lastIndex] = last.copy(results = last.results.dropLast(1) + appendInstruction(result, instruction))
        consumedCallIds.remove(result.callId)
        return "The investigation stalled on repeated reads. Continuing with remaining authorized observations."
    }

    /**
     * A stall says that some tools stopped helping, not that all of them did. Pause those once and let the model
     * use the rest. The same guard still ends the task if the remaining tools add nothing either.
     */
    private fun pauseStalledTools(state: LoopState, exchanges: MutableList<AgentToolExchange>, consumedCallIds: MutableSet<String>): String? = with(state) {
        if (pausedTools.isNotEmpty() || pendingIssueRead != null) return@with null
        val stalled = exchanges.takeLast(STALLED_ROUNDS).flatMap { it.calls }.mapTo(linkedSetOf()) { it.name }
        val remaining = exposedDefinitions.filter { it.modelVisible && it.name in executableToolByName && it.name !in stalled && ProgressiveToolCatalog.isGitHubTool(it) }
        val last = exchanges.lastOrNull()
        val result = last?.results?.lastOrNull()
        if (stalled.isEmpty() || remaining.isEmpty() || result == null) return@with null
        pausedTools = stalled
        // The earlier replan pinned one action. The model did not use it, so every remaining tool is offered in full.
        pendingInvestigationSchema = null
        investigation.resume()
        val instruction = "Paused for the rest of this task, because the last $STALLED_ROUNDS rounds added nothing new: ${stalled.joinToString()}. " +
            "GitHub is still connected and these tools still work: ${remaining.joinToString { it.name }}. " +
            "Use them for what is still missing, or answer with the saved results and name what is missing."
        exchanges[exchanges.lastIndex] = last.copy(results = last.results.dropLast(1) + appendInstruction(result, instruction))
        consumedCallIds.remove(result.callId)
        "The last steps added nothing new. Continuing with the other GitHub tools."
    }

    private data class AutomaticRead(val call: ProviderEvent.ToolCall, val notice: String)

    private fun sessionPreflightRequired(exchanges: List<AgentToolExchange>): Boolean {
        val request = limits.githubTaskRequest ?: return false
        return limits.githubTask &&
            limits.githubMode &&
            limits.combined == null &&
            dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.onlyLocalCatalogHistory(exchanges) &&
            IntelligenceIntent.from(request, selectedRepository = true).repository &&
            !dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.reportOnly(request) &&
            !dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.integration(request) &&
            dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.intent(request) == null
    }

    /** Deliver each admitted saved page before another automatic planner can displace it. */
    private fun nextAutomaticRead(
        session: AgentProviderSession,
        exchanges: List<AgentToolExchange>,
        definitions: List<AgentToolDefinition>,
        state: LoopState,
        ciInvestigation: GitHubCiInvestigationRecovery,
        replayLimit: Int,
        executionToolCallLimit: Int,
        observedLimit: Int,
        pendingSavedPages: Map<String, String?>,
        reopenAvailable: Boolean = false,
        sessionActionRequired: Boolean = false,
        sourcePageBudget: Int? = null
    ): AutomaticRead? {
        return with(state) {
            if (session.handlesToolResultRecovery ||
                finalResponseRequested ||
                restoredCalls.isNotEmpty() ||
                observedToolCalls >= observedLimit ||
                reopenAvailable &&
                pendingSavedPages.isEmpty()
            ) {
                return null
            }
            val remoteAllowed = !session.handlesToolsInternally && !retainedUnknownOutcome && unknownOutcomes.isEmpty() && limits.combined?.requested?.singlePass != true
            if (pendingSavedPages.isNotEmpty()) {
                if (!remoteAllowed || ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) <= 0) return null
                val pageBudget = minOf(replayLimit, limits.maxRetainedEvidenceTokens.coerceIn(1024, 262_144), sourcePageBudget ?: Int.MAX_VALUE)
                if (!reopenAvailable) {
                    SavedPageReading.nextBatchRead(exchanges, pendingSavedPages, definitions.filter { it.name in executableToolByName }, savedResultRecovery, pageBudget, limits.maxToolOutputBytes)?.let {
                        return AutomaticRead(it, "Collecting the next exact saved fragment for one bounded evidence update.")
                    }
                }
                val restore = savedResultRecovery.restoreMissingPage(pendingSavedPages, exchanges, definitions.filter { it.name in executableToolByName }, pageBudget, reopenAvailable)
                return restore?.let {
                    val status = when {
                        it.callId.startsWith("saved-result-consume-resize-") -> "Reading a smaller part of the saved page within the current context allowance."
                        "view_cursor" in it.arguments -> "Restoring the exact saved page from the authorized local view."
                        else -> "Reading the original file ranges at their pinned commit to recover the saved page."
                    }
                    AutomaticRead(it, status)
                }
            }
            // A local projection can fail repeatedly without contacting GitHub. Keep
            // owed pages first, then run the one verified, previously unattempted read.
            if (!sessionActionRequired && remoteAllowed && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0) {
                pendingIssueRead?.let { read ->
                    val tool = executableToolByName[read.name]
                    val contract = definitions.singleOrNull { it.name == read.name && it.modelVisible }
                    if (tool != null &&
                        contract != null &&
                        dev.chungjungsoo.gptmobile.data.github.GitHubReadFrontier.observation(read) &&
                        ToolArgumentValidator.admission(read.arguments, contract, tool.definition).second.isEmpty() &&
                        failureScope(read) !in blockedReadScopes &&
                        exchanges.none { exchange -> exchange.calls.any { it.callId == read.callId || it.name == read.name && it.arguments == read.arguments } }
                    ) {
                        return AutomaticRead(read, "Reading fresh evidence for the next unresolved issue.")
                    }
                    pendingIssueRead = null
                }
            }
            // Consume an already retained unread page before remote pagination or
            // further discovery can displace its source and spend another request.
            val executableDefinitions = definitions.filter { it.name in executableToolByName }
            if (limits.githubTask) {
                GitHubReplayRecovery.nextSavedRead(exchanges, executableDefinitions, minOf(limits.maxReplayResultTokens, replayLimit / 2), savedResultRecovery, replayLimit, limits.maxToolOutputBytes, replayPriorityCallIds())?.let {
                    return AutomaticRead(it, "Reading the saved GitHub result; the remote operation is not being repeated.")
                }
            }
            // The verified session owns its exact retained continuation. After
            // saved-page delivery, let its normal round apply fitting and current
            // authority instead of spending that allowance on a generic probe.
            if (sessionActionRequired) return null
            val exhaustiveSearch = limits.githubTask && dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation.requiresExhaustiveSearch(limits.githubTaskRequest.orEmpty())
            // A relevant job/log probe takes precedence over traversing more
            // workflow definitions. Saved page delivery above remains first.
            if (remoteAllowed && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0) {
                GitHubReplayRecovery.nextExpiredCheckpointRead(exchanges, executableDefinitions, savedResultRecovery)?.let {
                    return AutomaticRead(it, "Refreshing an expired GitHub traversal within its original authorized scope.")
                }
                ciInvestigation.nextCall(executableDefinitions)?.let {
                    return AutomaticRead(it, "Continuing CI diagnosis with the next revision-bound run, job or log observation.")
                }
                if (sessionPreflightRequired(exchanges)) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness.statusProbe(executableDefinitions, limits.githubTaskRequest.orEmpty())?.let {
                        return AutomaticRead(it, "Checking live access and the selected repository revision before dependent work.")
                    }
                }
            }
            val canResume = executableDefinitions.any {
                when (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name)) {
                    "github_ci", "github_pr", "github_context" -> true
                    "github_read" -> limits.githubTask
                    "github_search" -> exhaustiveSearch
                    else -> false
                }
            }
            if (remoteAllowed && canResume && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0) {
                val repairPages = !dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.integration(limits.githubTaskRequest.orEmpty())
                GitHubReplayRecovery.nextRemoteRead(exchanges, executableDefinitions, savedResultRecovery, allowSearchContinuation = exhaustiveSearch, searchTask = limits.githubTaskRequest, allowPageRecovery = repairPages)?.let {
                    return AutomaticRead(it, "Reading the exact next or missing source page from its retained continuation.")
                }
            }
            if (remoteAllowed && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0) {
                val recoveryDefinitions = definitions.filter {
                    it.name in executableToolByName &&
                        (it.name != ProgressiveToolCatalog.NAME || executableToolByName[it.name]?.argumentCatalog() != null)
                }
                CatalogMissRecovery.next(exchanges, recoveryDefinitions, catalogRecoveryAttempts)?.let {
                    return AutomaticRead(it, if (it.name == ProgressiveToolCatalog.NAME) "Applying a bounded local recovery lookup in the authorized tool catalog." else "Retrying the exact authorized read that was previously rejected before dispatch.")
                }
            }
            if (!limits.githubTask) return null
            if (remoteAllowed && !limits.githubTaskRequest.isNullOrBlank() && ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0) {
                PhoneIndexContinuation.next(exchanges, definitions.filter { it.name in executableToolByName })?.let {
                    return AutomaticRead(it, "Checking retained phone index progress at the selected revision.")
                }
            }
            null
        }
    }

    private val localRepairErrors = setOf("INVALID_ARGUMENTS", "SAVED_VIEW_PAGE_CAPACITY", "SAVED_QUERY_RECORD_TOO_LARGE")

    /** One execution's mutable state; keeping it together avoids coroutine spill growth. */
    private class LoopState(
        initialExecutableToolByName: Map<String, AgentTool>,
        initialExposedDefinitions: List<AgentToolDefinition>,
        initialRounds: Int,
        initialToolCallCount: Int,
        initialToolMayHaveExecuted: Boolean,
        initialRetriedWithoutTools: Boolean,
        recovery: ToolBatchRecoverySnapshot?,
        val retainedUnknownOutcome: Boolean,
        diagnosticRunId: String?,
        acceptedTask: String,
        recoveredInvestigationExchanges: List<AgentToolExchange> = emptyList(),
        savedPageRecoveryMemory: GitHubSavedPageRecoveryMemory? = null
    ) {
        var executableToolByName = initialExecutableToolByName
        var exposedDefinitions = initialExposedDefinitions
        val issueRemediation = acceptedTask.isNotBlank() && dev.chungjungsoo.gptmobile.data.github.GitHubIssueRemediation.requested(acceptedTask)
        var localRefusalRounds = 0
        var pendingIssueRead: ProviderEvent.ToolCall? = null
        var pendingInvestigationSchema: AgentToolDefinition? = null

        /** Tools whose last rounds added nothing. The others keep working until the task stalls again. */
        var pausedTools: Set<String> = emptySet()
        var lastRoundDefinitions: List<AgentToolDefinition> = emptyList()
        var rounds = initialRounds
        var toolCallCount = initialToolCallCount
        var toolMayHaveExecuted = initialToolMayHaveExecuted
        var retriedWithoutTools = initialRetriedWithoutTools
        val recoveryState = RoundRecoveryState()
        var emptyAnswerRecoveryAttempted = false
        var answerOnlySynthesis = false
        var finalResponseRequested = false
        var finalResponseReason: GitHubIntegrationFinalization.Reason? = null
        var stallRecovery: JsonObject? = null
        var roundLimitFinalizationAttempted = false
        var wrapUpNoticeEmitted = false
        var replayTokens = 0L
        var admittedReplayLimit = 0
        var capacityReplans = 0
        var priorCapacityReduction: UnsentCapacityReplan.Reduction? = null
        var retrySchemaNames: Set<String>? = null
        var observedToolCalls = 0
        var stormFinalizationAttempted = false
        var batchRepairAttempted = false
        var unproductiveDiscoveryRounds = 0
        var suppressedReadRounds = 0
        var unsuccessfulGitHubRounds = 0
        var consecutiveGitHubDispatchFailures = 0
        val nativeRecoveryGrants = dev.chungjungsoo.gptmobile.data.github.GitHubReadFrontier.Grants()
        val investigation = GitHubInvestigationProgress(acceptedTask)
        val explicitSavedReread = Regex("(?i)\\b(?:re-read|reread|read again|revisit|read.*again)\\b").containsMatchIn(acceptedTask)
        var finalizationToolRepairAttempted = false
        var intelligenceControl: IntelligenceRunControlScope? = null
        var intelligenceRequest: IntelligenceRunRequestScope? = null
        var intelligenceOriginalAnswer: RoundResult? = null
        var restoredCalls = recovery?.pending.orEmpty()
        var restoredDispatched = recovery?.pendingDispatchedIds.orEmpty()
        var restoredRetained = recovery?.pendingRetainedIds.orEmpty()
        var restoredCompleted = emptyMap<String, AgentToolResult>()
        val toolCallsByName = mutableMapOf<String, Int>()
        val repeatAdmissionHistory = ToolRepeatAdmissionHistory.forLoop(diagnosticRunId, recovery, initialToolCallCount)
        val consecutiveToolFailures = mutableMapOf<String, Int>()
        val blockedReadScopes = mutableSetOf<String>()
        val unknownOutcomes = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()
        val consumedCallIds = mutableSetOf<String>()
        val deliveredResultDigests = mutableMapOf<String, String>()
        var savedPageReading: JsonObject? = null
        var readingRecoveryPending: SavedPageReadingRecoveryNotice? = null
        val catalogRecoveryAttempts = CatalogMissRecovery.restoreAttempts(
            recoveredInvestigationExchanges + recovery?.completedExchanges.orEmpty() + listOfNotNull(recovery?.pendingCompletedExchange),
            recovery?.pending.orEmpty()
        )
        val savedResultRecovery = GitHubReplayRecovery.State(
            recovery?.completedExchanges.orEmpty().flatMap { it.calls } + recovery?.pending.orEmpty(),
            recovery?.completedExchanges.orEmpty().flatMap { it.results } + recovery?.pendingCompletedExchange?.results.orEmpty(),
            savedPageRecoveryMemory
        )
        init {
            investigation.restore(recoveredInvestigationExchanges + recovery?.completedExchanges.orEmpty())
            if (recovery != null) restoreReadingState(recovery)
        }

        fun restoreReadingState(recovery: ToolBatchRecoverySnapshot) {
            consumedCallIds.clear()
            consumedCallIds += recovery.consumedCallIds
            deliveredResultDigests.clear()
            deliveredResultDigests += recovery.deliveredResultDigests
            savedPageReading = recovery.savedPageReading
            readingRecoveryPending = recovery.savedPageReadingRecovery
            // Historical or quarantined notes are not a stateless request's context.
            // Re-admit retained full pages for reading without repeating their tools.
            // Durable consumption, dispatch charges and provider proof remain unchanged.
            // Admission-only/missing bodies still fail the ordinary pending-page guard.
            val restored = recovery.completedExchanges + listOfNotNull(recovery.pendingCompletedExchange)
            val withoutNotes = GitHubReplayRecovery.savedPageResultAllowances(restored, emptySet(), Int.MAX_VALUE, 512).keys - SavedPageReading.fingerprints(savedPageReading).keys
            consumedCallIds.removeAll(withoutNotes)
            deliveredResultDigests.keys.removeAll(withoutNotes)
        }
    }

    /** Deliver retained receipts before provider work without expanding the loop coroutine. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.restoreCompletedExchanges(
        recovery: ToolBatchRecoverySnapshot?,
        toolByName: Map<String, AgentTool>,
        exchanges: MutableList<AgentToolExchange>,
        state: LoopState
    ): Boolean {
        with(state) {
            val completed = recovery?.completedExchanges.orEmpty().filter { exchange -> exchange.calls.all { it.name in toolByName } }
            val pendingCompleted = recovery?.pendingCompletedExchange?.let { exchange ->
                val admittedCalls = exchange.calls.filter { it.name in toolByName }
                val admittedIds = admittedCalls.mapTo(hashSetOf()) { it.callId }
                admittedCalls.takeIf { it.isNotEmpty() }?.let {
                    AgentToolExchange(it, exchange.results.filter { result -> result.callId in admittedIds })
                }
            }
            val retained = completed + listOfNotNull(pendingCompleted)
            // Keep partial receipts in their original assistant call group.
            restoredCompleted = pendingCompleted?.results.orEmpty().associateBy { it.callId }
            if (limits.githubTask || verificationOnlyRequested) {
                if (retained.isEmpty()) return true
                // Restore current authorization/evidence once, before provider work.
                // Completion callbacks persist new work and must not replay here.
                var observedPair: Pair<ProviderEvent.ToolCall, AgentToolResult>? = null
                try {
                    if (onToolResultsRestored != null) {
                        onToolResultsRestored.invoke(retained)
                    } else {
                        for (exchange in retained) {
                            val results = exchange.results.associateBy { it.callId }
                            for (call in exchange.calls) {
                                val result = results.getValue(call.callId)
                                observedPair = call to result
                                onToolResult?.invoke(call, result)
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val observed = observedPair ?: (retained.first().calls.first() to retained.first().results.first())
                    val failure = ToolFailureMetadata.withAuthorityFailure(observed.second, error, "delivery") ?: throw error
                    observedPair?.let { emit(AgentRunEvent.ToolFinished(it.first, failure)) }
                    emit(AgentRunEvent.Provider(ToolFailureMetadata.authorityFailure(failure, retainedUnknownOutcome)))
                    return false
                }
                retained.forEach { exchange ->
                    val results = exchange.results.associateBy { it.callId }
                    for (call in exchange.calls) {
                        if (ToolReconciliationEvidence.requiresRestoredReconciliation(results.getValue(call.callId), replayableRead(call, toolByName[call.name]), call.name)) {
                            unknownOutcomes.putIfAbsent(call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments), ToolReconciliationEvidence.observation(call, results.getValue(call.callId)))
                        }
                    }
                }
                exchanges += completed
                emit(AgentRunEvent.ToolResultsRestored(retained.sumOf { it.results.size }))
                return true
            }
            // Restore all settled batches before model finalization, without executing them.
            // Full GitHub receipts are reloaded by call identity by the evidence observer.
            for (exchange in retained) {
                val results = exchange.results.associateBy { it.callId }
                for (call in exchange.calls) {
                    val result = results.getValue(call.callId)
                    val restored = try {
                        onToolResult?.invoke(call, result)
                        onToolResultCommitted?.invoke(call, result)
                        result
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        ToolFailureMetadata.withAuthorityFailure(result, error, "delivery") ?: throw error
                    }
                    // Replayed receipts remain visible as shared results, without a fresh dispatch.
                    emit(AgentRunEvent.ToolFinished(call, restored))
                    if (ToolReconciliationEvidence.requiresRestoredReconciliation(result, replayableRead(call, toolByName[call.name]), call.name)) {
                        unknownOutcomes.putIfAbsent(call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments), ToolReconciliationEvidence.observation(call, results.getValue(call.callId)))
                    }
                    if (restored !== result) {
                        emit(AgentRunEvent.Provider(ToolFailureMetadata.authorityFailure(restored, retainedUnknownOutcome || unknownOutcomes.isNotEmpty())))
                        return false
                    }
                }
                if (exchange !== pendingCompleted) exchanges += exchange
            }
        }
        return true
    }

    /** Deliberately withheld finalization schemas are not an authorization failure. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.publishIntegrationFinalization(
        session: AgentProviderSession,
        state: LoopState,
        executionToolCallLimit: Int,
        exchanges: List<AgentToolExchange>
    ): Boolean {
        if (!state.finalResponseRequested) return false
        val retainedExecutionEvidence = exchanges.any { exchange ->
            exchange.results.any { result -> result.dispatched }
        }
        val failure = GitHubIntegrationFinalization.failure(
            githubTask = limits.githubTask,
            combined = limits.combined != null,
            task = limits.githubTaskRequest,
            finalResponseRequested = state.finalResponseRequested,
            pendingCalls = state.restoredCalls.isNotEmpty(),
            reason = state.finalResponseReason,
            rounds = state.rounds,
            toolCalls = state.toolCallCount,
            roundLimit = limits.maxRounds,
            toolCallLimit = executionToolCallLimit,
            retainedExecutionEvidence = retainedExecutionEvidence
        ) ?: return false
        // The session's existing terminal publication rechecks authority and
        // uncertainty. It cannot acquire another schema or dispatch another call.
        val retained = state.stallRecovery?.let { checks ->
            failure.copy(failureDetails = JsonObject(failure.failureDetails.orEmpty() + ("stall_recovery" to checks)))
        } ?: failure
        session.retainedFailureResponse(retained).collect { event ->
            if (event is ProviderEvent.Completed && !verificationOnlyRequested) checkpoint?.finish()
            emit(AgentRunEvent.Provider(event))
        }
        return true
    }

    /** Apply the original call/round boundaries before the next provider request. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.prepareNextRound(
        session: AgentProviderSession,
        exchanges: List<AgentToolExchange>,
        state: LoopState,
        executionToolCallLimit: Int
    ): Boolean {
        with(state) {
            if (executionToolCallLimit < Int.MAX_VALUE && toolCallCount >= executionToolCallLimit && restoredCalls.isEmpty()) {
                exposedDefinitions = emptyList()
                executableToolByName = emptyMap()
                finalResponseReason = finalResponseReason ?: GitHubIntegrationFinalization.Reason.TOOL_CALL_LIMIT
                if (!finalResponseRequested) {
                    finalResponseRequested = true
                    val reserve = limits.finalResponseToolCallReserve.coerceAtLeast(0)
                    if (limits.maxToolCalls > 0) {
                        emit(
                            AgentRunEvent.Notice(
                                "Tool-call limit reached ($toolCallCount/$executionToolCallLimit executable calls; " +
                                    "${limits.maxToolCalls} configured, $reserve reserved). Generating a final response with completed results.",
                                persistent = true
                            )
                        )
                    }
                }
            } else if (ToolBudgetPolicy.shouldEmitWrapUpNotice(executionToolCallLimit, limits, toolCallCount, wrapUpNoticeEmitted)) {
                wrapUpNoticeEmitted = true
                val remainingAllowance = ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount)
                emit(
                    AgentRunEvent.Notice(
                        "Approaching tool limit ($toolCallCount/$executionToolCallLimit executable calls used; " +
                            "$remainingAllowance remaining; ${limits.maxToolCalls} configured).",
                        persistent = false
                    )
                )
            }
            if (limits.maxRounds < Int.MAX_VALUE && rounds >= limits.maxRounds) {
                if (!roundLimitFinalizationAttempted && rounds == limits.maxRounds) {
                    roundLimitFinalizationAttempted = true
                    finalResponseRequested = true
                    finalResponseReason = finalResponseReason ?: GitHubIntegrationFinalization.Reason.MODEL_TOOL_ROUND_LIMIT
                    exposedDefinitions = emptyList()
                    executableToolByName = emptyMap()
                    emit(AgentRunEvent.Notice(ROUND_LIMIT_FINAL_RESPONSE_NOTICE, persistent = false))
                } else {
                    finishFromRetained(
                        session,
                        ProviderEvent.Failed(
                            "Agent could not finalize after ${limits.maxRounds} model/tool rounds and its reserved synthesis attempt. Completed receipts remain retained.",
                            errorCode = "FINAL_RESPONSE_REQUIRED",
                            taskOutcome = "BLOCKED",
                            failureDetails = buildJsonObject {
                                put("failed_stage", "final_synthesis")
                                put("stop_reason", "MODEL_TOOL_ROUND_LIMIT")
                                put("rounds_used", rounds)
                                put("round_limit", limits.maxRounds)
                                put("tool_calls_used", toolCallCount)
                                put("tool_call_limit", executionToolCallLimit)
                                put("tool_calls_remaining", (executionToolCallLimit.toLong() - toolCallCount).coerceAtLeast(0))
                                put("next_action", "RESUME_SYNTHESIS_FROM_RETAINED_EVIDENCE")
                                put("dispatched", false)
                                put("retryable", false)
                            }
                        ),
                        exchanges.isNotEmpty()
                    )
                    return false
                }
            }
        }
        return true
    }

    private data class EmptyRoundRecovery(
        val definitions: List<AgentToolDefinition>,
        val emptyAnswerRecoveryAttempted: Boolean,
        val finalResponseRequested: Boolean,
        val roundAdjustment: Int = 0,
        val answerOnlySynthesis: Boolean = false
    )

    /** Keep empty-round recovery outside the main coroutine's DEX method budget. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverRoundWithoutCalls(
        session: AgentProviderSession,
        round: RoundResult,
        exchanges: MutableList<AgentToolExchange>,
        consumedCallIds: MutableSet<String>,
        definitions: List<AgentToolDefinition>,
        recoveryState: RoundRecoveryState,
        emptyAnswerRecoveryAttempted: Boolean,
        finalResponseRequested: Boolean,
        recoveryEligible: Boolean = false,
        hasUnknownOutcome: Boolean = false,
        unknownOperations: List<JsonObject> = emptyList()
    ): EmptyRoundRecovery? {
        if (round.completed) {
            ToolReconciliationEvidence.completionFailure(hasUnknownOutcome, unknownOperations, transportComplete = true, answerPresent = round.textEmitted)?.let { failure ->
                emit(AgentRunEvent.Provider(failure))
                return null
            }
        }
        // An admitted response repair must not stack another evidence-only correction.
        if (round.completed &&
            round.textEmitted &&
            round.evidenceCorrectionEligible &&
            limits.githubTask &&
            exchanges.isEmpty() &&
            definitions.isNotEmpty() &&
            limits.combined?.requested?.singlePass != true &&
            !recoveryState.protocolRecoveryAttempted &&
            !recoveryState.githubOutputRepairAttempted &&
            !emptyAnswerRecoveryAttempted &&
            !session.handlesToolsInternally &&
            !session.handlesToolResultRecovery &&
            !finalResponseRequested
        ) {
            val continued = definitions.map {
                it.copy(description = it.description + " The previous round answered before acquiring repository evidence. Use one relevant read operation now, then answer from its receipt.")
            }
            emit(AgentRunEvent.Notice("The GitHub answer had no repository evidence. Acquiring one bounded evidence round before finalizing.", persistent = false))
            return EmptyRoundRecovery(continued, true, false, -1)
        }
        if (round.completed && !round.textEmitted) {
            // Nothing has been read yet, so there is no saved result to answer from.
            // One more request with the same tools cannot repeat a completed action.
            if (limits.githubTask &&
                recoveryEligible &&
                exchanges.isEmpty() &&
                definitions.isNotEmpty() &&
                limits.combined?.requested?.singlePass != true &&
                !emptyAnswerRecoveryAttempted &&
                !session.handlesToolsInternally &&
                !finalResponseRequested
            ) {
                val continued = definitions.map {
                    it.copy(description = it.description + " The previous round was empty. Start the unfinished task with one relevant call, or return the verified final outcome.")
                }
                emit(AgentRunEvent.Notice("The provider returned an empty round before any GitHub work. Asking once more with the same tools.", persistent = false))
                return EmptyRoundRecovery(continued, true, false, -1)
            }
            // A normal stop on a fresh direct question can contain just a title,
            // whitespace or progress. Never apply this path to an evidence task,
            // an unbound run, an interrupted stream or another recovery attempt.
            val directReply = exchanges.isEmpty() &&
                definitions.isEmpty() &&
                round.cleanAnswerStop &&
                round.evidenceCorrectionEligible &&
                limits.taskObjective?.trigger == "PRIMARY" &&
                !limits.taskObjectiveRequest.isNullOrBlank() &&
                !limits.githubTask &&
                !limits.githubMode &&
                !limits.researchAcquisition &&
                !resumeToolBudget &&
                !session.hasPreparedSearchEvidence &&
                !recoveryState.roundRecoveryAttempted &&
                !recoveryState.protocolRecoveryAttempted
            val preparedReply = exchanges.isEmpty() &&
                session.hasPreparedSearchEvidence &&
                round.cleanAnswerStop &&
                round.evidenceCorrectionEligible &&
                !limits.githubTask &&
                !limits.githubMode &&
                !limits.researchAcquisition &&
                !verificationOnlyRequested &&
                !resumeToolBudget &&
                !recoveryState.roundRecoveryAttempted &&
                !recoveryState.protocolRecoveryAttempted
            if (recoveryEligible &&
                !emptyAnswerRecoveryAttempted &&
                !finalResponseRequested &&
                (directReply || preparedReply || exchanges.any { it.results.isNotEmpty() }) &&
                reserveAnswerSynthesis(session, directReply || preparedReply)
            ) {
                val notice = if (directReply) {
                    "The model finished without an answer. Requesting a direct reply once with tools disabled."
                } else {
                    "The model returned no visible answer. Generating one final answer from settled saved results with tools disabled."
                }
                emit(AgentRunEvent.Notice(notice, persistent = false))
                return EmptyRoundRecovery(emptyList(), true, true, answerOnlySynthesis = true)
            }
            val missingAnswer = ProviderEvent.Failed(
                "The model finished without a visible answer. Completed work and unfinished requirements remain available.",
                errorCode = "FINAL_RESPONSE_REQUIRED",
                transportComplete = true,
                taskOutcome = "PARTIAL",
                invocationId = round.invocationId,
                failureDetails = buildJsonObject {
                    put("failed_stage", "delivery")
                    put("reason_code", "NO_VISIBLE_ANSWER")
                    put("failure_origin", "APPLICATION")
                    put("request_replay_allowed", false)
                    put("retryable", false)
                }
            )
            finishFromRetained(session, missingAnswer, exchanges.isNotEmpty())
            return null
        }
        if (round.completed) {
            checkpoint?.finish()
            emit(AgentRunEvent.Provider(ProviderEvent.Completed))
        }
        return null
    }

    private class RoundRecoveryState {
        var roundRecoveryAttempted = false
        var protocolRecoveryAttempted = false
        var githubRecoveries = 0
        var githubOutputRepairAttempted = false
        var githubProtocolFinalizationAttempted = false
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.finishFromRetained(session: AgentProviderSession, failure: ProviderEvent.Failed, hasResults: Boolean) {
        if (limits.githubTask && hasResults) {
            session.retainedFailureResponse(failure).collect { event ->
                if (event is ProviderEvent.Completed && !verificationOnlyRequested) checkpoint?.finish()
                emit(AgentRunEvent.Provider(event))
            }
        } else {
            emit(AgentRunEvent.Provider(failure))
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.deliverExpiredTask(session: AgentProviderSession, check: GitHubExecutionLimits.DeadlineCheck) {
        // A diagnostic reply may complete, but it cannot finish the original
        // execution checkpoint or discard its outstanding cleanup obligations.
        session.retainedFailureResponse(GitHubExecutionLimits.expiredTaskFailure(check)).collect {
            emit(AgentRunEvent.Provider(it))
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.deliverTerminalFailure(session: AgentProviderSession, failure: ProviderEvent.Failed, noPendingCalls: Boolean, applicationReportEmitted: Boolean) {
        val reviewOrigin = failure.errorCode?.startsWith("GITHUB_REVIEW_") == true ||
            failure.failureDetails?.get("review_stage") in setOf(JsonPrimitive("answer_review"), JsonPrimitive("review_compatibility"))
        if (limits.githubTask && noPendingCalls && reviewOrigin && !applicationReportEmitted) {
            // A final review refusal publishes its saved explanation only when
            // this round has not already delivered an application report.
            // This callback cannot dispatch a model request or replay an operation.
            session.retainedFailureResponse(failure).collect { event ->
                if (event is ProviderEvent.Completed) checkpoint?.finish()
                emit(AgentRunEvent.Provider(event))
            }
        } else {
            emit(AgentRunEvent.Provider(failure))
        }
    }

    private data class RoundRecovery(val definitions: List<AgentToolDefinition>, val restoreRound: Boolean, val finalize: Boolean)

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverFailedRound(
        round: RoundResult,
        session: AgentProviderSession,
        definitions: List<AgentToolDefinition>,
        finalResponseRequested: Boolean,
        hasToolWork: Boolean,
        retainedUnknownOutcome: Boolean,
        unknownOperations: List<JsonObject>,
        state: RoundRecoveryState
    ): RoundRecovery? {
        val roundFailure = requireNotNull(round.failure)
        val unknownSignatureCount = unknownOperations.size
        val hasUnknownOutcome = retainedUnknownOutcome || unknownSignatureCount > 0
        fun unresolvedToolEvidence() = buildJsonObject {
            ToolReconciliationEvidence.summary(unknownOperations).forEach { (key, value) -> put(key, value) }
            put("recovery_observation", "RECONCILIATION_REQUIRED")
            put("pending_tool_receipt_state", "OUTCOMES_UNRESOLVED")
            put(
                "reconciliation_source",
                when {
                    retainedUnknownOutcome && unknownSignatureCount > 0 -> "SAVED_AND_TRACKED"
                    retainedUnknownOutcome -> "SAVED_UNSETTLED_CALL"
                    else -> "TRACKED_CALL_SIGNATURE"
                }
            )
            put("reconciliation_tracked_signature_count", unknownSignatureCount.coerceAtMost(1024))
            put("recovery_action", "RECONCILE_OUTCOME")
            put("request_replay_allowed", false)
            put("retryable", false)
            put("resume_allowed", false)
        }
        if (GatewayOutcomeRecovery.requiresReconciliation(roundFailure, round.errorCode)) {
            // Even a tool-free repair can reach a gateway with server tools enabled.
            // Leave the terminal delivery boundary to report the retained failure without another model request.
            deliverTerminalFailure(session, ProviderEvent.Failed(roundFailure, round.progressDeadline, GatewayOutcomeRecovery.ERROR_CODE, round.failureTransportComplete, round.providerLimit, round.taskOutcome, round.failureDetails, round.invocationId), round.calls.isEmpty(), round.applicationReportEmitted)
            return null
        }
        if (round.errorCode in ToolFailureMetadata.authorityInvalidationCodes || round.taskOutcome == "CONFIGURATION_INVALIDATED") {
            val details = if (hasUnknownOutcome) {
                JsonObject(
                    round.failureDetails.orEmpty() - "dispatched" + unresolvedToolEvidence() + kotlinx.serialization.json.buildJsonObject {
                        put("failed_stage", "tool_dispatch")
                        put("blocked_stage", round.failureDetails?.get("failed_stage") ?: JsonPrimitive("provider_admission"))
                        round.failureDetails?.get("dispatched")?.let { put("blocked_stage_dispatched", it) }
                        round.errorCode?.let { put("authority_invalidation_code", it) }
                        put("resume_required", true)
                        put("requires_reconciliation", true)
                    }
                )
            } else {
                round.failureDetails
            }
            emit(AgentRunEvent.Provider(ProviderEvent.Failed(roundFailure, round.progressDeadline, if (hasUnknownOutcome) "RECONCILIATION_REQUIRED" else round.errorCode, round.failureTransportComplete, round.providerLimit, if (hasUnknownOutcome) "PARTIAL" else "CONFIGURATION_INVALIDATED", details, round.invocationId)))
            return null
        }
        if (hasUnknownOutcome) {
            emit(
                AgentRunEvent.Provider(
                    ProviderEvent.Failed(
                        "RECONCILIATION_REQUIRED: Saved operations have uncertain outcomes" +
                            (if (unknownSignatureCount > 0) " ($unknownSignatureCount tracked)" else " (identity unavailable)") +
                            ". Inspect their receipts and remote state before continuing; the failed model request did not authorize repeating them.",
                        errorCode = "RECONCILIATION_REQUIRED",
                        taskOutcome = "PARTIAL",
                        failureDetails = JsonObject(
                            round.failureDetails.orEmpty() - "dispatched" + unresolvedToolEvidence() + kotlinx.serialization.json.buildJsonObject {
                                put("failed_stage", "tool_dispatch")
                                put("interrupted_provider_code", round.errorCode.orEmpty())
                                put("requires_reconciliation", true)
                                put("logical_continuation_allowed", false)
                            }
                        )
                    )
                )
            )
            return null
        }
        val typedFailure = ProviderEvent.Failed(roundFailure, round.progressDeadline, round.errorCode, round.failureTransportComplete, round.providerLimit, round.taskOutcome, round.failureDetails, round.invocationId)
        val continuationDelay = GitHubTaskRecovery.delayMillis(typedFailure, state.githubRecoveries, hasUnknownOutcome)
        val recoverableConnection = GitHubTaskRecovery.isConnectionUnavailable(typedFailure) && continuationDelay != null
        var exposedDefinitions = definitions
        var finalize = false
        if (round.failureDetails?.get("logical_continuation_allowed") == JsonPrimitive(false)) {
            // Saved-report publication does not start another model round. Keep
            // its receipt and acceptance delivery even when continuation is forbidden,
            // without publishing an application report already delivered by this round.
            if (limits.githubTask && round.calls.isEmpty() && !round.applicationReportEmitted) {
                session.retainedFailureResponse(typedFailure).collect { event ->
                    if (event is ProviderEvent.Completed) checkpoint?.finish()
                    emit(AgentRunEvent.Provider(event))
                }
            } else {
                emit(AgentRunEvent.Provider(typedFailure))
            }
            return null
        }
        if (round.providerLimit != null || round.taskOutcome in setOf("BLOCKED", "CONFIGURATION_INVALIDATED", "WAITING_FOR_APPROVAL") || round.errorCode == "WAITING_FOR_APPROVAL" || round.taskOutcome == "PARTIAL" && !recoverableConnection) {
            deliverTerminalFailure(session, typedFailure, round.calls.isEmpty(), round.applicationReportEmitted)
            return null
        }
        // A text-only route shows only its progress block before a tool decision, never an answer.
        val toolDecision = dev.chungjungsoo.gptmobile.data.agent.provider.ToolDecisionFailure.matches(round.errorCode, round.failureDetails)
        val protocolFailure = toolDecision ||
            round.errorCode?.startsWith("TOOL_PROTOCOL_") == true ||
            listOf(
                "Tool arguments were not valid JSON",
                "incomplete function call",
                "unparsed tool-call markup",
                "before completing the tool call"
            ).any { roundFailure.contains(it, ignoreCase = true) }
        if (protocolFailure) {
            if (limits.combined?.requested?.singlePass != true && !state.protocolRecoveryAttempted && (!round.textEmitted || limits.githubTask || toolDecision) && !session.handlesToolsInternally) {
                state.protocolRecoveryAttempted = true

                // A text-only route has no native frame. Its command is the documented JSON object.
                val repair = if (toolDecision) {
                    " Protocol repair: the previous command was not usable. Send exactly one command object with a listed tool name and valid JSON arguments."
                } else {
                    " Protocol repair: call this capability only with its native function-call frame and valid JSON arguments. Never print tool-call markup as assistant text."
                }
                exposedDefinitions = exposedDefinitions.map { definition -> definition.copy(description = definition.description + repair) }
                emit(AgentRunEvent.Notice(if (exposedDefinitions.isEmpty()) "The provider attempted a tool call with tools disabled. Requesting a text answer once; no tool action was dispatched." else "The provider returned an invalid tool frame. Retrying its authorized call once.", persistent = false))
                return RoundRecovery(exposedDefinitions, limits.githubTask, finalize)
            }
            if (limits.githubTask && limits.combined?.requested?.singlePass != true && !session.handlesToolsInternally && hasToolWork && !finalResponseRequested && !state.githubProtocolFinalizationAttempted) {
                state.githubProtocolFinalizationAttempted = true
                emit(AgentRunEvent.Notice("The provider could not repair its tool format. Generating a text answer from completed GitHub operations; their actions will not be repeated.", persistent = false))
                return RoundRecovery(emptyList(), restoreRound = true, finalize = true)
            }
            // Bounded, attempt-owned outcome. Never include the malformed
            // frame, model output or tool arguments in an approved incident.
            val recoveryOutcome = when {
                state.githubProtocolFinalizationAttempted -> "TEXT_FALLBACK_EXHAUSTED"
                state.protocolRecoveryAttempted -> "TOOL_RETRY_EXHAUSTED"
                session.handlesToolsInternally -> "BACKEND_HANDLED_TOOLS"
                limits.combined?.requested?.singlePass == true -> "SINGLE_PASS_NOT_RETRYABLE"
                round.textEmitted && !limits.githubTask && !toolDecision -> "TEXT_ALREADY_EMITTED"
                else -> "NO_SAFE_REPAIR"
            }
            val observedDetails = JsonObject(
                round.failureDetails.orEmpty() +
                    ("tool_protocol_recovery_outcome" to JsonPrimitive(recoveryOutcome))
            )
            val failure = typedFailure.copy(
                errorCode = round.errorCode ?: "TOOL_PROTOCOL_INVALID_FRAME",
                failureDetails = observedDetails
            )
            if (limits.githubTask && hasToolWork && round.calls.isEmpty()) {
                session.retainedFailureResponse(failure).collect { event ->
                    if (event is ProviderEvent.Completed) checkpoint?.finish()
                    emit(AgentRunEvent.Provider(event))
                }
            } else {
                emit(AgentRunEvent.Provider(failure))
            }
            return null
        }
        if (limits.githubTask && !session.handlesToolsInternally && !hasUnknownOutcome && (!finalResponseRequested || recoverableConnection)) {
            if (!finalResponseRequested && !state.githubOutputRepairAttempted && dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(roundFailure)) {
                state.githubOutputRepairAttempted = true

                exposedDefinitions = exposedDefinitions.map { it.copy(description = it.description + " The previous round reached its output limit. Continue unfinished work with a concise valid function call using retained receipts; do not repeat completed mutations.") }
                emit(AgentRunEvent.Notice("The provider reached its output limit. Repairing the unfinished GitHub round once with its tools and completed results retained.", persistent = false))
                return RoundRecovery(exposedDefinitions, limits.githubTask, finalize)
            }
            val recoveryDelay = continuationDelay
            if (recoveryDelay != null) {
                state.githubRecoveries++

                emit(AgentRunEvent.Notice("Waiting for connection before continuing the saved GitHub task (${state.githubRecoveries}/${GitHubTaskRecovery.recoveryLimit(typedFailure)}). Completed tool results are retained.", persistent = false))
                kotlinx.coroutines.delay(recoveryDelay)
                if (!session.awaitRecoveryReady(30_000L)) {
                    emit(
                        AgentRunEvent.Provider(
                            typedFailure.copy(
                                taskOutcome = "PARTIAL",
                                failureDetails = JsonObject(
                                    typedFailure.failureDetails.orEmpty() + kotlinx.serialization.json.buildJsonObject {
                                        put("waiting_for_connectivity", true)
                                        put("recovery_state", "WAITING_FOR_CONNECTION")
                                        put("resume_required", true)
                                    }
                                )
                            )
                        )
                    )
                    return null
                }
                emit(AgentRunEvent.Notice("Resuming from saved tool results; the interrupted HTTP request and completed actions are not replayed.", persistent = false))
                return RoundRecovery(exposedDefinitions, limits.githubTask, finalize)
            }
        }
        if (!limits.githubTask &&
            limits.combined?.requested?.singlePass != true &&
            !state.roundRecoveryAttempted &&
            !round.textEmitted &&
            !session.handlesToolsInternally &&
            round.failureDetails?.get("failure_kind") == null &&
            round.failureDetails?.get("request_replay_allowed") != JsonPrimitive(false) &&
            recoverableRoundFailure(roundFailure, hasToolWork)
        ) {
            state.roundRecoveryAttempted = true
            exposedDefinitions = emptyList()
            finalize = true
            emit(AgentRunEvent.Notice("The provider interrupted this round. Finishing once with the results already collected.", persistent = false))
            kotlinx.coroutines.delay(1000)
            return RoundRecovery(exposedDefinitions, limits.githubTask, finalize)
        }
        // Recovery consumes the producer's original event. Only an otherwise
        // untyped terminal failure receives the observed invocation boundary.
        val failure = ProviderEvent.Failed(roundFailure, round.progressDeadline, round.errorCode, round.failureTransportComplete, round.providerLimit, round.taskOutcome, round.failureDetails, round.invocationId).withObservedInvocationFailure()
        if (limits.githubTask && round.calls.isEmpty()) {
            session.retainedFailureResponse(failure).collect { event ->
                if (event is ProviderEvent.Completed) checkpoint?.finish()
                emit(AgentRunEvent.Provider(event))
            }
        } else {
            emit(AgentRunEvent.Provider(failure))
        }
        return null
    }

    private data class ToolRoundCompletion(
        val tools: Map<String, AgentTool>,
        val definitions: List<AgentToolDefinition>,
        val toolCallCount: Int,
        val executedAny: Boolean,
        val suppressedReadRounds: Int,
        val batch: BatchCompletion
    )

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.processToolCalls(
        calls: List<ProviderEvent.ToolCall>,
        toolByName: Map<String, AgentTool>,
        initialTools: Map<String, AgentTool>,
        initialDefinitions: List<AgentToolDefinition>,
        roundDefinitions: List<AgentToolDefinition>,
        restoringBatch: Boolean,
        exchanges: MutableList<AgentToolExchange>,
        dynamicTools: () -> List<AgentTool>,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        replayTokens: Long,
        toolCallsByName: MutableMap<String, Int>,
        repeatAdmissionHistory: ToolRepeatAdmissionHistory,
        consecutiveToolFailures: MutableMap<String, Int>,
        blockedReadScopes: MutableSet<String>,
        remainingCalls: Int,
        initialToolCallCount: Int,
        restoredDispatched: Set<String>,
        restoredRetained: Set<String>,
        restoredCompleted: Map<String, AgentToolResult>,
        roundLimitReached: Boolean,
        initialFinalResponseRequested: Boolean,
        retriedWithoutTools: Boolean,
        executionToolCallLimit: Int,
        previousSuppressedReadRounds: Int,
        unproductiveDiscoveryRounds: Int,
        unknownOutcomes: MutableMap<String, JsonObject>,
        retainedUnknownOutcome: Boolean,
        savedResultRecovery: GitHubReplayRecovery.State?,
        ciInvestigation: GitHubCiInvestigationRecovery,
        investigation: GitHubInvestigationProgress,
        replayLimit: Int,
        consumedCallIds: Set<String>,
        deliveredResultDigests: Map<String, String>,
        completeReceipts: suspend (AgentToolExchange) -> Boolean
    ): ToolRoundCompletion? {
        var executableToolByName = initialTools
        var exposedDefinitions = initialDefinitions
        var toolCallCount = initialToolCallCount
        var finalResponseRequested = initialFinalResponseRequested
        var suppressedReadRounds = previousSuppressedReadRounds
        val prepared = prepareToolCallBatch(
            calls, executableToolByName, roundDefinitions, restoringBatch, exchanges,
            remainingCalls, unproductiveDiscoveryRounds, restoredRetained,
            restoredCompleted, toolCallsByName, blockedReadScopes, repeatAdmissionHistory,
            deliveredResultDigests
        )
        val plan = prepared.plan
        val executableCalls = plan.executable
        val deferredCalls = plan.deferred
        plan.acceptedByName.forEach { (name, count) -> toolCallsByName[name] = (toolCallsByName[name] ?: 0) + count }
        repeatAdmissionHistory.commit(plan, restoredRetained, restoredCompleted.keys)
        if (plan.disabledNames.isNotEmpty()) {
            executableToolByName = executableToolByName.filterKeys { it !in plan.disabledNames }
            exposedDefinitions = exposedDefinitions.filterNot { it.name in plan.disabledNames && !(limits.githubMode && ProgressiveToolCatalog.isGitHubTool(it)) }
            AppLogRecorder.record("Agent", "TOOL_REPEAT_SUPPRESSED · tools=${plan.disabledNames.size} · calls=${plan.perToolSuppressedIds.size}", "W")
        }

        val executedResults = executeAdmittedToolCallBatch(
            calls, prepared, roundDefinitions, restoringBatch, restoredCompleted,
            repeatAdmissionHistory, unknownOutcomes, retainedUnknownOutcome, exchanges
        ) ?: return null
        // Verify the native batch before schema/replay planning or wrap-up text
        // can remove source fields. Deferred calls still pass through normal
        // delivery first; pending writes block the receipt-only completion guard.
        if (deferredCalls.isEmpty() && completeReceipts(AgentToolExchange(calls, executedResults))) return null
        if (!finalResponseRequested && !retriedWithoutTools) {
            val update = admitDiscoveredTools(dynamicTools(), toolByName, executableToolByName, exposedDefinitions, initialSchemaTokens, consecutiveToolFailures, toolCallsByName, replayTokens, selectDefinitions) ?: return null
            executableToolByName = update.tools
            exposedDefinitions = update.definitions
        }
        val dispatched = executableCalls.zip(executedResults).count { (call, result) ->
            result.dispatched && call.callId !in restoredDispatched
        }
        toolCallCount = (toolCallCount.toLong() + dispatched).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (limits.githubTask) toolCallCount = maxOf(toolCallCount, executedResults.mapNotNull { it.toolCallBudgetUsed }.maxOrNull() ?: 0)

        val advancedPartialReadIds = if (limits.githubTask) investigation.partialReadAdvances(AgentToolExchange(executableCalls, executedResults)) else emptySet()
        val newlyBlockedTools = updateFailureCircuits(executableCalls, executedResults, consecutiveToolFailures, blockedReadScopes, advancedPartialReadIds, ::failureScope)
        if (newlyBlockedTools.isNotEmpty()) {
            executableToolByName = executableToolByName.filterKeys { it !in newlyBlockedTools }
            exposedDefinitions = exposedDefinitions.filterNot { it.name in newlyBlockedTools && !(limits.githubMode && ProgressiveToolCatalog.isGitHubTool(it)) }
            newlyBlockedTools.forEach { toolName ->
                AppLogRecorder.record("Agent", "TOOL_FAILURE_CIRCUIT_OPEN · tool=$toolName · failures=${consecutiveToolFailures[toolName]}", "W")
            }
        }
        val authorizationStops = executableCalls.zip(executedResults).filter { (_, result) -> result.isError && ToolResultEnvelope.isAuthorizationRejection(result.errorCode) }.map { it.first.name }.toSet()
        if (authorizationStops.isNotEmpty()) {
            executableToolByName = executableToolByName.filterKeys { it !in authorizationStops }
            exposedDefinitions = exposedDefinitions.filterNot { it.name in authorizationStops }
            authorizationStops.forEach { name -> AppLogRecorder.record("Agent", "TOOL_AUTHORIZATION_STOP · tool=$name · action=review_authorization · providerCircuitChanged=false") }
        }

        val deferredResults = deferredBatchResults(
            plan, exposedDefinitions, executableToolByName, roundDefinitions, exchanges,
            prepared.reusableReads, deliveredResultDigests, prepared.decisionDeferredIds, prepared.decisionCalls,
            executedResults, prepared.dependencyPlan, repeatAdmissionHistory.answers
        )
        deferredCalls.zip(deferredResults).forEach { (call, result) -> checkpoint?.complete(call, result) }
        // Retain successful saved-page admission before replay compaction can evict it.
        savedResultRecovery?.record(calls, executedResults + deferredResults, live = true)
        savedPageRecoveryMemory?.flush()
        // Dynamic discovery may reintroduce a spent binding. Do not count it as
        // an available source when deciding whether to request another tool round.
        // Preflight refusals are not transport failures. Keep readers, retained
        // evidence and unrelated tools live, including in Combined and Research.
        if (!restoringBatch && executableToolByName["web_search"]?.definition?.capabilities?.contains(AgentToolCapability.WEB_SEARCH) == true) {
            val searches = executableCalls.zip(executedResults).filter { it.first.name == "web_search" }.map { it.second }
            if (SearchAllowanceFinalization.pauseAggregate(searches)) blockedReadScopes += "web_search"
        }
        val refusedReaders = if (restoringBatch || limits.combined != null || limits.researchAcquisition) {
            emptySet()
        } else {
            SearchAllowanceFinalization.refusedReaders(executableCalls.map { it.name }.zip(executedResults), toolByName + executableToolByName)
        }
        blockedReadScopes += refusedReaders.map { "$SPENT_READER$it" }
        val spent = spentTools(executableToolByName) +
            blockedReadScopes.filter { it == "web_search" } +
            blockedReadScopes.filter { it.startsWith(SPENT_READER) }.map { it.removePrefix(SPENT_READER) }
        if (spent.isNotEmpty()) {
            executableToolByName = executableToolByName - spent
            exposedDefinitions = exposedDefinitions.filterNot { it.name in spent }
        }
        val savedReadAvailable = savedResultRecovery != null &&
            GitHubReplayRecovery.nextSavedRead(
                exchanges + AgentToolExchange(calls, executedResults + deferredResults),
                exposedDefinitions.filter { it.name in executableToolByName },
                minOf(limits.maxReplayResultTokens, replayLimit / 2),
                savedResultRecovery,
                replayLimit,
                limits.maxToolOutputBytes,
                if (limits.githubTask) replayPriorityCallIds() else emptySet()
            ) != null
        val canReadOtherSources = savedReadAvailable ||
            (plan.unavailableIds.isNotEmpty() && executableToolByName.isNotEmpty() && deferredResults.any { it.callId in plan.unavailableIds && it.executionReceipt?.get("same_catalog_rejection") != JsonPrimitive(true) }) ||
            plan.hostSuppressedIds.isNotEmpty() ||
            plan.reusedReadIds.isNotEmpty() ||
            deferredCalls.any { it.callId in plan.perToolSuppressedIds && it.name in executableToolByName }
        // Give a scoped read one round to choose another source, then stop
        // paying for provider rounds that only repeat already-suppressed work.
        suppressedReadRounds = if (executableCalls.isEmpty() && canReadOtherSources) suppressedReadRounds + 1 else 0
        ciInvestigation.observe(AgentToolExchange(calls, executedResults + deferredResults))
        val completedBatch = finishBatch(
            calls, executedResults + deferredResults, exchanges, executableCalls.isEmpty(),
            canReadOtherSources, suppressedReadRounds >= 2 && !savedReadAvailable,
            roundLimitReached, toolCallCount, executionToolCallLimit,
            unproductiveDiscoveryRounds, finalResponseRequested, executableCalls.mapTo(hashSetOf()) { it.callId },
            executableToolByName.values.any { it.definition.modelVisible && ProgressiveToolCatalog.isGitHubTool(it.definition) },
            replayLimit, consumedCallIds, deliveredResultDigests, savedResultRecovery, investigation, advancedPartialReadIds,
            independentSourceAvailable = executableToolByName.values.any { it.definition.modelVisible && it.hasIndependentSourceAllowance }
        )
        finalResponseRequested = completedBatch.finalResponseRequested
        if (finalResponseRequested) {
            exposedDefinitions = emptyList()
            executableToolByName = emptyMap()
        }
        return ToolRoundCompletion(executableToolByName, exposedDefinitions, toolCallCount, executedResults.any { it.dispatched }, suppressedReadRounds, completedBatch)
    }

    /** Per-batch plan; no state is shared by different rounds or cold-flow collections. */
    private class PreparedToolCallBatch(
        val toolsForBatch: Map<String, AgentTool>,
        val decisionCalls: List<ProviderEvent.ToolCall>,
        val decisionDeferredIds: Set<String>,
        val dependencyPlan: List<ToolBatchNode>,
        val reusableReads: Map<String, AgentToolResult>,
        val plan: ToolBatchPlan
    )

    // Keep collection-heavy admission outside the dispatch coroutine. No tool,
    // checkpoint or provider is invoked here; admission history retains its owner.
    private fun prepareToolCallBatch(
        calls: List<ProviderEvent.ToolCall>,
        initialTools: Map<String, AgentTool>,
        roundDefinitions: List<AgentToolDefinition>,
        restoringBatch: Boolean,
        exchanges: List<AgentToolExchange>,
        remainingCalls: Int,
        unproductiveDiscoveryRounds: Int,
        restoredRetained: Set<String>,
        restoredCompleted: Map<String, AgentToolResult>,
        toolCallsByName: Map<String, Int>,
        blockedReadScopes: Set<String>,
        repeatAdmissionHistory: ToolRepeatAdmissionHistory,
        deliveredResultDigests: Map<String, String>
    ): PreparedToolCallBatch {
        val questionNames = initialTools.values.filter { AgentToolCapability.USER_DECISION in it.definition.capabilities }.mapTo(hashSetOf()) { it.definition.name }
        // A choice and a mutation in the same model batch must not race. Replan
        // dependent actions after the answer has been returned to the model.
        val decisionCalls = calls.filter { it.name in questionNames }
        // Queued calls restore their original checkpoint. Fresh model calls can use
        // only the native GitHub operation actually exposed in this compact round.
        val roundTools = if (!restoringBatch && (limits.githubMode || limits.githubTask) && limits.contextTokens <= 4096) {
            val names = roundDefinitions.mapTo(hashSetOf()) { it.name }
            initialTools.filterKeys { it in names || dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it) == null }
        } else {
            initialTools
        }
        val independent = limits.githubTask &&
            !restoringBatch &&
            remainingCalls >= calls.size &&
            decisionCalls.singleOrNull()?.let { independentQuestionReads(calls, it, roundTools) } == true
        val toolsForBatch = when {
            independent -> roundTools
            decisionCalls.isNotEmpty() -> roundTools.filterKeys { it in questionNames }
            unproductiveDiscoveryRounds >= 2 && roundDefinitions.none { it.name == ProgressiveToolCatalog.NAME } -> roundTools - ProgressiveToolCatalog.NAME
            else -> roundTools
        }
        val decisionDeferredIds = if (decisionCalls.isEmpty() || independent) emptySet() else calls.filter { it.name in roundTools && it.name !in questionNames }.mapTo(hashSetOf()) { it.callId }
        val batchAllowance = when {
            decisionCalls.any { it.callId in restoredCompleted } -> 0
            independent -> calls.size
            decisionCalls.isNotEmpty() -> minOf(1, remainingCalls)
            else -> remainingCalls
        }
        // A waiting local decision does not supply data to these pinned reads.
        // Preserve dependencies between the reads and never add new work on replay.
        val dependencyNodes = if (independent) {
            planIntelligentBatch(decisionCalls, toolsForBatch) + planIntelligentBatch(calls.drop(1), toolsForBatch)
        } else {
            planIntelligentBatch(decisionCalls.ifEmpty { calls }, toolsForBatch)
        }
        val dependencyPlan = dependencyNodes.map { node ->
            if (node.call.callId in restoredCompleted) node.copy(dependencies = emptySet(), failureDependencies = emptySet()) else node
        }
        val reusableReads = if (limits.githubTask) {
            calls.mapNotNull { call ->
                val saved = if (call.localReadReason == "ALREADY_DELIVERED_RANGE") GitHubReplayRecovery.repeated(call, exchanges, "This exact saved range has already been delivered. Retain its source and use the unread evidence; no local or remote read was repeated.", deliveredResultDigests) else null
                (saved ?: GitHubCiReadProgress.reused(call, exchanges, deliveredResultDigests))?.let { call.callId to it }
            }.toMap()
        } else {
            emptyMap()
        }
        fun planAdmission(refreshContextId: String? = null) = planToolBatch(
            calls, batchAllowance, toolsForBatch.keys, toolCallsByName, blockedReadScopes,
            limits.maxToolCalls,
            restoredRetained, restoredCompleted.keys, refreshContextId, reusableReads.keys, ::failureScope
        )
        val initialAdmission = planAdmission()
        val refreshContext = contextRefreshPrerequisite(dependencyPlan, initialAdmission, toolCallsByName, exchanges, batchAllowance)
        val recoveredRead = if (limits.githubTask && batchAllowance > 0 && refreshContext == null) {
            recoveredPinnedRead(dependencyPlan, initialAdmission, toolCallsByName, exchanges) { toolsForBatch[it]?.definition?.githubSelectedRepository }
        } else {
            null
        }
        val admission = (refreshContext ?: recoveredRead)?.let(::planAdmission) ?: initialAdmission
        val observedAdmission = repeatAdmissionHistory.capture(admission, calls, restoredRetained, restoredCompleted.keys)
        val plan = dependencyClosedPlan(observedAdmission, dependencyPlan, restoredRetained)
        return PreparedToolCallBatch(toolsForBatch, decisionCalls, decisionDeferredIds, dependencyPlan, reusableReads, plan)
    }

    // Retain the same collector, coroutine context and single dependency graph.
    // Separating this stage reduces spilled locals without adding a catch/retry
    // boundary or changing checkpoint, observer or cancellation ordering.
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.executeAdmittedToolCallBatch(
        calls: List<ProviderEvent.ToolCall>,
        prepared: PreparedToolCallBatch,
        roundDefinitions: List<AgentToolDefinition>,
        restoringBatch: Boolean,
        restoredCompleted: Map<String, AgentToolResult>,
        repeatAdmissionHistory: ToolRepeatAdmissionHistory,
        unknownOutcomes: MutableMap<String, JsonObject>,
        retainedUnknownOutcome: Boolean,
        exchanges: MutableList<AgentToolExchange>
    ): List<AgentToolResult>? {
        val executableCalls = prepared.plan.executable
        val deferredCalls = prepared.plan.deferred
        checkpoint?.enqueue(calls)
        executableCalls.filterNot { it.callId in restoredCompleted }.forEach { emit(AgentRunEvent.ToolStarted(it)) }
        val invalidatedAuthority = AtomicReference(restoredCompleted.values.firstOrNull { ToolFailureMetadata.authorityCode(it) != null })
        val deliveredResults = mutableMapOf<String, AgentToolResult>()
        val executedResults = mutableListOf<AgentToolResult>()
        // Keep one graph for the entire admitted round: chunk boundaries must not
        // erase dependencies or allow a write after an earlier failed read.
        executedResults += executeToolBatch(
            executableCalls,
            prepared.toolsForBatch,
            unknownOutcomes,
            invalidatedAuthority,
            completed = { call, result ->
                deliveredResults[call.callId] = if (call.callId in restoredCompleted) result else completeTool(call, result, invalidatedAuthority)
                repeatAdmissionHistory.observe(call, deliveredResults.getValue(call.callId))
            },
            progress = { emit(AgentRunEvent.BatchProgress(it)) },
            dependencyPlan = prepared.dependencyPlan,
            restoredCompleted = restoredCompleted,
            contractRound = ToolContractRound(roundDefinitions, restoringBatch)
        ).map { deliveredResults[it.callId] ?: it }
        invalidatedAuthority.get()?.let { failure ->
            val deferred = deferredCalls.map { call -> completeTool(call, ToolFailureMetadata.authorityBlocked(call.callId, call.name, failure), invalidatedAuthority) }
            val retained = (executedResults + deferred).associateBy { it.callId }
            exchanges += AgentToolExchange(calls, calls.map { retained.getValue(it.callId) })
            val unknown = retainedUnknownOutcome || unknownOutcomes.isNotEmpty() || retained.values.any(ToolReconciliationEvidence::requiresRetainedReconciliation)
            emit(AgentRunEvent.Provider(ToolFailureMetadata.authorityFailure(failure, unknown)))
            return null
        }
        val waitingForChoice = executedResults.any { result ->
            result.errorCode == dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.PENDING &&
                executableCalls.singleOrNull { it.callId == result.callId }?.let { ToolFailureMetadata.waitingForUserChoice(it, result) } == true
        }
        if (waitingForChoice) {
            // Release the complete run/worker now. There is no model round, wait
            // loop or timeout while the user considers a persistent question.
            emit(
                AgentRunEvent.Provider(
                    ProviderEvent.Failed(
                        "Select an option in the saved question to continue this task from its checkpoint.",
                        errorCode = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.PENDING,
                        taskOutcome = "BLOCKED",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "user_decision")
                            put("recovery_action", "ANSWER_SAVED_CHOICE")
                            put("retryable", false)
                            put("task_state", "WAITING_FOR_USER")
                            put("resume_allowed", true)
                            put("resume_from_checkpoint", true)
                            put("request_replay_allowed", false)
                            put("dispatched", false)
                        }
                    )
                )
            )
            return null
        }
        return executedResults
    }

    // Keep deterministic admission receipts outside the large suspending dispatch
    // coordinator. This method remains covered by the AgentRunner DEX size gate.
    private fun deferredBatchResults(
        plan: ToolBatchPlan,
        exposedDefinitions: List<AgentToolDefinition>,
        executableToolByName: Map<String, AgentTool>,
        roundDefinitions: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        reusableReads: Map<String, AgentToolResult>,
        deliveredResultDigests: Map<String, String>,
        decisionDeferredIds: Set<String>,
        decisionCalls: List<ProviderEvent.ToolCall>,
        executedResults: List<AgentToolResult>,
        dependencyPlan: List<ToolBatchNode>,
        answers: AnsweredReadMemory
    ): List<AgentToolResult> {
        val pausedGitHubNames = exposedDefinitions.filter { limits.githubMode && ProgressiveToolCatalog.isGitHubTool(it) && it.name !in executableToolByName }.mapTo(hashSetOf()) { it.name }
        val admittedIds = plan.executable.mapTo(hashSetOf()) { it.callId }
        val availableCatalog = roundDefinitions.filter { it.modelVisible && it.name in executableToolByName }.associateBy { it.name }
        val catalogHash = if (plan.unavailableIds.isEmpty()) {
            null
        } else {
            dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(
                availableCatalog.toSortedMap().values.joinToString("\n") { it.name + ":" + it.inputSchema.toString() }
            )
        }
        return deferredToolResults(plan.deferred, plan.hostSuppressedIds, plan.perToolSuppressedIds, plan.unavailableIds, availableCatalog, exchanges, pausedGitHubNames, catalogHash, reusableReads.filterKeys { it in plan.reusedReadIds }, deliveredResultDigests, answers).map { result ->
            fun admissionReason(id: String) = when (id) {
                in plan.dependencyDeferredIds -> ToolDependencyDiagnostics.Admission.PREREQUISITE_DEFERRED
                in plan.unavailableIds -> if (id in decisionDeferredIds) ToolDependencyDiagnostics.Admission.DECISION_REQUIRED else ToolDependencyDiagnostics.Admission.TOOL_UNAVAILABLE
                in plan.hostSuppressedIds -> ToolDependencyDiagnostics.Admission.REPEATED_FAILURE
                in plan.perToolSuppressedIds -> ToolDependencyDiagnostics.Admission.REPEAT_LIMIT
                else -> ToolDependencyDiagnostics.Admission.CALL_ALLOWANCE
            }
            if (result.callId in decisionDeferredIds && result.callId in plan.unavailableIds) {
                ToolDependencyDiagnostics.decisionDeferred(result.callId, decisionCalls, executedResults)
            } else if (result.callId in plan.dependencyDeferredIds) {
                val dependencies = dependencyPlan.single { it.call.callId == result.callId }.failureDependencies
                val blocked = dependencies - admittedIds
                ToolDependencyDiagnostics.rejection(
                    result.callId,
                    ToolDependencyDiagnostics.State.DEFERRED,
                    dependencies,
                    blocked,
                    "A prerequisite was not admitted. Resolve its recorded admission reason before continuing dependent calls.",
                    blocked.mapTo(linkedSetOf(), ::admissionReason)
                )
            } else if (result.isError && !result.dispatched) {
                ToolRepeatAdmissionEvidence.attachTo(
                    result.copy(
                        executionReceipt = JsonObject(
                            result.executionReceipt.orEmpty() + buildJsonObject {
                                put("failed_stage", "tool_precheck")
                                put("dependency_admission_reasons", JsonArray(listOf(JsonPrimitive(admissionReason(result.callId).name))))
                            }
                        )
                    ),
                    plan.repeatLimitSnapshots[result.callId]
                )
            } else {
                result
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.completeTool(call: ProviderEvent.ToolCall, result: AgentToolResult, invalidatedAuthority: AtomicReference<AgentToolResult?>): AgentToolResult {
        val reading = GitHubSavedEvidence.decision(call, result)?.let { result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("saved_page_decision" to it))) } ?: result
        val attributed = kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]?.lineage?.attach(reading) ?: reading
        checkpoint?.complete(call, attributed)
        healthCatalog?.recordObservation(call.name, attributed, arguments = call.arguments)
        healthCatalog?.onInvocation?.invoke(call.name, call.arguments, attributed)
        healthCatalog?.onExecution?.invoke(call.name, attributed)
        val observed = try {
            onToolResult?.invoke(call, attributed)
            onToolResultCommitted?.invoke(call, attributed)
            attributed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The execution checkpoint already contains the actual receipt.
            // Failed access to a secondary evidence store cannot erase that outcome.
            ToolFailureMetadata.withAuthorityFailure(attributed, error, "delivery") ?: throw error
        }
        if (ToolFailureMetadata.authorityCode(observed) != null) invalidatedAuthority.compareAndSet(null, observed)
        emit(AgentRunEvent.ToolFinished(call, observed))
        return observed
    }

    private fun failureScope(call: ProviderEvent.ToolCall): String {
        if (call.name == "read_url" || call.name.endsWith("_read_url")) {
            val url = (call.arguments["url"] as? JsonPrimitive)?.content.orEmpty()
            val host = runCatching { URI(url).host?.lowercase(java.util.Locale.ROOT) }.getOrNull()
            return "${call.name}|host=${host ?: "invalid-url"}"
        }
        return toolRepeatKey(call).takeIf { "|operation=" in it } ?: call.name
    }

    private data class SearchRoundContext(val names: Set<String>, val successful: Boolean)

    private fun searchRoundContext(initial: Map<String, AgentTool>, active: Map<String, AgentTool>, exchanges: List<AgentToolExchange>): SearchRoundContext {
        val names = (initial.values + active.values).filter { AgentToolCapability.WEB_SEARCH in it.definition.capabilities }.mapTo(HashSet()) { it.definition.name }
        val successful = exchanges.any { exchange ->
            exchange.results.any { result -> !result.isError && result.dispatched && exchange.calls.any { it.callId == result.callId && it.name in names } }
        }
        return SearchRoundContext(names, successful)
    }

    private fun deferredToolResults(calls: List<ProviderEvent.ToolCall>, hostSuppressedIds: Set<String>, perToolSuppressedIds: Set<String>, unavailableIds: Set<String>, availableCatalog: Map<String, AgentToolDefinition>, exchanges: List<AgentToolExchange>, pausedGitHubNames: Set<String> = emptySet(), catalogHash: String? = null, reusableReads: Map<String, AgentToolResult> = emptyMap(), deliveredResultDigests: Map<String, String> = emptyMap(), answers: AnsweredReadMemory? = null): List<AgentToolResult> = calls.map { call ->
        reusableReads[call.callId]?.let { return@map it }
        if (call.callId in unavailableIds) {
            if (call.name in pausedGitHubNames) {
                return@map ToolResultEnvelope.error(
                    call.callId,
                    "TOOL_EXECUTION_PAUSED",
                    "This authorized GitHub tool remains visible, but execution is paused for this response after repeated failures or a repeat limit. Nothing was dispatched. Use the retained error's correction or another authorized GitHub operation; resume the paused operation after its blocker is resolved."
                )
            }
            val availableNames = availableCatalog.keys
            val previouslyUnavailable = catalogHash != null &&
                exchanges.any { exchange ->
                    exchange.calls.any { prior ->
                        prior.name == call.name &&
                            (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name) == null || prior.arguments == call.arguments) &&
                            exchange.results.any { result ->
                                result.callId == prior.callId &&
                                    result.errorCode == "TOOL_NOT_AVAILABLE" &&
                                    !result.dispatched &&
                                    result.executionReceipt?.get("catalog_revision_hash") == JsonPrimitive(catalogHash)
                            }
                    }
                }
            val suggested = when {
                call.name in availableNames -> null
                call.name.substringAfterLast("__") in setOf("read_url", "firecrawl_scrape", "fetch_url") && "url" in call.arguments && "read_url" in availableNames -> "read_url"
                call.name.substringAfterLast("__") in setOf("search", "search_web", "web_search", "firecrawl_search") && "query" in call.arguments && "web_search" in availableNames -> "web_search"
                ProgressiveToolCatalog.NAME in availableNames -> ProgressiveToolCatalog.NAME
                else -> null
            }
            val availableList = availableNames.sorted().take(32).joinToString(", ") { name ->
                val required = availableCatalog.getValue(name).inputSchema["required"] as? JsonArray
                val fields = required.orEmpty().take(6).mapNotNull { (it as? JsonPrimitive)?.content?.take(60) }
                if (fields.isEmpty()) name else "$name (requires ${fields.joinToString(", ")})"
            }.ifEmpty { "none" }
            val recovery = when (suggested) {
                ProgressiveToolCatalog.NAME -> {
                    val query = when (call.arguments.keys) {
                        setOf("url") -> "url"
                        setOf("evidence_id") -> "evidence"
                        else -> null
                    }
                    val example = query?.let { " Start with " + buildJsonObject { put("query", it) } + "." }.orEmpty()
                    " Use $suggested to look up this capability.$example Use the exact name and schema it returns."
                }
                null -> " If none of these tools provides the capability, use the evidence already collected and explain what is missing."
                else -> " Use the advertised $suggested schema for this request."
            }
            val message = if (previouslyUnavailable) {
                "The same advertised catalog already rejected this request. No dispatch or successful discovery is established. Continue independent work using an advertised tool."
            } else {
                "The requested tool '${call.name}' is not available in this round. Nothing was dispatched. Use an exact advertised tool name and its schema. Available tools: $availableList.$recovery"
            }
            val discoveryArguments = if (!previouslyUnavailable &&
                suggested == ProgressiveToolCatalog.NAME &&
                dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name) != null
            ) {
                buildJsonObject {
                    put("names", JsonArray(listOf(JsonPrimitive(call.name))))
                    put("catalog_only", true)
                }.takeIf { candidate ->
                    availableCatalog[ProgressiveToolCatalog.NAME]?.inputSchema?.let { ToolArgumentValidator.errors(candidate, it).isEmpty() } == true
                }
            } else {
                null
            }
            val content = if (discoveryArguments == null) {
                ToolResultContent.Text(message)
            } else {
                ToolResultContent.Json(
                    buildJsonObject {
                        put("reason", "UNKNOWN_TOOL")
                        put("message", message)
                        put(
                            "correction_call",
                            buildJsonObject {
                                put("tool", ProgressiveToolCatalog.NAME)
                                put("arguments", discoveryArguments)
                            }
                        )
                    }
                )
            }
            return@map AgentToolResult(
                call.callId,
                content,
                isError = true,
                dispatched = false,
                errorCode = "TOOL_NOT_AVAILABLE",
                executionReceipt = if (call.name in availableNames) {
                    null
                } else {
                    buildJsonObject {
                        put("schema", "gptmobile.round-tool-catalog.v1")
                        put("call_id", call.callId)
                        put("reason_code", "UNKNOWN_TOOL")
                        put("phase", "PREFLIGHT_REJECTED")
                        put("dispatched", false)
                        put("retryable", false)
                        put("available_tool_count", availableNames.size)
                        put("missing_tool_hash", dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(call.name))
                        put("same_catalog_rejection", previouslyUnavailable)
                        catalogHash?.let { put("catalog_revision_hash", it) }
                        put("discovery_available", ProgressiveToolCatalog.NAME in availableNames)
                        suggested?.let { put("suggested_tool", it) }
                    }
                }
            )
        }
        val message = if (call.callId in hostSuppressedIds) {
            if (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name) != null) {
                "This exact GitHub request failed repeatedly and is paused for this response. Other GitHub operations remain available. Use the returned correction or retained evidence; do not repeat the failed arguments."
            } else {
                "This website failed repeatedly and is paused for this response. read_url remains available for other hosts; choose another source."
            }
        } else if (call.callId in perToolSuppressedIds) {
            "This operation reached the per-response repeat limit. Use results already collected; do not repeat these arguments. " +
                if (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name) in setOf("github_read", "github_search")) {
                    "For more GitHub data, use the exact continuation_call returned by the last result or request a different unread range at the same commit_sha. Never repeat a mutation to recover output."
                } else {
                    "Other authorized sources may still be read within the remaining budget."
                }
        } else {
            FINAL_RESPONSE_INSTRUCTION
        }
        if (call.callId in perToolSuppressedIds) (answers?.restore(call, exchanges, deliveredResultDigests) ?: GitHubReplayRecovery.repeated(call, exchanges, message, deliveredResultDigests))?.let { return@map it }
        if (call.callId in hostSuppressedIds && (call.name == "read_url" || call.name.endsWith("_read_url"))) {
            return@map AgentToolResult(
                call.callId,
                ToolResultContent.Text(message),
                isError = true,
                dispatched = false,
                errorCode = "SOURCE_UNAVAILABLE",
                executionReceipt = dev.chungjungsoo.gptmobile.data.agent.tool.readUrlHostPause(call.callId)
            )
        }
        AgentToolResult(call.callId, ToolResultContent.Text(message), isError = true, dispatched = false, errorCode = "NOT_DISPATCHED")
    }

    private data class BatchRejectionRecovery(val definitions: List<AgentToolDefinition>, val repair: Boolean)

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.recoverRejectedBatch(
        session: AgentProviderSession,
        round: RoundResult,
        exposedDefinitions: List<AgentToolDefinition>,
        observedToolCalls: Int,
        observedLimit: Int,
        rounds: Int,
        batchRepairAttempted: Boolean,
        stormFinalizationAttempted: Boolean,
        finalResponseRequested: Boolean
    ): BatchRejectionRecovery? {
        AppLogRecorder.record("Agent", "TOOL_BATCH_OVERSIZE · rejectedBatchObserved=${round.observedCalls} · permittedPerRound=${limits.maxToolCallsPerRound} · cumulativeObserved=$observedToolCalls · rejection=${round.batchRejection ?: "UNKNOWN_THRESHOLD"} · dispatched=0", "W")
        if (!batchRepairAttempted &&
            !round.textEmitted &&
            !session.handlesToolsInternally &&
            !finalResponseRequested &&
            exposedDefinitions.isNotEmpty() &&
            observedToolCalls < observedLimit &&
            rounds < limits.maxRounds &&
            round.batchRejection?.let { rejection ->
                listOf("STREAM_TOOL_SLOTS", "COMPLETE_CALL_COUNT", "ARGUMENT_BYTES", "ARGUMENT_BYTES_LOWER_BOUND", "ARGUMENT_CHARACTERS").any { threshold ->
                    rejection.contains("threshold=$threshold ")
                }
            } == true
        ) {
            val batchSize = 1
            val repaired = (if (limits.githubMode) exposedDefinitions else exposedDefinitions.take(4)).map { definition ->
                definition.copy(description = definition.description + " Batch repair: the previous response exceeded a tool-call size or count limit and NONE of its calls ran. Make at most $batchSize total calls in this response with compact arguments within the tool schema. Split large requests into smaller independent reads when supported. Wait for results before requesting more.")
            }
            emit(AgentRunEvent.Notice("The provider exceeded a tool-call limit. Retrying once with a smaller batch; completed evidence is retained.", persistent = false))
            return BatchRejectionRecovery(repaired, true)
        }
        emit(AgentRunEvent.Notice("An oversized or invalid tool batch was stopped before dispatch. Retry with at most ${limits.maxToolCallsPerRound} calls per batch; completed evidence remains available.", persistent = true))
        if (stormFinalizationAttempted || session.handlesToolsInternally || !limits.allowToolStormFinalization) {
            emit(failed("TOOL_BATCH_OVERSIZE", "TOOL_BATCH_OVERSIZE: partial answer and completed evidence retained. The provider did not honor tool-free finalization."))
            return null
        }
        return BatchRejectionRecovery(emptyList(), false)
    }

    private fun routeSearchCalls(calls: List<ProviderEvent.ToolCall>, executableToolByName: Map<String, AgentTool>): List<ProviderEvent.ToolCall> = calls.map { call ->
        // The aggregate search surface can replace individual engine
        // schemas after delegation. Reuse only the current authorized
        // search tool, never discover or enable an unassigned connection.
        if (call.name !in executableToolByName &&
            "web_search" in executableToolByName &&
            Regex("^mcp__[A-Za-z0-9_-]+__web_search$").matches(call.name) &&
            (call.arguments["query"] as? JsonPrimitive)?.isString == true
        ) {
            AppLogRecorder.record("Agent", "SEARCH_ROUTED_TO_AGGREGATE · requested=${call.name} · assigned=web_search")
            call.copy(name = "web_search", arguments = dev.chungjungsoo.gptmobile.data.agent.tool.legacySearchArguments(call.arguments))
        } else if (call.name == "web_search" && call.name !in executableToolByName) {
            val candidates = executableToolByName.values.filter {
                AgentToolCapability.WEB_SEARCH in it.definition.capabilities &&
                    Regex("^mcp__[A-Za-z0-9_-]+__web_search$").matches(it.definition.name) &&
                    ToolArgumentValidator.errors(call.arguments, it.definition.inputSchema).isEmpty()
            }
            candidates.singleOrNull()?.let { call.copy(name = it.definition.name) } ?: call
        } else {
            call
        }
    }

    private data class ToolCatalogUpdate(val tools: Map<String, AgentTool>, val definitions: List<AgentToolDefinition>)

    private fun recordCompletedGitHubOperations(exchange: AgentToolExchange, completed: MutableSet<String>, restoredJournal: Boolean = false) {
        if (!(limits.githubMode || limits.githubTask) || limits.contextTokens > 4096) return
        val results = exchange.results.associateBy { it.callId }
        for (call in exchange.calls) {
            val result = results[call.callId] ?: continue
            if (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name) != null && githubSchemaPhaseComplete(call.name, result, call.arguments, restoredJournal)) {
                completed.remove(call.name)
                completed.add(call.name)
            }
        }
    }

    private fun selectedForRound(definitions: List<AgentToolDefinition>, selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>): List<AgentToolDefinition> {
        val selected = selectDefinitions(definitions)
        if (!limits.githubMode && !limits.githubTask) return selected
        val authorized = definitions.filter { it.modelVisible }.associateBy { it.name }
        return selected.mapNotNull { choice -> authorized[choice.name]?.let { GitHubActionSchema.authorized(it, choice) } }.distinctBy { it.name }
    }

    /** Dynamic discovery has an independent coroutine to stay below ART's method-size ceiling. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.admitDiscoveredTools(
        discovered: List<AgentTool>,
        toolByName: Map<String, AgentTool>,
        executableToolByName: Map<String, AgentTool>,
        exposedDefinitions: List<AgentToolDefinition>,
        initialSchemaTokens: Long,
        consecutiveToolFailures: Map<String, Int>,
        toolCallsByName: Map<String, Int>,
        replayTokens: Long,
        selectDefinitions: (List<AgentToolDefinition>) -> List<AgentToolDefinition>
    ): ToolCatalogUpdate? {
        val additions = discovered.filter { it.definition.name !in toolByName && it.definition.name !in executableToolByName && (consecutiveToolFailures[it.definition.name] ?: 0) < 2 && (toolCallsByName[it.definition.name] ?: 0) < limits.maxToolCalls }
        if (additions.groupBy { it.definition.name }.any { it.value.size > 1 }) {
            emit(failed("AMBIGUOUS_TOOL_ALIAS", "Ambiguous discovered tool aliases; no discovered action dispatched."))
            return null
        }
        val selectedSchemas = selectedForRound((exposedDefinitions + additions.map { it.definition }).distinctBy { it.name }, selectDefinitions)
        if (limits.githubMode || limits.githubTask) {
            val admittedSchemas = try {
                fitProviderToolSchemas(selectedSchemas, limits, initialSchemaTokens, replayTokens, focusedOperation = healthCatalog?.focusedOperation(selectedSchemas))
            } catch (capacity: GitHubToolContextBudgetException) {
                emit(AgentRunEvent.Provider(capacity.providerFailure()))
                return null
            }
            val admittedNames = admittedSchemas.mapTo(hashSetOf()) { it.name }
            val admitted = additions.filter { it.definition.name in admittedNames }
            healthCatalog?.bindExecutionContracts(admitted.map { it.definition })
            return ToolCatalogUpdate(executableToolByName + admitted.associateBy { it.definition.name }, (exposedDefinitions + admitted.map { it.definition }).distinctBy { it.name })
        }
        val selectedNames = selectedSchemas.mapTo(HashSet()) { it.name }
        var schemaTokens = selectedSchemas.filter { it.name in executableToolByName }.sumOf { ProgressiveToolCatalog.schemaTokens(it).toLong() }
        val contextWithoutInitialSchemas = (limits.initialContextTokens.toLong() - initialSchemaTokens).coerceAtLeast(0)
        val schemaAllowance = minOf(ProgressiveToolCatalog.MAX_SCHEMA_TOKEN_ALLOWANCE.toLong(), (limits.contextTokens.toLong() - contextWithoutInitialSchemas - replayTokens - limits.finalResponseReserveTokens).coerceAtLeast(0))
        val omitted = linkedMapOf<String, String>()
        val admitted = additions.filter { tool ->
            val cost = ProgressiveToolCatalog.schemaTokens(tool.definition)
            val fits = tool.definition.name in selectedNames && schemaTokens + cost <= schemaAllowance
            if (fits) schemaTokens += cost
            if (!fits) omitted[tool.definition.name] = if (tool.definition.name !in selectedNames) "CATALOG_NOT_SELECTED" else "REMAINING_CONTEXT_BUDGET"
            fits
        }
        ToolCatalogDiagnostics.recordOmissions("dynamic_admission", omitted, schemaAllowance, inventoryNames = additions.map { it.definition.name })
        if (admitted.size < additions.size) emit(AgentRunEvent.Notice("Some discovered tool schemas exceed the remaining context allowance. Existing conversation context was preserved.", persistent = false))
        healthCatalog?.bindExecutionContracts(admitted.map { it.definition })
        return ToolCatalogUpdate(executableToolByName + admitted.associateBy { it.definition.name }, (exposedDefinitions + admitted.map { it.definition }).distinctBy { it.name })
    }

    private data class BatchCompletion(val replayTokens: Long, val discoveryRounds: Int, val finalResponseRequested: Boolean, val hasSuccessfulResult: Boolean, val finalResponseReason: GitHubIntegrationFinalization.Reason?, val investigationStall: String?)

    /** Separate tool-result publication/finalization from the dispatch coroutine for ART compilation. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.finishBatch(
        calls: List<ProviderEvent.ToolCall>,
        producedResults: List<AgentToolResult>,
        exchanges: MutableList<AgentToolExchange>,
        noExecutableCalls: Boolean,
        canReadOtherSources: Boolean,
        repeatedReadSuppression: Boolean,
        roundLimitReached: Boolean,
        toolCallCount: Int,
        executionToolCallLimit: Int,
        previousDiscoveryRounds: Int,
        wasFinalResponseRequested: Boolean,
        publishedCallIds: Set<String>,
        hasActionableGitHubTools: Boolean,
        replayLimit: Int,
        consumedCallIds: Set<String>,
        deliveredResultDigests: Map<String, String>,
        savedResultRecovery: GitHubReplayRecovery.State?,
        investigation: GitHubInvestigationProgress,
        advancedPartialReadIds: Set<String>,
        independentSourceAvailable: Boolean
    ): BatchCompletion {
        var finalResponseRequested = wasFinalResponseRequested
        val resultByCallId = producedResults.associateBy { it.callId }
        val allResults = calls.map { call ->
            resultByCallId[call.callId] ?: AgentToolResult(
                callId = call.callId,
                content = ToolResultContent.Text("Tool result was unavailable; do not retry this call in the same response."),
                isError = true
            )
        }.toMutableList()
        // Progress consumes the authoritative current result once, before replay
        // projection or wrap-up instructions can remove run IDs, source ranges
        // or catalog page identities. Only bounded progress state and a stop
        // reason survive; full result bodies leave the in-memory exchange below.
        val investigationStall = if (limits.githubTask) investigation.observe(AgentToolExchange(calls, allResults), advancedPartialReadIds) else null
        // A schema precheck never looked up the catalog. A fresh, bounded
        // correction must remain callable rather than counting as empty inventory.
        val discoveryOnly = calls.isNotEmpty() && calls.all { it.name == ProgressiveToolCatalog.NAME }
        // Selecting another schema is useful only if the model subsequently
        // executes an operation. A sequence of distinct selections can
        // otherwise consume the entire task without reading any evidence.
        val repeatedSchemaHandoff = limits.githubTask &&
            hasActionableGitHubTools &&
            discoveryOnly &&
            calls.zip(allResults).all { (call, result) ->
                DiscoveryArgumentProgress.schemaHandoff(call, result)
            }
        val noNewTools = discoveryOnly && (repeatedSchemaHandoff || allResults.all(DiscoveryArgumentProgress::stalled))
        val exhaustedDiscoveryRepair = discoveryOnly &&
            allResults.isNotEmpty() &&
            allResults.all { it.isError && !it.dispatched && it.executionReceipt?.get("argument_repair_exhausted") == JsonPrimitive(true) }
        val alternateGitHubRead = (limits.githubMode || limits.githubTask) && hasActionableGitHubTools
        val unproductiveDiscoveryRounds = when {
            exhaustedDiscoveryRepair && alternateGitHubRead -> 2
            noNewTools -> previousDiscoveryRounds + 1
            else -> 0
        }
        val repeatedDiscoveryStalled = unproductiveDiscoveryRounds >= 2
        val suppressDiscovery = repeatedDiscoveryStalled && alternateGitHubRead
        val discoveryRequiresFinalization = repeatedDiscoveryStalled && !suppressDiscovery
        val combinedWorkBudgetExhausted = allResults.any { it.combinedWorkBudgetExhausted }
        val outputBudgetExhausted = allResults.any { it.exhaustsRunOutputBudget(independentSourceAvailable) }
        val toolCallBudgetExhausted = allResults.any { it.toolCallBudgetExhausted } ||
            executionToolCallLimit < Int.MAX_VALUE &&
            toolCallCount >= executionToolCallLimit
        val sharedCallBudgetResult = allResults
            .filter { it.toolCallBudgetExhausted }
            .maxByOrNull { it.toolCallBudgetUsed ?: -1 }
        val sharedOutputBudgetResult = allResults
            .filter { it.outputBudgetExhausted }
            .maxByOrNull { it.toolResultBudgetUsedBytes ?: -1 }
        SavedPageInstruction.retireCountdown(exchanges)
        val projectedExchanges = exchanges + AgentToolExchange(calls, allResults)
        val replayTokens = prepareReplay(
            exchanges = projectedExchanges,
            maxReplayTokens = replayLimit,
            maxResultTokens = limits.maxReplayResultTokens,
            consumedCallIds = consumedCallIds,
            deliveredResultDigests = deliveredResultDigests
        ).compactedTokens.toLong()
        val contextNearLimit = GitHubIntegrationFinalization.contextRequiresStop(
            limits,
            replayTokens,
            nextAdmissionAvailable = hasActionableGitHubTools &&
                !wasFinalResponseRequested &&
                !roundLimitReached &&
                replayLimit >= dev.chungjungsoo.gptmobile.data.context.ReplayAllowance.MINIMUM_TOOL_REPLAY &&
                ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount) > 0
        )
        val repeatLimited = allResults.any { toolResultText(it).contains("reached the per-response repeat limit", ignoreCase = true) }
        val unavailableCallsOnly = noExecutableCalls && calls.isNotEmpty() && !canReadOtherSources
        // A self-validated independent read recipe remains usable for one
        // provider round after repair exhaustion. It still needs normal schema,
        // authorization and execution admission; repeated bad proposals stop.
        val independentReadHandoff = allResults.any(DiscoveryArgumentProgress::independentReadHandoff)
        val argumentRepairStalled = !(exhaustedDiscoveryRepair && alternateGitHubRead) &&
            !independentReadHandoff &&
            allResults.isNotEmpty() &&
            allResults.all {
                it.isError && !it.dispatched && it.executionReceipt?.get("argument_repair_exhausted") == JsonPrimitive(true)
            }
        val repeatedReadsRequireFinalization = repeatedReadSuppression &&
            !((limits.githubMode || limits.githubTask) && hasActionableGitHubTools && canReadOtherSources)
        val researchAllowancesExhausted = !limits.githubTask &&
            !limits.githubMode &&
            limits.combined == null &&
            kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch] != null &&
            SearchAllowanceFinalization.shouldFinalize(
                exchanges.flatMap { it.results }.map { it.errorCode },
                allResults
            )
        val finalResponseReason = when {
            allResults.any { it.errorCode == "GITHUB_USER_STOP" } -> GitHubIntegrationFinalization.Reason.USER_STOP
            combinedWorkBudgetExhausted -> GitHubIntegrationFinalization.Reason.COMBINED_WORK_BUDGET_EXHAUSTED
            toolCallBudgetExhausted && outputBudgetExhausted -> GitHubIntegrationFinalization.Reason.TOOL_AND_OUTPUT_BUDGET_EXHAUSTED
            toolCallBudgetExhausted -> GitHubIntegrationFinalization.Reason.TOOL_CALL_LIMIT
            outputBudgetExhausted -> GitHubIntegrationFinalization.Reason.TOOL_OUTPUT_BUDGET_EXHAUSTED
            unavailableCallsOnly -> GitHubIntegrationFinalization.Reason.UNAVAILABLE_CALLS
            argumentRepairStalled -> GitHubIntegrationFinalization.Reason.ARGUMENT_REPAIR_EXHAUSTED
            repeatedReadsRequireFinalization -> GitHubIntegrationFinalization.Reason.REPEATED_READS
            discoveryRequiresFinalization -> GitHubIntegrationFinalization.Reason.DISCOVERY_STALLED
            contextNearLimit -> GitHubIntegrationFinalization.Reason.CONTEXT_LIMIT
            roundLimitReached -> GitHubIntegrationFinalization.Reason.MODEL_TOOL_ROUND_LIMIT
            else -> null
        }
        val mustFinalize = unavailableCallsOnly ||
            researchAllowancesExhausted ||
            argumentRepairStalled ||
            allResults.any { it.errorCode == "GITHUB_USER_STOP" } ||
            repeatedReadsRequireFinalization ||
            discoveryRequiresFinalization ||
            roundLimitReached ||
            contextNearLimit ||
            combinedWorkBudgetExhausted ||
            outputBudgetExhausted ||
            toolCallBudgetExhausted ||
            (executionToolCallLimit < Int.MAX_VALUE && toolCallCount >= executionToolCallLimit)
        // Select the notice before suspending. Keeping a single emission site avoids
        // duplicating the coroutine continuation and its live locals for every reason.
        val finalizationNotice = when {
            researchAllowancesExhausted ->
                AgentRunEvent.Notice("The requested research allowance is exhausted. Finishing with the evidence already collected.", persistent = false)
            allResults.any { it.errorCode == "GITHUB_USER_STOP" } ->
                AgentRunEvent.Notice("Stopped at your decision. Retained work is available for review.", persistent = true)
            combinedWorkBudgetExhausted -> {
                val denial = allResults.firstOrNull { it.combinedWorkBudgetExhausted }?.let(::toolResultText).orEmpty()
                AgentRunEvent.Notice(denial.ifBlank { "Combined work allowance exhausted. Finishing with retained evidence." }, persistent = true)
            }
            toolCallBudgetExhausted && outputBudgetExhausted -> {
                val callUsed = sharedCallBudgetResult?.toolCallBudgetUsed ?: toolCallCount
                val callLimit = sharedCallBudgetResult?.toolCallBudgetLimit ?: executionToolCallLimit
                val configured = sharedCallBudgetResult?.toolCallBudgetConfigured ?: limits.maxToolCalls
                val reserve = sharedCallBudgetResult?.toolCallBudgetReserved ?: limits.finalResponseToolCallReserve.coerceAtLeast(0)
                val usedBytes = sharedOutputBudgetResult?.toolResultBudgetUsedBytes ?: limits.maxToolOutputBytes
                val limitBytes = sharedOutputBudgetResult?.toolResultBudgetLimitBytes ?: limits.maxToolOutputBytes
                AgentRunEvent.Notice(
                    "Shared tool budgets reached: $callUsed/$callLimit executable calls used " +
                        "($configured configured, $reserve reserved) and $usedBytes/$limitBytes result bytes used. " +
                        "Finishing with completed results; successful delegated research remains usable.",
                    persistent = true
                )
            }
            toolCallBudgetExhausted -> {
                val used = sharedCallBudgetResult?.toolCallBudgetUsed ?: toolCallCount
                val limit = sharedCallBudgetResult?.toolCallBudgetLimit ?: executionToolCallLimit
                val configured = sharedCallBudgetResult?.toolCallBudgetConfigured ?: limits.maxToolCalls
                val reserve = sharedCallBudgetResult?.toolCallBudgetReserved ?: limits.finalResponseToolCallReserve.coerceAtLeast(0)
                AgentRunEvent.Notice(
                    "Shared tool-call limit reached: $used/$limit executable calls used " +
                        "($configured configured, $reserve reserved). Finishing with completed results. " +
                        "Review the binding allowance before accepting additional work.",
                    persistent = true
                )
            }
            outputBudgetExhausted -> {
                val usedBytes = sharedOutputBudgetResult?.toolResultBudgetUsedBytes ?: limits.maxToolOutputBytes
                val limitBytes = sharedOutputBudgetResult?.toolResultBudgetLimitBytes ?: limits.maxToolOutputBytes
                AgentRunEvent.Notice(
                    "Tool-result byte budget reached: $usedBytes/$limitBytes bytes used. " +
                        "Finishing with completed results; successful delegated research remains usable.",
                    persistent = true
                )
            }
            unavailableCallsOnly ->
                AgentRunEvent.Notice(if (repeatLimited) "Repeated calls were stopped. Finishing with the findings already collected." else "Requested tools are unavailable for this response. Finishing with the findings already collected.", persistent = false)
            argumentRepairStalled ->
                AgentRunEvent.Notice("Repeated argument corrections made no progress. Finishing with retained evidence and the unresolved validation constraints.", persistent = false)
            repeatedReadsRequireFinalization ->
                AgentRunEvent.Notice("Repeated reads produced no new work. Finishing with the results already collected.", persistent = false)
            discoveryRequiresFinalization ->
                AgentRunEvent.Notice("Discovery made no progress after bounded attempts. Summarizing retained evidence and the recorded validation or availability blocker.", persistent = false)
            contextNearLimit ->
                AgentRunEvent.Notice("Context limit approaching. Finishing with the results already available.", persistent = false)
            roundLimitReached ->
                AgentRunEvent.Notice(ROUND_LIMIT_FINAL_RESPONSE_NOTICE, persistent = false)
            else -> null
        }
        if (finalizationNotice != null) {
            finalResponseRequested = true
            emit(finalizationNotice)
        }
        val remainingAllowance = ToolBudgetPolicy.remainingAllowance(executionToolCallLimit, toolCallCount)
        val shouldInjectWrapUp = ToolBudgetPolicy.shouldInjectWrapUpPrompt(executionToolCallLimit, limits, toolCallCount)

        if (mustFinalize && allResults.isNotEmpty()) {
            allResults[allResults.lastIndex] = when {
                researchAllowancesExhausted -> appendInstruction(allResults.last(), "The requested research allowance is exhausted. Answer from retained evidence now. Cite observed sources, identify gaps and avoid unsupported claims. Do not request more tools.")
                unavailableCallsOnly && repeatLimited -> appendInstruction(allResults.last(), "Repeated identical calls reached their safety limit. This does not establish that GitHub read or write tools are disabled. Report completed work and remaining actions accurately; do not claim edits or commits without successful tool receipts. Finish this response from retained evidence.")
                unavailableCallsOnly -> appendInstruction(allResults.last(), "These tools are disabled or unavailable. Use successful findings already collected to answer now. Do not request more tools in this response.")
                argumentRepairStalled -> appendInstruction(allResults.last(), "The same argument constraints remained invalid after the bounded correction attempt. Finish with verified results and identify the unresolved fields from validation_errors. No operation was dispatched for these rejections; do not claim a provider outage or disabled GitHub permissions.")
                repeatedReadsRequireFinalization -> appendInstruction(allResults.last(), "Repeated reads were skipped without acquiring new evidence. Summarize the results already collected and identify remaining gaps. Do not request more tools in this response.")
                discoveryRequiresFinalization -> appendInstruction(allResults.last(), "Discovery made no progress after bounded attempts. Report the recorded blocker and retained findings. Precheck rejections do not establish an empty catalog, disabled permissions or a GitHub outage. Do not repeat discovery in this response.")
                roundLimitReached -> appendInstruction(allResults.last(), ROUND_LIMIT_FINAL_RESPONSE_INSTRUCTION)
                contextNearLimit -> appendInstruction(allResults.last(), "The current task cannot fit its irreducible request and tool receipt in the resolved context allowance after compaction. Report the exact context blocker and retained work. Do not ask for a manual continuation that would repeat the same oversized request.")
                outputBudgetExhausted && toolCallBudgetExhausted ->
                    appendInstruction(allResults.last(), COMBINED_BUDGET_FINAL_RESPONSE_INSTRUCTION)
                outputBudgetExhausted -> appendInstruction(allResults.last(), OUTPUT_BUDGET_FINAL_RESPONSE_INSTRUCTION)
                else -> appendFinalResponseInstruction(allResults.last())
            }
        } else if (independentSourceAvailable && allResults.any { it.outputBudgetExhausted }) {
            allResults[allResults.lastIndex] = appendInstruction(allResults.last(), "The ordinary tool-result allowance is exhausted. Independently bounded, currently admitted search or page reads still have result capacity. Use those sources only if needed; do not repeat the exhausted ordinary tool. All call, context and permission limits still apply.")
        } else if (repeatedReadSuppression && allResults.isNotEmpty()) {
            allResults[allResults.lastIndex] = appendInstruction(allResults.last(), "This exact read produced no new evidence and remains suppressed. Follow its issued remote continuation, or use a different required action or unread range. Other authorized tools remain available within the current task budget. Workflow definitions do not establish executed checks or repository health.")
            emit(AgentRunEvent.Notice("Repeated reads were skipped. Continuing with remaining checks and unread pages.", persistent = false))
        } else if (suppressDiscovery && allResults.isNotEmpty()) {
            allResults[allResults.lastIndex] = appendInstruction(
                allResults.last(),
                if (repeatedSchemaHandoff) {
                    "A schema has been selected. Use an advertised GitHub operation next with its required arguments. Discovery is paused for this round so you can collect evidence."
                } else {
                    "Discovery made no progress. Use an independently admitted GitHub operation next with its required arguments."
                }
            )
            emit(AgentRunEvent.Notice("Repeated discovery is paused when a GitHub operation fits. Continuing with the available tools.", persistent = false))
        } else if (shouldInjectWrapUp && allResults.isNotEmpty()) {
            val wrapUpPrompt = ToolBudgetPolicy.buildWrapUpPrompt(remainingAllowance, combined = limits.combined != null)
            allResults[allResults.lastIndex] = appendInstruction(allResults.last(), wrapUpPrompt, countdown = true)
        }

        calls.zip(allResults).forEach { (call, result) ->
            if (call.callId !in publishedCallIds) {
                onToolResult?.invoke(call, result)
                // Deferred/precheck results were committed before finishBatch.
                onToolResultCommitted?.invoke(call, result)
                emit(AgentRunEvent.ToolFinished(call, result))
            }
        }
        // Retain bounded observations on ingress, including trace/retained payloads.
        val retentionBudget = limits.maxRetainedEvidenceTokens.coerceIn(1024, if (limits.githubTask) 262_144 else 32_000)
        val observations = exchanges + AgentToolExchange(calls, allResults.map { it.copy(traceContent = null, retainedContent = null) })
        val retained = prepareReplay(
            observations,
            retentionBudget,
            // Preserve complete evidence while it fits the retained budget.
            // Provider replay still enforces its independent, smaller allowance.
            limits.maxReplayResultTokens.coerceIn(64, 2048),
            requiredSavedPageDigests = savedResultRecovery?.pendingSavedPageDeliveries(observations, deliveredResultDigests).orEmpty()
        ).exchanges
        exchanges.clear()
        exchanges.addAll(retained)
        return BatchCompletion(replayTokens, unproductiveDiscoveryRounds, finalResponseRequested, allResults.any { !it.isError }, finalResponseReason, investigationStall)
    }

    private data class RoundResult(
        val calls: List<ProviderEvent.ToolCall> = emptyList(),
        val completed: Boolean = false,
        val failure: String? = null,
        val textEmitted: Boolean = false,
        val toolDefinitionsRejected: Boolean = false,
        val batchRejected: Boolean = false,
        val observedCalls: Int = 0,
        val progressDeadline: ProgressDeadlineOutcome? = null,
        val batchRejection: String? = null,
        val errorCode: String? = null,
        val failureTransportComplete: Boolean = false,
        val providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null,
        val taskOutcome: String? = null,
        val failureDetails: JsonObject? = null,
        val invocationId: String? = null,
        val applicationReportEmitted: Boolean = false,
        val evidenceCorrectionEligible: Boolean = false,
        val savedPageDelivery: Boolean = false,
        val savedPageReading: JsonObject? = null,
        val unacknowledgedSavedPages: Set<String> = emptySet(),
        val savedPageSourceAllowance: Int? = null,
        val intelligenceAnswer: String? = null,
        val cleanAnswerStop: Boolean = false
    )

    private fun recoverableRoundFailure(message: String, hasToolContext: Boolean): Boolean = (
        hasToolContext &&
            listOf(
                "reached its output limit",
                "reached the model output limit"
            ).any { message.contains(it, ignoreCase = true) }
        ) ||
        listOf(
            "Tool arguments were not valid JSON",
            "incomplete function call",
            "unparsed tool-call markup",
            "before completing the tool call",
            "connection abort",
            "connection reset",
            "temporarily overloaded",
            "timed out",
            "timeout has expired"
        ).any { message.contains(it, ignoreCase = true) }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.collectRound(
        session: AgentProviderSession,
        exposedDefinitions: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        remainingObserved: Int,
        successfulSearch: Boolean,
        searchToolNames: Set<String>,
        consumedCallIds: MutableSet<String>,
        deliveredResultDigests: MutableMap<String, String>,
        hasUnknownOutcome: Boolean,
        observedUnknownOutcomes: MutableMap<String, JsonObject>,
        replayLimit: Int = effectiveReplayTokens,
        requiredSavedPageDigests: Map<String, String?> = emptyMap(),
        savedPageReading: JsonObject? = null,
        intelligenceRequest: IntelligenceRunRequestScope? = null,
        captureIntelligenceAnswer: Boolean = false,
        answerOnlySynthesis: Boolean = false,
        physicalBudget: dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget? = null,
        canRecoverSavedPage: (Map<String, String?>, Int, Boolean) -> Boolean = { _, _, _ -> false }
    ): RoundResult {
        val calls = mutableListOf<ProviderEvent.ToolCall>()
        val admission = ToolRoundAdmission(minOf(MAX_BUFFERED_TOOL_CALLS, remainingObserved), maxSameTool = MAX_SAME_TOOL_CALLS_PER_RUN)
        var batchRejected = false
        var batchRejection: String? = null
        var parserObservedCalls = 0
        var completed = false
        var failure: String? = null
        var progressDeadline: ProgressDeadlineOutcome? = null
        var failureCode: String? = null
        var failureTransportComplete = false
        var taskOutcome: String? = null
        var failureDetails: JsonObject? = null
        var failureInvocationId: String? = null
        var providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null
        var textEmitted = false
        var applicationReportEmitted = false
        var evidenceCorrectionEligible = true
        var providerPayloadObserved = false
        val answerPresence = RoundAnswerPresence(session.isSourceTranslation)
        val intelligenceAnswer = if (captureIntelligenceAnswer) StringBuilder() else null
        var intelligenceAnswerOverflow = false
        var toolDefinitionsRejected = false
        val roundInput = ProviderUsageCounter()
        val roundOutput = ProviderUsageCounter()
        val roundTotal = ProviderUsageCounter()
        var roundRuntime: String? = null
        var roundDecodeSpeed: Double? = null
        var roundFinishReason: String? = null
        var nonAnswerStop = false
        var roundReasoningTokens: Long? = null
        var roundSettingsConfirmed = false
        val usageInvocationIds = linkedSetOf<String>()
        var unboundUsageObserved = false
        var deliveredCallIds: Set<String> = emptySet()
        var deliveredBodies: Map<String, String> = emptyMap()
        var deliveryOnly = false
        var unacknowledgedSavedPages = emptySet<String>()
        var savedPageSourceAllowance: Int? = null
        var completedReading: JsonObject? = null
        var readingRecovery: JsonObject? = null
        var invocationStage = "planning"
        var invocationStarted = false
        val replayDelivery = ToolReplayDeliveryScope()
        val synthesisScope = if (answerOnlySynthesis) AnswerOnlySynthesisScope() else kotlin.coroutines.EmptyCoroutineContext
        val synthesisBudget = if (answerOnlySynthesis) {
            val context = kotlinx.coroutines.currentCoroutineContext()
            val inherited = context[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
            dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget(
                minOf(limits.runTimeoutMillis, remainingTaskMillis?.invoke() ?: Long.MAX_VALUE, context[LocalMemoryWaitScope]?.taskDeadlineMillis?.minus(System.currentTimeMillis()) ?: Long.MAX_VALUE, inherited?.remainingMillis() ?: Long.MAX_VALUE, 300_000L).coerceAtLeast(0),
                java.util.concurrent.atomic.AtomicInteger(),
                requestLimit = 1,
                durableReservation = {
                    inherited?.acquireRequest()
                    true
                }
            )
        } else {
            physicalBudget
        }

        suspend fun emitRoundUsage() {
            if (roundInput.value == null && roundOutput.value == null && roundTotal.value == null && roundDecodeSpeed == null && roundFinishReason == null && !roundSettingsConfirmed && roundReasoningTokens == null) return
            emit(
                AgentRunEvent.Provider(
                    ProviderEvent.Usage(
                        inputTokens = roundInput.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                        outputTokens = roundOutput.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                        totalTokens = roundTotal.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                        cumulative = false,
                        decodeTokensPerSecond = roundDecodeSpeed,
                        finishReason = roundFinishReason,
                        effectiveSettingsConfirmed = roundSettingsConfirmed,
                        reasoningTokens = roundReasoningTokens?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                        inputSource = roundInput.source,
                        outputSource = roundOutput.source,
                        actualRuntime = roundRuntime,
                        phase = if (listOf(roundInput, roundOutput, roundTotal).filter { it.value != null }.all { it.phase == ProviderUsagePhase.FINAL }) ProviderUsagePhase.FINAL else ProviderUsagePhase.INTERIM,
                        invocationId = usageInvocationIds.singleOrNull().takeUnless { unboundUsageObserved }
                    )
                )
            )
        }

        // Keep provider failures separate from downstream collector failures. In
        // particular, never emit usage from finally after cancellation or a failed emit.
        flow {
            if (exchanges.isNotEmpty() && replayLimit <= 0) {
                emit(
                    ProviderEvent.Failed(
                        "No actionable tool receipt fits this request. Lower the stage output reservation or narrow the schemas before continuing; saved evidence was retained.",
                        errorCode = "REPLAY_EVIDENCE_REQUIRED",
                        failureDetails = kotlinx.serialization.json.buildJsonObject {
                            put("failed_stage", "planning")
                            put("dispatched", false)
                            put("failure_origin", "APPLICATION")
                            put("replay_budget_state", "NO_CONTINUATION_ALLOWANCE")
                            put("replay_allowance", replayLimit.coerceAtLeast(0))
                            put("replay_exchange_count", exchanges.size)
                        }
                    )
                )
                return@flow
            }
            val originalResults = exchanges.flatMap { it.results }.associateBy { it.callId }
            val mayStage = requiredSavedPageDigests.isNotEmpty() &&
                requiredSavedPageDigests.values.none { it == null } &&
                !hasUnknownOutcome &&
                !session.handlesToolsInternally &&
                limits.combined == null &&
                !verificationOnlyRequested
            if (savedPageReading != null || mayStage && requiredSavedPageDigests.size > 1) {
                // Private sessions intentionally accept neither tools nor exchange replay. Do not
                // inject restored plaintext notes after their masking/serialized-request boundary.
                dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
            }
            // Only reserve a new private note after full-page delivery actually fails.
            var sourceAllowance = (replayLimit - SavedPageReading.reservation(savedPageReading, false)).coerceAtLeast(0)
            if (sourceAllowance == 0 && savedPageReading != null) {
                emit(
                    ProviderEvent.Failed(
                        "Mandatory saved-page reading context does not fit this request. Saved pages and prior notes remain intact.",
                        errorCode = "REPLAY_EVIDENCE_REQUIRED",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "planning")
                            put("failure_origin", "APPLICATION")
                            put("dispatched", false)
                            put("replay_budget_state", "NO_CONTINUATION_ALLOWANCE")
                            put("replay_allowance", replayLimit)
                            put("source_allowance", sourceAllowance)
                            put("pending_saved_page_count", requiredSavedPageDigests.size)
                        }
                    )
                )
                return@flow
            }
            suspend fun project(required: Map<String, String?>, candidates: List<AgentToolExchange> = exchanges, control: ReplayControl? = null) = prepareReplay(candidates, sourceAllowance, limits.maxReplayResultTokens, consumedCallIds, deliveredResultDigests, required, control)
            fun delivered(projection: ReplayProjection) = projection.exchanges.flatMap { it.results }.filter { originalResults[it.callId]?.content == it.content }
            val issueControl = if (limits.githubTask && exchanges.isNotEmpty() && requiredSavedPageDigests.isEmpty()) {
                session.issueReplayProgress()?.let { progress ->
                    GitHubContinuationMemory.issueControl(exchanges, limits.githubTaskRequest, progress, sourceAllowance)
                }
            } else {
                null
            }
            var replay = project(requiredSavedPageDigests, control = issueControl)
            // Private reading and delivery-only filters may remove the original
            // control carrier. Preserve accepted full-history context independently.
            val replayControl = ReplayControl(replay.continuationMemory, replay.requiredAnnotations)
            var exact = delivered(replay)
            deliveredBodies = ToolResultDeliveryProof.capture(exact, replayRenderCache)
            val isolatedReading = mayStage && requiredSavedPageDigests.any { (id, digest) -> deliveredBodies[id] != digest }
            if (isolatedReading) {
                dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
                // Spend a private reading stage's allowance only on complete pairs
                // whose exact bytes this journal can acknowledge. A decorated final
                // page remains in the ordinary history, but cannot crowd out these reads.
                val journalBodies = checkpoint?.readingSourceBodies(exchanges.flatMap { it.calls }.associateBy { it.callId }, requiredSavedPageDigests)
                val eligible = journalBodies?.keys ?: requiredSavedPageDigests.keys
                val privateCandidates = exchanges.mapNotNull { exchange ->
                    val calls = exchange.calls.filter { it.callId in eligible }
                    if (calls.isEmpty()) return@mapNotNull null
                    val results = exchange.results.filter { it.callId in eligible }.map { result ->
                        journalBodies?.get(result.callId)?.let { result.copy(content = it) } ?: result
                    }
                    AgentToolExchange(calls, results)
                }
                if (privateCandidates.isEmpty()) {
                    // Reopen missing journal pages before fitting mandatory control;
                    // there is no exact source result available to carry it yet.
                    unacknowledgedSavedPages = requiredSavedPageDigests.keys
                    return@flow
                }
                val privateResults = privateCandidates.flatMap { it.results }.associateBy { it.callId }
                fun privateDelivery(projection: ReplayProjection) = projection.exchanges.flatMap { it.results }.filter {
                    privateResults[it.callId]?.content == it.content
                }
                sourceAllowance = (replayLimit - SavedPageReading.reservation(savedPageReading, true)).coerceAtLeast(0)
                if (sourceAllowance > 0) {
                    replay = project(requiredSavedPageDigests, privateCandidates, replayControl)
                    exact = privateDelivery(replay)
                    deliveredBodies = ToolResultDeliveryProof.capture(exact, replayRenderCache)
                } else {
                    emit(
                        ProviderEvent.Failed(
                            "The saved reading context leaves no space for another page.",
                            errorCode = "REPLAY_EVIDENCE_REQUIRED",
                            failureDetails = buildJsonObject {
                                put("failed_stage", "planning")
                                put("failure_origin", "APPLICATION")
                                put("dispatched", false)
                                put("replay_budget_state", "SAVED_PAGE_EXCEEDS_ALLOWANCE")
                                put("replay_missing_record", "BODY_ALLOWANCE")
                                put("source_allowance", 0)
                                put("replay_allowance", replayLimit)
                                put("pending_saved_page_count", requiredSavedPageDigests.size)
                            }
                        )
                    )
                    return@flow
                }
                if (eligible.none { deliveredBodies[it] == requiredSavedPageDigests[it] }) {
                    val first = eligible.mapNotNull(privateResults::get)
                        .filter { ToolResultDeliveryProof.digest(it.content, replayRenderCache) == requiredSavedPageDigests[it.callId] }
                        .minByOrNull { replayRenderCache.measure(it.content).tokens }
                    if (first != null) {
                        val sourceCall = privateCandidates.asSequence().flatMap { it.calls.asSequence() }.first { it.callId == first.callId }
                        val singlePage = AgentToolExchange(listOf(sourceCall), listOf(first))
                        replay = project(mapOf(first.callId to requiredSavedPageDigests[first.callId]), listOf(singlePage), replayControl)
                        exact = privateDelivery(replay)
                        deliveredBodies = ToolResultDeliveryProof.capture(exact, replayRenderCache)
                    }
                }
                if (eligible.size < requiredSavedPageDigests.size) {
                    deliveredBodies = deliveredBodies.filterKeys { it in eligible }
                    if (eligible.none { deliveredBodies[it] == requiredSavedPageDigests[it] }) {
                        unacknowledgedSavedPages = requiredSavedPageDigests.keys - eligible
                        return@flow
                    }
                }
            }
            val owed = requiredSavedPageDigests.filter { (id, digest) -> digest == null || deliveredBodies[id] != digest }
            deliveryOnly = isolatedReading && owed.size < requiredSavedPageDigests.size
            if (deliveryOnly) deliveredBodies = deliveredBodies.filterKeys { it in requiredSavedPageDigests && it !in owed }
            deliveredCallIds = if (deliveryOnly) deliveredBodies.keys else exact.mapTo(mutableSetOf()) { it.callId }
            val rawReplayTokens = replay.rawTokens
            val replayExchanges = if (deliveryOnly) {
                replay.exchanges.mapNotNull { exchange ->
                    val calls = exchange.calls.filter { it.callId in deliveredBodies }
                    calls.takeIf { it.isNotEmpty() }?.let { AgentToolExchange(it, exchange.results.filter { result -> result.callId in deliveredBodies }) }
                }
            } else {
                replay.exchanges
            }
            if (owed.isNotEmpty() && !deliveryOnly) {
                val measured = owed.mapNotNull { (id, digest) ->
                    originalResults[id]?.takeIf { digest != null && ToolResultDeliveryProof.digest(it.content, replayRenderCache) == digest }
                        ?.let { replayRenderCache.measure(it.content).tokens }
                }
                val smallest = measured.minOrNull()
                val pairCosts = owed.mapNotNull { (id, digest) ->
                    ToolReplayPreparation.minimumRequiredPairTokens(exchanges, id, digest, replayRenderCache, replayControl)
                }
                val smallestPair = pairCosts.minOrNull()
                val state = when {
                    owed.any { (id, digest) -> digest == null || originalResults[id] == null } -> "SAVED_PAGE_BODY_UNAVAILABLE"
                    pairCosts.size == owed.size && smallestPair != null && smallestPair > sourceAllowance -> "SAVED_PAGE_EXCEEDS_ALLOWANCE"
                    else -> "SAVED_PAGE_DELIVERY_MISMATCH"
                }
                // The native resize planner already reserves 512 tokens for framing.
                // Charge only the excess when one measured page needs more control.
                val exceedsAllowance = state == "SAVED_PAGE_EXCEEDS_ALLOWANCE"
                val recoveryAllowance = if (exceedsAllowance && owed.size == 1 && smallestPair != null && smallest != null) {
                    (sourceAllowance - (smallestPair - smallest - 512).coerceAtLeast(0)).coerceAtLeast(0)
                } else {
                    sourceAllowance
                }
                if (mayStage && canRecoverSavedPage(owed, recoveryAllowance, exceedsAllowance)) {
                    unacknowledgedSavedPages = owed.keys
                    savedPageSourceAllowance = recoveryAllowance
                    return@flow
                }
                val pageIds = owed.keys.take(3).filter { it.matches(Regex("[A-Za-z0-9_.:-]{1,96}")) }.joinToString(", ")
                val recovery = when (state) {
                    "SAVED_PAGE_BODY_UNAVAILABLE" -> {
                        val liveObservation = exchanges.any { exchange ->
                            exchange.calls.any { it.callId in owed && dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) in setOf("github_pr", "github_issue", "github_ci", "github_release", "github_watch_checks") }
                        }
                        if (liveObservation) {
                            "The original GitHub observation is unavailable. A separately authorized read can report current state. Reconcile any previously submitted change without repeating it."
                        } else {
                            "The original saved page body is unavailable. Its pinned source could not be verified against the authorized checkpoint."
                        }
                    }
                    "SAVED_PAGE_EXCEEDS_ALLOWANCE" -> "The smallest outstanding page needs at least $smallestPair estimated tokens including its original call and result framing, and the source allowance is $sourceAllowance. Narrow the requested range or authorize more context."
                    else -> "The delivered saved page does not match its expected body. Restore the exact page from the saved checkpoint before continuing."
                }
                emit(
                    ProviderEvent.Failed(
                        recovery + if (pageIds.isEmpty()) "" else " Outstanding page receipts: $pageIds.",
                        errorCode = "REPLAY_EVIDENCE_REQUIRED",
                        taskOutcome = "BLOCKED",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "planning")
                            put("dispatched", false)
                            put("logical_continuation_allowed", false)
                            put("failure_origin", "APPLICATION")
                            put("replay_budget_state", state)
                            val missing = owed.entries.firstOrNull { (id, digest) -> digest == null || originalResults[id] == null } ?: owed.entries.first()
                            put(
                                "replay_missing_record",
                                when {
                                    missing.value == null -> "EXPECTED_BODY_DIGEST"
                                    originalResults[missing.key] == null -> "SAVED_PAGE_BODY"
                                    state == "SAVED_PAGE_EXCEEDS_ALLOWANCE" -> "BODY_ALLOWANCE"
                                    else -> "PROJECTION_MATCH"
                                }
                            )
                            replaySource(exchanges, missing.key, missing.value)
                            put("pending_saved_page_count", owed.size)
                            smallest?.let { put("minimum_page_body_tokens", it) }
                            put("source_allowance", sourceAllowance)
                            put("replay_exchange_count", exchanges.size)
                            put("retryable", false)
                            put("replay_tokens", replay.compactedTokens)
                            put("replay_allowance", replayLimit)
                        }
                    )
                )
                return@flow
            }
            val compactedReplayTokens = replay.compactedTokens
            val compactionMicros = replay.compactionMicros
            if (rawReplayTokens > compactedReplayTokens && replayCompactionLogGate.shouldLog(rawReplayTokens, exchanges.size, compactionMicros)) {
                AppLogRecorder.record(
                    "Agent",
                    "PRIMARY_REPLAY_COMPACTED · rawTokens=$rawReplayTokens · replayTokens=$compactedReplayTokens · savedTokens=${rawReplayTokens - compactedReplayTokens} · exchanges=${exchanges.size} · budget=$replayLimit · compactionUs=$compactionMicros · tokenCounts=ESTIMATED · retainedEvidenceIndependent=true · logPolicy=EXPONENTIAL_HIGH_WATER"
                )
            }
            if (compactedReplayTokens > replayLimit) {
                AppLogRecorder.record(
                    "Agent",
                    "PRIMARY_REPLAY_BUDGET_OVERRUN · replayTokens=$compactedReplayTokens · budget=$replayLimit · exchanges=${exchanges.size}",
                    "W"
                )
                emit(
                    ProviderEvent.Failed(
                        "The exact saved tool-call identities do not fit the replay allowance. Increase the available context or reduce the request's output reservation before resuming; saved tool results remain intact.",
                        errorCode = "REPLAY_EVIDENCE_REQUIRED",
                        taskOutcome = "BLOCKED",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "planning")
                            put("dispatched", false)
                            put("failure_origin", "APPLICATION")
                            put("replay_budget_state", "COMPACTED_IDENTITIES_EXCEED_ALLOWANCE")
                            put("replay_exchange_count", exchanges.size)
                            put("retryable", false)
                            put("replay_tokens", compactedReplayTokens)
                            put("replay_allowance", replayLimit)
                        }
                    )
                )
                return@flow
            }
            // Include synchronous stream construction failures in the upstream boundary.
            val readingSources = if (deliveryOnly) SavedPageReading.sources(exchanges, deliveredBodies) else null
            val readingContext = readingSources?.let { SavedPageReading.fitPreviousForAppend(savedPageReading, it, replayLimit) } ?: savedPageReading
            val noteBytes = readingSources?.let { SavedPageReading.noteAllowance(readingContext, it, replayLimit) }
            if (noteBytes != null && noteBytes == 0) {
                emit(
                    SavedPageDeliveryRound.blocked("No bounded space remains for the next saved-page reading note. Prior notes and pending source pages remain checkpointed.", "planning") {
                        put("replay_budget_state", "NO_CONTINUATION_ALLOWANCE")
                        put("pending_saved_page_count", requiredSavedPageDigests.size)
                        put("replay_allowance", replayLimit)
                    }
                )
                return@flow
            }
            val (preparedExchanges, projectedTokens) = SavedPageReading.providerProjection(
                ToolReplayPreparation.retainRequiredAnnotations(replayExchanges, replayControl.requiredAnnotations),
                readingContext,
                noteBytes,
                replayLimit,
                replayRenderCache,
                protectedCallIds = ToolReplayEnvelopeBudget.pendingCallIds(exchanges) + requiredSavedPageDigests.keys + if (limits.githubTask) replayPriorityCallIds() else emptySet(),
                continuationMemory = replay.continuationMemory
            ) {
                dev.chungjungsoo.gptmobile.data.assist.OptionalAssistArtifacts.ready(it)
            }
            if (projectedTokens > replayLimit) {
                emit(
                    SavedPageDeliveryRound.blocked("The required tool results and retained task context exceed this request's replay allowance. No omitted result was acknowledged.", "planning") {
                        put("replay_budget_state", if (requiredSavedPageDigests.isNotEmpty() || savedPageReading != null || noteBytes != null) "SAVED_PAGE_EXCEEDS_ALLOWANCE" else "COMPACTED_IDENTITIES_EXCEED_ALLOWANCE")
                        put("pending_saved_page_count", requiredSavedPageDigests.size)
                        put("replay_allowance", replayLimit)
                        put("replay_tokens", projectedTokens)
                    }
                )
                return@flow
            }
            if (requiredSavedPageDigests.isNotEmpty()) {
                val onWire = ToolResultDeliveryProof.capture(preparedExchanges.flatMap { it.results }, replayRenderCache)
                val mismatch = requiredSavedPageDigests.keys.firstOrNull { it in deliveredBodies && onWire[it] != deliveredBodies[it] }
                if (mismatch != null) {
                    emit(
                        SavedPageDeliveryRound.blocked("The final provider projection changed a required saved page. Its original receipt is available for recovery.", "planning") {
                            put("replay_budget_state", "SAVED_PAGE_DELIVERY_MISMATCH")
                            put("replay_missing_record", "PROJECTION_MATCH")
                            replaySource(exchanges, mismatch, requiredSavedPageDigests[mismatch])
                            put("pending_saved_page_count", requiredSavedPageDigests.size)
                            put("replay_allowance", replayLimit)
                        }
                    )
                    return@flow
                }
            }
            val finalBodies = ToolResultDeliveryProof.capture(preparedExchanges.flatMap { it.results }, replayRenderCache)
            deliveredBodies = deliveredBodies.filter { (id, digest) -> finalBodies[id] == digest }
            if (!deliveryOnly) deliveredBodies = ToolResultDeliveryProof.preserveNativeDelivery(exact, deliveredResultDigests, deliveredBodies)
            deliveredCallIds = deliveredCallIds.intersect(ToolReplayEnvelopeBudget.retainedExactCallIds(exact, preparedExchanges))
            val exchangeError = AgentContractValidation.exchangeError(preparedExchanges)
            if (exchangeError != null) {
                emit(
                    ProviderEvent.Failed(
                        exchangeError,
                        errorCode = "TOOL_EXCHANGE_INVALID",
                        failureDetails = kotlinx.serialization.json.buildJsonObject {
                            put("failed_stage", "planning")
                            put("dispatched", false)
                        }
                    )
                )
            } else {
                invocationStage = "model_invocation"
                invocationStarted = true
                emitAll(
                    (
                        if (deliveryOnly) {
                            SavedPageDeliveryRound.read(
                                session,
                                preparedExchanges,
                                requireNotNull(noteBytes),
                                sourceCallIds = requireNotNull(readingSources).keys,
                                retainRecovery = { readingRecovery = it }
                            ) { notes ->
                                completedReading = SavedPageReading.append(readingContext, requireNotNull(readingSources), notes, recovery = readingRecovery)
                            }
                        } else {
                            PreparedTurn.freeze(exposedDefinitions, preparedExchanges).stream(session)
                        }
                        )
                        .onEach { event ->
                            // Observe ownership before buffering can make mixed lineage UNKNOWN.
                            // Legacy bare text remains eligible; owned output cannot become a draft again.
                            if (event is ProviderEvent.CombinedAnswer ||
                                event is ProviderEvent.TextDelta &&
                                event.lineage.origin != OutputOrigin.MODEL_TEXT &&
                                event.lineage.origin != OutputOrigin.UNKNOWN
                            ) {
                                evidenceCorrectionEligible = false
                            }
                        }
                        .let { output ->
                            if (session.isSourceTranslation) output.withSourceTranslationOutputGuard() else output.withAssistantTextMarkupGuard(successfulSearch || session.hasPreparedSearchEvidence, searchToolNames, allowControlJsonText = session.allowsControlJsonText)
                        }
                )
            }
        }.flowOn(replayDelivery + (intelligenceRequest ?: kotlin.coroutines.EmptyCoroutineContext) + (synthesisBudget ?: kotlin.coroutines.EmptyCoroutineContext) + synthesisScope).catch { error ->
            if (error is CancellationException || error is VirtualMachineError || error is ThreadDeath) throw error
            // Local replay preparation has not invoked the provider. Preserve its
            // typed resource pause for the existing durable memory-wait owner;
            // converting it to APP_ERROR would permanently stop resumable work.
            // Once invocation starts, retain the ordinary remote-outcome boundary.
            if (!invocationStarted && memoryDeferred(error) != null) throw error
            // Preparation may rebuild before any work. Once an earlier operation
            // is uncertain, retain this upstream failure for reconciliation instead
            // of losing the journal context at an outer preparation boundary.
            if (!hasUnknownOutcome && error is IllegalStateException && error.message?.startsWith("DISPATCH_POLICY_CHANGED:") == true) throw error
            if (error is ToolBatchOversizeException) {
                batchRejection = error.message
                batchRejected = true
                // A buffering wrapper may reject a batch before forwarding any
                // complete calls. Count its known call identities even when the
                // violated threshold describes bytes or same-tool repetition.
                val thresholdCount = if (error.threshold in setOf("STREAM_TOOL_SLOTS", "COMPLETE_CALL_COUNT")) error.observedValue ?: 0 else 0
                parserObservedCalls = maxOf(thresholdCount, error.completeCallIds ?: 0).coerceIn(0, 1024)
                return@catch
            }
            failureTransportComplete = false
            // Keep the first terminal provider failure; trailing transport errors
            // must not replace it or change the recovery decision.
            if (failure == null) {
                toolDefinitionsRejected = error is ToolDefinitionsRejectedException
                val network = dev.chungjungsoo.gptmobile.data.network.networkFailureKind(error)
                val classified = ErrorClassification.classify(error)
                val gatewayOutcomeUnknown = GatewayOutcomeRecovery.requiresReconciliation(error.message.orEmpty(), classified.errorCode)
                val localCircuitRejection = (error as? dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException)
                    ?.takeUnless { gatewayOutcomeUnknown }
                val persistenceFailure = generateSequence(error) { it.cause }.take(12)
                    .filterIsInstance<dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict>().firstOrNull()
                val typedRejection = persistenceFailure?.event() ?: AgentFailureEvidence.exception(error, providerPayloadObserved)
                val classifiedCode = ToolFailureMetadata.classify(error)
                // This boundary invokes the model, not an AgentTool. An unknown
                // exception cannot establish a tool failure or authorize replay.
                val fallbackCode = if (classifiedCode == "TOOL_FAILURE") {
                    if (invocationStarted) "PROVIDER_INVOCATION_FAILED" else "APP_ERROR"
                } else {
                    classifiedCode
                }
                failureDetails = typedRejection?.failureDetails ?: localCircuitRejection?.failureDetails(providerPayloadObserved) ?: kotlinx.serialization.json.buildJsonObject {
                    put(
                        "failed_stage",
                        when {
                            gatewayOutcomeUnknown -> "gateway_dispatch"
                            toolDefinitionsRejected -> "provider_admission"
                            network != dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind.UNKNOWN -> network.failedStage
                            else -> invocationStage
                        }
                    )
                    if (!invocationStarted) put("dispatched", false)
                    if (classifiedCode == "TOOL_FAILURE") {
                        put("retryable", false)
                        put("request_replay_allowed", false)
                        put("logical_continuation_allowed", false)
                        IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.AGENT_ROUND_CATCH)
                            .forEach { (key, value) -> put(key, value) }
                    }
                }
                failure = if (toolDefinitionsRejected) {
                    error.message ?: "Tools are unavailable for this model."
                } else {
                    failureCode = if (gatewayOutcomeUnknown) GatewayOutcomeRecovery.ERROR_CODE else typedRejection?.errorCode ?: ToolFailureMetadata.authorityCode(error) ?: fallbackCode
                    taskOutcome = typedRejection?.taskOutcome
                    failureTransportComplete = typedRejection?.transportComplete ?: false
                    typedRejection?.message ?: classified.userMessage
                }
            }
        }.transformWhile { event ->
            if (verificationOnlyRequested && (event is ProviderEvent.ToolCall || event is ProviderEvent.ToolResult)) {
                emit(
                    verificationOnlyFailure(
                        "Verification requested tool work. The request was blocked; saved receipts and unfinished operations remain unchanged.",
                        hasUnknownOutcome
                    )
                )
                false
            } else if (event is ProviderEvent.Failed && GatewayOutcomeRecovery.requiresReconciliation(event.message, event.errorCode)) {
                emit(event)
                false
            } else if (event is ProviderEvent.ToolCall && !admission.admit(event)) {
                batchRejection = admission.rejection?.message
                batchRejected = true
                false
            } else if (event is ProviderEvent.Failed && event.message.startsWith("TOOL_BATCH_OVERSIZE")) {
                batchRejection = event.message
                batchRejected = true
                false
            } else {
                emit(event)
                true
            }
        }.collect { event ->
            if (event is ProviderEvent.TextDelta || event is ProviderEvent.ThinkingDelta || event is ProviderEvent.ToolCall || event is ProviderEvent.ToolResult || event is ProviderEvent.CombinedAnswer) providerPayloadObserved = true
            if (event is ProviderEvent.Failed && GatewayOutcomeRecovery.requiresReconciliation(event.message, event.errorCode)) {
                failure = event.message
                failureCode = GatewayOutcomeRecovery.ERROR_CODE
                progressDeadline = event.progressDeadline
                failureTransportComplete = event.transportComplete
                providerLimit = event.providerLimit
                taskOutcome = event.taskOutcome
                failureDetails = event.failureDetails
                failureInvocationId = event.invocationId
                return@collect
            }
            if (failure != null && event !is ProviderEvent.Usage) {
                if (event is ProviderEvent.Failed && event.transportComplete && dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(event.message)) failureTransportComplete = true
                if (event == ProviderEvent.Completed && dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(failure.orEmpty())) failureTransportComplete = true
                return@collect
            }
            when (event) {
                is ProviderEvent.ToolCall -> {
                    if (!session.handlesToolsInternally) {
                        calls += event
                    } else {
                        emit(AgentRunEvent.Provider(event))
                    }
                }

                is ProviderEvent.ToolResult -> {
                    val receipt = AgentContractValidation.receipt(event.call.callId, event.result)
                    // Native providers execute their callbacks inside this round.
                    // Retain explicit receipt debt before observers or completion;
                    // a static read trait cannot erase a child's unresolved outcome.
                    if (ToolReconciliationEvidence.requiresReconciliation(receipt, replayableRead = true)) {
                        val signature = event.call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(event.call.arguments)
                        observedUnknownOutcomes.putIfAbsent(signature, ToolReconciliationEvidence.observation(event.call, receipt))
                    }
                    onToolResult?.invoke(event.call, receipt)
                    emit(AgentRunEvent.ToolFinished(event.call, ToolObservationRetention.bound(receipt)))
                }

                is ProviderEvent.Failed -> {
                    failure = event.message
                    progressDeadline = event.progressDeadline
                    failureCode = event.errorCode
                    failureTransportComplete = event.transportComplete
                    taskOutcome = event.taskOutcome
                    // The producer owns this terminal event. Chat observes delivery separately.
                    failureDetails = event.failureDetails
                    failureInvocationId = event.invocationId
                    providerLimit = event.providerLimit
                }

                is ProviderEvent.Notice -> emit(AgentRunEvent.Notice(event.message, event.persistent, event.researchDelivery, event.executionRequest))

                is ProviderEvent.Usage -> {
                    // Private invocations have their own ledger entries. This event describes the public provider round.
                    if (event.advisoryRole != null) return@collect
                    if (event.invocationId == null) unboundUsageObserved = true else usageInvocationIds += event.invocationId
                    event.reasoningTokens?.let { tokens ->
                        roundReasoningTokens = if (event.cumulative) maxOf(roundReasoningTokens ?: 0L, tokens.toLong()) else (roundReasoningTokens ?: 0L) + tokens
                    }
                    event.decodeTokensPerSecond?.let { roundDecodeSpeed = it }
                    event.finishReason?.let {
                        roundFinishReason = it
                        if (it.lowercase() !in setOf("stop", "end_turn", "completed", "response.completed")) nonAnswerStop = true
                    }
                    roundSettingsConfirmed = roundSettingsConfirmed || event.effectiveSettingsConfirmed
                    roundRuntime = event.actualRuntime ?: roundRuntime
                    roundInput.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
                    roundOutput.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
                    val totalSource = if (event.inputSource == event.outputSource) {
                        event.outputSource
                    } else if (measuredUsageSource(event.inputSource, event.phase) && measuredUsageSource(event.outputSource, event.phase)) {
                        "mixed_reported"
                    } else {
                        "estimated"
                    }
                    roundTotal.accept(event.totalTokens, event.cumulative, totalSource, event.phase)
                }

                ProviderEvent.Completed -> {
                    completed = true
                    val needsOutputBoundary = answerPresence.finish()
                    textEmitted = answerPresence.hasAnswer
                    if (needsOutputBoundary) emit(AgentRunEvent.RoundOutputBoundary)
                }

                else -> {
                    if (event is ProviderEvent.TextDelta && intelligenceAnswer != null && !intelligenceAnswerOverflow) {
                        if (event.text.length > IntelligenceRunControlScope.MAX_REVIEW_CHARACTERS - intelligenceAnswer.length) {
                            intelligenceAnswer.clear()
                            intelligenceAnswerOverflow = true
                        } else {
                            intelligenceAnswer.append(event.text)
                        }
                    }
                    if (event is ProviderEvent.CombinedAnswer) {
                        // This is the whole delivered body, including finalization
                        // paths that emitted no provisional deltas. Treating it as
                        // empty would dispatch a second writer after publication.
                        answerPresence.replace(event.text)
                        textEmitted = answerPresence.hasAnswer
                    } else if (event is ProviderEvent.TextDelta) {
                        answerPresence.accept(event.text)
                        textEmitted = answerPresence.hasAnswer
                    }
                    if (event is ProviderEvent.TextDelta && event.text.isNotBlank() && event.lineage.origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT) {
                        applicationReportEmitted = true
                    }
                    emit(AgentRunEvent.Provider(event))
                }
            }
        }
        // Do not emit from finally: a cancelled or failed consumer cannot accept
        // another event. Genuine provider failures still retain observed usage.
        emitRoundUsage()
        if (unacknowledgedSavedPages.isNotEmpty()) return RoundResult(unacknowledgedSavedPages = unacknowledgedSavedPages, savedPageSourceAllowance = savedPageSourceAllowance)
        if (!completed) {
            // A failed round can be followed by an authorized recovery round.
            // Close its public progress parser before any subsequent answer.
            if (answerPresence.finish()) emit(AgentRunEvent.RoundOutputBoundary)
            textEmitted = answerPresence.hasAnswer
            if (failure == null && !batchRejected) {
                // A flow can close without an exception or terminal event. Its
                // provisional calls cannot become an executable batch.
                failure = "The response stream ended before completion. Any partial answer is retained."
                failureCode = "INCOMPLETE_PROVIDER_STREAM"
                failureDetails = buildJsonObject {
                    put("failed_stage", "response_stream")
                    put("partial_output_preserved", textEmitted)
                    put("request_replay_allowed", false)
                    if (calls.isNotEmpty() || textEmitted) put("logical_continuation_allowed", false)
                }
            }
        }
        if (!replayDelivery.acknowledgesCallerBodies) {
            // A nested continuation can replace replay with a projected protocol
            // or prose. Its completion proves neither these original bodies nor
            // private notes derived from them reached the provider unchanged.
            if (deliveryOnly) return RoundResult(unacknowledgedSavedPages = requiredSavedPageDigests.keys)
            deliveredCallIds = emptySet()
            deliveredBodies = emptyMap()
        }
        if (!verificationOnlyRequested &&
            completed &&
            failure == null &&
            (deliveredCallIds.any { it !in consumedCallIds } || deliveredBodies.any { (id, digest) -> deliveredResultDigests[id] != digest })
        ) {
            if (deliveryOnly) {
                val reading = requireNotNull(completedReading)
                SavedPageReading.requireAppend(savedPageReading, reading, deliveredBodies.keys)
                SavedPageReading.validate(reading, SavedPageReading.fingerprints(savedPageReading) + exchanges.flatMap { it.calls }.associate { it.callId to ToolHandoffReceipt.fingerprint(it) }, deliveredResultDigests + deliveredBodies)
            }
            if (checkpoint?.markConsumed(deliveredCallIds, deliveredBodies, completedReading.takeIf { deliveryOnly }) == false) {
                return RoundResult(unacknowledgedSavedPages = deliveredBodies.keys)
            }
            consumedCallIds += deliveredCallIds
            deliveredResultDigests.putAll(deliveredBodies)
            val retainedDigests = SavedPageReading.retainDeliveryDigests(
                deliveredResultDigests,
                completedReading.takeIf { deliveryOnly } ?: savedPageReading
            )
            deliveredResultDigests.clear()
            deliveredResultDigests.putAll(retainedDigests)
        }
        return RoundResult(calls, completed, failure, textEmitted, toolDefinitionsRejected, batchRejected, maxOf(admission.observed, parserObservedCalls), progressDeadline, batchRejection, failureCode, failureTransportComplete, providerLimit, taskOutcome, failureDetails, failureInvocationId ?: usageInvocationIds.singleOrNull().takeUnless { unboundUsageObserved }, applicationReportEmitted, evidenceCorrectionEligible = evidenceCorrectionEligible, savedPageDelivery = deliveryOnly && completed && failure == null, savedPageReading = completedReading, intelligenceAnswer = intelligenceAnswer?.toString()?.takeUnless { intelligenceAnswerOverflow || !evidenceCorrectionEligible }, cleanAnswerStop = roundFinishReason != null && !nonAnswerStop)
    }

    private fun toolResultText(result: AgentToolResult): String = when (val content = result.content) {
        is ToolResultContent.Text -> content.text
        is ToolResultContent.Json -> content.value.toString()
        is ToolResultContent.ResourceLinks -> content.links.joinToString("\n") { it.uri }
    }

    private fun countsTowardToolFailureCircuit(result: AgentToolResult): Boolean {
        if (!result.isError ||
            !result.dispatched ||
            result.combinedWorkBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.toolCallBudgetExhausted ||
            ToolResultEnvelope.isAuthorizationRejection(result.errorCode)
        ) {
            return false
        }
        val text = when (val content = result.content) {
            is ToolResultContent.Text -> content.text
            is ToolResultContent.Json -> content.value.toString()
            is ToolResultContent.ResourceLinks -> content.links.joinToString("\n") { it.uri }
        }.lowercase()
        return CONTROL_FAILURE_MARKERS.none(text::contains)
    }

    private fun updateFailureCircuits(
        executableCalls: List<ProviderEvent.ToolCall>,
        executedResults: List<AgentToolResult>,
        consecutiveToolFailures: MutableMap<String, Int>,
        blockedReadScopes: MutableSet<String>,
        advancedPartialReadIds: Set<String>,
        failureScope: (ProviderEvent.ToolCall) -> String
    ): Set<String> {
        val newlyBlockedTools = mutableSetOf<String>()
        // Count reliability once per tool per model round, not once per parallel
        // invocation. A single burst of four searches must not consume four
        // "consecutive failure" slots and instantly poison the tool for the turn.
        executableCalls.zip(executedResults)
            .groupBy(keySelector = { failureScope(it.first) }, valueTransform = { it.second })
            .forEach { (toolName, roundResults) ->
                // A page conversion, payment wall, document pin or range mismatch cannot
                // establish that a different URL on this host will fail.
                val healthResults = roundResults.filterNot {
                    it.isError && dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlRecovery.pageFailure(toolName, it.errorCode)
                }
                val failures = when {
                    healthResults.any { result -> result.isError && result.dispatched && !ToolResultEnvelope.isAuthorizationRejection(result.errorCode) && terminalToolFailure(toolResultText(result)) } -> MAX_CONSECUTIVE_TOOL_FAILURES
                    healthResults.any { !it.isError } -> 0
                    healthResults.any { it.callId in advancedPartialReadIds } -> 0
                    healthResults.none(::countsTowardToolFailureCircuit) -> consecutiveToolFailures[toolName] ?: 0
                    else -> (consecutiveToolFailures[toolName] ?: 0) + 1
                }
                consecutiveToolFailures[toolName] = failures
                if (failures >= MAX_CONSECUTIVE_TOOL_FAILURES) {
                    if ("|host=" in toolName || "|operation=" in toolName) {
                        blockedReadScopes += toolName
                        AppLogRecorder.record("Agent", "TOOL_FAILURE_CIRCUIT_OPEN · scope=$toolName · failures=$failures · otherHostsAvailable=true", "W")
                    } else {
                        newlyBlockedTools += toolName
                    }
                }
            }
        return newlyBlockedTools
    }

    private suspend fun executeToolBatch(
        calls: List<ProviderEvent.ToolCall>,
        tools: Map<String, AgentTool>,
        unknownOutcomes: MutableMap<String, JsonObject>,
        invalidatedAuthority: AtomicReference<AgentToolResult?>,
        completed: suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit,
        progress: suspend (ToolBatchProgress) -> Unit,
        dependencyPlan: List<ToolBatchNode>,
        restoredCompleted: Map<String, AgentToolResult>,
        contractRound: ToolContractRound
    ): List<AgentToolResult> {
        val intelligent = kotlinx.coroutines.currentCoroutineContext()[ChildBatchSchedulingScope] != null ||
            limits.githubTask ||
            limits.researchAcquisition ||
            calls.any {
                dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) != null || replayableRead(it, tools[it.name])
            }
        if (!intelligent) {
            val results = mutableListOf<AgentToolResult>()
            // Keep undispatched later chunks out of the cancellation race. The
            // dependency-aware scheduler below still owns one complete DAG.
            for (batch in calls.chunked(limits.maxToolCallsPerRound.coerceIn(1, 32))) {
                val receipts = executeLegacyToolBatch(batch, tools, unknownOutcomes, invalidatedAuthority, restoredCompleted, completed, contractRound)
                results += receipts
            }
            return results
        }
        val admittedIds = calls.mapTo(hashSetOf()) { it.callId }
        val nodesById = dependencyPlan.associateBy { it.call.callId }
        val fullPlan = calls.map { call ->
            nodesById[call.callId] ?: run {
                check(call.callId in restoredCompleted)
                ToolBatchNode(call, emptySet(), false)
            }
        }
        val blocked = fullPlan.filter { !admittedIds.containsAll(it.failureDependencies) }.mapTo(hashSetOf()) { it.call.callId }
        val nodes = fullPlan.map {
            it.copy(dependencies = it.dependencies.intersect(admittedIds), failureDependencies = it.failureDependencies.intersect(admittedIds))
        }
        return IntelligentToolBatch(kotlinx.coroutines.currentCoroutineContext()[AdaptiveBatchScope]?.window ?: AdaptiveBatchWindow(limits.maxConcurrentTools)).execute(
            nodes,
            dispatch = { call ->
                if (call.callId in blocked) {
                    val dependencies = nodesById.getValue(call.callId).failureDependencies
                    return@execute ToolDependencyDiagnostics.rejection(call.callId, ToolDependencyDiagnostics.State.DEFERRED, dependencies, dependencies - admittedIds, "A prerequisite was deferred by admission. This operation was not dispatched; replan after the missing read completes.")
                }
                val signature = call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments)
                suspend fun dispatch(): AgentToolResult = if (unknownOutcomes.containsKey(signature)) {
                    ToolReconciliationEvidence.blocked(call.callId, requireNotNull(unknownOutcomes[signature]))
                } else {
                    invalidatedAuthority.get()?.let { ToolFailureMetadata.authorityBlocked(call.callId, call.name, it) }
                        ?: executeBounded(call, tools[call.name], contractRound).also { if (ToolFailureMetadata.authorityCode(it) != null) invalidatedAuthority.compareAndSet(null, it) }
                }
                val interaction = AgentToolCapability.USER_DECISION in tools[call.name]?.definition?.capabilities.orEmpty()
                val result = if (interaction) dispatch().also { checkpoint?.complete(call, it) } else executeWithAdmission(call, tools[call.name]) { dispatch() }
                if (ToolFailureMetadata.authorityCode(result) != null) invalidatedAuthority.compareAndSet(null, result)
                if (ToolReconciliationEvidence.requiresReconciliation(result, replayableRead(call, tools[call.name]))) synchronized(unknownOutcomes) { unknownOutcomes.putIfAbsent(signature, ToolReconciliationEvidence.observation(call, result)) }
                result
            },
            completed = completed,
            progress = progress,
            restored = restoredCompleted
        )
    }

    private suspend fun executeLegacyToolBatch(
        calls: List<ProviderEvent.ToolCall>,
        tools: Map<String, AgentTool>,
        unknownOutcomes: MutableMap<String, JsonObject>,
        invalidatedAuthority: AtomicReference<AgentToolResult?>,
        restoredCompleted: Map<String, AgentToolResult>,
        completed: suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit,
        contractRound: ToolContractRound
    ): List<AgentToolResult> {
        val semaphore = Semaphore(limits.maxConcurrentTools.coerceIn(1, 32))
        val perTool = calls.map { it.name }.distinct().associateWith { Semaphore(1) }
        fun ownerOf(call: ProviderEvent.ToolCall): AgentToolExecutionOwner =
            (tools[call.name] as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT
        return coroutineScope {
            // One terminal outcome per worker fits without suspending a confirmed receipt.
            val channel = Channel<Result<Pair<ProviderEvent.ToolCall, AgentToolResult>>>(calls.size.coerceAtLeast(1))
            val receipts = linkedMapOf<String, AgentToolResult>()
            val observed = java.util.concurrent.ConcurrentHashMap<String, AgentToolResult>()
            val workers = mutableListOf<Job>()
            var nextCompletion = 0
            try {
                for (ownedCalls in calls.groupBy(::ownerOf).values) {
                    for (call in ownedCalls) {
                        workers += launch {
                            try {
                                val result = restoredCompleted[call.callId] ?: perTool.getValue(call.name).withPermit {
                                    semaphore.withPermit {
                                        val signature = call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments)
                                        suspend fun dispatch(): AgentToolResult {
                                            val result = if (unknownOutcomes.containsKey(signature)) {
                                                ToolReconciliationEvidence.blocked(call.callId, requireNotNull(unknownOutcomes[signature]))
                                            } else {
                                                invalidatedAuthority.get()?.let { ToolFailureMetadata.authorityBlocked(call.callId, call.name, it) }
                                                    ?: executeBounded(call, tools[call.name], contractRound)
                                            }
                                            if (ToolFailureMetadata.authorityCode(result) != null) invalidatedAuthority.compareAndSet(null, result)
                                            // The observer already has the authorized full receipt.
                                            // Preserve this result even if cancellation arrives while
                                            // the checkpoint finishes its non-cancellable save.
                                            observed[call.callId] = result
                                            return result
                                        }
                                        // A local question has its own durable answer. Keep its
                                        // checkpoint queued while waiting, so process death cannot
                                        // misclassify user input as an uncertain external write.
                                        val interaction = AgentToolCapability.USER_DECISION in tools[call.name]?.definition?.capabilities.orEmpty()
                                        val result = if (interaction) dispatch().also { checkpoint?.complete(call, it) } else executeWithAdmission(call, tools[call.name]) { dispatch() }
                                        if (ToolFailureMetadata.authorityCode(result) != null) invalidatedAuthority.compareAndSet(null, result)
                                        if (ToolReconciliationEvidence.requiresReconciliation(result, replayableRead(call, tools[call.name]))) synchronized(unknownOutcomes) { unknownOutcomes.putIfAbsent(signature, ToolReconciliationEvidence.observation(call, result)) }
                                        result
                                    }
                                }
                                observed[call.callId] = result
                                channel.trySend(Result.success(call to result))
                            } catch (cancelled: CancellationException) {
                                // Let the collector surface confirmed siblings before cancelling
                                // this batch; cancelling its scope here would discard queued results.
                                channel.trySend(Result.failure(cancelled))
                                throw cancelled
                            }
                        }
                    }
                    repeat(ownedCalls.size) {
                        val outcome = channel.receive()
                        val cancelled = outcome.exceptionOrNull() as? CancellationException
                        if (cancelled != null) {
                            workers.forEach { it.cancel(cancelled) }
                            workers.joinAll()
                            // Cancellation can leave a gap in model order. Publish only actual
                            // completed siblings, in their original relative order, then propagate
                            // cancellation unchanged without claiming the batch or run completed.
                            for (call in calls.drop(nextCompletion)) observed[call.callId]?.let { completed(call, it) }
                            throw cancelled
                        }
                        val (call, result) = outcome.getOrThrow()
                        receipts[call.callId] = result
                        // Dispatch ownership and completion timing must not change the public
                        // result order. Persisted observations do not wait for this visible prefix.
                        while (nextCompletion < calls.size) {
                            val next = calls[nextCompletion]
                            val ready = receipts[next.callId] ?: break
                            completed(next, ready)
                            nextCompletion++
                        }
                    }
                }
                calls.map { receipts.getValue(it.callId) }
            } finally {
                channel.close()
            }
        }
    }

    private fun appendInstruction(result: AgentToolResult, instruction: String, countdown: Boolean = false): AgentToolResult {
        SavedPageInstruction.append(result, instruction, countdown)?.let { return it }
        GitHubReplayRecovery.envelope(result.content)?.let { envelope ->
            val previous = (envelope["agent_instruction"] as? JsonPrimitive)?.content.orEmpty()
            if (previous.contains(instruction)) return result
            return result.copy(content = ToolResultContent.Json(kotlinx.serialization.json.JsonObject(envelope + ("agent_instruction" to JsonPrimitive(listOf(previous, instruction).filter { it.isNotBlank() }.joinToString("\n"))))))
        }
        val existing = when (val content = result.content) {
            is ToolResultContent.Text -> content.text
            is ToolResultContent.Json -> Json.encodeToString(content.value)
            is ToolResultContent.ResourceLinks -> Json.encodeToString(content.links.map { it.uri })
        }
        if (existing.contains(instruction)) return result
        return result.copy(content = ToolResultContent.Text("$existing\n\n$instruction"))
    }

    private fun appendFinalResponseInstruction(result: AgentToolResult): AgentToolResult = appendInstruction(result, FINAL_RESPONSE_INSTRUCTION)

    private fun instructFinalResponse(exchanges: MutableList<AgentToolExchange>, consumedCallIds: MutableSet<String>, instruction: String = WITHHELD_TOOLS_INSTRUCTION) {
        SavedPageInstruction.retireCountdown(exchanges)
        val previous = exchanges.lastOrNull() ?: return
        val result = previous.results.lastOrNull() ?: return
        val updated = appendInstruction(result, instruction)
        if (updated === result) return
        // The changed payload needs to reach the provider with its new instruction.
        consumedCallIds.remove(result.callId)
        exchanges[exchanges.lastIndex] = previous.copy(results = previous.results.dropLast(1) + updated)
    }

    private suspend fun executeBounded(
        call: ProviderEvent.ToolCall,
        tool: AgentTool?,
        contractRound: ToolContractRound
    ): AgentToolResult {
        val result = executeBoundedAuthorized(call, tool, contractRound)
        return tool?.let { kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]?.observePolicy(it.definition, result) } ?: result
    }

    private suspend fun executeBoundedAuthorized(
        call: ProviderEvent.ToolCall,
        tool: AgentTool?,
        contractRound: ToolContractRound
    ): AgentToolResult {
        if (tool == null) {
            return AgentToolResult(
                callId = call.callId,
                content = ToolResultContent.Text("Tool '${call.name}' is not assigned to this profile."),
                isError = true,
                errorCode = "TOOL_UNAVAILABLE",
                dispatched = false
            )
        }
        kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]?.rejection(call.callId, tool.definition)?.let { return it }
        try {
            dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport.requireExecution(tool)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (blocked: Exception) {
            return ToolFailureMetadata.authorityPrecheck(call.callId, call.name, blocked) ?: throw blocked
        }
        AgentContractValidation.admission(tool.definition, call.callId)?.let { return it }
        // Catalog selectors have the same bounded local normalization in both
        // runner-owned and budget-owned execution. Keep the provider invocation
        // unchanged; only the exact advertised selector may be canonicalized.
        val arguments = if (!tool.managesExecutionBudget) {
            ToolArgumentNormalization.declaredScalars(tool.argumentCatalog()?.canonicalArguments(call.arguments) ?: call.arguments, tool.definition)
        } else {
            call.arguments
        }
        val contractWire = call.contractWireIdentity()
        val contractIdentity = ToolContractIdentity(
            call.callId,
            tool.definition,
            contractRound.definition(call.name),
            tool.definition,
            tool.definition,
            call.arguments,
            arguments,
            ToolContractIdentity.presentation(contractRound, contractWire),
            contractWire
        )
        if (!tool.managesExecutionBudget) {
            val errors = ToolArgumentValidator.errors(arguments, tool.definition.inputSchema)
            if (errors.isNotEmpty()) return contractIdentity.attach(requireNotNull(kotlinx.coroutines.currentCoroutineContext()[ToolArgumentRepairScope]).budget.rejection(call.callId, tool.definition, arguments, errors, searchValidationOwner = tool.searchValidationOwner, catalog = tool.argumentCatalog()), executed = false)
        }
        val replayableRead = replayableRead(call.copy(arguments = arguments), tool)
        val phoneInterruption = PhoneIndexInterruption(call)
        var observedReceipt: AgentToolResult? = null
        var retryContext: dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance.OperationScope? = null
        fun withRetryReceipt(result: AgentToolResult): AgentToolResult {
            val saved = retryContext?.let { runCatching { it.receipt() }.getOrNull() } ?: return result
            return result.copy(
                executionReceipt = buildJsonObject {
                    result.executionReceipt?.forEach { (key, value) -> put(key, value) }
                    put("retry_allowance", saved)
                    val notBefore = maxOf(
                        (saved["retry_not_before_ms"] as? JsonPrimitive)?.longOrNull ?: 0,
                        (result.executionReceipt?.get("retry_not_before_ms") as? JsonPrimitive)?.longOrNull ?: 0
                    )
                    if (notBefore > 0) put("retry_not_before_ms", notBefore)
                }
            )
        }
        return try {
            if (replayableRead) {
                val remaining = minOf(limits.runTimeoutMillis, remainingTaskMillis?.invoke() ?: Long.MAX_VALUE)
                if (checkpoint == null && (call.callId.startsWith("transport-wake-") || call.callId.startsWith("transport-read-"))) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read checkpoint is unavailable; no request was sent.")
                }
                try {
                    val retainedOperation = checkpoint?.retainedRetryOperation(
                        call.copy(arguments = arguments),
                        kotlinx.coroutines.currentCoroutineContext()[GitHubTransportResumeContext]?.checkpoint?.binding
                    )
                    retryContext = if (retainedOperation != null) {
                        retryAllowance.resumeOperation(retainedOperation, remaining)
                    } else {
                        retryAllowance.operation(call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(arguments), remaining)
                    }
                    checkpoint?.retainRetryOperation(call, arguments, requireNotNull(retryContext).rootOperationKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted) {
                    throw failure
                } catch (failure: Exception) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The original read retry binding could not be retained; no request was sent.", failure)
                }
            }
            // A delegated child can have different data permissions. Capture only
            // this call's authorized receipt, never its private intermediate calls.
            val result = kotlinx.coroutines.withContext(
                contractRound + ToolContractInvocation(call.callId, call.name, contractWire) + dev.chungjungsoo.gptmobile.data.agent.tool.SharedGitHubDiscovery.from(call) + phoneInterruption + (retryContext ?: kotlin.coroutines.EmptyCoroutineContext) + ToolReceiptObserver { observedCall, receipt ->
                    if (observedCall.callId == call.callId && observedCall.name == call.name && observedCall.arguments == arguments) {
                        observedReceipt = ToolFailureMetadata.receipt(AgentContractValidation.receipt(call.callId, withRetryReceipt(receipt)), call.name, replaySafe = replayableRead)
                        onToolResult?.invoke(call, withRetryReceipt(receipt))
                    }
                }
            ) {
                if (contractIdentity.changed(tool.definition)) return@withContext contractIdentity.rejection()
                if (!tool.managesExecutionBudget && limits.toolTimeoutMillis < Long.MAX_VALUE) {
                    withTimeoutOrNull(limits.toolTimeoutMillis) {
                        tool.execute(call.callId, arguments)
                    } ?: phoneInterruption.close() ?: AgentToolResult(
                        callId = call.callId,
                        content = ToolResultContent.Text("Tool '${call.name}' timed out after ${limits.toolTimeoutMillis} ms."),
                        isError = true,
                        errorCode = if (replayableRead) "READ_DEADLINE" else "TIMEOUT_OUTCOME_UNKNOWN"
                    )
                } else {
                    tool.execute(call.callId, arguments)
                }
            }
            val receipt = ToolFailureMetadata.receipt(AgentContractValidation.receipt(call.callId, withRetryReceipt(result)), call.name, replaySafe = replayableRead)
                .let { if (tool.managesExecutionBudget) it else contractIdentity.attach(it) }
                .let { if (limits.githubTask) ToolHandoffReceipt.identifySource(it) else it }
                .let { if (arguments != call.arguments) ToolArgumentNormalization.retain(it, arguments, ToolArgumentNormalization.Kind.SCHEMA_CANONICALIZATION) else it }
            val attributed = kotlinx.coroutines.currentCoroutineContext()[TaskObjectiveScope]?.observePolicy(tool.definition, receipt) ?: receipt
            observedReceipt = attributed
            onToolResult?.invoke(call, attributed)
            ToolObservationRetention.bound(if (tool.managesExecutionBudget) attributed else attributed.copy(content = boundContent(attributed.content)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: dev.chungjungsoo.gptmobile.data.research.ResearchProviderDeferred) {
            throw error
        } catch (error: Exception) {
            if (memoryDeferred(error) != null) throw error
            if (error is dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected && ToolFailureMetadata.authorityCode(error) == null) {
                val rejected = ToolResultEnvelope.error(call.callId, error.code, error.message.orEmpty())
                return if (tool.managesExecutionBudget) rejected else contractIdentity.attach(rejected)
            }
            val retained = observedReceipt?.let {
                ToolFailureMetadata.withAuthorityFailure(it, error, "delivery")
                    ?: it.takeIf { result -> !result.dispatched && result.errorCode == "TOOL_CONTRACT_CHANGED" }
            }
            val result = retained ?: AgentToolResult(
                callId = call.callId,
                content = ToolResultContent.Text(error.message ?: "Tool '${call.name}' failed."),
                isError = true,
                errorCode = if (error is dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted) {
                    "RETRY_ALLOWANCE_EXHAUSTED"
                } else if (replayableRead) {
                    ToolFailureMetadata.classify(error)
                } else {
                    "DISPATCH_OUTCOME_UNKNOWN"
                },
                dispatched = error !is dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted ||
                    observedReceipt?.dispatched == true ||
                    retryContext?.hasDispatchIntent == true
            ).let { ToolExceptionEvidence.attach(ToolFailureMetadata.withAuthorityFailure(it, error, "tool_execution") ?: it, error, "tool_execution") }
                .let { ToolFailureMetadata.receipt(it, call.name, diagnosticCode = ToolFailureMetadata.classify(error), replaySafe = replayableRead) }
            val accounted = withRetryReceipt(result).let {
                // Retry restoration can refuse before a budget-owned executor
                // runs. Preserve its inner chain when present; identify this
                // local refusal when no executor could have produced one.
                if (tool.managesExecutionBudget && (it.executionReceipt?.get("tool_contract_chain") as? JsonArray)?.isNotEmpty() == true) it else contractIdentity.attach(it)
            }
            ToolObservationRetention.bound(if (tool.managesExecutionBudget) accounted else accounted.copy(content = boundContent(accounted.content)))
        } finally {
            phoneInterruption.close()
        }
    }

    private suspend fun executeWithAdmission(call: ProviderEvent.ToolCall, tool: AgentTool?, dispatch: suspend () -> AgentToolResult): AgentToolResult {
        val journal = checkpoint ?: return dispatch()
        return journal.executeAdmitted(
            call,
            replayableRead(call, tool),
            limits.taskObjective?.objectiveVersion,
            tool?.definition?.let(ToolContractFingerprint::definition),
            dispatch
        )
    }

    private fun replayableRead(call: ProviderEvent.ToolCall, tool: AgentTool?): Boolean =
        ToolReplaySafety.isReplayableRead(call.name, call.arguments, tool)

    private fun boundContent(content: ToolResultContent): ToolResultContent = ToolObservationRetention.content(content, limits.maxToolOutputBytes.coerceIn(0, 256 * 1024))

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        val result = StringBuilder()
        var index = 0
        var bytes = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val chunk = String(Character.toChars(codePoint))
            val chunkBytes = chunk.toByteArray(StandardCharsets.UTF_8).size
            if (bytes + chunkBytes > maxBytes) break
            result.append(chunk)
            bytes += chunkBytes
            index += Character.charCount(codePoint)
        }
        return result.toString()
    }

    private fun failed(code: String, message: String) = AgentRunEvent.Provider(ProviderEvent.Failed(message, errorCode = code))

    companion object {
        private const val MAX_SAME_TOOL_CALLS_PER_RUN = 24
        private const val MAX_CONSECUTIVE_TOOL_FAILURES = 3
        private const val SPENT_READER = "spent-reader:"

        /** The investigation guard reports a stall after this many rounds without new evidence. */
        private const val STALLED_ROUNDS = 4
        private val CONTROL_FAILURE_MARKERS = listOf(
            "tool-call allowance is exhausted",
            "tool result budget exhausted",
            "tool-result byte budget exhausted",
            "tool-call limit reached",
            "tool permission was denied",
            "permission was denied",
            "github_write_blocked",
            "github_not_found_or_hidden",
            "a github token is required",
            "reached the per-response repeat limit",
            "do not retry this call in the same response",
            "delegation was canceled for this turn",
            "delegation was canceled. continue this turn",
            "canceled by parent",
            "cancelled by parent"
        )
        const val TOOLS_UNAVAILABLE_MESSAGE = "Tools unavailable for this model."
        const val FINAL_RESPONSE_NOTICE = "Tool-call limit is approaching; generating a final response."
        private const val FULL_READING_NOTICE = "The notes from the pages read so far fill the space of this model. Answering from them. Pages that were not read are not covered."
        const val ROUND_LIMIT_FINAL_RESPONSE_NOTICE =
            "Agent work-round limit reached; generating a final response with the results already available."
        const val ROUND_LIMIT_FINAL_RESPONSE_INSTRUCTION =
            "The model/tool work-round allowance is exhausted. Do not request more tools. " +
                "Use the available findings to answer now. If additional tool work is required, " +
                "briefly state what remains and ask the user to reply exactly \"continue\"."
        const val WITHHELD_TOOLS_INSTRUCTION =
            "Continue with a text answer and no further tool calls. Report verified outcomes from saved receipts, the concrete failure and any unfinished work. " +
                "Do not claim changes were applied without a successful receipt or repeat a completed action. " +
                "The app withheld the tools for this answer only: do not say that a connection or tool is missing or unavailable unless a receipt shows it."
        const val ANSWER_TIME_INSTRUCTION =
            "The time limit of this task is close. Write the complete answer now, without further tool calls. " +
                "Lead with the results that the saved receipts verify, then list briefly what was not checked. " +
                "Do not claim changes were applied without a successful receipt, and do not say that a tool or connection is missing."
        const val COMBINED_BUDGET_FINAL_RESPONSE_INSTRUCTION =
            "The shared tool-call and tool-result byte budgets are exhausted for this response. Do not request more tools. " +
                "Use every successful result already returned, including completed delegated research, to answer the user's request now. " +
                "Do not claim research failed merely because the shared budgets are exhausted. " +
                "Ask the user to continue only if essential evidence is still missing."
        const val OUTPUT_BUDGET_FINAL_RESPONSE_INSTRUCTION =
            "The tool-result byte budget is exhausted for this response. Do not request more tool output. " +
                "Use every successful result already returned, including completed delegated research, to answer the user's request now. " +
                "Do not claim research failed merely because additional result bytes cannot be collected. " +
                "Ask the user to continue only if essential evidence is still missing."
        const val FINAL_RESPONSE_INSTRUCTION =
            "The tool-call allowance is exhausted for this response. Do not request more tools. " +
                "Use every successful result already returned, including completed delegated research, to answer the user's request now. " +
                "Do not claim research failed merely because no further calls are available. " +
                "Ask the user to continue only if essential evidence is still missing."
    }
}
