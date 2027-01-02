package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import dev.chungjungsoo.gptmobile.data.github.githubReadFacade
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One budget per user turn, shared by every bound tool, including the native engine bridge. */
class ToolExecutionBudget(
    private val limits: AgentRunLimits,
    private val evidenceBytesPerResult: Int? = null,
    private val statistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository? = null,
    private val statisticsProfile: String = "",
    private val statisticsRoot: String = "",
    private val combined: CombinedExecutionContext? = null,
    private val combinedBudgets: CombinedTurnBudgetStore? = null,
    private val failureMessage: (Exception) -> String = { "Tool execution failed. Check the connection diagnostics before repeating an action." },
    initialCalls: Int = 0,
    private val durableCalls: ToolCallBudgetCheckpoint? = null,
    studioAnswer: String? = null
) {
    private val studioLookup = studioAnswer?.let { StudioLookup.forRequest(it, limits.researchAcquisition) }
    internal val metadataBudget = ToolMetadataBudget(limits.maxMetadataRequests, limits.runTimeoutMillis, durableCalls)
    private val invalidatedAuthority = AtomicReference<AgentToolResult?>(null)
    private val terminalToolFailures = java.util.concurrent.ConcurrentHashMap<String, String>()
    private data class AuthorizationCause(val callId: String, val revisionHash: String?)
    private val authorizationCauses = java.util.concurrent.ConcurrentHashMap<String, AuthorizationCause>()
    private val sourceToolsBound = java.util.concurrent.atomic.AtomicBoolean()
    private val unknownOutcomes = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()
    private val calls = AtomicInteger(initialCalls.coerceAtLeast(0))
    private val attempts = AtomicInteger()
    private val invocationIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val failures = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val staleInventories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Only remember the rejected read identity. Neither the remote response nor
    // a replacement head is authority for another request or a mutation.
    private fun inventoryKey(definition: AgentToolDefinition, arguments: JsonObject): String? {
        val name = definition.name
        if (name.githubOperationFamily() != "github_pr" ||
            arguments["action"] != JsonPrimitive("context") ||
            arguments["review_inventory"] != JsonPrimitive(true) ||
            "view_cursor" in arguments
        ) {
            return null
        }
        val head = GitHubInventoryQuery.commitSha(arguments["expected_head_sha"]) ?: return null
        val base = GitHubInventoryQuery.commitSha(arguments["expected_base_sha"]) ?: return null
        // Native calls may inherit both selectors from their selected workspace.
        // Never complete a partial selector or let an explicit foreign read inherit it.
        val repository = if ("owner" !in arguments && "repo" !in arguments) {
            definition.githubSelectedRepository ?: return null
        } else {
            fun part(key: String) = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val owner = part("owner") ?: return null
            val repo = part("repo") ?: return null
            "$owner/$repo"
        }
        if (repository.count { it == '/' } != 1 || repository.split('/').any { it.isBlank() }) return null
        val pull = (arguments["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val identity = buildJsonObject {
            put("tool", name.githubReadFacade())
            put("repository", repository.lowercase(java.util.Locale.ROOT))
            put("pull_number", pull)
            put("head", head)
            put("base", base)
        }
        return dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(identity)
    }

    private val argumentRepairs = ToolArgumentRepairBudget()
    private val semanticArgumentRejections = java.util.concurrent.ConcurrentHashMap<String, AgentToolResult>()
    private val completed = AtomicInteger()
    private val outputAdmissionLock = Any()
    private var outputAdmissionClosed = false
    private val outputByteLimit = AtomicInteger(limits.maxToolOutputBytes)
    private val remainingBytes = AtomicInteger(limits.maxToolOutputBytes)
    private val permits = Semaphore(limits.maxConcurrentTools.coerceAtLeast(1))
    private val executionLimit = ToolBudgetPolicy.executionLimit(limits)
    private val taskIntent by lazy {
        limits.githubTaskRequest?.takeIf { limits.githubTask }?.let(dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntent::compile)
    }

    // A requested change is not yet staged work. The verified session restores
    // observed proof/cleanup obligations before admitting reads on each turn.
    private data class VerificationAllocation(val proof: Int, val cleanup: Int)
    private val verificationAllocation = AtomicReference(VerificationAllocation(0, 0))
    private val combinedMode = combined != null || limits.combined != null

    internal fun restoreArgumentRepairs(receipts: Iterable<JsonObject>) = argumentRepairs.restore(receipts)

    // Retained acquisition and model replay have different lifetimes. A finite
    // per-request excerpt allowance must not be consumed for the entire run by
    // its first few searches/pages. Call ceilings, bounded observations and the
    // provider's replay/context admission remain independent limits. Ordinary
    // tools retain cumulative accounting; bound source tools get their own projection.
    private val separateResultAllowance: Boolean
        get() = limits.researchAcquisition ||
            combinedMode ||
            limits.githubTask &&
            outputByteLimit.get() > 0

    private val independentResultCapacity: Boolean
        get() = separateResultAllowance || sourceToolsBound.get() && outputByteLimit.get() > 0

    /** Only adjusts the stage allocation; every call still spends the same durable total allowance. */
    fun updateVerificationBudget(pendingCriteria: Int, cleanupReserve: Int) {
        if (limits.githubTask) {
            verificationAllocation.set(
                VerificationAllocation(
                    dev.chungjungsoo.gptmobile.data.github.GitHubChecklistBudget.ordinaryVerificationReserve(executionLimit, pendingCriteria),
                    cleanupReserve.coerceIn(0, executionLimit.coerceAtLeast(0))
                )
            )
        }
    }

    fun usedCalls(): Int = calls.get()

    fun remainingCalls(): Int? = when {
        // GitHub continuation treats null as an unavailable admission observation.
        // Its accepted unlimited policy is known, and must retain the same sentinel
        // used by the runner instead of silently becoming an exhausted task.
        limits.githubTask && executionLimit == Int.MAX_VALUE -> ToolBudgetPolicy.remainingAllowance(executionLimit, calls.get())
        limits.researchAcquisition && !combinedMode || executionLimit == Int.MAX_VALUE -> null
        else -> (executionLimit - calls.get()).coerceAtLeast(0)
    }

    fun canExecute(): Boolean = (independentResultCapacity || remainingBytes.get() > 0) && !callBudgetIsExhausted()
    fun remainingOutputBytes(): Int = if (independentResultCapacity) outputByteLimit.get().coerceAtLeast(0) else remainingBytes.get().coerceAtLeast(0)

    /** One read-only observation for admission and its receipt; never reserves or renews work. */
    data class Snapshot(
        val canExecute: Boolean,
        val remainingOutputBytes: Int,
        val callsUsed: Int,
        val callsLimit: Int?,
        val callsConfigured: Int?,
        val callsReserved: Int?,
        val resultBytesUsed: Int?,
        val resultBytesLimit: Int?
    ) {
        fun attach(result: AgentToolResult): AgentToolResult = result.copy(
            toolCallBudgetUsed = callsUsed,
            toolCallBudgetLimit = callsLimit,
            toolCallBudgetConfigured = callsConfigured,
            toolCallBudgetReserved = callsReserved,
            toolResultBudgetUsedBytes = resultBytesUsed,
            toolResultBudgetLimitBytes = resultBytesLimit,
            executionReceipt = result.executionReceipt?.let { receipt ->
                val outcome = ObservedExecutionOutcome.fromJson(receipt[ObservedExecutionOutcome.FIELD] as? JsonObject)
                if (!outcome.supported) receipt else JsonObject(receipt + (ObservedExecutionOutcome.FIELD to outcome.copy(callsUsed = callsUsed, callsLimit = callsLimit, outputBytesUsed = resultBytesUsed, outputBytesLimit = resultBytesLimit).toJson()))
            }
        )
    }

    fun snapshot(): Snapshot = snapshot(independentResultCapacity)

    private fun snapshot(independentResults: Boolean): Snapshot = synchronized(outputAdmissionLock) {
        val usedCalls = calls.get()
        val outputLimit = outputByteLimit.get()
        val remaining = remainingBytes.get()
        val configuredCalls = limits.maxToolCalls.takeUnless { limits.researchAcquisition && !combinedMode || it == Int.MAX_VALUE }
        val callLimit = executionLimit.takeUnless { limits.researchAcquisition && !combinedMode || it == Int.MAX_VALUE }
        val resultByteLimit = outputLimit.takeUnless { independentResults || it == Int.MAX_VALUE }
        Snapshot(
            canExecute = (independentResults || remaining > 0) && (callLimit == null || usedCalls < callLimit),
            remainingOutputBytes = (if (independentResults) outputLimit else remaining).coerceAtLeast(0),
            callsUsed = usedCalls,
            callsLimit = callLimit,
            callsConfigured = configuredCalls,
            callsReserved = configuredCalls?.let { limits.finalResponseToolCallReserve.coerceAtLeast(0) },
            resultBytesUsed = resultByteLimit?.let { limit -> (limit.toLong() - remaining.toLong()).coerceIn(0L, limit.toLong()).toInt() },
            resultBytesLimit = resultByteLimit
        )
    }

    /** Fund a newly admitted tool from its replanned context before any execution attempt. */
    internal fun admitPlannedOutputAllowance(maxBytes: Int): Boolean = synchronized(outputAdmissionLock) {
        if (maxBytes <= 0 || limits.maxToolOutputBytes != 0 || outputAdmissionClosed || separateResultAllowance || limits.githubTask) {
            false
        } else {
            // Keep this budget's identity, spent calls, authority failures and bound tools.
            // Closing admission here prevents repeated plans from replenishing consumed bytes.
            outputAdmissionClosed = true
            outputByteLimit.set(maxBytes)
            remainingBytes.set(maxBytes)
            true
        }
    }

    fun bind(
        tool: AgentTool,
        onFinished: suspend (String, Boolean) -> Unit = { _, _ -> },
        statisticsIdentity: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity.of(tool.definition.name),
        authorize: suspend (String, JsonObject) -> Boolean = { _, _ -> true }
    ): AgentTool = bindPrepared(tool.withChildBudget { child -> bind(child) }, onFinished, statisticsIdentity, authorize)

    internal fun bindPresented(tool: AgentTool, presented: AgentToolDefinition): AgentTool {
        require(presented.name == tool.definition.name)
        return bindPrepared(tool.withChildBudget { child -> bind(child) }, definitionOverride = presented)
    }

    private fun bindPrepared(
        tool: AgentTool,
        onFinished: suspend (String, Boolean) -> Unit = { _, _ -> },
        statisticsIdentity: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity.of(tool.definition.name),
        authorize: suspend (String, JsonObject) -> Boolean = { _, _ -> true },
        definitionOverride: AgentToolDefinition? = null
    ): AgentTool = BoundTool(tool, onFinished, statisticsIdentity, authorize, definitionOverride)

    private inner class BoundTool(
        private val tool: AgentTool,
        private val onFinished: suspend (String, Boolean) -> Unit,
        private val statisticsIdentity: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity,
        private val authorize: suspend (String, JsonObject) -> Boolean,
        definitionOverride: AgentToolDefinition?
    ) : PreparableAgentTool,
        OwnedAgentTool,
        ApprovedReadOnlyAgentTool,
        TrustedToolOperation,
        ProgressiveCatalogCarrier {
        private val sourceProjection = tool.definition.capabilities.any { it == AgentToolCapability.WEB_SEARCH || it == AgentToolCapability.PAGE_READER }
        private val independentResults: Boolean
            get() = this@ToolExecutionBudget.separateResultAllowance || sourceProjection && outputByteLimit.get() > 0

        init {
            dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport.inherit(this, tool)
            if (sourceProjection) sourceToolsBound.set(true)
        }

        private fun toolOutputBytes(): Int = (if (independentResults) outputByteLimit.get() else remainingBytes.get()).coerceAtLeast(0)
        private fun withBudgetState(result: AgentToolResult): AgentToolResult = snapshot(independentResults).attach(result)
        private suspend fun bounded(
            result: AgentToolResult,
            preserveSuccessfulHandoff: Boolean = false,
            shareSourceBudget: Boolean = false,
            observationLimitBytes: Int = 64 * 1024,
            compactCheckPage: Boolean = false,
            compactCiPage: Boolean = false
        ): AgentToolResult = this@ToolExecutionBudget.bounded(result, preserveSuccessfulHandoff, shareSourceBudget, observationLimitBytes, compactCheckPage, compactCiPage, independentResults)

        /** The authority change that refused a call can also refuse its result-byte checkpoint. */
        private suspend fun boundedRefusal(result: AgentToolResult): AgentToolResult = try {
            bounded(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            withBudgetState(result)
        }

        private fun checkpointRefusal(callId: String, error: Exception): AgentToolResult = authorityPrecheck(callId, definition.name, error)
            ?: ToolResultEnvelope.error(callId, "BUDGET_CHECKPOINT_UNAVAILABLE", "The durable tool allowance could not be saved. No action was dispatched; restore its checkpoint before resuming.")

        override val definition = definitionOverride ?: tool.definition
        override val progressiveCatalog get() = tool.argumentCatalog()
        override val searchValidationOwner get() = tool.searchValidationOwner
        override val ordinaryResultAllowanceSpent: Boolean
            get() = !independentResults && outputByteLimit.get() > 0 && remainingBytes.get() <= 0
        override val hasIndependentSourceAllowance: Boolean
            get() = sourceProjection &&
                independentResults &&
                outputByteLimit.get() >= MINIMUM_SOURCE_RESULT_BYTES &&
                !callBudgetIsExhausted() &&
                !terminalToolFailures.containsKey(definition.name)
        override val approvedReadOnly = (tool as? ApprovedReadOnlyAgentTool)?.approvedReadOnly == true
        override val operationEffect = ToolOperationEffects.of(tool)
        override val managesExecutionBudget = true
        override val coordinatesChildWork = tool.coordinatesChildWork
        override val executionOwner = (tool as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = prepareExecution(callId, arguments).invoke()

        override suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult {
            val submittedArguments = arguments
            synchronized(outputAdmissionLock) { outputAdmissionClosed = true }
            fun failure(message: String) = ToolResultEnvelope.error(callId, "BUDGET_EXHAUSTED", message)
            AgentContractValidation.admission(definition, callId)?.let { rejected -> return { withBudgetState(rejected) } }
            val inherited = currentCoroutineContext()[CombinedToolDispatchScope]
            val activeRole = inherited?.context ?: currentCoroutineContext()[CombinedRunScope]?.context
            val boundContext = combined ?: limits.combined
            require(activeRole == null || boundContext == null || activeRole.rootBudgetId == boundContext.rootBudgetId) { "A tool cannot move between accepted Combined turns." }
            val executionContext = activeRole ?: boundContext
            val physicalIdentity = "$executionOwner:$callId"
            val alreadyBudgeted = inherited?.context?.rootBudgetId == executionContext?.rootBudgetId && inherited?.identity == physicalIdentity
            val observedLimit = if (executionContext == null) limits.maxObservedToolCalls.coerceIn(1, 1024) else limits.maxObservedToolCalls.coerceAtLeast(0)
            if ((!limits.researchAcquisition && !alreadyBudgeted && attempts.incrementAndGet() > observedLimit) || callId.length > 256 || boundedJsonBytes(arguments, 16 * 1024) > 16 * 1024) {
                return { withBudgetState(ToolResultEnvelope.error(callId.take(256), "TOOL_BATCH_OVERSIZE", "Observed tool attempt or argument limit reached. No action dispatched.")) }
            }
            val invocation = "$executionOwner:${tool.definition.name}:$callId"
            if (!invocationIds.add(invocation)) return { withBudgetState(ToolResultEnvelope.error(callId, "DUPLICATE_INVOCATION", "This invocation ID was already admitted. No action repeated.")) }
            // Native callbacks and restored calls reach this validator before the
            // operation tool. Normalize safe reads before both schema admission
            // and authorization; keep the original invocation in its journal.
            val arguments = GitHubRecoveryCalls.repairSourceRead(
                ProviderEvent.ToolCall(callId, definition.name, tool.argumentCatalog()?.canonicalArguments(arguments) ?: arguments),
                tool
            ).arguments.let { ToolArgumentNormalization.declaredScalars(it, tool.definition) }
            val signature = "$executionOwner:${tool.definition.name}:" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(arguments)
            val replayableRead = ToolReplaySafety.isReplayableRead(tool.definition.name, arguments, tool) ||
                AgentToolCapability.USER_DECISION in tool.definition.capabilities
            unknownOutcomes[signature]?.let { original -> return { withBudgetState(ToolReconciliationEvidence.blocked(callId, original)) } }
            invalidatedAuthority.get()?.let { prior -> return { withBudgetState(ToolFailureMetadata.authorityBlocked(callId, definition.name, prior)) } }
            if ((failures[signature]?.get() ?: 0) >= 2) return { withBudgetState(ToolResultEnvelope.error(callId, "REPEATED_FAILURE", "An unchanged call failed twice. Stop repeating it; use retained evidence or correct the request.")) }
            val (validatedDefinition, invalid) = ToolArgumentValidator.admission(arguments, definition, tool.definition)
            val contractRound = currentCoroutineContext()[ToolContractRound]
            val contractWire = currentCoroutineContext()[ToolContractInvocation]?.evidence(callId, definition.name)
            val permissionRevision = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.let {
                it.authority?.permissionRevision ?: it.revision
            }
            val contractIdentity = ToolContractIdentity(
                callId,
                tool.definition,
                contractRound?.definition(definition.name) ?: definition.takeIf { contractRound == null },
                validatedDefinition,
                tool.definition,
                submittedArguments,
                arguments,
                ToolContractIdentity.presentation(contractRound, contractWire),
                contractWire
            )
            fun permissionRejected(code: String, message: String) = withBudgetState(
                contractIdentity.attach(
                    authorizationEvidence(
                        ToolResultEnvelope.error(callId, code, message).copy(
                            executionReceipt = buildJsonObject {
                                put("failed_stage", "tool_precheck")
                                put("failure_origin", "APPLICATION")
                                put("recovery_action", "REVIEW_AUTHORIZATION")
                                put("dispatched", false)
                                put("retryable", false)
                                put("requires_reconciliation", false)
                            }
                        ),
                        tool.definition.name,
                        permissionRevision
                    )
                )
            )
            terminalToolFailures[tool.definition.name]?.let { code ->
                return { permissionRejected(code, "This tool's permission or authentication failed earlier in this turn. Review its grants or credentials before starting a new turn; changing arguments will not retry it.") }
            }
            fun sourceOutputPreflight(): AgentToolResult? {
                if (tool.definition.capabilities.none { it == AgentToolCapability.WEB_SEARCH || it == AgentToolCapability.PAGE_READER }) return null
                val available = toolOutputBytes()
                if (available >= MINIMUM_SOURCE_RESULT_BYTES) return null
                val message = "Source read paused: $available tool-result bytes remain; at least $MINIMUM_SOURCE_RESULT_BYTES are needed for useful evidence. " +
                    "Use the retained sources for the answer. More tool calls alone cannot increase the result-byte allowance."
                return withBudgetState(
                    contractIdentity.attach(
                        ToolResultEnvelope.error(callId, "RESULT_BYTE_PREFLIGHT", message).copy(
                            outputBudgetExhausted = true,
                            traceContent = ToolResultContent.Text(message),
                            executionReceipt = buildJsonObject {
                                put("failed_stage", "tool_precheck")
                                put("reason_code", "BUDGET_EXHAUSTED")
                                put("phase", "PRECHECK_REJECTED")
                                put("dispatched", false)
                                put("retryable", false)
                                put("requires_reconciliation", false)
                            }
                        ),
                        executed = false
                    )
                )
            }
            if (invalid.isNotEmpty()) {
                val repairs = currentCoroutineContext()[ToolArgumentRepairScope]?.budget ?: argumentRepairs
                if (repairs !== argumentRepairs) repairs.restore(argumentRepairs.snapshot())
                val rejected = repairs.rejection(callId, validatedDefinition, arguments, invalid, searchValidationOwner = tool.searchValidationOwner, catalog = tool.argumentCatalog())
                argumentRepairs.restore(listOfNotNull(rejected.executionReceipt))
                return { withBudgetState(contractIdentity.attach(rejected, executed = false)) }
            }
            taskIntent?.let { intent ->
                val retainedTargets = tool is dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool ||
                    (tool as? dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool)?.supportsRetainedIntentTargets == true
                dev.chungjungsoo.gptmobile.data.github.GitHubIntentAdmission.rejection(intent, definition.name, arguments, deferRetainedTargets = retainedTargets)?.let { code ->
                    val rejected = ToolResultEnvelope.error(callId, code, "The original task restricts this operation. Its accepted wording, conditions and unfinished requirements remain in the task contract.").copy(
                        executionReceipt = buildJsonObject {
                            put("failed_stage", "task_intent_admission")
                            put("reason_code", code)
                            put("dispatched", false)
                            put("retryable", false)
                            put("requires_reconciliation", false)
                            put("intent_source_sha256", intent.getValue("source_sha256"))
                        }
                    )
                    return { withBudgetState(contractIdentity.attach(rejected, executed = false)) }
                }
            }
            if (staleInventories.isNotEmpty() && inventoryKey(tool.definition, arguments)?.let(staleInventories::contains) == true) {
                val stale = ToolResultEnvelope.error(
                    callId,
                    "EVIDENCE_REVISION_MISMATCH",
                    "This PR revision pair was already rejected. Refresh PR metadata without review_inventory, then check the accepted branch and revision before resuming."
                ).copy(
                    executionReceipt = buildJsonObject {
                        put("failed_stage", "tool_precheck")
                        put("reason_code", "EVIDENCE_REVISION_MISMATCH")
                        put("phase", "PRECHECK_REJECTED")
                        put("dispatched", false)
                        put("retry_same_inventory", false)
                        put("next_action", "REFRESH_PR_METADATA")
                        put("requires_reconciliation", false)
                    }
                )
                return { withBudgetState(contractIdentity.attach(stale, executed = false)) }
            }
            semanticArgumentRejections[signature]?.let { previous ->
                return { withBudgetState(previous.copy(callId = callId, sharedResult = true, searchValidationEvidence = null)) }
            }
            // Establish ordinary byte debt before even an independently funded source call spends a durable slot.
            if (!separateResultAllowance) {
                try {
                    restoreResultAllowance()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    return { boundedRefusal(contractIdentity.attach(checkpointRefusal(callId, error))) }
                }
            }
            sourceOutputPreflight()?.let { rejected -> return { rejected } }
            if (!independentResults && remainingBytes.get() <= 0) {
                val message = outputBudgetMessage()
                AppLogRecorder.record(
                    "ToolBudget",
                    "Tool-result byte budget blocked execution · tool=${tool.definition.name} · call=$callId · configuredBytes=${outputByteLimit.get()}",
                    "W"
                )
                return {
                    withBudgetState(
                        failure(message).copy(
                            traceContent = ToolResultContent.Text(message),
                            outputBudgetExhausted = true,
                            outputBudgetScope = ToolOutputBudgetScope.ORDINARY_RESULTS
                        )
                    )
                }
            }
            val family = definition.name.substringBefore("__")
            val properties = definition.inputSchema["properties"] as? JsonObject
            val liveVerification = arguments["verify_live"] == JsonPrimitive(true) && properties?.containsKey("verify_live") == true
            // A query over a retained page also consumes evidence. Only strip
            // the query for budget classification. A query result must never
            // advance the cursor or count as delivery of the underlying page.
            val savedQuery = arguments.size == 2 &&
                arguments["view_query"] is JsonObject &&
                properties?.containsKey("view_query") == true &&
                family in dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews.QUERY_OPERATIONS
            val retainedPageRead = properties?.containsKey("view_cursor") == true &&
                GitHubSavedReadProgress.cursor(if (savedQuery) JsonObject(arguments - "view_query") else arguments) != null
            val inventoryRead = family in setOf("github_repository", "github_issue", "github_pr", "github_ci", "github_release", "github_commit") &&
                (arguments["action"] as? JsonPrimitive)?.content in setOf("list", "search", "branches", "tags", "runs", "jobs", "workflows", "commits", "releases")
            val sourceAcquisition = limits.githubTask && !liveVerification && !retainedPageRead && (family in setOf("github_read", "github_search") || inventoryRead)
            val allocation = verificationAllocation.get()
            val callCeiling = if (limits.githubTask && executionLimit != Int.MAX_VALUE) {
                when {
                    sourceAcquisition -> (executionLimit - allocation.proof - allocation.cleanup).coerceAtLeast(0)
                    liveVerification || retainedPageRead -> (executionLimit - allocation.cleanup).coerceAtLeast(0)
                    else -> executionLimit // Exact cleanup recipes still use the accepted total ceiling.
                }
            } else {
                executionLimit
            }
            if (!alreadyBudgeted && callBudgetIsExhausted()) {
                return { withBudgetState(failure(toolCallBudgetMessage()).copy(toolCallBudgetExhausted = true)) }
            }
            val authorized = try {
                dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope.withAccepted(taskIntent) {
                    authorize(callId, arguments)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected) {
                authorityPrecheck(callId, definition.name, rejected)?.let { return { boundedRefusal(contractIdentity.attach(it)) } }
                if (ToolResultEnvelope.isAuthorizationRejection(rejected.code)) terminalToolFailures[tool.definition.name] = rejected.code
                return { bounded(contractIdentity.attach(authorizationEvidence(authorizationRefusal(callId, rejected), tool.definition.name, permissionRevision))) }
            } catch (error: Exception) {
                authorityPrecheck(callId, definition.name, error)?.let { return { boundedRefusal(contractIdentity.attach(it)) } }
                // An unexpected admission exception is not a failed tool
                // dispatch or proof of invalid model arguments. Fail locally,
                // preserve a content-free exception fingerprint, and retain
                // all tool-call allowance for an explicitly authorized retry.
                val typeHash = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(error.javaClass.name)
                val rejected = ToolResultEnvelope.error(
                    callId,
                    "TOOL_PRECHECK_FAILED",
                    "The tool's authorization precheck could not complete. No tool was dispatched; inspect the selected connection and retry only after the precheck is available."
                ).copy(
                    executionReceipt = buildJsonObject {
                        put("failed_stage", "tool_precheck")
                        put("reason_code", "TOOL_PRECHECK_FAILED")
                        put("precheck_origin", "AUTHORIZATION_CALLBACK")
                        put("exception_type_hashes", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(typeHash))))
                        put("dispatched", false)
                        put("retryable", false)
                        put("requires_reconciliation", false)
                    }
                )
                return { withBudgetState(contractIdentity.attach(rejected)) }
            }
            if (!authorized) {
                terminalToolFailures[tool.definition.name] = "AUTH_REQUIRED"
                return { permissionRejected("AUTH_REQUIRED", "Tool permission was denied or revoked. Review this tool's grants before retrying.") }
            }
            if (!alreadyBudgeted && studioLookup?.admit(tool.definition.name, arguments) == false) {
                return {
                    withBudgetState(
                        ToolResultEnvelope.error(
                            callId,
                            "STUDIO_SOURCE_LIMIT",
                            "This source was already attempted or the short answer has reached its lookup limit. Answer with the available evidence and identify uncertainty."
                        )
                    )
                }
            }
            val acquired = try {
                alreadyBudgeted || tryAcquireCall(enforceResearchLimit = executionContext != null, callLimit = callCeiling)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return { boundedRefusal(contractIdentity.attach(checkpointRefusal(callId, error))) }
            }
            if (!acquired) {
                if (callCeiling < executionLimit && calls.get() < executionLimit) {
                    return {
                        withBudgetState(
                            ToolResultEnvelope.error(
                                callId,
                                "VERIFICATION_RESERVE_REACHED",
                                if (allocation.cleanup > 0 && (liveVerification || retainedPageRead)) {
                                    "Verification reads stopped before spending the required fixture cleanup allowance. Retain the task checkpoint and complete its owned cleanup; no read was dispatched."
                                } else {
                                    "Source acquisition stopped before spending the verification and cleanup allowance. Retain the task checkpoint and verify completed work; no source request was dispatched."
                                }
                            )
                        )
                    }
                }
                val message = toolCallBudgetMessage()
                AppLogRecorder.record(
                    "ToolBudget",
                    "Tool-call limit blocked execution · tool=${tool.definition.name} · call=$callId · used=${calls.get()} · executableLimit=$executionLimit · configured=${limits.maxToolCalls} · reserved=${limits.finalResponseToolCallReserve}",
                    "W"
                )
                return {
                    withBudgetState(
                        failure(message).copy(
                            traceContent = ToolResultContent.Text(message),
                            toolCallBudgetExhausted = true
                        )
                    )
                }
            }
            val prepared = PreparedCall(
                callId, submittedArguments, arguments, signature, replayableRead,
                contractIdentity, validatedDefinition, executionContext, alreadyBudgeted,
                physicalIdentity, permissionRevision, ::sourceOutputPreflight
            )
            return prepared::execute
        }

        /** Each admitted call owns its state; extracted phases keep ART coroutine bodies bounded. */
        private inner class PreparedCall(
            private val callId: String,
            private val submittedArguments: JsonObject,
            private val arguments: JsonObject,
            private val signature: String,
            private val replayableRead: Boolean,
            private val contractIdentity: ToolContractIdentity,
            private val validatedDefinition: AgentToolDefinition,
            private val executionContext: CombinedExecutionContext?,
            private val alreadyBudgeted: Boolean,
            private val physicalIdentity: String,
            private val permissionRevision: String?,
            private val sourceOutputPreflight: () -> AgentToolResult?
        ) {
            private val dispatched = java.util.concurrent.atomic.AtomicBoolean()
            private var success = false
            private var statisticsId: String? = null
            private var startedNanos = 0L
            private var executionOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.UNKNOWN
            private var deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.FAILED
            private var reason: String? = null
            private var shared = false
            private var producer: String? = null
            private var sharedBudget: CombinedTurnBudget? = null
            private var reservationId: String? = null
            private var combinedResult: AgentToolResult? = null
            private var physicalToolStarted = false
            private var assignedWorkId: String? = null
            private var physicalContext = executionContext
            private lateinit var interruptionCall: ProviderEvent.ToolCall
            private var workUnits = 0L
            private lateinit var phoneInterruption: PhoneIndexInterruption

            private fun failure(message: String) = ToolResultEnvelope.error(callId, "BUDGET_EXHAUSTED", message)

            suspend fun execute(): AgentToolResult {
                if (!dispatched.compareAndSet(false, true)) return withBudgetState(ToolResultEnvelope.error(callId, "DUPLICATE_INVOCATION", "This prepared tool call was already dispatched. No action was repeated."))
                interruptionCall = ProviderEvent.ToolCall(callId, tool.definition.name, arguments)
                val samePhysicalOwner = alreadyBudgeted &&
                    currentCoroutineContext()[CombinedToolDispatchScope]?.let {
                        it.identity == physicalIdentity && it.context.rootBudgetId == executionContext?.rootBudgetId
                    } == true
                phoneInterruption = currentCoroutineContext()[PhoneIndexInterruption]
                    ?.reuseFor(interruptionCall, samePhysicalOwner) ?: PhoneIndexInterruption(interruptionCall)
                workUnits = CombinedToolWork.units(arguments)
                try {
                    return prepareDelivery(contractIdentity.attach(selectResult()))
                } catch (cancellation: CancellationException) {
                    recordCancellation(cancellation)
                    throw cancellation
                } catch (error: CombinedBudgetExceeded) {
                    reason = "COMBINED_BUDGET_EXHAUSTED"
                    return contractIdentity.attach(ToolResultEnvelope.error(callId, "COMBINED_BUDGET_EXHAUSTED", "Combined work allowance exhausted: ${error.reason}. Use retained evidence.").copy(combinedWorkBudgetExhausted = true))
                } catch (error: Exception) {
                    return failed(error)
                } finally {
                    finish()
                }
            }

            private suspend fun invokeObserved(): AgentToolResult {
                // Admission and semaphore waiting do not count as uses.
                currentCoroutineContext().ensureActive()
                // A callback prepared before another result arrived must retain
                // that result's explicit debt, including on a trusted read.
                unknownOutcomes[signature]?.let { return ToolReconciliationEvidence.blocked(callId, it) }
                invalidatedAuthority.get()?.let { return ToolFailureMetadata.authorityBlocked(callId, definition.name, it) }
                // A prepared call may have waited behind another invocation.
                // Validate before any physical tool work or shared reservation.
                currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
                if (contractIdentity.changed(tool.definition)) return contractIdentity.rejection()
                if (executionContext != null && !alreadyBudgeted) {
                    val store = combinedBudgets ?: CombinedTurnBudgetStore.installedOrNull()
                        ?: throw CombinedBudgetExceeded("Combined budget store is unavailable; no tool was dispatched.")
                    val budget = store.open(executionContext)
                    if (budget.snapshot().let { it.cancelled || it.closed }) throw CombinedBudgetExceeded("Combined turn is closed; no tool was dispatched.")
                    assignedWorkId = budget.assignEvidenceWork(executionContext, arguments.toString(), CombinedToolWork.isInspection(tool.definition))
                    if (assignedWorkId == null && tool.coordinatesChildWork && AgentToolCapability.WEB_SEARCH !in tool.definition.capabilities && CombinedWorkInventory.urls(arguments.toString()).isEmpty()) {
                        assignedWorkId = budget.assignedContext(executionContext).workItemId
                    }
                    physicalContext = assignedWorkId?.let { executionContext.copy(workItemId = it) } ?: executionContext
                    sharedBudget = budget
                    if (!tool.coordinatesChildWork) {
                        val attemptId = "tool:${executionContext.role}:${executionContext.profileUid}:$statisticsRoot:$physicalIdentity"
                        val effectFingerprint = if (replayableRead || CombinedToolWork.isInspection(tool.definition) || AgentToolCapability.WEB_SEARCH in tool.definition.capabilities) null else combinedDigest(statisticsIdentity.key + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(arguments))
                        when (val admission = budget.reserve(requireNotNull(physicalContext), attemptId, CombinedResourceQuota(toolOperations = workUnits), effectFingerprint = effectFingerprint)) {
                            is CombinedBudgetAdmission.Denied -> return ToolResultEnvelope.error(callId, "COMBINED_BUDGET_EXHAUSTED", "Combined work allowance exhausted: ${admission.reason}. Use retained evidence.").copy(combinedWorkBudgetExhausted = true)
                            is CombinedBudgetAdmission.Granted -> {
                                sharedBudget = budget
                                reservationId = attemptId
                            }
                        }
                    }
                }
                val attributedProfile = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsProfile]?.uid ?: statisticsProfile
                statisticsId = statistics?.begin(statisticsIdentity, attributedProfile, statisticsRoot, executionOwner.name, callId)
                startedNanos = System.nanoTime()
                val recorder = statistics
                val recordedId = statisticsId
                val sharedContext = physicalContext?.let { CombinedToolDispatchScope(it, physicalIdentity) } ?: kotlin.coroutines.EmptyCoroutineContext
                val intentScope = taskIntent?.let { dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope(it, currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope]) } ?: kotlin.coroutines.EmptyCoroutineContext
                val metadataScope = currentCoroutineContext()[ToolMetadataBudgetScope] ?: ToolMetadataBudgetScope(metadataBudget)
                // Let the native page reader settle its health lease before the
                // outer tool watchdog cancels it. Keep any earlier parent deadline.
                val parentReadDeadline = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlDeadline]
                val readDeadline = if (tool.definition.name == "read_url" && limits.toolTimeoutMillis < Long.MAX_VALUE) {
                    if (parentReadDeadline != null && parentReadDeadline.remainingMillis() <= limits.toolTimeoutMillis) {
                        parentReadDeadline
                    } else {
                        dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlDeadline(limits.toolTimeoutMillis)
                    }
                } else {
                    kotlin.coroutines.EmptyCoroutineContext
                }
                val observed = withContext(sharedContext + ToolBudgetScope(this@ToolExecutionBudget) + metadataScope + phoneInterruption + intentScope + readDeadline) {
                    currentCoroutineContext().ensureActive()
                    dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport.requireExecution(tool)
                    physicalToolStarted = true
                    if (recorder != null && recordedId != null) withContext(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsContext(recorder, recordedId, statisticsIdentity.key, attributedProfile, statisticsRoot)) { tool.execute(callId, arguments) } else tool.execute(callId, arguments)
                }
                // A receipt with another call ID cannot establish this call's outcome,
                // even if that unrelated receipt claims it was not dispatched.
                val receipt = contractIdentity.attach(AgentContractValidation.receipt(callId, observed))
                val result = if (arguments != submittedArguments) {
                    ToolArgumentNormalization.retain(receipt, arguments, ToolArgumentNormalization.Kind.SCHEMA_CANONICALIZATION)
                } else {
                    receipt
                }
                combinedResult = result
                // Record before returning the permit or notifying observers: a
                // queued native callback must see the original operation debt.
                recordReconciliation(result)
                recordAuthorityFailure(result)
                currentCoroutineContext()[ToolReceiptObserver]?.observe?.invoke(ProviderEvent.ToolCall(callId, tool.definition.name, submittedArguments), result)
                return result.also { raw ->
                    if (!raw.dispatched) {
                        statistics?.rejectedBeforeDispatch(statisticsId)
                        statisticsId = null
                    }
                    shared = raw.sharedResult
                    producer = raw.statisticsProducerId
                    executionOutcome = when {
                        raw.errorCode in ToolResultEnvelope.unknownOutcomeCodes -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.UNKNOWN
                        raw.isError -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
                        else -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.SUCCESS
                    }
                    reason = if (raw.isError) raw.errorCode ?: "TOOL_ERROR" else null
                }
            }

            private suspend fun selectResult(): AgentToolResult = if (tool.managesExecutionBudget) {
                // Orchestrators own their deadline; their children use this same budget.
                // Holding a permit here would deadlock nested calls at concurrency = 1.
                invokeObserved()
            } else {
                permits.withPermit {
                    if (!independentResults) restoreResultAllowance()
                    sourceOutputPreflight()?.let { return@withPermit it }
                    if (!independentResults && remainingBytes.get() <= 0) {
                        val message = outputBudgetMessage()
                        return@withPermit failure(message).copy(outputBudgetExhausted = true, outputBudgetScope = ToolOutputBudgetScope.ORDINARY_RESULTS, traceContent = ToolResultContent.Text(message))
                    }
                    val remainingToolBytes = toolOutputBytes()
                    withContext(ToolOutputAllowance(sourceExcerptAllowance(remainingToolBytes), remainingToolBytes, githubFirstPage(limits, remainingToolBytes))) {
                        withTimeoutOrNull(if (limits.researchAcquisition) dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts.operationMillis(tool.definition.name, limits.toolTimeoutMillis) else limits.toolTimeoutMillis) { invokeObserved() }
                    }
                        ?: phoneInterruption.close() ?: if (replayableRead
                    ) {
                        ToolResultEnvelope.error(callId, "READ_DEADLINE", "Read deadline reached; completed evidence is retained. Retry this read with a new call ID or narrow its scope; write actions are never replayed automatically.", dispatched = true)
                    } else {
                        ToolResultEnvelope.error(callId, "TIMEOUT_OUTCOME_UNKNOWN", "Tool timed out after dispatch. Reconcile the outcome before repeating an action.", dispatched = true)
                    }
                }
            }

            private suspend fun prepareDelivery(result: AgentToolResult): AgentToolResult {
                // Retain a prepared contract rejection before any presentation
                // work can fail; it proves that the executor was not invoked.
                combinedResult = result
                if (result.errorCode in ToolResultEnvelope.unknownOutcomeCodes) reason = result.errorCode
                if (result.errorCode in setOf("READ_DEADLINE", PhoneIndexInterruption.CODE)) {
                    combinedResult = result
                    reason = result.errorCode
                    executionOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
                }
                // A queued source read can lose its allowance before physical dispatch.
                // Its bounded control message is not newly acquired evidence.
                if (!result.dispatched && result.isError && result.errorCode == "RESULT_BYTE_PREFLIGHT" && result.outputBudgetExhausted) {
                    return withBudgetState(result)
                }
                val boundedResult = bounded(
                    result,
                    compactCheckPage = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.definition.name) == "github_context" && submittedArguments["action"] == JsonPrimitive("checks"),
                    compactCiPage = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.definition.name) == "github_ci" && submittedArguments["action"] in setOf(JsonPrimitive("runs"), JsonPrimitive("jobs"), JsonPrimitive("workflows"), JsonPrimitive("artifacts")),
                    preserveSuccessfulHandoff = tool.definition.name == DELEGATION_TOOL_NAME,
                    shareSourceBudget = !independentResults &&
                        remainingCalls()?.let { it > 0 } == true &&
                        (tool.definition.name in setOf("read_url", "web_search") || tool.definition.capabilities.any { it == AgentToolCapability.WEB_SEARCH || it == AgentToolCapability.PAGE_READER }),
                    observationLimitBytes = if (tool.definition.name in ACADEMIC_ACQUISITION_TOOLS) 256 * 1024 else 64 * 1024
                ).copy(admissionValidator = ValidatorObservation(callId, definition.name, ToolContractFingerprint.schema(validatedDefinition.inputSchema), dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST))
                val normalizedResult = authorizationEvidence(
                    if (
                        tool.definition.name == DELEGATION_TOOL_NAME &&
                        boundedResult.isError &&
                        boundedResult.hasSuccessfulDelegationMarker()
                    ) {
                        AppLogRecorder.record(
                            "Delegation",
                            "Corrected contradictory execution-budget error after successful delegated handoff · call=$callId",
                            "W"
                        )
                        boundedResult.copy(isError = false)
                    } else {
                        boundedResult
                    },
                    tool.definition.name,
                    permissionRevision
                )
                if (normalizedResult.isError) {
                    val code = normalizedResult.errorCode
                    if (ToolResultEnvelope.isAuthorizationRejection(code)) {
                        terminalToolFailures[tool.definition.name] = requireNotNull(code)
                    } else if (tool.definition.name !in setOf("read_url", "deep_research_read_paper", "firecrawl_scrape", "tavily_extract", "web_fetch_exa") &&
                        Regex("(?i)HTTP\\s*401|status(?:\\s+code)?[\\s:=]+401|invalid api key|authentication failed").containsMatchIn(normalizedResult.content.toString())
                    ) {
                        terminalToolFailures[tool.definition.name] = "AUTH_FAILED"
                    }
                }
                if (normalizedResult.isError && !normalizedResult.dispatched && normalizedResult.errorCode == "INVALID_ARGUMENTS") {
                    synchronized(semanticArgumentRejections) {
                        if (semanticArgumentRejections.size < 128) semanticArgumentRejections.putIfAbsent(signature, normalizedResult)
                    }
                }
                if (normalizedResult.isError && normalizedResult.errorCode == "EVIDENCE_REVISION_MISMATCH" && staleInventories.size < 128) {
                    inventoryKey(tool.definition, arguments)?.let(staleInventories::add)
                }
                recordReconciliation(normalizedResult)
                if (normalizedResult.isError && normalizedResult.dispatched && normalizedResult.errorCode !in setOf("AUTH_REQUIRED", "BUDGET_EXHAUSTED")) failures.computeIfAbsent(signature) { AtomicInteger() }.incrementAndGet()
                deliveryOutcome = if (normalizedResult.outputBudgetExhausted || normalizedResult.content != result.content || (result.retainedContent != null && result.retainedContent != result.content)) dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.TRUNCATED else dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED
                success = !normalizedResult.isError
                val effect = ToolReplaySafety.observedEffect(tool.definition.name, arguments, if (replayableRead) ToolOperationEffect.READ_ONLY else operationEffect)
                return ObservedExecutionOutcome.attach(normalizedResult, effect, executionOwner.name)
            }

            private fun recordReconciliation(result: AgentToolResult) {
                if (ToolReconciliationEvidence.requiresReconciliation(result, replayableRead)) {
                    unknownOutcomes.putIfAbsent(signature, ToolReconciliationEvidence.observation(ProviderEvent.ToolCall(callId, tool.definition.name, arguments), result))
                }
            }

            private suspend fun recordCancellation(cancellation: CancellationException) {
                val stoppedLocalIndex = phoneInterruption.close()
                if (stoppedLocalIndex != null) combinedResult = stoppedLocalIndex
                // A cancelled queue or authority check has no invocation to reconcile.
                if (physicalToolStarted && !replayableRead && stoppedLocalIndex == null) {
                    val interrupted = ToolResultEnvelope.error(callId, "DISPATCH_OUTCOME_UNKNOWN", "Operation interrupted", dispatched = true)
                    unknownOutcomes.putIfAbsent(signature, ToolReconciliationEvidence.observation(interruptionCall, interrupted))
                }
                val cancellationContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.DelegationCancellationContext]
                val origin = if (cancellation is kotlinx.coroutines.TimeoutCancellationException) "OPERATION_DEADLINE" else cancellationContext?.record?.origin?.name ?: "PARENT_CANCELLED"
                reason = "CANCELED_$origin"
                executionOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.CANCELED
                AppLogRecorder.record(
                    "Tool",
                    "TOOL_CANCELED · origin=$origin · rootWorkId=${cancellationContext?.rootWorkId ?: "unknown"} · generationId=${cancellationContext?.generationId ?: "unknown"} · completedCalls=${completed.get()} · outcomeKnown=${stoppedLocalIndex != null} · tool=${tool.definition.name} · call=$callId",
                    "W"
                )
            }

            private suspend fun failed(error: Exception): AgentToolResult {
                if (error is dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected && ToolFailureMetadata.authorityCode(error) == null) {
                    // Ordinary deterministic permission refusals keep their local
                    // rejection contract. Authority invalidation follows the actual
                    // invocation/receipt boundary below, including observer failures.
                    reason = error.code
                    physicalToolStarted = false
                    statistics?.rejectedBeforeDispatch(statisticsId)
                    statisticsId = null
                    if (ToolResultEnvelope.isAuthorizationRejection(error.code)) terminalToolFailures[tool.definition.name] = error.code
                    val result = bounded(contractIdentity.attach(authorizationEvidence(authorizationRefusal(callId, error), tool.definition.name, permissionRevision)))
                    combinedResult = result
                    return result
                }
                if (!physicalToolStarted && combinedResult == null) {
                    authorityPrecheck(callId, definition.name, error)?.let { rejected ->
                        statistics?.rejectedBeforeDispatch(statisticsId)
                        statisticsId = null
                        reason = rejected.errorCode
                        combinedResult = rejected
                        deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED
                        return boundedRefusal(contractIdentity.attach(rejected))
                    }
                    val rejected = contractIdentity.attach(
                        ToolResultEnvelope.error(
                            callId,
                            "TOOL_PRECHECK_FAILED",
                            "The tool's execution precheck could not complete. No tool was dispatched; inspect the retained diagnostics before resuming."
                        ).copy(
                            executionReceipt = JsonObject(
                                ToolExceptionEvidence.fields(error) + buildJsonObject {
                                    put("failed_stage", "tool_precheck")
                                    put("precheck_origin", "PHYSICAL_BOUNDARY")
                                    put("dispatched", false)
                                    put("requires_reconciliation", false)
                                }
                            )
                        )
                    )
                    statistics?.rejectedBeforeDispatch(statisticsId)
                    statisticsId = null
                    reason = rejected.errorCode
                    combinedResult = rejected
                    executionOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
                    deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED
                    return bounded(rejected)
                }
                combinedResult?.let { observed ->
                    ToolFailureMetadata.withAuthorityFailure(observed, error, "delivery")
                        ?: observed.takeIf { !it.dispatched && it.errorCode == "TOOL_CONTRACT_CHANGED" }
                }?.let { retained ->
                    // The observation predates the failed authorization check.
                    // Its completed/unknown outcome must not be overwritten.
                    combinedResult = retained
                    recordAuthorityFailure(retained)
                    recordReconciliation(retained)
                    reason = ToolFailureMetadata.authorityCode(retained) ?: retained.errorCode
                    executionOutcome = when {
                        retained.errorCode in ToolResultEnvelope.unknownOutcomeCodes -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.UNKNOWN
                        retained.isError -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
                        else -> dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.SUCCESS
                    }
                    deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED
                    success = !retained.isError
                    return bounded(contractIdentity.attach(retained))
                }
                val readOnly = replayableRead
                val retryRefused = readOnly && error is dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted
                val retryAllowance = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance.OperationScope]
                // Entering the bound tool does not prove a physical read. Its
                // fresh invocation scope distinguishes a refused claim from an
                // earlier send in this invocation; retained ledger debt alone
                // must not fabricate current dispatch. Without that scope,
                // retain the conservative started-tool outcome.
                val readDispatched = !retryRefused || combinedResult?.dispatched == true || retryAllowance?.hasDispatchIntent != false
                reason = if (retryRefused) {
                    "RETRY_ALLOWANCE_EXHAUSTED"
                } else if (readOnly) {
                    "READ_FAILED"
                } else {
                    "DISPATCH_OUTCOME_UNKNOWN"
                }
                if (readOnly) executionOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
                deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED
                if (readDispatched) {
                    failures.computeIfAbsent(signature) { AtomicInteger() }.incrementAndGet()
                } else {
                    statistics?.rejectedBeforeDispatch(statisticsId)
                    statisticsId = null
                }
                val readGuidance = if (!retryRefused && ToolFailureMetadata.authorityCode(error) == null) " Completed evidence remains available; a bounded read retry may continue." else " Completed evidence remains available."
                val failure = ToolResultEnvelope.error(callId, if (readOnly) ToolFailureMetadata.authorityCode(error) ?: requireNotNull(reason) else "DISPATCH_OUTCOME_UNKNOWN", failureMessage(error) + if (readOnly) readGuidance else " Dispatch outcome is unknown; reconcile before repeating an action.", dispatched = readDispatched)
                val retryReceipt = retryAllowance?.takeIf { retryRefused }?.let { runCatching { it.receipt() }.getOrNull() }
                val failureWithRetry = if (retryReceipt == null) {
                    failure
                } else {
                    failure.copy(
                        executionReceipt = buildJsonObject {
                            put("retry_allowance", retryReceipt)
                            retryReceipt["retry_not_before_ms"]?.let { put("retry_not_before_ms", it) }
                        }
                    )
                }
                val exceptionReceipt = ToolExceptionEvidence.attach(failureWithRetry, error, "tool_execution")
                val observed = ToolFailureMetadata.withAuthorityFailure(exceptionReceipt, error, "tool_execution")?.let {
                    ToolFailureMetadata.receipt(it, definition.name, diagnosticCode = ToolFailureMetadata.authorityCode(error), replaySafe = readOnly)
                } ?: exceptionReceipt
                recordReconciliation(observed)
                recordAuthorityFailure(observed)
                val boundedResult = bounded(contractIdentity.attach(observed))
                if (readOnly) combinedResult = boundedResult
                success = !boundedResult.isError
                return boundedResult
            }

            private suspend fun finish() {
                phoneInterruption.close()
                val receipt = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDeliveryReceipt]
                if (receipt != null && statisticsId != null && statistics != null && deliveryOutcome == dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.DELIVERED) {
                    receipt.pending(statisticsId!!, statistics)
                    deliveryOutcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolDelivery.PENDING
                }
                withContext(NonCancellable) {
                    val budget = sharedBudget
                    val attemptId = reservationId
                    val raw = combinedResult
                    if (budget != null && attemptId != null) {
                        if (!physicalToolStarted || raw != null && !raw.dispatched) {
                            budget.releaseNotDispatched(attemptId)
                        } else if (raw != null && raw.errorCode !in ToolResultEnvelope.unknownOutcomeCodes) {
                            budget.settle(attemptId, CombinedUsage(CombinedResourceQuota(toolOperations = workUnits)))
                        } else {
                            budget.unknown(attemptId, reason ?: "Tool completion unknown; work reservation retained.")
                        }
                    }
                    if (budget != null && raw != null && raw.dispatched && raw.errorCode !in ToolResultEnvelope.unknownOutcomeCodes) {
                        val item = assignedWorkId
                        var madeProgress = false
                        if (!raw.isError && item != null) {
                            if (AgentToolCapability.WEB_SEARCH in tool.definition.capabilities) budget.recordDiscovery(item, raw.content.toString())
                            if (CombinedToolWork.isInspection(tool.definition)) {
                                // Citation links in a returned article were not themselves inspected.
                                // An identifier-based paper read may supply its one canonical URL.
                                val payload = (raw.content as? ToolResultContent.Json)?.value as? kotlinx.serialization.json.JsonObject
                                val status = (payload?.get("retrievalStatus") as? kotlinx.serialization.json.JsonPrimitive)?.content
                                val inspected = if (tool.definition.name == "deep_research_read_paper" && status !in setOf("read", "partially_read")) {
                                    ""
                                } else if (CombinedWorkInventory.urls(arguments.toString()).isNotEmpty()) {
                                    arguments.toString()
                                } else {
                                    (payload?.get("canonicalUrl") as? kotlinx.serialization.json.JsonPrimitive)?.content
                                        ?: (payload?.get("sourceUrl") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                                }
                                madeProgress = budget.recordInspection(item, inspected, executionContext?.workItemId == item)
                            }
                        }
                        budget.completedAcquisitionBatch(madeProgress)
                    }
                    statistics?.complete(
                        statisticsId,
                        executionOutcome,
                        deliveryOutcome,
                        reason,
                        startedNanos.takeIf { it > 0 }?.let { (System.nanoTime() - it) / 1_000_000 },
                        shared,
                        producer
                    )
                    onFinished(callId, success)
                }
            }
        }
    }

    /** Multiple blocked projections describe the same original gate, never new permission. */
    private fun authorizationEvidence(result: AgentToolResult, tool: String, permissionRevision: String?): AgentToolResult {
        if (!result.isError || !ToolResultEnvelope.isAuthorizationRejection(result.errorCode)) return result
        val cause = authorizationCauses.computeIfAbsent(tool) {
            AuthorizationCause(result.callId, permissionRevision?.let(dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore::digest))
        }
        return result.copy(
            executionReceipt = JsonObject(
                result.executionReceipt.orEmpty() + buildJsonObject {
                    put("causal_id", cause.callId)
                    put("causal_provenance", "TOOL_CALL")
                    put("causal_failure_code", requireNotNull(result.errorCode))
                    cause.revisionHash?.let { put("tool_permission_revision_hash", it) }
                }
            )
        )
    }

    private fun authorizationRefusal(callId: String, failure: dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected): AgentToolResult {
        val result = ToolResultEnvelope.error(callId, failure.code, failure.message.orEmpty())
        if (failure !is dev.chungjungsoo.gptmobile.data.permissions.DuplicateToolAction) return result
        return result.copy(
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.duplicate-approval.v1")
                put("call_id", callId)
                put("previous_approval_state", failure.previousState)
                put("failed_stage", "tool_precheck")
            }
        )
    }

    private fun recordAuthorityFailure(result: AgentToolResult) {
        if (ToolFailureMetadata.authorityCode(result) != null) invalidatedAuthority.compareAndSet(null, result)
    }

    private fun authorityPrecheck(callId: String, tool: String, error: Throwable): AgentToolResult? =
        ToolFailureMetadata.authorityPrecheck(callId, tool, error)?.also(::recordAuthorityFailure)

    private suspend fun tryAcquireCall(enforceResearchLimit: Boolean = false, callLimit: Int = executionLimit): Boolean {
        durableCalls?.let { checkpoint ->
            val used = checkpoint.acquire(callLimit) ?: return false
            calls.getAndUpdate { maxOf(it, used) }
            return true
        }
        if (limits.researchAcquisition && !enforceResearchLimit || callLimit == Int.MAX_VALUE) {
            calls.getAndUpdate { if (it == Int.MAX_VALUE) it else it + 1 }
            return true
        }
        while (true) {
            val current = calls.get()
            if (current >= callLimit.coerceAtLeast(0)) return false
            if (calls.compareAndSet(current, current + 1)) return true
        }
    }

    private suspend fun restoreResultAllowance() {
        durableCalls?.remainingResultBytes(outputByteLimit.get())?.let(remainingBytes::set)
    }

    private suspend fun bounded(
        rawResult: AgentToolResult,
        preserveSuccessfulHandoff: Boolean = false,
        shareSourceBudget: Boolean = false,
        observationLimitBytes: Int = 64 * 1024,
        compactCheckPage: Boolean = false,
        compactCiPage: Boolean = false,
        independentResults: Boolean = separateResultAllowance
    ): AgentToolResult {
        val checkpoint = durableCalls.takeUnless { independentResults }
        if (checkpoint == null) return projectBounded(rawResult, preserveSuccessfulHandoff, shareSourceBudget, observationLimitBytes, compactCheckPage, compactCiPage, independentResults)
        return checkpoint.withResultAllowance(outputByteLimit.get()) { available ->
            remainingBytes.set(available)
            val projected = projectBounded(rawResult, preserveSuccessfulHandoff, shareSourceBudget, observationLimitBytes, compactCheckPage, compactCiPage, independentResults = false)
            projected to (available - remainingBytes.get()).coerceAtLeast(0)
        }
    }

    private fun projectBounded(
        rawResult: AgentToolResult,
        preserveSuccessfulHandoff: Boolean = false,
        shareSourceBudget: Boolean = false,
        observationLimitBytes: Int = 64 * 1024,
        compactCheckPage: Boolean = false,
        compactCiPage: Boolean = false,
        independentResults: Boolean = separateResultAllowance
    ): AgentToolResult {
        // Academic acquisition must see the bounded typed page before model compaction.
        // The ordinary 64-KiB envelope replaces large pages with an excerpt wrapper,
        // hiding papers/nextCursor from the coordinator. Keep up to 256 KiB only for
        // these read-only tools; model excerpts, redacted traces and run caps stay bounded.
        // The durable observer has received the original. Only the bounded handoff uses the page projection.
        val original = ((rawResult.retainedContent ?: rawResult.content) as? ToolResultContent.Json)?.value as? JsonObject
        val replayResult = if ((compactCheckPage || compactCiPage) && !rawResult.isError && original != null) {
            val page = if (compactCiPage) dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceProjection.retainedCiPage(original, observationLimitBytes) else dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceProjection.retainedCheckPage(original, observationLimitBytes)
            if (page === original) rawResult else rawResult.copy(retainedContent = ToolResultContent.Json(page))
        } else {
            rawResult
        }
        val result = ToolObservationRetention.bound(replayResult, maxBytes = observationLimitBytes)
        val text = when (val value = result.content) {
            is ToolResultContent.Text -> value.text
            is ToolResultContent.Json -> value.value.toString()
            is ToolResultContent.ResourceLinks -> value.links.joinToString("\n") { it.uri }
        }
        val checkpoint = if (completed.incrementAndGet() % ToolProgressTracker.INTERVAL == 0 && GitHubReplayRecovery.envelope(result.content) == null) {
            "\n\n" + ToolProgressTracker.SUMMARY_INSTRUCTION
        } else {
            ""
        }
        val size = ReplayUtf8.joinedByteCount(text, checkpoint).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        // Reserve atomically before projection; settle only the bytes actually
        // admitted below. Parallel tools cannot overspend the same allowance.
        val resultAllowance = if (shareSourceBudget) {
            // Charge metadata and excerpts together. The reader's body cap alone
            // cannot leave room for another source when the URL envelope is large.
            sourceExcerptAllowance(outputByteLimit.get())
        } else if (evidenceBytesPerResult != null) {
            outputByteLimit.get()
        } else if (preserveSuccessfulHandoff) {
            Int.MAX_VALUE
        } else {
            // The view has already chosen how much of this result the model sees. Cutting it again would
            // leave a page that claims to be complete.
            val githubPage = ((result.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("schema") == JsonPrimitive(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews.SCHEMA)
            minOf(if (githubPage) maxOf(16 * 1024, limits.githubFirstPageBytes + 4 * 1024) else 16 * 1024, outputByteLimit.get())
        }
        val chargedBytes = minOf(size, resultAllowance)
        val sharedAvailable = if (independentResults) outputByteLimit.get().coerceAtLeast(0) else remainingBytes.getAndUpdate { (it.toLong() - chargedBytes).coerceAtLeast(0).toInt() }.coerceAtLeast(0)
        val reservedBytes = if (independentResults) 0 else minOf(sharedAvailable, chargedBytes)
        val handoffReserve = if (
            preserveSuccessfulHandoff &&
            !result.isError &&
            size > sharedAvailable
        ) {
            minOf(DELEGATION_HANDOFF_RESERVE_BYTES, size - sharedAvailable)
        } else {
            0
        }
        val payloadAvailable = (minOf(sharedAvailable, resultAllowance).toLong() + handoffReserve).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val available = minOf(payloadAvailable, evidenceBytesPerResult ?: Int.MAX_VALUE)

        // Delegation is an orchestrator: its nested search/read calls may legitimately
        // consume the shared raw-result budget before the compact final handoff exists.
        // Preserve that compact handoff in a small emergency reserve rather than
        // replacing successful research with a misleading budget error.
        if (handoffReserve > 0) {
            AppLogRecorder.record(
                "ToolBudget",
                "Preserving delegated handoff after nested result budget use · call=${result.callId} · resultBytes=$size · sharedAvailable=$sharedAvailable · reserveBytes=$handoffReserve",
                "W"
            )
        }

        // Control messages are bounded separately: providers reject empty error results,
        // and a zero payload allowance must still let the model finish the turn.
        if (available == 0) {
            val message = outputBudgetMessage()
            val receipt = result.executionReceipt
            val observedRead = !result.isError &&
                result.dispatched &&
                receipt?.get("schema") == JsonPrimitive("github.dispatch.v1") &&
                receipt["phase"] == JsonPrimitive("OBSERVED") &&
                receipt["parent_result_successful"] == JsonPrimitive(true) &&
                receipt["mutation_requests"] == JsonPrimitive(0)
            val summary = if (observedRead) {
                buildJsonObject {
                    put("schema", "github.evidence-summary.v1")
                    put("message", message)
                    put("result_delivery", "WITHHELD_BY_RESULT_BUDGET")
                }
            } else {
                null
            }
            return snapshot(independentResults).attach(
                result.copy(
                    content = summary?.let { ToolResultContent.Json(it) } ?: ToolResultContent.Text(message),
                    retainedContent = result.retainedContent ?: result.content,
                    traceContent = ToolResultContent.Text(message),
                    isError = !observedRead,
                    outputBudgetExhausted = true,
                    outputBudgetScope = if (!result.outputBudgetExhausted && !independentResults) ToolOutputBudgetScope.ORDINARY_RESULTS else result.outputBudgetScope,
                    toolCallBudgetExhausted = result.toolCallBudgetExhausted || callBudgetIsExhausted()
                )
            )
        }
        val checkpointBytes = ReplayUtf8.byteCount(checkpoint).toInt()
        val bounded = if (checkpointBytes <= available) {
            truncateUtf8(text, available - checkpointBytes) + checkpoint
        } else {
            truncateUtf8(text, available)
        }
        val safeText = bounded.ifBlank {
            if (size > available) {
                outputBudgetMessage()
            } else if (result.isError) {
                "Tool failed without error details."
            } else {
                "Tool returned no content."
            }
        }
        val changed = size > available || checkpoint.isNotEmpty() || bounded.isBlank()
        val trace = if (size > available) {
            // Respect tools that deliberately supply a redacted trace; otherwise show
            // the useful search/page excerpt as well as the truncation notice.
            val excerpt = result.traceContent?.let { value ->
                when (value) {
                    is ToolResultContent.Text -> value.text
                    is ToolResultContent.Json -> value.value.toString()
                    is ToolResultContent.ResourceLinks -> value.links.joinToString("\n") { it.uri }
                }
            } ?: safeText
            ToolResultContent.Text(truncateUtf8(excerpt, available) + "\n\n[Result truncated to the run's output budget.]")
        } else {
            result.traceContent
        }
        val projectedContent = if (changed && bounded.isBlank()) {
            // This is the separately bounded nonempty control message, not source evidence.
            ToolResultContent.Text(safeText)
        } else if (changed) {
            val projection = GitHubReplayRecovery.compact(result.content, available / 4) ?: ToolResultEnvelope.compact(result.content, available)
            // Native recovery keeps opaque issued recipes; the final byte cap still applies.
            ToolResultEnvelope.compact(projection, available)
        } else {
            result.content
        }
        val admittedContent = ToolResultEnvelope.withProgressCheckpoint(projectedContent, checkpoint, available)
        // Settle against the same compact representation without rendering a second
        // JSON body, concatenating links or allocating a body-sized UTF-8 array.
        val admittedBytes = when (admittedContent) {
            is ToolResultContent.Text -> ReplayUtf8.byteCount(admittedContent.text)
            is ToolResultContent.Json -> ReplayJsonBytes.countUpTo(admittedContent.value, Int.MAX_VALUE)
            is ToolResultContent.ResourceLinks ->
                admittedContent.links.sumOf { ReplayUtf8.byteCount(it.uri) } + (admittedContent.links.size - 1).coerceAtLeast(0)
        }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val unusedReservation = (reservedBytes - admittedBytes).coerceAtLeast(0)
        if (unusedReservation > 0) remainingBytes.addAndGet(unusedReservation)
        return snapshot(independentResults).attach(
            result.copy(
                content = admittedContent,
                retainedContent = result.retainedContent ?: result.content.takeIf { changed },
                traceContent = trace,
                outputBudgetExhausted = result.outputBudgetExhausted || !independentResults && remainingBytes.get() <= 0,
                outputBudgetScope = if (!result.outputBudgetExhausted && !independentResults) ToolOutputBudgetScope.ORDINARY_RESULTS else result.outputBudgetScope,
                toolCallBudgetExhausted = result.toolCallBudgetExhausted || callBudgetIsExhausted()
            )
        )
    }

    private fun AgentToolResult.hasSuccessfulDelegationMarker(): Boolean =
        (content as? ToolResultContent.Text)?.text?.trimStart()?.let { text ->
            text.startsWith("<!-- delegation:local -->") || text.startsWith("<!-- delegation:remote -->")
        } == true
    private fun callBudgetIsExhausted(): Boolean =
        (!limits.researchAcquisition || combinedMode) && executionLimit != Int.MAX_VALUE && calls.get() >= executionLimit

    private fun toolCallBudgetMessage(): String {
        val reserve = limits.finalResponseToolCallReserve.coerceAtLeast(0)
        val configured = limits.maxToolCalls.coerceAtLeast(0)
        return "Tool-call limit reached: ${calls.get()}/$executionLimit executable calls used " +
            "($configured configured, $reserve reserved for finalization). " +
            "Use the successful results already available; do not repeat completed reads. For remaining work, explicitly adjust Maximum Tool Calls on the active AI profile and continue from retained evidence."
    }

    private fun outputBudgetMessage(): String {
        val configured = outputByteLimit.get().coerceAtLeast(0)
        return "Tool-result byte budget exhausted: $configured/$configured bytes used. " +
            "Summarize the successful results already available. Keep issued saved-result cursors for a later authorized continuation; do not fetch the same remote source again. A further read needs a new allowance for tool-result bytes; increasing the call limit alone cannot admit it."
    }

    private companion object {
        const val MINIMUM_SOURCE_RESULT_BYTES = 256

        // Share an excerpt allowance without sending a source request for unusable scraps.
        /** One result may use at most a quarter of what is left for all of them. */
        private fun githubFirstPage(limits: AgentRunLimits, remainingBytes: Int) = minOf(limits.githubFirstPageBytes, remainingBytes / 4).coerceAtLeast(8 * 1024)

        fun sourceExcerptAllowance(totalBytes: Int) = minOf(totalBytes, 16 * 1024, (totalBytes / 4).coerceAtLeast(256))

        const val DELEGATION_TOOL_NAME = "delegate_to_model"
        const val DELEGATION_HANDOFF_RESERVE_BYTES = 64 * 1024
        val ACADEMIC_ACQUISITION_TOOLS = setOf("deep_research_search_papers", "deep_research_read_paper")
    }
}

internal const val OUTPUT_BUDGET_EXHAUSTED = "Tool-result byte budget exhausted. Answer using the results already available; do not call more tools."

internal fun truncateUtf8(text: String, maxBytes: Int): String {
    if (maxBytes <= 0) return ""
    var end = 0
    var used = 0
    while (end < text.length) {
        val point = text.codePointAt(end)
        val bytes = when {
            point < 0x80 -> 1
            point < 0x800 -> 2
            point < 0x10000 -> 3
            else -> 4
        }
        if (used + bytes > maxBytes) break
        used += bytes
        end += Character.charCount(point)
    }
    return text.substring(0, end)
}

/** Reaches page readers through measured/authorized wrappers without altering tool arguments. */
internal class ToolOutputAllowance(val bytes: Int, val remainingToolBytes: Int = bytes, val githubFirstPageBytes: Int = 8 * 1024) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolOutputAllowance>
}
