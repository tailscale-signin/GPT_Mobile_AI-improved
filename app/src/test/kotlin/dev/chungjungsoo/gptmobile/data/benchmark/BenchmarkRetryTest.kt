package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.audit.AppAuditModelBenchmarkBinding
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRetryTest {
    private val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val profile = PlatformV2(uid = "profile", name = "Profile", model = "model")
    private val failure = BenchmarkFailure("HTTP_400", "provider_request", "Invalid schema: object schema missing properties.")

    private fun saved() = BenchmarkBatch(
        "old-batch", BenchmarkMode.STANDARD, 1,
        listOf(BenchmarkQueueItem(0, profile, "old-run", "old-config", BenchmarkQueueState.FAILED, 2, 3, failure, "json", 0, resumeCommittedCases = true)),
        state = BenchmarkBatchState.COMPLETED_WITH_FAILURES,
        suiteVersion = 14,
        endedAt = 3,
        fixtureRotationSeed = 17,
        caseManifest = benchmarkSuiteForVersion(14, BenchmarkMode.STANDARD, 17),
        executionPolicy = policy,
        redactedEndpointProfileUids = setOf(profile.uid)
    )

    @Test fun currentSuiteCreatesNewLinkedExperimentWithoutRewritingTheFailedManifest() {
        val previous = saved()
        val oldManifest = previous.caseManifest
        val eligible = previous.items.map { it.copy(profile = profile.copy(model = "current-model"), configKey = "current-config") }
        val ids = listOf("new-batch", "new-run").iterator()
        val next = benchmarkRetryBatch(previous, eligible, 100, "current-environment", policy, currentSuite = true, newId = ids::next)

        assertEquals(BenchmarkSuiteRegistry.VERSION, next.suiteVersion)
        assertEquals("new-batch", next.id)
        assertEquals("old-batch", next.retryOfBatchId)
        assertEquals(100L, next.createdAt)
        assertEquals(BenchmarkBatchState.QUEUED, next.state)
        assertEquals(BenchmarkSuiteRegistry.cases(BenchmarkMode.STANDARD, 17), next.caseManifest)
        assertNotEquals(oldManifest, next.caseManifest)
        assertNull(next.replayManifestIssue())
        assertEquals(14, previous.suiteVersion)
        assertEquals(oldManifest, previous.caseManifest)
        assertEquals("{\"type\":\"object\"}", previous.caseManifest!!.single { it.id == "json" }.responseSchemaJson)
        assertEquals(failure, previous.items.single().failure)
        val item = next.items.single()
        assertEquals("new-run", item.runId)
        assertEquals("old-run", item.retryOfRunId)
        assertEquals("current-model", item.profile.model)
        assertEquals("current-config", item.configKey)
        assertEquals(BenchmarkQueueState.QUEUED, item.state)
        assertNull(item.failure)
        assertNull(item.startedAt)
        assertNull(item.endedAt)
        assertNull(item.activeCaseId)
        assertFalse(item.resumeCommittedCases)
        assertTrue(next.redactedEndpointProfileUids.isEmpty())
    }

    @Test fun profileRepairCannotIncludeOtherFailuresIgnoreCooldownOrGuessDuplicateIdentity() {
        val original = saved()
        val other = original.items.single().copy(ordinal = 1, runId = "other-run", profile = profile.copy(uid = "other"))
        val batch = original.copy(items = original.items + other)
        assertEquals(listOf("old-run"), batch.retryCandidates(100, "old-run").map { it.runId })
        assertEquals(listOf("old-run", "other-run"), batch.retryCandidates(100).map { it.runId })
        assertTrue(batch.retryCandidates(100, "missing-run").isEmpty())
        assertTrue(batch.copy(items = batch.items + original.items).retryCandidates(100, "old-run").isEmpty())
        val cooling = batch.copy(items = batch.items.map { if (it.runId == "old-run") it.copy(failure = failure.copy(nextEligibleAt = 200)) else it })
        assertTrue(cooling.retryCandidates(100, "old-run").isEmpty())
        assertEquals(listOf("old-run"), cooling.retryCandidates(200, "old-run").map { it.runId })
    }

    @Test fun invalidSavedSchemaCannotBeReplayedAsAnExactRetest() {
        val previous = saved()
        assertTrue(previous.replayManifestIssue()!!.startsWith("FIXTURE_INVALID"))
        val result = runCatching { benchmarkRetryBatch(previous, previous.items, 100, "environment", policy) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("FIXTURE_INVALID"))
        assertEquals(BenchmarkBatchState.COMPLETED_WITH_FAILURES, previous.state)
    }

    @Test fun missingFrozenManifestStillChecksTheSavedVersionBeforeReplay() {
        val previous = saved().copy(caseManifest = null)
        assertTrue(previous.replayManifestIssue()!!.startsWith("FIXTURE_INVALID"))
        assertNull(benchmarkRetryBatch(previous, previous.items, 100, "environment", policy, currentSuite = true).replayManifestIssue())
    }

    @Test fun validSavedRetestPreservesItsManifestVersionAndRotation() {
        val previous = saved().copy(caseManifest = listOf(BenchmarkCase("text", "Text", "task", "Reply READY", "READY")))
        val next = benchmarkRetryBatch(previous, previous.items, 100, "environment", policy)
        assertEquals(previous.suiteVersion, next.suiteVersion)
        assertEquals(previous.caseManifest, next.caseManifest)
        assertEquals(previous.fixtureRotationSeed, next.fixtureRotationSeed)
        assertNotEquals(previous.id, next.id)
        assertNotEquals(previous.items.single().runId, next.items.single().runId)
        assertEquals(previous.items.single().runId, next.items.single().retryOfRunId)
        assertFalse(next.items.single().resumeCommittedCases)
    }

    @Test fun boundAuditCannotSilentlyAcceptANewSuite() {
        val previous = saved()
        val binding = AppAuditModelBenchmarkBinding("audit", "entry", "run-binding", "qualification", profile.uid, "profile-hash", "revision")
        val bound = previous.copy(items = previous.items.map { it.copy(auditModelBinding = binding) })
        assertFalse(bound.supportsCurrentSuiteRetry())
        assertTrue(runCatching { benchmarkRetryBatch(bound, bound.items, 100, "environment", policy, currentSuite = true) }.isFailure)
        assertFalse(previous.copy(mode = BenchmarkMode.GITHUB_INTEGRATION).supportsCurrentSuiteRetry())
        assertFalse(previous.copy(mode = BenchmarkMode.DELEGATION).supportsCurrentSuiteRetry())
    }
}
