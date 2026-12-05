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
}
