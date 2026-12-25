package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetAdmission
import dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetExceeded
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedResourceQuota
import dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudget
import dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore
import dev.chungjungsoo.gptmobile.data.agent.CombinedUsage
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Inherited at the physical boundary, so provider retries also honor whole-turn and daily caps. */
internal class CombinedInvocationAccounting(
    private val context: CombinedExecutionContext,
    private val store: CombinedTurnBudgetStore,
    private val price: ModelPrice?,
    private val dao: InvocationDao,
    private val logical: ModelInvocation,
    private val totalLimit: Int,
    private val spend: SpendBudgetSettings,
    private val monotonicNanos: () -> Long = System::nanoTime,
    private val wallClockMillis: () -> Long = System::currentTimeMillis
) : AbstractCoroutineContextElement(Key) {
    private val attempts = CopyOnWriteArrayList<String>()
    private val physical = ConcurrentHashMap<String, ModelInvocation>()
    private val physicalStartedNanos = ConcurrentHashMap<String, Long>()

    @Volatile private var logicalStartedNanos: Long? = null
    private var settlementNanos: Long? = null
    private var settled = false
    private var admittedBudget: CombinedTurnBudget? = null
    private val mutex = Mutex()

    /** The logical observer owns this clock; physical reservations must not reset it. */
    fun bindLogicalClock(startedNanos: Long) {
        check(logicalStartedNanos == null || logicalStartedNanos == startedNanos)
        logicalStartedNanos = startedNanos
    }

    suspend fun reserve(attemptId: String, receipt: RequestAdmissionReceipt?) = mutex.withLock {
        check(!settled) { "A settled invocation cannot admit another physical request." }
        val actual = receipt ?: throw CombinedBudgetExceeded("Compiled request receipt is missing; no Combined inference was sent.")
        val admission = Json.encodeToString(listOf(actual.copy(physicalAttemptId = attemptId)))
        physical[attemptId]?.let { existing ->
            require(existing.requestAdmissionReceipts == admission) { "A physical attempt cannot change its admitted request." }
            return@withLock
        }
        if (context.requested.singlePass && attempts.isNotEmpty()) {
            throw CombinedBudgetExceeded("COMBINED_EXPLICIT_RETRY_REQUIRED: A failed provider request cannot be resubmitted automatically.")
        }
        val output = actual.outputTokens ?: throw CombinedBudgetExceeded("This transport cannot enforce an output bound; Combined dispatch requires a bounded provider request.")
        require(output > 0) { "No output capacity remains; no Combined inference was sent." }
        val request = CombinedResourceQuota(Math.addExact(actual.promptTokens, actual.safetyTokens), output)
        require(request.inputTokens <= Int.MAX_VALUE && request.generatedTokens <= Int.MAX_VALUE) { "A physical request exceeds the supported accounting range." }
        val cost = price?.cost(request.inputTokens, output)
        val budget = admittedBudget ?: store.open(context).also { admittedBudget = it }
        when (val result = budget.reserve(context, attemptId, request, cost)) {
            is CombinedBudgetAdmission.Denied -> throw CombinedBudgetExceeded(result.reason)
            is CombinedBudgetAdmission.Granted -> Unit
        }
        // Replace the first provisional estimate, then create a distinct row for every retry.
        // reserve() excludes the old row atomically, so an updated quote is never charged twice.
        val reservedNanos = monotonicNanos()
        val row = logical.copy(
            id = if (attempts.isEmpty()) logical.id else attemptId,
            inputTokens = request.inputTokens.toInt(),
            outputTokens = output.toInt(),
            costMicros = cost,
            kind = if (attempts.isEmpty()) logical.kind else "${logical.kind}-physical-retry",
            startedAt = wallClockMillis(),
            inputTokenSource = "compiled_request_reservation",
            outputTokenSource = "transmitted_output_reservation",
            requestAdmissionReceipts = admission
        )
        try {
            dao.reserve(row, totalLimit, spend)
            physical[attemptId] = row
            physicalStartedNanos[attemptId] = reservedNanos
            attempts += attemptId
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                budget.releaseNotDispatched(attemptId)
                dao.save(row.copy(inputTokens = 0, outputTokens = 0, costMicros = 0, status = "NOT_DISPATCHED"))
            }
            throw error
        }
    }

    suspend fun notDispatched(attemptId: String) = mutex.withLock {
        if (attempts.remove(attemptId)) {
            admittedBudget?.releaseNotDispatched(attemptId)
            physical.remove(attemptId)?.let { dao.save(it.copy(inputTokens = 0, outputTokens = 0, costMicros = 0, status = "NOT_DISPATCHED")) }
            physicalStartedNanos.remove(attemptId)
        }
    }

    suspend fun finish(observation: ModelInvocation, reasoning: Int?, completedAtNanos: Long? = null) = mutex.withLock {
        if (settled) return@withLock
        if (attempts.isEmpty()) {
            dao.save(observation.copy(inputTokens = 0, outputTokens = 0, observedInputTokens = null, observedOutputTokens = null, costMicros = 0, status = "NOT_DISPATCHED"))
            settled = true
            return@withLock
        }
        val budget = admittedBudget ?: return@withLock
        val input = observation.observedInputTokens
        val output = observation.observedOutputTokens
        val measured = input != null && output != null && observation.inputTokenSource in MEASURED && observation.outputTokenSource in MEASURED
        val separable = attempts.size == 1 && measured
        val finishedNanos = settlementNanos ?: (completedAtNanos ?: monotonicNanos()).also { settlementNanos = it }
        for (attemptId in attempts) {
            val row = physical[attemptId] ?: continue
            val result = if (separable) {
                val actualInput = requireNotNull(input)
                val actualOutput = requireNotNull(output)
                val actualCost = price?.cost(actualInput, actualOutput)
                budget.settle(attemptId, CombinedUsage(CombinedResourceQuota(actualInput, actualOutput), measuredInput = true, measuredOutput = true, reasoningOutputTokens = reasoning?.toLong(), costMicros = actualCost))
                row.copy(inputTokens = actualInput.toInt(), outputTokens = actualOutput.toInt(), observedInputTokens = actualInput, observedOutputTokens = actualOutput, estimated = false, inputTokenSource = observation.inputTokenSource, outputTokenSource = observation.outputTokenSource, costMicros = actualCost)
            } else {
                budget.unknown(attemptId, if (attempts.size > 1) "Physical usage cannot be separated from aggregated retry/continuation events; upper bound retained." else "Completion or measured usage unavailable (${observation.status}); upper bound retained.")
                row.copy(inputTokenSource = "reserved_unknown", outputTokenSource = "reserved_unknown", observedInputTokens = null, observedOutputTokens = null, estimated = true)
            }
            val timing = combinedInvocationTiming(
                logicalStartedNanos,
                physicalStartedNanos[attemptId],
                finishedNanos,
                observation.durationMs,
                observation.firstTokenMs,
                attempts.size == 1
            )
            dao.save(
                result.copy(
                    status = observation.status,
                    durationMs = timing.physicalDurationMillis ?: 0,
                    firstTokenMs = timing.physicalFirstTextMillis,
                    usageEvidenceJson = combinedInvocationUsageEvidence(observation, result, attemptId, attempts.size, separable, timing, row),
                    actualRuntime = observation.actualRuntime,
                    finishReason = observation.finishReason,
                    consumedAssistInvocationIds = if (row.id == logical.id) observation.consumedAssistInvocationIds else null,
                    assistInclusionVerified = observation.assistInclusionVerified
                )
            )
        }
        settled = true
    }

    companion object Key : CoroutineContext.Key<CombinedInvocationAccounting> {
        private val MEASURED = setOf("provider_reported", "runtime_reported", "gateway_reported")
    }
}
