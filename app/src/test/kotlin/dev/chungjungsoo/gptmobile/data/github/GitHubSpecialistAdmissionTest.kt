package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.delegation.DelegationRunControls
import dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits
import dev.chungjungsoo.gptmobile.data.network.ResilientStreamingClient
import dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSpecialistAdmissionTest {
    private val case = GitHubSpecialistWorkTest.fixture()
    private val limits = GitHubSpecialistWork.Limits(4096, 4000, 512, 384, 3, 1, 10_000)
    private fun ledger(persist: (ResearchRunLedger.State) -> Unit = {}) = ResearchRunLedger("accepted-root", ResearchUserLimits(), persist)

    @Test fun specialistCallsConsumeTheNormalDelegationAllowanceAcrossPartialReportsAndRestart() = runBlocking {
        var saved: ResearchRunLedger.State? = null
        val root = ledger { saved = it }
        var admission: GitHubSpecialistAdmission.Scope? = null
        val result = GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
            requireNotNull(admission).execute(request) {
                PhysicalAttemptBoundary.dispatch()
                requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
                GitHubSpecialistWorkTest.response(request)
            }
        }, {}, admit = { workers ->
            admission = GitHubSpecialistAdmission.reserve(root, case.id, workers, 3, 3, 3, 10_000)
            admission != null
        })
        assertTrue(result != null)
        assertEquals(3, admission?.physicalAttemptsReserved)
        assertEquals(3, admission?.httpRequestsReserved)
        assertEquals(3, root.snapshot().delegationReservations.getValue("model_invocations").size)
        assertEquals(3, root.snapshot().delegationReservations.getValue("research_operations").size)
        assertEquals(2, root.snapshot().delegationReservations.getValue("worker_calls").size)
        val resumed = ledger().also { it.restore(requireNotNull(saved)) }
        // This is the same reservation used by LocalDelegationCoordinator's normal request path.
        assertFalse(resumed.reserveDelegation("model_invocations", "resumed-normal-delegate", 3))
        assertFalse(resumed.reserveDelegation("research_operations", "resumed-research", 3))
        assertEquals(3, resumed.snapshot().delegationReservations.getValue("http_attempts").size)
    }

    @Test fun singleWorkerReservationCannotBeSpentByTwoWorkersAtTheExpenseOfTheVerifier() = runBlocking {
        val root = ledger()
        val scope = requireNotNull(GitHubSpecialistAdmission.reserve(root, case.id, 1, 3, 3, 3, 10_000))
        val start = CompletableDeferred<Unit>()
        val roles = listOf(GitHubSpecialistWork.INCIDENT_ROLE, GitHubSpecialistWork.SOURCE_ROLE)
        val workers = roles.map { role ->
            async(Dispatchers.Default) {
                start.await()
                runCatching {
                    scope.execute(GitHubSpecialistWork.Request(role, "bounded", 256, 128, emptySet())) {
                        PhysicalAttemptBoundary.dispatch()
                        requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
                    }
                }.isSuccess
            }
        }
        start.complete(Unit)
        assertEquals(1, workers.awaitAll().count { it })
        assertEquals(1, scope.physicalAttemptsReserved)
        val verifier = GitHubSpecialistWork.Request(GitHubSpecialistWork.VERIFIER_ROLE, "bounded", 256, 128, emptySet())
        scope.execute(verifier) {
            PhysicalAttemptBoundary.dispatch()
            requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
        }
        assertEquals(2, scope.physicalAttemptsReserved)
        assertEquals(2, scope.httpRequestsReserved)
        assertEquals(1, root.snapshot().delegationReservations.getValue("worker_calls").size)
        assertTrue(runCatching { scope.execute(verifier) { error("Verifier cannot be renewed") } }.isFailure)
        assertEquals(2, scope.physicalAttemptsReserved)
    }

    @Test fun insufficientRootCapacityAtomicallyRejectsTheWholeBundleBeforeAnyWorker() = runBlocking {
        val root = ledger()
        assertTrue(root.reserveDelegation("model_invocations", "earlier-normal-delegate", 3))
        val before = root.snapshot()
        assertNull(GitHubSpecialistAdmission.reserve(root, case.id, 2, 3, 3, 3, 10_000))
        assertEquals(before, root.snapshot())
        val storage = ledger { throw IOException("durable reservation unavailable") }
        assertTrue(runCatching { GitHubSpecialistAdmission.reserve(storage, case.id, 2, 3, 3, 3, 10_000) }.isFailure)
        assertTrue(storage.snapshot().delegationReservations.isEmpty())
    }

    @Test fun providerRetriesAndRepairsCannotCreateAnotherPhysicalGenerationForOnePackage() = runBlocking {
        val scope = requireNotNull(GitHubSpecialistAdmission.reserve(ledger(), case.id, 2, 3, 3, 3, 10_000))
        var transportAttempts = 0
        val request = GitHubSpecialistWork.Request(GitHubSpecialistWork.INCIDENT_ROLE, "bounded", 256, 128, emptySet())
        scope.execute(request) {
            assertTrue(
                runCatching {
                    ResilientStreamingClient.executeWithRetry<Unit> {
                        PhysicalAttemptBoundary.dispatch()
                        requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
                        transportAttempts++
                        throw IOException("Connect timeout")
                    }
                }.isFailure
            )
            // Provider schema/template repair, including native generation, crosses this same boundary.
            assertTrue(runCatching { PhysicalAttemptBoundary.dispatch() }.exceptionOrNull() is PhysicalAttemptRejected)
        }
        assertEquals(1, transportAttempts)
        assertEquals(1, scope.physicalAttemptsReserved)
        assertEquals(1, scope.httpRequestsReserved)
        assertTrue(runCatching { scope.execute(request) { error("A package cannot be renewed") } }.isFailure)
    }

    @Test fun nestedAdmissionPreservesTheParentAuthorityDeadlineAndRequestCeiling() = runBlocking {
        var parentChecks = 0
        val parentRequests = AtomicInteger()
        val parent = WorkerRequestBudget(10_000, parentRequests, requestLimit = 1)
        withContext(parent + PhysicalAttemptBoundary { parentChecks++ }) {
            val scope = requireNotNull(GitHubSpecialistAdmission.reserve(ledger(), case.id, 2, 3, 3, 3, 10_000))
            val first = GitHubSpecialistWork.Request(GitHubSpecialistWork.INCIDENT_ROLE, "bounded", 256, 128, emptySet())
            scope.execute(first) {
                PhysicalAttemptBoundary.dispatch()
                requireNotNull(currentCoroutineContext()[WorkerRequestBudget]).acquireRequest()
            }
            assertTrue(runCatching { scope.execute(first.copy(role = GitHubSpecialistWork.SOURCE_ROLE)) { error("Parent request allowance is exhausted") } }.isFailure)
        }
        assertEquals(1, parentChecks)
        assertEquals(1, parentRequests.get())
        var clock = 0L
        val expiring = WorkerRequestBudget(2000, AtomicInteger(), clock = { clock })
        withContext(expiring) {
            val scope = requireNotNull(GitHubSpecialistAdmission.reserve(ledger(), case.id, 1, 3, 3, 3, 10_000))
            clock = 1500
            assertTrue(runCatching { scope.execute(GitHubSpecialistWork.Request(GitHubSpecialistWork.SOURCE_ROLE, "bounded", 256, 128, emptySet())) { error("Expired parent cannot dispatch") } }.isFailure)
            assertEquals(0, scope.physicalAttemptsReserved)
        }
        withContext(PhysicalAttemptBoundary { throw PhysicalAttemptRejected("Parent permission revoked") }) {
            val scope = requireNotNull(GitHubSpecialistAdmission.reserve(ledger(), case.id, 1, 3, 3, 3, 10_000))
            assertTrue(runCatching { scope.execute(GitHubSpecialistWork.Request(GitHubSpecialistWork.SOURCE_ROLE, "bounded", 256, 128, emptySet())) { PhysicalAttemptBoundary.dispatch() } }.exceptionOrNull()?.message.orEmpty().contains("Parent permission revoked"))
        }
    }

    @Test fun pausedPrimaryOnlyAndStoppedResearchPreventHelperDispatchWithoutCancellingThePrimary() = runBlocking {
        val run = "specialist-control-test"
        try {
            assertFalse(GitHubSpecialistAdmission.allowed(run, true, false))
            DelegationRunControls.register(run)
            assertTrue(GitHubSpecialistAdmission.allowed(run, true, false))
            assertFalse(GitHubSpecialistAdmission.allowed(run, false, false))
            assertFalse(GitHubSpecialistAdmission.allowed(run, true, true))
            for (stop in listOf<() -> Unit>({ DelegationRunControls.pause(run) }, { DelegationRunControls.primaryOnly(run) })) {
                DelegationRunControls.register(run)
                val scope = requireNotNull(
                    GitHubSpecialistAdmission.reserve(ledger(), case.id, 1, 3, 3, 3, 10_000) {
                        check(GitHubSpecialistAdmission.allowed(run, true, false))
                    }
                )
                val request = GitHubSpecialistWork.Request(GitHubSpecialistWork.SOURCE_ROLE, "bounded", 256, 128, emptySet())
                scope.execute(request) {
                    // A pause/primary-only change after queueing is checked again at the physical boundary.
                    stop()
                    assertTrue(runCatching { PhysicalAttemptBoundary.dispatch() }.isFailure)
                }
                assertEquals(0, scope.physicalAttemptsReserved)
                assertEquals(0, scope.httpRequestsReserved)
                assertTrue(currentCoroutineContext().isActive)
            }
        } finally {
            DelegationRunControls.remove(run)
        }
    }
}
