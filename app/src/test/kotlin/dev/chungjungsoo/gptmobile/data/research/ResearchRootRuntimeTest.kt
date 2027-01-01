package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptObserver
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptStatus
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetRejected
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ResearchRootRuntimeTest {
    private val profile = PlatformV2(uid = "fixture", name = "Fixture", model = "fixture", apiUrl = "https://example.org/v1")
    private val price = ModelPrice("fixture", 1_000_000, 1_000_000, "Fixture rate", 1)
    private fun policy(cap: Long = 500_000) = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(cloudBudgetMicros = cap), profile, listOf(profile), emptySet(), 1000, "permission", 300)
    private fun initial(policy: ResearchIntelligencePolicy) = ResearchRootRecord(chatId = 1, rootWorkId = "1:2", policyDigest = policy.digest(), acceptedAtMillis = policy.acceptedAtMillis, deadlineAtMillis = policy.deadlineAtMillis, budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512))
    private fun receipt() = RequestAdmissionReceipt("research-extract", "fixture-v1", RuntimeFingerprint("profile", "fixture", "credential", "fixture", "fixture", "runtime", "template", "allocation"), "permission", 10, 20, 2, 128, CapacityProvenance.DECLARED, TokenMeasurementKind.UTF8_ESTIMATE, true)
    private fun scope(root: ResearchRootRuntime, role: String = "research-extract", local: Boolean = false) = ResearchDispatchScope(root, role) { ResearchPhysicalRoute(local, if (local) null else price) }

    @Test fun liveActivityTracksOnlyAdmittedAttemptsAndStopsDuringBackoff() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val worker = scope(runtime)
        val workers = ResearchLiveActivity.observe(runtime.rootWorkId)
        assertTrue(workers.first().isEmpty())
        try {
            withContext(worker + ResearchAnalysisSource("https://example.org/report?secret=123")) {
                PhysicalAttemptBoundary.dispatch(receipt())
                assertEquals(ResearchWorkerActivity(ResearchWorkerRole.ANALYST, "example.org"), workers.first().single())
                worker.backoff()
                assertTrue(workers.first().isEmpty())
                PhysicalAttemptBoundary.dispatch(receipt())
                assertEquals(1, workers.first().size)
            }
        } finally {
            worker.finish()
        }
        assertTrue(workers.first().isEmpty())
    }

    @Test fun acceptedDeadlineCancelsInFlightWorkAfterRetainingEarlierProgress() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { policy.deadlineAtMillis - 100 })
        var cleaned = false
        val busy = flow {
            try {
                emit("saved")
                awaitCancellation()
            } finally {
                cleaned = true
            }
        }
        val results = runtime.limitToDeadline(busy, { false }) { if (cleaned) "expired" else "cleanup pending" }.toList()
        assertEquals(listOf("saved", "expired"), results)
    }

    @Test fun acceptedDeadlineNeverRenewsOrRestartsAnExpiredRequest() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { policy.deadlineAtMillis })
        val expired = runtime.limitToDeadline(flow { emit("unexpected dispatch") }, { false }) { "expired" }
        assertEquals(listOf("expired"), expired.toList())
    }

    @Test fun writingRetryUsesTheActionClockOnlyForWritingAndKeepsTheRootDebt() = runBlocking {
        val policy = policy(64)
        var clock = policy.acceptedAtMillis
        var saved = initial(policy)
        val runtime = ResearchRootRuntime(policy, saved, { saved = it }, { clock })
        val worker = scope(runtime)
        withContext(worker) { PhysicalAttemptBoundary.dispatch(receipt()) }
        worker.finish()
        assertEquals(32L, saved.budget.chargedCloudMicros)
        clock = policy.deadlineAtMillis + 1
        val authorized = clock
        val writing = runtime.writingWindow(authorized)
        val timed = runtime.limitToDeadline(flow { emit("report") }, { false }) { "expired" }
        assertEquals(listOf("expired"), timed.toList())
        assertEquals(listOf("report"), timed.flowOn(writing).toList())
        withContext(writing) {
            for (page in listOf(false, true)) {
                val denial = runCatching { runtime.reserveAcquisition(page) }.exceptionOrNull()
                assertEquals("RESEARCH_WRITING_ONLY", (denial as? PhysicalAttemptRejected)?.reason)
            }
            val rejected = scope(runtime, "research-extract")
            try {
                val denial = runCatching { withContext(rejected) { PhysicalAttemptBoundary.dispatch(receipt()) } }.exceptionOrNull()
                assertEquals("RESEARCH_WRITING_ONLY", (denial as? PhysicalAttemptRejected)?.reason)
            } finally {
                rejected.finish()
            }
            val writer = scope(runtime, "research-report-initial")
            try {
                withContext(writer) { PhysicalAttemptBoundary.dispatch(receipt()) }
            } finally {
                writer.finish()
            }
            val extra = scope(runtime, "research-report-repair")
            try {
                val denial = runCatching { withContext(extra) { PhysicalAttemptBoundary.dispatch(receipt()) } }.exceptionOrNull()
                assertEquals("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED", (denial as? RetrievalBudgetRejected)?.code)
            } finally {
                extra.finish()
            }
        }
        assertEquals(64L, saved.budget.chargedCloudMicros)
        assertEquals(2, saved.budget.physicalAttempts)
        assertEquals(0, saved.budget.pagesReserved)
        assertEquals(policy.deadlineAtMillis, saved.deadlineAtMillis)
        clock = authorized + (policy.deadlineAtMillis - policy.acceptedAtMillis)
        assertEquals(listOf("expired"), timed.flowOn(runtime.writingWindow(authorized)).toList())
        val late = runCatching { withContext(writing) { runtime.awaitAdmission(completion = true) } }.exceptionOrNull()
        assertEquals("RESEARCH_DEADLINE_REACHED", (late as? PhysicalAttemptRejected)?.reason)
    }

    @Test fun missingWriterAllowsOnlySourceCollectionWithinTheExistingReserve() = runBlocking {
        val policy = policy()
        var clock = policy.acceptedAtMillis
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { clock })
        runtime.protectCompletion(ResearchCompletionFeasibility(policyDigest = policy.digest(), blocker = "RESEARCH_WRITER_UNAVAILABLE", completionWindowMillis = 90_000L))
        runtime.reserveAcquisition(true)
        assertEquals(1, runtime.snapshot().budget.pagesReserved)
        for (completion in listOf(false, true)) {
            val denial = runCatching { runtime.awaitAdmission(completion, model = true) }.exceptionOrNull()
            assertEquals("RESEARCH_WRITER_UNAVAILABLE", (denial as? PhysicalAttemptRejected)?.reason)
        }
        clock = policy.deadlineAtMillis - 1L
        val denied = runCatching { runtime.reserveAcquisition(true) }.exceptionOrNull()
        assertEquals("RESEARCH_COMPLETION_RESERVE_REACHED", (denied as? PhysicalAttemptRejected)?.reason)
        assertEquals(1, runtime.snapshot().budget.pagesReserved)
    }

    @Test fun writingWindowPreservesControlAndCompletionDenials() = runBlocking {
        val policy = policy()
        val now = policy.deadlineAtMillis + 1L
        for (blocker in listOf("RESEARCH_COMPLETION_PRICE_UNKNOWN", "RESEARCH_COMPLETION_BUDGET_UNFUNDED", "RESEARCH_WORKER_UNAVAILABLE", "RESEARCH_WRITER_UNAVAILABLE", "RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE")) {
            val runtime = ResearchRootRuntime(policy, initial(policy), {}, { now })
            runtime.protectCompletion(ResearchCompletionFeasibility(policyDigest = policy.digest(), blocker = blocker))
            val denied = runCatching { withContext(runtime.writingWindow(now)) { runtime.awaitAdmission(completion = true) } }.exceptionOrNull()
            assertEquals(blocker, (denied as? PhysicalAttemptRejected)?.reason)
        }
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { now })
        val writing = runtime.writingWindow(now)
        assertTrue(runtime.control(0, "stop", ResearchRootControl.STOPPED))
        val denied = runCatching { withContext(writing) { runtime.awaitAdmission(completion = true) } }.exceptionOrNull()
        assertEquals("RESEARCH_CANCELLED", (denied as? PhysicalAttemptRejected)?.reason)
    }

    @Test fun deliveredPartialReportStopsTheProducerWithoutAnExtraTimeoutEvent() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000L })
        val report = flow {
            emit("partial")
            emit("done")
            fail("Producer continued after publishing a terminal event")
        }
        assertEquals(listOf("partial", "done"), runtime.limitToDeadline(report, { it == "done" }) { "expired" }.toList())
    }

    @Test fun workerReviewerAndWriterShareOneDurableCloudCap() = runBlocking {
        val policy = policy(64).copy(reviewRequirement = ResearchReviewRequirement.REQUIRED_INDEPENDENT)
        var saved = initial(policy)
        val runtime = ResearchRootRuntime(policy, saved, { saved = it }, { 1000 })
        val worker = scope(runtime)
        withContext(worker + PhysicalAttemptObserver { assertEquals(32L, saved.budget.chargedCloudMicros) }) { PhysicalAttemptBoundary.dispatch(receipt()) }
        worker.finish()
        val reviewer = scope(runtime, "research-review")
        withContext(reviewer) { PhysicalAttemptBoundary.dispatch(receipt()) }
        reviewer.finish()
        val writer = scope(runtime, "research-report-initial")
        try {
            withContext(writer) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Writer must share the exhausted cap")
        } catch (blocked: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED", blocked.code)
        } finally {
            writer.finish()
        }
        assertEquals(64L, saved.budget.chargedCloudMicros)
        assertEquals(2, saved.budget.physicalAttempts)
        assertTrue(saved.budget.attempts.all { it.status == RetrievalAttemptStatus.UNKNOWN })
        assertEquals(0, runtime.scheduler.observation().activeInference)
    }

    @Test fun pressureFeedbackCannotResetAcceptedPolicyChargesRouteOrDeadline() = runBlocking {
        val policy = policy(64)
        var saved = initial(policy)
        var clock = 1000L
        var pressure = ResearchWorkScheduler.Pressure.EMERGENCY
        val runtime = ResearchRootRuntime(policy, saved, { saved = it }, { clock }, workPressure = { pressure })
        val first = scope(runtime)
        withContext(first) { PhysicalAttemptBoundary.dispatch(receipt()) }
        first.finish()
        assertEquals(1, runtime.scheduler.observation().effectiveInference)
        pressure = ResearchWorkScheduler.Pressure.NORMAL
        val writer = scope(runtime, "research-report-initial")
        withContext(writer) { PhysicalAttemptBoundary.dispatch(receipt()) }
        writer.finish()
        assertEquals(policy.inferenceSlots.coerceAtMost(2), runtime.scheduler.observation().effectiveInference)
        assertEquals(64L, saved.budget.chargedCloudMicros)
        assertEquals(2, saved.budget.physicalAttempts)
        assertEquals(policy.digest(), runtime.policy.digest())
        assertEquals(policy.digest(), saved.policyDigest)
        assertEquals(policy.deadlineAtMillis, saved.deadlineAtMillis)
        val blocked = scope(runtime, "research-report-initial")
        try {
            withContext(blocked) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Pressure recovery cannot create more budget")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED", error.code)
        } finally {
            blocked.finish()
        }
        clock = policy.deadlineAtMillis
        try {
            runtime.requireAdmission(completion = true)
            fail("Pressure recovery cannot extend the accepted deadline")
        } catch (error: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_DEADLINE_REACHED", error.reason)
        }
    }

    @Test fun provablyUndispatchedDenialRefundsOnlyThatPhysicalReservation() = runBlocking {
        val policy = policy(64)
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val first = scope(runtime)
        withContext(first) { PhysicalAttemptBoundary.dispatch(receipt()) }
        first.finish()
        val denied = scope(runtime, "research-report-initial")
        try {
            withContext(denied + PhysicalAttemptBoundary { throw PhysicalAttemptRejected("revoked-before-entry") }) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Expected denial")
        } catch (error: PhysicalAttemptRejected) {
            assertEquals("revoked-before-entry", error.reason)
        }
        denied.finish()
        val ledger = runtime.snapshot().budget
        assertEquals(32L, ledger.chargedCloudMicros)
        assertEquals(1, ledger.physicalAttempts)
        assertEquals(1, ledger.attempts.count { it.status == RetrievalAttemptStatus.NOT_DISPATCHED })
    }

    @Test fun persistenceFailurePreventsTransportAndPoisonsFurtherAdmission() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), { error("disk-full") }, { 1000 })
        var sent = false
        val attempt = scope(runtime)
        try {
            withContext(attempt + PhysicalAttemptObserver { sent = true }) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Expected storage failure")
        } catch (_: IllegalStateException) { }
        attempt.finish()
        assertFalse(sent)
        try {
            runtime.requireAdmission()
            fail("Poisoned root cannot dispatch")
        } catch (error: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_ROOT_STORAGE_UNAVAILABLE", error.reason)
        }
        assertEquals(0, runtime.scheduler.observation().activeInference)
    }

    @Test fun restartRetainsUnknownChargesOriginalDeadlineAndExactPolicy() = runBlocking {
        val policy = policy(64)
        var saved = initial(policy)
        val first = ResearchRootRuntime(policy, saved, { saved = it }, { 1000 })
        val attempt = scope(first)
        withContext(attempt) { PhysicalAttemptBoundary.dispatch(receipt()) }
        val encoded = Json.encodeToString(saved)
        val restored = ResearchRootRuntime(policy, Json.decodeFromString<ResearchRootRecord>(encoded), { saved = it }, { 2000 })
        restored.reconcileRestoredAttempts()
        assertEquals(32L, restored.snapshot().budget.chargedCloudMicros)
        assertEquals(RetrievalAttemptStatus.UNKNOWN, restored.snapshot().budget.attempts.single().status)
        assertEquals(901_000L, restored.snapshot().deadlineAtMillis)
        try {
            ResearchRootRuntime(policy(128), restored.snapshot(), {}, { 2000 })
            fail("Resuming must not install a new limit")
        } catch (_: IllegalArgumentException) { }
        attempt.finish()
    }

    @Test fun pauseWaitsWithoutHoldingInferenceAndResumeDoesNotResetDebt() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        runtime.reserveAcquisition(true)
        assertTrue(runtime.control(runtime.revision, "pause-1", ResearchRootControl.PAUSED))
        val stage = scope(runtime)
        val pending = async { withContext(stage) { PhysicalAttemptBoundary.dispatch(receipt()) } }
        yield()
        assertFalse(pending.isCompleted)
        assertEquals(0, runtime.scheduler.observation().activeInference)
        assertTrue(runtime.control(runtime.revision, "resume-1", ResearchRootControl.RUNNING))
        pending.await()
        stage.finish(10, 5, RetrievalUsageSource.PROVIDER_REPORTED)
        assertEquals(1, runtime.snapshot().budget.pagesReserved)
        assertEquals(15L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(policy.deadlineAtMillis, runtime.snapshot().deadlineAtMillis)
    }

    @Test fun finishNowRejectsNewWriterButPreservesAlreadyMeasuredUsage() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val active = scope(runtime)
        withContext(active) { PhysicalAttemptBoundary.dispatch(receipt()) }
        assertTrue(runtime.control(runtime.revision, "finish-1", ResearchRootControl.FINISH_NOW))
        active.finish(10, 5, RetrievalUsageSource.PROVIDER_REPORTED)
        try {
            withContext(scope(runtime, "research-report-initial")) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Finish now cannot dispatch another model")
        } catch (blocked: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_FINISH_REQUESTED", blocked.reason)
        }
        assertEquals(15L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(1, runtime.snapshot().budget.physicalAttempts)
    }

    @Test fun stopIsTerminalAndOriginalWallDeadlineCannotBeRenewed() = runBlocking {
        val policy = policy()
        var clock = 1000L
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { clock })
        clock = 721_000L
        try {
            runtime.requireAdmission()
            fail("Completion reserve must stop collection")
        } catch (blocked: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_COMPLETION_RESERVE_REACHED", blocked.reason)
        }
        runtime.requireAdmission(completion = true)
        clock = 901_000L
        try {
            runtime.requireAdmission(completion = true)
            fail("Deadline must stop writer")
        } catch (blocked: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_DEADLINE_REACHED", blocked.reason)
        }
        assertTrue(runtime.control(runtime.revision, "stop", ResearchRootControl.STOPPED))
        assertFalse(runtime.control(runtime.revision, "resume", ResearchRootControl.RUNNING))
        assertTrue(runtime.control(runtime.revision, "stop", ResearchRootControl.STOPPED))
    }

    @Test fun sixContributorsCannotMultiplyTheHundredPageAttemptLimit() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val admitted = (1..6).map {
            async { (1..30).count { runCatching { runtime.reserveAcquisition(true) }.isSuccess } }
        }.awaitAll().sum()
        assertEquals(100, admitted)
        assertEquals(100, runtime.snapshot().budget.pagesReserved)
        assertEquals(300, runtime.policy.sourceGoal)
    }

    @Test fun optionalCloudWorkCannotConsumeTheProtectedWriterAllowance() = runBlocking {
        val policy = policy(500_000)
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        // Each exact physical envelope costs USD 0.10 at this fixture rate.
        val rate = ModelPrice("fixture", 3_125_000_000L, 3_125_000_000L, "Fixture rate", 1)
        repeat(4) {
            val stage = ResearchDispatchScope(runtime, "research-extract") { ResearchPhysicalRoute(false, rate) }
            withContext(stage) { PhysicalAttemptBoundary.dispatch(receipt()) }
            stage.finish()
        }
        val extra = ResearchDispatchScope(runtime, "research-gaps") { ResearchPhysicalRoute(false, rate) }
        try {
            withContext(extra) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("Optional stages must leave the completion allowance intact")
        } catch (blocked: RetrievalBudgetRejected) {
            assertEquals("RESEARCH_COMPLETION_CLOUD_RESERVE_REACHED", blocked.code)
        } finally {
            extra.finish()
        }
        assertEquals(400_000L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(4, runtime.snapshot().budget.physicalAttempts)
        val writer = ResearchDispatchScope(runtime, "research-report-initial") { ResearchPhysicalRoute(false, rate) }
        withContext(writer) { PhysicalAttemptBoundary.dispatch(receipt()) }
        writer.finish()
        assertEquals(500_000L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(5, runtime.snapshot().budget.physicalAttempts)
    }

    @Test fun completionFloorsSurviveRestartWithoutCreatingPhysicalDebt() = runBlocking {
        val policy = policy()
        var saved = initial(policy)
        val runtime = ResearchRootRuntime(policy, saved, { saved = it }, { 1000 })
        val floor = ResearchCompletionFeasibility(policyDigest = policy.digest(), writerReserveMicros = 200_000, requiredReviewReserveMicros = 50_000, completionWindowMillis = 240_000, attemptId = "attempt-1", attemptGeneration = 1)
        runtime.protectCompletion(floor)
        assertEquals(0L, saved.budget.chargedCloudMicros)
        assertEquals(0, saved.budget.physicalAttempts)
        assertTrue(saved.budget.attempts.isEmpty())
        val restored = ResearchRootRuntime(policy, Json.decodeFromString<ResearchRootRecord>(Json.encodeToString(saved)), { saved = it }, { 2000 })
        restored.protectCompletion(floor.copy(writerReserveMicros = 1, requiredReviewReserveMicros = 1, completionWindowMillis = 1))
        assertEquals(250_000L, restored.snapshot().completionFeasibility?.totalReserveMicros)
        assertEquals(240_000L, restored.snapshot().completionFeasibility?.completionWindowMillis)
        assertEquals(policy.deadlineAtMillis, restored.snapshot().deadlineAtMillis)
        assertEquals(0L, restored.snapshot().budget.chargedCloudMicros)
    }

    @Test fun concurrentOptionalWorkAndExaminerCannotSpendProtectedWriterOrRequiredReview() = runBlocking {
        val policy = policy().copy(reviewRequirement = ResearchReviewRequirement.REQUIRED_INDEPENDENT)
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        runtime.protectCompletion(ResearchCompletionFeasibility(policyDigest = policy.digest(), writerReserveMicros = 200_000, requiredReviewReserveMicros = 50_000))
        val rate = ModelPrice("fixture", 3_125_000_000L, 3_125_000_000L, "Fixture rate", 1)
        val accepted = (1..3).map {
            async {
                val stage = ResearchDispatchScope(runtime, "research-extract") { ResearchPhysicalRoute(false, rate) }
                try {
                    withContext(stage) { PhysicalAttemptBoundary.dispatch(receipt()) }
                    true
                } catch (blocked: RetrievalBudgetRejected) {
                    assertEquals("RESEARCH_COMPLETION_CLOUD_RESERVE_REACHED", blocked.code)
                    false
                } finally {
                    stage.finish()
                }
            }
        }.awaitAll().count { it }
        assertEquals(2, accepted)
        val examiner = ResearchDispatchScope(runtime, "research-study-review") { ResearchPhysicalRoute(false, rate) }
        try {
            withContext(examiner) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("An optional academic examiner must protect both completion floors")
        } catch (blocked: RetrievalBudgetRejected) {
            assertEquals("RESEARCH_COMPLETION_CLOUD_RESERVE_REACHED", blocked.code)
        } finally {
            examiner.finish()
        }
        val review = ResearchDispatchScope(runtime, "research-review") { ResearchPhysicalRoute(false, rate) }
        withContext(review) { PhysicalAttemptBoundary.dispatch(receipt()) }
        review.finish()
        assertEquals(300_000L, runtime.snapshot().budget.chargedCloudMicros)
        val writer = ResearchDispatchScope(runtime, "research-report-initial") { ResearchPhysicalRoute(false, rate.copy(inputMicrosPerMillion = rate.inputMicrosPerMillion * 2, outputMicrosPerMillion = rate.outputMicrosPerMillion * 2)) }
        withContext(writer) { PhysicalAttemptBoundary.dispatch(receipt()) }
        writer.finish()
        assertEquals(500_000L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(4, runtime.snapshot().budget.physicalAttempts)
        assertEquals(0, runtime.scheduler.observation().activeInference)
    }

    @Test fun completionBlockerStopsAcquisitionAndCanOnlyBeRecheckedByANewerAttempt() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val blocked = ResearchCompletionFeasibility(policyDigest = policy.digest(), writerReserveMicros = 100_000, blocker = "RESEARCH_COMPLETION_PRICE_UNKNOWN", attemptId = "attempt-1", attemptGeneration = 1)
        runtime.protectCompletion(blocked)
        runtime.protectCompletion(blocked.copy(blocker = null))
        try {
            runtime.reserveAcquisition(true)
            fail("Unavailable completion must stop optional acquisition before a page is charged")
        } catch (failure: PhysicalAttemptRejected) {
            assertEquals("RESEARCH_COMPLETION_PRICE_UNKNOWN", failure.reason)
        }
        assertEquals(0, runtime.snapshot().budget.pagesReserved)
        runtime.protectCompletion(blocked.copy(blocker = null, writerReserveMicros = 1, attemptId = "attempt-2", attemptGeneration = 2))
        runtime.protectCompletion(blocked)
        runtime.requireAdmission()
        assertEquals(100_000L, runtime.snapshot().completionFeasibility?.writerReserveMicros)
        assertEquals(2L, runtime.snapshot().completionFeasibility?.attemptGeneration)
        assertEquals(0L, runtime.snapshot().budget.chargedCloudMicros)
        assertEquals(policy.deadlineAtMillis, runtime.snapshot().deadlineAtMillis)
    }

    @Test fun unpricedJournalCanSavePagesButCannotRunInferenceOrTransferAdmission() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val blocked = ResearchCompletionFeasibility(policyDigest = policy.digest(), blocker = "RESEARCH_COMPLETION_PRICE_UNKNOWN", attemptId = "attempt-1", attemptGeneration = 1)
        runtime.protectCompletion(blocked)
        runtime.collectWithoutInference("attempt-1", 1)
        runtime.reserveAcquisition(true)
        for (completion in listOf(false, true)) {
            val failure = runCatching { runtime.awaitAdmission(completion, model = true) }.exceptionOrNull()
            assertEquals(blocked.blocker, (failure as? PhysicalAttemptRejected)?.reason)
        }
        runtime.protectCompletion(blocked.copy(attemptId = "attempt-2", attemptGeneration = 2))
        val stale = runCatching { runtime.reserveAcquisition(true) }.exceptionOrNull()
        assertEquals(blocked.blocker, (stale as? PhysicalAttemptRejected)?.reason)
        assertEquals(1, runtime.snapshot().budget.pagesReserved)
        assertEquals(0L, runtime.snapshot().budget.chargedCloudMicros)
    }

    @Test fun corruptCompletionReceiptsCannotBeInstalledOrRestored() = runBlocking {
        val policy = policy()
        val runtime = ResearchRootRuntime(policy, initial(policy), {}, { 1000 })
        val valid = ResearchCompletionFeasibility(policyDigest = policy.digest())
        for (receipt in listOf(valid.copy(policyDigest = "wrong"), valid.copy(writerReserveMicros = -1), valid.copy(writerReserveMicros = Long.MAX_VALUE, requiredReviewReserveMicros = 1), valid.copy(completionWindowMillis = -1), valid.copy(attemptGeneration = 1), valid.copy(blocker = "untyped secret text"))) {
            assertTrue(runCatching { runtime.protectCompletion(receipt) }.isFailure)
            assertTrue(runCatching { ResearchRootRuntime(policy, initial(policy).copy(completionFeasibility = receipt), {}, { 1000 }) }.isFailure)
        }
        assertEquals(0, runtime.snapshot().budget.physicalAttempts)
    }
}
