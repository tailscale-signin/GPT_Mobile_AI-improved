package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal fun String?.isGitHubOutputLimit(): Boolean = when (this?.lowercase()) {
    "length", "max_tokens", "max_output_tokens", "token_limit", "output_limit" -> true
    else -> false
}

/** Resume a complete, output-limited text segment without taking tools away from unfinished work. */
internal class GitHubOutputContinuationSession(
    private val delegate: AgentProviderSession,
    private val maxContinuations: Int = 2,
    private val maxCharacters: Int = 1_048_576,
    private val continuationRevision: String = "",
    private val recoveryRevision: String = "",
    private val maxNoOutputRepairs: Int = 1,
    /** A different stage/prompt/output allocation, never an identical request retry. */
    private val reopenForVisibleOutput: (suspend (String, List<AgentToolExchange>, List<AgentToolDefinition>) -> AgentProviderSession)? = null,
    private val expectedProviderCheckpoint: dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint? = null,
    private val checkpointContext: JsonObject = JsonObject(emptyMap()),
    val toolCheckpointBinding: String? = null,
    val toolCheckpointEvidenceDigest: String? = null,
    val toolCheckpointJournalDigest: String? = null,
    private val awaitConnectivity: suspend (Long) -> Boolean = { true },
    private val reconciledCallIds: suspend () -> Set<String> = { emptySet() },
    private val durableToolReceipts: suspend (Set<String>) -> List<ToolHandoffReceipt> = { emptyList() },
    private val durableProviderJournal: suspend () -> List<ToolHandoffReceipt>? = { null },
    private val publishProgress: suspend (String, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage) -> Unit = { _, _ -> },
    private val userRequest: String = "",
    private val readCheckpoint: suspend () -> JsonObject? = { null },
    private val saveCheckpoint: suspend (JsonObject) -> Unit = {},
    private val saveRecoveryCheckpoint: suspend (JsonObject, JsonObject) -> Boolean = { _, updated ->
        saveCheckpoint(updated)
        true
    },
    private val initialContinuationAttempts: Int = 0,
    private val reopen: suspend GitHubSynthesisPlan.(String, List<AgentToolExchange>, List<AgentToolDefinition>) -> AgentProviderSession
) : AgentProviderSession by delegate {
    private var currentCheckpoint: JsonObject? = null
    private var observedContinuationAttempts = initialContinuationAttempts
    private var providerCheckpointValidated = false
    private val checkpointMutex = Mutex()

    // A verifier can consume only this live round's safe text boundary. Failure
    // metadata and terminal receipt reporting never carry private model text.
    private var exhaustedBoundary: ProviderEvent.Failed? = null

    // A locally rejected request with tools may be replanned once without
    // schemas by the review wave. This is not a durable replay permission.
    private var rejectedExecutionPlan: JsonObject? = null

    fun takeExhaustedDraft(failure: ProviderEvent.Failed): String? {
        if (failure !== exhaustedBoundary) return null
        exhaustedBoundary = null
        return (currentCheckpoint?.get("draft") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    /** A tool-transport owner retains spent output requests without reopening their provider state. */
    suspend fun continuationAttemptsUsed(): Int = checkpointMutex.withLock {
        val saved = listOfNotNull(currentCheckpoint, readCheckpoint()).filter {
            (it["continuation_revision"] ?: JsonPrimitive("")) == JsonPrimitive(continuationRevision)
        }
        val used = saved.map(::continuationCount)
        maxOf(initialContinuationAttempts, observedContinuationAttempts, used.maxOrNull() ?: 0).also { observedContinuationAttempts = it }
    }

    private fun continuationCount(checkpoint: JsonObject?): Int {
        val raw = checkpoint?.get("continuations") ?: return 0
        val count = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        require(count != null && count in 0..maxContinuations) { "Saved output continuation allowance is invalid." }
        return count
    }

    /** The runner calls this only after both its execution receipt and evidence observer are saved. */
    suspend fun observeToolResult(call: ProviderEvent.ToolCall, result: AgentToolResult) = checkpointMutex.withLock {
        val previous = readCheckpoint() ?: currentCheckpoint ?: return@withLock
        if (previous["state"] !in GitHubToolHandoff.states || GitHubToolHandoff.bindingChanged(previous, toolCheckpointBinding)) return@withLock
        val durable = durableToolReceipts(GitHubToolHandoff.pending(previous))
        val fingerprint = ToolHandoffReceipt.fingerprint(call)
        val receipt = durable.firstOrNull { it.callId == call.callId && it.invocationFingerprint == fingerprint }
            ?: ToolHandoffReceipt.from(call, result, originalAvailable = !result.sharedResult)
        val updated = GitHubToolHandoff.reconcile(previous, durable + receipt, reconciledCallIds())
        if (updated != previous) {
            saveCheckpoint(updated)
            currentCheckpoint = updated
        }
    }

    override suspend fun awaitRecoveryReady(maxWaitMillis: Long): Boolean = awaitConnectivity(maxWaitMillis)

    override suspend fun observeRefusedProposal(call: ProviderEvent.ToolCall, failure: ProviderEvent.Failed) = checkpointMutex.withLock {
        val details = failure.failureDetails ?: return@withLock
        if (failure.errorCode != "GITHUB_OPERATION_BLOCKED" || details["dispatched"] != JsonPrimitive(false) || details["failure_origin"] != JsonPrimitive("APPLICATION")) return@withLock
        val previous = readCheckpoint() ?: currentCheckpoint ?: return@withLock
        if (previous["state"] !in GitHubToolHandoff.states || GitHubToolHandoff.bindingChanged(previous, toolCheckpointBinding)) return@withLock
        // The refusal guard already bounded argument traversal. Re-rendering an
        // oversized rejected proposal here would undo that protection. A prior
        // runner-owned witness can still identify it without reading arguments.
        val fingerprint = call.originalInvocationFingerprint?.takeIf(ToolResultDeliveryProof::valid)
            ?: if (details["normalized_arguments_state"] == JsonPrimitive("AVAILABLE") && call.name.length <= 256 && call.callId.length <= 256) {
                ToolHandoffReceipt.fingerprint(call)
            } else {
                return@withLock
            }
        val pending = GitHubToolHandoff.pending(previous)
        if (fingerprint !in pending) return@withLock
        // Refusal settles only admission of this proposal. It must never invent
        // a tool result, acknowledge source delivery, or settle sibling effects.
        val remaining = pending - fingerprint
        val refusal = buildJsonObject {
            put("invocation_fingerprint", fingerprint)
            put("decision", details)
            put("provider_outcome", "PRESERVED_IN_INVOCATION_LEDGER")
        }
        val updated = JsonObject(
            previous + buildJsonObject {
                put("pending_calls", JsonArray(remaining.map(::JsonPrimitive)))
                put("rejected_proposals", JsonArray(((previous["rejected_proposals"] as? JsonArray).orEmpty() + refusal).takeLast(32)))
                put("state", if (remaining.isEmpty()) "LOCAL_PROPOSAL_REFUSED" else "TOOL_HANDOFF")
                put("resume_allowed", false)
                put("failure_code", "GITHUB_OPERATION_BLOCKED")
                put("failure_details", details)
                put("next_action", if (remaining.isEmpty()) "PUBLISH_RETAINED_EVIDENCE" else "RECONCILE_TOOL_RECEIPTS")
                put("requires_reconciliation", remaining.isNotEmpty())
            }
        )
        saveCheckpoint(updated)
        currentCheckpoint = updated
    }

    /** Hydrate a saved turn with one handoff reconciliation and at most one write. */
    suspend fun restoreToolResults(exchanges: List<AgentToolExchange>) = checkpointMutex.withLock {
        val previous = readCheckpoint() ?: currentCheckpoint ?: return@withLock
        if (previous["state"] !in GitHubToolHandoff.states || GitHubToolHandoff.bindingChanged(previous, toolCheckpointBinding)) return@withLock
        val durable = durableToolReceipts(GitHubToolHandoff.pending(previous))
        val restored = exchanges.flatMap { exchange ->
            exchange.calls.mapNotNull { call ->
                exchange.results.firstOrNull { it.callId == call.callId }?.let { ToolHandoffReceipt.from(call, it, originalAvailable = false) }
            }
        }
        val updated = GitHubToolHandoff.reconcile(previous, restored + durable, reconciledCallIds())
        if (updated != previous) saveCheckpoint(updated)
        currentCheckpoint = updated
    }

    init {
        require(maxContinuations in 0..4)
        require(initialContinuationAttempts in 0..maxContinuations)
        require(maxCharacters in 1..1_048_576)
        require(toolCheckpointEvidenceDigest == null || toolCheckpointEvidenceDigest.matches(Regex("[a-f0-9]{64}")))
        require(toolCheckpointJournalDigest == null || toolCheckpointJournalDigest.matches(Regex("[a-f0-9]{64}")))
    }

    private suspend fun FlowCollector<ProviderEvent>.deliverPrivateSavedPage(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>
    ) {
        require(tools.isEmpty()) { "Saved-page reads cannot advertise tools." }
        // The validation and recovery refusals above still apply. Private notes
        // start at the selected adapter, never by reopening an ordinary draft.
        // Only the runner's ToolBatchCheckpoint may commit a completed note.
        val generated = collectSegment(delegate, emptyList(), exchanges, "") { _, _, _ -> }
        val limited = generated.finishReason.isGitHubOutputLimit() ||
            generated.failure?.let { isProviderOutputLimitFailure(it.message) } == true
        when {
            generated.failure != null -> emit(generated.failure)
            generated.calls.isNotEmpty() || generated.receivedToolResult -> emit(SavedPageDeliveryRound.blocked("The private saved-page read proposed or observed a tool; its notes were not accepted.", "response_stream"))
            !generated.completed -> emit(ProviderEvent.Failed("The private saved-page read did not reach a complete response boundary; its notes were not accepted.", errorCode = if (limited) "OUTPUT_LIMIT" else "INCOMPLETE_PROVIDER_STREAM"))
            // Usage already records the limit. Propagate only the transport boundary
            // so the outer reader can extract from its digest-verified source.
            limited -> emit(ProviderEvent.Completed)
            else -> {
                if (generated.text.isNotEmpty()) emit(ProviderEvent.TextDelta(generated.text, generated.lineage))
                emit(ProviderEvent.Completed)
            }
        }
    }

    private fun outputContinuationBudgetFailure(attempts: Int): ProviderEvent.Failed =
        ProviderRecoveryFailure.withInterruption(
            ProviderEvent.Failed(
                "The answer reached its length limit after $attempts of $maxContinuations continuations. The draft and GitHub results are saved. Ask for just the remaining findings or increase the model's output limit.",
                errorCode = "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED",
                taskOutcome = "BLOCKED",
                failureDetails = buildJsonObject {
                    put("failed_stage", "final_synthesis")
                    put("stop_reason", "OUTPUT_LENGTH_CONTINUATION_LIMIT")
                    put("continuations_used", attempts)
                    put("continuation_limit", maxContinuations)
                    put("dispatched", false)
                    put("retryable", false)
                    put("resume_allowed", false)
                    put("user_input_required", true)
                    put("next_action", "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST")
                }
            ),
            currentCheckpoint
        )

    private data class ReopenFailure(val contextBlocked: Boolean, val failure: ProviderEvent.Failed)

    private fun classifyReopenFailure(
        error: Exception,
        draft: String,
        providerEvidenceDigest: String
    ): ReopenFailure {
        val causes = generateSequence<Throwable>(error) { it.cause?.takeUnless { next -> next === it } }.take(16)
        val authorityFailure = causes.firstOrNull {
            it is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException ||
                it is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
                it is SavedEvidenceAccessDenied ||
                it is dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict ||
                it is ProviderRecoveryFailure
        }
        if (authorityFailure != null) throw authorityFailure
        val original = dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partialOutput = false)
        val contextBlocked = error is IllegalArgumentException && error.message?.startsWith("CONTINUATION_CONTEXT_CAPACITY:") == true
        val failure = ProviderRecoveryFailure.withInterruption(
            ProviderEvent.Failed(
                original?.message ?: if (contextBlocked) error.message.orEmpty() else "The saved GitHub draft could not be reopened. Draft and operation receipts remain available.",
                errorCode = original?.code ?: if (contextBlocked) "CONTEXT_CAPACITY_EXCEEDED" else "OUTPUT_CONTINUATION_UNAVAILABLE",
                taskOutcome = "PARTIAL",
                failureDetails = JsonObject(
                    original?.failureDetails.orEmpty() + buildJsonObject {
                        put("failed_stage", original?.failureDetails?.get("failed_stage") ?: JsonPrimitive("final_synthesis"))
                        put("recovery_stage", "final_synthesis")
                        put("draft_retained", draft.isNotBlank())
                        put("request_replay_allowed", false)
                        put("cause_types", JsonArray(dev.chungjungsoo.gptmobile.data.network.sanitizedCauseTypes(error).map(::JsonPrimitive)))
                        if (contextBlocked) {
                            put("dispatched", false)
                            put("retryable", false)
                            put("resume_allowed", false)
                            put("next_action", "CHANGE_CONTEXT_PLAN")
                            put("capacity_fingerprint", GitHubEvidenceBook.digest("$continuationRevision:$providerEvidenceDigest:${GitHubEvidenceBook.digest(draft)}"))
                        }
                    }
                )
            ),
            currentCheckpoint,
            currentFailureIsCause = true
        )
        return ReopenFailure(contextBlocked, failure)
    }

    private data class SegmentBoundary(val continuationPermitted: Boolean, val safeBoundary: Boolean)

    private fun classifySegmentBoundary(
        failure: ProviderEvent.Failed?,
        completed: Boolean,
        receivedToolResult: Boolean,
        calls: List<ProviderEvent.ToolCall>
    ): SegmentBoundary {
        val continuationPermitted = failure?.errorCode?.uppercase(java.util.Locale.ROOT) !in dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.codes &&
            (failure == null || GitHubTaskRecovery.permitsContinuation(failure))
        val safeBoundary = !receivedToolResult &&
            calls.isEmpty() &&
            failure?.providerLimit == null &&
            failure?.errorCode?.startsWith("TOOL_PROTOCOL_") != true &&
            !GatewayOutcomeRecovery.requiresReconciliation(failure?.message.orEmpty(), failure?.errorCode) &&
            (failure?.transportComplete == true || failure == null && completed) &&
            continuationPermitted
        return SegmentBoundary(continuationPermitted, safeBoundary)
    }

    private suspend fun FlowCollector<ProviderEvent>.stopAtSavedCheckpoint(
        previous: JsonObject?,
        sameEvidence: Boolean,
        revised: Boolean,
        handoff: JsonObject?,
        handoffEvidence: JsonObject?
    ): Boolean {
        if (sameEvidence &&
            !revised &&
            previous?.get("resume_allowed") == JsonPrimitive(false) &&
            previous["state"] in setOf(JsonPrimitive("OUTPUT_LIMIT"), JsonPrimitive("INTERRUPTED"), JsonPrimitive("BLOCKED_CONTEXT_CAPACITY"), JsonPrimitive("LOCAL_PROPOSAL_REFUSED"))
        ) {
            emit(
                ProviderEvent.Failed(
                    if (previous["failure_code"] == JsonPrimitive("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED")) {
                        "The saved draft has no larger verified output window. Send a new request for just the remaining findings. Completed GitHub results are retained."
                    } else {
                        "The saved provider request requires its recorded recovery action before continuation. Saved text and tool receipts remain available."
                    },
                    errorCode = (previous["failure_code"] as? JsonPrimitive)?.contentOrNull ?: "OUTPUT_CONTINUATION_UNAVAILABLE",
                    taskOutcome = "BLOCKED",
                    failureDetails = previous["failure_details"] as? JsonObject
                )
            )
            return true
        }
        if (sameEvidence && previous?.get("state") == JsonPrimitive("BLOCKED_NO_PROGRESS") && !revised) {
            emit(GitHubNoOutputProgress.savedFailure(previous))
            return true
        }
        if (handoff != null && !handoffResolved(handoff)) {
            emit(pendingToolHandoffFailure(handoff, handoffEvidence))
            return true
        }
        return false
    }

    private class PreparedContinuationRound(
        val evidenceDigest: String,
        val providerEvidenceDigest: String,
        val draft: String,
        val attempts: Int,
        val noOutputProgress: GitHubNoOutputProgress,
        val needsContinuation: Boolean,
        val claimContinuation: Boolean,
        val interruptedContinuation: Boolean,
        val recovery: GitHubRecoveryProgress,
        val pendingApproval: Boolean,
        val unresolvedOutcome: Boolean,
        val receipts: ContinuationReceiptBoundary
    )

    /** Restore and validate retained evidence before entering the provider loop. */
    private suspend fun FlowCollector<ProviderEvent>.prepareContinuationRound(
        exchanges: List<AgentToolExchange>,
        executionPlan: Boolean,
        textOnly: Boolean
    ): PreparedContinuationRound? {
        val evidence = continuationEvidenceDigests(exchanges)
        val evidenceDigest = evidence.full
        val providerEvidenceDigest = evidence.provider
        val loaded = loadCheckpointForRound(evidence.receipts)
        val previous = loaded.checkpoint
        val reconciled = reconciledCallIds()
        val sameEvidence = if (previous?.get("state") == JsonPrimitive("WAITING_PROVIDER_LIMIT")) {
            providerCheckpointValidated || previous["provider_evidence_digest"] == JsonPrimitive(providerEvidenceDigest)
        } else {
            previous?.get("evidence_digest") == JsonPrimitive(evidenceDigest)
        }
        val revised = previous != null && (previous["continuation_revision"] ?: JsonPrimitive("")) != JsonPrimitive(continuationRevision)
        val handoff = previous?.takeIf {
            it["state"] in GitHubToolHandoff.states
        }
        val exhausted = sameEvidence &&
            previous?.get("state") == JsonPrimitive("OUTPUT_LIMIT") &&
            previous["resume_allowed"] == JsonPrimitive(false) &&
            previous["failure_code"] == JsonPrimitive("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED")
        val largerWindow = exhausted &&
            revised &&
            maxContinuations > 0 &&
            continuationCount(previous) == maxContinuations &&
            GitHubSynthesisPlan.canResume(requireNotNull(previous), checkpointContext)
        val smallerPlan = executionPlan && textOnly && sameEvidence && !revised && previous != null && previous == rejectedExecutionPlan
        rejectedExecutionPlan = null
        if (!smallerPlan && stopAtSavedCheckpoint(previous, sameEvidence, revised && (!exhausted || largerWindow), handoff, loaded.handoffEvidence)) return null

        // A normal first tool round has no answer draft to continue. Its next
        // round must still use the original session with the now-confirmed results.
        // A handoff made by an interrupted continuation can be reasoning-only;
        // retain its explicit origin even when its visible draft is empty.
        val restored = if (smallerPlan) {
            null
        } else if (handoff != null) {
            // An ordinary preamble stays in the primary session when the
            // provider still has the results. Evicted or reconciled results
            // are supplied through the saved task context.
            handoff.takeIf {
                // An execution replan already includes a fresh, receipt-based
                // task prompt. Only a settled, draft-free handoff may use it.
                if (executionPlan && (it["draft"] as? JsonPrimitive)?.contentOrNull == "") return@takeIf false
                it["handoff_continuation"] == JsonPrimitive(true) ||
                    GitHubToolHandoff.needsRecoveryContext(it, evidence.receipts, reconciled) ||
                    "handoff_continuation" !in it &&
                    (it["draft"] as? JsonPrimitive)?.contentOrNull?.isNotEmpty() == true
            }
        } else {
            previous?.takeIf {
                largerWindow ||
                    it["state"] == JsonPrimitive("BLOCKED_CONTEXT_CAPACITY") &&
                    (revised || !sameEvidence) ||
                    sameEvidence &&
                    (it["resume_allowed"] != JsonPrimitive(false) && (it["state"] == JsonPrimitive("OUTPUT_LIMIT") || it["resume_allowed"] == JsonPrimitive(true)) || revised && it["state"] == JsonPrimitive("BLOCKED_NO_PROGRESS"))
            }
        }
        val draft = (restored?.get("draft") as? JsonPrimitive)?.contentOrNull.orEmpty()
        // A larger effective window permits one new closing request, not a fresh run.
        val retainedAttempts = when {
            largerWindow -> maxContinuations - 1
            revised -> 0
            // A settled handoff may not need its draft, but still owns the
            // length claims spent before a process restart or a new reader.
            else -> continuationCount(restored ?: handoff)
        }
        val attempts = maxOf(initialContinuationAttempts, observedContinuationAttempts, retainedAttempts)
        val noOutputProgress = GitHubNoOutputProgress(restored, revised, maxNoOutputRepairs)
        require(draft.length <= maxCharacters && attempts in 0..maxContinuations) { "Saved GitHub continuation is invalid; no generation was dispatched." }
        observedContinuationAttempts = maxOf(observedContinuationAttempts, attempts)
        val needsContinuation = restored != null
        val claimContinuation = restored != null &&
            handoff == null &&
            (restored["resume_kind"] == JsonPrimitive("OUTPUT_CONTINUATION") || restored["resume_kind"] == null && restored["state"] == JsonPrimitive("OUTPUT_LIMIT"))
        val interruptedContinuation = restored != null && GitHubRecoveryProgress.resumeCause(restored) == GitHubRecoveryProgress.Cause.TRANSPORT_INTERRUPTION
        val recovery = GitHubRecoveryProgress(previous, recoveryRevision)
        val pendingApproval = dev.chungjungsoo.gptmobile.data.github.GitHubPendingApproval.waiting(exchanges)
        val unresolvedOutcome = exchanges.any { exchange -> exchange.results.any { result -> result.callId !in reconciled && ToolReconciliationEvidence.requiresRetainedReconciliation(result) } }
        val receipts = continuationReceiptBoundary(previous, evidence.receipts, reconciled)
        return PreparedContinuationRound(
            evidenceDigest, providerEvidenceDigest, draft, attempts, noOutputProgress,
            needsContinuation, claimContinuation, interruptedContinuation, recovery,
            pendingApproval, unresolvedOutcome, receipts
        )
    }

    /**
     * An execution replan changes the initial prompt, not the owner of the
     * saved answer. Retain its exact draft, tool journal and already spent
     * allowances instead of retrying a fresh reader after a length stop.
     */
    fun executionStage(reader: AgentProviderSession): AgentProviderSession {
        if (reader.handlesToolsInternally || delegate.handlesToolsInternally) return reader
        return object : AgentProviderSession by reader {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                streamWith(reader, tools, exchanges)

            override suspend fun awaitRecoveryReady(maxWaitMillis: Long) =
                this@GitHubOutputContinuationSession.awaitRecoveryReady(maxWaitMillis)

            override suspend fun observeRefusedProposal(call: ProviderEvent.ToolCall, failure: ProviderEvent.Failed) =
                this@GitHubOutputContinuationSession.observeRefusedProposal(call, failure)
        }
    }

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = streamWith(delegate, tools, exchanges)

    private fun streamWith(initial: AgentProviderSession, tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (initial.handlesToolsInternally) {
            emitAll(initial.streamRound(tools, exchanges))
            return@flow
        }
        exhaustedBoundary = null
        val prepared = prepareContinuationRound(exchanges, executionPlan = initial !== delegate, textOnly = tools.isEmpty()) ?: return@flow
        val evidenceDigest = prepared.evidenceDigest
        val providerEvidenceDigest = prepared.providerEvidenceDigest
        var draft = prepared.draft
        val draftLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineageAccumulator()
        if (draft.isNotEmpty()) draftLineage.append(dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT))
        var attempts = prepared.attempts
        val noOutputProgress = prepared.noOutputProgress
        var active = initial
        var needsContinuation = prepared.needsContinuation
        var claimContinuation = prepared.claimContinuation
        var interruptedContinuation = prepared.interruptedContinuation
        val recovery = prepared.recovery
        val pendingApproval = prepared.pendingApproval
        val unresolvedOutcome = prepared.unresolvedOutcome
        val receiptBoundary = prepared.receipts.completed
        val settledCallIds = prepared.receipts.settledCallIds

        suspend fun save(state: String, text: String = draft, resumable: Boolean = state == "OUTPUT_LIMIT", pendingCalls: List<ProviderEvent.ToolCall> = emptyList(), failure: ProviderEvent.Failed? = null): JsonObject = persistCheckpoint(
            state,
            text,
            resumable,
            pendingCalls,
            failure,
            evidenceDigest,
            providerEvidenceDigest,
            attempts,
            recovery.checkpoint(state, failure, claimContinuation, noOutputProgress.visibleOutputRepairPending),
            receiptBoundary,
            settledCallIds,
            claimContinuation,
            pendingApproval,
            needsContinuation,
            noOutputProgress.checkpoint()
        )

        if (pendingApproval || unresolvedOutcome) {
            save(if (pendingApproval) "WAITING_FOR_APPROVAL" else "RECONCILIATION_REQUIRED", resumable = false)
            emit(
                ProviderEvent.Failed(
                    if (pendingApproval) "Waiting for approval of the existing staged patch. Open its Approve & Commit card; completed results and the fixture are retained." else "A saved remote operation has an uncertain outcome. Reconcile it before continuing; no model request or tool action was repeated.",
                    errorCode = if (pendingApproval) "WAITING_FOR_APPROVAL" else "RECONCILIATION_REQUIRED",
                    taskOutcome = "BLOCKED",
                    failureDetails = buildJsonObject {
                        put("failed_stage", "tool_continuation")
                        put("dispatched", false)
                        put("user_input_required", pendingApproval)
                        put("requires_reconciliation", unresolvedOutcome)
                    }
                )
            )
            return@flow
        }

        if (kotlinx.coroutines.currentCoroutineContext()[SavedPageDeliveryRound] != null) {
            deliverPrivateSavedPage(tools, exchanges)
            return@flow
        }

        while (true) {
            if (needsContinuation) {
                if (noOutputProgress.visibleOutputRepairPending && reopenForVisibleOutput == null) {
                    val failure = ProviderRecoveryFailure.withInterruption(noOutputProgress.failure(draft), currentCheckpoint)
                    save("BLOCKED_NO_PROGRESS", failure = failure)
                    emit(failure)
                    return@flow
                }
                if (noOutputProgress.visibleOutputRepairPending && noOutputProgress.visibleOutputRepairRequestClaimed) {
                    val failure = ProviderRecoveryFailure.withInterruption(noOutputProgress.claimedVisibleOutputFailure(draft), currentCheckpoint)
                    save("BLOCKED_NO_PROGRESS", failure = failure)
                    emit(failure)
                    return@flow
                }
                if (interruptedContinuation && recovery.consecutiveTransportRecoveries >= GitHubTaskRecovery.MAX_CONNECTION_RECOVERIES) {
                    val failure = transportRecoveryExhausted(currentCheckpoint, recovery.consecutiveTransportRecoveries)
                    save("WAITING_FOR_CONNECTION", resumable = true, failure = failure)
                    emit(failure)
                    return@flow
                }
                if (claimContinuation && attempts >= maxContinuations) {
                    val failure = outputContinuationBudgetFailure(attempts)
                    save("OUTPUT_LIMIT", resumable = false, failure = failure)
                    emit(failure)
                    return@flow
                }
                if (claimContinuation) {
                    attempts++
                    observedContinuationAttempts = maxOf(observedContinuationAttempts, attempts)
                }
                if (interruptedContinuation) recovery.claimTransportRecovery()
                // Claim before dispatch so process death cannot replenish the allowance.
                val repairingNoOutput = noOutputProgress.visibleOutputRepairPending || currentCheckpoint?.get("state") == JsonPrimitive("NO_OUTPUT_REPAIR")
                save(
                    if (claimContinuation) {
                        "OUTPUT_LIMIT"
                    } else if (repairingNoOutput) {
                        "NO_OUTPUT_REPAIR"
                    } else {
                        "GENERATING"
                    },
                    resumable = true
                )
                emit(
                    ProviderEvent.Notice(
                        when {
                            repairingNoOutput -> "The provider returned no usable answer or tool action. Continuing once from the saved task and confirmed results."
                            claimContinuation -> "Continuing the saved GitHub draft ($attempts/$maxContinuations); unfinished operations keep their authorized tools."
                            else -> "Resuming the saved GitHub draft with the confirmed tool results."
                        },
                        false
                    )
                )
                active = try {
                    if (noOutputProgress.visibleOutputRepairPending) {
                        requireNotNull(reopenForVisibleOutput)(draft, exchanges, tools)
                    } else {
                        reopen(GitHubSynthesisPlan(attempts, maxContinuations, claimContinuation), draft, exchanges, tools)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    memoryDeferred(error)?.let { deferred ->
                        // No physical request was opened. Release only this new
                        // claim while retaining all earlier continuation work.
                        if (claimContinuation) {
                            attempts--
                            observedContinuationAttempts = maxOf(initialContinuationAttempts, attempts)
                        }
                        recovery.localMemoryWait(releaseTransportClaim = interruptedContinuation)
                        noOutputProgress.releaseRejectedVisibleOutputRequest()
                        save("WAITING_FOR_MEMORY", resumable = true, failure = ProviderEvent.Failed(deferred.message.orEmpty(), errorCode = "JAVA_HEAP_WORK_DEFERRED", failureDetails = deferred.details()))
                        throw error
                    }
                    val (contextBlocked, failure) = classifyReopenFailure(error, draft, providerEvidenceDigest)
                    // Planning failed before a physical request existed. Retain the
                    // prefix and budget so changed evidence can produce one new plan.
                    if (contextBlocked && claimContinuation) {
                        attempts--
                        observedContinuationAttempts = maxOf(initialContinuationAttempts, attempts)
                    }
                    save(if (contextBlocked) "BLOCKED_CONTEXT_CAPACITY" else "INTERRUPTED", resumable = !contextBlocked, failure = failure)
                    emit(failure)
                    return@flow
                }
                check(!active.handlesToolsInternally) { "GitHub continuation requires client-owned tools; reconcile server-owned actions before resuming." }
            } else {
                // The manifest binds profile/repository, receipt identities and even an
                // empty visible draft before the provider can emit reasoning or lose the process.
                save("GENERATING", resumable = true)
            }
            if (noOutputProgress.visibleOutputRepairPending) {
                check(noOutputProgress.claimVisibleOutputRequest())
                // Claim the physical request before streamRound can dispatch. A hard
                // process stop must not turn the same logical repair into a new POST.
                save("NO_OUTPUT_REPAIR", resumable = true)
            }
            if (needsContinuation) kotlinx.coroutines.currentCoroutineContext()[ToolReplayDeliveryScope]?.replaySubstituted()
            val generated = collectSegment(active, tools, if (needsContinuation) emptyList() else exchanges, draft) { state, text, resumable ->
                save(state, text, resumable)
            }
            val calls = generated.calls
            val completed = generated.completed
            val finishReason = generated.finishReason
            val receivedToolResult = generated.receivedToolResult
            val failure = generated.failure?.let {
                val observed = if (it.invocationId == null && generated.invocationId != null) it.copy(invocationId = generated.invocationId) else it
                if (!needsContinuation &&
                    receiptBoundary.isNotEmpty() &&
                    calls.isEmpty() &&
                    !receivedToolResult &&
                    !completed &&
                    generated.text.isEmpty() &&
                    generated.reasoningBytes == 0L
                ) {
                    GitHubTaskRecovery.afterToolDnsPreflight(observed, checkpointContext)
                } else {
                    observed
                }
            }
            val novel = if (needsContinuation) continuationSuffix(draft, generated.text) else generated.text
            if (novel.isNotEmpty()) draftLineage.append(generated.lineage)
            draft += novel
            if (novel.isNotBlank() || calls.isNotEmpty()) noOutputProgress.completeVisibleOutputRepair()
            val limited = finishReason.isGitHubOutputLimit() ||
                failure?.errorCode == "OUTPUT_LIMIT" ||
                failure?.let { isProviderOutputLimitFailure(it.message) } == true
            val (continuationPermitted, safeBoundary) = classifySegmentBoundary(failure, completed, receivedToolResult, calls)
            if (safeBoundary && novel.isBlank() && (limited || failure == null && completed)) {
                val repair = noOutputProgress.observe(
                    generated.text, draft, generated.reasoningBytes, finishReason, generated.invocationId, evidenceDigest, limited,
                    changedOutputRepairAvailable = reopenForVisibleOutput != null,
                    continuationAttempt = attempts, continuationLimit = maxContinuations,
                    outputTokens = generated.outputTokens, reasoningTokens = generated.reasoningTokens,
                    effectiveOutputTokens = generated.effectiveOutputTokens, serializedOutputTokens = generated.serializedOutputTokens
                )
                if (repair) {
                    needsContinuation = true
                    claimContinuation = false
                    interruptedContinuation = false
                    // Claim before opening the next request; process death cannot
                    // replenish this allowance or replay a completed tool action.
                    save("NO_OUTPUT_REPAIR", resumable = true)
                    continue
                }
                val noProgress = ProviderRecoveryFailure.withInterruption(noOutputProgress.failure(draft), currentCheckpoint)
                save("BLOCKED_NO_PROGRESS", failure = noProgress)
                emit(noProgress)
                return@flow
            }
            if (limited && safeBoundary && draft.isNotBlank() && novel.isNotBlank()) {
                val consumedLengthRequest = needsContinuation && claimContinuation
                recovery.completedBoundary(toolHandoff = false)
                needsContinuation = true
                claimContinuation = true
                interruptedContinuation = false
                if (attempts == maxContinuations) {
                    // Save the terminal checkpoint atomically. A process stop here
                    // must never expose a resumable request with zero allowance.
                    val exhausted = outputContinuationBudgetFailure(attempts)
                    save("OUTPUT_LIMIT", resumable = false, failure = exhausted)
                    if (consumedLengthRequest && !active.allowsControlJsonText && !ToolControlOutput.requestedJson(userRequest)) exhaustedBoundary = exhausted
                    emit(exhausted)
                    return@flow
                }
                save("OUTPUT_LIMIT")
                continue
            }
            if (failure != null || limited || !completed) {
                val mayResumeText = !receivedToolResult &&
                    calls.isEmpty() &&
                    failure?.errorCode?.startsWith("TOOL_PROTOCOL_") != true &&
                    failure?.errorCode !in ToolResultEnvelope.unknownOutcomeCodes &&
                    continuationPermitted &&
                    !GatewayOutcomeRecovery.requiresReconciliation(failure?.message.orEmpty(), failure?.errorCode)
                val limit = failure?.providerLimit
                val binding = (checkpointContext["task_binding"] as? JsonPrimitive)?.contentOrNull
                if (limit != null &&
                    (limit.knownNotAccepted || limit.checkpointContinuationAllowed) &&
                    mayResumeText &&
                    binding?.matches(Regex("[a-f0-9]{64}")) == true
                ) {
                    recovery.providerWait(releaseTransportClaim = interruptedContinuation && limit.knownNotAccepted)
                    if (claimContinuation && limit.knownNotAccepted) {
                        attempts--
                        // A typed rejection releases only this unaccepted claim,
                        // never the allowance spent before the transport wake.
                        observedContinuationAttempts = maxOf(initialContinuationAttempts, attempts)
                    }
                    if (limit.knownNotAccepted) noOutputProgress.releaseRejectedVisibleOutputRequest()
                    val saved = save("WAITING_PROVIDER_LIMIT", resumable = true, failure = failure)
                    val checkpoint = dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint(binding, GitHubEvidenceBook.digest(saved.toString()))
                    emit(requireNotNull(failure).copy(providerLimit = limit.copy(gitHubCheckpoint = checkpoint)))
                    return@flow
                }
                if (!limited || !continuationPermitted) claimContinuation = false
                val interruption = failure ?: ProviderEvent.Failed("The GitHub draft did not reach a complete response boundary. Saved text and receipts remain available.", errorCode = if (limited) "OUTPUT_LIMIT" else "INCOMPLETE_PROVIDER_STREAM")
                val saved = save(if (limited && safeBoundary) "OUTPUT_LIMIT" else "INTERRUPTED", resumable = mayResumeText, failure = interruption)
                if (initial !== delegate &&
                    !needsContinuation &&
                    tools.isNotEmpty() &&
                    !completed &&
                    !receivedToolResult &&
                    draft.isEmpty() &&
                    calls.isEmpty() &&
                    limit == null &&
                    !interruption.transportComplete &&
                    interruption.errorCode in setOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED") &&
                    interruption.failureDetails?.get("resume_allowed") != JsonPrimitive(false) &&
                    interruption.failureDetails?.get("user_input_required") != JsonPrimitive(true) &&
                    interruption.taskOutcome !in setOf("BLOCKED", "CONFIGURATION_INVALIDATED", "WAITING_FOR_APPROVAL")
                ) {
                    val replay = ToolExchangeCompactor.estimateTokens(exchanges)
                    if (UnsentCapacityReplan.plan(interruption.errorCode, interruption.failureDetails, replay.toLong(), replay) != null) {
                        rejectedExecutionPlan = saved
                    }
                }
                // Incomplete frames stay with the runner's protocol repair; no buffered call is dispatched.
                emit(interruption)
                return@flow
            }
            if (needsContinuation && calls.isEmpty() && novel.isBlank()) {
                noOutputProgress.observe(
                    generated.text, draft, generated.reasoningBytes, finishReason, generated.invocationId, evidenceDigest, limited, allowRepair = false,
                    continuationAttempt = attempts, continuationLimit = maxContinuations,
                    outputTokens = generated.outputTokens, reasoningTokens = generated.reasoningTokens,
                    effectiveOutputTokens = generated.effectiveOutputTokens, serializedOutputTokens = generated.serializedOutputTokens
                )
                val noProgress = ProviderRecoveryFailure.withInterruption(noOutputProgress.failure(draft), currentCheckpoint)
                save("BLOCKED_NO_PROGRESS", failure = noProgress)
                emit(noProgress)
                return@flow
            }
            // Normalize only after the complete logical response boundary. An envelope
            // may span output-length continuations; incomplete drafts keep their bytes.
            if (kotlinx.coroutines.currentCoroutineContext()[SavedPageDeliveryRound] == null) {
                draft = GitHubPublicProgress(publishProgress).completedAnswer(draft, draftLineage.lineage, userRequest, active.allowsControlJsonText)
            }
            recovery.completedBoundary(toolHandoff = calls.isNotEmpty())
            save(if (calls.isEmpty()) "COMPLETED" else "TOOL_HANDOFF", pendingCalls = calls)
            if (calls.isEmpty() && draft.isNotEmpty()) emit(ProviderEvent.TextDelta(draft, draftLineage.lineage))
            calls.forEach { emit(it) }
            emit(ProviderEvent.Completed)
            return@flow
        }
    }

    private fun transportRecoveryExhausted(checkpoint: JsonObject?, attempts: Int): ProviderEvent.Failed = ProviderRecoveryFailure.withInterruption(
        ProviderEvent.Failed(
            "The bounded connection recovery did not finish. Saved results remain available; resume after the connection changes.",
            errorCode = "OUTPUT_CONTINUATION_UNAVAILABLE",
            taskOutcome = "PARTIAL",
            failureDetails = buildJsonObject {
                put("failed_stage", "final_synthesis")
                put("failure_origin", "local_recovery")
                put("recovery_state", "WAITING_FOR_CONNECTION")
                put("stop_reason", "TRANSPORT_RECOVERY_LIMIT")
                put("transport_recoveries_used", attempts)
                put("transport_recovery_limit", GitHubTaskRecovery.MAX_CONNECTION_RECOVERIES)
                put("resume_required", true)
                put("dispatched", false)
                put("request_replay_allowed", false)
                put("next_action", "RESTORE_CONNECTION_AND_RESUME")
            }
        ),
        checkpoint
    )

    /**
     * Keep the saved-tool reconciliation failure projection outside streamRound's
     * coroutine state machine. It preserves exact pending-call evidence and avoids
     * the Android compiler method-size limit without changing dispatch behavior.
     */
    private fun pendingToolHandoffFailure(handoff: JsonObject, handoffEvidence: JsonObject?): ProviderEvent.Failed {
        val pending = GitHubToolHandoff.pending(handoff)
        val pendingReceipts = (handoff["completed_results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { (it["invocation_fingerprint"] as? JsonPrimitive)?.contentOrNull in pending }
        return ProviderEvent.Failed(
            if (GitHubToolHandoff.bindingChanged(handoff, toolCheckpointBinding)) {
                "OUTPUT_CONTINUATION_PENDING_TOOLS: The pending call belongs to a different saved tool journal. Resume the original task to check its execution receipts before repeating an operation."
            } else {
                "OUTPUT_CONTINUATION_PENDING_TOOLS: ${pending.size} saved invocation(s) still require a matching terminal receipt or outcome reconciliation. Completed actions were retained and were not dispatched again."
            },
            errorCode = "OUTPUT_CONTINUATION_PENDING_TOOLS",
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("failed_stage", "tool_reconciliation")
                put("diagnostic_area", "INCIDENT")
                put("pending_invocation_fingerprints", JsonArray(pending.map(::JsonPrimitive)))
                put("pending_tool_count", pending.size)
                put(
                    "pending_tool_identity_hashes",
                    JsonArray(
                        pending.sorted().take(4).mapNotNull {
                            dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("pending-tool-invocation", it)?.let(::JsonPrimitive)
                        }
                    )
                )
                put(
                    "pending_tool_receipt_state",
                    when {
                        pending.isEmpty() -> "CHECKPOINT_STATE_INCONSISTENT"
                        pendingReceipts.isEmpty() -> "TERMINAL_RECEIPTS_MISSING"
                        pendingReceipts.size < pending.size -> "SOME_TERMINAL_RECEIPTS_MISSING"
                        else -> "OUTCOMES_UNRESOLVED"
                    }
                )
                put("recovery_observation", "RECONCILIATION_REQUIRED")
                put("recovery_action", "RECONCILE_OUTCOME")
                put("requires_reconciliation", true)
                put("resume_allowed", false)
                put("retryable_without_new_input", false)
                put("user_input_required", false)
                put("next_action", "RECONCILE_TOOL_RECEIPTS")
                put("dispatched", false)
                handoffEvidence?.forEach { (key, value) -> put(key, value) }
            }
        )
    }

    /**
     * Keep provider collection out of the continuation state machine's generated
     * method. Besides avoiding the ART/JVM method-size cliff, this boundary makes
     * the persistence rule explicit: a partial segment is durably checkpointed
     * before cancellation or another exception escapes.
     */
    private suspend fun FlowCollector<ProviderEvent>.collectSegment(
        active: AgentProviderSession,
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>,
        draft: String,
        checkpoint: suspend (state: String, text: String, resumable: Boolean) -> Unit
    ): GeneratedSegment {
        val segment = StringBuilder()
        // A private saved-page read must not publish ActivitySummary callbacks or
        // discard tagged source notes before the outer reading boundary retains them.
        val publicProgress = if (kotlinx.coroutines.currentCoroutineContext()[SavedPageDeliveryRound] == null) {
            GitHubPublicProgress(publishProgress).also {
                if (active.allowsControlJsonText || ToolControlOutput.requestedJson(userRequest)) it.preserveStructuredText()
            }
        } else {
            null
        }
        val segmentLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineageAccumulator()
        val calls = mutableListOf<ProviderEvent.ToolCall>()
        val admission = ToolRoundAdmission()
        var completed = false
        var finishReason: String? = null
        var failure: ProviderEvent.Failed? = null
        var receivedToolResult = false
        var reasoningBytes = 0L
        var outputTokens: Int? = null
        var reasoningTokens: Int? = null
        var effectiveOutputTokens: Int? = null
        var serializedOutputTokens: Int? = null
        val invocationIds = linkedSetOf<String>()
        var savedAt = 0
        try {
            active.streamRound(tools, exchanges).stopAtUnknownGatewayOutcome().withSummedRequestUsage().collect { event ->
                when (event) {
                    is ProviderEvent.TextDelta -> {
                        check(draft.length.toLong() + segment.length + event.text.length <= maxCharacters) { "GitHub draft exceeded its retention allowance; completed evidence remains saved." }
                        segment.append(publicProgress?.accept(event) ?: event.text)
                        segmentLineage.append(event.lineage)
                        event.lineage.invocationId?.let(invocationIds::add)
                        if (segment.length - savedAt >= CHECKPOINT_CHARACTER_INTERVAL) {
                            checkpoint("WRITING", draft + continuationSuffix(draft, segment.toString()), calls.isEmpty() && !receivedToolResult)
                            savedAt = segment.length
                        }
                    }
                    is ProviderEvent.ToolCall -> {
                        if (!admission.admit(event)) throw ToolBatchOversizeException()
                        calls += event
                        checkpoint("TOOL_CALL_BUFFERED", draft + continuationSuffix(draft, segment.toString()), false)
                    }
                    is ProviderEvent.ToolResult -> {
                        receivedToolResult = true
                        checkpoint("TOOL_RESULT_OBSERVED", draft + continuationSuffix(draft, segment.toString()), false)
                        emit(event)
                    }
                    is ProviderEvent.Usage -> {
                        if (event.advisoryRole != null) {
                            emit(event)
                            return@collect
                        }
                        finishReason = event.finishReason ?: finishReason
                        event.outputTokens?.takeIf { it >= 0 }?.let { outputTokens = it }
                        event.reasoningTokens?.takeIf { it >= 0 }?.let { reasoningTokens = it }
                        event.invocationId?.let(invocationIds::add)
                        emit(event)
                    }
                    is ProviderEvent.RequestConfigured -> {
                        event.effectiveOutputTokens?.takeIf { it > 0 }?.let { effectiveOutputTokens = it }
                        event.serializedOutputTokens?.takeIf { it > 0 }?.let { serializedOutputTokens = it }
                        emit(event)
                    }
                    is ProviderEvent.ThinkingDelta -> {
                        reasoningBytes = (reasoningBytes + event.text.toByteArray(Charsets.UTF_8).size).coerceAtMost(Int.MAX_VALUE.toLong())
                        emit(event)
                    }
                    is ProviderEvent.Failed -> if (failure == null) failure = event
                    ProviderEvent.Completed -> completed = true
                    else -> emit(event)
                }
            }
            segment.append(publicProgress?.finish().orEmpty())
        } catch (error: Exception) {
            withContext(NonCancellable) {
                try {
                    checkpoint(
                        if (error is CancellationException) "CANCELLED" else "INTERRUPTED",
                        draft + continuationSuffix(draft, segment.toString()),
                        calls.isEmpty() && !receivedToolResult && !GatewayOutcomeRecovery.requiresReconciliation(error.message.orEmpty())
                    )
                } catch (storage: Exception) {
                    error.addSuppressed(storage)
                }
            }
            throw error
        }
        return GeneratedSegment(segment.toString(), segmentLineage.lineage, calls, completed, finishReason, failure, receivedToolResult, reasoningBytes, invocationIds.singleOrNull(), outputTokens, reasoningTokens, effectiveOutputTokens, serializedOutputTokens)
    }

    private suspend fun loadCheckpointForRound(replayReceipts: List<ToolHandoffReceipt>): LoadedCheckpoint = checkpointMutex.withLock {
        val saved = readCheckpoint() ?: currentCheckpoint
        if (!providerCheckpointValidated && expectedProviderCheckpoint != null) {
            val resume = kotlinx.coroutines.currentCoroutineContext()[GitHubProviderResumeContext]
            val correlation = JsonObject(
                ProviderRecoveryFailure.checkpointCorrelation(expectedProviderCheckpoint, saved) +
                    ProviderRecoveryFailure.correlation(expectedProviderCheckpoint, resume?.claimId, resume?.fence, recoveryRevision.takeIf(String::isNotBlank))
            )
            if (saved == null || !expectedProviderCheckpoint.matches(saved)) throw ProviderRecoveryFailure("PROVIDER_WAIT_CHECKPOINT_CHANGED", saved?.let(ProviderRecoveryFailure::interruption), correlation)
            val retained = (saved["completed_results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val fingerprints = retained.mapNotNullTo(linkedSetOf()) { (it["invocation_fingerprint"] as? JsonPrimitive)?.contentOrNull } + replayReceipts.map { it.invocationFingerprint }
            val fullJournal = durableProviderJournal()
            val durable = fullJournal ?: durableToolReceipts(fingerprints)
            val reconciledIds = reconciledCallIds()
            val unknown = durable.any { it.requiresReconciliation && it.callId !in reconciledIds }
            val reconciled = providerBoundaryMatches(saved, replayReceipts, durable, fullJournal != null)
            if (unknown || !reconciled) {
                val failure = ProviderRecoveryFailure(
                    if (unknown) "PROVIDER_WAIT_OUTCOME_UNKNOWN" else "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE",
                    ProviderRecoveryFailure.interruption(saved),
                    JsonObject(correlation + ("checkpoint_mismatch_reason" to JsonPrimitive(if (unknown) "TOOL_OUTCOME_UNKNOWN" else GitHubProviderReplayEvidence.unprovenReason(saved, durable))))
                )
                val blocked = failure.block(saved)
                if (!withContext(NonCancellable) { saveRecoveryCheckpoint(saved, blocked) }) {
                    currentCheckpoint = readCheckpoint()
                    throw ProviderRecoveryFailure(
                        "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                        ProviderRecoveryFailure.interruption(saved),
                        JsonObject(correlation + ProviderRecoveryFailure.checkpointCorrelation(expectedProviderCheckpoint, currentCheckpoint, "CHECKPOINT_COMPARE_AND_SET_REJECTED"))
                    )
                }
                currentCheckpoint = blocked
                throw failure
            }
            providerCheckpointValidated = true
        }
        if (saved == null || saved["state"] !in GitHubToolHandoff.states) {
            currentCheckpoint = saved
            LoadedCheckpoint(saved)
        } else {
            val durable = durableToolReceipts(GitHubToolHandoff.pending(saved))
            val updated = if (GitHubToolHandoff.bindingChanged(saved, toolCheckpointBinding)) saved else GitHubToolHandoff.reconcile(saved, replayReceipts + durable, reconciledCallIds())
            if (updated != saved) saveCheckpoint(updated)
            currentCheckpoint = updated
            LoadedCheckpoint(
                updated,
                GitHubHandoffReconciliationEvidence.capture(
                    updated,
                    replayReceipts,
                    durable,
                    toolCheckpointBinding,
                    toolCheckpointEvidenceDigest,
                    toolCheckpointJournalDigest
                )
            )
        }
    }

    private data class LoadedCheckpoint(val checkpoint: JsonObject?, val handoffEvidence: JsonObject? = null)

    /** Replay compaction cannot replace the separately authenticated complete stored-byte boundary. */
    private fun providerBoundaryMatches(checkpoint: JsonObject, replay: List<ToolHandoffReceipt>, durable: List<ToolHandoffReceipt>, completeJournalAvailable: Boolean): Boolean {
        if (replay.size > 1024 ||
            replay.map { it.callId }.distinct().size != replay.size ||
            replay.map { it.invocationFingerprint }.distinct().size != replay.size ||
            durable.any { it.receiptSource != "TOOL_BATCH_CHECKPOINT" }
        ) {
            return false
        }
        if (GitHubProviderReplayEvidence.journalBindingKeys.any { it in checkpoint } && !completeJournalAvailable) return false
        // Temporary sessions can prove the exact protected replay bytes directly.
        // A complete persisted checkpoint always requires the whole journal lookup.
        val actual = if (completeJournalAvailable || durable.isNotEmpty()) durable else replay.map { it.copy(receiptSource = "TOOL_BATCH_CHECKPOINT") }
        if (GitHubProviderReplayEvidence.reconciledJournalDigest(checkpoint, actual) == null) return false
        val byCall = actual.associateBy { it.callId }
        val saved = (checkpoint["completed_results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .associateBy { (it["call_id"] as? JsonPrimitive)?.contentOrNull }
        return replay.all { receipt ->
            val observed = byCall[receipt.callId] ?: return@all false
            GitHubProviderReplayEvidence.replayMatches(receipt, observed, saved[receipt.callId])
        }
    }

    private suspend fun continuationReceiptBoundary(
        previous: JsonObject?,
        current: List<ToolHandoffReceipt>,
        reconciled: Set<String>
    ): ContinuationReceiptBoundary = withContext(Dispatchers.Default) {
        val retained = (previous?.get("completed_results") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .associateByTo(linkedMapOf()) { (it["call_id"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
        current.forEach { receipt ->
            retained[receipt.callId] = receipt.retaining(retained[receipt.callId])
        }
        val settled = (previous?.get("reconciled_call_ids") as? JsonArray).orEmpty()
            .mapNotNullTo(linkedSetOf()) { (it as? JsonPrimitive)?.contentOrNull } + reconciled
        ContinuationReceiptBoundary(JsonArray(retained.values.toList()), settled)
    }

    private suspend fun persistCheckpoint(
        state: String,
        text: String,
        resumable: Boolean,
        pendingCalls: List<ProviderEvent.ToolCall>,
        failure: ProviderEvent.Failed?,
        evidenceDigest: String,
        providerEvidenceDigest: String,
        attempts: Int,
        recoveryProgress: JsonObject,
        receiptBoundary: JsonArray,
        settledCallIds: Set<String>,
        claimContinuation: Boolean,
        pendingApproval: Boolean,
        needsContinuation: Boolean,
        noOutputProgress: JsonObject
    ): JsonObject {
        val waitReceipts = if (state == "WAITING_PROVIDER_LIMIT") {
            try {
                bindWaitReceipts(receiptBoundary)
            } catch (error: ProviderRecoveryFailure) {
                val interruption = failure?.let(ProviderRecoveryFailure::interruptionFrom)
                throw ProviderRecoveryFailure(error.code, error.original ?: interruption, error.correlation)
            }
        } else {
            null
        }
        val interruption = failure?.let(ProviderRecoveryFailure::interruptionFrom)
        val originalInterruption = currentCheckpoint?.let(ProviderRecoveryFailure::interruption) ?: interruption
        val latestInterruption = interruption ?: currentCheckpoint?.let(ProviderRecoveryFailure::latestInterruption)
        val checkpoint = buildJsonObject {
            put("schema", "github.output-checkpoint.v1")
            put("state_scope", "PROVIDER_OUTPUT")
            put("resume_scope", "PROVIDER_OUTPUT")
            put("next_action_scope", "PROVIDER_OUTPUT")
            put("task_acceptance_source", "ENGINEERING_ACCEPTANCE_LEDGER")
            put("task_completion_evaluated", false)
            put("evidence_digest", evidenceDigest)
            if (state == "WAITING_PROVIDER_LIMIT") put("provider_evidence_digest", providerEvidenceDigest)
            put("state", state)
            put("draft", text)
            put("continuations", attempts)
            put("continuation_revision", continuationRevision)
            put("recovery_revision", recoveryRevision)
            recoveryProgress.forEach { (key, value) -> put(key, value) }
            noOutputProgress.forEach { (key, value) -> put(key, value) }
            put("context", checkpointContext)
            put("completed_results", waitReceipts?.completed ?: receiptBoundary)
            currentCheckpoint?.get("rejected_proposals")?.let { put("rejected_proposals", it) }
            waitReceipts?.journalDigest?.let {
                put("tool_journal_complete", true)
                put("tool_journal_receipt_count", waitReceipts.completed.size)
                put("tool_journal_digest", it)
                put("tool_journal_digest_version", GitHubProviderReplayEvidence.JOURNAL_DIGEST_VERSION)
            }
            put("reconciled_call_ids", JsonArray(settledCallIds.sorted().map(::JsonPrimitive)))
            put(
                "resume_kind",
                when {
                    failure?.errorCode.equals("CONVERSATION_CONFLICT", ignoreCase = true) -> "ACTIVE_GATEWAY_JOB"
                    claimContinuation -> "OUTPUT_CONTINUATION"
                    receiptBoundary.isNotEmpty() -> "AFTER_TOOL_RESULTS"
                    else -> "PROVIDER_REQUEST"
                }
            )
            put("resume_allowed", resumable)
            put("tool_actions_replayed", false)
            put("draft_kind", if (text.isBlank()) "NO_VISIBLE_DRAFT" else "UNVERIFIED_VISIBLE_DRAFT")
            put("user_input_required", pendingApproval || failure?.failureDetails?.get("user_input_required") == JsonPrimitive(true))
            originalInterruption?.let { put("original_interruption", it) }
            latestInterruption?.let { put("latest_interruption", it) }
            put(
                "recovery_kind",
                when {
                    state == "RECONCILIATION_REQUIRED" -> "UNKNOWN_REMOTE_OUTCOME"
                    state == "WAITING_PROVIDER_LIMIT" && failure?.failureDetails?.get("dispatch_state") == JsonPrimitive("PRECHECK_REJECTED") -> "LOCAL_PROVIDER_RETRY_REJECTED"
                    state == "WAITING_PROVIDER_LIMIT" && failure?.providerLimit?.knownNotAccepted == true -> "PROVIDER_REQUEST_REJECTED"
                    state == "WAITING_FOR_CONNECTION" || failure?.let(GitHubTaskRecovery::isConnectionUnavailable) == true -> "TRANSPORT_INTERRUPTION"
                    claimContinuation -> "TRUNCATED_OUTPUT_CONTINUATION"
                    receiptBoundary.isNotEmpty() -> "RESUMED_TOOL_LOOP"
                    else -> "PROVIDER_REQUEST"
                }
            )
            if (state == "WAITING_PROVIDER_LIMIT") {
                put("next_action", "WAIT_PROVIDER_DEADLINE")
                failure?.providerLimit?.let { put("provider_retry_at_ms", it.retryAt) }
            }
            if (state == "COMPLETED") put("next_action", "NONE")
            if (pendingApproval) put("blocking_condition", "WAITING_FOR_APPROVAL")
            if (pendingCalls.isNotEmpty()) {
                put("pending_calls", JsonArray(pendingCalls.map { JsonPrimitive(callDigest(it)) }))
                put("handoff_continuation", needsContinuation)
            }
            failure?.let {
                it.errorCode?.let { code -> put("failure_code", code) }
                it.failureDetails?.let { details -> put("failure_details", details) }
                (it.failureDetails?.get("next_action") ?: it.failureDetails?.get("recovery_action"))?.let { action -> put("next_action", action) }
            }
        }
        saveCheckpoint(checkpoint)
        currentCheckpoint = checkpoint
        return checkpoint
    }

    /** The wait binds the complete journal; provider replay may have omitted automatic pages. */
    private suspend fun bindWaitReceipts(boundary: JsonArray): WaitReceiptBoundary {
        durableProviderJournal()?.let { durable ->
            val digest = GitHubProviderReplayEvidence.journalDigest(durable)
            val byCall = durable.associateBy { it.callId }
            val matches = digest != null &&
                durable.all { it.receiptSource == "TOOL_BATCH_CHECKPOINT" } &&
                boundary.all { element ->
                    val saved = element as? JsonObject ?: return@all false
                    val actual = byCall[(saved["call_id"] as? JsonPrimitive)?.contentOrNull] ?: return@all false
                    val storedProjection = if (saved["projection_hash_scope"] == JsonPrimitive("PERSISTED_JOURNAL_PROJECTION_UTF8")) {
                        saved["projection_sha256"]
                    } else {
                        saved["journal_projection_sha256"]
                    }
                    val storedSemantics = saved["result_semantics_sha256"].takeIf { saved["result_semantics_hash_scope"] == JsonPrimitive(ToolHandoffReceipt.PERSISTED_SEMANTICS) }
                    saved["invocation_fingerprint"] == JsonPrimitive(actual.invocationFingerprint) &&
                        saved["dispatched"] == JsonPrimitive(actual.dispatched) &&
                        saved["error_code"] == actual.errorCode?.let(::JsonPrimitive) &&
                        saved["requires_reconciliation"] == JsonPrimitive(false) &&
                        (saved["source_result_sha256"] == null || saved["source_result_sha256"] == actual.sourceResultSha256?.let(::JsonPrimitive)) &&
                        (storedProjection == null || storedProjection == JsonPrimitive(actual.projectionSha256)) &&
                        (storedSemantics == null || storedSemantics == actual.resultSemanticsSha256?.let(::JsonPrimitive))
                }
            ProviderRecoveryFailure.require(
                matches,
                "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                buildJsonObject {
                    put("checkpoint_validation_stage", "TOOL_JOURNAL")
                    put("checkpoint_mismatch_reason", "TOOL_RECEIPTS_CHANGED")
                    put("settled_tool_count", durable.size)
                }
            )
            val completed = JsonArray(
                durable.map { receipt ->
                    JsonObject(receipt.json() + ("projection_hash_scope" to JsonPrimitive("PERSISTED_JOURNAL_PROJECTION_UTF8")))
                }
            )
            return WaitReceiptBoundary(completed, requireNotNull(digest))
        }
        val missing = boundary.filterIsInstance<JsonObject>().filter { it["source_result_sha256"] == null }
        if (missing.isEmpty()) return WaitReceiptBoundary(boundary)
        val fingerprints = missing.mapNotNullTo(mutableSetOf()) { (it["invocation_fingerprint"] as? JsonPrimitive)?.contentOrNull }
        val journal = durableToolReceipts(fingerprints).associateBy { it.callId }
        val completed = JsonArray(
            boundary.map { row ->
                val saved = row as? JsonObject ?: return@map row
                if (saved["source_result_sha256"] != null) return@map row
                val durable = journal[(saved["call_id"] as? JsonPrimitive)?.contentOrNull] ?: return@map row
                val source = durable.sourceResultSha256 ?: return@map row
                if (durable.receiptSource != "TOOL_BATCH_CHECKPOINT" ||
                    durable.requiresReconciliation ||
                    saved["invocation_fingerprint"] != JsonPrimitive(durable.invocationFingerprint) ||
                    saved["dispatched"] != JsonPrimitive(durable.dispatched) ||
                    saved["error_code"] != durable.errorCode?.let(::JsonPrimitive) ||
                    saved["requires_reconciliation"] != JsonPrimitive(false)
                ) {
                    return@map row
                }
                val storedProjection = if (saved["projection_hash_scope"] == JsonPrimitive("PERSISTED_JOURNAL_PROJECTION_UTF8")) saved["projection_sha256"] else saved["journal_projection_sha256"]
                val storedSemantics = saved["result_semantics_sha256"].takeIf { saved["result_semantics_hash_scope"] == JsonPrimitive(ToolHandoffReceipt.PERSISTED_SEMANTICS) }
                ProviderRecoveryFailure.require(
                    (storedProjection == null || storedProjection == JsonPrimitive(durable.projectionSha256)) &&
                        (storedSemantics == null || storedSemantics == durable.resultSemanticsSha256?.let(::JsonPrimitive)),
                    "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                    buildJsonObject {
                        put("checkpoint_validation_stage", "TOOL_JOURNAL")
                        put("checkpoint_mismatch_reason", "TOOL_JOURNAL_CHANGED")
                    }
                )
                // The provider's projection still has its own hash. Only the journal
                // identifies the original payload, which may have been compacted.
                JsonObject(
                    saved + mapOf(
                        "source_hash_available" to JsonPrimitive(true),
                        "source_result_sha256" to JsonPrimitive(source),
                        "journal_projection_sha256" to JsonPrimitive(durable.projectionSha256),
                        "journal_projection_scope" to JsonPrimitive("PERSISTED_JOURNAL_PROJECTION_UTF8")
                    ) + durable.resultSemanticsSha256?.let {
                        mapOf("result_semantics_sha256" to JsonPrimitive(it), "result_semantics_hash_scope" to JsonPrimitive(ToolHandoffReceipt.PERSISTED_SEMANTICS))
                    }.orEmpty()
                )
            }
        )
        return WaitReceiptBoundary(completed)
    }

    private data class WaitReceiptBoundary(val completed: JsonArray, val journalDigest: String? = null)

    /** Hashing raw retained evidence is CPU work and must not run on the UI collector. */
    private suspend fun continuationEvidenceDigests(exchanges: List<AgentToolExchange>): ContinuationEvidenceDigests = withContext(Dispatchers.Default) {
        val full = GitHubEvidenceBook.digest(
            exchanges.joinToString("\n") { exchange ->
                exchange.calls.joinToString { "${it.callId}:${it.name}:${it.arguments}" } + "\n" + exchange.results.joinToString { "${it.callId}:${it.isError}:${it.dispatched}:${it.content}" }
            }
        )
        val receipts = GitHubProviderReplayEvidence.receipts(exchanges)
        val provider = GitHubProviderReplayEvidence.digest(receipts)
        ContinuationEvidenceDigests(full, provider, receipts)
    }

    // Reconciliation above considers both replay and durable receipts. Rechecking
    // replay alone here would let stale success override an unknown durable effect.
    private fun handoffResolved(checkpoint: JsonObject): Boolean =
        checkpoint["state"] == JsonPrimitive("TOOL_RESULTS_READY") &&
            (checkpoint["pending_calls"] as? JsonArray)?.isEmpty() == true

    // Newly emitted provider calls have not crossed the runner's trusted routing
    // boundary. Hash their original fields; a provider-supplied fingerprint cannot
    // select the receipt identity that survives authorized aliasing and compaction.
    private fun callDigest(call: ProviderEvent.ToolCall): String = GitHubEvidenceBook.digest("${call.callId}:${call.name}:${call.arguments}")

    private data class GeneratedSegment(
        val text: String,
        val lineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage,
        val calls: List<ProviderEvent.ToolCall>,
        val completed: Boolean,
        val finishReason: String?,
        val failure: ProviderEvent.Failed?,
        val receivedToolResult: Boolean,
        val reasoningBytes: Long,
        val invocationId: String?,
        val outputTokens: Int?,
        val reasoningTokens: Int?,
        val effectiveOutputTokens: Int?,
        val serializedOutputTokens: Int?
    )

    private data class ContinuationEvidenceDigests(
        val full: String,
        val provider: String,
        val receipts: List<ToolHandoffReceipt>
    )

    private data class ContinuationReceiptBoundary(
        val completed: JsonArray,
        val settledCallIds: Set<String>
    )

    private companion object {
        const val CHECKPOINT_CHARACTER_INTERVAL = 4096
    }
}
