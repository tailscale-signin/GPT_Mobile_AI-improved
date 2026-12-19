package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRetryIntegrationTest {
    private fun failure() = AgentToolResult("read", ToolResultContent.Text("Retained read failed"), true, errorCode = "RETRY_ALLOWANCE_EXHAUSTED", dispatched = false)

    @Test fun anOlderSuccessfulResponseCannotSettleANewerUnansweredAttempt() = runTest {
        val store = GitHubRetryAllowance(null, "task") { 1000 }
        val older = store.operation("read", 60_000)
        val newer = store.operation("read", 60_000)
        val originalClaim = older.claim("/repository")
        newer.claim("/repository")
        older.observed("/repository", 200, originalClaim)
        newer.claim("/repository")
        assertEquals(JsonPrimitive(2), newer.receipt()["retries_used"])
        assertTrue(runCatching { newer.claim("/repository") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
    }

    @Test fun lateReorderedHeadersCannotReplaceTheNewestResponseForTheSameTarget() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 }.operation("read", 60_000)
        withContext(allowance) {
            GitHubReadRetry.run {
                val first = GitHubDispatchAccounting.started(false, "/repository")
                val second = GitHubDispatchAccounting.started(false, "/repository")
                GitHubDispatchAccounting.responded(false, 503, second)
                GitHubDispatchAccounting.responded(false, 200, first)
                "both bodies received"
            }
        }
        allowance.claim("/repository")
        assertEquals(JsonPrimitive(2), allowance.receipt()["retries_used"])
    }

    @Test fun longServerCooldownIsRetainedByTheOriginalDispatchReceiptWithoutInlineWait() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 + testScheduler.currentTime }.operation("read", 20_000)
        val accounting = GitHubDispatchAccounting(record = {})
        val rejected = GitHubReadRetry.HttpFailure(503, "90")
        val observed = runCatching {
            withContext(accounting + allowance) {
                GitHubReadRetry.run {
                    val id = GitHubDispatchAccounting.started(false, "/repository")
                    GitHubDispatchAccounting.responded(false, 503, id)
                    throw rejected
                }
            }
        }.exceptionOrNull()
        assertSame(rejected, observed)
        assertEquals(0L, testScheduler.currentTime)
        assertTrue(allowance.hasDispatchIntent)
        val result = accounting.finish(failure(), false)
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive(91_000), result.executionReceipt?.get("retry_not_before_ms"))
        assertEquals(allowance.receipt(), result.executionReceipt?.get("retry_allowance"))
        assertEquals(JsonPrimitive(21_000), allowance.receipt()["deadline_ms"])
    }

    @Test fun longCircuitCooldownIsRetainedEvenWhenNoPhysicalRequestStarted() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 }.operation("read", 120_000)
        val accounting = GitHubDispatchAccounting(record = {})
        val rejected = GitHubRequestCircuit.Open(90_000)
        val observed = runCatching { withContext(accounting + allowance) { GitHubReadRetry.run<Unit> { throw rejected } } }.exceptionOrNull()
        assertSame(rejected, observed)
        assertFalse(allowance.hasDispatchIntent)
        assertEquals(0L, testScheduler.currentTime)
        val result = accounting.finish(failure(), false)
        assertFalse(result.dispatched)
        assertEquals(JsonPrimitive(91_000), result.executionReceipt?.get("retry_not_before_ms"))
        assertEquals(JsonPrimitive(0), (result.executionReceipt?.get("retry_allowance") as? JsonObject)?.get("physical_attempts"))
    }

    @Test fun refusalByTheLocalReadBudgetDoesNotSpendAnotherDurableAttempt() = runTest {
        val store = GitHubRetryAllowance(null, "task") { 1000 }
        val allowance = store.operation("read", 20_000)
        val accounting = GitHubDispatchAccounting(record = {}, maxReadRequests = 1)
        withContext(accounting + allowance) {
            GitHubDispatchAccounting.started(false, "/repository")
            val rejection = runCatching { GitHubDispatchAccounting.started(false, "/repository") }.exceptionOrNull()
            assertTrue(rejection is GitHubReadRequestBudgetExceeded)
        }
        assertEquals(JsonPrimitive(1), allowance.receipt()["physical_attempts"])
        assertEquals(JsonPrimitive(0), allowance.receipt()["retries_used"])
        assertTrue(accounting.finish(failure(), false).dispatched)
        // Historical attempts do not claim that a newly created continuation sent bytes.
        assertFalse(store.operation("read", 20_000).hasDispatchIntent)
    }

    @Test fun exhaustedPhysicalRetriesRemainDispatchedAndRetainTheirAllowanceReceipt() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 + testScheduler.currentTime }.operation("read", 60_000)
        val accounting = GitHubDispatchAccounting(record = {})
        val observed = runCatching {
            withContext(accounting + allowance) {
                repeat(4) { GitHubDispatchAccounting.started(false, "/repository") }
            }
        }.exceptionOrNull()
        assertTrue(observed is GitHubRetryAllowanceExhausted)
        val result = accounting.finish(failure(), false)
        assertTrue(result.dispatched)
        assertTrue(allowance.hasDispatchIntent)
        assertEquals(JsonPrimitive(3), result.executionReceipt?.get("unobserved_read_requests"))
        assertEquals(JsonPrimitive(2), (result.executionReceipt?.get("retry_allowance") as? JsonObject)?.get("retries_used"))
    }

    @Test fun failedBodyHeadersAreNotSettledByASuccessfulDifferentRetryTarget() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 + testScheduler.currentTime }.operation("read", 60_000)
        val accounting = GitHubDispatchAccounting(record = {})
        var attempts = 0
        withContext(accounting + allowance) {
            GitHubReadRetry.run {
                val path = if (++attempts == 1) "/first" else "/second"
                val id = GitHubDispatchAccounting.started(false, path)
                GitHubDispatchAccounting.responded(false, 200, id)
                if (attempts == 1) throw IOException("response body connection reset")
                "complete second body"
            }
        }
        allowance.claim("/first")
        allowance.claim("/second")
        assertEquals(JsonPrimitive(1), allowance.receipt()["retries_used"])
    }

    @Test fun reorderedResponsesSettleOnlyTheMatchingPhysicalTarget() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 }.operation("read", 60_000)
        withContext(allowance) {
            GitHubReadRetry.run {
                val first = GitHubDispatchAccounting.started(false, "/first")
                val second = GitHubDispatchAccounting.started(false, "/second")
                GitHubDispatchAccounting.responded(false, 200, first)
                GitHubDispatchAccounting.responded(false, 503, second)
                "both bodies received"
            }
        }
        allowance.claim("/first")
        allowance.claim("/second")
        assertEquals(JsonPrimitive(1), allowance.receipt()["retries_used"])
    }

    @Test fun acceptedHeadersWithoutSuccessfulBodyDeliveryRetainRetryDebt() = runTest {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 }.operation("read", 60_000)
        runCatching {
            withContext(allowance) {
                GitHubReadRetry.run {
                    val id = GitHubDispatchAccounting.started(false, "/repository")
                    GitHubDispatchAccounting.responded(false, 200, id)
                    throw SSLException("body transport failed")
                }
            }
        }
        allowance.claim("/repository")
        assertEquals(JsonPrimitive(1), allowance.receipt()["retries_used"])
    }

    @Test fun serverCooldownOutlivingTheAbsoluteDeadlineIsRetainedBeforeRefusal() {
        val allowance = GitHubRetryAllowance(null, "task") { 1000 }.operation("read", 1000)
        assertTrue(runCatching { allowance.defer(7000) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        assertEquals(JsonPrimitive(8000), allowance.receipt()["retry_not_before_ms"])
        assertEquals(JsonPrimitive(2000), allowance.receipt()["deadline_ms"])
    }

    @Test fun epochArithmeticSaturatesAndCannotTurnACooldownIntoThePast() {
        val allowance = GitHubRetryAllowance(null, "task") { Long.MAX_VALUE - 10 }.operation("read", 1000)
        allowance.claim("/repository")
        allowance.retainCooldown(Long.MAX_VALUE)
        assertEquals(JsonPrimitive(Long.MAX_VALUE), allowance.receipt()["deadline_ms"])
        assertEquals(JsonPrimitive(Long.MAX_VALUE), allowance.receipt()["retry_not_before_ms"])
        assertTrue(runCatching { allowance.claim("/repository") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
    }
}
