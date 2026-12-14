package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

@Serializable
data class ResearchTransportObservation(
    val id: String,
    val operation: String,
    val state: String = "PREPARED",
    val invocationId: String? = null,
    val queueJobId: String? = null,
    val elapsedMillis: Long? = null,
    val outputTokens: Long? = null,
    val contextTokens: Long? = null,
    val capacityProvenance: String = "UNKNOWN",
    val inputMeasurement: String = "UNKNOWN",
    val clockDomain: String = "HTTP_ATTEMPT_MONOTONIC",
    val httpCallStartedMillis: Long? = null,
    val requestBodyCompletedMillis: Long? = null,
    val responseHeadersMillis: Long? = null,
    val transportCompletedMillis: Long? = null,
    val transportOutcome: String? = null,
    val timingExclusionReason: String? = null
)

@Serializable
data class ResearchUsageObservation(
    val invocationId: String,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val inputSource: String = "unknown",
    val outputSource: String = "unknown",
    val visibleOutputEstimate: Long? = null,
    val reasoningTokens: Long? = null,
    val toolCallTokens: Long? = null,
    val firstTextMillis: Long? = null,
    val durationMillis: Long = 0,
    val clockDomain: String = "LOGICAL_INVOCATION_MONOTONIC",
    val timingExclusionReason: String? = null
)

@Serializable
data class ResearchQueueObservation(val id: String, val invocationId: String, val state: String, val generationAttemptId: String? = null)

@Serializable
enum class ResearchTracePhase { QUEUE, ADMISSION, PREPARATION, DISPATCH, TRANSPORT, SCHEMA_VALIDATION, ACCEPTANCE, FIRST_TEXT, COMPLETION, PROVIDER_WAIT, REPORT_ATTACHED, REPORT_DRAWN }

@Serializable
enum class ResearchTraceOutcome { STARTED, COMPLETED, BLOCKED, CANCELLED, UNKNOWN, VALID, INVALID, ACCEPTED, REJECTED, FAILED }

@Serializable
enum class ResearchTraceClock { STAGE_MONOTONIC, LOGICAL_INVOCATION_MONOTONIC, HTTP_ATTEMPT_MONOTONIC, DURATION, UNKNOWN }

/** A phase is joined by stable owner IDs; elapsed values from different clocks are not subtracted. */
@Serializable
data class ResearchPhaseObservation(
    val id: String,
    val phase: ResearchTracePhase,
    val outcome: ResearchTraceOutcome,
    val invocationId: String? = null,
    val physicalAttemptId: String? = null,
    val elapsedMillis: Long? = null,
    val clockDomain: ResearchTraceClock = ResearchTraceClock.UNKNOWN,
    val timingExclusionReason: String? = null
)

/** Stable IDs make repeated session emissions replacements, never additional requests. */
@Serializable
data class ResearchStageMetrics(
    val schemaVersion: Int = 2,
    val rootWorkId: String,
    val logicalStageId: String,
    val stageAttemptId: String,
    val invocationIds: List<String> = emptyList(),
    val transports: List<ResearchTransportObservation> = emptyList(),
    val usage: List<ResearchUsageObservation> = emptyList(),
    val queueJobs: List<ResearchQueueObservation> = emptyList(),
    val phases: List<ResearchPhaseObservation> = emptyList(),
    val omittedObservationCount: Long = 0
)

