package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ResearchPhysicalRoute(val local: Boolean, val price: ModelPrice?)

/** App-owned root capability. Child tool arguments cannot construct it or widen its limits. */
internal class ResearchRootContext(
    val runtime: ResearchRootRuntime,
    private val resolve: suspend (String, String, RequestAdmissionReceipt) -> ResearchPhysicalRoute
) : AbstractCoroutineContextElement(Key) {
    fun invocation(profileUid: String?, kind: String): ResearchDispatchScope = ResearchDispatchScope(runtime, kind) { receipt ->
        resolve(profileUid ?: throw PhysicalAttemptRejected("RESEARCH_PROFILE_IDENTITY_REQUIRED"), kind, receipt)
    }
    companion object Key : CoroutineContext.Key<ResearchRootContext>
}

/** One logical invocation, with one durable reservation for every physical adapter attempt. */
internal class ResearchDispatchScope(
    private val root: ResearchRootRuntime,
    private val kind: String,
    private val route: suspend (RequestAdmissionReceipt) -> ResearchPhysicalRoute
) : AbstractCoroutineContextElement(Key) {
    private val attempts = ConcurrentHashMap.newKeySet<String>()
    private val lock = Mutex()
    private var permit: Long? = null
    private var activity: Long? = null
    private val writer = kind.contains("synthesis") || kind.contains("report") || kind == "primary" || kind == "research-contributor-brief"
    private val examiner = kind.startsWith("research-study-review") || kind.contains("examin", true) || kind.contains("appraisal", true)
    private val requiredReview = !examiner && !writer && (kind.contains("review") || kind.contains("verifier")) && root.policy.reviewRequirement == dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement.REQUIRED_INDEPENDENT
    private val completion = writer || requiredReview
    private val priority = when {
        requiredReview -> ResearchWorkScheduler.Priority.REQUIRED_REVIEW
        completion -> ResearchWorkScheduler.Priority.COMPLETION
        kind.contains("plan") || kind.contains("gaps") -> ResearchWorkScheduler.Priority.DISCOVERY
        else -> ResearchWorkScheduler.Priority.EVIDENCE
    }

    suspend fun reserve(attemptId: String, receipt: RequestAdmissionReceipt?) {
        val actual = receipt ?: throw PhysicalAttemptRejected("RESEARCH_COMPILED_RECEIPT_REQUIRED")
        val writing = currentCoroutineContext()[ResearchWritingWindow]
        if (writing != null && !kind.startsWith("research-report")) throw PhysicalAttemptRejected("RESEARCH_WRITING_ONLY")
        root.awaitAdmission(completion, model = true)
        lock.withLock {
            if (permit == null) permit = root.scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, priority)
        }
        currentCoroutineContext().ensureActive()
        root.requireAdmission(completion, writing = writing, model = true)
        val admitted = route(actual)
        val completionReserve = root.protectedCompletionMicros(writer, requiredReview)
        root.budget.reserve(attemptId, actual, admitted.price, admitted.local, completionReserve)
        attempts += attemptId
        root.requireAdmission(completion, writing = writing, model = true)
        // Recheck authority after a durable write, immediately before physical entry.
        route(actual)
        currentCoroutineContext().ensureActive()
        val origin = currentCoroutineContext()[ResearchAnalysisSource]
        lock.withLock {
            if (activity == null) {
                val role = when {
                    writer -> ResearchWorkerRole.WRITER
                    priority == ResearchWorkScheduler.Priority.DISCOVERY -> ResearchWorkerRole.PLANNER
                    kind.contains("review") || kind.contains("verifier") -> ResearchWorkerRole.REVIEWER
                    else -> ResearchWorkerRole.ANALYST
                }
                activity = ResearchLiveActivity.start(root.rootWorkId, role, origin)
            }
        }
    }

    suspend fun notDispatched(attemptId: String) {
        root.budget.notDispatched(attemptId)
        attempts -= attemptId
        releasePermit()
    }

    /** A provider retry delay has no active inference; the next boundary reacquires admission. */
    suspend fun backoff() = releasePermit()

    suspend fun finish(input: Long? = null, output: Long? = null, source: RetrievalUsageSource? = null) = withContext(NonCancellable) {
        try {
            val owned = attempts.toList().sorted()
            if (owned.size == 1 && input != null && input >= 0 && output != null && output >= 0 && source != null) {
                root.budget.settle(owned.single(), input, output, source)
            } else {
                owned.forEach { root.budget.unknown(it) }
            }
        } finally {
            releasePermit()
        }
    }

    private suspend fun releasePermit() = withContext(NonCancellable) {
        lock.withLock {
            ResearchLiveActivity.finish(activity)
            activity = null
            permit?.let { root.scheduler.release(it) }
            permit = null
        }
    }

    companion object Key : CoroutineContext.Key<ResearchDispatchScope>
}
