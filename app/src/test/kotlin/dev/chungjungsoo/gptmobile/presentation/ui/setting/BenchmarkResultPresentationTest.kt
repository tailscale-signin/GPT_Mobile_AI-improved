package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatch
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFailure
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueueItem
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueueState
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessCheck
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkResultPresentationTest {
    @Test fun legacyReadinessFailureWinsOverPendingToolMessageAndSkippedCase() {
        val profile = PlatformV2(uid = "p", name = "Profile", model = "model")
        val root = BenchmarkFailure("HTTP_400", "provider_request", "Invalid schema: object schema missing properties.", eventId = "readiness-failure")
        val probe = BenchmarkSample("readiness-json", "JSON readiness", "json", BenchmarkOutcome.ERROR, failure = root, failureCategory = root.code, requestDispatched = true, providerHttpStatus = 400)
        val skipped = BenchmarkSample("json", "JSON", "json", BenchmarkOutcome.SKIPPED, failure = BenchmarkFailure("RUN_STOPPED_BY_FAILURE", "not_started", "Not run."), requestDispatched = false, dispositionOnly = true)
        val run = BenchmarkRun(
            "failed", "p", profile.name, "OPENROUTER", profile.model, "config", false, BenchmarkMode.STANDARD, 1000,
            samples = listOf(skipped), state = "FAILED", stoppedReason = "Awaiting the authorized offline fixture tool workflow",
            readiness = BenchmarkReadinessReceipt(
                1000,
                2000,
                listOf(
                    BenchmarkReadinessCheck("tools", BenchmarkReadinessStatus.UNKNOWN, "Awaiting the authorized offline fixture tool workflow"),
                    BenchmarkReadinessCheck("json:schema", BenchmarkReadinessStatus.FAILED, "Three probes were not established.", sample = probe)
                ),
                setOf("tools", "json:schema")
            )
        )
        val result = benchmarkResultPresentations(listOf(profile), listOf(run), emptyList(), emptyList()).single { it.mode == BenchmarkMode.STANDARD }
        assertEquals(root, result.failure)
        assertEquals(root, result.setupFailure)
        assertNull(result.attemptScore?.overall)
        assertTrue(result.intelligence?.accuracyPercent == null)
        val batch = BenchmarkBatch("batch", BenchmarkMode.STANDARD, 1000, listOf(BenchmarkQueueItem(0, profile, run.id, "config", BenchmarkQueueState.FAILED, failure = skipped.failure)))
        assertEquals(root, benchmarkBatchResults(batch, listOf(run)).single().failure)
    }

    @Test fun openingSavedAuditUsesItsOriginalProfileAndRunDespiteNewerEvidence() {
        val profile = PlatformV2(uid = "p", name = "Original profile", model = "original-model")
        val policy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1
        val old = BenchmarkRun("old", "p", profile.name, "OPENAI", profile.model, "old-config", false, BenchmarkMode.GITHUB_INTEGRATION, 1000, executionPolicy = policy)
        val newer = old.copy(id = "new", profileName = "Renamed profile", model = "changed-model", startedAt = 3000)
        val batch = BenchmarkBatch("saved", BenchmarkMode.GITHUB_INTEGRATION, 1000, listOf(BenchmarkQueueItem(0, profile, old.id, "old-config", BenchmarkQueueState.COMPLETED)), executionPolicy = policy)
        val result = benchmarkBatchResults(batch, listOf(old, newer)).single()
        assertEquals("old", result.latestRun?.id)
        assertEquals("Original profile", result.profileName)
        assertEquals("original-model", result.latestRun?.model)
        assertEquals("COMPLETED", result.status)
    }

    @Test fun savedAuditWithoutARetainedRunStillShowsItsOwnBlockedAttempt() {
        val profile = PlatformV2(uid = "deleted", name = "Deleted profile", model = "model")
        val item = BenchmarkQueueItem(0, profile, "missing", "config", BenchmarkQueueState.BLOCKED, failure = BenchmarkFailure("REASONING_OFF_UNSUPPORTED", "admission", "Unsupported"))
        val batch = BenchmarkBatch("saved", BenchmarkMode.GITHUB_INTEGRATION, 1000, listOf(item), executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1)
        val result = benchmarkBatchResults(batch, emptyList()).single()
        assertEquals("BLOCKED", result.status)
        assertEquals("Deleted profile", result.profileName)
        assertNull(result.latestRun)
        assertNull(result.attemptScore)
        assertEquals("REASONING_OFF_UNSUPPORTED", result.failure?.code)
    }

    @Test fun profileIndependentAuditNeverCreatesAModelScorePopulation() {
        val profile = PlatformV2(uid = "p", name = "Profile", model = "model")
        val run = auditRun(listOf(auditEntry("storage")))
        val batch = BenchmarkBatch(run.id, BenchmarkMode.APP_AUDIT, run.startedAtEpochMs, emptyList(), audit = run)
        val results = benchmarkResultPresentations(listOf(profile), emptyList(), listOf(batch), emptyList())
        assertTrue(results.none { it.mode == BenchmarkMode.APP_AUDIT })
        assertTrue(results.any { it.mode == BenchmarkMode.QUICK && it.profileUid == profile.uid })
        assertTrue(benchmarkResultPresentations(emptyList(), emptyList(), listOf(batch), emptyList()).isEmpty())
    }

    @Test fun blockedQueueItemWithoutARunOrScoreStillSupersedesAnOlderAttempt() {
        val profile = PlatformV2(uid = "p", name = "Profile", model = "model")
        val noHistory = profile.copy(uid = "q", name = "Untested")
        val old = BenchmarkRun("old", "p", "Profile", "OPENAI", "model", "old-config", false, BenchmarkMode.QUICK, 1000)
        val item = BenchmarkQueueItem(0, profile, "blocked", "new-config", BenchmarkQueueState.BLOCKED, failure = BenchmarkFailure("POLICY_BLOCKED", "admission", "Profile no longer authorized."))
        val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 2000, listOf(item))
        val results = benchmarkResultPresentations(listOf(profile, noHistory), listOf(old), listOf(batch), emptyList()).filter { it.mode == BenchmarkMode.QUICK }
        val blocked = results.single { it.profileUid == "p" }
        assertEquals("BLOCKED", blocked.status)
        assertEquals("admission", blocked.failure?.stage)
        assertNull(blocked.latestRun)
        assertTrue(blocked.attemptMetrics.isEmpty())
        assertEquals("blocked", blocked.latestQueueItem?.runId)
        val untested = results.single { it.profileUid == "q" }
        assertEquals("NOT_ATTEMPTED", untested.status)
        assertTrue(untested.attemptMetrics.isEmpty())
    }

    @Test fun aBlockedProfilePolicyRunDoesNotHideTheCapabilityAttemptOrAdoptLegacyPolicy() {
        val profile = PlatformV2(uid = "p", name = "Profile", model = "model")
        val legacy = BenchmarkRun("legacy", "p", "Profile", "OPENAI", "model", "old-config", false, BenchmarkMode.QUICK, 1000)
        val capability = legacy.copy(id = "capability", startedAt = 2000, executionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1)
        val blocked = BenchmarkQueueItem(0, profile, "saved-settings-blocked", "profile-config", BenchmarkQueueState.BLOCKED, failure = BenchmarkFailure("POLICY_BLOCKED", "admission", "Profile no longer authorized."))
        val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 3000, listOf(blocked), executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1)
        val results = benchmarkResultPresentations(listOf(profile), listOf(legacy, capability), listOf(batch), emptyList()).filter { it.mode == BenchmarkMode.QUICK }
        assertEquals(3, results.size)
        assertEquals(3, results.map { it.identity }.distinct().size)
        assertEquals("legacy", results.single { it.executionPolicy == null }.latestRun?.id)
        assertEquals("capability", results.single { it.executionPolicy == BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1 }.latestRun?.id)
        val savedSettings = results.single { it.executionPolicy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 }
        assertEquals("BLOCKED", savedSettings.status)
        assertNull(savedSettings.latestRun)
        assertNull(savedSettings.retainedScore)
        assertNull(savedSettings.lastVerified)
    }
}