/** Observation only. This context never grants permission, admits work or retries a request. */
internal class ResearchStageTrace(
    private val rootWorkId: String,
    private val logicalStageId: String,
    private val stageAttemptId: String
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ResearchStageTrace> {
        const val MAX_OBSERVATIONS_PER_KIND = 1024
    }

    private val invocations = ConcurrentHashMap.newKeySet<String>()
    private val transport = ConcurrentHashMap<String, ResearchTransportObservation>()
    private val usage = ConcurrentHashMap<String, ResearchUsageObservation>()
    private val queueJobs = ConcurrentHashMap<String, ResearchQueueObservation>()
    private val phases = ConcurrentHashMap<String, ResearchPhaseObservation>()
    private val omittedObservations = AtomicLong()

    fun invocation(id: String) {
        synchronized(invocations) {
            if (id in invocations || invocations.size < MAX_OBSERVATIONS_PER_KIND) invocations.add(id) else omittedObservations.incrementAndGet()
        }
    }

    private fun <T> retain(values: ConcurrentHashMap<String, T>, id: String, value: T, replace: Boolean = true) {
        synchronized(values) {
            if (values.containsKey(id)) {
                if (replace) values[id] = value
            } else if (values.size < MAX_OBSERVATIONS_PER_KIND) {
                values[id] = value
            } else {
                omittedObservations.incrementAndGet()
            }
        }
    }

    fun phase(phase: ResearchTracePhase, outcome: ResearchTraceOutcome, invocationId: String? = null, physicalAttemptId: String? = null, elapsedMillis: Long? = null, clock: ResearchTraceClock = ResearchTraceClock.UNKNOWN) {
        invocationId?.let(::invocation)
        val id = "$stageAttemptId:${invocationId.orEmpty()}:${physicalAttemptId.orEmpty()}:${phase.name}"
        retain(phases, id, ResearchPhaseObservation(id, phase, outcome, invocationId, physicalAttemptId, elapsedMillis?.takeIf { it >= 0 }, clock, "NEGATIVE_ELAPSED_DURATION".takeIf { elapsedMillis != null && elapsedMillis < 0 }))
    }

    fun prepared(id: String, invocationId: String?, operation: String = "GENERATION", queueJobId: String? = null, outputTokens: Long? = null, contextTokens: Long? = null, capacityProvenance: String = "UNKNOWN", inputMeasurement: String = "UNKNOWN") {
        require(operation in setOf("GENERATION", "QUEUE_POLL"))
        invocationId?.let(::invocation)
        retain(transport, id, ResearchTransportObservation(id, operation, invocationId = invocationId, queueJobId = queueJobId, outputTokens = outputTokens, contextTokens = contextTokens, capacityProvenance = capacityProvenance, inputMeasurement = inputMeasurement), replace = false)
        phase(ResearchTracePhase.PREPARATION, ResearchTraceOutcome.COMPLETED, invocationId, id)
    }

    fun transmitted(id: String, elapsedMillis: Long) {
        transport.computeIfPresent(id) { _, before ->
            before.copy(state = "TRANSMITTED", elapsedMillis = before.elapsedMillis ?: elapsedMillis.takeIf { it >= 0 }, timingExclusionReason = before.timingExclusionReason ?: "NEGATIVE_ELAPSED_DURATION".takeIf { elapsedMillis < 0 })
        }
    }

    fun transportPhase(id: String, kind: String, elapsedMillis: Long) {
        require(kind in setOf("HTTP_CALL_START", "REQUEST_BODY_END", "RESPONSE_HEADERS"))
        val elapsed = elapsedMillis.takeIf { it >= 0 }
        transport.computeIfPresent(id) { _, before ->
            before.copy(
                state = if (kind != "HTTP_CALL_START") "TRANSMITTED" else before.state,
                elapsedMillis = before.elapsedMillis ?: elapsed.takeIf { kind != "HTTP_CALL_START" },
                httpCallStartedMillis = before.httpCallStartedMillis ?: elapsed.takeIf { kind == "HTTP_CALL_START" },
                requestBodyCompletedMillis = before.requestBodyCompletedMillis ?: elapsed.takeIf { kind == "REQUEST_BODY_END" },
                responseHeadersMillis = before.responseHeadersMillis ?: elapsed.takeIf { kind == "RESPONSE_HEADERS" },
                timingExclusionReason = before.timingExclusionReason ?: "NEGATIVE_ELAPSED_DURATION".takeIf { elapsed == null }
            )
        }
        if (kind != "HTTP_CALL_START") phase(ResearchTracePhase.DISPATCH, ResearchTraceOutcome.COMPLETED, transport[id]?.invocationId, id, transport[id]?.elapsedMillis, ResearchTraceClock.HTTP_ATTEMPT_MONOTONIC)
    }

    fun transportFinished(id: String, successful: Boolean, elapsedMillis: Long) {
        transport.computeIfPresent(id) { _, before ->
            before.copy(transportCompletedMillis = before.transportCompletedMillis ?: elapsedMillis.takeIf { it >= 0 }, transportOutcome = before.transportOutcome ?: if (successful) "COMPLETE" else "FAILED", timingExclusionReason = before.timingExclusionReason ?: "NEGATIVE_ELAPSED_DURATION".takeIf { elapsedMillis < 0 })
        }
        phase(ResearchTracePhase.TRANSPORT, if (successful) ResearchTraceOutcome.COMPLETED else ResearchTraceOutcome.FAILED, transport[id]?.invocationId, id, elapsedMillis, ResearchTraceClock.HTTP_ATTEMPT_MONOTONIC)
    }

    fun notDispatched(id: String) {
        transport.computeIfPresent(id) { _, before ->
            if (before.state == "TRANSMITTED") before else before.copy(state = "NOT_DISPATCHED")
        }
        if (transport[id]?.state == "NOT_DISPATCHED") phase(ResearchTracePhase.DISPATCH, ResearchTraceOutcome.REJECTED, transport[id]?.invocationId, id)
    }

    fun usage(value: ResearchUsageObservation) {
        invocation(value.invocationId)
        val invalid = value.durationMillis < 0 || value.firstTextMillis?.let { it < 0 || it > value.durationMillis } == true
        retain(usage, value.invocationId, value.copy(timingExclusionReason = value.timingExclusionReason ?: "LOGICAL_TIMING_ORDER_INVALID".takeIf { invalid }))
    }

    fun queueJob(id: String, invocationId: String?, state: String, generationAttemptId: String? = null) {
        if (invocationId == null) return
        require(state in setOf("SUBMITTED", "RESUMED", "CACHED"))
        invocation(invocationId)
        retain(queueJobs, "$invocationId:$id", ResearchQueueObservation(id, invocationId, state, generationAttemptId))
        generationAttemptId?.let { attempt -> transport.computeIfPresent(attempt) { _, before -> before.copy(queueJobId = id) } }
    }

    fun snapshot(): ResearchStageMetrics = ResearchStageMetrics(
        rootWorkId = rootWorkId,
        logicalStageId = logicalStageId,
        stageAttemptId = stageAttemptId,
        invocationIds = invocations.sorted(),
        transports = transport.values.sortedBy { it.id },
        usage = usage.values.sortedBy { it.invocationId },
        queueJobs = queueJobs.values.sortedWith(compareBy<ResearchQueueObservation> { it.id }.thenBy { it.invocationId }),
        phases = phases.values.sortedBy { it.id },
        omittedObservationCount = omittedObservations.get()
    )
}
