package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.assist.AssistHandoffContract
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bridges a physical serializer to its existing invocation owner without retaining prompt bytes. */
internal class RequestDispatchContext(private val candidates: Set<JsonObject>, private val runId: String? = null, private val invocationId: String? = null, private val preparedEvidence: Set<JsonObject> = emptySet(), private val researchTrace: dev.chungjungsoo.gptmobile.data.research.ResearchStageTrace? = null, private val sourceTrace: dev.chungjungsoo.gptmobile.data.network.GitHubSourceDispatchTrace? = null, val taskObjective: dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineage? = null, researchEnvelope: dev.chungjungsoo.gptmobile.data.research.CompiledResearchEnvelope? = null, private val searchTrace: dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch? = null, private val requiredSearchTrace: dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch? = null) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestDispatchContext> {
        const val MAX_RETAINED_REQUEST_SETTINGS = 64
    }

    @Volatile var gatewayExecution: JsonElement? = null

    @Volatile var gatewayReceiptExpected: Boolean = false

    @Volatile var preparedRoute: JsonObject? = null
        private set

    fun observePreparedRoute(config: dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig) {
        preparedRoute = dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity.capture(config)
    }

    fun observeOnDeviceProfile(profileUid: String, model: String, purpose: String) {
        preparedRoute = dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity.onDevice(profileUid, model, purpose)
    }

    val queueScope: String? get() = runId ?: invocationId
    val queueInvocationId: String? get() = invocationId
    val diagnosticRunId: String? get() = runId
    val diagnosticInvocationId: String? get() = invocationId

    // The typed envelope owns redaction; never serialize its prompts into usage telemetry.
    val compiledResearchReceipt: JsonObject? = researchEnvelope?.diagnosticReceipt()
    private val physicalOrdinal = java.util.concurrent.atomic.AtomicLong()
    val receipts = CopyOnWriteArrayList<RequestAdmissionReceipt>()
    private val rejectedCandidates = CopyOnWriteArrayList<RequestRejectionReceipt>()
    val rejectedRequestReceipts: List<RequestRejectionReceipt> get() = rejectedCandidates.toList()

    @Volatile var latestRejectedRequestReceipt: RequestRejectionReceipt? = null
        private set

    @Volatile private var rejectedCandidateObservedEarlierDispatch = false
    private val omittedRejections = java.util.concurrent.atomic.AtomicLong()
    val omittedRejectedRequestReceipts: Long get() = omittedRejections.get()
    private val serializedSettings = CopyOnWriteArrayList<JsonObject>()
    private val searchDeliveries = CopyOnWriteArrayList<JsonObject>()
    private val omittedSearchDeliveries = java.util.concurrent.atomic.AtomicLong()

    // Delivery policy is independent of diagnostic recording. Keep only a
    // boolean for the latest physical request, never another source snapshot.
    @Volatile var requiredSearchEvidenceSerialized: Boolean = false
        private set

    val serializedRequestSettings: List<JsonObject> get() = serializedSettings.toList()
    private val reasoningControls = CopyOnWriteArrayList<dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt>()

    /** Typed, content-free admitted controls, available even when no response reaches the adapter. */
    val serializedReasoningControls: List<dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt> get() = reasoningControls.toList()

    @Volatile var latestSerializedRequestSettings: JsonObject? = null
        private set
    private val omittedSettings = java.util.concurrent.atomic.AtomicLong()
    val omittedSerializedRequestSettings: Long get() = omittedSettings.get()
    val includedProducers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val privacyReceipts = CopyOnWriteArrayList<JsonObject>()
    private val privacyContexts = CopyOnWriteArrayList<dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext>()
    private val omittedPrivacy = java.util.concurrent.atomic.AtomicLong()
    val privacyDispatchReceipts: List<JsonObject> get() = privacyReceipts.toList()
    val omittedPrivacyDispatchReceipts: Long get() = omittedPrivacy.get()
    val privacyStreams: List<JsonObject> get() = privacyContexts.mapNotNull { it.streamSnapshot() }

    @Volatile private var privacyRejected = false

    /** Evidence is already content-free; replacement dictionaries never enter accounting. */
    @Synchronized
    fun privacyValidated(receipt: JsonObject, context: dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext) {
        if ((receipt["outcome"] as? JsonPrimitive)?.content != "KNOWN_VALUES_ABSENT") privacyRejected = true
        if (privacyReceipts.size < MAX_RETAINED_REQUEST_SETTINGS) privacyReceipts += receipt else omittedPrivacy.incrementAndGet()
        if (privacyContexts.size < MAX_RETAINED_REQUEST_SETTINGS && context !in privacyContexts) privacyContexts += context
    }

    private val httpTrace = java.util.concurrent.atomic.AtomicReference<dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace?>()

    @Volatile private var currentHttpTrace: dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace? = null

    private val attemptTraces = java.util.concurrent.ConcurrentHashMap<String, dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace>()
    private val pollTraces = java.util.concurrent.ConcurrentHashMap<String, dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace>()

    @Volatile var preflightRejection: InferencePreflightRejection? = null
        private set

    /** Call only from the local preflight that owns the no-inference boundary, never an error string. */
    fun rejectedBeforeInference(reason: InferencePreflightReason) {
        val rejection = InferencePreflightRejection(reason)
        preflightRejection = rejection
        researchTrace?.phase(dev.chungjungsoo.gptmobile.data.research.ResearchTracePhase.ADMISSION, dev.chungjungsoo.gptmobile.data.research.ResearchTraceOutcome.BLOCKED, invocationId)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
            "Admission",
            "INFERENCE_PRECHECK_REJECTED",
            mapOf(
                "runId" to runId,
                "invocationId" to invocationId,
                "errorCode" to reason.name,
                "failedStage" to rejection.failedStage,
                "failurePhase" to "LOCAL_INFERENCE_ADMISSION",
                "dispatched" to false,
                "dispatchState" to "PRECHECK_REJECTED",
                "retryable" to false
            )
        )
    }

    /** A later rejected retry never erases a previous transmitted or uncertain attempt. */
    fun provenEntirelyUnsent(): Boolean =
        if (receipts.isEmpty()) {
            !rejectedCandidateObservedEarlierDispatch && (preflightRejection != null || privacyRejected || rejectedCandidates.isNotEmpty())
        } else {
            receipts.all { receipt ->
                receipt.physicalAttemptId?.let { attemptTraces[it]?.provenUnsent } == true
            }
        }

    fun provenUnsentAttemptIds(): Set<String> {
        val unsent = attemptTraces.filterValues { it.provenUnsent }.keys
        (unsent + pollTraces.filterValues { it.provenUnsent }.keys).forEach { researchTrace?.notDispatched(it) }
        return unsent
    }

    fun armQueuePoll(jobId: String) {
        armCurrentHttpTrace(null)
        val observer = researchTrace
        val id = java.util.UUID.randomUUID().toString()
        observer?.prepared(id, invocationId, "QUEUE_POLL", jobId)
        val trace = dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace { kind, elapsed ->
            if (kind in setOf(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.RESPONSE_HEADERS)) observer?.transportPhase(id, kind.name, elapsed)
        }
        trace.onCompletion { successful, elapsed -> observer?.transportFinished(id, successful, elapsed) }
        if (observer != null) pollTraces[id] = trace
        armCurrentHttpTrace(trace)
    }

    fun queueJob(jobId: String, resumed: Boolean, cached: Boolean = false) {
        researchTrace?.queueJob(
            jobId,
            invocationId,
            if (cached) {
                "CACHED"
            } else if (resumed) {
                "RESUMED"
            } else {
                "SUBMITTED"
            },
            receipts.lastOrNull()?.physicalAttemptId?.takeUnless { resumed }
        )
    }

    fun armHttp() {
        armCurrentHttpTrace(null)
        val receipt = receipts.lastOrNull() ?: return
        val owner = runId
        val invocation = invocationId
        val attempt = receipt.physicalAttemptId ?: return
        val role = dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole.from(receipt.role)
        val captureEpoch = dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.operationCaptureEpoch()
        val trace = dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace { kind, elapsed ->
            if (kind in setOf(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.RESPONSE_HEADERS)) researchTrace?.transportPhase(attempt, kind.name, elapsed)
            if (kind in setOf(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.RESPONSE_HEADERS)) {
                captureEpoch?.let { epoch ->
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordCaptured(epoch, "Agent", "PROVIDER_TRANSPORT_RECEIPT · runId=${owner ?: "unavailable"} · invocationId=${invocation ?: "unavailable"} · physicalAttemptId=$attempt · stage=${kind.name} · elapsedMs=$elapsed · inferenceSuccess=unverified")
                }
            }
            owner?.let { dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(it, kind, role, invocationId = invocation, physicalAttemptId = attempt, elapsedMillis = elapsed) }
        }
        trace.onCompletion { successful, elapsed ->
            researchTrace?.transportFinished(attempt, successful, elapsed)
            captureEpoch?.let { epoch ->
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordCapturedEvent(
                    epoch,
                    "Agent",
                    "PROVIDER_TRANSPORT_TERMINAL",
                    trace.evidence().diagnosticFields() + mapOf(
                        "runId" to owner,
                        "invocationId" to invocation,
                        "physicalAttemptId" to attempt,
                        "transport_outcome" to trace.outcome,
                        "elapsedMs" to elapsed.coerceAtLeast(0),
                        "inference_success" to "NOT_MEASURED"
                    ),
                    level = if (successful) "I" else "W"
                )
            }
        }
        attemptTraces[attempt] = trace
        armCurrentHttpTrace(trace)
    }

    private fun armCurrentHttpTrace(trace: dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace?) {
        currentHttpTrace = trace
        httpTrace.set(trace)
    }
    fun takeHttpTrace(): dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace? = httpTrace.getAndSet(null)
    fun httpTerminal(attemptId: String?): String? = attemptId?.let { attemptTraces[it]?.outcome }

    fun latestHttpAttemptEvidence(): dev.chungjungsoo.gptmobile.data.network.HttpAttemptEvidence? =
        currentHttpTrace?.evidence()
    fun transportWait(kind: dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind, elapsed: Long) {
        researchTrace?.phase(dev.chungjungsoo.gptmobile.data.research.ResearchTracePhase.PROVIDER_WAIT, dev.chungjungsoo.gptmobile.data.research.ResearchTraceOutcome.STARTED, invocationId, elapsedMillis = elapsed, clock = dev.chungjungsoo.gptmobile.data.research.ResearchTraceClock.DURATION)
        runId?.let { owner -> dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(owner, kind, invocationId = invocationId, elapsedMillis = elapsed.coerceAtLeast(0)) }
    }

    fun progress(stage: dev.chungjungsoo.gptmobile.data.agent.ObservedProgressStage, elapsedMillis: Long, deadline: dev.chungjungsoo.gptmobile.data.diagnostics.ProgressDeadlineCode? = null) {
        runId?.let { owner ->
            val receipt = receipts.lastOrNull()
            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(
                owner,
                if (deadline == null) dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.PROGRESS_STAGE else dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.PROGRESS_DEADLINE,
                dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole.from(receipt?.role.orEmpty()),
                invocationId = invocationId,
                physicalAttemptId = receipt?.physicalAttemptId,
                elapsedMillis = elapsedMillis.coerceAtLeast(0),
                progressStage = stage,
                progressDeadline = deadline
            )
        }
    }

    fun sourceDeliveryEvidence(): JsonObject? = sourceTrace?.evidence(attemptTraces::get)

    fun searchDeliveryEvidence(): JsonObject? = searchDeliveries.takeIf { it.isNotEmpty() }?.let { observations ->
        kotlinx.serialization.json.buildJsonObject {
            put("attempts_omitted", JsonPrimitive(omittedSearchDeliveries.get()))
            put(
                "attempts",
                JsonArray(
                    observations.map { observation ->
                        val id = (observation["physical_attempt_id"] as? JsonPrimitive)?.content
                        val trace = id?.let(attemptTraces::get)
                        val transport = when {
                            trace?.evidence()?.requestBodyCompleted == true -> "REQUEST_BODY_SENT"
                            trace?.provenUnsent == true -> "PROVEN_UNSENT"
                            else -> "TRANSMISSION_UNVERIFIED"
                        }
                        JsonObject(observation + ("transport" to JsonPrimitive(transport)))
                    }
                )
            )
        }
    }

    /** Rejection is an unsent candidate, never a successful serialization or a physical dispatch. */
    fun rejected(candidate: RequestRejectionReceipt, role: String) {
        require(candidate.valid())
        val receipt = candidate.frozen()
        researchTrace?.phase(dev.chungjungsoo.gptmobile.data.research.ResearchTracePhase.ADMISSION, dev.chungjungsoo.gptmobile.data.research.ResearchTraceOutcome.BLOCKED, invocationId)
        synchronized(rejectedCandidates) {
            latestRejectedRequestReceipt = receipt
            rejectedCandidateObservedEarlierDispatch = rejectedCandidateObservedEarlierDispatch || receipt.earlierRoundDispatched
            if (rejectedCandidates.size < MAX_RETAINED_REQUEST_SETTINGS) rejectedCandidates += receipt else omittedRejections.incrementAndGet()
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
            "Admission",
            "REQUEST_ADMISSION_REJECTED",
            mapOf(
                "runId" to runId,
                "invocationId" to invocationId,
                "physicalRound" to receipt.physicalRound,
                "candidateOrdinal" to receipt.candidateOrdinal,
                "requestSha256" to receipt.requestSha256,
                "runtimeSha256" to receipt.runtimeSha256,
                "authoritySha256" to receipt.authoritySha256,
                "earlierRoundDispatched" to receipt.earlierRoundDispatched,
                "reason" to receipt.reason,
                "dispatched" to false
            ) + dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.fields(receipt.promptBudget).mapValues { it.value }
        )
        runId?.let { owner ->
            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(
                owner,
                dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_ADMISSION_REJECTED,
                dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole.from(role),
                invocationId = invocationId,
                physicalAttempt = receipt.physicalRound,
                inputTokens = receipt.promptBudget.promptTokens,
                outputTokens = receipt.promptBudget.outputAllowanceTokens,
                safetyTokens = receipt.promptBudget.safetyTokens + receipt.promptBudget.toolResultReserveTokens,
                contextTokens = receipt.promptBudget.contextTokens,
                successful = false,
                measured = receipt.promptBudget.measurement == TokenMeasurementKind.SERVING_TOKENIZER,
                rejectedRequest = receipt
            )
        }
    }

    fun serialized(payload: String, receipt: RequestAdmissionReceipt, config: dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig? = null, inspectGitHubSource: Boolean = false) {
        config?.let(::observePreparedRoute)
        requiredSearchTrace?.let { required ->
            requiredSearchEvidenceSerialized = receipt.physicalAttemptId != null &&
                required.compare(payload)["serialized_evidence_complete"] == JsonPrimitive(true)
        }
        if (searchTrace != null && receipt.physicalAttemptId != null) {
            synchronized(searchDeliveries) {
                if (searchDeliveries.size < MAX_RETAINED_REQUEST_SETTINGS) {
                    searchDeliveries += JsonObject(searchTrace.compare(payload) + ("physical_attempt_id" to JsonPrimitive(receipt.physicalAttemptId)))
                } else {
                    omittedSearchDeliveries.incrementAndGet()
                }
            }
        }
        val parsed by lazy(LazyThreadSafetyMode.NONE) { runCatching { Json.parseToJsonElement(payload) }.getOrNull() }
        if (inspectGitHubSource && sourceTrace != null && receipt.physicalAttemptId != null) {
            sourceTrace.record(receipt.physicalAttemptId, parsed as? JsonObject)
        }
        val ordinal = physicalOrdinal.incrementAndGet()
        receipts += receipt
        receipt.promptBudget?.let { budget ->
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
                "Admission",
                "REQUEST_BYTE_BUDGET",
                mapOf("runId" to runId, "invocationId" to invocationId, "physicalAttemptId" to receipt.physicalAttemptId) +
                    dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.fields(budget).mapValues { it.value }
            )
        }
        val reasoningControl = config?.let {
            dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromRequest(parsed as? JsonObject, it, includeSourceRanges = false).copy(physicalAttemptId = receipt.physicalAttemptId)
        }
        if (reasoningControl != null) {
            synchronized(reasoningControls) {
                if (reasoningControls.size < MAX_RETAINED_REQUEST_SETTINGS) reasoningControls += reasoningControl
            }
        }
        if (config?.profileRevision?.matches(Regex("[a-f0-9]{64}")) == true) {
            // Capture immutable, redacted intent from this admitted request. The profile may
            // change before a later attempt; never reconstruct history from current settings.
            val settings = if (inspectGitHubSource) {
                dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromRequest(parsed as? JsonObject, config, includeSourceRanges = true).copy(physicalAttemptId = receipt.physicalAttemptId).evidence()
            } else {
                requireNotNull(reasoningControl).evidence()
            }
            val snapshot = kotlinx.serialization.json.buildJsonObject {
                put("physical_attempt_id", receipt.physicalAttemptId?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                put("evidence_scope", JsonPrimitive("ADMITTED_REQUEST"))
                put("serialized_output_tokens", receipt.outputTokens?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                put("settings", settings)
            }
            synchronized(serializedSettings) {
                latestSerializedRequestSettings = snapshot
                // Preserve early attempts instead of overwriting their provenance on retry.
                // The latest snapshot and explicit omitted count keep bounded retention honest.
                if (serializedSettings.size < MAX_RETAINED_REQUEST_SETTINGS) serializedSettings += snapshot else omittedSettings.incrementAndGet()
            }
        }
        receipt.physicalAttemptId?.let { researchTrace?.prepared(it, invocationId, outputTokens = receipt.outputTokens, contextTokens = receipt.contextTokens, capacityProvenance = receipt.capacityProvenance.name, inputMeasurement = receipt.measurement.name) }
        researchTrace?.phase(dev.chungjungsoo.gptmobile.data.research.ResearchTracePhase.ADMISSION, dev.chungjungsoo.gptmobile.data.research.ResearchTraceOutcome.ACCEPTED, invocationId, receipt.physicalAttemptId)
        runId?.let { owner ->
            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(owner, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_SERIALIZED, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole.from(receipt.role), invocationId = invocationId, physicalAttempt = ordinal, physicalAttemptId = receipt.physicalAttemptId, inputTokens = receipt.promptTokens, outputTokens = receipt.outputTokens, safetyTokens = receipt.safetyTokens, contextTokens = receipt.contextTokens, measured = receipt.measurement == TokenMeasurementKind.SERVING_TOKENIZER)
        }
        val attemptIncluded = mutableSetOf<String>()
        fun inspect(node: JsonElement, depth: Int) {
            if (depth > 32) return
            when (node) {
                is JsonObject -> {
                    val assist = node["assist"] as? JsonArray
                    assist?.filterIsInstance<JsonObject>()?.filter { it in candidates }?.forEach { metadata ->
                        attemptIncluded += AssistHandoffContract.producerIds(AgentToolResult("receipt", ToolResultContent.Json(JsonObject(emptyMap())), false, assistMetadata = listOf(metadata)))
                    }
                    node.values.forEach { inspect(it, depth + 1) }
                }
                is JsonArray -> node.forEach { inspect(it, depth + 1) }
                is JsonPrimitive -> if (node.isString) {
                    // Trusted candidates include the complete claim, quote and source identity. A truncated
                    // packet, detached producer marker, or unrelated model text never counts as inclusion.
                    preparedEvidence.filter { node.content.contains(it.toString()) }.forEach { packet ->
                        attemptIncluded += AssistHandoffContract.producerIds(AgentToolResult("prepared-receipt", ToolResultContent.Json(JsonObject(emptyMap())), false, assistMetadata = listOf(packet)))
                    }
                    if (node.content.startsWith('{')) runCatching { Json.parseToJsonElement(node.content) }.getOrNull()?.let { inspect(it, depth + 1) }
                }
            }
        }
        if (candidates.isNotEmpty() || preparedEvidence.isNotEmpty()) parsed?.let { inspect(it, 0) }
        includedProducers += attemptIncluded
        val offered = (candidates + preparedEvidence).flatMap { metadata ->
            AssistHandoffContract.producerIds(AgentToolResult("offered", ToolResultContent.Json(JsonObject(emptyMap())), false, assistMetadata = listOf(metadata)))
        }.toSet()
        dev.chungjungsoo.gptmobile.data.assist.AssistTelemetry.handoff(runId, invocationId, receipt.physicalAttemptId, offered, attemptIncluded)
    }
}
