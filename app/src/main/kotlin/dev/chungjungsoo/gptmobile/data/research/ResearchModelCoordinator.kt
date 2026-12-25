package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.parseDelegationObject
import dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome
import dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcomeClassifier
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal enum class ResearchModelStage { PLAN, FIND_GAPS, EXTRACT, REVIEW, REPORT }

@Serializable
data class ResearchModelEvent(
    val id: String,
    val stage: String,
    val profileUid: String,
    val model: String,
    val local: Boolean,
    val outcome: String,
    val startedAt: Long,
    val durationMs: Long = 0,
    val invocationId: String? = null,
    val inputTokensEstimate: Int = 0,
    val outputTokensEstimate: Int = 0,
    val reason: String = "",
    val independent: Boolean = false,
    val failurePhase: String = "",
    val failureCategory: String = "",
    val exceptionType: String = "",
    val transportComplete: Boolean = false,
    val schemaValid: Boolean = false,
    val stageAccepted: Boolean = false,
    val partialRetained: Boolean = false,
    val checkpointId: String? = null,
    val providerHost: String = "",
    val finishReason: String? = null,
    val requestId: String? = null,
    val providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null,
    val metrics: ResearchStageMetrics? = null,
    val providerOutcome: ProviderOutcome? = null,
    val requestDigest: String = "",
    val producedAtMillis: Long? = null,
    val cacheHit: Boolean = false,
    val requestCheckpointId: String? = null
)

internal enum class ResearchAdmission {
    ADMITTED,
    MODEL_NOT_ADMITTED,
    PROFILE_DISABLED,
    PROFILE_REMOVED,
    PROFILE_IDENTITY_AMBIGUOUS,
    REGISTERED_PROFILE_CHANGED,
    DESTINATION_CHANGED,
    PERMISSION_REVOKED,
    READINESS_TIMEOUT,
    LOCAL_ALLOWANCE_EXHAUSTED,
    MODEL_CAPABILITY_UNAVAILABLE,
    OUTPUT_LIMIT_UNSUPPORTED,
    PROVIDER_COOLDOWN,
    PROVIDER_UNAVAILABLE
}

internal class ResearchAdmissionRejected(val admission: ResearchAdmission, val providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null) : IllegalStateException(admission.name)

internal data class ResearchModelRequestBudget(val outputTokens: Int, val inputTokens: Int = Int.MAX_VALUE, val bounded: Boolean = false)

/** The caller must rebuild the unfinished packet from its retained capture for this pinned route. */
internal class ResearchRouteRecompileRequired(
    val stage: ResearchModelStage,
    val profileUid: String,
    val budget: ResearchModelRequestBudget
) : IllegalStateException("RESEARCH_ROUTE_RECOMPILE_REQUIRED")

internal class ResearchRequestCheckpointRejected(cause: Throwable? = null) : IllegalStateException("RESEARCH_REQUEST_CHECKPOINT_UNAVAILABLE", cause)

internal data class ResearchModelReply(
    val text: String,
    val modelKey: String,
    val invocationId: String? = null,
    val independent: Boolean = false,
    val transportComplete: Boolean = true,
    val finishReason: String? = null,
    val requestId: String? = null,
    val providerIdentity: String = "",
    val transportFailure: String? = null,
    val outputLimitReached: Boolean = false,
    val reasoningTokens: Long = 0,
    val outputTokens: Long = 0,
    val producedAtMillis: Long? = null,
    val cacheHit: Boolean = false,
    val profileUid: String? = null
)

/** Only pinned, consent-checked endpoints supplied by the parent are ever considered. */
internal data class ResearchModelEndpoint(
    val profileUid: String,
    val model: String,
    val modelKey: String,
    val local: Boolean,
    val available: suspend () -> Boolean,
    val timeoutMillis: Long? = null,
    val admission: (suspend () -> ResearchAdmission)? = null,
    val providerHost: String = "",
    val requestBudget: (Int) -> ResearchModelRequestBudget = { ResearchModelRequestBudget(it) },
    val compileRequest: ((ResearchModelStage, String, Int) -> CompiledResearchEnvelope)? = null,
    val providerLimit: (suspend () -> dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision?)? = null,
    val generate: suspend (ResearchModelStage, String, Int) -> ResearchModelReply
)

