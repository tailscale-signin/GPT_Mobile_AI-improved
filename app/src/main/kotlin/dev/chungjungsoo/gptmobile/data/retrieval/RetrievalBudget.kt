package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.core.tokenCostMicros
import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import java.util.Collections
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal enum class RetrievalAttemptStatus { RESERVED, UNKNOWN, MEASURED, NOT_DISPATCHED }

@Serializable
internal enum class RetrievalUsageSource { PROVIDER_REPORTED, RUNTIME_REPORTED, GATEWAY_REPORTED }

/** Content-free accounting. A reservation is never displayed as measured billing. */
@Serializable
internal data class RetrievalAttemptReservation(
    val attemptId: String,
    val local: Boolean,
    val inputTokens: Long,
    val outputTokens: Long,
    val reservedCostMicros: Long,
    val inputMicrosPerMillion: Long? = null,
    val outputMicrosPerMillion: Long? = null,
    val status: RetrievalAttemptStatus = RetrievalAttemptStatus.RESERVED,
    val measuredInputTokens: Long? = null,
    val measuredOutputTokens: Long? = null,
    val measuredCostMicros: Long? = null,
    val usageSource: RetrievalUsageSource? = null
) {
    val chargedMicros: Long
        get() = when (status) {
            RetrievalAttemptStatus.NOT_DISPATCHED -> 0
            RetrievalAttemptStatus.MEASURED -> requireNotNull(measuredCostMicros)
            else -> reservedCostMicros
        }
}

@Serializable
internal data class RetrievalBudgetSnapshot(
    val schemaVersion: Int = 1,
    val cloudLimitMicros: Long = 500_000L,
    val pageLimit: Int = 100,
    val queryLimit: Int = 12,
    val inferenceLimit: Int = 64,
    val pagesReserved: Int = 0,
    val queriesReserved: Int = 0,
    val attempts: List<RetrievalAttemptReservation> = emptyList()
) {
    val physicalAttempts: Int get() = attempts.count { it.status != RetrievalAttemptStatus.NOT_DISPATCHED }
    val reservedCloudMicros: Long get() = attempts.filter { it.status == RetrievalAttemptStatus.RESERVED || it.status == RetrievalAttemptStatus.UNKNOWN }.fold(0L) { total, attempt -> Math.addExact(total, attempt.reservedCostMicros) }
    val knownMeasuredCloudMicros: Long get() = attempts.filter { it.status == RetrievalAttemptStatus.MEASURED }.fold(0L) { total, attempt -> Math.addExact(total, requireNotNull(attempt.measuredCostMicros)) }
    val measuredCloudMicros: Long? get() = knownMeasuredCloudMicros.takeUnless { attempts.any { attempt -> !attempt.local && (attempt.status == RetrievalAttemptStatus.RESERVED || attempt.status == RetrievalAttemptStatus.UNKNOWN) } }
    val chargedCloudMicros: Long get() = Math.addExact(reservedCloudMicros, knownMeasuredCloudMicros)
    val remainingCloudMicros: Long get() = (cloudLimitMicros - chargedCloudMicros).coerceAtLeast(0)
}

internal class RetrievalBudgetRejected(val code: String) : IllegalStateException(code)

