package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkQueuePolicyTest {
    @Test fun childAbortsInFirstMiddleAndLastPositionsDoNotCancelIndependentProfiles() = runTest {
        for (failedPosition in 0..2) {
            val executed = mutableListOf<String>()
            val outcomes = listOf("A", "B", "C").mapIndexed { index, profile ->
                benchmarkProfileIsolated(
                    block = {
                        executed += profile
                        if (index == failedPosition) throw CancellationException("Provider child aborted")
                        "COMPLETED"
                    },
                    failed = { failure ->
                        assertTrue(failure is CancellationException)
                        benchmarkFailure(failure).code
                    }
                )
            }
            assertEquals(listOf("A", "B", "C"), executed)
            assertEquals(1, outcomes.count { it == "CHILD_OPERATION_ABORTED" })
            assertEquals(2, outcomes.count { it == "COMPLETED" })
        }
    }

    @Test fun trueParentCancellationNeverStartsAnotherProfileOrRunsFailureRecovery() = runTest {
        val entered = CompletableDeferred<Unit>()
        var recovered = false
        var nextStarted = false
        val parent = launch {
            benchmarkProfileIsolated(
                block = {
                    entered.complete(Unit)
                    awaitCancellation()
                },
                failed = { recovered = true }
            )
            nextStarted = true
        }
        entered.await()
        parent.cancelAndJoin()
        assertFalse(recovered)
        assertFalse(nextStarted)
    }

    @Test fun canonicalStorageFailureCannotBeReclassifiedAsProviderFailure() = runTest {
        var recovered = false
        var nextStarted = false
        try {
            benchmarkProfileIsolated<Unit>(
                block = { throw BenchmarkStorageFailure(IllegalStateException("disk full")) },
                failed = { recovered = true }
            )
            nextStarted = true
        } catch (_: BenchmarkStorageFailure) {
            // The application owner pauses; it never advances an uncertain durable cursor.
        }
        assertFalse(recovered)
        assertFalse(nextStarted)
    }

    @Test fun knownZeroAccuracyIsDifferentFromBlockedOrUnknownAccuracy() {
        fun run(sample: BenchmarkSample) = BenchmarkRun("run", "profile", "Name", "OPENAI", "model", "config", false, BenchmarkMode.QUICK, 1, listOf(sample), plannedTrials = 1)
        val blocked = BenchmarkSample("task", "Task", "task", BenchmarkOutcome.ERROR, requestDispatched = false, failureCategory = "DNS_FAILURE")
        val failed = blocked.copy(outcome = BenchmarkOutcome.FAILED, requestDispatched = true, outputCharacters = 10, terminalReceived = true, failureCategory = "MODEL_QUALITY")
        val unknown = blocked.copy(requestDispatched = null, failureCategory = null)
        fun metrics(sample: BenchmarkSample) = benchmarkMetricResults(listOf(run(sample))).associateBy { it.id }
        assertNull(metrics(blocked).getValue("answer_correctness").value)
        assertEquals(0.0, metrics(blocked).getValue("profile_availability").value!!, .001)
        assertNull(metrics(blocked).getValue("delivery_completion").value)
        assertEquals(0.0, metrics(failed).getValue("answer_correctness").value!!, .001)
        assertEquals(100.0, metrics(failed).getValue("delivery_completion").value!!, .001)
        assertNull(metrics(unknown).getValue("profile_availability").value)
    }

    @Test fun newSuiteUsesCompleteUniqueFixturesAndHistoricalSevenRemainsFrozen() {
        val current = benchmarkSuiteForVersion(8, BenchmarkMode.FULL)
        val historical = benchmarkSuiteForVersion(7, BenchmarkMode.FULL)
        assertEquals(50, current.size)
        assertEquals(50, current.map { it.id }.distinct().size)
        assertEquals(mapOf("speed" to 18, "task" to 10, "json" to 6, "tools" to 10, "intelligence" to 6), current.groupingBy { it.category }.eachCount())
        assertEquals(12, historical.count { it.category == "tools" })
        assertTrue(historical.any { it.id == "context" })
        assertTrue(current.none { it.id == "context" })
        assertTrue(benchmarkSuiteForVersion(999, BenchmarkMode.FULL).isEmpty())
        current.filter { it.category == "json" || it.category == "intelligence" }.forEach { kotlinx.serialization.json.Json.parseToJsonElement(checkNotNull(it.expected)) }
    }

    @Test fun dispatchBoundaryAndHttpRejectionDoNotBecomeExecutedModelCases() {
        val attempted = BenchmarkSample("task", "Task", "task", BenchmarkOutcome.ERROR, physicalRequestIds = listOf("physical-attempt"))
        fun run(sample: BenchmarkSample) = BenchmarkRun("run", "profile", "Name", "LLAMA", "model", "config", false, BenchmarkMode.QUICK, 1, listOf(sample), plannedTrials = 1)
        val unknown = run(attempted)
        assertEquals(0, benchmarkCoverage(unknown).executed)
        assertEquals(0, benchmarkCoverage(unknown).admitted)
        val unknownMetrics = benchmarkMetricResults(listOf(unknown)).associateBy { it.id }
        // An admission identity does not establish that request bytes were dispatched.
        assertEquals(0, unknownMetrics.getValue("delivery_completion").denominator)
        assertNull(unknownMetrics.getValue("delivery_completion").value)
        assertNull(unknownMetrics.getValue("profile_availability").value)
        val dispatched = run(attempted.copy(requestDispatched = true))
        assertEquals(1, benchmarkMetricResults(listOf(dispatched)).single { it.id == "delivery_completion" }.denominator)
        val responseOnly = run(attempted.copy(providerHttpStatus = 400, requestAdmitted = false))
        assertEquals(1, benchmarkMetricResults(listOf(responseOnly)).single { it.id == "delivery_completion" }.denominator)
        assertEquals(0, benchmarkCoverage(responseOnly).executed)
        val rejected = run(attempted.copy(providerHttpStatus = 400, requestAdmitted = false, requestDispatched = true))
        assertEquals(0, benchmarkCoverage(rejected).executed)
        assertEquals(0, benchmarkCoverage(rejected).executionUnknown)
        val rejectedMetrics = benchmarkMetricResults(listOf(rejected)).associateBy { it.id }
        assertEquals(1, rejectedMetrics.getValue("delivery_completion").denominator)
        assertEquals(0, rejectedMetrics.getValue("delivery_completion").numerator)
        assertEquals(0.0, rejectedMetrics.getValue("delivery_completion").value!!, .001)
        assertEquals(0.0, rejectedMetrics.getValue("profile_availability").value!!, .001)
        val uncertain = run(attempted.copy(providerHttpStatus = 500, requestDispatched = true))
        assertEquals(0, benchmarkCoverage(uncertain).executed)
        assertEquals(1, benchmarkCoverage(uncertain).executionUnknown)
    }

    @Test fun onlyExactRemoteBetweenCaseCheckpointCanResume() {
        val plan = listOf(
            BenchmarkCase("first", "First", "task", "Reply READY", "READY"),
            BenchmarkCase("second", "Second", "task", "Reply OK", "OK")
        )
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(name = "Remote", compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.OPENROUTER, model = "model")
        val item = BenchmarkQueueItem(0, profile, "run", "configuration", state = BenchmarkQueueState.RUNNING)
        val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
        val batch = BenchmarkBatch("batch", BenchmarkMode.STANDARD, 1, listOf(item), caseManifest = plan, executionPolicy = policy)
        val sample = BenchmarkSample(
            "first",
            "First",
            "task",
            BenchmarkOutcome.PASSED,
            requestDispatched = true,
            terminalReceived = true,
            cleanupReceipt = "not_required",
            attemptId = "attempt",
            fixtureContentHash = plan[0].contentHash,
            validatorVersion = plan[0].validatorVersion
        )
        val attempt = BenchmarkAttempt("attempt", "batch", 0, "run", "first", 0, 1, 2, state = "TERMINAL", requestDispatched = true, dispatchUncertain = false, sample = sample)
        val run = BenchmarkRun(
            "run",
            profile.uid,
            "Remote",
            "OPENROUTER",
            "model",
            "configuration",
            false,
            BenchmarkMode.STANDARD,
            1,
            samples = listOf(sample),
            appCommit = "revision",
            batchId = batch.id,
            plannedTrials = plan.size,
            caseManifest = plan,
            fixtureManifestHash = benchmarkHash(plan.joinToString("\n") { it.id + it.prompt + it.expected }),
            fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY,
            executionPolicy = policy,
            readiness = BenchmarkReadinessReceipt(1, 2, listOf(BenchmarkReadinessCheck("tools", BenchmarkReadinessStatus.PASSED)), setOf("tools")),
            preparation = BenchmarkPreparationReceipt("prep", "preflight", "COMPLETED", 1, endedAt = 2)
        )
        assertTrue(benchmarkCanResumeCommittedCases(batch, item, run, listOf(attempt), "revision"))
        assertFalse(benchmarkCanResumeCommittedCases(batch, item, run, listOf(attempt.copy(dispatchUncertain = true)), "revision"))
        assertFalse(benchmarkCanResumeCommittedCases(batch, item.copy(activeCaseId = "second"), run, listOf(attempt), "revision"))
        assertFalse(benchmarkCanResumeCommittedCases(batch, item, run, listOf(attempt), "changed"))
        assertFalse(benchmarkCanResumeCommittedCases(batch.copy(stopOrigin = BenchmarkStopOrigin.USER_STOP), item, run, listOf(attempt), "revision"))
        assertFalse(benchmarkCanResumeCommittedCases(batch, item, run, emptyList(), "revision"))
    }

}