/** Local-first, no tools, no recursive delegation, and no silent cross-account fallback. */
internal class ResearchModelCoordinator(
    private val workers: List<ResearchModelEndpoint>,
    private val reviewer: ResearchModelEndpoint? = null,
    private val stillEnabled: suspend () -> Boolean = { true },
    private val deadlineMillis: Long? = null,
    private val onEvent: suspend (ResearchModelEvent) -> Unit = {},
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val monotonicClock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val healthScope: String? = null,
    private val retainPartial: (suspend (String, String, String) -> String?)? = null,
    private val requireIndependentReview: Boolean = false,
    private val examiner: ResearchModelEndpoint? = null
) {
    private data class CircuitKey(val profileUid: String, val modelKey: String, val stage: ResearchModelStage)
    private data class FailureState(val count: Int, val retryAt: Long, val probe: Boolean = false)
    private val health = healthScope?.let { scope ->
        synchronized(turnHealth) {
            val now = System.currentTimeMillis()
            turnHealth.entries.removeAll { now - it.value.first > 24 * 60 * 60_000L }
            if (turnHealth.size >= 512 && scope !in turnHealth) turnHealth.remove(turnHealth.minBy { it.value.first }.key)
            turnHealth.getOrPut(scope) { now to (java.util.concurrent.ConcurrentHashMap<CircuitKey, FailureState>() to java.util.concurrent.ConcurrentHashMap<String, FailureState>()) }.second
        }
    }
    private val failures = health?.first ?: java.util.concurrent.ConcurrentHashMap<CircuitKey, FailureState>()
    private val sharedFailures = health?.second ?: java.util.concurrent.ConcurrentHashMap<String, FailureState>()
    private val history = mutableListOf<ResearchModelEvent>()

    @Volatile private var authorizationStopped = false
    private val rejectedRequests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // An optional local worker that failed admission cannot help later stages
    // of this run. A new coordinator rechecks readiness on the next run.
    private val unavailableLocalModels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun localIdentity(target: ResearchModelEndpoint) = "${target.profileUid}:${target.modelKey}"
    private val stageTraces = java.util.concurrent.ConcurrentHashMap<String, ResearchStageTrace>()
    private val successfulStages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val incompleteStages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val selectedRoutes = java.util.concurrent.ConcurrentHashMap<ResearchModelStage, String>()
    fun completedStage(stage: String): Boolean = stage.uppercase(java.util.Locale.ROOT).let { it in successfulStages && it !in incompleteStages }
    val events: List<ResearchModelEvent> get() = synchronized(history) { history.toList() }

    suspend fun rejectGrounding(invocationId: String?, stage: ResearchModelStage = ResearchModelStage.EXTRACT, reason: String = "NO_GROUNDED_CLAIMS") {
        val previous = events.lastOrNull { it.invocationId == invocationId && it.stage == stage.name } ?: return
        incompleteStages.add(previous.stage)
        record(previous.copy(outcome = "VALIDATION_FAILED", reason = reason, failurePhase = "GROUNDING", failureCategory = "EVIDENCE_VALIDATION", stageAccepted = false))
    }

    private suspend fun record(event: ResearchModelEvent) {
        val measured = stageTraces[event.id]?.snapshot() ?: event.metrics
        val savedRequest = event.requestCheckpointId ?: synchronized(history) { history.lastOrNull { it.id == event.id }?.requestCheckpointId }
        val observed = event.copy(
            metrics = measured,
            requestCheckpointId = savedRequest,
            checkpointId = event.checkpointId ?: savedRequest,
            invocationId = event.invocationId ?: measured?.invocationIds?.lastOrNull(),
            providerOutcome = event.providerOutcome ?: when {
                event.outcome == "SUCCESS" -> ProviderOutcome.SUCCESS_VISIBLE
                event.outcome == "CANCELLED" -> ProviderOutcome.INTERRUPTED
                event.outcome == "WAITING_PROVIDER_LIMIT" -> if (event.providerLimit?.httpStatus == 402) ProviderOutcome.ALLOWANCE_EXHAUSTED else ProviderOutcome.RATE_LIMITED
                event.failureCategory == "REASONING_ONLY" -> ProviderOutcome.REASONING_ONLY
                event.failureCategory == "REQUEST_INVALID" -> ProviderOutcome.INVALID_REQUEST
                event.failureCategory == "STRUCTURED_OUTPUT" -> ProviderOutcome.INVALID_PAYLOAD
                event.outcome in setOf("FAILED", "TIMED_OUT") -> ProviderOutcome.UPSTREAM_FAILED
                else -> null
            }
        )
        if (observed.outcome == "SUCCESS") successfulStages.add(observed.stage)
        synchronized(history) {
            history.removeAll { it.id == observed.id }
            history += observed
            if (history.size > 200) history.removeAt(0)
        }
        onEvent(observed)
    }

    /** Restore rejected configurations, never invent permission or a completed stage from telemetry. */
    fun restoreProviderFailures(events: List<ResearchModelEvent>) {
        val scope = healthScope ?: return
        val endpoints = workers + listOfNotNull(reviewer, examiner)
        events.filter { it.metrics?.rootWorkId == scope }.forEach { event ->
            val target = endpoints.filter { it.profileUid == event.profileUid && it.model == event.model }
                .distinctBy { it.modelKey }.singleOrNull() ?: return@forEach
            if (event.requestDigest.isNotBlank() &&
                (event.providerOutcome == ProviderOutcome.INVALID_REQUEST || event.failureCategory in setOf("REQUEST_INVALID", "STRUCTURED_OUTPUT"))
            ) {
                rejectedRequests.add("${target.profileUid}:${target.modelKey}:${event.stage}:${event.requestDigest}")
            }
        }
    }

    private fun enterCircuit(key: CircuitKey): Boolean {
        while (true) {
            val previous = failures[key] ?: return true
            if (previous.count < 2) return true
            if (previous.probe || monotonicClock() < previous.retryAt) return false
            if (failures.replace(key, previous, previous.copy(probe = true))) return true
        }
    }

    val hasCandidates: Boolean get() = workers.isNotEmpty() || reviewer != null || examiner != null

    /** Compile for the selected route. An optional smaller helper cannot shrink another route's packet. */
    fun requestBudget(stage: ResearchModelStage, requested: Int): ResearchModelRequestBudget {
        val candidates = candidates(stage)
        val budgets = candidates.mapNotNull { runCatching { it.requestBudget(requested) }.getOrNull() }
        return if (budgets.isEmpty()) {
            ResearchModelRequestBudget(0, 0, true)
        } else {
            budgets.first()
        }
    }

    private fun candidates(stage: ResearchModelStage): List<ResearchModelEndpoint> {
        val eligible = when (stage) {
            ResearchModelStage.REVIEW -> listOfNotNull(reviewer) + workers.takeUnless { requireIndependentReview }.orEmpty()
            ResearchModelStage.EXTRACT -> listOfNotNull(examiner) + workers
            else -> workers
        }
        return eligible.distinctBy { it.profileUid }.let { routes ->
            val selected = selectedRoutes[stage]
            val index = routes.indexOfFirst { it.profileUid == selected }
            if (index > 0) routes.drop(index) else routes
        }
    }

    fun deferStage(stage: ResearchModelStage) {
        incompleteStages.add(stage.name)
    }

    suspend fun generate(stage: ResearchModelStage, prompt: String, cap: Int, extractedBy: String = "", workItemId: String? = null, salvage: ((String) -> String?)? = null): ResearchModelReply? = try {
        attemptGenerate(stage, prompt, cap, extractedBy, workItemId, salvage).also { if (it == null) incompleteStages.add(stage.name) }
    } catch (failure: Throwable) {
        incompleteStages.add(stage.name)
        throw failure
    }

    private suspend fun attemptGenerate(stage: ResearchModelStage, prompt: String, cap: Int, extractedBy: String, workItemId: String?, salvage: ((String) -> String?)?): ResearchModelReply? {
        if (authorizationStopped || !stillEnabled() || cap <= 0) return null
        val candidates = candidates(stage).filter { stage != ResearchModelStage.REVIEW || !requireIndependentReview || extractedBy.isNotBlank() && it.modelKey.isNotBlank() && it.modelKey != extractedBy }
        val deferred = mutableListOf<dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision>()
        for (target in candidates) {
            if (authorizationStopped || !stillEnabled()) return null
            if (target.local && localIdentity(target) in unavailableLocalModels) continue
            val previousRoute = selectedRoutes.put(stage, target.profileUid)
            val routeChanged = previousRoute != null && previousRoute != target.profileUid
            val event = ResearchModelEvent(UUID.randomUUID().toString(), stage.name, target.profileUid, target.model, target.local, "QUEUED", wallClock(), inputTokensEstimate = dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(prompt), requestDigest = researchHash("${runCatching { target.requestBudget(cap) }.getOrNull()}:$cap:$prompt"))
            val requestKey = "${target.profileUid}:${target.modelKey}:${stage.name}:${event.requestDigest}"
            if (requestKey in rejectedRequests) {
                record(event.copy(outcome = "SKIPPED", reason = "REQUEST_CONFIGURATION_REJECTED", failurePhase = "READINESS", failureCategory = "ADMISSION"))
                continue
            }
            val trace = ResearchStageTrace(healthScope.orEmpty(), researchHash("${healthScope.orEmpty()}|${stage.name}|${workItemId ?: researchHash(prompt)}"), event.id)
            trace.phase(ResearchTracePhase.QUEUE, ResearchTraceOutcome.STARTED)
            val circuit = CircuitKey(target.profileUid, target.modelKey, stage)
            val sharedKey = "${target.profileUid}:${target.modelKey}"
            if (sharedFailures[sharedKey]?.let { it.count >= 2 && monotonicClock() < it.retryAt } == true || !enterCircuit(circuit)) {
                record(event.copy(outcome = "SKIPPED", reason = "MODEL_CIRCUIT_OPEN", metrics = trace.snapshot()))
                continue
            }
            val attempt = ModelAttempt(stage, prompt, cap, target, event, requestKey, trace, circuit, sharedKey, monotonicClock(), routeChanged = routeChanged, salvage = salvage)
            val reply = attemptTarget(attempt, deferred, extractedBy)
            if (reply != null) return reply
            if (authorizationStopped) return null
        }
        deferred.minByOrNull { it.retryAt }?.let { limit ->
            throw ResearchProviderDeferred(ResearchDeferredStage(healthScope.orEmpty(), stage.name, researchHash(prompt), limit, workItemId))
        }
        return null
    }

    private data class ModelAttempt(
        val stage: ResearchModelStage,
        val prompt: String,
        val cap: Int,
        val target: ResearchModelEndpoint,
        val event: ResearchModelEvent,
        val requestKey: String,
        val trace: ResearchStageTrace,
        val circuit: CircuitKey,
        val sharedKey: String,
        val started: Long,
        val routeChanged: Boolean = false,
        val salvage: ((String) -> String?)? = null,
        var phase: String = "READINESS",
        var networkLease: Long? = null,
        var requestCheckpointId: String? = null
    )

    private fun recordTargetFailure(attempt: ModelAttempt, shared: Boolean = false) {
        if (shared) sharedFailures.compute(attempt.sharedKey) { _, old -> FailureState(((old?.count ?: 0) + 1).coerceAtMost(2), monotonicClock() + 30_000L) }
        failures.compute(attempt.circuit) { _, old -> FailureState(((old?.count ?: 0) + 1).coerceAtMost(2), monotonicClock() + 30_000L) }
    }

    private suspend fun attemptTarget(attempt: ModelAttempt, deferred: MutableList<dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision>, extractedBy: String): ResearchModelReply? = with(attempt) {
        stageTraces[event.id] = trace
        try {
            val budget = prepareTarget(attempt, deferred) ?: return@with null
            // Readiness and checkpoint persistence may suspend while a sibling
            // discovers that this attempt has lost ownership.
            if (authorizationStopped) {
                record(event.copy(outcome = "SKIPPED", reason = "RESEARCH_AUTHORIZATION_STOPPED", failurePhase = phase, failureCategory = "ADMISSION"))
                return@with null
            }
            phase = "GENERATION"
            generateTarget(attempt, budget, extractedBy)
        } catch (cancelled: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { record(event.copy(outcome = "CANCELLED", durationMs = elapsed(started), reason = "PARENT_CANCELLED")) }
            throw cancelled
        } catch (rejected: ResearchAdmissionRejected) {
            val limit = rejected.providerLimit
            if (limit?.knownNotAccepted == true) {
                deferred += limit
                record(event.copy(outcome = "WAITING_PROVIDER_LIMIT", durationMs = elapsed(started), reason = limit.category, failurePhase = phase, failureCategory = "RATE_LIMITED", providerLimit = limit))
            } else {
                record(event.copy(outcome = "SKIPPED", durationMs = elapsed(started), reason = rejected.admission.name, failurePhase = phase, failureCategory = "ADMISSION"))
            }
            null
        } catch (recompile: ResearchRouteRecompileRequired) {
            record(event.copy(outcome = "SKIPPED", durationMs = elapsed(started), reason = "RESEARCH_ROUTE_RECOMPILE_REQUIRED", failurePhase = "READINESS", failureCategory = "CONTEXT_LIMIT"))
            throw recompile
        } catch (checkpoint: ResearchRequestCheckpointRejected) {
            record(event.copy(outcome = "SKIPPED", durationMs = elapsed(started), reason = "RESEARCH_REQUEST_CHECKPOINT_UNAVAILABLE", failurePhase = "CHECKPOINT", failureCategory = "STORAGE"))
            throw checkpoint
        } catch (error: Exception) {
            val capped = error as? dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException
            if (capped?.transportComplete == true && capped.kind.name == "OUTPUT_LIMIT" && salvage != null && stillEnabled()) {
                keepPartial(stage, target, capped.partialText)
                val recovered = salvage.invoke(capped.partialText)
                if (recovered != null) {
                    incompleteStages.add(stage.name)
                    return@with validateTargetReply(attempt, ResearchModelReply(recovered, target.modelKey, invocationId = trace.snapshot().invocationIds.singleOrNull(), outputLimitReached = true), extractedBy)
                }
            }
            handleTargetFailure(attempt, deferred, error)
            null
        } finally {
            stageTraces.remove(event.id)
            networkLease?.let { dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.release(it) }
            // A canceled or inadmissible half-open probe must not strand the stage indefinitely.
            failures.computeIfPresent(circuit) { _, state ->
                if (state.probe) state.copy(probe = false, retryAt = monotonicClock() + 30_000L) else state
            }
        }
    }

    private suspend fun prepareTarget(attempt: ModelAttempt, deferred: MutableList<dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision>): ResearchModelRequestBudget? {
        return with(attempt) {
            val admission = withTimeoutOrNull(minOf(5000L, deadlineMillis ?: ResearchTimeouts.MODEL_MS)) {
                target.admission?.invoke() ?: if (target.available()) ResearchAdmission.ADMITTED else ResearchAdmission.MODEL_NOT_ADMITTED
            } ?: ResearchAdmission.READINESS_TIMEOUT
            if (admission != ResearchAdmission.ADMITTED) {
                if (target.local && admission in setOf(ResearchAdmission.MODEL_NOT_ADMITTED, ResearchAdmission.MODEL_CAPABILITY_UNAVAILABLE)) {
                    unavailableLocalModels.add(localIdentity(target))
                }
                trace.phase(ResearchTracePhase.ADMISSION, ResearchTraceOutcome.BLOCKED)
                val limit = if (admission == ResearchAdmission.PROVIDER_COOLDOWN) target.providerLimit?.invoke() else null
                if (limit?.knownNotAccepted == true) {
                    deferred += limit
                    record(event.copy(outcome = "WAITING_PROVIDER_LIMIT", reason = limit.category, failurePhase = phase, failureCategory = "RATE_LIMITED", providerLimit = limit))
                } else {
                    record(event.copy(outcome = "SKIPPED", reason = admission.name, failurePhase = phase, failureCategory = "ADMISSION"))
                }
                return null
            }
            val requestBudget = target.requestBudget(cap)
            if (requestBudget.outputTokens <= 0 || event.inputTokensEstimate > requestBudget.inputTokens) {
                if (routeChanged && requestBudget.outputTokens > 0 && requestBudget.inputTokens > 0) {
                    throw ResearchRouteRecompileRequired(stage, target.profileUid, requestBudget)
                }
                record(event.copy(outcome = "SKIPPED", reason = "RESEARCH_CONTEXT_OR_OUTPUT_CAPACITY", failurePhase = "READINESS", failureCategory = "ADMISSION"))
                return null
            }
            requestCheckpointId = retainRequest(attempt, requestBudget)
            if (!target.local && target.providerHost.isNotBlank()) {
                networkLease = dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.acquire(target.providerHost)
                if (networkLease == null) {
                    record(event.copy(outcome = "SKIPPED", reason = "DNS_RECOVERY", failurePhase = "CONNECTIVITY", failureCategory = "TRANSPORT", providerHost = target.providerHost))
                    return null
                }
            }
            record(event.copy(outcome = "RUNNING", providerHost = target.providerHost, checkpointId = requestCheckpointId, requestCheckpointId = requestCheckpointId))
            trace.phase(ResearchTracePhase.ADMISSION, ResearchTraceOutcome.ACCEPTED)

            requestBudget
        }
    }

    private suspend fun generateTarget(attempt: ModelAttempt, requestBudget: ResearchModelRequestBudget, extractedBy: String): ResearchModelReply? {
        return with(attempt) {
            val reply = withTimeoutOrNull(target.timeoutMillis ?: deadlineMillis ?: stageDeadline(stage)) {
                kotlinx.coroutines.withContext(trace) { target.generate(stage, prompt, requestBudget.outputTokens) }
            }
            if (!stillEnabled()) {
                authorizationStopped = true
                // Losing dispatch permission must not discard bytes that were already received.
                // Retain them privately without accepting the stage or starting another request.
                val checkpoint = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    withTimeoutOrNull(10_000L) { reply?.let { keepPartial(stage, target, it.text) } }
                }
                record(event.copy(outcome = "CANCELLED", durationMs = elapsed(started), reason = "PERMISSION_REVOKED", invocationId = reply?.invocationId, transportComplete = reply?.transportComplete == true && reply.transportFailure == null, partialRetained = checkpoint != null, checkpointId = checkpoint, providerHost = target.providerHost, finishReason = reply?.finishReason, requestId = reply?.requestId))
                return null
            }
            if (reply != null && (!reply.transportComplete || reply.transportFailure != null || reply.outputLimitReached && !valid(stage, parseDelegationObject(reply.text)) || reply.text.startsWith("[PARTIAL_DELEGATE_OUTPUT:"))) {
                val limited = reply.outputLimitReached || reply.text.startsWith("[PARTIAL_DELEGATE_OUTPUT:")
                val checkpoint = keepPartial(stage, target, reply.text)
                if (limited && reply.transportComplete && reply.transportFailure == null && salvage != null) {
                    val recovered = salvage.invoke(reply.text)
                    if (recovered != null) {
                        incompleteStages.add(stage.name)
                        return validateTargetReply(attempt, reply.copy(text = recovered), extractedBy)
                    }
                }
                if (!limited) recordTargetFailure(attempt, shared = true)
                record(event.copy(outcome = "FAILED", reason = if (limited) "OUTPUT_LIMIT_BEFORE_SCHEMA" else "TRANSPORT_INCOMPLETE", failurePhase = "GENERATION", failureCategory = if (limited) "OUTPUT_LIMIT" else "TRANSPORT", durationMs = elapsed(started), invocationId = reply.invocationId, transportComplete = reply.transportComplete && reply.transportFailure == null, partialRetained = checkpoint != null, checkpointId = checkpoint, providerHost = target.providerHost, finishReason = reply.finishReason, requestId = reply.requestId))
                return null
            }
            if (reply == null) {
                // A generation deadline can be specific to this stage's prompt
                // or output budget. Keep its circuit local to the stage.
                recordTargetFailure(attempt)
                record(event.copy(outcome = "TIMED_OUT", durationMs = elapsed(started), reason = "MODEL_DEADLINE", failurePhase = "GENERATION", failureCategory = "TRANSPORT", providerHost = target.providerHost))
                return null
            }
            if (reply.transportComplete == true && target.providerHost.isNotBlank()) dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.success(target.providerHost)

            validateTargetReply(attempt, reply, extractedBy)
        }
    }

    private suspend fun validateTargetReply(attempt: ModelAttempt, reply: ResearchModelReply, extractedBy: String): ResearchModelReply? {
        return with(attempt) {
            val parsed = parseDelegationObject(reply.text)
            trace.phase(ResearchTracePhase.SCHEMA_VALIDATION, if (valid(stage, parsed)) ResearchTraceOutcome.VALID else ResearchTraceOutcome.INVALID)
            val usage = trace.snapshot().usage
            val providerOutcome = ProviderOutcomeClassifier.classifyPayload(
                reply.text,
                maxOf(reply.reasoningTokens, usage.sumOf { it.reasoningTokens ?: 0 }),
                maxOf(reply.outputTokens, usage.sumOf { it.outputTokens ?: 0 }),
                valid(stage, parsed)
            )
            if (providerOutcome != ProviderOutcome.SUCCESS_VISIBLE) {
                if (providerOutcome != ProviderOutcome.REASONING_ONLY) rejectedRequests.add(requestKey)
                val checkpoint = keepPartial(stage, target, reply.text)
                recordTargetFailure(attempt, shared = reply.text.isBlank() || parseDelegationObject(reply.text) == null)
                record(
                    event.copy(
                        outcome = "INVALID_RESPONSE",
                        partialRetained = checkpoint != null,
                        checkpointId = checkpoint,
                        durationMs = elapsed(started),
                        invocationId = reply.invocationId,
                        providerOutcome = providerOutcome,
                        reason = if (providerOutcome == ProviderOutcome.REASONING_ONLY) {
                            "REASONING_ONLY_RESPONSE"
                        } else if (reply.text.isBlank()) {
                            "NO_VISIBLE_OUTPUT"
                        } else if (parseDelegationObject(reply.text) == null) {
                            "MALFORMED_JSON"
                        } else {
                            "SCHEMA_VALIDATION_FAILED"
                        },
                        failurePhase = "VALIDATION",
                        failureCategory = if (providerOutcome == ProviderOutcome.REASONING_ONLY) "REASONING_ONLY" else "STRUCTURED_OUTPUT",
                        transportComplete = true,
                        providerHost = target.providerHost
                    )
                )
                return null
            }
            failures.remove(circuit)
            sharedFailures.remove(sharedKey)
            val independent = stage == ResearchModelStage.REVIEW && extractedBy.isNotBlank() && target.modelKey.isNotBlank() && target.modelKey != extractedBy
            trace.phase(ResearchTracePhase.ACCEPTANCE, ResearchTraceOutcome.ACCEPTED)
            record(event.copy(outcome = "SUCCESS", durationMs = elapsed(started), invocationId = reply.invocationId, outputTokensEstimate = dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(reply.text), independent = independent, transportComplete = true, schemaValid = true, stageAccepted = true, providerHost = target.providerHost, finishReason = reply.finishReason, requestId = reply.requestId, producedAtMillis = reply.producedAtMillis, cacheHit = reply.cacheHit))
            return reply.copy(modelKey = target.modelKey, independent = independent, profileUid = target.profileUid)
        }
    }

    private suspend fun handleTargetFailure(attempt: ModelAttempt, deferred: MutableList<dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision>, error: Exception) {
        with(attempt) {
            val delegated = error as? dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException
            val limit = delegated?.providerLimit
            if (limit?.knownNotAccepted == true && delegated.partialText.isBlank()) {
                deferred += limit
                record(event.copy(outcome = "WAITING_PROVIDER_LIMIT", reason = limit.category, failurePhase = phase, failureCategory = "RATE_LIMITED", providerLimit = limit, durationMs = elapsed(started)))
                return
            }
            // A completed cap-limited response can spend every token on reasoning.
            // Preserve that distinction even when the delegate reports OUTPUT_LIMIT.
            val reasoningOnly = delegated?.transportComplete == true &&
                delegated.partialText.isBlank() &&
                trace.snapshot().usage.any { (it.reasoningTokens ?: 0) > 0 && it.visibleOutputEstimate == 0L }
            val category = if (reasoningOnly) "REASONING_ONLY" else failureCategory(error)
            val dns = generateSequence<Throwable>(error) { it.cause?.takeUnless { cause -> cause === it } }.take(16).any { it is java.net.UnknownHostException } || error.message.orEmpty().contains("UnknownHostException") || error.message.orEmpty().contains("DNS", true)
            if (dns && target.providerHost.isNotBlank()) dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.failed(target.providerHost, java.net.UnknownHostException("DNS resolution failed"))
            val checkpoint = delegated?.partialText?.takeIf { it.isNotBlank() }?.let { keepPartial(stage, target, it) }
            if (delegated?.transportComplete == true && target.providerHost.isNotBlank()) dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.success(target.providerHost)
            if (category == "REQUEST_INVALID") {
                rejectedRequests.add(requestKey)
            } else if (category !in setOf("OUTPUT_LIMIT", "BUDGET_DENIED", "CONTEXT_LIMIT", "AUTHORIZATION", "ADMISSION", "SUPERSEDED")) {
                recordTargetFailure(attempt, shared = category in setOf("TRANSPORT", "RATE_LIMITED", "PROVIDER_UNAVAILABLE", "PROVIDER_OVERLOADED", "RUNTIME_QUARANTINED", "REASONING_ONLY", "EMPTY_OUTPUT"))
            }
            val policyChanged = generateSequence<Throwable>(error) { it.cause?.takeUnless { next -> next === it } }.take(12).any { cause ->
                listOf("DISPATCH_POLICY_CHANGED", "SOURCE_PERMISSION_REVOKED", "PERMISSION_DENIED").any { cause.message.orEmpty().contains(it, true) }
            }
            // A superseded attempt cannot authorize any of its remaining workers.
            // Do not retry it on another route or poison provider health for the next attempt.
            if (policyChanged || category == "SUPERSEDED") authorizationStopped = true
            record(
                event.copy(
                    outcome = if (category in setOf("ADMISSION", "BUDGET_DENIED", "CONTEXT_LIMIT", "SUPERSEDED")) "SKIPPED" else "FAILED",
                    durationMs = elapsed(started),
                    reason = if (category == "SUPERSEDED") "RESEARCH_ATTEMPT_SUPERSEDED" else delegated?.kind?.name ?: "MODEL_EXECUTION_FAILED",
                    failurePhase = phase,
                    failureCategory = category,
                    exceptionType = error.javaClass.simpleName.take(100),
                    transportComplete = delegated?.transportComplete ?: false,
                    schemaValid = false,
                    stageAccepted = false,
                    partialRetained = checkpoint != null,
                    checkpointId = checkpoint,
                    providerHost = target.providerHost
                )
            )
        }
    }

    private fun stageDeadline(stage: ResearchModelStage): Long = when (stage) {
        ResearchModelStage.PLAN -> 30_000L
        ResearchModelStage.FIND_GAPS -> 45_000L
        ResearchModelStage.EXTRACT -> 120_000L
        ResearchModelStage.REVIEW -> 90_000L
        ResearchModelStage.REPORT -> 90_000L
    }

    private suspend fun retainRequest(attempt: ModelAttempt, budget: ResearchModelRequestBudget): String? {
        val retain = retainPartial ?: return null
        return with(attempt) {
            val envelope = target.compileRequest?.invoke(stage, prompt, budget.outputTokens)
            val payload = buildJsonObject {
                put("schemaVersion", 1)
                put("rootWorkId", healthScope.orEmpty())
                put("logicalStageId", trace.snapshot().logicalStageId)
                put("stageAttemptId", event.id)
                put("stage", stage.name)
                put("profileUid", target.profileUid)
                put("model", target.model)
                put("modelKey", target.modelKey)
                put("requestDigest", envelope?.digest ?: event.requestDigest)
                put("promptDigest", researchHash(prompt))
                put("prompt", prompt)
                envelope?.let {
                    put("systemPrompt", it.systemPrompt)
                    put("profileRevision", it.profileRevision)
                    put("compiledReceipt", it.diagnosticReceipt())
                }
                put(
                    "requestBudget",
                    buildJsonObject {
                        put("inputTokens", budget.inputTokens)
                        put("outputTokens", budget.outputTokens)
                        put("bounded", budget.bounded)
                    }
                )
            }.toString()
            try {
                retain("${stage.name}_REQUEST_${event.id}", target.profileUid, payload)?.takeIf { it.isNotBlank() } ?: throw ResearchRequestCheckpointRejected()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ResearchRequestCheckpointRejected) {
                throw failure
            } catch (failure: Exception) {
                throw ResearchRequestCheckpointRejected(failure)
            }
        }
    }

    private suspend fun keepPartial(stage: ResearchModelStage, target: ResearchModelEndpoint, text: String): String? {
        if (text.isBlank()) return null
        return try {
            retainPartial?.invoke(stage.name, target.profileUid, dev.chungjungsoo.gptmobile.data.agent.tool.boundedDelegatePartial(text))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun elapsed(started: Long): Long = (monotonicClock() - started).coerceAtLeast(0)

    companion object {
        private val turnHealth = linkedMapOf<String, Pair<Long, Pair<java.util.concurrent.ConcurrentHashMap<CircuitKey, FailureState>, java.util.concurrent.ConcurrentHashMap<String, FailureState>>>>()

        /** Stable categories retain the cause without persisting source text or provider credentials. */
        internal fun failureCategory(error: Exception): String {
            val messages = generateSequence<Throwable>(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).joinToString(" ") { it.message.orEmpty() }
            val delegated = error as? dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException
            return when {
                messages.contains("RESEARCH_ATTEMPT_SUPERSEDED", true) -> "SUPERSEDED"
                listOf("RESEARCH_STAGE_TERMINAL", "RESEARCH_WORKER_STAGE_TERMINAL", "RESEARCH_WORKER_NOT_ASSIGNED").any { messages.contains(it, true) } -> "ADMISSION"
                messages.contains("REASONING_BUDGET_EXHAUSTED", true) -> "REASONING_ONLY"
                messages.contains("NO_VISIBLE_ANSWER", true) -> "EMPTY_OUTPUT"
                messages.contains("429") || messages.contains("rate limit", true) || messages.contains("saved", true) && messages.contains("cooldown", true) -> "RATE_LIMITED"
                messages.contains("temporarily unavailable after repeated", true) || messages.contains("provider unavailable", true) || messages.contains("PROVIDER_UNAVAILABLE", true) -> "PROVIDER_UNAVAILABLE"
                error is dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetExceeded ||
                    listOf("CombinedBudgetExceeded", "OUTPUT_BUDGET_UNENFORCEABLE", "RESEARCH_OUTPUT_ALLOWANCE", "PHYSICAL_ATTEMPT_ALLOWANCE", "RESEARCH_STAGE_UNFUNDED", "REQUIRED_WORK_UNFUNDED", "BUDGET_DENIED", "work allowance reached", "total token allowance").any { messages.contains(it, true) } -> "BUDGET_DENIED"
                messages.contains("DELEGATE_OVERSIZED", true) || messages.contains("CONTEXT_CAPACITY", true) -> "CONTEXT_LIMIT"
                delegated?.kind == dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.REASONING_ONLY -> "REASONING_ONLY"
                delegated?.kind == dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.EMPTY_OUTPUT -> "EMPTY_OUTPUT"
                Regex("(?i)\\bHTTP\\s+(400|413|415|422)\\b|REQUEST_INVALID|REQUEST_SCHEMA_INCOMPATIBLE|invalid_request_error").containsMatchIn(messages) -> "REQUEST_INVALID"
                listOf("PERMISSION_DENIED", "SOURCE_PERMISSION_REVOKED", "DISPATCH_POLICY_CHANGED").any { messages.contains(it, true) } -> "AUTHORIZATION"
                dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(messages) -> "OUTPUT_LIMIT"
                delegated?.kind == dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.TRANSPORT_FAILURE -> "TRANSPORT"
                delegated?.kind == dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.OUTPUT_LIMIT -> "OUTPUT_LIMIT"
                delegated?.kind == dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.AUTH_FAILURE -> "AUTHORIZATION"
                messages.contains("PROFILE_", true) -> "PROFILE_RESOLUTION"
                messages.contains("interrupted inside native", true) || messages.contains("QUARANTIN", true) -> "RUNTIME_QUARANTINED"
                error is IllegalArgumentException -> "ARGUMENT_VALIDATION"
                messages.contains("503") || messages.contains("overload", true) -> "PROVIDER_OVERLOADED"
                error is java.io.IOException -> "TRANSPORT"
                else -> "PROVIDER_ADAPTER"
            }
        }
        internal fun valid(stage: ResearchModelStage, value: JsonObject?): Boolean = value != null &&
            when (stage) {
                ResearchModelStage.PLAN -> value["questions"] is JsonArray && value["queries"] is JsonArray
                ResearchModelStage.FIND_GAPS -> value["missing"] is JsonArray && value["queries"] is JsonArray
                ResearchModelStage.EXTRACT -> (value["claims"] as? JsonArray)?.let { rows ->
                    rows.isEmpty() ||
                        rows.any { row ->
                            (row as? JsonObject)?.let { claim -> claim.text("text").isNotBlank() && claim.text("quote").length >= 20 } == true
                        }
                } == true
                ResearchModelStage.REVIEW -> value.rows("reviews").any { it.text("claimId").isNotBlank() && it.text("verdict") in setOf("Supported", "Contradicted", "Insufficient") && it.text("relevance") in setOf("Relevant", "Background", "Irrelevant") && it.text("questionId").isNotBlank() } || value.text("verdict") in setOf("Supported", "Contradicted", "Insufficient") && value.text("relevance") in setOf("Relevant", "Background", "Irrelevant") && value.text("questionId").isNotBlank()
                ResearchModelStage.REPORT -> false // Prose reports are validated by ResearchDeliverySession.
            }
    }
}