/** One root-turn allowance, shared by every retrieval plugin, worker and physical retry. */
internal class RetrievalBudget(
    cloudLimitMicros: Long = 500_000L,
    pageLimit: Int = 100,
    queryLimit: Int = 12,
    inferenceLimit: Int = 64,
    initial: RetrievalBudgetSnapshot? = null,
    private val persist: suspend (RetrievalBudgetSnapshot) -> Unit = {}
) {
    private val mutex = Mutex()

    @Volatile private var poisoned = false

    @Volatile private var revoked = false

    @Volatile private var current: RetrievalBudgetSnapshot

    init {
        validateLimits(cloudLimitMicros, pageLimit, queryLimit, inferenceLimit)
        val restored = initial ?: RetrievalBudgetSnapshot(cloudLimitMicros = cloudLimitMicros, pageLimit = pageLimit, queryLimit = queryLimit, inferenceLimit = inferenceLimit)
        validateSnapshot(restored)
        current = restored.copy(
            cloudLimitMicros = minOf(cloudLimitMicros, restored.cloudLimitMicros),
            pageLimit = minOf(pageLimit, restored.pageLimit),
            queryLimit = minOf(queryLimit, restored.queryLimit),
            inferenceLimit = minOf(inferenceLimit, restored.inferenceLimit),
            attempts = immutable(restored.attempts)
        )
    }

    fun snapshot(): RetrievalBudgetSnapshot = current

    /** Stop admission immediately, then drain any durable write before its journal is deleted. */
    suspend fun revoke() {
        revoked = true
        mutex.withLock { }
    }

    suspend fun narrow(cloudLimitMicros: Long, pageLimit: Int, queryLimit: Int, inferenceLimit: Int = current.inferenceLimit) = mutex.withLock {
        requireAvailable()
        validateLimits(cloudLimitMicros, pageLimit, queryLimit, inferenceLimit)
        val next = current.copy(
            cloudLimitMicros = minOf(cloudLimitMicros, current.cloudLimitMicros),
            pageLimit = minOf(pageLimit, current.pageLimit),
            queryLimit = minOf(queryLimit, current.queryLimit),
            inferenceLimit = minOf(inferenceLimit, current.inferenceLimit)
        )
        if (next != current) commit(next)
    }

    suspend fun reserveQuery(): Boolean = mutex.withLock {
        requireAvailable()
        if (current.queriesReserved >= current.queryLimit) return@withLock false
        commit(current.copy(queriesReserved = current.queriesReserved + 1))
        true
    }

    suspend fun reservePage(): Boolean = mutex.withLock {
        requireAvailable()
        if (current.pagesReserved >= current.pageLimit) return@withLock false
        commit(current.copy(pagesReserved = current.pagesReserved + 1))
        true
    }

    suspend fun reserve(attemptId: String, receipt: RequestAdmissionReceipt?, price: ModelPrice?, local: Boolean, protectedCloudMicros: Long = 0L) = mutex.withLock {
        requireAvailable()
        require(protectedCloudMicros in 0..current.cloudLimitMicros)
        require(attemptId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        if (current.attempts.any { it.attemptId == attemptId }) throw RetrievalBudgetRejected("RETRIEVAL_DUPLICATE_ATTEMPT")
        if (current.attempts.size >= MAX_ATTEMPT_RECORDS || current.physicalAttempts >= current.inferenceLimit) throw RetrievalBudgetRejected("RETRIEVAL_INFERENCE_LIMIT")
        val actual = receipt ?: throw RetrievalBudgetRejected("RETRIEVAL_COMPILED_RECEIPT_REQUIRED")
        val output = actual.outputTokens?.takeIf { it > 0 } ?: throw RetrievalBudgetRejected("RETRIEVAL_OUTPUT_BOUND_REQUIRED")
        val input = try {
            require(actual.promptTokens >= 0 && actual.safetyTokens >= 0)
            Math.addExact(actual.promptTokens, actual.safetyTokens)
        } catch (_: IllegalArgumentException) {
            throw RetrievalBudgetRejected("RETRIEVAL_TOKEN_BOUND_INVALID")
        } catch (_: ArithmeticException) {
            throw RetrievalBudgetRejected("RETRIEVAL_TOKEN_BOUND_INVALID")
        }
        if (!local &&
            (
                price == null ||
                    price.source.isBlank() ||
                    price.checkedAt <= 0 ||
                    price.model.isBlank() ||
                    price.model !in setOf(actual.runtime.requestedModel, actual.runtime.resolvedModel) ||
                    price.inputMicrosPerMillion < 0 ||
                    price.outputMicrosPerMillion < 0
                )
        ) {
            throw RetrievalBudgetRejected("RETRIEVAL_CLOUD_PRICE_UNKNOWN")
        }
        val cost = if (local) {
            0L
        } else {
            try {
                requireNotNull(price).cost(input, output)
            } catch (_: ArithmeticException) {
                throw RetrievalBudgetRejected("RETRIEVAL_COST_OVERFLOW")
            }
        }
        if (!local && (current.chargedCloudMicros > current.cloudLimitMicros || cost > current.remainingCloudMicros)) throw RetrievalBudgetRejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED")
        // A protected completion allowance is an admission constraint, never a
        // synthetic physical attempt or a reported charge. The check and real
        // reservation share this lock so parallel contributors cannot spend it.
        if (!local && cost > 0L && cost > (current.remainingCloudMicros - protectedCloudMicros).coerceAtLeast(0L)) throw RetrievalBudgetRejected("RESEARCH_COMPLETION_CLOUD_RESERVE_REACHED")
        val attempt = RetrievalAttemptReservation(attemptId, local, input, output, cost, price?.inputMicrosPerMillion.takeUnless { local }, price?.outputMicrosPerMillion.takeUnless { local })
        commit(current.copy(attempts = immutable(current.attempts + attempt)))
    }

    /** Only the physical boundary can prove that its pre-dispatch guard failed before sending. */
    suspend fun notDispatched(attemptId: String) = mutex.withLock {
        requireAvailable()
        val attempt = current.attempts.firstOrNull { it.attemptId == attemptId } ?: return@withLock
        if (attempt.status != RetrievalAttemptStatus.RESERVED) return@withLock
        replace(attempt.copy(status = RetrievalAttemptStatus.NOT_DISPATCHED))
    }

    suspend fun unknown(attemptId: String) = mutex.withLock {
        requireAvailable()
        val attempt = current.attempts.firstOrNull { it.attemptId == attemptId } ?: return@withLock
        if (attempt.status == RetrievalAttemptStatus.RESERVED) replace(attempt.copy(status = RetrievalAttemptStatus.UNKNOWN))
    }

    /** Call only for counters attributable to this one attempt, never aggregate retry usage. */
    suspend fun settle(attemptId: String, inputTokens: Long, outputTokens: Long, source: RetrievalUsageSource) = mutex.withLock {
        requireAvailable()
        require(inputTokens >= 0 && outputTokens >= 0)
        val attempt = current.attempts.firstOrNull { it.attemptId == attemptId } ?: throw RetrievalBudgetRejected("RETRIEVAL_ATTEMPT_UNKNOWN")
        if (attempt.status == RetrievalAttemptStatus.NOT_DISPATCHED) throw RetrievalBudgetRejected("RETRIEVAL_USAGE_WITHOUT_DISPATCH")
        if (attempt.status == RetrievalAttemptStatus.MEASURED) {
            if (attempt.measuredInputTokens == inputTokens && attempt.measuredOutputTokens == outputTokens && attempt.usageSource == source) return@withLock
            throw RetrievalBudgetRejected("RETRIEVAL_USAGE_CONFLICT")
        }
        val cost = if (attempt.local) 0L else tokenCostMicros(inputTokens, outputTokens, requireNotNull(attempt.inputMicrosPerMillion), requireNotNull(attempt.outputMicrosPerMillion))
        val measured = attempt.copy(status = RetrievalAttemptStatus.MEASURED, measuredInputTokens = inputTokens, measuredOutputTokens = outputTokens, measuredCostMicros = cost, usageSource = source)
        // Unexpected higher usage stays charged and blocks subsequent cloud work; it is never clamped away.
        val next = current.copy(attempts = immutable(current.attempts.map { if (it.attemptId == attemptId) measured else it }))
        next.chargedCloudMicros
        commit(next)
    }

    private suspend fun replace(attempt: RetrievalAttemptReservation) = commit(current.copy(attempts = immutable(current.attempts.map { if (it.attemptId == attempt.attemptId) attempt else it })))

    private fun requireAvailable() {
        if (revoked) throw RetrievalBudgetRejected("RETRIEVAL_RUN_REVOKED")
        if (poisoned) throw RetrievalBudgetRejected("RETRIEVAL_LEDGER_UNAVAILABLE")
    }

    private suspend fun commit(next: RetrievalBudgetSnapshot) = withContext(NonCancellable) {
        try {
            persist(next)
        } catch (error: Throwable) {
            // A storage error can be an uncertain write. Reopening the persisted ledger is required.
            poisoned = true
            throw RetrievalBudgetRejected("RETRIEVAL_LEDGER_UNAVAILABLE").also { it.initCause(error) }
        }
        current = next
        requireAvailable()
    }

    private fun validateSnapshot(value: RetrievalBudgetSnapshot) {
        require(value.schemaVersion == 1)
        validateLimits(value.cloudLimitMicros, value.pageLimit, value.queryLimit, value.inferenceLimit)
        require(value.pagesReserved in 0..200 && value.queriesReserved in 0..256 && value.attempts.size <= MAX_ATTEMPT_RECORDS)
        require(value.attempts.map { it.attemptId }.toSet().size == value.attempts.size)
        for (attempt in value.attempts) {
            require(attempt.attemptId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
            require(attempt.inputTokens >= 0 && attempt.outputTokens > 0 && attempt.reservedCostMicros >= 0)
            val expected = if (attempt.local) 0L else tokenCostMicros(attempt.inputTokens, attempt.outputTokens, requireNotNull(attempt.inputMicrosPerMillion), requireNotNull(attempt.outputMicrosPerMillion))
            require(attempt.reservedCostMicros == expected)
            if (attempt.status == RetrievalAttemptStatus.MEASURED) {
                val measuredInput = requireNotNull(attempt.measuredInputTokens)
                val measuredOutput = requireNotNull(attempt.measuredOutputTokens)
                require(measuredInput >= 0 && measuredOutput >= 0 && attempt.usageSource != null)
                val measured = if (attempt.local) 0L else tokenCostMicros(measuredInput, measuredOutput, requireNotNull(attempt.inputMicrosPerMillion), requireNotNull(attempt.outputMicrosPerMillion))
                require(attempt.measuredCostMicros == measured)
            } else {
                require(attempt.measuredInputTokens == null && attempt.measuredOutputTokens == null && attempt.measuredCostMicros == null && attempt.usageSource == null)
            }
        }
        value.chargedCloudMicros
    }

    private fun validateLimits(cloud: Long, pages: Int, queries: Int, inferences: Int) {
        require(cloud in 0..100_000_000L && pages in 0..200 && queries in 0..256 && inferences in 0..512)
    }

    companion object {
        private const val MAX_ATTEMPT_RECORDS = 4096
        private fun immutable(attempts: List<RetrievalAttemptReservation>): List<RetrievalAttemptReservation> = Collections.unmodifiableList(attempts.toList())
    }
}
