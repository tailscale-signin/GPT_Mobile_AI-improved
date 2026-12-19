package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.delegation.DelegationRunControls
import dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Uses the normal delegation owner's durable limits, including after a partial report or restart. */
internal object GitHubSpecialistAdmission {
    fun allowed(runId: String, acceptedDelegation: Boolean, researchStopped: Boolean): Boolean =
        acceptedDelegation && !researchStopped && DelegationRunControls.modes.value[runId] == DelegationRunControls.Mode.RUNNING

    suspend fun reserve(
        ledger: ResearchRunLedger,
        caseId: String,
        workers: Int,
        modelLimit: Int,
        operationLimit: Int,
        workerLimit: Int,
        runtimeMillis: Long,
        validate: suspend () -> Unit = {}
    ): Scope? {
        require(caseId.matches(Regex("[a-f0-9]{64}")) && workers in 1..2 && runtimeMillis in 1..90_000)
        val reservations = buildList {
            repeat(workers + 1) { index ->
                val id = "github-specialists:$caseId:$index"
                add(ResearchRunLedger.DelegationReservation("model_invocations", id, modelLimit))
                add(ResearchRunLedger.DelegationReservation("research_operations", id, operationLimit))
                if (index < workers) add(ResearchRunLedger.DelegationReservation("worker_calls", id, workerLimit))
            }
        }
        if (!ledger.reserveDelegationBatch(reservations)) return null
        val inherited = currentCoroutineContext()
        return Scope(ledger, workers + 1, runtimeMillis, inherited[WorkerRequestBudget], inherited[PhysicalAttemptBoundary], validate)
    }

    class Scope internal constructor(
        ledger: ResearchRunLedger,
        private val calls: Int,
        runtimeMillis: Long,
        private val parentBudget: WorkerRequestBudget?,
        private val parentBoundary: PhysicalAttemptBoundary?,
        private val validate: suspend () -> Unit
    ) {
        // Keep the separately funded verifier slot unavailable to worker roles.
        private val roles = mutableSetOf<String>()
        private val httpRequests = AtomicInteger()
        private val attempts = AtomicInteger()
        private val budget = WorkerRequestBudget(
            minOf(runtimeMillis, parentBudget?.remainingMillis() ?: runtimeMillis),
            httpRequests,
            requestLimit = calls,
            durableReservation = {
                parentBudget?.acquireRequest()
                ledger.reserveDelegation("http_attempts", UUID.randomUUID().toString(), 48)
            }
        )

        val physicalAttemptsReserved: Int get() = attempts.get()
        val httpRequestsReserved: Int get() = httpRequests.get()

        private fun claimRole(role: String): Boolean = synchronized(roles) {
            if (!GitHubSpecialistWork.isRole(role) || role in roles) {
                false
            } else if (role != GitHubSpecialistWork.VERIFIER_ROLE && roles.count { it != GitHubSpecialistWork.VERIFIER_ROLE } >= calls - 1) {
                false
            } else {
                roles.add(role)
            }
        }

        suspend fun <T> execute(request: GitHubSpecialistWork.Request, block: suspend () -> T): T {
            check(claimRole(request.role)) { "GITHUB_SPECIALIST_PACKAGE_NOT_RESERVED_OR_ALREADY_ATTEMPTED" }
            val dispatched = AtomicBoolean()
            val authorize: suspend (String) -> Unit = {
                validate()
                parentBudget?.preflight()
                budget.preflight()
                if (!dispatched.compareAndSet(false, true)) throw PhysicalAttemptRejected("GITHUB_SPECIALIST_GENERATION_LIMIT")
                attempts.incrementAndGet()
            }
            val boundary = parentBoundary?.restrict(authorize) ?: PhysicalAttemptBoundary(authorize)
            return withContext(budget + boundary) {
                validate()
                parentBudget?.preflight()
                budget.preflight()
                block()
            }
        }
    }
}
