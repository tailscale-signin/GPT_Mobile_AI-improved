package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.GitHubProviderResumeContext
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolExchangeCompactor
import dev.chungjungsoo.gptmobile.data.agent.UnsentCapacityReplan
import dev.chungjungsoo.gptmobile.data.agent.captureProviderInvocation
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Keep in-flight drafts private. Completed findings can accompany the immutable verdict as unverified text. */
internal class GitHubVerifiedSession(
    private val delegate: AgentProviderSession,
    private val evidence: GitHubEvidenceBook,
    private val task: String,
    private val inputLimit: () -> Int,
    private val openVerifier: suspend (String) -> AgentProviderSession,
    private val validatePublication: suspend () -> Unit,
    private val progress: suspend (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val privateReviewCandidate: () -> String? = { null },
    private val authorizedTools: List<AgentToolDefinition> = emptyList(),
    private val lifecycle: (dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind) -> Unit = {},
    private val resumeCommitSha: String? = null,
    private val resumeRequestKey: String = task,
    private val gatewayDiagnostic: (suspend () -> String)? = null,
    private val onPublication: suspend (JsonObject) -> Unit = {},
    private val remainingToolCalls: () -> Int? = { null },
    private val executionCallLimit: Int? = null,
    private val currentRequest: String = task,
    private val openExecutionContinuation: (suspend (String) -> AgentProviderSession)? = null,
    private val resumeClaimExtraction: Boolean = false,
    private val verificationOnlyRequested: Boolean = false,
    private val awaitOwnedDescendants: suspend (Long) -> Boolean = { true },
    private val independentPatchReview: (suspend (JsonObject) -> AgentProviderSession?)? = null,
    measuredRoutingTokens: suspend () -> Int? = { null },
    private val workspaceHead: String? = null,
    private val continuationBudget: (() -> GitHubContinuationBudget)? = null,
    private val sourceDeliveryRecords: suspend () -> List<String> = { emptyList() },
    private val verificationBudgetChanged: (Int, Int) -> Unit = { _, _ -> },
    private val claimOutputAllowance: () -> Int? = { null },
    private val finalAnswerPolicy: FinalGitHubAnswerPolicy = FinalGitHubAnswerPolicy.APPLICATION_REPORT,
    private val openFinalExplanation: (suspend (String) -> AgentProviderSession)? = null,
    private val finalExplanationExecution: suspend (String) -> JsonObject? = { null },
    private val finalExplanationInputLimit: () -> Int = { inputLimit() },
    private val finalExplanationOutputAllowance: () -> Int? = { null },
    private val deferTransportWait: (suspend (GitHubTransportWait.Plan) -> ProviderEvent.Failed?)? = null,
    private val transportResume: JsonObject? = null,
    private val openReviewSynthesis: (suspend (String) -> AgentProviderSession)? = null,
    private val reviewSynthesisBudget: (() -> GitHubContinuationBudget)? = null,
    private val independentSpecialistReview: (suspend (Map<String, JsonObject>, Long) -> JsonObject?)? = null,
    private val toolsExplicitlyDisabled: Boolean = false,
    private val conversationDiagnostic: GitHubCompoundAnalysis.Report? = null,
    private val openReadReplan: (suspend (String) -> AgentProviderSession)? = null,
    private val collectionRunId: String? = null,
    private val issueEffort: IntelligenceEffort? = null,
    private val pendingDecision: () -> GitHubChatDecision? = { null }
) : AgentProviderSession by delegate {
    override val handlesToolResultRecovery: Boolean = GitHubTestChecklist.integration(task) ||
        GitHubTaskContinuity.reportOnly(currentRequest) ||
        GitHubTaskContinuity.diagnostic(currentRequest) ||
        GitHubLookupRoute.request(task)?.let { it.route == GitHubLookupRoute.COMMITS && !it.exhaustive && (it.requestedCount ?: 10) <= 100 } == true
    private val ciDiagnosis = GitHubCiObservationReport.matches(task)
    private var readOnlyEvidenceRecovery = false
    private var reservedVerificationReads = false
    private var lastChecklist: JsonObject? = null
    private var progressRetainedAt: Long? = null
    private var retainedChecklist: JsonObject? = null
    private var checklistRetainedAt: Long? = null
    private var initialReceiptIds: Set<String>? = null
    private var initiallyVerifiedComplete = false
    private val readProgress = GitHubReadRoundProgress(detectFailedReads = evidence.nextActionMode == GitHubNextActionMode.ACTIVE)
    private var replannedReader: AgentProviderSession? = null
    private var replanBoundary: String? = null
    private var completedDecisionMillis = 0L
    private val capabilityRequest = GitHubCapabilityRequest.from(currentRequest)
    private val lookup = GitHubLookupRoute.request(task)
    private val issueIntake = GitHubIssueRemediation.requested(task)
    private val issueRepair = issueIntake && GitHubIssueRemediation.repairsRequested(task)
    private val placeIssues = issueIntake && GitHubIssueIntent.latestIssueBranch(task)
    private val issueWidth get() = GitHubIssueQueue.evaluateWidth(issueEffort, inputLimit())
    private var initialLookupIssued = false
    private var executionCorrectionAttempted = false
    private val correctionProgress = GitHubCorrectionProgress()
    private var progressCorrections = 0
    private var reviewWavesContinued = 0
    private val reviewNotes = mutableListOf<String>()
    private var transportWaited = false
    private var transportResumeHandled = false
    private var observedLoopRounds = (transportResume?.get("rounds_used") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 } ?: 0
    private var refreshDraft: String? = null
    private var retainedDraftLineage: Pair<String, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage>? = null
    private var providerStepResumed = false
    private var statusPlanTools: List<AgentToolDefinition> = emptyList()
    private var observedAdvertisedToolCount: Int? = null
    private var issueWork: GitHubIssueRemediation.Context? = null
    private var verificationOnlyAttempted = false
    private val evidenceRoutes = GitHubEvidenceRoutePolicy(measuredRunTokens = measuredRoutingTokens)
    private var lastReusedProof: Pair<String, Long>? = null
    private var executionProgressNotice: String? = null
    private var optionalAcquisitionAllowed = true
    private class ProgressCheckpointFailure(cause: Exception, val originalFailure: ProviderEvent.Failed?) : Exception(cause)

    override fun restoredLoopRounds(): Int = observedLoopRounds

    override fun observeLoopRound(rounds: Int) {
        if (rounds >= 0) observedLoopRounds = maxOf(observedLoopRounds, rounds)
    }

    private fun failureCauses(error: Throwable): List<Throwable> = buildList {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && size < 16 && seen.add(current)) {
            add(current)
            current = if (size < 16) current.cause else null
        }
    }

    /**
     * A read-only suite saves every receipt in each round, and the complete matrix follows from the
     * receipts. The verification projection and the checklist both repeat that matrix, so between
     * rounds they follow at a bounded distance. Every stop, failure and publication still saves at once.
     */
    private fun projectionDue(at: Long, retainedAt: Long?): Boolean =
        !GitHubTestChecklist.integration(task) ||
            !GitHubChecklistScope.readOnly(task) ||
            retainedAt == null ||
            at - retainedAt !in 0 until PROGRESS_INTERVAL_MILLIS

    private fun progressDue(): Boolean {
        val at = now()
        val due = projectionDue(at, progressRetainedAt)
        if (due) progressRetainedAt = at
        return due
    }

    private suspend fun retainChecklist(checkpoint: JsonObject, receipts: Map<String, JsonObject>, stopping: Boolean) {
        val at = now()
        if (receipts.isEmpty() || !stopping && !projectionDue(at, checklistRetainedAt) || checkpoint == retainedChecklist) return
        withContext(computationDispatcher) { evidence.retainChecklist(checkpoint) }
        retainedChecklist = checkpoint
        checklistRetainedAt = at
    }

    private suspend fun retainProgress(tools: List<AgentToolDefinition>, failure: ProviderEvent.Failed? = null) {
        try {
            withContext(computationDispatcher) {
                evidence.retainProgress(task, authorizedTools.ifEmpty { tools }, failure?.let { it.errorCode ?: "MODEL_GENERATION_FAILED" }, failure, remainingToolCalls())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val accessFailure = failureCauses(error).firstOrNull {
                it is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException ||
                    it is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
                    it is dev.chungjungsoo.gptmobile.data.agent.SavedEvidenceAccessDenied
            }
            if (accessFailure != null) {
                if (accessFailure is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException &&
                    failure != null &&
                    dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails).category in setOf("TOOL_OUTCOME_UNKNOWN", "GATEWAY_OUTCOME_UNKNOWN")
                ) {
                    throw ProgressCheckpointFailure(error, failure)
                }
                throw accessFailure
            }
            throw ProgressCheckpointFailure(error, failure)
        }
    }

    override suspend fun requiredToolAction(authorized: () -> List<AgentToolDefinition>): ProviderEvent.ToolCall? {
        if (toolsExplicitlyDisabled ||
            delegate.handlesToolsInternally ||
            verificationOnlyRequested ||
            resumeClaimExtraction ||
            GitHubTaskContinuity.diagnostic(currentRequest) ||
            GitHubTaskContinuity.reportOnly(currentRequest) ||
            !evidence.complete() ||
            evidence.taskAdmissionFailure() != null ||
            evidence.remainingTaskMillis() == 0L
        ) {
            return null
        }
        val (receipts, epoch) = evidence.snapshot()
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty() || unsettledOperations(receipts)) {
            return null
        }
        val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
        val current by lazy { authorized().filter { it.modelVisible && evidence.trustsTool(it.name) } }
        if (transportResume != null && !transportResumeHandled) {
            when (val resume = GitHubTransportWait.resume(transportResume, evidence.checkpointBinding(), current, receipts, now())) {
                is GitHubTransportWait.Resume.Ready -> return resume.call.takeIf { transportReadAllowed(it, current, receipts, reserve) }
                GitHubTransportWait.Resume.Consumed -> Unit
                else -> return null
            }
        }
        val remaining = remainingToolCalls()
        if (!GitHubChecklistBudget.acquisitionAllowed(receipts, remaining, reserve)) return null
        if (GitHubTestChecklist.integration(task) && GitHubChecklistScope.readOnly(task)) {
            // The runner can fit one action directly from a verified native catalog.
            // Keep the initial inventory and any missing/changed contracts on the
            // discovery path. The ordinary round still schedules and admits the read.
            if (receipts.isEmpty() || evidence.acceptedTaskRequest() == null) return null
            return withContext(computationDispatcher) {
                GitHubTestChecklist.focusRead(task, authorizedTools, current, receipts, remaining, reserve, now())
            }
        }
        if (GitHubStatusRequest.matches(task)) {
            val contract = evidence.acceptedPromptContract() ?: return null
            val repository = (contract["repository"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank) ?: return null
            val criteria = (contract["acceptance_criteria"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                ?.takeIf { it.isNotEmpty() } ?: return null
            val statusTools = current
            // Reuse the existing pre-fit admission path for this exact native
            // read. Generate still replans from the fitted advertised schema;
            // projection neither discovers a connection nor grants execution.
            return withContext(computationDispatcher) {
                val collected = collection(receipts, epoch)
                (
                    GitHubStatusRequest.nextCall(statusTools, collected, now(), epoch, task, repository, remaining, criteria, evidence.readProofMode == GitHubNextActionMode.ACTIVE)
                        ?: GitHubStatusRequest.confirmHead(statusTools, collected, now(), epoch, repository, remaining)
                    )?.takeIf { call ->
                    GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) &&
                        !GitHubAuthorizationBoundary.isBranchSelection(call.name, call.arguments) &&
                        statusTools.singleOrNull { it.name == call.name }?.let { ToolArgumentValidator.errors(call.arguments, it.inputSchema).isEmpty() } == true
                }
            }
        }
        if (placeIssues) {
            GitHubReviewComparison.plan(task, current, receipts, current, acquireSource = false, bindSourceOnly = true)?.nextCall?.let { return it }
        }
        if (issueRepair) {
            if (!initialLookupIssued) firstRepositoryObservation(current, emptyList())?.let { return it }
            issueReads(current, emptyList(), receipts, reserve, single = true).firstOrNull()?.let { return it }
            issueSourceRead(current, receipts, reserve)?.let { return it }
        }
        if (!GitHubReviewComparison.matches(task)) return null
        val reviewTools = current
        // This chooses a local admission obligation, not an execution. The runner
        // still fits the exact action and applies current authority before dispatch.
        return withContext(computationDispatcher) {
            GitHubReviewComparison.plan(
                task,
                reviewTools,
                receipts,
                reviewTools,
                resumeTurn = resumeRequestKey.takeIf { GitHubTaskContinuity.control(currentRequest) },
                nowMillis = now()
            )?.nextCall
        }
    }

    override suspend fun independentRecoveryAction(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): ProviderEvent.ToolCall? {
        if (
            !GitHubTestChecklist.integration(task) &&
            !issueRepair ||
            toolsExplicitlyDisabled ||
            delegate.handlesToolsInternally ||
            verificationOnlyRequested ||
            resumeClaimExtraction ||
            GitHubTaskContinuity.diagnostic(currentRequest) ||
            GitHubTaskContinuity.reportOnly(currentRequest) ||
            transportResume != null &&
            !transportResumeHandled ||
            !evidence.complete() ||
            evidence.taskAdmissionFailure() != null ||
            evidence.remainingTaskMillis() == 0L
        ) {
            return null
        }
        exchanges.forEach { exchange ->
            exchange.results.forEach { result ->
                exchange.calls.firstOrNull { it.callId == result.callId }?.let { evidence.observe(it, result) }
            }
        }
        if (!evidence.complete() || evidence.taskAdmissionFailure() != null) return null
        val receipts = evidence.snapshot().first
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty() || unsettledOperations(receipts)) return null
        val current = tools.filter { tool ->
            tool.modelVisible && evidence.trustsTool(tool.name) && authorizedTools.any { it.name == tool.name && it.modelVisible }
        }
        val remaining = remainingToolCalls()
        if (issueRepair && !GitHubTestChecklist.integration(task)) {
            val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
            if (!GitHubChecklistBudget.acquisitionAllowed(receipts, remaining, reserve)) return null
            return issueReads(current, exchanges, receipts, reserve, single = true).firstOrNull()
                ?: issueSourceRead(current, receipts, reserve)
                ?: evidence.nextPinnedSearchRead(receipts.keys, current, authorizedTools)?.takeIf { independentReadReady(it.name, it.arguments, receipts, now()) }
        }
        val budget = evidence.stageBudget(receipts, remaining, GitHubSelfTestFixtures.minimumCalls(authorizedTools))
        return withContext(computationDispatcher) {
            val reserve = (budget["verification_reserve"] as? JsonPrimitive)?.intOrNull ?: 0
            val at = now()
            if (GitHubChecklistScope.readOnly(task)) {
                // Match the next native round, including reads outside the current schema window.
                // This preview only postpones finalization. The real round rechecks admission.
                val authorized = authorizedTools.filter { it.modelVisible && evidence.trustsTool(it.name) }
                if (authorized.isEmpty() || GitHubIntegrationRunContext.invalidated(receipts, task)) return@withContext null
                // The runner can pin a verified contract itself. Offer the remaining read, not
                // a lookup for it: an earlier lookup of the same action would refuse the offer.
                val direct = GitHubTestChecklist.schedule(task, authorized, authorized, receipts, remaining, verificationReserve = reserve, nowMillis = at).read
                if (direct != null && independentReadReady(direct.name, direct.arguments, receipts, at) && !GitHubReadFrontier.alreadyRun(direct, receipts.values)) {
                    return@withContext direct
                }
                val plan = GitHubTestChecklist.schedule(task, authorized, current, receipts, remaining, verificationReserve = reserve, nowMillis = at)
                val next = plan.next ?: return@withContext null
                if (next.name == GitHubAuthorizedCatalog.TOOL) {
                    return@withContext next.takeIf { preparesIndependentRead(plan, receipts, at) }
                }
                return@withContext next.takeIf { independentReadReady(it.name, it.arguments, receipts, at) }
            }
            GitHubTestChecklist.nextIndependentRead(task, current, receipts, remaining, reserve, readyAtMillis = at)
        }
    }

    private fun independentReadReady(name: String, arguments: JsonObject, receipts: Map<String, JsonObject>, at: Long): Boolean {
        if (!GitHubAuthorizationBoundary.isReplayableRead(name, arguments) || GitHubAuthorizationBoundary.isBranchSelection(name, arguments)) return false
        val candidate = ProviderEvent.ToolCall("checklist-preview", name, arguments)
        return (GitHubTransportRecovery.retryNotBefore(receipts.values, candidate) ?: 0L) <= at &&
            !GitHubTransportRecovery.exhaustedRead(receipts.values, name, arguments)
    }

    private fun preparesIndependentRead(plan: GitHubChecklistSchedule.Plan, receipts: Map<String, JsonObject>, at: Long): Boolean {
        val candidates = plan.snapshot["candidates"] as? JsonArray ?: return false
        return candidates.filterIsInstance<JsonObject>().any { row ->
            val name = (row["tool"] as? JsonPrimitive)?.contentOrNull ?: return@any false
            val arguments = row["arguments"] as? JsonObject ?: return@any false
            row["discovery_selected"] == JsonPrimitive(true) &&
                (row["admission"] as? JsonPrimitive)?.contentOrNull in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED") &&
                independentReadReady(name, arguments, receipts, at)
        }
    }

    override suspend fun deferTransportRecovery(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? {
        val defer = deferTransportWait ?: return null
        if (toolsExplicitlyDisabled ||
            delegate.handlesToolsInternally ||
            verificationOnlyRequested ||
            resumeClaimExtraction ||
            GitHubTaskContinuity.diagnostic(currentRequest) ||
            GitHubTaskContinuity.reportOnly(currentRequest) ||
            transportResume != null &&
            !transportResumeHandled ||
            !evidence.complete() ||
            evidence.taskAdmissionFailure() != null ||
            remainingToolCalls()?.let { it > 0 } != true
        ) {
            return null
        }
        exchanges.forEach { exchange -> exchange.results.forEach { result -> exchange.calls.firstOrNull { it.callId == result.callId }?.let { evidence.observe(it, result) } } }
        if (!evidence.complete()) return null
        val receipts = evidence.snapshot().first
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty() || unsettledOperations(receipts)) {
            return null
        }
        val observedAt = now()
        val remaining = evidence.remainingTaskMillis()
        val current = authorizedTools.filter { it.modelVisible && evidence.trustsTool(it.name) }
        val plan = GitHubTransportWait.plan(
            evidence.checkpointBinding(),
            current,
            receipts,
            observedAt,
            remaining,
            absoluteTaskDeadlineMillis = (transportResume?.get("task_deadline_at_ms") as? JsonPrimitive)?.longOrNull
        ) ?: return null
        val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
        if (!transportReadAllowed(plan.call, current, receipts, reserve)) return null
        validatePublication()
        val failure = defer(plan.copy(roundsUsed = observedLoopRounds)) ?: return null
        return flowOf(failure)
    }

    override suspend fun hasReconciledOperations(operations: List<JsonObject>): Boolean {
        if (operations.isEmpty() || !evidence.complete()) return false
        validatePublication()
        val receipts = evidence.snapshot().first
        return evidence.complete() && GitHubExecutionLedger.settledForCompletion(receipts, operations, evidence.checkpointBinding())
    }

    private fun unsettledOperations(receipts: Map<String, JsonObject>): Boolean {
        val reconciled = GitHubExecutionLedger.reconciledReceiptIds(receipts)
        return receipts.any { (id, receipt) ->
            id !in reconciled &&
                GitHubExecutionLedger.receiptState(receipt) in setOf(GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME, GitHubExecutionLedger.ReceiptState.DISPATCHED)
        }
    }

    private fun transportReadAllowed(call: ProviderEvent.ToolCall, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, verificationReserve: Int): Boolean {
        val definition = tools.singleOrNull { it.name == call.name } ?: return false
        if (ToolArgumentValidator.errors(call.arguments, definition.inputSchema).isNotEmpty()) return false
        // Match ToolExecutionBudget: schema-backed live proof may use its
        // verification allocation, while fixture cleanup stays reserved.
        val liveVerification = call.arguments["verify_live"] == JsonPrimitive(true) &&
            (definition.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true
        return GitHubChecklistBudget.acquisitionAllowed(receipts, remainingToolCalls(), if (liveVerification) 0 else verificationReserve)
    }

    private suspend fun resumeTransportRead(tools: List<AgentToolDefinition>): Flow<ProviderEvent>? {
        val checkpoint = transportResume?.takeUnless { transportResumeHandled } ?: return null
        fun blocked(reason: String) = flowOf<ProviderEvent>(
            ProviderEvent.Failed(
                "The saved GitHub read could not resume from its recorded transport checkpoint.",
                errorCode = "GITHUB_TRANSPORT_RESUME_BLOCKED",
                taskOutcome = "BLOCKED",
                failureDetails = buildJsonObject {
                    put("failed_stage", "github_tool_transport_resume")
                    put("reason_code", reason)
                    checkpoint["failure_code"]?.let { put("original_failure_code", it) }
                    put("dispatched", false)
                    put("resume_allowed", false)
                    put("request_replay_allowed", false)
                    put("requires_reconciliation", reason == "RECONCILE_REMOTE_OUTCOME")
                    put("recovery_action", if (reason == "RECONCILE_REMOTE_OUTCOME") reason else "REVIEW_SAVED_RECOVERY")
                }
            )
        )
        if (delegate.handlesToolsInternally || verificationOnlyRequested || resumeClaimExtraction) return blocked("TRANSPORT_RESUME_MODE_CHANGED")
        val receipts = evidence.snapshot().first
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty()) return blocked("WAITING_FOR_APPROVAL")
        val current = authorizedTools.ifEmpty { tools }.filter { it.modelVisible && evidence.trustsTool(it.name) }
        return when (val resume = GitHubTransportWait.resume(checkpoint, evidence.checkpointBinding(), current, receipts, now())) {
            is GitHubTransportWait.Resume.Ready -> {
                val admitted = tools.singleOrNull { it.name == resume.call.name && it.modelVisible && evidence.trustsTool(it.name) }
                val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
                if (!transportReadAllowed(resume.call, current, receipts, reserve)) {
                    blocked("TRANSPORT_READ_ALLOWANCE_UNAVAILABLE")
                } else if (admitted == null || ToolArgumentValidator.errors(resume.call.arguments, admitted.inputSchema).isNotEmpty()) {
                    blocked("TRANSPORT_READ_SCHEMA_NOT_ADMITTED")
                } else {
                    validatePublication()
                    transportResumeHandled = true
                    flowOf(resume.call, ProviderEvent.Completed)
                }
            }
            is GitHubTransportWait.Resume.Waiting -> {
                val pending = GitHubTransportWait.restoredPlan(checkpoint, evidence.checkpointBinding(), current, receipts, now())
                    ?: return blocked("TRANSPORT_WAIT_CHECKPOINT_CHANGED")
                val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
                if (!transportReadAllowed(pending.call, current, receipts, reserve)) return blocked("TRANSPORT_READ_ALLOWANCE_UNAVAILABLE")
                validatePublication()
                deferTransportWait?.invoke(pending)?.let { flowOf(it) } ?: blocked("TRANSPORT_WAIT_OWNER_UNAVAILABLE")
            }
            is GitHubTransportWait.Resume.Blocked -> blocked(resume.reason)
            GitHubTransportWait.Resume.Consumed -> {
                transportResumeHandled = true
                null
            }
        }
    }

    /** This run's own live readings stay comparable while it is still collecting one snapshot. */
    private fun collection(receipts: Map<String, JsonObject>, epoch: Long): Map<String, JsonObject> =
        GitHubCollectionWindow.hold(receipts, collectionRunId, epoch, now())

    override suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? {
        val statusFromReceipts = GitHubStatusRequest.matches(task)
        if ((!ciDiagnosis && lookup == null && !issueIntake && !statusFromReceipts) ||
            verificationOnlyRequested &&
            !statusFromReceipts ||
            GitHubTaskContinuity.diagnostic(currentRequest) ||
            GitHubTaskContinuity.reportOnly(currentRequest)
        ) {
            return null
        }
        exchanges.forEach { exchange ->
            exchange.results.forEach { result ->
                exchange.calls.firstOrNull { it.callId == result.callId }?.let { evidence.observe(it, result) }
            }
        }
        if (!evidence.complete() || evidence.taskAdmissionFailure() != null) return null
        val (receipts, epoch) = evidence.snapshot()
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty() ||
            receipts.values.any {
                GitHubExecutionLedger.receiptState(it) in setOf(GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME, GitHubExecutionLedger.ReceiptState.DISPATCHED)
            }
        ) {
            return null
        }
        if (statusFromReceipts && receipts.isNotEmpty()) {
            // Native status proof can finish before optional saved-page replay. Waiting
            // for the tool allowance to run out lets that replay reopen an already
            // complete report and spend another model request on irrelevant pages.
            // Incomplete evidence still belongs to the ordinary collection planner;
            // only explicit finalization may publish it as a partial outcome.
            if (!verificationOnlyRequested &&
                remainingToolCalls() != 0 &&
                (
                    renderPublicationStatus(receipts, epoch)?.second?.get("completion_verified") != JsonPrimitive(true) ||
                        GitHubStatusRequest.confirmHead(
                            authorizedTools.filter { it.modelVisible && evidence.trustsTool(it.name) },
                            collection(receipts, epoch),
                            now(),
                            epoch,
                            (evidence.acceptedPromptContract()?.get("repository") as? JsonPrimitive)?.contentOrNull,
                            remainingToolCalls()
                        ) != null
                    )
            ) {
                return null
            }
            // Reuse the ordinary publisher, including its final revision and permission check.
            // It records partial per-criterion progress even with no model draft or call allowance.
            return publish(null, GitHubAcceptancePublicationEvidence.Entry.STATUS_SNAPSHOT)
        }
        val observed = (if (ciDiagnosis) renderCiObservation(receipts, epoch) else renderLookupObservation(receipts, epoch)) ?: return null
        if (observed.second["completion_verified"] != JsonPrimitive(true)) return null
        // Publication repeats the proof against the final receipt snapshot and current
        // authority. No replay body or verifier model is required for this response.
        val entry = when {
            ciDiagnosis -> GitHubAcceptancePublicationEvidence.Entry.CI_OBSERVATION
            issueIntake -> GitHubAcceptancePublicationEvidence.Entry.ISSUE_INTAKE
            observed.second["schema"] == JsonPrimitive("github.lookup-report.v1") -> GitHubAcceptancePublicationEvidence.Entry.LOOKUP_OBSERVATION
            else -> GitHubAcceptancePublicationEvidence.Entry.STATUS_SNAPSHOT
        }
        return publish(null, entry)
    }

    private suspend fun renderCiObservation(receipts: Map<String, JsonObject>, epoch: Long, checkSnapshotOnly: Boolean = false): Pair<String, JsonObject>? {
        val target = evidence.acceptedHeadSha(workspaceHead)
        val repository = (evidence.acceptedPromptContract()?.get("repository") as? JsonPrimitive)?.contentOrNull
        return withContext(computationDispatcher) {
            GitHubCiObservationReport.render(task, receipts, now(), epoch, checkSnapshotOnly, target, repository)
        }
    }

    private suspend fun renderLookupObservation(receipts: Map<String, JsonObject>, epoch: Long): Pair<String, JsonObject>? {
        if (lookup == null && !issueIntake) return null
        val contract = evidence.acceptedPromptContract() ?: return null
        val repository = (contract["repository"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (GitHubTaskContinuity.request(evidence.acceptedTaskRequest().orEmpty()) != GitHubTaskContinuity.request(task)) return null
        if (issueIntake) {
            val intake = evidence.issueRemediation(task) ?: return null
            return withContext(computationDispatcher) { GitHubIssueRemediation.emptyIntakeReport(task, intake, contract, receipts, now(), epoch) }
        }
        val branch = (contract["accepted_branch"] as? JsonPrimitive)?.contentOrNull
        return withContext(computationDispatcher) {
            if (Regex("(?i)\\bsummari[sz]e\\b").containsMatchIn(GitHubTaskContinuity.request(task))) {
                null
            } else {
                val at = now()
                GitHubLookupReport.render(task, receipts, at, epoch, repository, branch)
                    ?: GitHubLookupObservation.render(task, receipts, repository, branch, at, epoch)
            }
        }
    }

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound] != null) {
            validatePublication()
            val denied = evidence.taskAdmissionFailure()
            when {
                denied != null -> emit(denied)
                handlesToolResultRecovery || verificationOnlyRequested || delegate.handlesToolsInternally || tools.isNotEmpty() ->
                    emit(dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound.blocked("This session cannot admit a private saved-page read.", "provider_admission"))
                else -> emitAll(delegate.streamRound(emptyList(), exchanges))
            }
            return@flow
        }
        observedAdvertisedToolCount = null
        if (GitHubStatusRequest.matches(task)) statusPlanTools = tools
        val intent = dev.chungjungsoo.gptmobile.data.agent.CurrentRequestContract.from(GitHubTaskContinuity.request(task))
        if (intent.conversational) {
            emit(ProviderEvent.TextDelta(intent.acknowledgement(), dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
            emit(ProviderEvent.Completed)
            return@flow
        }
        exchanges.forEach { exchange -> exchange.results.forEach { result -> exchange.calls.firstOrNull { it.callId == result.callId }?.let { evidence.observe(it, result) } } }
        if (!evidence.complete()) {
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.EVIDENCE_RETENTION_INCOMPLETE, failureCode = "GITHUB_EVIDENCE_RETENTION_INCOMPLETE"))
            return@flow
        }
        if (GitHubTaskContinuity.diagnostic(currentRequest)) {
            validatePublication()
            val (receipts, _) = evidence.snapshot()
            emit(ProviderEvent.TextDelta(GitHubTaskContinuity.explain(evidence.diagnostic(), receipts), dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
            emit(ProviderEvent.Completed)
            return@flow
        }
        if (GitHubTaskContinuity.reportOnly(currentRequest)) {
            // Delivery of retained results cannot restart the checklist or replay writes.
            emitAll(deliverRetainedReport())
            return@flow
        }
        val admissionFailure = evidence.taskAdmissionFailure()
        if (admissionFailure != null) {
            val deadlineReached = admissionFailure.failureDetails?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")
            emitAll(
                publish(
                    null,
                    if (deadlineReached) GitHubAcceptancePublicationEvidence.Entry.TASK_DEADLINE else GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE,
                    failureCode = admissionFailure.errorCode,
                    originalFailure = if (deadlineReached) observeExpiredDeadline(admissionFailure) else admissionFailure
                )
            )
            return@flow
        }
        if (!toolsExplicitlyDisabled) {
            resumeTransportRead(tools)?.let { resumed ->
                emitAll(resumed)
                return@flow
            }
        }
        refreshVerificationCriteria(evidence.diagnostic())
        completeFromReceipts(emptyList())?.let { completed ->
            emitAll(completed)
            return@flow
        }
        if (verificationOnlyRequested) {
            // This explicit control cannot fall through to generation, discovery,
            // approval polling or tool acquisition even when its saved draft is absent.
            validatePublication()
            val previous = evidence.diagnostic()
            val receipts = evidence.snapshot().first
            val effective = previous?.let { GitHubEffectiveRecovery.resolve(evidence.prepareVerificationReport(it, receipts)) }
            val unsettled = receipts.values.any {
                GitHubExecutionLedger.receiptState(it) in setOf(
                    GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME,
                    GitHubExecutionLedger.ReceiptState.DISPATCHED,
                    GitHubExecutionLedger.ReceiptState.WAITING_FOR_APPROVAL
                )
            }
            val draft = evidence.retainedClaimExtraction()?.get("draft")
                ?.let { it as? JsonPrimitive }?.content?.takeIf(String::isNotBlank)
            if (verificationOnlyAttempted || effective?.verificationOnly != true || unsettled) {
                evidence.retainedAnswer(includeEarlierFindings = true)?.let { (body, _) ->
                    emit(ProviderEvent.TextDelta(body, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT)))
                }
                emit(
                    ProviderEvent.Failed(
                        "This saved checkpoint does not permit another verification-only pass. Review its retained recovery details before continuing.",
                        errorCode = "GITHUB_TASK_INCOMPLETE",
                        taskOutcome = "PARTIAL",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "acceptance_verification")
                            put("dispatched", false)
                            put("resume_allowed", false)
                            put("retryable", false)
                            put("request_replay_allowed", false)
                            effective?.let { put("effective_recovery", it.json()) }
                        }
                    )
                )
                return@flow
            }
            verificationOnlyAttempted = true
            progress("Verifying the saved result once; completed operations remain retained")
            // Empty continuation tools prohibit source refresh or execution repair.
            // A stale receipt or another verifier failure remains a partial result.
            emitAll(
                publish(
                    draft,
                    GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION,
                    verificationRestart = MAX_VERIFICATION_RESTARTS
                )
            )
            return@flow
        }
        if (toolsExplicitlyDisabled && (GitHubRequestCompletion.requiresRepositoryEvidence(task) || lookup != null || ciDiagnosis || issueIntake)) {
            validatePublication()
            // A partial retained receipt set cannot authorize fresh primary work
            // while the profile/chat has explicitly disabled tools. Saved-only
            // verification remains available under its current evidence and authority.
            val savedReceipts = evidence.snapshot().first
            val savedInput = evidence.prepareVerificationReport(evidence.diagnostic() ?: JsonObject(emptyMap()), savedReceipts)
            val savedDraft = if (resumeCommitSha == null &&
                (resumeClaimExtraction || GitHubTaskContinuity.control(currentRequest)) &&
                GitHubVerificationCheckpoint.canVerify(savedInput) &&
                !unsettledOperations(savedReceipts) &&
                GitHubPendingApproval.snapshot(savedReceipts).isEmpty()
            ) {
                evidence.retainedClaimExtraction()?.get("draft")
                    ?.let { it as? JsonPrimitive }?.content?.takeIf(String::isNotBlank)
            } else {
                null
            }
            if (savedDraft != null) {
                emitAll(publish(savedDraft, GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION))
            } else {
                val failure = GitHubVerificationPreparation.toolsDisabled()
                // The ordinary ledger preserves earlier unknown writes and approval
                // identities. This rejection describes only the blocked new attempt.
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE, failure.errorCode, failure))
            }
            return@flow
        }
        capabilityRequest?.let { request ->
            validatePublication()
            val receipts = evidence.snapshot().first
            val contracts = authorizedTools.ifEmpty { tools }
            val catalog = tools.filter { it.name == GitHubAuthorizedCatalog.TOOL && it.modelVisible && evidence.trustsTool(it.name) }
            if (request.scope != GitHubCapabilityRequest.Scope.FEATURES &&
                !delegate.handlesToolsInternally &&
                !resumeClaimExtraction &&
                catalog.isNotEmpty() &&
                remainingToolCalls()?.let { it > 0 } == true
            ) {
                GitHubAuthorizedCatalog.next(catalog, receipts, contracts)?.takeUnless { next ->
                    exchanges.any { exchange -> exchange.calls.any { it.callId == next.callId && it.name == next.name } }
                }?.let { page ->
                    // A blank discovery can fetch cold MCP schemas. Interface questions read the local catalog only.
                    val local = if (page.arguments.isEmpty()) page.copy(arguments = buildJsonObject { put("catalog_only", true) }) else page
                    if (dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(local.arguments, catalog.first().inputSchema).isEmpty()) {
                        emit(local)
                        emit(ProviderEvent.Completed)
                        return@flow
                    }
                }
            }
            val snapshot = GitHubAuthorizedCatalog.snapshot(receipts, contracts)
            val answer = GitHubCapabilityAnswer.render(request, tools, contracts, snapshot)
            emit(ProviderEvent.TextDelta(answer, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
            emit(ProviderEvent.Completed)
            return@flow
        }
        if (isGatewayIntegrationTask(task)) {
            validatePublication()
            val report = gatewayDiagnostic?.invoke() ?: "Gateway integration: unavailable. Configure an engineering gateway connection in GitHub settings."
            validatePublication()
            emit(ProviderEvent.TextDelta(report, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
            emit(ProviderEvent.Completed)
            return@flow
        }
        if (initialReceiptIds == null) {
            val initial = evidence.snapshot().first
            initialReceiptIds = initial.keys.toSet()
            correctionProgress.remember(GitHubExecutionContinuation.progressKeys(initial))
            initiallyVerifiedComplete = evidence.diagnostic()?.get("completion_verified") == kotlinx.serialization.json.JsonPrimitive(true)
        }
        val approvalReceipts = evidence.snapshot().first
        val pendingApprovals = GitHubPendingApproval.snapshot(approvalReceipts)
        if (pendingApprovals.isNotEmpty()) {
            GitHubApprovalContinuation.next(resumeRequestKey, tools, approvalReceipts, initialReceiptIds.orEmpty())?.let { call ->
                progress("Checking the existing saved approval; no commit is being repeated")
                emit(call)
                emit(ProviderEvent.Completed)
                return@flow
            }
            val saved = evidence.retainedAnswer()
            if (saved != null && GitHubTaskContinuity.control(currentRequest)) {
                validatePublication()
                val (body, verdict) = saved
                val approval = GitHubPendingApproval.reviewDescriptor(pendingApprovals) ?: JsonObject(emptyMap())
                fun approvalText(key: String) = (approval[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val taskId = approvalText("engineering_task_id")
                val cardId = approvalText("card_id")
                val branch = approvalText("branch")
                val patch = approvalText("patch_digest").take(12)
                val requiresInput = GitHubPendingApproval.requiresUserInput(pendingApprovals)
                val text = buildString {
                    if (requiresInput) {
                        append("## Waiting for approval\n\n")
                        append("Resolve the existing approval card")
                        if (cardId.isNotBlank()) append(" `$cardId`")
                        append(" before continuing. No commit has been published.\n\n")
                    } else {
                        append("## Completing approved fixture\n\n")
                        append("The approved fixture is being published. The saved task resumes after native verification.\n\n")
                    }
                    if (taskId.isNotBlank()) append("Task: `$taskId`\n")
                    if (branch.isNotBlank()) append("Branch: `$branch`\n")
                    if (patch.isNotBlank()) append("Patch: `$patch`\n")
                    if (requiresInput) append("Choose Approve & Commit, Reject, or Keep fixture on that card. Generic Continue is paused while approval is pending.\n\n")
                    append(body)
                }
                val delivered = evidence.retainVerdict(
                    JsonObject(
                        verdict + buildJsonObject {
                            put("task_outcome", "WAITING_FOR_APPROVAL")
                            put("task_state", "WAITING_FOR_APPROVAL")
                            put("stop_code", "WAITING_FOR_APPROVAL")
                            put("approval_state", "WAITING_FOR_APPROVAL")
                            put("blocking_condition", "WAITING_FOR_APPROVAL")
                            put("completion_verified", false)
                            put("pending_approvals", pendingApprovals)
                            put("user_input_required", requiresInput)
                            put("response_delivered", true)
                            put("response_sha256", GitHubEvidenceBook.digest(text))
                            put("delivery_mode", "RETAINED_APPROVAL_CHECKPOINT")
                        }
                    )
                )
                onPublication(delivered)
                emit(ProviderEvent.TextDelta(text, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT)))
                emit(
                    ProviderEvent.Failed(
                        if (requiresInput) "Review the saved change to continue." else "The approved fixture is being published. The saved task resumes after native verification.",
                        errorCode = "WAITING_FOR_APPROVAL",
                        transportComplete = true,
                        taskOutcome = "WAITING_FOR_APPROVAL",
                        failureDetails = GitHubPendingApproval.failureDetails(pendingApprovals)
                    )
                )
            } else {
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.APPROVAL_CHECKPOINT))
            }
            return@flow
        }
        if (!providerStepResumed && currentCoroutineContext()[GitHubProviderResumeContext] != null) {
            providerStepResumed = true
            retainProgress(tools)
            deliverDraftRound(collectDraft(delegate, tools, exchanges), tools, exchanges)
            return@flow
        }
        if (recoverGraphIndex(tools)) return@flow
        if (GitHubTestChecklist.integration(task)) {
            val receipts = evidence.snapshot().first
            val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls())
            if (remaining == null || remaining > GitHubChecklistBudget.cleanupReserve(receipts)) {
                GitHubSelfTestGraph.statusForSavedIndex(tools, receipts.values.toList(), resumeRequestKey)?.let { call ->
                    validatePublication()
                    progress("Checking the saved repository indexing job; independent checks can continue")
                    emit(call)
                    emit(ProviderEvent.Completed)
                    return@flow
                }
            }
        }
        refreshDraft?.let { draft ->
            refreshDraft = null
            emitAll(publish(draft, GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION, continuationTools = tools, continuationExchanges = exchanges))
            return@flow
        }
        if (resumeCommitSha == null && (resumeClaimExtraction || GitHubTaskContinuity.control(currentRequest))) {
            val saved = evidence.retainedClaimExtraction()
            val draft = (saved?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
            if (draft != null) {
                val previous = evidence.diagnostic()
                if (GitHubDraftDelivery.hiddenByEarlierVersion(previous) && !evidence.hasDraftDelivery()) retainDraftDelivery(draft, GitHubDraftDelivery.State.FINISHED)
                val resumeAcceptance = saved["pending"] == JsonPrimitive(false) &&
                    GitHubTaskContinuity.control(currentRequest) &&
                    (previous?.get("execution_ledger") as? JsonObject)?.get("recovery") == JsonPrimitive("RESUME_UNFINISHED_WORK") &&
                    previous["verification_failure"] in setOf(JsonPrimitive("GITHUB_TASK_INCOMPLETE"), JsonPrimitive("GITHUB_EVIDENCE_REQUIRED"))
                emitAll(publish(draft, GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION, continuationTools = tools, continuationExchanges = exchanges, resumeAcceptance = resumeAcceptance))
                return@flow
            }
        }
        if (progressDue()) retainProgress(tools)
        evidence.executionProgress(evidence.diagnostic())?.let { execution ->
            optionalAcquisitionAllowed = execution["optional_work_allowed"] != JsonPrimitive(false)
            val notice = GitHubVerificationExecution.progressText(execution)
            if (notice != executionProgressNotice) {
                executionProgressNotice = notice
                progress(notice)
            }
        }
        resumeCommitSha?.let { sha ->
            GitHubCommitContinuation.next(sha, resumeRequestKey, tools, evidence.snapshot().first)?.let { call ->
                progress("Reconciling the approved commit and its checks; completed writes are retained")
                emit(call)
                emit(ProviderEvent.Completed)
                return@flow
            }
        }
        if (!GitHubTestChecklist.integration(task) && remainingToolCalls()?.let { it > 0 } != false) {
            val retained = evidence.snapshot().first
            val recorded = retained.values.toList()
            if (recorded.any { it["error_code"] == JsonPrimitive("GITHUB_PR_HEAD_CHANGED") }) {
                val authorized = authorizedTools.ifEmpty { tools }
                val proposed = GitHubSelfTestPullReads.recoverReview(authorized, recorded)
                val recovery = proposed?.let {
                    GitHubChecklistSchedule.select(authorized, tools, retained, listOf(it), it, null, acquisitionAllowed = true).next
                }
                if (recovery != null) {
                    progress(if (recovery.name == GitHubAuthorizedCatalog.TOOL) "Loading the authorized pull request read needed to refresh its changed revision" else "Refreshing the changed pull request revision before continuing the read")
                    emit(recovery)
                    emit(ProviderEvent.Completed)
                    return@flow
                }
            }
        }
        runRepositoryWorkflow(tools, exchanges)
    }.catch { error ->
        handleCheckpointFailure(error)
    }

    private suspend fun FlowCollector<ProviderEvent>.runRepositoryWorkflow(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) {
        if (ciDiagnosis) {
            val (receipts, epoch) = evidence.snapshot()
            val at = now()
            val target = evidence.acceptedHeadSha(workspaceHead)
            val repository = (evidence.acceptedPromptContract()?.get("repository") as? JsonPrimitive)?.contentOrNull
            val selected = GitHubStatusEvidence.selected(receipts, repository).filterValues { row ->
                row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    row["epoch"] == JsonPrimitive(epoch)
            }
            val head = selected.values.lastOrNull {
                it["head_observation"] == JsonPrimitive(true) && (target == null || it["source_head_sha"] == JsonPrimitive(target))
            }?.get("source_head_sha")?.let(GitHubInventoryQuery::commitSha)?.content
            val observed = renderCiObservation(receipts, epoch)
            if (head == null &&
                observed == null &&
                receipts.isEmpty() &&
                !delegate.handlesToolsInternally &&
                !resumeClaimExtraction &&
                !verificationOnlyRequested &&
                remainingToolCalls()?.let { it > 0 } != false &&
                evidence.remainingTaskMillis() != 0L &&
                evidence.taskAdmissionFailure() == null
            ) {
                firstRepositoryObservation(tools, exchanges)?.let { next ->
                    validatePublication()
                    progress("Reading the selected repository head before diagnosing CI")
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    emit(next)
                    emit(ProviderEvent.Completed)
                    return
                }
                val authorized = authorizedTools.ifEmpty { tools }
                val capabilities = GitHubCapabilityReadiness.observe(tools, authorized, null)
                val noRepositoryTools = capabilities["github_authorized_tool_count"] == JsonPrimitive(0) &&
                    capabilities["github_advertised_tool_count"] == JsonPrimitive(0)
                val discoveryAvailable = tools.any { it.modelVisible && it.name == GitHubAuthorizedCatalog.TOOL }
                if (noRepositoryTools && !discoveryAvailable) {
                    val code = "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"
                    emitAll(
                        publish(
                            null,
                            GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE,
                            failureCode = code,
                            originalFailure = ProviderEvent.Failed(
                                GitHubCapabilityReadiness.guidance("CATALOG_NO_GITHUB_CAPABILITIES"),
                                errorCode = code,
                                taskOutcome = "BLOCKED",
                                failureDetails = buildJsonObject {
                                    capabilities.forEach { (key, value) -> put(key, value) }
                                    put("failed_stage", "tool_admission")
                                    put("stop_reason", code)
                                    put("failure_origin", "APPLICATION")
                                    put("recovery_action", "RESTORE_AUTHORIZED_CONFIGURATION")
                                    put("resume_from_checkpoint", true)
                                    put("permission_bypass_allowed", false)
                                    put("dispatched", false)
                                    put("retryable", false)
                                }
                            )
                        )
                    )
                    return
                }
            }
            val unresolvedRun = head?.let {
                val inventory = GitHubCiRunInventory.snapshot(selected, it, at)
                GitHubObservedWorkflowRuns.current(GitHubCiRunInventory.currentObservations(selected, inventory).values, JsonPrimitive(it))
            }
                .orEmpty().any { it["status"] != JsonPrimitive("completed") || it["conclusion"] !in setOf(JsonPrimitive("success"), JsonPrimitive("skipped"), JsonPrimitive("neutral")) }
            if (head != null && !unresolvedRun && observed?.second?.get("observation_state") != JsonPrimitive("WAITING_FOR_CI") && remainingToolCalls()?.let { it > 0 } != false) {
                GitHubCiRunInventory.nextCall(tools, selected, head, at)?.let { next ->
                    progress("Completing the workflow inventory for the selected commit")
                    emit(next)
                    emit(ProviderEvent.Completed)
                    return
                }
            }
            if (observed != null && !pendingPackagingRepair(observed.second)) {
                val report = observed.second
                if (report["observation_state"] == JsonPrimitive("WAITING_FOR_CI") && report["run_id"] == null && remainingToolCalls()?.let { it > 0 } != false) {
                    val lookup = tools.singleOrNull { it.modelVisible && JsonPrimitive(it.name) == report["run_lookup_tool"] }
                    val args = buildJsonObject {
                        put("action", "runs")
                        put("commit_sha", report.getValue("head_sha"))
                        put("per_page", 20)
                    }
                    if (lookup != null && dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(args, lookup.inputSchema).isEmpty()) {
                        val id = "ci-running-workflow-" + GitHubEvidenceBook.digest("${evidence.checkpointBinding()}|${lookup.name}|$args").take(24)
                        if (receipts.values.none { it["call_id"] == JsonPrimitive(id) || it["tool"] == JsonPrimitive(lookup.name) && it["arguments"] == args }) {
                            progress("Locating the active workflow at the observed commit")
                            emit(ProviderEvent.ToolCall(id, lookup.name, args))
                            emit(ProviderEvent.Completed)
                            return
                        }
                    }
                }
                if (report["observation_state"] == JsonPrimitive("WAITING_FOR_CI") && report["run_id"] != null && report["background_monitoring_registered"] != JsonPrimitive(true)) {
                    val watch = tools.singleOrNull { it.modelVisible && JsonPrimitive(it.name) == report["watch_tool"] }
                    val args = buildJsonObject {
                        put("run_id", report.getValue("run_id"))
                        put("all_checks", true)
                        put("commit_sha", report.getValue("head_sha"))
                        if ((watch?.inputSchema?.get("properties") as? JsonObject)?.containsKey("run_attempt") == true) report["run_attempt"]?.let { put("run_attempt", it) }
                    }
                    val previous = receipts.values.filter { it["tool"] == report["watch_tool"] && it["arguments"] == args }
                    val reattach = previous.isNotEmpty() && previous.all(GitHubVerificationRecovery::watchPlanningChange)
                    if (watch != null &&
                        remainingToolCalls()?.let { it > 0 } != false &&
                        dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(args, watch.inputSchema).isEmpty() &&
                        (previous.isEmpty() || reattach)
                    ) {
                        val id = (if (reattach) "ci-watch-reattach-" else "ci-watch-") + GitHubEvidenceBook.digest("${evidence.checkpointBinding()}|$args").take(24)
                        if (receipts.values.none { it["call_id"] == JsonPrimitive(id) }) {
                            if (reattach) validatePublication()
                            progress("Registering background monitoring for all checks at the observed commit")
                            emit(ProviderEvent.ToolCall(id, watch.name, args))
                            emit(ProviderEvent.Completed)
                            return
                        }
                    }
                }
                // Complete this bounded factual diagnosis directly from retained
                // evidence; another model request cannot discover a missing failure.
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.CI_OBSERVATION, continuationTools = tools, continuationExchanges = exchanges))
                return
            }
        }
        if (GitHubTestChecklist.integration(task)) {
            runIntegrationChecklist(tools)
            return
        }
        if (issueRepair && !optionalAcquisitionAllowed) {
            runEvidenceRound(tools, exchanges)
            return
        }
        if (acquireIssueReports(tools, exchanges)) return
        if ((lookup != null || issueIntake) && !delegate.handlesToolsInternally && !resumeClaimExtraction && !initialLookupIssued) {
            firstRepositoryObservation(tools, exchanges)?.let { next ->
                validatePublication()
                initialLookupIssued = true
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                emit(next)
                emit(ProviderEvent.Completed)
                return
            }
        }
        if (GitHubStatusRequest.matches(task) && tools.isNotEmpty()) {
            val (saved, epoch) = evidence.snapshot()
            val receipts = collection(saved, epoch)
            val contract = evidence.acceptedPromptContract()
            val acceptedRepository = (contract?.get("repository") as? JsonPrimitive)?.contentOrNull
            val criteria = (contract?.get("acceptance_criteria") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            var deferred: GitHubStatusRequest.DeferredRead? = null
            var candidateRead: ProviderEvent.ToolCall? = null
            var choiceEpoch = epoch
            var available = remainingToolCalls()
            val mode = evidence.readProofMode
            val ready = if (available?.let { it > 0 } != false) {
                GitHubStatusRequest.nextCall(tools, receipts, now(), epoch, task, acceptedRepository, available, criteria, mode == GitHubNextActionMode.ACTIVE, { candidateRead = it }) { candidate ->
                    if (candidate.notBefore < (deferred?.notBefore ?: Long.MAX_VALUE)) deferred = candidate
                }
            } else {
                null
            }
            val next = ready ?: deferred?.let { pending ->
                val wait = (pending.notBefore - now()).coerceAtLeast(0)
                if (GitHubTransportRecovery.waitBlocker(wait, transportWaited, evidence.remainingTaskMillis()) != null) return@let null
                transportWaited = true
                progress("Waiting for the saved repository read to become eligible")
                delay(wait)
                validatePublication()
                if (remainingToolCalls() == 0 || evidence.taskAdmissionFailure() != null || evidence.remainingTaskMillis() == 0L) return@let null
                val (current, currentEpoch) = evidence.snapshot()
                candidateRead = null
                choiceEpoch = currentEpoch
                available = remainingToolCalls()
                GitHubStatusRequest.nextCall(tools, collection(current, currentEpoch), now(), currentEpoch, task, acceptedRepository, available, criteria, mode == GitHubNextActionMode.ACTIVE, { candidateRead = it })
            } ?: if (deferred == null) GitHubStatusRequest.confirmHead(tools, receipts, now(), epoch, acceptedRepository, available) else null
            candidateRead?.let { evidence.recordStatusProofChoice(it, next, choiceEpoch, available) }
            if (next != null) {
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                emit(next)
                emit(ProviderEvent.Completed)
                return
            }
            if (receipts.isNotEmpty()) {
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.STATUS_COLLECTION))
                return
            }
        }
        if (GitHubStatusRequest.matches(task)) {
            val (receipts, _) = evidence.snapshot()
            val hasStatusSnapshot = receipts.values.any { receipt ->
                (receipt["arguments"] as? JsonObject)?.get("action") == kotlinx.serialization.json.JsonPrimitive("status")
            }
            if (hasStatusSnapshot) {
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.STATUS_SNAPSHOT))
                return
            }
        }
        if (tools.isEmpty() && GitHubTaskCoverage.matches(task) && evidence.snapshot().first.values.any { it["trusted"] == kotlinx.serialization.json.JsonPrimitive(true) }) {
            // Tool coverage is computed from receipts; another prose review cannot
            // establish test execution that the receipts do not contain.
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.COVERAGE_CHECKPOINT))
            return
        }
        if (GitHubReviewComparison.matches(task)) {
            val (comparison, sourceAllowed, synthesizeWave) = withContext(computationDispatcher) {
                val receipts = evidence.snapshot().first
                val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
                val capacity = if (optionalAcquisitionAllowed) GitHubChecklistBudget.acquisitionCapacity(receipts, remainingToolCalls(), reserve, requested = GitHubReviewWave.MAX_CALLS) else 0
                val plan = GitHubReviewComparison.plan(
                    task,
                    tools,
                    receipts,
                    authorizedTools,
                    resumeTurn = resumeRequestKey.takeIf { GitHubTaskContinuity.control(currentRequest) },
                    nowMillis = now(),
                    sourceCallLimit = capacity,
                    sourceRangesPerCall = GitHubReviewWave.rangesPerCall(inputLimit())
                )
                val pinned = plan?.checkpoint?.get("state") in setOf(JsonPrimitive("COMPARISON_PAGES_PENDING"), JsonPrimitive("READ_CHANGED_SOURCE"))
                val synthesize = pinned &&
                    GitHubReviewWave.needsSynthesis(exchanges, receipts, plan?.checkpoint) &&
                    (plan?.nextCalls?.isEmpty() == true || GitHubReviewWave.hasSuccessfulSource(exchanges, receipts, plan?.checkpoint))
                // A failed wave cannot supply source for reasoning. Try its next
                // independent reads before invoking a potentially unavailable model;
                // after those reads are exhausted the typed transport wait still wins.
                Triple(plan, capacity > 0, synthesize)
            }
            // Inventory completion is still a proof gate. It must not prevent
            // interpreting an already captured, pinned source sample before the
            // next acquisition wave or a bounded partial publication.
            if (synthesizeWave) {
                // Once independent reads are exhausted, retain a recoverable
                // transport wait before prose can terminalize this source wave.
                if (comparison?.nextCalls?.isEmpty() == true) {
                    deferTransportRecovery(emptyList())?.let { deferred ->
                        emitAll(deferred)
                        return
                    }
                }
                runEvidenceRound(tools, exchanges, synthesizeReview = true, plannedReads = comparison?.nextCalls.orEmpty())
                return
            }
            // The comparison planner can emit status, PR, baseline and pagination
            // reads as well as source reads. They must all respect the reserve.
            // A known missing baseline can be reported without a tool call.
            // Otherwise use the reserve handler for exact proof or a partial report.
            if (!sourceAllowed && comparison?.checkpoint?.get("state") != JsonPrimitive("BASELINE_REQUIRED")) {
                runEvidenceRound(tools, exchanges)
                return
            }
            comparison?.nextCalls?.takeIf { sourceAllowed && it.isNotEmpty() }?.let { nextCalls ->
                val next = nextCalls.first()
                progress(
                    when {
                        next.name == "github_decide" -> "Waiting for your review baseline"
                        next.name.githubOperationFamily() == "github_read" || comparison.checkpoint["comparison_verified"] == JsonPrimitive(true) -> "Reading changed source at the saved review revisions"
                        else -> "Resolving exact review comparison revisions"
                    }
                )
                nextCalls.forEach { emit(it) }
                emit(ProviderEvent.Completed)
                return
            }
            if (comparison != null && comparison.checkpoint["comparison_verified"] != JsonPrimitive(true)) {
                // A missing baseline is a prerequisite, not permission for the model
                // to choose an arbitrary branch. Keep this gate outside the reviewed
                // provider so neither its compatibility probe nor source work starts.
                // deliverPublication still includes an independently captured native
                // conversation audit; this repository blocker cannot erase that work.
                val blocked = GitHubReviewComparison.blockedFailure(comparison)
                if (blocked.errorCode in GitHubTransportRecovery.codes || blocked.errorCode == "GITHUB_OPERATION_FAILED") {
                    deferTransportRecovery(emptyList())?.let { deferred ->
                        emitAll(deferred)
                        return
                    }
                }
                emitAll(
                    publish(
                        null,
                        GitHubAcceptancePublicationEvidence.Entry.REVIEW_COMPARISON_BLOCKED,
                        failureCode = blocked.errorCode,
                        originalFailure = blocked
                    )
                )
                return
            }
        }
        runEvidenceRound(tools, exchanges)
    }

    private var readRankingAttempted = false

    private suspend fun FlowCollector<ProviderEvent>.rankIndependentReads(
        plan: GitHubChecklistSchedule.Plan,
        tools: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        remaining: Int?,
        reserve: Int
    ): GitHubChecklistSchedule.Plan? {
        val open = openReadReplan ?: return plan
        if (readRankingAttempted ||
            !optionalAcquisitionAllowed ||
            delegate.handlesToolsInternally ||
            initialReceiptIds.orEmpty().isNotEmpty() ||
            toolsExplicitlyDisabled ||
            verificationOnlyRequested ||
            resumeClaimExtraction ||
            GitHubIntegrationExecutionMode.from(task) != GitHubIntegrationExecutionMode.AI_ASSISTED
        ) {
            return plan
        }
        val options = GitHubReadReplanner.options(task, plan, receipts, tools, remaining, reserve) ?: return plan
        if (unsettledOperations(receipts) ||
            GitHubPendingApproval.snapshot(receipts).isNotEmpty() ||
            !evidence.complete() ||
            evidence.taskAdmissionFailure() != null
        ) {
            return plan
        }
        val worker = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
        // Preserve the full selected-profile summary window. Never charge a resumed run
        // for replaying a planning call whose delivery might have been interrupted.
        val time = minOf(evidence.remainingTaskMillis() ?: Long.MAX_VALUE, worker?.remainingMillis() ?: Long.MAX_VALUE)
        if (time < 75_000L) return plan
        readRankingAttempted = true
        progress("Two checks stalled. Asking the selected AI to prioritize the remaining authorized reads.")
        validatePublication()
        val result = try {
            withTimeoutOrNull(10_000L) { GitHubExplanationGeneration.collect(open(options.prompt), 32) }
        } catch (changed: dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException) {
            throw changed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        result?.observations?.forEach { emit(it) }
        validatePublication()
        if (evidence.taskAdmissionFailure() != null ||
            evidence.remainingTaskMillis() == 0L ||
            remainingToolCalls() != remaining ||
            !evidence.complete() ||
            GitHubChecklistSchedule.current(plan.snapshot, evidence.snapshot().first) == null
        ) {
            // The former choices no longer describe the run. Do not dispatch even the original choice.
            return null
        }
        if (result?.completed != true) return plan
        return options.apply(plan, result.raw)
    }

    private suspend fun FlowCollector<ProviderEvent>.runIntegrationChecklist(tools: List<AgentToolDefinition>) {
        val receipts = evidence.snapshot().first
        val fixturePreflight = withContext(computationDispatcher) {
            evidence.classifyBeforeAcquisition(task, authorizedTools, receipts, evidence.refreshFixtureConsent(task, authorizedTools, receipts))
        }
        val planningRemaining = remainingToolCalls()
        val planningBudget = evidence.stageBudget(receipts, planningRemaining, GitHubSelfTestFixtures.minimumCalls(authorizedTools))
        val reserve = (planningBudget["verification_reserve"] as? JsonPrimitive)?.intOrNull ?: 0
        val planned = withContext(computationDispatcher) {
            GitHubTestChecklist.schedule(task, authorizedTools, tools, receipts, planningRemaining, fixturePreflight, verificationReserve = reserve, nowMillis = now())
        }
        val schedule = rankIndependentReads(planned, tools, receipts, planningRemaining, reserve)
        if (schedule == null) {
            val failure = evidence.taskAdmissionFailure() ?: ProviderEvent.Failed(
                "The evidence or allowance changed during planning. Recheck the current checklist before continuing.",
                errorCode = "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
                taskOutcome = "PARTIAL"
            )
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_CHECKPOINT, originalFailure = failure))
            return
        }
        val checkpoint = withContext(computationDispatcher) {
            JsonObject(
                evidence.checklist(task, receipts, authorizedTools, planningRemaining, fixturePreflight, planningBudget, executionPlan = schedule.snapshot) +
                    ("execution_plan" to schedule.snapshot)
            )
        }
        val discovery = tools.firstOrNull { it.name == GitHubAuthorizedCatalog.TOOL && it.modelVisible }
        val catalogNext = GitHubAuthorizedCatalog.next(tools, receipts, authorizedTools)
        val catalogComplete = GitHubAuthorizedCatalog.snapshot(receipts, authorizedTools)["complete"] == kotlinx.serialization.json.JsonPrimitive(true)
        val next = schedule.next
        val advertisedOperations = GitHubCapabilityReadiness.hasExecutableOperations(tools)
        val authorizedOperations = GitHubCapabilityReadiness.hasExecutableOperations(authorizedTools)
        retainChecklist(checkpoint, receipts, stopping = next == null)
        if (checkpoint != lastChecklist) {
            val firstCheckpoint = lastChecklist == null
            lastChecklist = checkpoint
            val prerequisites = if (firstCheckpoint) " " + GitHubIntegrationPreparation.preflightSummary(task, fixturePreflight) else ""
            if (receipts.isEmpty()) {
                val limit = planningBudget["effective_call_limit"] ?: planningRemaining
                if (!advertisedOperations && !authorizedOperations && next == null && catalogNext == null) {
                    progress("GitHub integration checks are blocked by the missing repository tool inventory.")
                } else {
                    val mode = GitHubIntegrationExecutionMode.from(task)
                    progress("${mode.title}: the app runs authorized API checks" + (limit?.let { " with $it tool calls available and $reserve reserved for verification" } ?: "") + ". " + if (mode == GitHubIntegrationExecutionMode.AI_ASSISTED) "A separate selected-AI analysis is required.$prerequisites" else "Primary AI inference is not invoked.$prerequisites")
                }
            } else {
                progress(GitHubTestChecklist.progressSummary(checkpoint, next) + prerequisites)
            }
        }
        if (next != null) {
            val retryAt = GitHubTransportRecovery.retryNotBefore(receipts.values, next)
            val wait = retryAt?.minus(now())?.coerceAtLeast(0) ?: 0L
            if (wait > 0 && next.name != "discover_available_tools" && "view_cursor" !in next.arguments) {
                val stop = GitHubTransportRecovery.waitBlocker(wait, transportWaited, evidence.remainingTaskMillis())
                if (stop != null) {
                    retainChecklist(checkpoint, receipts, stopping = true)
                    emitAll(
                        publish(
                            null,
                            GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_COOLDOWN,
                            originalFailure = ProviderEvent.Failed(
                                "GitHub transport is cooling down. Resume the saved task after the retry time.",
                                errorCode = "GITHUB_CIRCUIT_OPEN",
                                taskOutcome = "BLOCKED",
                                failureDetails = buildJsonObject {
                                    put("failed_stage", "tool_continuation")
                                    put("retry_after_ms", wait)
                                    put("retry_not_before_ms", retryAt)
                                    put("github_cooldown_stop", stop)
                                    put("dispatched", false)
                                }
                            )
                        )
                    )
                    return
                }
                transportWaited = true
                progress("Waiting for GitHub transport before resuming the saved check")
                delay(wait)
                validatePublication()
            }
            lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
            emit(next.copy(callId = next.callId + "-${receipts.size}"))
            emit(ProviderEvent.Completed)
            return
        }
        val preparation = checkpoint["preparation"] as? JsonObject
        if (preparation?.get("fixture_approval_plan") is JsonObject &&
            (fixturePreflight["exact_fixture_consent"] as? JsonObject)?.get("state") !in setOf(JsonPrimitive("APPROVED"), JsonPrimitive("DECLINED"))
        ) {
            validatePublication()
            val requested = evidence.refreshFixtureConsent(task, authorizedTools, receipts, request = true)
            val consent = requested["exact_fixture_consent"] as? JsonObject
            if (consent?.get("state") == JsonPrimitive("PENDING")) {
                val pending = ProviderEvent.Failed(
                    "Review the saved fixture plan to continue. Completed reads are retained.",
                    errorCode = "GITHUB_CHOICE_PENDING",
                    taskOutcome = "BLOCKED",
                    failureDetails = buildJsonObject {
                        put("choice_prompt_id", consent.getValue("choice_prompt_id"))
                        put("fixture_plan_id", consent.getValue("plan_id"))
                        put("dispatched", false)
                        put("failed_stage", "fixture_approval")
                        put("resume_from_checkpoint", true)
                    }
                )
                retainProgress(tools, pending)
                emit(pending)
                return
            }
        }
        // The host may have finished while the independent audit ran. One
        // final read can unlock its source queries before saving a partial
        // report, without polling continuously or repeating the index write.
        val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls())
        if (remaining == null || remaining > GitHubChecklistBudget.cleanupReserve(receipts)) {
            GitHubSelfTestGraph.statusForSavedIndex(tools, receipts.values.toList(), "$resumeRequestKey:after-independent-reads")?.let { call ->
                val worker = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
                val budget = listOfNotNull(evidence.remainingTaskMillis(), worker?.remainingMillis()).minOrNull()
                val wait = GitHubSelfTestGraph.finalStatusDelay(receipts.values.toList(), now(), budget)
                if (wait != null) {
                    progress("Checking the saved repository index. This checks file processing only.")
                    if (wait > 0) delay(wait)
                    validatePublication()
                    val current = evidence.snapshot().first
                    val available = GitHubChecklistBudget.remaining(current, remainingToolCalls())
                    if (current.keys == receipts.keys &&
                        (available == null || available > GitHubChecklistBudget.cleanupReserve(current)) &&
                        evidence.taskAdmissionFailure() == null
                    ) {
                        emit(call)
                        emit(ProviderEvent.Completed)
                        return
                    }
                }
            }
        }
        // Coverage fields come exclusively from the cumulative ledger. No model draft
        // or answer rewrite can supply missing executions or unlock a blocked dependency.
        val acceptanceComplete = (checkpoint["requirements"] as? JsonArray)?.isNotEmpty() == true &&
            (checkpoint["remaining_requirements"] as? JsonArray)?.isEmpty() == true
        val catalogObservation = when {
            receipts.isNotEmpty() || catalogComplete || catalogNext != null -> null
            discovery == null -> "CATALOG_TOOL_NOT_EXPOSED"
            else -> "CATALOG_INITIAL_REQUEST_UNAVAILABLE"
        }
        val capabilityReadiness = GitHubCapabilityReadiness.observe(tools, authorizedTools, catalogObservation)
        val availabilityBlocker = catalogObservation != null ||
            !advertisedOperations &&
            (discovery == null || catalogComplete && !authorizedOperations)
        val executionBlocker = when {
            acceptanceComplete -> null
            remainingToolCalls() == 0 -> "TOOL_BUDGET_EXHAUSTED"
            availabilityBlocker -> GitHubCapabilityReadiness.blockerCode(capabilityReadiness)
            else -> null
        }
        if (executionBlocker == null) {
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_CHECKPOINT))
        } else {
            emitAll(
                publish(
                    null,
                    GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_BLOCKED,
                    failureCode = executionBlocker,
                    originalFailure = ProviderEvent.Failed(
                        if (executionBlocker == "TOOL_BUDGET_EXHAUSTED") {
                            "The accepted tool allowance is exhausted. Saved operation, catalog and fixture receipts are retained. Review the remaining work and explicitly authorize a new allowance before continuing execution."
                        } else {
                            GitHubCapabilityReadiness.guidance((capabilityReadiness["github_prerequisite_observation"] as? JsonPrimitive)?.content)
                        },
                        errorCode = executionBlocker,
                        taskOutcome = "BLOCKED",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "tool_admission")
                            put("stop_reason", executionBlocker)
                            if (availabilityBlocker && executionBlocker != "TOOL_BUDGET_EXHAUSTED") {
                                capabilityReadiness.forEach { (key, value) -> put(key, value) }
                                put("failure_origin", "APPLICATION")
                                put("recovery_action", if (executionBlocker == "REQUIRED_TOOL_SCHEMA_UNAVAILABLE") "REFRESH_TOOL_CATALOG" else "RESTORE_AUTHORIZED_CONFIGURATION")
                                put("resume_from_checkpoint", true)
                                put("permission_bypass_allowed", false)
                            }
                            put("dispatched", false)
                            put("retryable", false)
                        }
                    )
                )
            )
        }
    }

    private suspend fun refreshVerificationCriteria(report: JsonObject?): Int {
        val receipts = evidence.snapshot().first
        return GitHubChecklistBudget.actionableProofCriteria(receipts, evidence.acceptedPromptContract(), report).also {
            verificationBudgetChanged(it, GitHubChecklistBudget.cleanupReserve(receipts))
        }
    }

    private suspend fun FlowCollector<ProviderEvent>.runEvidenceRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>, synthesizeReview: Boolean = false, plannedReads: List<ProviderEvent.ToolCall> = emptyList()) {
        var checkpoint = evidence.diagnostic()
        // Recover only retained originals before a model can request proof again.
        // The book authenticates the existing binding; recovery does not renew the deadline.
        if ((evidence.remainingTaskMillis() ?: Long.MAX_VALUE) > 0 && evidence.recoverMissingProof(checkpoint) > 0) checkpoint = evidence.diagnostic()
        val remainingCriteria = refreshVerificationCriteria(checkpoint)
        val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, remainingCriteria)
        val verificationRead = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.verificationOnly(checkpoint) &&
            GitHubExecutionContinuation.hasAcquisitionBudget(remainingToolCalls(), evidence.remainingTaskMillis(), checkpoint)
        reservedVerificationReads = verificationRead
        if (verificationRead) readOnlyEvidenceRecovery = true
        val reservedReceipts = evidence.snapshot().first
        val execution = evidence.executionProgress(checkpoint)
        val optionalStop = execution?.takeIf { it["optional_work_allowed"] == JsonPrimitive(false) }
        val acquisitionAllowed = optionalStop == null && GitHubChecklistBudget.acquisitionAllowed(reservedReceipts, remainingToolCalls(), reserve)
        val remaining = remainingToolCalls()
        if (completeReservedEvidenceRound(tools, exchanges, synthesizeReview, verificationRead, reservedReceipts, acquisitionAllowed, remaining, plannedReads, optionalStop, reserve)) return
        val latest = exchanges.lastOrNull()
        val patchCall = latest?.calls?.lastOrNull { it.name.substringBefore("__") == "github_stage_patch" }
        val route = selectEvidenceRoute(tools, exchanges, patchCall)
        if (route.handled) return
        val selectedReviewer = route.reviewer
        val reviewerConsidered = route.reviewerConsidered
        if (selectedReviewer == null &&
            latest != null &&
            GitHubExecutionContinuation.requestsInstructionRead(task) &&
            latest.calls.any { it.name.githubOperationFamily() == "github_search" || it.callId.startsWith("pinned-source-schema-") }
        ) {
            val receipts = evidence.snapshot().first
            val issued = receipts.filterValues { row ->
                val args = row["arguments"] as? JsonObject
                row["tool"]?.let { (it as? JsonPrimitive)?.content?.githubOperationFamily() } == "github_search" &&
                    args != null &&
                    GitHubExecutionContinuation.instructionLookup(args) &&
                    !GitHubExecutionContinuation.requiresExhaustiveSearch(task, args)
            }
            val candidate = if (issued.isEmpty()) null else evidence.nextPinnedSearchRead(issued.keys.toList().asReversed(), tools, authorizedTools)
            if (candidate != null && receipts.values.none { GitHubExecutionLedger.receiptState(it) == GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME }) {
                validatePublication()
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                progress(if (candidate.name == GitHubAuthorizedCatalog.TOOL) "Loading the source reader for the repository instructions" else "Reading the repository instructions at the commit returned by search")
                emit(candidate)
                emit(ProviderEvent.Completed)
                return
            }
        }
        if (selectedReviewer == null && openExecutionContinuation != null && replannedReader == null && latest != null && readProgress.replan(latest, completedDecisionMillis)) {
            val saved = evidence.snapshot().first
            replannedReader = try {
                val budget = continuationBudget?.invoke()?.withPendingExchanges(exchanges)
                val prompt = GitHubExecutionContinuation.prompt(task, currentRequest, saved, evidence.diagnostic(), budget = budget, additionalInstruction = "\n" + GitHubExecutionContinuation.replanInstruction(task, currentRequest))
                budget?.requireFits(prompt)
                openExecutionContinuation.invoke(prompt)
            } catch (capacity: dev.chungjungsoo.gptmobile.data.context.RequestCapacityException) {
                emitAll(retainedFailureResponse(GitHubVerificationPreparation.capacity(capacity)))
                return
            }
            progress("Reusing the saved findings and checking the remaining evidence")
            replanBoundary = latest.calls.first().callId
        }
        val patchSession = selectedReviewer ?: if (!reviewerConsidered && independentPatchReview != null && patchCall != null && tools.isNotEmpty()) {
            val stage = evidence.snapshot().first.values.singleOrNull { it["call_id"] == JsonPrimitive(patchCall.callId) }
            stage?.let { independentPatchReview.invoke(it) }
        } else {
            null
        }
        val boundary = replanBoundary
        val first = if (boundary == null) -1 else exchanges.indexOfFirst { exchange -> exchange.calls.any { it.callId == boundary } }
        val readerContext = if (first < 0) exchanges else exchanges.subList(first, exchanges.size)
        val decisionStarted = System.nanoTime()
        val roundSession = patchSession ?: replannedReader ?: delegate
        var round = collectDraft(roundSession, tools, readerContext)
        completedDecisionMillis = if (round.completed && !round.failed && round.calls) (System.nanoTime() - decisionStarted) / 1_000_000 else 0
        val retained = evidence.snapshot().first
        val missingReviewEvidence = canRecoverRepositoryEvidence(roundSession, round, tools, retained)
        if (!initiallyVerifiedComplete &&
            !executionCorrectionAttempted &&
            openExecutionContinuation != null &&
            tools.isNotEmpty() &&
            (missingReviewEvidence || round.completed && !round.failed && !round.calls && round.draft.isNotBlank() && !GitHubFinishedAnswer.readInThisRun(readerContext, retained)) &&
            retained.keys == initialReceiptIds &&
            (GitHubRequestCompletion.requiresRepositoryEvidence(task) || ciDiagnosis) &&
            remainingToolCalls()?.let { it > 0 } != false
        ) {
            if (missingReviewEvidence) {
                validatePublication()
                evidence.taskAdmissionFailure()?.let { denied ->
                    emit(denied)
                    return
                }
            }
            // An authorized deterministic read can establish useful evidence without
            // spending another model round on an identical plan-only response.
            if (!delegate.handlesToolsInternally) {
                firstRepositoryObservation(tools, exchanges)?.let { next ->
                    validatePublication()
                    if (lookup != null || issueIntake) initialLookupIssued = true
                    executionCorrectionAttempted = true
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    emit(next)
                    emit(ProviderEvent.Completed)
                    return
                }
            }
            executionCorrectionAttempted = true
            readOnlyEvidenceRecovery = verificationRead || missingReviewEvidence || ciDiagnosis || GitHubRequestCompletion.requiresRepositoryEvidence(task) && GitHubRequestCompletion.informational(task)
            val continuation = try {
                val budget = continuationBudget?.invoke()?.withPendingExchanges(exchanges)
                val prompt = GitHubExecutionContinuation.prompt(task, currentRequest, retained, evidence.diagnostic(), readOnlyRefresh = readOnlyEvidenceRecovery, budget = budget)
                budget?.requireFits(prompt)
                openExecutionContinuation.invoke(prompt)
            } catch (capacity: dev.chungjungsoo.gptmobile.data.context.RequestCapacityException) {
                emitAll(retainedFailureResponse(GitHubVerificationPreparation.capacity(capacity)))
                return
            }
            progress("Corrective preparation completed. Resuming the accepted task once with its tools and receipts")
            val attempted = round.draft
            round = collectDraft(continuation, tools, exchanges)
            if (!round.calls && round.completed && !round.failed) {
                // If neither attempt started work, establish the selected repository through its
                // ordinary read tool. The next provider round receives the real tool result.
                firstRepositoryObservation(tools, exchanges)?.let { next ->
                    if (lookup != null || issueIntake) initialLookupIssued = true
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    emit(next)
                    emit(ProviderEvent.Completed)
                    return
                }
                // Two finished texts over successful reads are answers, not plans. Check the fuller one and
                // show it, marked as unverified. Reporting only the receipts would discard the work.
                val answer = GitHubFinishedAnswer.select(listOf(attempted, round.draft), retained)
                if (answer != null) {
                    deliverDraftRound(round.copy(draft = answer), tools, exchanges)
                    return
                }
                // Without a read there is nothing to check the prose against. Publish only the application ledger.
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.PROSE_ONLY_CORRECTION, failureCode = "GITHUB_TASK_INCOMPLETE"))
                return
            }
        }
        deliverDraftRound(round, tools, exchanges)
    }

    private data class EvidenceRouteSelection(
        val handled: Boolean = false,
        val reviewer: AgentProviderSession? = null,
        val reviewerConsidered: Boolean = false
    )

    /** Keep route selection outside the main evidence-round coroutine. */
    private suspend fun FlowCollector<ProviderEvent>.selectEvidenceRoute(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        patchCall: ProviderEvent.ToolCall?
    ): EvidenceRouteSelection {
        var selectedReviewer: AgentProviderSession? = null
        var reviewerConsidered = false
        if (evidence.nextActionMode == GitHubNextActionMode.ACTIVE) {
            val report = evidence.diagnostic()
            val decision = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.activeDecision(report)
            val selected = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.selectedCriterion(GitHubAcceptanceWork.outstanding(report), decision)
            if (report != null &&
                selected != null &&
                decision?.get("action") in setOf(JsonPrimitive("REUSE_EVIDENCE"), JsonPrimitive("ACQUIRE")) &&
                !GitHubAcceptanceWork.deferred(selected)
            ) {
                val (receipts, epoch) = evidence.snapshot()
                val key = (decision?.get("decision_key") as? JsonPrimitive)?.content
                val linked = (selected["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().map { it.content }
                val producer = ((selected["criterion_contract"] as? JsonObject)?.get("evidence_producer") as? JsonPrimitive)?.content
                val reuse = key != null && (key to epoch) != lastReusedProof && decision?.get("action") == JsonPrimitive("REUSE_EVIDENCE")
                if (producer in setOf("SOURCE_OBSERVATION", "DEFECT_ANALYSIS", "DIFF_REVIEW")) {
                    val criterion = (selected["id"] as? JsonPrimitive)?.content.orEmpty()
                    val head = evidence.recoveryReadHead(workspaceHead.orEmpty())
                    val allowed = authorizedTools.filter { it.modelVisible }.mapTo(mutableSetOf()) { it.name }
                    val cached = if (reuse && linked.any { GitHubEvidenceRoutePolicy.cachedRange(receipts[it], epoch, head, allowed) }) {
                        (evidence.retainedClaimExtraction()?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
                    } else {
                        null
                    }
                    val stale = GitHubExecutionContinuation.staleReceiptIds(report).filter { id ->
                        val receipt = receipts[id]
                        val name = (receipt?.get("tool") as? JsonPrimitive)?.content
                        val args = receipt?.get("arguments") as? JsonObject
                        val native = if (id in linked && name != null && args != null) GitHubOperationTool.nativeArguments(name, args) else null
                        GitHubEvidenceRoutePolicy.relevantLookup(requireNotNull(producer), (native?.get("action") as? JsonPrimitive)?.content)
                    }
                    val live = GitHubExecutionContinuation.staleRead(stale, tools, receipts, resumeRequestKey)
                        ?: evidence.nextPinnedSearchRead(linked, tools, authorizedTools)
                    val stage = patchCall?.let { call -> receipts.values.singleOrNull { it["call_id"] == JsonPrimitive(call.callId) } }
                    val routes = buildSet {
                        if (cached != null) add(GitHubEvidenceRoutePolicy.Route.CACHED_RANGE)
                        if (live != null) add(GitHubEvidenceRoutePolicy.Route.LIVE_LOOKUP)
                        if (stage != null && independentPatchReview != null && tools.isNotEmpty()) add(GitHubEvidenceRoutePolicy.Route.REVIEWER)
                    }
                    reviewerConsidered = true
                    for (route in evidenceRoutes.choose(requireNotNull(producer), routes)) {
                        validatePublication()
                        when (route) {
                            GitHubEvidenceRoutePolicy.Route.CACHED_RANGE -> {
                                lastReusedProof = requireNotNull(key) to epoch
                                evidenceRoutes.started(producer, route, criterion)
                                emitAll(publish(requireNotNull(cached), GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION, continuationTools = tools, continuationExchanges = exchanges))
                                return EvidenceRouteSelection(handled = true)
                            }
                            GitHubEvidenceRoutePolicy.Route.LIVE_LOOKUP -> {
                                evidenceRoutes.started(producer, route, criterion)
                                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                                emit(requireNotNull(live))
                                emit(ProviderEvent.Completed)
                                return EvidenceRouteSelection(handled = true)
                            }
                            GitHubEvidenceRoutePolicy.Route.REVIEWER -> {
                                selectedReviewer = evidenceRoutes.review(producer, criterion) { independentPatchReview?.invoke(requireNotNull(stage)) } ?: continue
                                break
                            }
                        }
                    }
                } else if (reuse && linked.any { receipts[it]?.get("verification_eligible") == JsonPrimitive(true) }) {
                    val savedDraft = (evidence.retainedClaimExtraction()?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
                    if (savedDraft != null) {
                        lastReusedProof = requireNotNull(key) to epoch
                        emitAll(publish(savedDraft, GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION, continuationTools = tools, continuationExchanges = exchanges))
                        return EvidenceRouteSelection(handled = true)
                    }
                }
            }
        }
        return EvidenceRouteSelection(reviewer = selectedReviewer, reviewerConsidered = reviewerConsidered)
    }

    private suspend fun FlowCollector<ProviderEvent>.completeReservedEvidenceRound(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        synthesizeReview: Boolean,
        verificationRead: Boolean,
        reservedReceipts: Map<String, JsonObject>,
        acquisitionAllowed: Boolean,
        remaining: Int?,
        plannedReads: List<ProviderEvent.ToolCall>,
        optionalStop: JsonObject?,
        reserve: Int
    ): Boolean {
        // A wave boundary cannot turn available, reserved proof work into a
        // tool-less partial report. Complete that exact-commit read first; its
        // application-issued receipt does not clear the pending synthesis wave.
        if (!acquisitionAllowed && !delegate.handlesToolsInternally && remaining != null && evidence.remainingTaskMillis() != 0L) {
            val verification = GitHubVerificationReserve.next(
                tools.filter { evidence.trustsTool(it.name) },
                reservedReceipts,
                remaining,
                GitHubChecklistBudget.cleanupReserve(reservedReceipts)
            )
            if (verification != null) {
                validatePublication()
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                progress("Using the remaining verification allowance to check test jobs at the published commit")
                emit(verification)
                emit(ProviderEvent.Completed)
                return true
            }
        }
        if (optionalStop != null) {
            if (issueRepair &&
                !verificationRead &&
                !toolsExplicitlyDisabled &&
                !resumeClaimExtraction &&
                evidence.taskAdmissionFailure() == null &&
                !verificationOnlyRequested &&
                !delegate.handlesToolsInternally &&
                remaining != null &&
                remaining > 0 &&
                evidence.remainingTaskMillis() != 0L &&
                GitHubVerificationExecution.mayFinishIssuedRead(optionalStop) &&
                !unsettledOperations(reservedReceipts) &&
                GitHubPendingApproval.snapshot(reservedReceipts).isEmpty()
            ) {
                // Removing search and discovery from the available set leaves only
                // validated native hit recipes at the still-accepted revision.
                val readers = tools.filter { tool ->
                    tool.modelVisible &&
                        tool.name.githubOperationFamily() == "github_read" &&
                        evidence.trustsTool(tool.name) &&
                        authorizedTools.ifEmpty { tools }.any { it.name == tool.name && it.modelVisible }
                }
                val read = issueSourceRead(readers, reservedReceipts, reserve)
                if (read != null && evidence.remainingTaskMillis() != 0L) {
                    validatePublication()
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    progress("Checking the saved issue match at the selected revision")
                    emit(read)
                    emit(ProviderEvent.Completed)
                    return true
                }
            }
            val saved = (evidence.retainedClaimExtraction()?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
            val candidate = saved ?: withContext(computationDispatcher) { GitHubPartialReport.fromReceipts(reservedReceipts) }.takeIf(String::isNotBlank)
            val reason = (optionalStop["stop_reason"] as? JsonPrimitive)?.content ?: "OPTIONAL_WORK_NO_PROGRESS"
            val failure = ProviderEvent.Failed(
                "Optional investigation stopped because it no longer advances the accepted evidence plan or has used its allowance. Saved findings and remaining requirements are retained. Required verification and cleanup still follow their original admission limits.",
                errorCode = "GITHUB_TASK_INCOMPLETE",
                taskOutcome = "PARTIAL",
                failureDetails = buildJsonObject {
                    put("failed_stage", "evidence_acquisition")
                    put("stop_reason", reason)
                    put("dispatched", false)
                    put("retryable", false)
                    put("request_replay_allowed", false)
                    put("remaining_tool_calls_preserved", true)
                    put(GitHubVerificationExecution.PROGRESS, GitHubVerificationExecution.preview(optionalStop))
                }
            )
            progress(GitHubVerificationExecution.progressText(optionalStop) + " Preparing the saved findings and remaining evidence.")
            emitAll(publish(candidate, GitHubAcceptancePublicationEvidence.Entry.RETAINED_OBSERVATIONS, failure.errorCode, failure))
            return true
        }
        if (synthesizeReview && evidence.remainingTaskMillis() != 0L && (acquisitionAllowed || !delegate.handlesToolsInternally)) {
            synthesizeReviewWave(tools, exchanges, acquisitionAllowed, plannedReads)
            return true
        }
        if (!verificationRead && !acquisitionAllowed) {
            val savedDraft = (evidence.retainedClaimExtraction()?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
            if (savedDraft != null) {
                emitAll(publish(savedDraft, GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION, continuationTools = tools, continuationExchanges = exchanges))
                return true
            }
            val verificationDraft = GitHubVerificationReserve.candidate(reservedReceipts)
            if (verificationDraft != null) {
                emitAll(publish(verificationDraft, GitHubAcceptancePublicationEvidence.Entry.RETAINED_OBSERVATIONS))
                return true
            }
            if (GitHubRequestCompletion.informational(task) && remainingToolCalls()?.let { it > 0 } == true && evidence.remainingTaskMillis() != 0L) {
                val receipts = evidence.snapshot().first
                val candidate = withContext(computationDispatcher) { GitHubPartialReport.fromReceipts(receipts) }
                if (candidate.isNotBlank() &&
                    GitHubPendingApproval.snapshot(receipts).isEmpty() &&
                    receipts.values.none { GitHubExecutionLedger.receiptState(it) == GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME }
                ) {
                    emitAll(publish(candidate, GitHubAcceptancePublicationEvidence.Entry.RETAINED_OBSERVATIONS))
                    return true
                }
            }
            // The normal provider path must honor the same reserve as the checklist.
            // Publish the immutable receipt snapshot while verification capacity remains.
            // Resume uses the durable task; this does not renew its authorized allowance.
            emitAll(
                publish(
                    null,
                    GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE,
                    failureCode = "VERIFICATION_RESERVE_REACHED"
                )
            )
            return true
        }
        return false
    }

    private suspend fun FlowCollector<ProviderEvent>.synthesizeReviewWave(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>, acquisitionAllowed: Boolean, plannedReads: List<ProviderEvent.ToolCall>) {
        validatePublication()
        val following = if (acquisitionAllowed && !delegate.handlesToolsInternally) {
            GitHubReviewWave.following(plannedReads, issueEffort, reviewWavesContinued, evidence.remainingTaskMillis())
        } else {
            emptyList()
        }
        progress("Assessing the captured source before choosing the next evidence")
        val previousReadOnly = readOnlyEvidenceRecovery
        val initial = when {
            !acquisitionAllowed -> emptyList()
            previousReadOnly -> readOnlyEvidenceTools(tools)
            else -> tools
        }
        // The next pinned source wave is already admitted by the application.
        // Intermediate notes need no tool schema or future tool-result reserve.
        // Leave tool selection available for the final wave or providers without
        // a separate text-only reader. The regular dispatcher still checks every
        // application-issued read against current authority and remaining budget.
        val plannedNotesOnly = following.isNotEmpty() && openReviewSynthesis != null && !delegate.handlesToolsInternally
        val choices = buildList {
            add(if (plannedNotesOnly) emptyList() else initial)
            if (!plannedNotesOnly && initial.isNotEmpty() && openReviewSynthesis != null && !delegate.handlesToolsInternally) {
                // Keep the exact authorized reader if the full catalog will not fit.
                val focused = readOnlyEvidenceTools(initial).filter { it.name.githubOperationFamily() == "github_read" }
                if (focused.isNotEmpty() && focused.size < initial.size) add(focused)
                add(emptyList())
            }
        }
        try {
            val (receipts, epoch) = evidence.snapshot()
            var localRejection = false
            for ((index, offered) in choices.withIndex()) {
                // After a final serializer rejection there is only one smaller preparation,
                // with all future tools disabled. No prior call or generation is reissued.
                if (localRejection && offered.isNotEmpty()) continue
                val reader = try {
                    openWaveReader(offered, exchanges, receipts, acquisitionAllowed, following.isNotEmpty())
                } catch (capacity: RequestCapacityException) {
                    if (index < choices.lastIndex && capacity.code in setOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED")) continue
                    emit(GitHubVerificationPreparation.capacity(capacity))
                    return
                }
                if (index > 0 || offered.isEmpty()) readOnlyEvidenceRecovery = true
                val started = System.nanoTime()
                val round = collectDraft(reader, offered, exchanges)
                if (index < choices.lastIndex &&
                    !reader.handlesToolsInternally &&
                    round.unsentCapacityFailure(exchanges) &&
                    evidence.taskAdmissionFailure() == null &&
                    evidence.snapshot() == (receipts to epoch)
                ) {
                    validatePublication()
                    localRejection = true
                    continue
                }
                completedDecisionMillis = if (round.completed && !round.failed && round.calls) (System.nanoTime() - started) / 1_000_000 else 0
                val deferredNote = plannedNotesOnly &&
                    offered.isEmpty() &&
                    !reader.handlesToolsInternally &&
                    round.failed &&
                    !round.calls &&
                    GitHubReviewWave.settledNoteLimit(round.failure) &&
                    evidence.complete() &&
                    !unsettledOperations(receipts) &&
                    GitHubPendingApproval.snapshot(receipts).isEmpty() &&
                    remainingToolCalls()?.let { it >= following.size } != false &&
                    GitHubReviewWave.following(following, issueEffort, reviewWavesContinued, evidence.remainingTaskMillis()).isNotEmpty()
                if (following.isNotEmpty() &&
                    ((round.completed && !round.failed) || deferredNote) &&
                    !round.calls &&
                    evidence.taskAdmissionFailure() == null &&
                    evidence.snapshot() == (receipts to epoch)
                ) {
                    // Changed source is still unread and the task has time. The reply is a note for the next
                    // wave, not the finished review.
                    validatePublication()
                    reviewWavesContinued++
                    if (deferredNote) {
                        // Keep the incomplete interpretation explicit. Raw source receipts
                        // and the recorded failure remain authoritative; no request is replayed.
                        reviewNotes.add(GitHubReviewWave.DEFERRED_NOTE)
                    } else {
                        GitHubReviewWave.note(round.draft)?.let(reviewNotes::add)
                    }
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    progress(if (deferredNote) "Source saved; assessment incomplete. Continuing independent source reads" else "Notes saved for these files. Reading the next changed lines")
                    following.forEach { emit(it) }
                    emit(ProviderEvent.Completed)
                    return
                }
                deliverDraftRound(round, offered, exchanges)
                return
            }
        } finally {
            readOnlyEvidenceRecovery = previousReadOnly
        }
    }

    private suspend fun openWaveReader(
        offered: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        receipts: Map<String, JsonObject>,
        acquisitionAllowed: Boolean,
        moreFollows: Boolean
    ): AgentProviderSession {
        val textOnly = offered.isEmpty()
        val opener = (if (textOnly) openReviewSynthesis else openExecutionContinuation) ?: return replannedReader ?: delegate
        val budget = (if (textOnly) reviewSynthesisBudget else continuationBudget)?.invoke()?.forReviewWave(offered, exchanges)
        val instruction = when {
            !acquisitionAllowed -> " No further tool calls are available for acquisition; report the supported partial assessment and retain unresolved checks."
            textOnly && moreFollows -> " This assessment has no tools because the application has already selected the next pinned source reads. Record concise findings and any remaining evidence gaps; do not issue calls or claim completion."
            textOnly -> " This assessment has no tools. Explain the saved observations and identify remaining checks without claiming they passed."
            else -> ""
        }
        val prompt = GitHubExecutionContinuation.prompt(
            task,
            currentRequest,
            receipts,
            evidence.diagnostic(),
            readOnlyRefresh = readOnlyEvidenceRecovery || textOnly,
            budget = budget,
            additionalInstruction = "\n" + GitHubReviewWave.SYNTHESIS_INSTRUCTION + instruction + GitHubReviewWave.instruction(moreFollows, reviewNotes)
        )
        if (textOnly && acquisitionAllowed) progress("Reviewing the saved source without additional tools to fit the context window")
        return opener(prompt)
    }

    private fun DraftRound.unsentCapacityFailure(exchanges: List<AgentToolExchange>): Boolean {
        val error = failure ?: return false
        if (!failed || completed || draft.isNotEmpty() || calls || error.providerLimit != null || error.transportComplete) return false
        if (error.taskOutcome in setOf("BLOCKED", "WAITING_FOR_APPROVAL", "CONFIGURATION_INVALIDATED")) return false
        val replay = ToolExchangeCompactor.estimateTokens(exchanges)
        return UnsentCapacityReplan.plan(error.errorCode, error.failureDetails, replay.toLong(), replay) != null
    }

    private suspend fun FlowCollector<ProviderEvent>.acquireIssueReports(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>
    ): Boolean {
        if ((issueRepair || placeIssues) &&
            !delegate.handlesToolsInternally &&
            !resumeClaimExtraction &&
            !verificationOnlyRequested &&
            !readOnlyEvidenceRecovery &&
            !toolsExplicitlyDisabled &&
            tools.isNotEmpty() &&
            !GitHubTaskContinuity.offlineEvidence(task) &&
            evidence.remainingTaskMillis() != 0L &&
            evidence.taskAdmissionFailure() == null
        ) {
            val receipts = evidence.snapshot().first
            if (!unsettledOperations(receipts) && GitHubPendingApproval.snapshot(receipts).isEmpty()) {
                val trusted = tools.filter { tool ->
                    tool.modelVisible && evidence.trustsTool(tool.name) && authorizedTools.ifEmpty { tools }.any { it.name == tool.name && it.modelVisible }
                }
                val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic()))
                val capacity = GitHubChecklistBudget.acquisitionCapacity(receipts, remainingToolCalls(), reserve, requested = issueWidth)
                val placement = if (placeIssues) {
                    GitHubReviewComparison.plan(task, trusted, receipts, authorizedTools.ifEmpty { trusted }, acquireSource = false, bindSourceOnly = true)
                } else {
                    null
                }
                // PR selection and issue inventory are independent reads. Keep each
                // call visible to the normal schema, budget and approval boundaries.
                val reads = buildList {
                    placement?.nextCall?.let { add(it) }
                    if (capacity > size) {
                        firstRepositoryObservation(trusted, exchanges)?.let { first ->
                            initialLookupIssued = true
                            add(first)
                        }
                    }
                    if (issueRepair && capacity > size) {
                        // Launch the first diagnosis beside intake as soon as a
                        // complete report and the selected revision are available.
                        val bound = placement == null || placement.checkpoint["task_source_binding"] != null
                        val firstDiagnosis = receipts.values.none { row ->
                            (row["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_read"
                        }
                        if (bound && firstDiagnosis && isEmpty()) {
                            val lookupStarted = receipts.values.any { (it["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_search" }
                            val available = if (lookupStarted) trusted.filter { it.name.githubOperationFamily() == "github_read" } else trusted
                            issueSourceRead(available, receipts, reserve)?.let { add(it) }
                        }
                        if (capacity > size) addAll(issueReads(trusted, exchanges, receipts, reserve, planned = size))
                    }
                }.distinctBy { it.callId }.take(capacity)
                if (reads.isNotEmpty()) {
                    validatePublication()
                    val source = reads.firstOrNull { it.name.githubOperationFamily() in setOf("github_read", "github_search") }
                    progress(
                        when {
                            placement?.nextCall != null -> "Resolving the latest open PR and gathering independent issue evidence"
                            source != null && reads.size > 1 -> "Checking the first reported problem while reading ${reads.size - 1} more issue reports"
                            source != null -> "Checking the first reported problem at the selected revision"
                            else -> "Reading ${reads.size} issue records from the selected repository"
                        }
                    )
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    reads.forEach { emit(it) }
                    emit(ProviderEvent.Completed)
                    return true
                }
                if (placement != null && placement.checkpoint["task_source_binding"] == null) {
                    val blocked = GitHubReviewComparison.blockedFailure(placement)
                    emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.REVIEW_COMPARISON_BLOCKED, failureCode = blocked.errorCode, originalFailure = blocked))
                    return true
                }
                val next = issueSourceRead(trusted, receipts, reserve)
                if (next != null) {
                    validatePublication()
                    lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                    progress(if (next.name.githubOperationFamily() == "github_search") "Locating the reported error in the selected revision" else "Reading the source lines returned by the issue search")
                    emit(next)
                    emit(ProviderEvent.Completed)
                    return true
                }
            }
        }
        return false
    }

    /** Use the same authorized read for tool selection, stall recovery and dispatch. */
    private suspend fun issueSourceRead(
        tools: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        reserve: Int
    ): ProviderEvent.ToolCall? {
        if (!issueRepair ||
            readOnlyEvidenceRecovery ||
            initiallyVerifiedComplete ||
            receipts.isEmpty() ||
            tools.isEmpty() ||
            GitHubTaskContinuity.offlineEvidence(task) ||
            !evidence.complete()
        ) {
            return null
        }
        val slots = GitHubChecklistBudget.acquisitionCapacity(receipts, remainingToolCalls(), reserve, requested = 4)
        if (slots == 0) return null
        val head = evidence.acceptedHeadSha(workspaceHead) ?: return null
        val work = evidence.issueRemediation(task) ?: return null
        val projected = linkedSetOf<String>()
        val planned = GitHubExecutionContinuation.nextIssueSource(work, receipts, tools, head, slots) { id ->
            if (projected.size < 8) projected += id
        }
        // Only rehydrate relevant, previously issued searches. The evidence
        // book checks the durable bytes, receipt identity, epoch and schema.
        val restored = if (projected.isNotEmpty() && planned?.name?.githubOperationFamily() != "github_read") {
            val readers = tools.filter { it.name.githubOperationFamily() == "github_read" }
            if (readers.isEmpty()) null else evidence.nextPinnedSearchRead(projected, readers, readers)
        } else {
            null
        }
        val next = restored ?: planned ?: return null
        return next.takeIf { independentReadReady(it.name, it.arguments, receipts, now()) }
    }

    private suspend fun issueReads(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        receipts: Map<String, JsonObject>,
        reserve: Int,
        single: Boolean = false,
        planned: Int = 0
    ): List<ProviderEvent.ToolCall> {
        if (receipts.isEmpty() || tools.isEmpty() || !issueRepair || GitHubTaskContinuity.offlineEvidence(task)) return emptyList()
        val work = evidence.issueRemediation(task) ?: return emptyList()
        if (work.closureOnly || work.groups.isEmpty()) return emptyList()
        val repository = (work.cohort["repository"] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        val queue = GitHubIssueQueue(work.cohort, work.previous, receipts.values)
        val available = GitHubChecklistBudget.acquisitionCapacity(receipts, remainingToolCalls(), reserve + planned, requested = Int.MAX_VALUE)
        val capacity = queue.intakeCapacity(available, if (single) 1 else issueWidth - planned)
        if (capacity == 0) return emptyList()
        val prior = exchanges.flatMap { it.calls }.filter {
            it.name.githubOperationFamily() == "github_issue" && it.arguments["action"] == JsonPrimitive("context")
        }.mapNotNull { (it.arguments["issue_number"] as? JsonPrimitive)?.intOrNull }.toSet()
        return queue.pending(capacity, prior).mapNotNull { id ->
            val route = GitHubLookupRoute.Request(GitHubLookupRoute.ISSUE, id, null, null, newestFirst = false, filesOnly = false, patches = false)
            val read = route.firstRead(tools, repository, branch = null, verifyLive = true) ?: return@mapNotNull null
            if (!independentReadReady(read.name, read.arguments, receipts, now())) return@mapNotNull null
            val key = GitHubEvidenceBook.digest("${evidence.checkpointBinding()}|issue-context|$id").take(24)
            read.copy(callId = "issue-$key").takeUnless { call -> receipts.values.any { it["call_id"] == JsonPrimitive(call.callId) } }
        }
    }

    private suspend fun firstRepositoryObservation(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): ProviderEvent.ToolCall? {
        // A prior status probe or PR selection is independent of issue intake.
        // Match the native probe identity, tool and arguments. A failed access
        // check or any other repository operation still suppresses bootstrap.
        val probe = if (issueIntake) GitHubCapabilityReadiness.statusProbe(authorizedTools.ifEmpty { tools }) else null
        fun preflight(name: String, id: String?, args: JsonObject?) =
            (placeIssues && name.githubOperationFamily() == "github_pr" && args?.get("action") in setOf(JsonPrimitive("list"), JsonPrimitive("context"))) ||
                (probe != null && probe.callId == id && probe.name == name && probe.arguments == args)
        val incompatible = evidence.snapshot().first.values.any { row ->
            val name = (row["tool"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            row["trusted"] != JsonPrimitive(true) ||
                row["success"] != JsonPrimitive(true) ||
                row["verification_eligible"] == JsonPrimitive(false) ||
                !preflight(name, (row["call_id"] as? JsonPrimitive)?.contentOrNull, row["arguments"] as? JsonObject)
        }
        if (exchanges.any { exchange -> exchange.calls.any { it.name != GitHubAuthorizedCatalog.TOOL && !preflight(it.name, it.callId, it.arguments) } } ||
            incompatible ||
            remainingToolCalls()?.let { it > GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic())) } != true ||
            evidence.remainingTaskMillis() == 0L ||
            GitHubRepositoryLifecycle.intent(task) != null ||
            evidence.taskAdmissionFailure() != null
        ) {
            return null
        }
        val contract = evidence.acceptedPromptContract() ?: return null
        val repository = (contract["repository"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val trusted = tools.filter { it.modelVisible && evidence.trustsTool(it.name) }
        if (lookup != null || issueIntake) {
            val accepted = evidence.acceptedTaskRequest() ?: return null
            val request = GitHubTaskContinuity.request(task)
            if (initialLookupIssued || delegate.handlesToolsInternally || resumeClaimExtraction || GitHubTaskContinuity.request(accepted) != request || GitHubTaskContinuity.request(currentRequest) != request) return null
            val route = lookup ?: GitHubLookupRoute.Request(
                GitHubLookupRoute.ISSUES,
                number = null,
                state = "open",
                pageSize = 100,
                newestFirst = false,
                filesOnly = false,
                patches = false,
                exhaustive = true
            ).takeIf { GitHubIssueIntent.allowsIntake(request, repository) } ?: return null
            return route.firstRead(trusted, repository, (contract["accepted_branch"] as? JsonPrimitive)?.contentOrNull, verifyLive = issueIntake)
        }
        val contexts = trusted.filter { GitHubOperationTool.operationName(it.name) == "github_context" }
        if (contexts.isEmpty() || contexts.any { !it.name.githubReadFacadeMatches(contexts.first().name) }) return null
        return GitHubStatusRequest.nextCall(contexts, emptyMap(), now(), acceptedRepository = repository)
    }

    private suspend fun FlowCollector<ProviderEvent>.refreshStaleClaim(draft: String, report: JsonObject, receipts: Map<String, JsonObject>, staleIds: List<String>, tools: List<AgentToolDefinition>): Boolean {
        if (staleIds.isEmpty() ||
            report["task_outcome"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("CONFIGURATION_INVALIDATED")) ||
            (report["execution_ledger"] as? JsonObject)?.get("unresolved_remote_outcomes") != JsonPrimitive(0) ||
            GitHubPendingApproval.snapshot(receipts).isNotEmpty() ||
            evidence.remainingTaskMillis() == 0L
        ) {
            return false
        }
        val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls())
        if (remaining != null && remaining <= GitHubChecklistBudget.cleanupReserve(receipts)) return false
        val live = GitHubExecutionContinuation.staleRead(staleIds, tools, receipts, resumeRequestKey, authorizedTools)
        // Refresh independent mutable reports together. Retain the original
        // request key, so a later pass cannot refresh the same fact repeatedly.
        val refreshes = if (issueRepair &&
            live != null &&
            live.name.githubOperationFamily() == "github_issue" &&
            live.arguments["action"] == JsonPrimitive("context")
        ) {
            val slots = GitHubChecklistBudget.acquisitionCapacity(receipts, remaining, requested = issueWidth)
            staleIds.asSequence().mapNotNull { id ->
                GitHubExecutionContinuation.staleRead(listOf(id), tools, receipts, resumeRequestKey, authorizedTools)
            }.filter { it.name == live.name && it.arguments["action"] == JsonPrimitive("context") }
                .distinctBy { it.callId }.take(slots).toList()
        } else {
            emptyList()
        }
        val call = live ?: if (GitHubRequestCompletion.requiresRepositoryEvidence(task) &&
            GitHubExecutionContinuation.canResume(report, receipts, remaining, evidence.remainingTaskMillis()) &&
            (report["stage_budget"] as? JsonObject)?.get("acquisition_allowed") == JsonPrimitive(true)
        ) {
            evidence.nextPinnedSearchRead(staleIds, tools, authorizedTools)
        } else {
            null
        }
        if (call == null) return false
        validatePublication()
        evidence.retainVerdict(JsonObject(report + ("response_delivered" to JsonPrimitive(false))))
        // Fresh transport can reverify the saved answer. A pinned read advances
        // the task independently; the old search observation remains stale.
        if (live != null || call.name == GitHubAuthorizedCatalog.TOOL) refreshDraft = draft
        progress(
            when {
                refreshes.size > 1 -> "Refreshing ${refreshes.size} issue reports before verifying the saved answer"
                live != null -> "Refreshing the expired GitHub observation before publishing the saved answer"
                call.name == GitHubAuthorizedCatalog.TOOL -> "Loading the authorized reader for the pinned source"
                else -> "Continuing from the source path and commit returned by search"
            }
        )
        lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
        refreshes.ifEmpty { listOf(call) }.forEach { emit(it) }
        emit(ProviderEvent.Completed)
        return true
    }

    private suspend fun FlowCollector<ProviderEvent>.recoverGraphIndex(tools: List<AgentToolDefinition>): Boolean {
        if (!GitHubTestChecklist.integration(task) && !GitHubTaskContinuity.control(currentRequest)) return false
        val receipts = evidence.snapshot().first
        val pending = GitHubExecutionLedger.pendingGraphIndex(receipts) ?: return false
        val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls())
        val cleanup = GitHubChecklistBudget.cleanupReserve(receipts)
        if (remaining != null && remaining in 1..cleanup && GitHubTestChecklist.integration(task)) return false
        val call = GitHubSelfTestGraph.statusForPendingIndex(pending, tools, receipts.values, resumeRequestKey)
        if (call != null && (remaining == null || remaining > cleanup)) {
            validatePublication()
            progress("Checking the original Gateway index attempt for the selected repository revision")
            emit(call)
            emit(ProviderEvent.Completed)
        } else {
            // The earlier graph write remains unconfirmed, but native reads do
            // not share its index state. Continue the authorized audit after its
            // one bounded reconciliation read; retain the original obligation.
            // A fixture mutation or another graph operation cannot use this path.
            if (GitHubTestChecklist.integration(task) && (remaining == null || remaining > cleanup)) {
                val allocation = evidence.stageBudget(receipts, remaining, GitHubSelfTestFixtures.minimumCalls(tools))
                val independent = withContext(computationDispatcher) {
                    GitHubTestChecklist.nextIndependentRead(task, tools, receipts, remainingToolCalls(), (allocation["verification_reserve"] as? JsonPrimitive)?.intOrNull ?: 0)
                        ?.takeIf { "view_cursor" in it.arguments || (GitHubTransportRecovery.retryNotBefore(receipts.values, it) ?: 0L) <= now() }
                }
                if (independent != null) {
                    validatePublication()
                    progress("Continuing independent GitHub reads while the saved graph outcome remains unconfirmed")
                    emit(independent.copy(callId = independent.callId + "-${receipts.size}"))
                    emit(ProviderEvent.Completed)
                    return true
                }
            }
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_CHECKPOINT))
        }
        return true
    }

    /**
     * Only the current direct writer can offer this one-shot candidate to the normal verifier.
     * A reviewed provider, restored failure or provider-supplied error code cannot opt in.
     */
    private suspend fun exhaustedReviewCandidate(failure: ProviderEvent.Failed): String? {
        val writer = delegate as? dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSession ?: return null
        val text = writer.takeExhaustedDraft(failure) ?: return null
        if (!GitHubRequestCompletion.informational(task) ||
            GitHubTaskCoverage.matches(task) ||
            !evidence.complete() ||
            evidence.taskAdmissionFailure() != null ||
            evidence.remainingTaskMillis() == 0L
        ) {
            return null
        }
        val receipts = evidence.snapshot().first
        if (unsettledOperations(receipts) ||
            GitHubPendingApproval.snapshot(receipts).isNotEmpty() ||
            receipts.values.none { it["trusted"] == JsonPrimitive(true) && it["success"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        ) {
            return null
        }
        return withContext(computationDispatcher) {
            // Exclude the unfinished last block. Only the verifier's receipt-backed facts can render.
            val end = text.lastIndexOf("\n\n")
            if (end <= 0 || text.trimStart().firstOrNull() in listOf('{', '[', '<')) return@withContext null
            val prefix = dev.chungjungsoo.gptmobile.data.agent.GitHubAssistantPresentation.candidate(text.substring(0, end), task)
            GitHubCandidateBlocks.select(prefix, GitHubRequestCompletion.requirements(task)).takeIf { it.isNotBlank() }
        }
    }

    private suspend fun FlowCollector<ProviderEvent>.deliverDraftRound(round: DraftRound, tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) {
        val (draft, calls, completed, failed, providerFailure) = round
        if (failed || !completed) {
            if (!calls && providerFailure?.errorCode == "GITHUB_FINALIZATION_RESERVE_REACHED") {
                val receipts = evidence.snapshot().first
                val saved = (evidence.retainedClaimExtraction()?.get("draft") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
                val candidate = saved ?: withContext(computationDispatcher) { GitHubPartialReport.fromReceipts(receipts) }.takeIf(String::isNotBlank)
                emitAll(publish(candidate, GitHubAcceptancePublicationEvidence.Entry.RETAINED_OBSERVATIONS, providerFailure.errorCode, providerFailure))
                return
            }
            if (!calls && providerFailure?.errorCode == "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED") {
                val candidate = exhaustedReviewCandidate(providerFailure)
                if (candidate != null) {
                    emitAll(publish(candidate, GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE, providerFailure.errorCode, providerFailure))
                    return
                }
            }
            // The answer was written and then failed a check of its own form. No retry follows, so
            // verify and show that text. Reporting only the failure would discard the finished work.
            if (!calls && draft.isNotBlank() && providerFailure != null && providerFailure.errorCode in RETAINED_DRAFT_FAILURES && GitHubAnswerPresentation.canShowDraft(evidence.snapshot().first.values)) {
                retainDraftDelivery(draft, GitHubDraftDelivery.State.FINISHED)
                emitAll(publish(draft, GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE, providerFailure.errorCode, providerFailure))
                return
            }
            // The runner owns retries and protocol repair. Do not turn a transient
            // failure into completion before that policy has had a chance to run.
            // Failure prose is published by retainedFailureResponse after the
            // runner's recovery decision. Publishing it here as well duplicates
            // the same terminal report when that failure reaches the runner.
            emit(providerFailure ?: ProviderEvent.Failed("GitHub response ended before verification. Receipts remain available.", errorCode = "GITHUB_EVIDENCE_REQUIRED"))
            return
        }
        if (calls || (draft.isBlank() && tools.isNotEmpty())) {
            emit(ProviderEvent.Completed)
            return
        }
        if (draft.isNotBlank()) retainDraftDelivery(draft, GitHubDraftDelivery.State.FINISHED)
        emitAll(publish(draft, GitHubAcceptancePublicationEvidence.Entry.COMPLETED_DRAFT, continuationTools = tools, continuationExchanges = exchanges))
    }

    /** Only Continue reads this record. Its loss must not cost the person the answer that is ready now. */
    private suspend fun retainDraftDelivery(draft: String, state: GitHubDraftDelivery.State) {
        try {
            evidence.retainDraftDelivery(draft, state)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Publication revalidates access and reports a storage failure itself.
        }
    }

    private data class DraftRound(val draft: String, val calls: Boolean, val completed: Boolean, val failed: Boolean, val failure: ProviderEvent.Failed?)

    private fun reviewOriginFailure(failure: ProviderEvent.Failed): Boolean =
        failure.errorCode?.startsWith("GITHUB_REVIEW_") == true ||
            failure.failureDetails?.get("review_stage") in setOf(JsonPrimitive("answer_review"), JsonPrimitive("review_compatibility"))

    private fun deliverRetainedReport(): Flow<ProviderEvent> = flow {
        validatePublication()
        val saved = evidence.retainedAnswer(includeEarlierFindings = true)
        if (saved == null) {
            emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.RETAINED_REPORT_UNAVAILABLE))
            return@flow
        }
        val (body, verdict) = saved
        val text = "## Saved report\n\nThese are the retained observations from the accepted task; no new repository checks were run.\n\n$body"
        emit(ProviderEvent.TextDelta(text, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT)))
        val delivered = evidence.retainVerdict(
            JsonObject(
                verdict + buildJsonObject {
                    put("response_delivered", true)
                    put("response_sha256", GitHubEvidenceBook.digest(text))
                    put("delivery_mode", "RETAINED_REPORT")
                }
            )
        )
        onPublication(delivered)
        if (delivered["completion_verified"] == kotlinx.serialization.json.JsonPrimitive(true)) {
            emit(ProviderEvent.Completed)
        } else {
            emit(
                ProviderEvent.Failed(
                    "The saved report was delivered. Its unfinished task requirements remain recorded; no tool operation was repeated.",
                    errorCode = "GITHUB_TASK_INCOMPLETE",
                    transportComplete = true,
                    taskOutcome = "PARTIAL",
                    failureDetails = GitHubTaskLifecycle.acceptanceFailureDetails(delivered, retainedReport = true)
                )
            )
        }
    }

    private suspend fun canRecoverRepositoryEvidence(session: AgentProviderSession, round: DraftRound, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>): Boolean {
        val failure = round.failure ?: return false
        if (round.calls ||
            round.completed ||
            !round.failed ||
            session.handlesToolsInternally ||
            !(ciDiagnosis || GitHubRequestCompletion.informational(task)) ||
            (session as? GitHubReviewedSession)?.consumeRepositoryEvidenceFailure(failure) != true
        ) {
            return false
        }
        val contract = evidence.acceptedPromptContract() ?: return false
        val acceptedCalls = (contract["effective_tool_call_limit"] as? JsonPrimitive)?.intOrNull ?: return false
        val remaining = remainingToolCalls() ?: return false
        return contract["request_digest"] == JsonPrimitive(GitHubEvidenceBook.digest(task)) &&
            (contract["repository"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true &&
            acceptedCalls > 0 &&
            remaining <= acceptedCalls &&
            remaining > GitHubChecklistBudget.ordinaryVerificationReserve(executionCallLimit, refreshVerificationCriteria(evidence.diagnostic())) &&
            evidence.taskAdmissionFailure() == null &&
            readOnlyEvidenceTools(tools).isNotEmpty() &&
            receipts.values.none {
                GitHubExecutionLedger.receiptState(it) in setOf(
                    GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME,
                    GitHubExecutionLedger.ReceiptState.DISPATCHED,
                    GitHubExecutionLedger.ReceiptState.WAITING_FOR_APPROVAL
                )
            }
    }

    private fun readOnlyEvidenceTools(tools: List<AgentToolDefinition>): List<AgentToolDefinition> = tools.filter { tool ->
        tool.modelVisible &&
            evidence.trustsTool(tool.name) &&
            tool.name.githubOperationFamily() in setOf(
                GitHubAuthorizedCatalog.TOOL, "github", "github_context", "github_ci", "github_pr", "github_read",
                "github_search", "github_issue", "github_release", "github_repository", "repository_graph", "repository_workspace"
            )
    }

    private fun draftEvents(session: AgentProviderSession, tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
        if (!readOnlyEvidenceRecovery) return session.streamRound(tools, exchanges)
        if (session.handlesToolsInternally) return flowOf(GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.INTERNAL_TOOL_EXECUTOR))
        val readTools = readOnlyEvidenceTools(tools)
        var invocationId: String? = null
        return session.streamRound(readTools, exchanges).transformWhile { event ->
            if (event is ProviderEvent.RequestConfigured) invocationId = event.invocationId ?: invocationId
            if (event is ProviderEvent.Usage) invocationId = event.invocationId ?: invocationId
            val reason = when (event) {
                is ProviderEvent.ToolResult -> GitHubProposalRefusal.Reason.UNEXPECTED_TOOL_RESULT
                is ProviderEvent.ToolCall -> {
                    val tool = readTools.singleOrNull { it.name == event.name }
                    val args = event.arguments
                    when {
                        tool == null -> GitHubProposalRefusal.Reason.UNADVERTISED_TOOL
                        ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() -> GitHubProposalRefusal.Reason.INVALID_ARGUMENTS
                        "view_cursor" in args && args.keys != setOf("view_cursor") -> GitHubProposalRefusal.Reason.MIXED_CURSOR_ARGUMENTS
                        tool.name == GitHubAuthorizedCatalog.TOOL -> null
                        GitHubAuthorizationBoundary.isBranchSelection(tool.name, args) -> GitHubProposalRefusal.Reason.BRANCH_SELECTION
                        tool.name == "github" && args["action"] == JsonPrimitive("build_index") -> GitHubProposalRefusal.Reason.REMOTE_INDEX_MUTATION
                        !GitHubAuthorizationBoundary.isReplayableRead(tool.name, args) -> GitHubProposalRefusal.Reason.NON_READ_OPERATION
                        else -> null
                    }
                }
                else -> null
            }
            if (reason == null) {
                emit(event)
            } else {
                val refused = GitHubProposalRefusal.failure(reason, (event as? ProviderEvent.ToolCall) ?: (event as? ProviderEvent.ToolResult)?.call, invocationId)
                if (event is ProviderEvent.ToolCall) session.observeRefusedProposal(event, refused)
                emit(refused)
            }
            reason == null
        }
    }

    private suspend fun issueStatusProposal(call: ProviderEvent.ToolCall, schema: JsonObject?): ProviderEvent.ToolCall {
        if (!issueRepair ||
            !placeIssues ||
            schema == null ||
            call.arguments["action"] != JsonPrimitive("status") ||
            "ref" !in call.arguments ||
            !evidence.trustsTool(call.name) ||
            !evidence.complete()
        ) {
            return call
        }
        val contract = evidence.acceptedPromptContract() ?: return call
        val target = GitHubIssueQueue.statusForTarget(call.name, call.arguments, contract) ?: return call
        if (ToolArgumentValidator.errors(target, schema).isNotEmpty() || !GitHubAuthorizationBoundary.isReplayableRead(call.name, target)) return call
        return call.captureProviderInvocation().copy(arguments = target)
    }

    override suspend fun issueReplayProgress(): JsonObject? {
        if (!issueRepair || verificationOnlyRequested || !evidence.complete()) return null
        val work = evidence.issueRemediation(task) ?: return null
        val queue = GitHubIssueQueue(work.cohort, work.previous, evidence.snapshot().first.values)
        return queue.progress(evidence.acceptedPromptContract()?.get("task_source_binding") as? JsonObject)
    }

    private suspend fun FlowCollector<ProviderEvent>.collectDraft(session: AgentProviderSession, tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): DraftRound {
        observedAdvertisedToolCount = null
        val draft = StringBuilder()
        var calls = false
        var completed = false
        var failed = false
        var providerFailure: ProviderEvent.Failed? = null
        val textLineages = mutableSetOf<dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage>()
        draftEvents(session, GitHubReviewComparison.withoutSettledQuestion(task, evidence.snapshot().first, tools), exchanges).collect { event ->
            when (event) {
                is ProviderEvent.RequestConfigured -> {
                    event.advertisedToolCount?.takeIf { it in 0..16_000_000 }?.let { observedAdvertisedToolCount = it }
                    emit(event)
                }
                is ProviderEvent.TextDelta -> {
                    check(draft.length.toLong() + event.text.length <= 1_048_576) { "GitHub verification draft exceeds capacity" }
                    draft.append(event.text)
                    if (event.text.isNotEmpty() && textLineages.size < 2) textLineages.add(event.lineage)
                }
                is ProviderEvent.ToolCall -> {
                    val schema = tools.singleOrNull { it.name == event.name }?.inputSchema
                    val verificationCall = if (reservedVerificationReads &&
                        "view_cursor" !in event.arguments &&
                        (schema?.get("properties") as? JsonObject)?.containsKey("verify_live") == true &&
                        GitHubAuthorizationBoundary.isReplayableRead(event.name, event.arguments)
                    ) {
                        event.captureProviderInvocation().copy(arguments = JsonObject(event.arguments + ("verify_live" to JsonPrimitive(true))))
                    } else {
                        event
                    }
                    val focused = if (verificationCall.name.githubOperationFamily() == "github_pr" &&
                        verificationCall.arguments["action"] == JsonPrimitive("context") &&
                        verificationCall.arguments.keys.all { it in setOf("owner", "repo", "action", "pull_number", "verify_live") } &&
                        GitHubReviewComparison.matches(task)
                    ) {
                        val plan = GitHubReviewComparison.plan(task, tools, evidence.snapshot().first, authorizedTools, acquireSource = false)
                        val target = plan?.nextCall?.takeIf {
                            plan.checkpoint["state"] == JsonPrimitive("HEAD_REQUIRED") &&
                                it.name == verificationCall.name &&
                                it.arguments["include_files"] == JsonPrimitive(false) &&
                                it.arguments["include_checks"] == JsonPrimitive(false) &&
                                it.arguments["pull_number"] == verificationCall.arguments["pull_number"] &&
                                listOf("owner", "repo").all { key -> verificationCall.arguments[key] == null || verificationCall.arguments[key] == it.arguments[key] }
                        }
                        if (target == null) verificationCall else verificationCall.captureProviderInvocation().copy(arguments = target.arguments)
                    } else {
                        verificationCall
                    }
                    val repaired = evidence.repairSourceRead(issueStatusProposal(focused, schema))
                    val contract = if (ciDiagnosis) evidence.acceptedPromptContract() else null
                    val target = if (ciDiagnosis) evidence.acceptedHeadSha(workspaceHead) else null
                    val repository = (contract?.get("repository") as? JsonPrimitive)?.contentOrNull
                    val scoped = if (target != null && repository != null) {
                        dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.scopedCiRead(
                            repaired,
                            target,
                            repository,
                            (contract?.get("accepted_branch") as? JsonPrimitive)?.contentOrNull,
                            evidence.snapshot().first
                        )
                    } else {
                        repaired
                    }
                    if (scoped == null) {
                        failed = true
                        if (providerFailure == null) {
                            providerFailure = ProviderEvent.Failed(
                                "The proposed CI read targets a different revision or an older attempt. The accepted diagnosis remains scoped to `$target`; historical failures require a separate request.",
                                errorCode = "GITHUB_CI_TARGET_MISMATCH",
                                taskOutcome = "PARTIAL",
                                failureDetails = buildJsonObject {
                                    put("failed_stage", "planning")
                                    put("dispatched", false)
                                    put("accepted_head_sha", target)
                                    put("request_replay_allowed", false)
                                }
                            )
                        }
                    } else if (!failed) {
                        calls = true
                        emit(scoped)
                    }
                }
                is ProviderEvent.ToolResult -> {
                    evidence.observe(event.call, event.result)
                    retainProgress(tools)
                    emit(event)
                }
                is ProviderEvent.Completed -> completed = true
                is ProviderEvent.Failed -> {
                    failed = true
                    if (providerFailure == null) {
                        providerFailure = event
                        retainProgress(tools, event)
                    }
                }
                is ProviderEvent.CombinedAnswer -> failed = true
                else -> emit(event)
            }
        }
        val text = draft.toString()
        if (text.isNotBlank()) {
            val lineage = textLineages.singleOrNull()?.copy(origin = dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)
                ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)
            retainedDraftLineage = GitHubEvidenceBook.digest(text.trim()) to lineage
        }
        return DraftRound(text, calls, completed, failed, providerFailure)
    }

    private suspend fun FlowCollector<ProviderEvent>.handleCheckpointFailure(error: Throwable) {
        // Flow.catch preserves collector failures and cancellation. A failed
        // progress checkpoint stops work before any further provider/tool action.
        val causes = failureCauses(error)
        val policy = causes
            .filterIsInstance<dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException>().firstOrNull()
        val persistence = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict>().firstOrNull()
        val original = (error as? ProgressCheckpointFailure)?.originalFailure
        if (original != null) {
            val checkpoint = buildJsonObject {
                put("acceptance_checkpoint", "UNAVAILABLE")
                if (policy != null) {
                    put("checkpoint_failure_code", "DISPATCH_POLICY_CHANGED")
                    put("resume_required", true)
                }
                persistence?.event()?.failureDetails?.let { put("persistence_failure", it) }
            }
            emit(original.copy(failureDetails = JsonObject(original.failureDetails.orEmpty() + checkpoint)))
            return
        }
        if (policy != null) {
            // Do not ask the old profile to regenerate or acquire more evidence.
            // Earlier durable receipts remain available to a newly authorized run.
            emit(GitHubTaskLifecycle.configurationInvalidated(policy))
            return
        }
        if (persistence != null) {
            emit(persistence.event())
            return
        }
        if (error !is ProgressCheckpointFailure) throw error
        val dispatched = evidence.snapshot().first.values.any { it["dispatched"] == kotlinx.serialization.json.JsonPrimitive(true) }
        emit(
            ProviderEvent.Failed(
                "The GitHub acceptance checkpoint could not be retained. No completion is claimed. Restore local storage and reconcile recorded operations before resuming.",
                errorCode = "GITHUB_EVIDENCE_RETENTION_INCOMPLETE",
                taskOutcome = if (dispatched) "PARTIAL" else "BLOCKED"
            )
        )
    }

    private suspend fun observeExpiredDeadline(failure: ProviderEvent.Failed) =
        failure.copy(failureDetails = JsonObject(failure.failureDetails.orEmpty() + evidence.deadlineTiming()))

    override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = flow {
        val observed = if (failure.failureDetails?.get("stop_reason") == kotlinx.serialization.json.JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
            if (GitHubTaskContinuity.diagnostic(currentRequest)) {
                validatePublication()
                val (receipts, _) = evidence.snapshot()
                emit(ProviderEvent.TextDelta(GitHubTaskContinuity.explain(evidence.diagnostic(), receipts), dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
                emit(ProviderEvent.Completed)
                return@flow
            }
            if (GitHubTaskContinuity.reportOnly(currentRequest)) {
                emitAll(deliverRetainedReport())
                return@flow
            }
            observeExpiredDeadline(failure)
        } else {
            failure
        }
        if (observed.failureDetails?.get("tools_withheld_for_finalization") == JsonPrimitive(true) && GitHubTestChecklist.integration(task)) {
            val receipts = evidence.snapshot().first
            val remaining = remainingToolCalls()
            val checkpoint = withContext(computationDispatcher) {
                val preflight = evidence.classifyBeforeAcquisition(task, authorizedTools, receipts, evidence.fixtureApprovalPreflight())
                evidence.checklist(task, receipts, authorizedTools, remaining, preflight, null)
            }
            val interruption = dev.chungjungsoo.gptmobile.data.agent.GitHubIntegrationFinalization.failureForCheckpoint(observed, checkpoint)
            // The last allowed read may have finished the accepted work. Normal
            // publication still checks authority, retention, approval and uncertainty.
            emitAll(
                publish(
                    null,
                    GitHubAcceptancePublicationEvidence.Entry.INTEGRATION_CHECKPOINT,
                    failureCode = interruption?.errorCode,
                    originalFailure = interruption
                )
            )
            return@flow
        }
        if (failure.errorCode == "DISPATCH_POLICY_CHANGED" || failure.message.startsWith("DISPATCH_POLICY_CHANGED:")) {
            emit(failure.copy(errorCode = "DISPATCH_POLICY_CHANGED", taskOutcome = "CONFIGURATION_INVALIDATED"))
        } else if (!reviewOriginFailure(failure) && dev.chungjungsoo.gptmobile.data.agent.GitHubTaskRecovery.isConnectionUnavailable(failure.message)) {
            // A failed connection is not a claim-verification failure. Keep its actionable cause.
            val findings = evidence.retainedFindings() ?: evidence.retainedAnswer()?.takeIf { it.second["fallback"] == JsonPrimitive("receipt_only") }?.first
            if (findings != null) {
                validatePublication()
                emit(ProviderEvent.TextDelta("## Retained findings\n\n$findings\n\n**Current interruption:** ${failure.message}", dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT)))
            }
            emit(failure.copy(errorCode = failure.errorCode ?: "LOCAL_SERVICE_UNREACHABLE"))
        } else {
            val (receipts, _) = evidence.snapshot()
            if (receipts.values.none { it["trusted"] == kotlinx.serialization.json.JsonPrimitive(true) }) {
                // Finalize the accepted task checkpoint even when the failure occurred
                // during preparation, before a second provider or any GitHub read.
                validatePublication()
                retainProgress(authorizedTools, observed)
                // No GitHub work was observed. A provider denial is a failed request,
                // not partial task verification, and must retain its recovery metadata.
                if (reviewOriginFailure(failure)) {
                    validatePublication()
                    emit(
                        ProviderEvent.TextDelta(
                            "The answer review could not finish. The draft remains unverified, and no GitHub completion is claimed. " +
                                "Choose Resume review to recheck the review configuration. Saved operations are retained. Explicit resumption revalidates the review configuration and reuses receipts; completed operations are not repeated.\n\nRecorded failure: `${failure.errorCode}`.",
                            dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR, failure.invocationId)
                        )
                    )
                }
                emit(observed)
            } else {
                emitAll(publish(null, GitHubAcceptancePublicationEvidence.Entry.RETAINED_FAILURE, failureCode = observed.errorCode, originalFailure = observed))
            }
        }
    }

    private suspend fun renderPublicationStatus(saved: Map<String, JsonObject>, epoch: Long, stopped: Boolean = false, deadlineReached: Boolean = false): Pair<String, JsonObject>? = if (GitHubStatusRequest.matches(task)) {
        val receipts = collection(saved, epoch)
        val acceptedContract = evidence.acceptedPromptContract()
        val acceptedCriteria = (acceptedContract?.get("acceptance_criteria") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val acceptedRepository = (acceptedContract?.get("repository") as? JsonPrimitive)?.contentOrNull
        val baseBudget = evidence.stageBudget(receipts, remainingToolCalls(), 0)
        val budget = GitHubStatusRequest.budget(if (deadlineReached) GitHubChecklistBudget.afterDeadline(baseBudget) else baseBudget)
        withContext(computationDispatcher) {
            GitHubEvidencePolicy.status(receipts, now(), epoch, task, acceptedCriteria, acceptedRepository, reportUnavailable = stopped && receipts.isNotEmpty())?.let { (text, report) ->
                val checkpoint = GitHubStatusRequest.checkpoint(statusPlanTools.ifEmpty { authorizedTools }, receipts, now(), epoch, task, acceptedRepository, report, budget, evidence.readProofMode == GitHubNextActionMode.ACTIVE, evidence.readProofMode != GitHubNextActionMode.LEGACY)
                val stop = checkpoint.getValue("stop_reason") as JsonObject
                val notice = if (stop["code"] == JsonPrimitive("TOOL_BUDGET_EXHAUSTED") || stop["code"] == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
                    val needed = (checkpoint["minimum_check_page_reads"] as? JsonPrimitive)?.intOrNull
                    val cost = needed?.let { " The remaining check inventory needs at least $it more page read" + if (it == 1) "." else "s." }.orEmpty()
                    "\n\n**Collection stopped:** ${(stop["detail"] as JsonPrimitive).content}$cost"
                } else {
                    ""
                }
                (text + notice) to JsonObject(report + mapOf("stage_budget" to budget, "status_checkpoint" to checkpoint, "stop_reason" to stop))
            }
        }
    } else {
        null
    }

    private suspend fun renderPublicationCoverage(
        receipts: Map<String, JsonObject>,
        epoch: Long,
        originalFailure: ProviderEvent.Failed?,
        fixturePreflight: JsonObject?
    ): Pair<String, JsonObject>? = if (GitHubTaskCoverage.matches(task)) {
        val reportingRemaining = remainingToolCalls()
        val baseBudget = evidence.stageBudget(receipts, reportingRemaining, GitHubSelfTestFixtures.minimumCalls(authorizedTools))
        val reportingBudget = if (originalFailure?.failureDetails?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
            GitHubChecklistBudget.afterDeadline(baseBudget)
        } else {
            baseBudget
        }
        withContext(computationDispatcher) {
            val accepted = evidence.acceptedPromptContract()
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.measure("github_integration_report") {
                GitHubEvidencePolicy.testing(receipts, now(), epoch, task, authorizedTools, reportingRemaining, reportingBudget, accepted, fixturePreflight, lastChecklist?.get("execution_plan") as? JsonObject)
            }
        }
    } else {
        null
    }

    // Deterministic metadata construction is separate from the suspend publication
    // state machine; the caller retains the original snapshot and epoch checks.
    private fun buildRetainedPublicationReport(
        report: JsonObject,
        progressDigest: String?,
        verificationRestart: Int,
        publicationBudget: JsonObject,
        resources: JsonObject?,
        descendantsSettled: Boolean,
        retainedFindingsDelivered: Boolean,
        savedFindings: String?,
        stalled: Boolean,
        checklist: JsonObject?,
        originalFailure: ProviderEvent.Failed?,
        publicationFailureCode: String?,
        publicationReceipts: Map<String, JsonObject>,
        retention: JsonObject,
        partial: Boolean,
        retentionComplete: Boolean,
        trustFailures: List<GitHubAcceptancePublicationEvidence.TrustFailure>,
        draft: String?,
        verificationStarted: Long,
        coverage: Pair<String, JsonObject>?,
        evidenceAdvanced: Boolean,
        status: Pair<String, JsonObject>?,
        selectedCiObservation: Pair<String, JsonObject>?,
        lookupObservation: Pair<String, JsonObject>?,
        extraction: ClaimExtraction?,
        verificationPlan: VerificationPlan?,
        ciObservation: Pair<String, JsonObject>?,
        verifyPackagingDraft: Boolean,
        entry: GitHubAcceptancePublicationEvidence.Entry
    ): JsonObject = JsonObject(
        report + buildJsonObject {
            progressDigest?.let { put("checklist_progress_digest", it) }
            put("verification_restarts", verificationRestart)
            put("stage_budget", publicationBudget)
            resources?.let { put("execution_resources", it) }
            put("owned_descendants_settled", descendantsSettled)
            if (retainedFindingsDelivered) {
                put("retained_findings_delivered", true)
                put("retained_findings_scope", "SAME_ACCEPTED_TASK_EPOCH_AND_RECEIPT_SET")
                put("retained_findings_sha256", GitHubEvidenceBook.digest(requireNotNull(savedFindings)))
            }
            put("progress_state", if (stalled) "BLOCKED_UNCHANGED" else "ADVANCED_OR_FIRST_REPORT")
            if (checklist != null) {
                put("test_checklist", checklist)
                val budgetRemaining = ((checklist["stage_budget"] as? JsonObject)?.get("remaining_calls") as? JsonPrimitive)?.intOrNull
                val stop = if (originalFailure != null || publicationFailureCode != null) {
                    buildJsonObject {
                        put("code", originalFailure?.errorCode ?: publicationFailureCode ?: "RECORDED_EXECUTION_FAILURE")
                        put("detail", originalFailure?.message ?: "The recorded failure interrupted this verification stage.")
                        put("source", "RECORDED_EXECUTION_FAILURE")
                        budgetRemaining?.let { put("remaining_tool_calls", it) }
                    }
                } else {
                    GitHubIntegrationReport.stopReason(task, publicationReceipts, authorizedTools, budgetRemaining, checklist)
                }
                put("stop_reason", stop)
            }
            retention.forEach { (key, value) -> put(key, value) }
            put("partial", partial)
            val watchOwnsPolling = report["background_monitoring_registered"] == JsonPrimitive(true) &&
                retentionComplete &&
                originalFailure == null &&
                publicationFailureCode == null &&
                descendantsSettled &&
                trustFailures.isEmpty()
            put("resume_required", partial && !watchOwnsPolling)
            if (partial) {
                put("completion_verified", false)
                val blockedOutcomes = setOf("BLOCKED", "WAITING_FOR_APPROVAL")
                val scopedIdentities = originalFailure?.failureDetails?.get("partial_scope") == JsonPrimitive("OBSERVED_PR_AND_BUILD_IDENTITIES") &&
                    originalFailure.taskOutcome == "PARTIAL" &&
                    trustFailures.isEmpty() &&
                    retentionComplete &&
                    !evidenceAdvanced &&
                    GitHubPendingApproval.snapshot(publicationReceipts).isEmpty() &&
                    publicationReceipts.values.none { it["requires_reconciliation"] == JsonPrimitive(true) } &&
                    report["task_outcome"] != JsonPrimitive("WAITING_FOR_APPROVAL")
                val outcome = if (scopedIdentities) {
                    "PARTIAL"
                } else {
                    originalFailure?.taskOutcome?.takeIf { it in blockedOutcomes }
                        ?: (report["task_outcome"] as? JsonPrimitive)?.content?.takeIf { it in blockedOutcomes }
                        ?: "PARTIAL"
                }
                put("task_outcome", outcome)
            }
            val truncated = originalFailure?.errorCode == "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED" && draft != null
            put("model_round_finished", !truncated && (draft != null || originalFailure?.failureDetails?.get("draft_retained") == JsonPrimitive(true)))
            if (truncated) put("truncated_draft_candidate", true)
            if (originalFailure?.let(::reviewOriginFailure) == true) {
                put("review_candidate_retained", privateReviewCandidate()?.isNotBlank() == true || originalFailure.failureDetails?.get("draft_retained") == JsonPrimitive(true))
                put("delivery_mode", "DETERMINISTIC_RECEIPT_PARTIAL")
                put("additional_verification_model_dispatched", false)
            }
            put("verification_elapsed_ms", ((System.nanoTime() - verificationStarted) / 1_000_000).coerceAtLeast(0))
            put("verification_measurement", "Observed answer verification and rendering, including claim extraction when used")
            originalFailure?.let { failure ->
                GitHubTaskLifecycle.failureMetadata(failure).filterKeys { it != "stop_reason" }.forEach { (key, value) -> put(key, value) }
                put(
                    "stop_reason",
                    buildJsonObject {
                        put("code", failure.failureDetails?.get("stop_reason") as? kotlinx.serialization.json.JsonPrimitive ?: kotlinx.serialization.json.JsonPrimitive(failure.errorCode ?: "RECORDED_EXECUTION_FAILURE"))
                        put("detail", failure.message)
                        put("source", "RECORDED_EXECUTION_FAILURE")
                        failure.failureDetails?.get("recovery_action")?.let { put("recovery_action", it) }
                        if (failure.failureDetails?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
                            (checklist?.get("pagination_resume") as? JsonObject)?.get("next_call")?.let { put("next_call_after_renewal", it) }
                        }
                        remainingToolCalls()?.let { put("remaining_tool_calls", it) }
                    }
                )
                put(
                    "original_failure",
                    buildJsonObject {
                        // Details must not replace the terminal event's identity.
                        failure.failureDetails?.filterKeys { it !in setOf("code", "message", "transport_complete", "invocation_id") }
                            ?.forEach { (key, value) -> put(key, value) }
                        put("code", failure.errorCode.orEmpty())
                        failure.invocationId?.let { put("invocation_id", it) }
                        put("message", failure.message)
                        put("transport_complete", failure.transportComplete)
                    }
                )
            }
            if (partial && "verification_failure" !in report) {
                put(
                    "verification_failure",
                    publicationFailureCode ?: if (!retentionComplete) {
                        "GITHUB_EVIDENCE_RETENTION_INCOMPLETE"
                    } else if (coverage != null || report["claims_verified"] == kotlinx.serialization.json.JsonPrimitive(true)) {
                        "GITHUB_TASK_INCOMPLETE"
                    } else {
                        "GITHUB_EVIDENCE_REQUIRED"
                    }
                )
            }
            val publicationSource = when {
                evidenceAdvanced -> GitHubAcceptancePublicationEvidence.Source.EVIDENCE_ADVANCED
                status != null -> GitHubAcceptancePublicationEvidence.Source.STATUS
                coverage != null -> GitHubAcceptancePublicationEvidence.Source.COVERAGE
                selectedCiObservation != null -> GitHubAcceptancePublicationEvidence.Source.CI_OBSERVATION
                issueIntake && lookupObservation != null -> GitHubAcceptancePublicationEvidence.Source.ISSUE_INTAKE
                lookupObservation?.second?.get("schema") == JsonPrimitive("github.lookup-report.v1") -> GitHubAcceptancePublicationEvidence.Source.LOOKUP_OBSERVATION
                lookupObservation != null -> GitHubAcceptancePublicationEvidence.Source.STATUS
                extraction != null -> GitHubAcceptancePublicationEvidence.Source.CLAIM_EXTRACTION
                else -> GitHubAcceptancePublicationEvidence.Source.PARTIAL_FALLBACK
            }
            val rejectedPlan = verificationPlan as? VerificationPlan.Rejected
            val extractionObservation = when {
                evidenceAdvanced -> null
                status != null || coverage != null || lookupObservation != null || ciObservation != null && !verifyPackagingDraft -> GitHubAcceptancePublicationEvidence.Extraction.NOT_NEEDED
                draft == null -> GitHubAcceptancePublicationEvidence.Extraction.NO_DRAFT
                rejectedPlan != null -> rejectedPlan.observation
                extraction?.failure != null -> GitHubAcceptancePublicationEvidence.Extraction.FAILED
                extraction != null -> GitHubAcceptancePublicationEvidence.Extraction.COMPLETED
                else -> null
            }
            put(
                GitHubAcceptancePublicationEvidence.KEY,
                GitHubAcceptancePublicationEvidence.record(
                    publicationSource,
                    publicationReceipts.size,
                    draft,
                    extractionObservation,
                    verificationPlan?.plannedBatches,
                    rejectedPlan?.requiredTokens,
                    rejectedPlan?.inputLimitTokens,
                    entry,
                    trustFailures,
                    advertisedToolCount = observedAdvertisedToolCount
                )
            )
        }
    )

    private fun stalledChecklistText(checklist: JsonObject?, receiptCount: Int): String {
        val blockers = (checklist?.get("capabilities") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["blocker"] != null }
        return "No new test evidence or changed blockers since the saved checkpoint. $receiptCount receipts retained. " +
            "Send “Show the last useful report” to reopen earlier findings. Remaining dependencies:\n\n" + blockers.distinctBy { it["blocker"] }.joinToString("\n") { "- ${(it["blocker"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()}" }
    }

    private fun publicationWorkReport(execution: JsonObject, effectivePartial: Boolean, reconciliationRequired: Boolean): JsonObject {
        val workReport = JsonObject(
            execution + buildJsonObject {
                put("response_delivered", false)
                if (effectivePartial) {
                    put("partial", true)
                    put("resume_required", true)
                    put("completion_verified", false)
                    if (execution["task_outcome"] == kotlinx.serialization.json.JsonPrimitive("COMPLETED")) put("task_outcome", "PARTIAL")
                }
                if (reconciliationRequired && "verification_failure" !in execution) put("verification_failure", "RECONCILIATION_REQUIRED")
            }
        )
        return if (GitHubTestChecklist.integration(task)) {
            GitHubIntegrationParticipation.attach(GitHubIntegrationExecutionMode.from(task), workReport)
        } else {
            workReport
        }
    }

    // Keep claim work in its own suspend state machine. The caller alone checks
    // the receipt epoch, retains the verdict and emits to the original flow.
    private class PublicationCandidate(
        val rendered: Pair<String, JsonObject>,
        val status: Pair<String, JsonObject>?,
        val coverage: Pair<String, JsonObject>?,
        val ciObservation: Pair<String, JsonObject>?,
        val selectedCiObservation: Pair<String, JsonObject>?,
        val lookupObservation: Pair<String, JsonObject>?,
        val fixturePreflight: JsonObject?,
        val readOnlyIssue: Boolean,
        val verifyPackagingDraft: Boolean,
        val extraction: ClaimExtraction?,
        val verificationPlan: VerificationPlan?
    )

    private suspend fun renderPublicationCandidate(
        draft: String?,
        entry: GitHubAcceptancePublicationEvidence.Entry,
        originalFailure: ProviderEvent.Failed?,
        publicationFailureCode: String?,
        descendantsSettled: Boolean,
        receipts: Map<String, JsonObject>,
        epoch: Long,
        resumeAcceptance: Boolean,
        phase: (GitHubVerificationFault.Phase) -> Unit
    ): PublicationCandidate {
        val stopped = originalFailure != null || remainingToolCalls() == 0
        phase(GitHubVerificationFault.Phase.RECEIPT_RENDERING)
        val ciObservation = renderCiObservation(receipts, epoch) ?: if (stopped) renderCiObservation(receipts, epoch, checkSnapshotOnly = true) else null
        val lookupObservation = renderLookupObservation(receipts, epoch)
        val status = renderPublicationStatus(
            receipts,
            epoch,
            stopped,
            deadlineReached = originalFailure?.failureDetails?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")
        )
        val fixturePreflight = if (GitHubTestChecklist.integration(task)) evidence.fixtureApprovalPreflight() else null
        val coverage = renderPublicationCoverage(receipts, epoch, originalFailure, fixturePreflight)
        phase(GitHubVerificationFault.Phase.CLAIM_PLANNING)
        val verifyPackagingDraft = pendingPackagingRepair(ciObservation?.second) && !draft.isNullOrBlank()
        val stoppedIssueIntake = entry == GitHubAcceptancePublicationEvidence.Entry.RETAINED_OBSERVATIONS &&
            originalFailure?.errorCode == "GITHUB_TASK_INCOMPLETE" &&
            publicationFailureCode == originalFailure.errorCode &&
            originalFailure.failureDetails?.get("stop_reason") == JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS") &&
            originalFailure.failureDetails?.get("failed_stage") == JsonPrimitive("evidence_acquisition")
        val noWrite = if (issueRepair &&
            descendantsSettled &&
            (stoppedIssueIntake || originalFailure == null && publicationFailureCode == null && !draft.isNullOrBlank()) &&
            status == null &&
            coverage == null &&
            lookupObservation == null &&
            ciObservation == null &&
            !resumeClaimExtraction &&
            !verificationOnlyRequested &&
            evidence.complete() &&
            !unsettledOperations(receipts) &&
            GitHubPendingApproval.snapshot(receipts).isEmpty()
        ) {
            val candidate = draft?.takeIf {
                entry == GitHubAcceptancePublicationEvidence.Entry.COMPLETED_DRAFT && GitHubAnswerPresentation.canShowDraft(receipts.values)
            }
            readOnlyIssuePublication(candidate.orEmpty(), receipts, epoch)
        } else {
            null
        }
        val specialistReview = if (noWrite == null && descendantsSettled && originalFailure == null && draft != null && status == null && coverage == null && lookupObservation == null && ciObservation == null && GitHubVerificationExecution.automaticSpecialists(evidence.acceptedPromptContract())) {
            independentSpecialistReview?.invoke(receipts, epoch).also { validatePublication() }
        } else {
            null
        }
        val verificationPlan = if (noWrite != null || draft == null || status != null || coverage != null || lookupObservation != null || ciObservation != null && !verifyPackagingDraft) {
            null
        } else {
            progress("Verifying factual claims against exact tool receipts")
            withContext(computationDispatcher) { verificationRequests(draft, receipts, specialistReview) }
        }
        val requests = (verificationPlan as? VerificationPlan.Ready)?.requests
        phase(GitHubVerificationFault.Phase.CLAIM_EXTRACTION)
        val extraction = requests?.let { extract(requireNotNull(draft), it, receipts, epoch, verifyPackagingDraft, resumeAcceptance) }
        phase(GitHubVerificationFault.Phase.ACCEPTANCE_RENDERING)
        val packagingRepair = if (verifyPackagingDraft) verifiedPackagingRepair(ciObservation, extraction) else null
        val selectedCiObservation = ciObservation.takeIf { packagingRepair == null }?.let { observed ->
            if (verifyPackagingDraft && extraction?.failure != null) {
                val failureFields = setOf("verification_failure", "extraction_batches_completed", "extraction_batches_total", "resume_required")
                observed.first to JsonObject(observed.second + extraction.rendered.second.filterKeys { it in failureFields })
            } else {
                observed
            }
        }
        val rendered = (status ?: coverage ?: packagingRepair ?: selectedCiObservation ?: lookupObservation ?: noWrite ?: extraction?.rendered ?: partial(receipts, epoch, publicationFailureCode ?: "GITHUB_EXTRACTION_UNAVAILABLE")).let { result ->
            if (specialistReview == null) result else result.first to JsonObject(result.second + ("specialist_review" to JsonObject(GitHubSpecialistWork.diagnostic(specialistReview) + ("included_in_claim_context" to JsonPrimitive(requests.orEmpty().any { "\"specialist_advice\":" in it.payload })))))
        }
        return PublicationCandidate(
            rendered = rendered,
            status = status,
            coverage = coverage,
            ciObservation = ciObservation,
            selectedCiObservation = selectedCiObservation,
            lookupObservation = lookupObservation,
            fixturePreflight = fixturePreflight,
            readOnlyIssue = noWrite != null,
            verifyPackagingDraft = verifyPackagingDraft,
            extraction = extraction,
            verificationPlan = verificationPlan
        )
    }

    private fun publish(
        draft: String?,
        entry: GitHubAcceptancePublicationEvidence.Entry,
        failureCode: String? = null,
        originalFailure: ProviderEvent.Failed? = null,
        continuationTools: List<AgentToolDefinition> = emptyList(),
        continuationExchanges: List<AgentToolExchange> = emptyList(),
        verificationRestart: Int = 0,
        resumeAcceptance: Boolean = false
    ): Flow<ProviderEvent> = flow {
        val verificationStarted = System.nanoTime()
        var verificationPhase = GitHubVerificationFault.Phase.DESCENDANTS
        var ownedWorkSettled = false
        suspend fun restartPublication(): Boolean {
            if (verificationRestart >= MAX_VERIFICATION_RESTARTS) return false
            validatePublication()
            progress("New GitHub operation evidence arrived; verifying the updated receipts")
            emitAll(
                publish(
                    draft = draft,
                    entry = entry,
                    failureCode = failureCode,
                    originalFailure = originalFailure,
                    continuationTools = continuationTools,
                    continuationExchanges = continuationExchanges,
                    verificationRestart = verificationRestart + 1,
                    resumeAcceptance = resumeAcceptance
                )
            )
            return true
        }
        val publication = try {
            // A delegated provider invocation owns all of its child tool work. Do
            // not terminalize the parent while that invocation can still append a
            // fixture cleanup or reconciliation receipt to this accepted run.
            val descendantsSettled = awaitOwnedDescendants(OWNED_DESCENDANT_WAIT_MILLIS)
            ownedWorkSettled = descendantsSettled
            val publicationFailureCode = if (descendantsSettled) failureCode else "GITHUB_OWNED_DESCENDANTS_PENDING"
            verificationPhase = GitHubVerificationFault.Phase.AUTHORITY
            validatePublication()
            verificationPhase = GitHubVerificationFault.Phase.SNAPSHOT
            val (receipts, epoch) = evidence.snapshot()
            issueWork = evidence.issueRemediation(task)
            val candidate = renderPublicationCandidate(
                draft = draft,
                entry = entry,
                originalFailure = originalFailure,
                publicationFailureCode = publicationFailureCode,
                descendantsSettled = descendantsSettled,
                receipts = receipts,
                epoch = epoch,
                resumeAcceptance = resumeAcceptance
            ) { verificationPhase = it }
            // Claim extraction and deterministic rendering can be slower than an
            // owned tool receipt reaching the evidence book. Never publish a
            // verdict for an older epoch after new repository evidence arrives.
            // Restart below from the new durable receipts instead of cancelling
            // that work or falsely completing against a stale ledger.
            val latest = evidence.snapshot()
            val evidenceAdvanced = latest.second != epoch || latest.first.keys != receipts.keys
            if (evidenceAdvanced && restartPublication()) {
                // Restart from the exact newer epoch in this same collection. A
                // late owned cleanup must not force a second user-visible run, and
                // the stale renderer is discarded before any verdict is retained.
                return@flow
            }
            val publicationReceipts = if (evidenceAdvanced) latest.first else receipts
            val publicationEpoch = if (evidenceAdvanced) latest.second else epoch
            val (renderedText, report) = if (evidenceAdvanced) {
                val (updatedText, updatedReport) = partial(publicationReceipts, publicationEpoch, "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION", candidate.fixturePreflight)
                updatedText to JsonObject(
                    updatedReport + buildJsonObject {
                        put("verification_failure", "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION")
                        put("verification_epoch_started", epoch)
                        put("verification_epoch_observed", publicationEpoch)
                        put("verification_receipts_started", receipts.size)
                        put("verification_receipts_observed", publicationReceipts.size)
                        put("resume_required", true)
                        put("completion_verified", false)
                        put("task_outcome", "PARTIAL")
                    }
                )
            } else {
                withContext(computationDispatcher) { GitHubClaimSourceDelivery.attach(candidate.rendered, sourceDeliveryRecords) }
            }
            val (checklist, progressDigest) = withContext(computationDispatcher) {
                val checklist = (report["test_checklist"] as? JsonObject)?.let { recorded ->
                    val plan = GitHubChecklistSchedule.current(lastChecklist?.get("execution_plan") as? JsonObject, publicationReceipts)
                    if (plan == null) recorded else JsonObject(recorded + ("execution_plan" to plan))
                }
                checklist to checklist?.let { GitHubTestChecklist.progressDigest(task, publicationReceipts, authorizedTools, candidate.fixturePreflight) }
            }
            val previous = evidence.diagnostic()
            val previousProgressDigest = GitHubEvidenceBook.publishedChecklistDigest(previous)
            val stalled = progressDigest != null && previousProgressDigest == kotlinx.serialization.json.JsonPrimitive(progressDigest)
            val savedFindings = if (originalFailure != null && candidate.extraction == null && candidate.coverage == null) evidence.retainedFindings() else null
            val compactReview = report["compact_review_checkpoint"] == JsonPrimitive(true)
            val retainedFindingsDelivered = !compactReview && savedFindings != null && savedFindings != renderedText && savedFindings.length.toLong() + renderedText.length < 1_000_000
            val text = if (retainedFindingsDelivered) {
                "## Retained findings\n\n$savedFindings\n\n## Current checkpoint\n\n$renderedText"
            } else if (compactReview && savedFindings != null) {
                "$renderedText\n\nSend “Show the last useful report” to read the earlier findings."
            } else if (stalled && originalFailure == null) {
                stalledChecklistText(checklist, receipts.size)
            } else {
                renderedText
            }
            verificationPhase = GitHubVerificationFault.Phase.PUBLICATION
            validatePublication()
            val retention = evidence.retentionStatus()
            val retentionComplete = retention["evidence_retention_complete"] == kotlinx.serialization.json.JsonPrimitive(true)
            val publicationBudget = report["stage_budget"] as? JsonObject ?: checklist?.get("stage_budget") as? JsonObject
                ?: evidence.stageBudget(publicationReceipts, remainingToolCalls(), GitHubSelfTestFixtures.minimumCalls(authorizedTools), report)
            val resources = if (!candidate.readOnlyIssue && checklist == null && GitHubRequestCompletion.requiresRepositoryEvidence(task) && report["completion_verified"] != JsonPrimitive(true)) {
                GitHubAnswerPresentation.resources(publicationBudget, authorizedTools, continuationTools)
            } else {
                null
            }
            val partial = !retentionComplete || originalFailure != null || publicationFailureCode != null || report["task_outcome"] != kotlinx.serialization.json.JsonPrimitive("COMPLETED") || report["completion_verified"] != kotlinx.serialization.json.JsonPrimitive(true)
            // A rejected plan with no receipts is an expected incomplete task.
            // Preserve its typed rejection below; an unsupported draft is never proof.
            val trustFailures = evidence.claimTrustFailures(report, publicationReceipts)
            val retained = buildRetainedPublicationReport(
                report = report,
                progressDigest = progressDigest,
                verificationRestart = verificationRestart,
                publicationBudget = publicationBudget,
                resources = resources,
                descendantsSettled = descendantsSettled,
                retainedFindingsDelivered = retainedFindingsDelivered,
                savedFindings = savedFindings,
                stalled = stalled,
                checklist = checklist,
                originalFailure = originalFailure,
                publicationFailureCode = publicationFailureCode,
                publicationReceipts = publicationReceipts,
                retention = retention,
                partial = partial,
                retentionComplete = retentionComplete,
                trustFailures = trustFailures,
                draft = draft,
                verificationStarted = verificationStarted,
                coverage = candidate.coverage,
                evidenceAdvanced = evidenceAdvanced,
                status = candidate.status,
                selectedCiObservation = candidate.selectedCiObservation,
                lookupObservation = candidate.lookupObservation,
                extraction = candidate.extraction,
                verificationPlan = candidate.verificationPlan,
                ciObservation = candidate.ciObservation,
                verifyPackagingDraft = candidate.verifyPackagingDraft,
                entry = entry
            )
            val savedPublication = retainAndRenderPublication(
                retained,
                publicationReceipts,
                publicationEpoch,
                partial,
                originalFailure,
                checklist,
                retentionComplete,
                retention,
                text,
                resources,
                candidate.extraction,
                evidenceAdvanced
            )
            if (savedPublication == null) {
                if (restartPublication()) return@flow
                emit(
                    ProviderEvent.Failed(
                        "GitHub evidence continued changing while acceptance was being verified. All operation receipts remain durable; resume verification after the owned work settles.",
                        errorCode = "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
                        taskOutcome = "PARTIAL"
                    )
                )
                return@flow
            }
            savedPublication
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val recovered = recoverPublicationFailure(failure, verificationPhase, originalFailure) ?: return@flow
            // The fault report starts empty. Keep whether this run's own work had finished before the fault.
            recovered.copy(report = JsonObject(recovered.report + ("owned_descendants_settled" to JsonPrimitive(ownedWorkSettled))))
        }
        deliverPublication(
            publication,
            draft,
            entry,
            failureCode,
            originalFailure,
            continuationTools,
            continuationExchanges,
            resumeAcceptance
        ) { restartPublication() }
    }

    private suspend fun retainAndRenderPublication(
        retained: JsonObject,
        publicationReceipts: Map<String, JsonObject>,
        publicationEpoch: Long,
        partial: Boolean,
        originalFailure: ProviderEvent.Failed?,
        checklist: JsonObject?,
        retentionComplete: Boolean,
        retention: JsonObject,
        text: String,
        resources: JsonObject?,
        extraction: ClaimExtraction?,
        evidenceAdvanced: Boolean
    ): Publication? {
        val preparedReport = evidence.prepareVerificationReport(retained, publicationReceipts)
        val execution = evidence.withNextAction(GitHubExecutionLedger.attach(GitHubAcceptanceLedger.attach(preparedReport, publicationReceipts), publicationReceipts))
        val executionLedger = execution["execution_ledger"] as? JsonObject
        val unresolved = executionLedger?.get("unresolved_remote_outcomes") as? kotlinx.serialization.json.JsonPrimitive
        val reconciliationRequired = unresolved?.content?.toIntOrNull()?.let { it > 0 } == true
        val effectivePartial = partial || executionLedger?.get("requested_task") != kotlinx.serialization.json.JsonPrimitive("VERIFIED_COMPLETE") || execution["task_outcome"] != kotlinx.serialization.json.JsonPrimitive("COMPLETED")
        val effectiveReport = publicationWorkReport(execution, effectivePartial, reconciliationRequired)
        if (evidence.retainVerdictIfCurrent(effectiveReport, publicationEpoch, publicationReceipts.keys) == null) return null
        // A local admission rejection with no receipts is not a repository report.
        // Keep the full durable verdict, but avoid rendering placeholder observations.
        val localInventoryBlock = originalFailure?.let { failure ->
            failure.errorCode == "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE" &&
                failure.failureDetails?.get("dispatched") == JsonPrimitive(false) &&
                failure.failureDetails?.get("github_prerequisite_observation") == JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES")
        } == true
        val concisePreflight = localInventoryBlock &&
            publicationReceipts.isEmpty() &&
            checklist == null &&
            !reconciliationRequired &&
            (executionLedger?.get("pending_approvals") as? JsonArray).isNullOrEmpty() &&
            retentionComplete
        val cause = originalFailure?.let {
            val heading = when {
                it.failureDetails?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED") -> "Time limit reached"
                it.failureDetails?.get("partial_scope") == JsonPrimitive("OBSERVED_PR_AND_BUILD_IDENTITIES") -> "Partial review"
                else -> "Task paused"
            }
            if (it.errorCode == "GITHUB_CHOICE_PENDING") {
                // Local input deliberately has no repository trust. Only the active
                // decision for this run may supply text, never an arbitrary receipt.
                val question = pendingDecision()?.let(GitHubPendingChoice::describeSaved).orEmpty()
                if (question.isEmpty()) {
                    "**Progress saved.** Open the question in the original GitHub conversation to continue.\n\n"
                } else {
                    "**Waiting for your answer**\n\n$question\n\n"
                }
            } else {
                "**$heading.** ${it.message}\n\n"
            }
        }.orEmpty()
        val packagingEvidence = if (GitHubCiObservationReport.matches(task) && effectivePartial) {
            GitHubCiSizeGate.retained(publicationReceipts).values.distinct().takeLast(3)
                .filter { gate -> !text.contains(gate.getValue("job_id").toString()) || !text.contains(gate.getValue("over_budget_bytes").toString()) }
                .joinToString("") { "\n\n" + GitHubCiSizeGate.describe(it) }
        } else {
            ""
        }
        val failures = if (GitHubTaskCoverage.boundedDiagnostic(task)) withContext(computationDispatcher) { GitHubFailureSummary.render(publicationReceipts) } else ""
        val retentionNotice = if (retention["saved_view_retention_complete"] == kotlinx.serialization.json.JsonPrimitive(false)) {
            "\n\n**Evidence retention incomplete:** Some saved result pages could not be durably retained. Accepted operation receipts remain recorded. Recover and persist the same captured result; do not repeat a mutation to regenerate its output."
        } else {
            ""
        }
        val reconciliationNotice = if (reconciliationRequired) {
            "**Task partial: remote outcome unconfirmed.** Reconcile the saved operation receipt and remote state before continuing. A completed response or passing observations cannot establish the outcome of an uncertain operation. No write was repeated.\n\n"
        } else {
            ""
        }
        val approvalNotice = if ((executionLedger?.get("pending_approvals") as? JsonArray)?.isNotEmpty() == true) {
            if (!GitHubPendingApproval.requiresUserInput(requireNotNull(executionLedger)["pending_approvals"] as JsonArray)) {
                "**Completing approved fixture.** The approved fixture is being published. The saved task resumes after native verification.\n\n"
            } else if (originalFailure != null) {
                "A saved approval is still unresolved in this checkpoint. Check its current state before approving or repeating a change.\n\n"
            } else {
                "**Review needed.** Open the saved **Approve & Commit** card to review the change.\n\n"
            }
        } else {
            ""
        }
        return Publication(
            if (concisePreflight) {
                "**GitHub access blocked.** ${requireNotNull(originalFailure).message}\n\nNo repository observations were collected. The requested work remains unfinished."
            } else {
                cause + reconciliationNotice + approvalNotice + GitHubEffectiveRecovery.publicationText(text, effectiveReport, publicationReceipts) + packagingEvidence + resources?.let { GitHubAnswerPresentation.resourceNotice(task, it) }.orEmpty() + failures + retentionNotice
            },
            effectivePartial,
            effectiveReport,
            publicationEpoch,
            publicationReceipts.keys,
            extraction?.failure?.takeUnless { evidenceAdvanced }
        )
    }

    private suspend fun FlowCollector<ProviderEvent>.recoverPublicationFailure(
        failure: Exception,
        verificationPhase: GitHubVerificationFault.Phase,
        originalFailure: ProviderEvent.Failed?
    ): Publication? {
        val causes = failureCauses(failure)
        causes.filterIsInstance<CancellationException>().firstOrNull()?.let { throw it }
        val persistence = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict>().firstOrNull()
        if (persistence != null) {
            // A local save failure must not hide an already uncertain remote
            // operation or be mislabeled as a provider/verification failure.
            val local = persistence.event()
            emit(originalFailure?.copy(failureDetails = JsonObject(originalFailure.failureDetails.orEmpty() + ("persistence_failure" to requireNotNull(local.failureDetails)))) ?: local)
            return null
        }
        causes.firstOrNull {
            it is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
                it is dev.chungjungsoo.gptmobile.data.agent.SavedEvidenceAccessDenied
        }?.let { throw it }
        val policy = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException>().firstOrNull()
        if (policy != null) {
            evidence.retainVerdict(
                buildJsonObject {
                    put("task_outcome", "CONFIGURATION_INVALIDATED")
                    put("changed_policy_fields", JsonArray(policy.fields.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                    put("resume_required", true)
                    put("receipt_count", evidence.snapshot().first.size)
                    put("recovery", "Rebuild using the current authorized catalog and resume the first unfinished requirement; never replay a mutation without reconciliation.")
                }
            )
            throw policy
        }
        // Revalidate access before reading/publishing even the minimal saved
        // evidence report. Do not call the failed renderer a second time.
        try {
            validatePublication()
        } catch (refused: Exception) {
            failureCauses(refused).firstOrNull {
                it is CancellationException ||
                    it is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException ||
                    it is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
                    it is dev.chungjungsoo.gptmobile.data.agent.SavedEvidenceAccessDenied
            }?.let { throw it }
            emit(GitHubVerificationFault.publicationDenied(refused, originalFailure))
            return null
        }
        val (saved, epoch) = evidence.snapshot()
        val fallback = GitHubVerificationFault.partial(failure, verificationPhase, saved, originalFailure)
        val report = evidence.prepareVerificationReport(fallback.report, saved)
        return Publication(fallback.text, true, report, epoch, saved.keys, fallback.failure)
    }

    /** Deliver the captured verdict outside the renderer's exception boundary and coroutine state machine. */
    private suspend fun FlowCollector<ProviderEvent>.deliverPublication(
        publication: Publication,
        draft: String?,
        entry: GitHubAcceptancePublicationEvidence.Entry,
        failureCode: String?,
        originalFailure: ProviderEvent.Failed?,
        continuationTools: List<AgentToolDefinition>,
        continuationExchanges: List<AgentToolExchange>,
        resumeAcceptance: Boolean,
        restartPublication: suspend () -> Boolean
    ) {
        // Collector exceptions must propagate unchanged; they are not formatter failures.
        val (canonicalText, partial, rawReport) = publication
        val retained = evidence.snapshot().first
        val internalFault = rawReport["verification_internal_error"] == JsonPrimitive(true)
        if (!internalFault) evidenceRoutes.observed(rawReport)
        var report = if (internalFault) rawReport else JsonObject(rawReport + ("evidence_route_observations" to evidenceRoutes.diagnostics()))
        suspend fun advancedInternalFault(responseDelivered: Boolean): ProviderEvent.Failed {
            val (currentReceipts, currentEpoch) = evidence.snapshot()
            val failure = requireNotNull(publication.extractionFailure)
            return failure.copy(
                message = failure.message + if (responseDelivered) {
                    " More evidence arrived during delivery. The partial report describes its captured receipt set; it does not verify the newer evidence."
                } else {
                    " More evidence arrived before the partial report could be delivered. The older report was withheld; inspect the saved results and verification diagnostic before resuming."
                },
                failureDetails = JsonObject(
                    failure.failureDetails.orEmpty() + buildJsonObject {
                        put("checkpoint_failure_code", "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION")
                        put("verification_epoch_started", publication.epoch)
                        put("verification_epoch_observed", currentEpoch)
                        put("verification_receipts_started", publication.receiptIds.size)
                        put("verification_receipts_observed", currentReceipts.size)
                        put("response_delivered", responseDelivered)
                        put("completion_verified", false)
                    }
                )
            )
        }
        if (resumeBeforePublication(publication, report, retained, internalFault, draft, entry, originalFailure, continuationTools, continuationExchanges, resumeAcceptance)) return
        val finalOutput = GitHubFinalOutput.project(evidence.acceptedFinalOutput(), report, retained, publication.epoch, draft, canonicalText)
        val explanation = if (finalOutput.diagnostic == null && report["verification_strategy"] != JsonPrimitive("READ_ONLY_ISSUE_CHECKPOINT")) finalExplanation(publication, report) else ExplanationPublication()
        // Compose the diagnostic report after adding eligible prose so its digest covers
        // the same text the user sees. Never change a structured output or a recovery candidate.
        // A failed check is a gap in the report below the answer, not a reason to withhold the answer.
        val savedDelivery = if (entry == GitHubAcceptancePublicationEvidence.Entry.SAVED_CLAIM_EXTRACTION && draft != null) evidence.draftDelivery(draft) else null
        val held = GitHubDraftDelivery.hold(
            draft = draft,
            finished = when {
                originalFailure != null -> originalFailure.errorCode in RETAINED_DRAFT_FAILURES
                else -> entry == GitHubAcceptancePublicationEvidence.Entry.COMPLETED_DRAFT || savedDelivery != null
            },
            alreadyShown = savedDelivery == GitHubDraftDelivery.State.SHOWN,
            requestedFormat = finalOutput.text != null || finalOutput.diagnostic != null,
            separateReport = pendingPackagingRepair(report),
            unsettled = unsettledOperations(retained) || GitHubPendingApproval.snapshot(retained).isNotEmpty(),
            report = report,
            receipts = retained.values
        )
        val presented = if (held == null) GitHubAnswerPresentation.render(task, requireNotNull(draft), canonicalText) else canonicalText
        val composed = GitHubCompoundAnalysis.compose(presented, report, conversationDiagnostic, explanation.suffix.length)
        val integrationMode = GitHubIntegrationExecutionMode.from(task).takeIf { GitHubTestChecklist.integration(task) }
        val participationNotice = integrationMode?.let { GitHubIntegrationParticipation.notice(it, explanation.diagnostic) }.orEmpty()
        val displayedCanonical = finalOutput.text ?: (participationNotice + composed.text)
        report = composed.report
        finalOutput.diagnostic?.let { diagnostic ->
            report = JsonObject(
                report + buildJsonObject {
                    put("final_output", diagnostic)
                    if (finalOutput.failure != null) {
                        put("work_completion_verified", report["completion_verified"] ?: JsonPrimitive(false))
                        put("completion_verified", false)
                        put("task_outcome", "PARTIAL")
                        put("verification_failure", finalOutput.failure)
                    }
                }
            )
        }
        val text = displayedCanonical + explanation.suffix
        if (explanation.diagnostic != null) report = JsonObject(report + ("final_explanation" to explanation.diagnostic))
        if (integrationMode != null) report = GitHubIntegrationParticipation.attach(integrationMode, report, explanation.diagnostic)
        val prepared = try {
            evidence.retainAnswerIfCurrent(text, report, publication.epoch, publication.receiptIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ProgressCheckpointFailure(failure, originalFailure)
        }
        if (!prepared) {
            if (internalFault) {
                // A stale emergency snapshot cannot re-enter the failed normal
                // renderer. Preserve the typed fault without publishing old facts.
                emit(advancedInternalFault(responseDelivered = false))
                return
            }
            if (restartPublication()) return
            emit(
                ProviderEvent.Failed(
                    "GitHub evidence continued changing before the verified answer could be delivered. All operation receipts remain durable; resume verification after the owned work settles.",
                    errorCode = "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
                    taskOutcome = "PARTIAL"
                )
            )
            return
        }
        val origin = if (finalOutput.modelDraft) dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT else dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT
        val displayedLineage = retainedDraftLineage?.takeIf { finalOutput.modelDraft && it.first == GitHubEvidenceBook.digest(displayedCanonical) }?.second
            ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(origin)
        emit(ProviderEvent.TextDelta(displayedCanonical, displayedLineage))
        if (explanation.suffix.isNotEmpty()) {
            emit(ProviderEvent.TextDelta(explanation.heading, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)))
            emit(ProviderEvent.TextDelta(explanation.body, explanation.lineage))
        }
        // Record the draft only after delivery. An interrupted delivery may show it twice, but never not at all.
        if (presented != canonicalText) retainDraftDelivery(requireNotNull(draft), GitHubDraftDelivery.State.SHOWN)
        val delivered = evidence.retainVerdictIfCurrent(
            value = JsonObject(
                report + buildJsonObject {
                    put("response_delivered", true)
                    put("response_sha256", GitHubEvidenceBook.digest(text))
                }
            ),
            expectedEpoch = publication.epoch,
            expectedReceiptIds = publication.receiptIds
        )
        if (delivered == null) {
            if (internalFault) {
                emit(advancedInternalFault(responseDelivered = true))
                return
            }
            emit(
                ProviderEvent.Failed(
                    "GitHub evidence changed during answer delivery. Resume verification to include the new receipts.",
                    errorCode = "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
                    taskOutcome = "PARTIAL"
                )
            )
            return
        }
        onPublication(delivered)
        val unresolved = ((delivered["execution_ledger"] as? JsonObject)?.get("unresolved_remote_outcomes") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()?.let { it > 0 } == true
        val extractionCode = (delivered["failure_code"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeUnless { it == "null" }
        val waitingApproval = (delivered["execution_ledger"] as? JsonObject)?.get("recovery") == kotlinx.serialization.json.JsonPrimitive("WAITING_FOR_APPROVAL")
        val publicationApprovals = (delivered["pending_approvals"] ?: (delivered["execution_ledger"] as? JsonObject)?.get("pending_approvals")) as? JsonArray ?: JsonArray(emptyList())
        val approvalRequiresInput = GitHubPendingApproval.requiresUserInput(publicationApprovals)
        // Only the extraction attempted by this publication owns its live failure
        // and invocation. Its claim checkpoint is resumed separately from primary
        // generation; it cannot authorize generic provider-wait replay.
        val currentFailure = publication.extractionFailure?.takeIf { internalFault } ?: originalFailure ?: publication.extractionFailure?.takeUnless { unresolved }
        val approvalIsPrimary = waitingApproval && currentFailure == null && !unresolved
        val monitoring = delivered["background_monitoring_registered"] == JsonPrimitive(true) &&
            currentFailure == null &&
            !unresolved &&
            !waitingApproval &&
            delivered["evidence_retention_complete"] == JsonPrimitive(true)
        if (monitoring) {
            // The interactive observation is delivered. The durable background watch owns further polls.
            emit(ProviderEvent.Completed)
            return
        }
        if (currentFailure == null && !unresolved && !waitingApproval && GitHubTurnOutcome.of(delivered) == GitHubTurnOutcome.DONE_WITH_GAPS) {
            // The report is finished and names what GitHub refused. The criterion stays unverified.
            emit(ProviderEvent.Notice(GitHubTurnOutcome.notice(delivered), persistent = true))
            emit(ProviderEvent.Completed)
            return
        }
        if (partial || delivered["completion_verified"] != kotlinx.serialization.json.JsonPrimitive(true)) {
            lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.VERIFICATION_REJECTED)
            emit(
                ProviderEvent.Failed(
                    if (approvalIsPrimary) {
                        if (approvalRequiresInput) "Review the saved change to continue." else "The approved fixture is being published. The saved task resumes after native verification."
                    } else {
                        currentFailure?.message?.takeIf { it.isNotBlank() } ?: GitHubExecutionContinuation.incompleteMessage(delivered, evidence.snapshot().first)
                    },
                    errorCode = if (unresolved) {
                        "RECONCILIATION_REQUIRED"
                    } else if (currentFailure != null) {
                        currentFailure.errorCode?.takeIf { it.isNotBlank() } ?: failureCode?.takeIf { it.isNotBlank() } ?: "GITHUB_TASK_INCOMPLETE"
                    } else if (approvalIsPrimary) {
                        "WAITING_FOR_APPROVAL"
                    } else {
                        failureCode ?: extractionCode ?: (delivered["verification_failure"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "GITHUB_TASK_INCOMPLETE"
                    },
                    transportComplete = currentFailure?.transportComplete ?: true,
                    providerLimit = originalFailure?.providerLimit?.takeIf { currentFailure === originalFailure }?.takeUnless { unresolved },
                    invocationId = currentFailure?.invocationId,
                    taskOutcome = when {
                        approvalIsPrimary || currentFailure?.taskOutcome == "BLOCKED" -> "BLOCKED"
                        // A deterministic prerequisite stop can block without a provider/tool failure.
                        currentFailure == null && !unresolved && delivered["task_outcome"] == JsonPrimitive("BLOCKED") -> "BLOCKED"
                        else -> "PARTIAL"
                    },
                    failureDetails = if (approvalIsPrimary) {
                        GitHubPendingApproval.failureDetails(publicationApprovals)
                    } else if (currentFailure != null) {
                        // The current failure owns its invocation and dispatch facts.
                        // Preserve the delivered verdict's diagnostic projection even
                        // when the primary event has no structured failure details.
                        GitHubTaskLifecycle.publicationFailureDetails(delivered, currentFailure)
                    } else {
                        GitHubTaskLifecycle.acceptanceFailureDetails(delivered, progressCorrections, retainedReport = publication.extractionFailure == null)
                    }
                )
            )
        } else {
            emit(ProviderEvent.Completed)
        }
    }

    /** Resolve acquisition/correction before beginning durable answer delivery. */
    private suspend fun FlowCollector<ProviderEvent>.resumeBeforePublication(
        publication: Publication,
        report: JsonObject,
        retained: Map<String, JsonObject>,
        internalFault: Boolean,
        draft: String?,
        entry: GitHubAcceptancePublicationEvidence.Entry,
        originalFailure: ProviderEvent.Failed?,
        continuationTools: List<AgentToolDefinition>,
        continuationExchanges: List<AgentToolExchange>,
        resumeAcceptance: Boolean
    ): Boolean {
        val partial = publication.partial
        val currentProgress = if (internalFault) emptySet() else GitHubExecutionContinuation.progressKeys(retained)
        val staleReceiptIds = if (internalFault) emptyList() else GitHubExecutionContinuation.staleReceiptIds(report)
        if (partial &&
            draft != null &&
            originalFailure == null &&
            publication.extractionFailure == null &&
            refreshStaleClaim(draft, report, retained, staleReceiptIds, continuationTools)
        ) {
            return true
        }
        // The verifier can discover a missing proof after the model has already finished its first draft.
        if (partial &&
            entry == GitHubAcceptancePublicationEvidence.Entry.COMPLETED_DRAFT &&
            draft != null &&
            originalFailure == null &&
            publication.extractionFailure == null &&
            !delegate.handlesToolsInternally &&
            !executionCorrectionAttempted &&
            progressCorrections == 0 &&
            retained.isEmpty() &&
            GitHubExecutionContinuation.canResume(report, retained, remainingToolCalls(), evidence.remainingTaskMillis(), initialRead = true)
        ) {
            firstRepositoryObservation(continuationTools, continuationExchanges)?.let { next ->
                validatePublication()
                evidence.retainVerdict(JsonObject(report + ("response_delivered" to JsonPrimitive(false))))
                if (lookup != null || issueIntake) initialLookupIssued = true
                executionCorrectionAttempted = true
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                emit(next)
                emit(ProviderEvent.Completed)
                return true
            }
        }
        val newEvidenceProgress = correctionProgress.advances(currentProgress)
        // A new explicit continuation starts with the saved receipts already in correctionProgress.
        // Permit one attempt to collect the missing proof within the original acquisition budget.
        val ledgerRequestsWork = (report["execution_ledger"] as? JsonObject)?.get("recovery") == JsonPrimitive("RESUME_UNFINISHED_WORK")
        val verificationRead = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.verificationOnly(report)
        val requestedCorrection = (resumeAcceptance || ledgerRequestsWork && !executionCorrectionAttempted) &&
            progressCorrections == 0 &&
            ((report["stage_budget"] as? JsonObject)?.get("acquisition_allowed") == JsonPrimitive(true) || verificationRead)
        val currentSessionReview = GitHubRequestCompletion.requiresLiveSessionReviewRefresh(task)
        val repositoryReview = GitHubRequestCompletion.requiresRepositoryEvidence(task) || currentSessionReview
        if (partial &&
            originalFailure == null &&
            publication.extractionFailure == null &&
            !delegate.handlesToolsInternally &&
            !toolsExplicitlyDisabled &&
            !GitHubTaskContinuity.offlineEvidence(task) &&
            (repositoryReview || GitHubExecutionContinuation.selectedSourceGap(report))
        ) {
            val trusted = continuationTools.filter { evidence.trustsTool(it.name) }
            val comparisonRead = if (repositoryReview) {
                GitHubExecutionContinuation.nextComparisonGapRead(report, retained, trusted, remainingToolCalls(), evidence.remainingTaskMillis())
            } else {
                null
            }
            val next = comparisonRead ?: evidence.acceptedHeadSha()?.let { currentHead ->
                GitHubExecutionContinuation.nextFocusedSourceRead(
                    report,
                    retained,
                    trusted,
                    currentHead,
                    remainingToolCalls(),
                    evidence.remainingTaskMillis()
                )
            }
            if (next != null) {
                validatePublication()
                evidence.retainVerdict(JsonObject(report + ("response_delivered" to JsonPrimitive(false))))
                correctionProgress.remember(currentProgress)
                progressCorrections++
                refreshVerificationCriteria(report)
                reservedVerificationReads = verificationRead
                readOnlyEvidenceRecovery = true
                lifecycle(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CONTINUATION_SELECTED)
                val message = when {
                    comparisonRead != null -> "Recovering the exact unread comparison page from retained native evidence"
                    next.name.githubOperationFamily() == "github_search" -> "Looking for source files at the selected revision"
                    else -> "Reading the next focused source range from retained native evidence"
                }
                progress(message)
                emit(next)
                emit(ProviderEvent.Completed)
                return true
            }
        }
        if (partial &&
            (
                report["observation_state"] != JsonPrimitive("WAITING_FOR_CI") ||
                    dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.activeDecision(report)?.get("reason") == JsonPrimitive("INDEPENDENT_DURING_CI")
                ) &&
            originalFailure == null &&
            publication.extractionFailure == null &&
            openExecutionContinuation != null &&
            continuationTools.isNotEmpty() &&
            GitHubExecutionContinuation.hasAcquisitionBudget(remainingToolCalls(), evidence.remainingTaskMillis(), report) &&
            (newEvidenceProgress || requestedCorrection) &&
            (staleReceiptIds.isEmpty() || !currentSessionReview && ledgerRequestsWork) &&
            (GitHubRequestCompletion.requiresRepositoryEvidence(task) || currentSessionReview || ciDiagnosis) &&
            GitHubExecutionContinuation.canResume(
                report,
                retained,
                remainingToolCalls(),
                evidence.remainingTaskMillis(),
                allowVerificationResume = newEvidenceProgress
            )
        ) {
            // Keep the exact acceptance gaps durable before another selected-profile round.
            // The existing runner still owns tool admission, original budgets and mutation deduplication.
            evidence.retainVerdict(JsonObject(report + mapOf("response_delivered" to kotlinx.serialization.json.JsonPrimitive(false))))
            correctionProgress.remember(currentProgress)
            progressCorrections++
            validatePublication()
            refreshVerificationCriteria(report)
            reservedVerificationReads = verificationRead
            readOnlyEvidenceRecovery = verificationRead || ciDiagnosis || GitHubRequestCompletion.requiresRepositoryEvidence(task) && GitHubRequestCompletion.informational(task)
            val continuation = try {
                val budget = continuationBudget?.invoke()?.withPendingExchanges(continuationExchanges)
                val prompt = GitHubExecutionContinuation.prompt(
                    task,
                    currentRequest,
                    retained,
                    report,
                    readOnlyRefresh = currentSessionReview || readOnlyEvidenceRecovery,
                    budget = budget,
                    additionalInstruction = if (verificationRead) " Only read the missing proof for the selected accepted criterion. These are reserved verification calls; do not edit, select a branch, create resources or repeat completed operations." else ""
                )
                budget?.requireFits(prompt)
                openExecutionContinuation.invoke(prompt)
            } catch (capacity: dev.chungjungsoo.gptmobile.data.context.RequestCapacityException) {
                emitAll(retainedFailureResponse(GitHubVerificationPreparation.capacity(capacity)))
                return true
            }
            progress("Continuing the first unfinished acceptance criterion from saved receipts")
            val correction = collectDraft(continuation, continuationTools, continuationExchanges)
            if (correction.failed || !correction.completed) {
                emit(correction.failure ?: ProviderEvent.Failed("Task continuation was interrupted. Its saved checkpoint is retained.", errorCode = "GITHUB_TASK_INCOMPLETE", taskOutcome = "PARTIAL"))
                return true
            }
            if (correction.calls) {
                emit(ProviderEvent.Completed)
                return true
            }
            // A second prose-only answer is not progress, evidence or a reason to spend another round.
        }
        return false
    }

    private data class ExplanationPublication(
        val heading: String = "",
        val body: String = "",
        val lineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT),
        val diagnostic: JsonObject? = null
    ) {
        val suffix: String get() = heading + body
    }

    /** Complete the authoritative report first. A presentation failure never erases its facts. */
    private suspend fun FlowCollector<ProviderEvent>.finalExplanation(publication: Publication, report: JsonObject): ExplanationPublication {
        val required = GitHubTestChecklist.integration(task) && GitHubIntegrationExecutionMode.from(task) == GitHubIntegrationExecutionMode.AI_ASSISTED
        if ((!required && finalAnswerPolicy != FinalGitHubAnswerPolicy.MODEL_SUMMARY) || publication.receiptIds.isEmpty()) return ExplanationPublication()
        var input: GitHubFinalExplanation.Input? = null
        val workerBudget = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
        suspend fun availableBudget() = GitHubExplanationBudget.resolve(required, finalExplanationOutputAllowance(), evidence.remainingTaskMillis(), workerBudget?.remainingMillis())
        var analysisBudget = availableBudget()
        fun unavailable(status: String, invocationId: String? = null, failureCode: String? = null) = ExplanationPublication(
            heading = "\n\n",
            body = GitHubFinalExplanation.unavailable(status) + when (failureCode) {
                "GITHUB_PROFILE_LOCKED" -> " The chat and saved profile must use the same model. Review the model selection before retrying."
                "GITHUB_ANALYSIS_TIMEOUT" -> " The selected model exceeded the analysis time limit. Retry writing to keep the saved checks."
                "GITHUB_ANALYSIS_UNAVAILABLE" -> " Check the selected model connection and retry writing."
                null -> ""
                else -> " Selected-profile stage: $failureCode."
            },
            diagnostic = JsonObject(
                GitHubFinalExplanation.diagnostic(input, status, invocationId = invocationId) + buildJsonObject {
                    failureCode?.let { put("failure_code", it) }
                    put("stage_budget", analysisBudget.json())
                }
            )
        )
        val opener = openFinalExplanation ?: return unavailable("UNAVAILABLE")
        try {
            if (!analysisBudget.admitted) return unavailable("INSUFFICIENT_BUDGET")
            val work = if (required) GitHubIntegrationParticipation.workForAnalysis(report) else report
            input = withContext(computationDispatcher) { GitHubFinalExplanation.prepare(work, publication.text, finalExplanationInputLimit()) }
        } catch (_: dev.chungjungsoo.gptmobile.data.context.RequestCapacityException) {
            return unavailable("INSUFFICIENT_BUDGET")
        }
        val prepared = input ?: return unavailable("INSUFFICIENT_BUDGET")
        validatePublication()
        val retryRequest = GitHubTaskContinuity.request(currentRequest).trim().lowercase(java.util.Locale.ROOT).trimEnd('.', '!', '?')
        val retryKey = resumeRequestKey.takeIf { retryRequest in setOf("retry writing", "resume writing", "retry failed stage", "retry") }
        val (acquired, reservation) = evidence.reserveFinalExplanation(prepared.digest, publication.epoch, publication.receiptIds, retryKey)
        if (!acquired) {
            val status = (reservation["status"] as? JsonPrimitive)?.contentOrNull
            if (status == "COMPLETE") {
                val raw = (reservation["raw"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (reservation["raw_sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(raw))) return unavailable("INVALID_RESPONSE")
                val saved = GitHubFinalExplanation.validate(raw, prepared) ?: return unavailable("INVALID_RESPONSE")
                return ExplanationPublication(
                    "\n\n### AI explanation\n\nInterpretation of the verified report:\n\n",
                    saved.text,
                    dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT),
                    JsonObject(GitHubFinalExplanation.diagnostic(prepared, "REUSED", saved, (reservation["invocation_id"] as? JsonPrimitive)?.contentOrNull, reservation["provider_execution"] as? JsonObject) + ("stage_budget" to (reservation["stage_budget"] ?: analysisBudget.json())))
                )
            }
            return unavailable(
                if (status == "STARTED") "INTERRUPTED" else status ?: "INVALID_RESPONSE",
                failureCode = (reservation["failure_code"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[A-Z0-9_]{1,100}")) }
            )
        }
        analysisBudget = availableBudget()
        if (!analysisBudget.admitted) {
            evidence.finishFinalExplanation(
                reservation,
                buildJsonObject {
                    put("status", "INSUFFICIENT_BUDGET")
                    put("stage_budget", analysisBudget.json())
                },
                publication.epoch,
                publication.receiptIds
            )
            return unavailable("INSUFFICIENT_BUDGET")
        }
        progress(if (prepared.complete) "Requesting an analysis of the GitHub checks from the selected AI" else "Requesting an analysis of the partial GitHub results from the selected AI")
        var analysisFailure = "GITHUB_ANALYSIS_TIMEOUT"
        val generation = try {
            withTimeoutOrNull(analysisBudget.timeoutMillis) {
                GitHubExplanationGeneration.collect(opener(prepared.prompt), GitHubFinalExplanation.MAXIMUM_OUTPUT_BYTES)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failureCauses(error).firstOrNull {
                it is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException ||
                    it is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
                    it is dev.chungjungsoo.gptmobile.data.agent.SavedEvidenceAccessDenied
            }?.let { throw it }
            analysisFailure = when {
                error is dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected || error.message?.startsWith("GITHUB_PROFILE_LOCKED:") == true -> "GITHUB_PROFILE_LOCKED"
                error is dev.chungjungsoo.gptmobile.data.context.RequestCapacityException -> "GITHUB_FINAL_EXPLANATION_CAPACITY"
                else -> "GITHUB_ANALYSIS_UNAVAILABLE"
            }
            null
        }
        // Downstream publication/collector exceptions must propagate unchanged.
        generation?.observations?.forEach { emit(it) }
        validatePublication()
        val result = if (generation?.completed == true) withContext(computationDispatcher) { GitHubFinalExplanation.validate(generation.raw, prepared) } else null
        val lineage = generation?.lineage ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)
        val execution = lineage.invocationId?.let { finalExplanationExecution(it) }
        val selectedFailure = if (generation == null) analysisFailure else generation.failureCode
        val state = buildJsonObject {
            put("status", if (result != null) "COMPLETE" else "INVALID_RESPONSE")
            put("stage_budget", analysisBudget.json())
            execution?.let { put("provider_execution", it) }
            selectedFailure?.let { put("failure_code", it) }
            if (result != null) {
                put("raw", generation!!.raw)
                put("raw_sha256", GitHubEvidenceBook.digest(generation.raw))
            }
            lineage.invocationId?.let { put("invocation_id", it) }
            lineage.reportedModelId?.let { put("reported_model_id", it) }
        }
        if (!evidence.finishFinalExplanation(reservation, state, publication.epoch, publication.receiptIds)) return unavailable("EVIDENCE_CHANGED")
        if (result == null) return unavailable(if (generation == null) "UNAVAILABLE" else "INVALID_RESPONSE", lineage.invocationId, selectedFailure)
        return ExplanationPublication(
            "\n\n### AI explanation\n\nInterpretation of the verified report:\n\n",
            result.text,
            lineage,
            JsonObject(GitHubFinalExplanation.diagnostic(prepared, "COMPLETE", result, lineage.invocationId, execution) + ("stage_budget" to analysisBudget.json()))
        )
    }

    private data class Publication(
        val text: String,
        val partial: Boolean,
        val report: JsonObject,
        val epoch: Long,
        val receiptIds: Set<String>,
        val extractionFailure: ProviderEvent.Failed? = null
    )

    private data class ClaimExtraction(
        val rendered: Pair<String, JsonObject>,
        val failure: ProviderEvent.Failed? = null,
        val repairRecommendationVerified: Boolean = false
    )

    private fun pendingPackagingRepair(report: JsonObject?): Boolean =
        report != null &&
            report["observation_state"] == JsonPrimitive("OBSERVED_PACKAGING_FAILURE") &&
            report["completion_verified"] != JsonPrimitive(true)

    private fun verifiedPackagingRepair(observation: Pair<String, JsonObject>?, extraction: ClaimExtraction?): Pair<String, JsonObject>? {
        if (!pendingPackagingRepair(observation?.second) || extraction == null || extraction.failure != null) return null
        val observed = requireNotNull(observation).second
        val gate = observed["apk_size_failure"] as? JsonObject ?: return null
        val (text, report) = extraction.rendered
        val repairId = JsonPrimitive(GitHubRequestCompletion.id(GitHubWorkflowPreset.selected("diagnose_ci").acceptance.last()))
        val repairPassed = (report["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .any { it["id"] == repairId && it["status"] == JsonPrimitive("PASSED") }
        if (!repairPassed || !extraction.repairRecommendationVerified) return null
        // A verified recommendation completes only answer coverage. Preserve the
        // actual failed package and never turn advice into a new build result.
        val observedFields = setOf(
            "observation_state",
            "completion_scope",
            "head_sha",
            "apk_size_failure",
            "evidence_receipt_ids",
            "full_history_verified",
            "build_health_verified",
            "new_test_execution_verified"
        )
        return (GitHubCiSizeGate.describe(gate) + "\n\n" + text) to JsonObject(report + observed.filterKeys { it in observedFields })
    }

    private suspend fun readOnlyIssuePublication(draft: String, receipts: Map<String, JsonObject>, epoch: Long): Pair<String, JsonObject>? {
        val work = issueWork ?: return null
        if (work.closureOnly || work.groups.isEmpty() || work.previous.any { it["issue_verification_attempted"] == JsonPrimitive(true) }) return null
        // A write, even an uncertain or rejected one, stays on the full ledger path.
        if (receipts.isEmpty() ||
            receipts.values.any { receipt ->
                val name = (receipt["tool"] as? JsonPrimitive)?.contentOrNull ?: return@any true
                val args = receipt["arguments"] as? JsonObject ?: return@any true
                receipt["remote_mutation"] != JsonPrimitive(false) ||
                    name != GitHubAuthorizedCatalog.TOOL &&
                    !GitHubAuthorizationBoundary.isReplayableRead(name, args)
            }
        ) {
            return null
        }
        val queue = GitHubIssueQueue(work.cohort, work.previous, receipts.values)
        val (_, report) = partial(receipts, epoch, "GITHUB_EVIDENCE_REQUIRED")
        if (report["completion_verified"] == JsonPrimitive(true) || report["user_input_required"] == JsonPrimitive(true)) return null
        return queue.stopped(draft) to JsonObject(
            report + buildJsonObject {
                put("verification_strategy", "READ_ONLY_ISSUE_CHECKPOINT")
                put("issue_progress", queue.progress(evidence.acceptedPromptContract()?.get("task_source_binding") as? JsonObject))
            }
        )
    }

    private suspend fun partial(receipts: Map<String, JsonObject>, epoch: Long, failureCode: String? = null, fixturePreflight: JsonObject? = null, inspectExtractorFailure: Boolean = false, completedBatches: List<JsonObject> = emptyList()): Pair<String, JsonObject> = withContext(computationDispatcher) {
        val budget = evidence.stageBudget(receipts, remainingToolCalls(), GitHubSelfTestFixtures.minimumCalls(authorizedTools))
        val remaining = (budget["remaining_calls"] as? JsonPrimitive)?.intOrNull
        val preflight = fixturePreflight ?: if (GitHubTestChecklist.integration(task)) evidence.fixtureApprovalPreflight() else null
        val savedBatches = if (completedBatches.isNotEmpty()) {
            completedBatches
        } else {
            val saved = evidence.retainedClaimExtraction(requireCurrentTask = true)
            val allowed = GitHubRequestCompletion.requirements(task, issueWork, evidence.semanticSteps()).map(GitHubRequestCompletion::id).toSet()
            (saved?.get("batches") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { batch ->
                runCatching { GitHubClaimBatches.validate(batch, GitHubClaimBatches.Request("{}", allowed)) }.getOrNull()
                    ?.takeIf { GitHubEvidencePolicy.canReuseExtractionBatch(it, receipts, now(), epoch, task) }
            }
        }
        GitHubEvidencePolicy.partial(receipts, now(), epoch, task, failureCode, authorizedTools, remaining, budget, evidence.acceptedPromptContract(), preflight, inspectExtractorFailure, issueWork = evidence.issueRemediation(task), completedBatches = savedBatches)
    }

    private suspend fun claimExtractionContext(receipts: Map<String, JsonObject>, epoch: Long): String = withContext(computationDispatcher) {
        val identity = receipts.entries.sortedBy { it.key }.joinToString("\n") { (id, receipt) ->
            "$id:${receipt["source_result_sha256"]}:${receipt["verification_eligible"]}:${receipt["epoch"]}:${receipt["observed_at_ms"]}"
        }
        GitHubEvidenceBook.digest("$task\n$epoch\n$identity")
    }

    private suspend fun extract(
        draft: String,
        requests: List<GitHubClaimBatches.Request>,
        receipts: Map<String, JsonObject>,
        epoch: Long,
        verifyPackagingDraft: Boolean,
        resumeAcceptance: Boolean
    ): ClaimExtraction {
        val context = claimExtractionContext(receipts, epoch)
        val schemaHash = GitHubEvidenceBook.digest(GitHubClaimBatches.responseSchemaJson())
        val plan = withContext(computationDispatcher) {
            GitHubEvidenceBook.digest("github.claim-extraction.v2|$schemaHash|$epoch|" + requests.joinToString("\n") { GitHubEvidenceBook.digest(it.payload) })
        }
        var checkpointFailure: GitHubCheckpointStorageFailure? = null
        val saved = try {
            evidence.retainedClaimExtraction()
        } catch (failure: GitHubCheckpointStorageFailure) {
            checkpointFailure = failure
            null
        }
        val savedBatches = saved?.get("batches") as? JsonArray ?: JsonArray(emptyList())
        val batchIntents = requests.map(GitHubClaimBatches::intentDigest)
        val savedRequirementIds = (saved?.get("batch_requirement_ids") as? JsonArray).orEmpty().map { value ->
            (value as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }.toSet()
        }
        val samePlan = saved != null && saved["context"] == JsonPrimitive(context) && saved["plan"] == JsonPrimitive(plan)
        val savedIndexes = if (samePlan) emptyMap() else GitHubClaimWindows.uniqueRequirementIndexes(savedRequirementIds)
        val reviewSuperseded = if (savedBatches.isNotEmpty() && GitHubRequestCompletion.interactionReview(task)) {
            receipts.keys - GitHubVerificationCatalog.currentReviewReceipts(receipts, now()).keys
        } else {
            emptySet()
        }
        // A targeted refresh can finish outside a PR review. Do not keep reusing
        // the batch that cites the expired observation after that live read.
        val superseded = if (savedBatches.isNotEmpty() && saved?.get("context") != JsonPrimitive(context)) {
            reviewSuperseded + GitHubReportFreshness.refreshedCitations(receipts, epoch, now())
        } else {
            reviewSuperseded
        }
        val completed = MutableList<JsonObject?>(requests.size) { null }
        val recoveryCandidates = mutableMapOf<Int, JsonObject>()
        var reopenedGapBatches = 0
        requests.forEachIndexed { index, request ->
            val recoveryIndex = if (samePlan) index else savedIndexes[request.requirementIds]
            recoveryIndex?.let { priorIndex ->
                GitHubClaimWindows.recoveryCandidate(saved, priorIndex, request.requirementIds, batchIntents[index])?.let {
                    recoveryCandidates[index] = it
                }
            }
            val prior = GitHubClaimWindows.reusableBatch(
                index,
                request.requirementIds,
                batchIntents[index],
                samePlan,
                savedRequirementIds,
                savedIndexes,
                savedBatches
            ) ?: return@forEachIndexed
            val validated = runCatching { GitHubClaimBatches.validate(prior, request) }.getOrNull() ?: return@forEachIndexed
            recoveryCandidates[index] = validated
            // A refresh already succeeded. Re-extract only the affected batch
            // instead of publishing the old claim or scheduling another read.
            if (GitHubVerificationCatalog.citesSuperseded(validated, superseded)) return@forEachIndexed
            // New evidence may answer a previously unsupported criterion. Keep
            // complete neighboring batches, but re-extract the incomplete batch.
            // The unchanged interrupted plan retains its original bounded gaps.
            if (saved?.get("context") != JsonPrimitive(context) &&
                GitHubClaimBatches.hasCriterionGaps(validated, request.requirementIds)
            ) {
                reopenedGapBatches++
                return@forEachIndexed
            }
            // An unchanged plan establishes identity, but elapsed time can still
            // expire mutable observations while the process was stopped.
            // On an explicit unfinished-work resume an identical gap is still missing
            // evidence. Let the execution planner pursue it before paying to restate it.
            val retainedGap = GitHubClaimWindows.retainUnmeasuredBatch(
                saved,
                samePlan,
                resumeAcceptance,
                draft,
                batchIntents[index],
                prior,
                validated
            )
            val stillValid = retainedGap ||
                withContext(computationDispatcher) {
                    GitHubEvidencePolicy.canReuseExtractionForRefresh(validated, receipts, now(), epoch, task)
                }
            // Publication rechecks every claim and schedules authorized stale reads.
            // Reusing extraction never marks an expired observation as verified.
            if (stillValid) completed[index] = validated
        }
        val reusedBatches = completed.count { it != null }
        var completedBatches = reusedBatches
        var savingBatch: Int? = null
        fun completedCount() = completedBatches
        fun nextBatch() = savingBatch ?: completed.indexOfFirst { it == null }
        val requirementIds = requests.map { it.requirementIds }
        var singleClaimBatch = (saved?.get("single_claim_batch") as? JsonPrimitive)?.intOrNull?.takeIf {
            samePlan && saved["pending"] == JsonPrimitive(true) && it in 1..requests.size && completed[it - 1] == null
        }
        val batchRepairs = requests.mapIndexed { index, request ->
            if (completed[index] != null) null else GitHubClaimRepair.retained(request, saved?.get("batch_repairs"), index, requests.size, samePlan)
        }.toMutableList()
        fun boundBatches() = completed.mapIndexed { index, batch ->
            batch?.let { JsonObject(it + ("extraction_intent" to JsonPrimitive(batchIntents[index]))) }
        }
        suspend fun saveBatches(pending: Boolean) {
            val recoveryRows = if (pending) {
                withContext(computationDispatcher) {
                    val observations = recoveryCandidates.filterKeys { completed[it] == null }.mapNotNull { (index, batch) ->
                        GitHubEvidencePolicy.recoveryObservations(batch, receipts, superseded, now(), epoch)?.let { index to it }
                    }.toMap()
                    GitHubClaimWindows.recoveryRows(observations, requirementIds, batchIntents)
                }
            } else {
                JsonArray(emptyList())
            }
            evidence.retainClaimBatches(context, plan, draft, boundBatches(), requirementIds, pending, singleClaimBatch, batchRepairs, recoveryRows)
        }

        // The window may expire between validating a response and committing its
        // manifest. Recheck that exact local checkpoint once, outside the expired
        // window but within the caller's job. Never restart the provider or tools.
        suspend fun retainInterruptedBatch(index: Int) = withTimeoutOrNull(CLAIM_CHECKPOINT_RECOVERY_MILLIS) {
            validatePublication()
            val (current, currentEpoch) = evidence.snapshot()
            if (currentEpoch != epoch || current.keys != receipts.keys) return@withTimeoutOrNull false
            val checkpoint = evidence.retainedClaimExtraction(context) ?: return@withTimeoutOrNull false
            val stored = checkpoint["batches"] as? JsonArray ?: return@withTimeoutOrNull false
            val bound = boundBatches()
            if (checkpoint["plan"] != JsonPrimitive(plan) ||
                checkpoint["draft"] != JsonPrimitive(draft) ||
                checkpoint["pending"] != JsonPrimitive(true) ||
                stored.size != bound.size ||
                stored.indices.any { it != index && stored[it] != (bound[it] ?: JsonNull) }
            ) {
                return@withTimeoutOrNull false
            }
            if (stored[index] == bound[index]) return@withTimeoutOrNull true
            if (stored[index] != JsonNull) return@withTimeoutOrNull false
            validatePublication()
            saveBatches(pending = true)
            true
        } == true
        val attempt = GitHubClaimExtraction.Attempt()
        suspend fun failed(
            code: String,
            providerFailure: ProviderEvent.Failed? = null,
            observations: JsonObject? = null,
            rejectedLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null
        ): ClaimExtraction {
            val inspectTimeout = code == "GITHUB_EXTRACTION_TIMEOUT" && providerFailure?.transportComplete == false
            // An unsuccessful replacement must not hide still-current facts from
            // a reopened batch. These are observations only, never completed slots.
            val recovery = withContext(computationDispatcher) {
                recoveryCandidates.filterKeys { completed[it] == null }.mapValues { (_, batch) ->
                    GitHubEvidencePolicy.recoveryObservations(batch, receipts, superseded, now(), epoch)
                }
            }
            val partialBatches = completed.mapIndexedNotNull { index, batch -> batch ?: recovery[index] }
            val recoveredObservations = recovery.values.filterNotNull().sumOf { (it["claims"] as JsonArray).size }
            val (text, report) = partial(receipts, epoch, code, inspectExtractorFailure = inspectTimeout, completedBatches = partialBatches)
            val retained = JsonObject(
                report + buildJsonObject {
                    put("extraction_batches_completed", completedCount())
                    put("extraction_batches_reused", reusedBatches)
                    put("extraction_batches_reopened_for_gaps", reopenedGapBatches)
                    put("extraction_recovered_observations", recoveredObservations)
                    put("extraction_batches_newly_completed", completedCount() - reusedBatches)
                    put("extraction_batches_total", requests.size)
                    put("extraction_next_batch", nextBatch().takeIf { it >= 0 }?.plus(1) ?: requests.size + 1)
                    put("extraction_windows_total", (requests.size + GitHubClaimBatches.MAX_BATCHES - 1) / GitHubClaimBatches.MAX_BATCHES)
                    put("resume_required", true)
                    put(
                        "verification_failure",
                        buildJsonObject {
                            providerFailure?.failureDetails?.forEach { (key, value) -> put(key, value) }
                            observations?.forEach { (key, value) -> put(key, value) }
                            put("claim_extraction_schema_hash", schemaHash)
                            put("code", code)
                            put("failed_stage", "claim_extraction")
                            put(
                                "recovery_action",
                                if (rejectedLimit != null) {
                                    "RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT"
                                } else {
                                    when (code) {
                                        "GITHUB_EXTRACTION_OUTPUT_LIMIT" -> GitHubClaimExtraction.outputLimitRecovery(observations)
                                        "GITHUB_EXTRACTION_INVALID_RESPONSE" -> "RESUME_THIS_BATCH_WITH_STRICT_SCHEMA"
                                        "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" -> "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT"
                                        "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" -> "INSPECT_SAVED_EXTRACTION_STATE"
                                        "GITHUB_EXTRACTION_INPUT_LIMIT" -> "UPDATE_EXTRACTION_INPUT_CAPACITY"
                                        "GITHUB_EXTRACTION_TIMEOUT" -> if (inspectTimeout) "INSPECT_THE_RECORDED_PROVIDER_FAILURE" else "RESUME_UNFINISHED_EXTRACTION_BATCHES"
                                        "GITHUB_CHECKPOINT_CAPACITY", "GITHUB_CHECKPOINT_IO", "GITHUB_CHECKPOINT_CORRUPT" -> "INSPECT_CHECKPOINT_STORAGE"
                                        else -> "INSPECT_THE_RECORDED_PROVIDER_FAILURE"
                                    }
                                }
                            )
                            rejectedLimit?.let { limit ->
                                put("retry_at_ms", limit.retryAt)
                                // Recovery and presentation share the canonical provider deadline field.
                                put("retry_not_before_ms", limit.retryAt)
                                put("provider_wait_no_wait_reason", "CLAIM_EXTRACTION_CHECKPOINT_REQUIRED")
                                put("provider_wait_decision_state", "NOT_SCHEDULED")
                                put("provider_wait_scheduler_state", "NOT_SCHEDULED")
                                put("provider_wait_persisted", false)
                            }
                            providerFailure?.invocationId?.let { put("invocation_id", it) }
                            providerFailure?.errorCode?.let { put("provider_error_code", it) }
                            providerFailure?.let { put("transport_complete", it.transportComplete) }
                            nextBatch().takeIf { it >= 0 }?.let { put("batch", it + 1) }
                            providerFailure?.message?.let { put("message", it) }
                        }
                    )
                }
            )
            val details = JsonObject(
                (retained.getValue("verification_failure") as JsonObject) + buildJsonObject {
                    // Claim recovery resumes this checkpoint. The underlying
                    // provider phase remains evidence, not a new primary stage.
                    providerFailure?.failureDetails?.get("failed_stage")?.let { put("provider_failed_stage", it) }
                    put("failed_stage", "claim_extraction")
                    put("review_stage", "claim_extraction")
                    put("reason_code", code)
                    put("logical_continuation_allowed", false)
                    put("automatic_retry_allowed", false)
                    if (code in setOf("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT")) {
                        put("retryable_without_new_input", false)
                    }
                    put("resume_required", true)
                    put("extraction_batches_completed", completedCount())
                    put("extraction_batches_reused", reusedBatches)
                    put("extraction_batches_reopened_for_gaps", reopenedGapBatches)
                    put("extraction_batches_newly_completed", completedCount() - reusedBatches)
                    put("extraction_batches_total", requests.size)
                }
            )
            val stageMessage = if (rejectedLimit != null) {
                "The provider rate limited claim verification. The repository observations and ${completedCount()} of ${requests.size} verified batches are saved. Resume only the unfinished extraction batches after the recorded retry time."
            } else {
                when (code) {
                    "GITHUB_EXTRACTION_OUTPUT_LIMIT" -> if (GitHubClaimExtraction.outputLimitRecovery(observations) == "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST") {
                        "Claim verification reached its output limit even with one claim. Inspect the selected profile's reasoning setting and output allowance or revise the remaining request. An explicit resume with a larger admitted output allowance may recover once; unchanged or unknown capacity cannot renew the allowance. The repository observations and completed claim batches are saved."
                    } else {
                        "Claim verification reached its output limit. The repository observations and completed claim batches are saved."
                    }
                    "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" -> "The app could not finish its answer check. The list of checked statements was unreadable twice. The saved GitHub results are kept, and a new question starts a new check."
                    "GITHUB_EXTRACTION_INVALID_RESPONSE" -> "Claim verification received invalid structured output. The repository observations and completed claim batches are saved."
                    "CONNECTION_ABORTED", "TRANSPORT_EOF", "INCOMPLETE_PROVIDER_STREAM" -> "The provider stream ended during claim verification. Saved ${completedCount()} of ${requests.size} verified batches and the original repository observations. Inspect the interrupted request before resuming the unfinished batch."
                    else -> null
                }
            }
            val failure = providerFailure?.copy(message = stageMessage ?: providerFailure.message, errorCode = code, failureDetails = details) ?: ProviderEvent.Failed(
                stageMessage ?: "Claim extraction did not finish. Saved evidence and unfinished batches remain available.",
                errorCode = code,
                transportComplete = code in setOf("GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_TIMEOUT"),
                taskOutcome = "PARTIAL",
                failureDetails = details
            )
            return ClaimExtraction(text to retained, failure)
        }
        checkpointFailure?.let { return failed("GITHUB_CHECKPOINT_${it.reason.name}") }
        val workerBudget = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget]
        return try {
            for (window in requests.indices.chunked(GitHubClaimBatches.MAX_BATCHES)) {
                val pending = window.filter { completed[it] == null }
                if (pending.isEmpty()) continue
                if (requests.size > GitHubClaimBatches.MAX_BATCHES) progress("Verifying evidence window ${window.first() / GitHubClaimBatches.MAX_BATCHES + 1} of ${(requests.size + GitHubClaimBatches.MAX_BATCHES - 1) / GitHubClaimBatches.MAX_BATCHES}")
                // A later batch cannot inherit a nearly expired timer from an earlier,
                // durably completed batch. Retries share the same batch allowance and
                // neither the accepted task deadline nor the worker deadline can move.
                for (index in pending) {
                    evidence.taskAdmissionFailure()?.let { throw GitHubClaimExtraction.Failure(it.errorCode ?: "GITHUB_TASK_INCOMPLETE", it) }
                    val allowance = minOf(90_000L, evidence.remainingTaskMillis() ?: Long.MAX_VALUE, workerBudget?.remainingMillis() ?: Long.MAX_VALUE)
                    val finished = withTimeoutOrNull(allowance) {
                        if (index == pending.first()) saveBatches(pending = true)
                        validatePublication()
                        evidence.taskAdmissionFailure()?.let { throw GitHubClaimExtraction.Failure(it.errorCode ?: "GITHUB_TASK_INCOMPLETE", it) }
                        val request = requests[index]
                        val result = GitHubClaimExtraction.collectBatch(
                            request,
                            openVerifier,
                            computationDispatcher,
                            attempt,
                            inputLimit,
                            validate = {
                                validatePublication()
                                evidence.taskAdmissionFailure()?.let { throw GitHubClaimExtraction.Failure(it.errorCode ?: "GITHUB_TASK_INCOMPLETE", it) }
                            },
                            saveRepair = { repair ->
                                batchRepairs[index] = repair
                                singleClaimBatch = if (repair["output_reduced"] == JsonPrimitive(true)) index + 1 else null
                                saveBatches(pending = true)
                            },
                            retainedRepair = batchRepairs[index],
                            initialMaxClaims = if (singleClaimBatch == index + 1) 1 else request.maxClaims,
                            now = now,
                            admittedOutputTokens = claimOutputAllowance,
                            allowCapacityRecovery = GitHubTaskContinuity.control(currentRequest)
                        )
                        validatePublication()
                        completed[index] = result
                        savingBatch = index
                        batchRepairs[index] = null
                        singleClaimBatch = null
                        saveBatches(pending = true)
                        completedBatches++
                        savingBatch = null
                        true
                    }
                    if (finished != true) {
                        savingBatch?.let { index ->
                            if (!retainInterruptedBatch(index)) {
                                return failed(
                                    "GITHUB_CHECKPOINT_IO",
                                    observations = buildJsonObject {
                                        put("interrupted_during", "GITHUB_EXTRACTION_TIMEOUT")
                                        put("checkpoint_confirmed", false)
                                    }
                                )
                            }
                            completedBatches++
                            savingBatch = null
                        }
                        return failed(attempt.terminalFailure?.errorCode ?: "GITHUB_EXTRACTION_TIMEOUT", attempt.failureAtDeadline())
                    }
                }
            }
            withTimeoutOrNull(90_000) {
                val batches = completed.map { requireNotNull(it) }
                val result = withContext(computationDispatcher) {
                    val combined = GitHubClaimBatches.combine(batches)
                    val at = now()
                    val acceptedContract = evidence.acceptedPromptContract()
                    val rendered = GitHubEvidencePolicy.render(combined, receipts, at, epoch, task, acceptedContract = acceptedContract, issueWork = issueWork)
                    val repairId = GitHubRequestCompletion.id(GitHubWorkflowPreset.selected("diagnose_ci").acceptance.last())
                    val mapped = ((combined["requirement_claims"] as? JsonObject)?.get(repairId) as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.intOrNull }.toSet()
                    val recommendations = (combined["claims"] as? JsonArray).orEmpty().filterIndexed { index, claim ->
                        index in mapped && claim is JsonObject && claim["kind"] == JsonPrimitive("recommendation")
                    }
                    // Keep the exact requirement-to-claim mapping before rendering
                    // can omit optional claims. Verify only its recommendations by
                    // the same policy; sharing a receipt is not a claim binding.
                    val repairVerified = verifyPackagingDraft &&
                        recommendations.isNotEmpty() &&
                        (
                            GitHubEvidencePolicy.render(
                                buildJsonObject { put("claims", JsonArray(recommendations)) },
                                receipts,
                                at,
                                epoch,
                                task,
                                acceptedContract = acceptedContract,
                                issueWork = issueWork
                            ).second["claims"] as? JsonArray
                            ).orEmpty().filterIsInstance<JsonObject>()
                            .any { it["kind"] == JsonPrimitive("recommendation") && it["status"] == JsonPrimitive("INFERRED") }
                    val progressReport = JsonObject(
                        rendered.second + buildJsonObject {
                            put("extraction_batches_completed", completedCount())
                            put("extraction_batches_reused", reusedBatches)
                            put("extraction_batches_reopened_for_gaps", reopenedGapBatches)
                            put("extraction_batches_newly_completed", completedCount() - reusedBatches)
                            put("extraction_batches_total", requests.size)
                            put("extraction_next_batch", requests.size + 1)
                            put("extraction_windows_total", (requests.size + GitHubClaimBatches.MAX_BATCHES - 1) / GitHubClaimBatches.MAX_BATCHES)
                        }
                    )
                    ClaimExtraction(rendered.first to progressReport, repairRecommendationVerified = repairVerified)
                }
                saveBatches(pending = false)
                result
            } ?: failed(attempt.terminalFailure?.errorCode ?: "GITHUB_EXTRACTION_TIMEOUT", attempt.failureAtDeadline())
        } catch (failure: GitHubClaimExtraction.Failure) {
            failed(failure.code, failure.providerFailure, failure.observations, GitHubClaimExtraction.rejectedDecision(failure))
        } catch (failure: GitHubCheckpointStorageFailure) {
            failed("GITHUB_CHECKPOINT_${failure.reason.name}")
        }
    }

    private sealed interface VerificationPlan {
        val plannedBatches: Int

        data class Ready(val requests: List<GitHubClaimBatches.Request>) : VerificationPlan {
            override val plannedBatches: Int get() = requests.size
        }

        data class Rejected(
            val observation: GitHubAcceptancePublicationEvidence.Extraction,
            override val plannedBatches: Int,
            val requiredTokens: Int? = null,
            val inputLimitTokens: Int? = null
        ) : VerificationPlan
    }

    private fun verificationRequests(draft: String, receipts: Map<String, JsonObject>, specialistReview: JsonObject? = null): VerificationPlan {
        val hardLimit = inputLimit()
        val substantiveDraft = dev.chungjungsoo.gptmobile.data.agent.GitHubAssistantPresentation.candidate(draft, task)
        val groups = GitHubIssueRemediation.verificationWindow(task, issueWork, receipts, now(), evidence.semanticSteps()).chunked(GitHubClaimBatches.REQUIREMENTS_PER_BATCH)
        val criterionContracts = GitHubAcceptanceContract.criteria(task, GitHubRequestCompletion.requirements(task, issueWork, evidence.semanticSteps())).associateBy { it.id }
        val catalog by lazy {
            val candidates = if (GitHubRequestCompletion.interactionReview(task)) {
                GitHubVerificationCatalog.currentReviewReceipts(receipts, now())
            } else {
                receipts
            }
            JsonArray(GitHubEvidencePolicy.catalog(candidates).reversed())
        }
        val review = GitHubReviewComparison.plan(task, emptyList(), receipts)?.checkpoint
        val requests = groups.mapIndexed { index, requirements ->
            // Never replay a history-sized saved report into the extractor. Completed
            // reads remain in the evidence ledger; this bounded excerpt is only context.
            var candidate = draftExcerpt(substantiveDraft, requirements)
            val ids = requirements.map(GitHubRequestCompletion::id)
            val reservation = GitHubVerificationCatalog.reserve(catalog, requirements, review)
            val mandatory = reservation.entries
            fun payload(selected: List<kotlinx.serialization.json.JsonElement>, excerpt: String = candidate) = buildJsonObject {
                put("task", task)
                put("batch", index + 1)
                put("batches", groups.size)
                put("window", index / GitHubClaimBatches.MAX_BATCHES + 1)
                put("windows", (groups.size + GitHubClaimBatches.MAX_BATCHES - 1) / GitHubClaimBatches.MAX_BATCHES)
                put("claim_limit", GitHubClaimBatches.MAX_CLAIMS)
                put(
                    "requirements",
                    JsonArray(
                        requirements.zip(ids).map { (text, id) ->
                            buildJsonObject {
                                put("id", id)
                                put("text", text)
                                criterionContracts[id]?.let { put("criterion_contract", it.json()) }
                            }
                        }
                    )
                )
                put("candidate", excerpt)
                put("candidate_role", "UNVERIFIED_ANSWER_TEXT")
                put("candidate_policy", "Progress and presentation envelopes are excluded. The candidate is context only; establish claims from exact supplied receipts. Missing diagnosis or closure proof does not erase an observed issue identity.")
                review?.let {
                    put("review_state", it)
                    put("review_state_policy", "The retained decision, exact revision pair and comparison coverage are authoritative task state. Completed comparison prerequisites are distinct from pending source review. Do not ask for an already selected baseline or describe retained revisions as unavailable.")
                }
                put("claim_selection", GitHubVerificationCatalog.claimSelection(requirements))
                put("catalog", JsonArray(selected))
                put("criterion_evidence", reservation.coverage)
                put("retained_receipts", receipts.size)
                put("omitted_from_context", receipts.size - selected.size)
                put("coverage", "Full originals remain in the encrypted ledger. Omitted source is not proof; unresolved claims must remain Not measured.")
            }.toString()
            var request = payload(mandatory)
            var baseTokens = TextTokenEstimate.estimate(request)
            if (baseTokens > hardLimit && candidate.isNotEmpty() && TextTokenEstimate.estimate(payload(mandatory, "")) <= hardLimit) {
                // Preserve the entire task and criterion scaffold; fit only the selected draft context.
                var low = 0
                var high = candidate.length
                while (low < high) {
                    val count = (low + high + 1) / 2
                    val prefix = GitHubCandidateBlocks.select(candidate, requirements, count)
                    if (TextTokenEstimate.estimate(payload(mandatory, prefix)) <= hardLimit) low = count else high = count - 1
                }
                candidate = GitHubCandidateBlocks.select(candidate, requirements, low)
                request = payload(mandatory)
                baseTokens = TextTokenEstimate.estimate(request)
            }
            if (baseTokens > hardLimit) return VerificationPlan.Rejected(GitHubAcceptancePublicationEvidence.Extraction.PLAN_INPUT_LIMIT, groups.size, baseTokens, hardLimit)
            val limit = minOf(hardLimit, maxOf(6_000, baseTokens + 2_048))
            val query = "$task\n${requirements.joinToString("\n")}\n$candidate"
            val selected = mandatory.toMutableList<kotlinx.serialization.json.JsonElement>()
            for (entry in GitHubVerificationCatalog.select(catalog, query)) {
                val existing = selected.indexOfFirst { (it as? JsonObject)?.get("receipt_id") == entry["receipt_id"] }
                if (existing >= 0) {
                    // Mandatory entries already occupy a slot, but their compact
                    // reservation may omit the source excerpt needed by this criterion.
                    val before = selected[existing] as JsonObject
                    val enriched = GitHubVerificationCatalog.enrichReserved(before, entry)
                    if (enriched == before) continue
                    val expanded = selected.toMutableList().apply { set(existing, enriched) }
                    val next = payload(expanded)
                    if (TextTokenEstimate.estimate(next) <= limit) {
                        selected[existing] = enriched
                        request = next
                    }
                } else {
                    val next = payload(selected + entry)
                    if (TextTokenEstimate.estimate(next) <= limit) {
                        selected += entry
                        request = next
                    }
                }
            }
            // Optional advice never evicts exact source evidence or required task criteria.
            specialistReview?.let { assessment ->
                val original = kotlinx.serialization.json.Json.parseToJsonElement(request) as JsonObject
                val advised = JsonObject(original + ("specialist_advice" to GitHubSpecialistWork.synthesisAdvice(assessment))).toString()
                if (TextTokenEstimate.estimate(advised) <= limit) request = advised
            }
            GitHubClaimBatches.Request(request, ids.toSet())
        }
        val currentLimit = inputLimit()
        var rejection: VerificationPlan.Rejected? = null
        val admitted = requests.all { request ->
            val estimate = TextTokenEstimate.estimate(request.payload)
            (estimate <= currentLimit).also { fits ->
                if (!fits) rejection = VerificationPlan.Rejected(GitHubAcceptancePublicationEvidence.Extraction.PLAN_LIMIT_CHANGED, groups.size, estimate, currentLimit)
            }
        }
        return if (admitted) VerificationPlan.Ready(requests) else requireNotNull(rejection)
    }

    private fun draftExcerpt(draft: String, requirements: List<String>): String = GitHubCandidateBlocks.select(draft, requirements)

    private companion object {
        const val CLAIM_CHECKPOINT_RECOVERY_MILLIS = 2_000L
        const val OWNED_DESCENDANT_WAIT_MILLIS = 30_000L
        const val MAX_VERIFICATION_RESTARTS = 2
        const val PROGRESS_INTERVAL_MILLIS = 15_000L

        /** The provider finished this text; only a later check or its single correction did not succeed. */
        val RETAINED_DRAFT_FAILURES = setOf("VISUAL_REPAIR_REJECTED", "ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "ANSWER_REWRITE_REQUESTED_TOOLS")
    }
}
