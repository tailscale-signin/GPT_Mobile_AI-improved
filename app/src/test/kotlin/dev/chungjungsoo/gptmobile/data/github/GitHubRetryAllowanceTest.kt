package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRetryAllowanceTest {
    @Test fun httpAndToolRecoveryShareOneAggregateAllowanceAcrossTargets() {
        val ledger = GitHubRetryAllowance(null, "task") { 1000 }
        val original = ledger.operation("read-identity", 20_000)
        original.claim("/repository")
        original.claim("/repository")
        val restoredTool = ledger.operation("read-identity", 20_000)
        restoredTool.claim("/contents")
        restoredTool.claim("/contents")
        assertTrue(runCatching { original.claim("/repository") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        assertEquals(JsonPrimitive(2), restoredTool.receipt()["retries_used"])
        assertEquals(JsonPrimitive(4), restoredTool.receipt()["physical_attempts"])
    }

    @Test fun aFailedNameLookupOwesNothingButAnEarlierUnansweredSendKeepsItsDebt() {
        val ledger = GitHubRetryAllowance(null, "task") { 1000 }
        val offline = ledger.operation("offline", 20_000)
        repeat(6) { offline.neverSent("/read", offline.claim("/read")) }
        assertEquals(JsonPrimitive(0), offline.receipt()["retries_used"])
        assertEquals(JsonPrimitive(6), offline.receipt()["physical_attempts"])
        val sent = ledger.operation("sent", 20_000)
        sent.claim("/read")
        repeat(4) { sent.neverSent("/read", sent.claim("/read")) }
        assertEquals(JsonPrimitive(0), sent.receipt()["retries_used"])
        sent.claim("/read")
        sent.claim("/read")
        assertEquals(JsonPrimitive(2), sent.receipt()["retries_used"])
        assertTrue(runCatching { sent.claim("/read") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        // Only the claim that failed its lookup can be settled, and only once.
        sent.neverSent("/read", 1)
        sent.neverSent("/read", null)
        assertEquals(JsonPrimitive(2), sent.receipt()["retries_used"])
    }

    @Test fun completedObservationsPermitHealthyPollingWithoutResettingFailureDebt() {
        val ledger = GitHubRetryAllowance(null, "task") { 1000 }
        val scope = ledger.operation("watch", 20_000)
        repeat(10) {
            scope.claim("/checks")
            scope.observed("/checks", 200)
        }
        assertEquals(JsonPrimitive(0), scope.receipt()["retries_used"])
        scope.claim("/checks")
        scope.observed("/checks", 503)
        scope.claim("/checks")
        scope.observed("/checks", 200)
        assertEquals(JsonPrimitive(1), scope.receipt()["retries_used"])
    }

    @Test fun serverCooldownAndAbsoluteDeadlineCannotBeRenewedByAContinuation() {
        var now = 1000L
        val ledger = GitHubRetryAllowance(null, "task") { now }
        val scope = ledger.operation("read", 3000)
        scope.claim("/read")
        scope.defer(1500)
        val resumed = ledger.operation("read", 60_000)
        assertTrue(runCatching { resumed.claim("/read") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        now = 2500
        resumed.claim("/read")
        now = 4000
        assertTrue(runCatching { ledger.operation("read", 60_000).claim("/other") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        assertEquals(JsonPrimitive(4000), resumed.receipt()["deadline_ms"])
    }

    @Test fun aNarrowerParentDeadlineImmediatelyFencesPreviouslyOpenedScopes() {
        var now = 1000L
        val ledger = GitHubRetryAllowance(null, "task") { now }
        val original = ledger.operation("read", 10_000)
        original.claim("/read")
        original.retainCooldown(1100)
        now = 2000
        val narrower = ledger.operation("read", 500)
        assertEquals(JsonPrimitive(2500), original.receipt()["deadline_ms"])
        assertEquals(JsonPrimitive(2100), narrower.receipt()["retry_not_before_ms"])
        assertEquals(JsonPrimitive(1), narrower.receipt()["physical_attempts"])
        now = 2100
        narrower.claim("/read")
        assertEquals(JsonPrimitive(1), original.receipt()["retries_used"])
        now = 2500
        for (scope in listOf(original, narrower, ledger.operation("read", 60_000))) {
            assertTrue(runCatching { scope.claim("/other") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertEquals(JsonPrimitive(2500), scope.receipt()["deadline_ms"])
        }
    }

    @Test fun journalResumeNarrowsTheSameRootAllowanceWithoutRenewingDebtOrDeadline() {
        var now = 1000L
        val ledger = GitHubRetryAllowance(null, "task") { now }
        val original = ledger.operation("read", 20_000)
        original.claim("/read")
        original.claim("/read")
        now = 2000
        val resumed = ledger.resumeOperation(original.rootOperationKey, 750)
        assertEquals(JsonPrimitive(2750), original.receipt()["deadline_ms"])
        assertEquals(JsonPrimitive(1), resumed.receipt()["retries_used"])
        assertEquals(JsonPrimitive(2), resumed.receipt()["physical_attempts"])
        now = 2250
        assertEquals(JsonPrimitive(2750), ledger.resumeOperation(original.rootOperationKey, 60_000).receipt()["deadline_ms"])
        now = 2750
        assertTrue(runCatching { original.claim("/new-target") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        assertTrue(runCatching { resumed.claim("/read") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
    }
}
