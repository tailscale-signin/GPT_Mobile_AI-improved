package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptStatus
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudget
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable
enum class ResearchRootControl { RUNNING, PAUSED, FINISH_NOW, STOPPED, REVOKED }

@Serializable
internal data class ResearchRootRecord(
    val schemaVersion: Int = 1,
    val chatId: Int,
    val rootWorkId: String,
    val policyDigest: String,
    val acceptedAtMillis: Long,
    val deadlineAtMillis: Long,
    val control: ResearchRootControl = ResearchRootControl.RUNNING,
    val revision: Long = 0,
    val budget: RetrievalBudgetSnapshot,
    val lastControlId: String? = null,
    val completionFeasibility: ResearchCompletionFeasibility? = null
)

/** An explicit retry borrows this root's ledger. No other root, reader or worker gets its clock. */
internal class ResearchWritingWindow(
    val owner: ResearchRootRuntime,
    val authorizedAtMillis: Long,
    val deadlineAtMillis: Long
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ResearchWritingWindow>
}

/** The accepted task owns this runtime; UI instances and Combined contributors only borrow it. */
class ResearchRootRuntime internal constructor(
    val policy: ResearchIntelligencePolicy,
    initial: ResearchRootRecord,
    private val persist: suspend (ResearchRootRecord) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val onTerminal: (String) -> Unit = {},
    workPressure: () -> ResearchWorkScheduler.Pressure = { ResearchWorkScheduler.Pressure.NORMAL }
) {
    private val mutex = Mutex()

    @Volatile private var record = initial

    @Volatile private var collectionAttempt: Pair<String, Long>? = null

    /** Transient opt-in from the journal owner. A restored or superseding attempt must qualify again. */
    internal fun collectWithoutInference(id: String, generation: Long) {
        if (id.isNotBlank()) collectionAttempt = id to generation
    }

    private val mutableControl = MutableStateFlow(initial.control)
    val controls = mutableControl.asStateFlow()

    @Volatile private var poisoned = false
    internal val scheduler = ResearchWorkScheduler(policy.acquisitionWorkers.coerceAtMost(8), policy.inferenceSlots.coerceAtMost(2), workPressure)
    internal val budget = RetrievalBudget(
        cloudLimitMicros = policy.cloudBudgetMicros,
        pageLimit = policy.pageAttemptLimit,
        queryLimit = 256,
        inferenceLimit = 512,
        initial = initial.budget,
        persist = { value -> mutex.withLock { commit(record.copy(budget = value, revision = Math.addExact(record.revision, 1L))) } }
    )

    init {
        require(initial.schemaVersion == 1) { "RESEARCH_ROOT_SCHEMA_UPGRADE_REQUIRED" }
        require(initial.policyDigest == policy.digest() && initial.acceptedAtMillis == policy.acceptedAtMillis && initial.deadlineAtMillis == policy.deadlineAtMillis) { "RESEARCH_ROOT_POLICY_CHANGED" }
        require(initial.chatId > 0 && initial.rootWorkId.isNotBlank() && initial.revision >= 0)
        initial.completionFeasibility?.validate(policy.digest())
    }

    val rootWorkId: String get() = record.rootWorkId
    val control: ResearchRootControl get() = record.control
    val revision: Long get() = record.revision
    internal fun snapshot(): ResearchRootRecord = record

    /** Queueing, pause and provider cooldown all count from the durable user action. */
    internal fun writingWindow(authorizedAtMillis: Long): ResearchWritingWindow {
        val duration = policy.deadlineAtMillis - policy.acceptedAtMillis
        require(authorizedAtMillis >= policy.acceptedAtMillis && duration > 0)
        return ResearchWritingWindow(this, authorizedAtMillis, Math.addExact(authorizedAtMillis, duration))
    }

    private fun deadline(window: ResearchWritingWindow?): Long {
        if (window == null) return policy.deadlineAtMillis
        if (window.owner !== this) throw PhysicalAttemptRejected("RESEARCH_ATTEMPT_SUPERSEDED")
        if (now() < window.authorizedAtMillis) throw PhysicalAttemptRejected("RESEARCH_CLOCK_RECONCILIATION_REQUIRED")
        return window.deadlineAtMillis
    }

    /**
     * Admission closes the door to new work. This also cancels a request already in flight
     * at the accepted wall deadline. Checkpoint cleanup finishes before the timeout event,
     * and the downstream reducer remains outside the cancellable scope.
     */
    internal fun <T> limitToDeadline(upstream: Flow<T>, terminal: (T) -> Boolean, expired: () -> T): Flow<T> = channelFlow {
        val remaining = deadline(currentCoroutineContext()[ResearchWritingWindow]) - now()
        val finished = withTimeoutOrNull(remaining) {
            upstream.takeWhile { item ->
                send(item)
                !terminal(item)
            }.collect {}
            true
        }
        if (finished == null) send(expired())
    }.buffer(0)

    internal fun requireAdmission(completion: Boolean = false, allowPaused: Boolean = false, writing: ResearchWritingWindow? = null, model: Boolean = false) {
        if (poisoned) throw PhysicalAttemptRejected("RESEARCH_ROOT_STORAGE_UNAVAILABLE")
        val current = record
        when (current.control) {
            ResearchRootControl.PAUSED -> if (!allowPaused) throw PhysicalAttemptRejected("RESEARCH_PAUSED")
            ResearchRootControl.STOPPED -> throw PhysicalAttemptRejected("RESEARCH_CANCELLED")
            ResearchRootControl.REVOKED -> throw PhysicalAttemptRejected("RESEARCH_AUTHORIZATION_REVOKED")
            // Finish now uses the protected deterministic report path. It does not
            // create a fresh model reservation after the user stops collection.
            ResearchRootControl.FINISH_NOW -> throw PhysicalAttemptRejected("RESEARCH_FINISH_REQUESTED")
            ResearchRootControl.RUNNING -> Unit
        }
        if (writing != null && !completion) throw PhysicalAttemptRejected("RESEARCH_WRITING_ONLY")
        current.completionFeasibility?.blocker?.let { reason ->
            // A missing writer may still leave a useful corpus. An explicit delivery attempt
            // rechecks its live writer, permissions, remaining cost and exact envelope at dispatch.
            val sourceOnly = !completion &&
                !model &&
                ResearchCompletionPlanner.allowsSourceCollection(reason) &&
                (
                    reason == "RESEARCH_WRITER_UNAVAILABLE" ||
                        collectionAttempt == (current.completionFeasibility.attemptId to current.completionFeasibility.attemptGeneration)
                    )
            val retryWriter = writing != null && completion && reason == "RESEARCH_COMPLETION_DEADLINE_UNFUNDED"
            if (!sourceOnly && !retryWriter) throw PhysicalAttemptRejected(reason)
        }
        val wall = now()
        if (wall < current.acceptedAtMillis) throw PhysicalAttemptRejected("RESEARCH_CLOCK_RECONCILIATION_REQUIRED")
        val duration = current.deadlineAtMillis - current.acceptedAtMillis
        val completionWindow = maxOf(duration / 100 * policy.completionReservePercent, current.completionFeasibility?.completionWindowMillis ?: 0L)
        val acquisitionDeadline = current.deadlineAtMillis - completionWindow
        if (wall >= deadline(writing) || !completion && wall >= acquisitionDeadline) throw PhysicalAttemptRejected(if (completion) "RESEARCH_DEADLINE_REACHED" else "RESEARCH_COMPLETION_RESERVE_REACHED")
    }

    /** Pausing releases callers before they acquire a physical permit; the accepted deadline keeps running. */
    internal suspend fun awaitAdmission(completion: Boolean = false, model: Boolean = false) {
        val writing = currentCoroutineContext()[ResearchWritingWindow]
        while (record.control == ResearchRootControl.PAUSED) {
            requireAdmission(completion, allowPaused = true, writing = writing, model = model)
            val remaining = (deadline(writing) - now()).coerceAtLeast(1L)
            if (withTimeoutOrNull(remaining) { controls.first { it != ResearchRootControl.PAUSED } } == null) {
                throw PhysicalAttemptRejected("RESEARCH_DEADLINE_REACHED")
            }
        }
        requireAdmission(completion, writing = writing, model = model)
    }

    internal suspend fun reserveAcquisition(page: Boolean) {
        requireAdmission(writing = currentCoroutineContext()[ResearchWritingWindow])
        val accepted = if (page) budget.reservePage() else budget.reserveQuery()
        if (!accepted) throw PhysicalAttemptRejected(if (page) "RESEARCH_PAGE_ATTEMPT_LIMIT" else "RESEARCH_SEARCH_DISPATCH_LIMIT")
        requireAdmission()
    }

    /** Preserves a necessary completion floor without inventing an invocation or refunding any debt. */
    internal suspend fun protectCompletion(value: ResearchCompletionFeasibility) = mutex.withLock {
        value.validate(policy.digest())
        val before = record.completionFeasibility
        if (before != null && (value.attemptGeneration < before.attemptGeneration || value.attemptGeneration == before.attemptGeneration && value.attemptId != before.attemptId)) return@withLock
        val protected = value.copy(
            writerReserveMicros = maxOf(before?.writerReserveMicros ?: 0L, value.writerReserveMicros),
            requiredReviewReserveMicros = maxOf(before?.requiredReviewReserveMicros ?: 0L, value.requiredReviewReserveMicros),
            completionWindowMillis = maxOf(before?.completionWindowMillis ?: 0L, value.completionWindowMillis),
            blocker = if (before == null || value.attemptGeneration > before.attemptGeneration) value.blocker else before.blocker ?: value.blocker
        )
        protected.validate(policy.digest())
        if (protected != before) commit(record.copy(completionFeasibility = protected, revision = Math.addExact(record.revision, 1L)))
    }

    internal fun protectedCompletionMicros(writer: Boolean, requiredReview: Boolean): Long {
        if (writer) return 0L
        val retained = record.completionFeasibility
        val floor = if (requiredReview) retained?.writerReserveMicros ?: 0L else retained?.totalReserveMicros ?: 0L
        val percentage = if (requiredReview) 0L else policy.cloudBudgetMicros * policy.completionReservePercent / 100L
        return maxOf(floor, percentage).coerceAtMost(policy.cloudBudgetMicros)
    }

    suspend fun control(expectedRevision: Long, actionId: String, next: ResearchRootControl): Boolean = withContext(NonCancellable) {
        val changed = mutex.withLock {
            if (record.lastControlId == actionId) return@withLock record.control == next
            if (record.revision != expectedRevision || record.control in setOf(ResearchRootControl.STOPPED, ResearchRootControl.REVOKED)) return@withLock false
            require(actionId.isNotBlank() && actionId.length <= 256)
            if (next == ResearchRootControl.RUNNING && record.control != ResearchRootControl.PAUSED) return@withLock false
            commit(record.copy(control = next, lastControlId = actionId, revision = Math.addExact(record.revision, 1L)))
            true
        }
        if (changed && next in setOf(ResearchRootControl.STOPPED, ResearchRootControl.REVOKED)) {
            scheduler.close()
            onTerminal(rootWorkId)
        }
        changed
    }

    /** Restoration never refunds requests whose physical outcome was not durably settled. */
    internal suspend fun reconcileRestoredAttempts() {
        for (attempt in budget.snapshot().attempts.filter { it.status == RetrievalAttemptStatus.RESERVED }) budget.unknown(attempt.attemptId)
    }

    private suspend fun commit(value: ResearchRootRecord) {
        check(!poisoned) { "RESEARCH_ROOT_STORAGE_UNAVAILABLE" }
        try {
            persist(value)
        } catch (failure: Throwable) {
            poisoned = true
            throw IllegalStateException("RESEARCH_ROOT_STORAGE_UNAVAILABLE", failure)
        }
        record = value
        mutableControl.value = value.control
    }
}
