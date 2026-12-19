package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptObserver
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RetrievalBudgetTest {
    private val price = ModelPrice("fixture", 1_000_000, 1_000_000, "Fixture rates", 1)
    private fun receipt(output: Long? = 20, prompt: Long = 10, safety: Long = 2) = RequestAdmissionReceipt(
        "retrieval-extract", "fixture-v1", RuntimeFingerprint("profile", "fixture", "credential", "fixture", "fixture", "runtime", "template", "allocation"),
        "permission", prompt, output, safety, 128, CapacityProvenance.DECLARED, TokenMeasurementKind.UTF8_ESTIMATE, true
    )

    private suspend fun rejected(code: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $code")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals(code, error.code)
        }
    }

    @Test
    fun compiledPromptSafetyAndOutputAreReservedBeforeEveryPhysicalRetry() = runBlocking {
        val budget = RetrievalBudget(cloudLimitMicros = 64)
        val scope = RetrievalDispatchScope(budget, price, false) { true }
        withContext(scope) {
            val first = PhysicalAttemptBoundary.dispatch(receipt())
            val retry = PhysicalAttemptBoundary.dispatch(receipt())
            assertTrue(first != retry)
            rejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED") { PhysicalAttemptBoundary.dispatch(receipt()) }
        }
        val result = budget.snapshot()
        assertEquals(2, result.physicalAttempts)
        assertEquals(64L, result.chargedCloudMicros)
        assertEquals(12L, result.attempts.first().inputTokens)
        assertNull(result.measuredCloudMicros)
    }

    @Test
    fun unknownMismatchedOrUnboundedCloudRequestsNeverGetFreeAdmission() = runBlocking {
        val budget = RetrievalBudget()
        rejected("RETRIEVAL_CLOUD_PRICE_UNKNOWN") { budget.reserve("missing", receipt(), null, false) }
        rejected("RETRIEVAL_CLOUD_PRICE_UNKNOWN") { budget.reserve("wrong-model", receipt(), price.copy(model = "other"), false) }
        rejected("RETRIEVAL_CLOUD_PRICE_UNKNOWN") { budget.reserve("no-provenance", receipt(), price.copy(source = ""), false) }
        rejected("RETRIEVAL_CLOUD_PRICE_UNKNOWN") { budget.reserve("unknown-date", receipt(), price.copy(checkedAt = 0), false) }
        rejected("RETRIEVAL_OUTPUT_BOUND_REQUIRED") { budget.reserve("unbounded", receipt(output = null), price, false) }
        rejected("RETRIEVAL_COMPILED_RECEIPT_REQUIRED") { budget.reserve("uncompiled", null, price, false) }
        rejected("RETRIEVAL_TOKEN_BOUND_INVALID") { budget.reserve("overflow", receipt(prompt = Long.MAX_VALUE), price, false) }
        assertEquals(0, budget.snapshot().physicalAttempts)
    }

    @Test
    fun verifiedLocalWorkNeedsNoCloudQuoteButStillHasFiniteAttemptAllowance() = runBlocking {
        val budget = RetrievalBudget(cloudLimitMicros = 0, inferenceLimit = 1)
        budget.reserve("local", receipt(), null, true)
        rejected("RETRIEVAL_INFERENCE_LIMIT") { budget.reserve("retry", receipt(), null, true) }
        assertEquals(0L, budget.snapshot().chargedCloudMicros)
        assertEquals(0L, budget.snapshot().measuredCloudMicros)
    }

    @Test
    fun concurrentWorkersCannotOverdrawOneSharedCloudAllowance() = runBlocking {
        val budget = RetrievalBudget(cloudLimitMicros = 160)
        val admitted = (1..20).map { index ->
            async {
                try {
                    budget.reserve("worker-$index", receipt(), price, false)
                    true
                } catch (_: RetrievalBudgetRejected) {
                    false
                }
            }
        }.awaitAll().count { it }
        assertEquals(5, admitted)
        assertEquals(160L, budget.snapshot().chargedCloudMicros)
    }

    @Test
    fun settingsNarrowAndNeverResetQueriesPagesOrCloudReservations() = runBlocking {
        val budget = RetrievalBudget(cloudLimitMicros = 64, pageLimit = 2, queryLimit = 2)
        assertTrue(budget.reserveQuery())
        assertTrue(budget.reservePage())
        budget.reserve("first", receipt(), price, false)
        budget.narrow(32, 1, 1)
        budget.narrow(1000, 100, 100)
        assertFalse(budget.reserveQuery())
        assertFalse(budget.reservePage())
        rejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED") { budget.reserve("next", receipt(), price, false) }
        assertEquals(32L, budget.snapshot().cloudLimitMicros)
        assertEquals(1, budget.snapshot().pageLimit)
        assertEquals(1, budget.snapshot().queryLimit)
    }

    @Test
    fun persistedUnknownReservationsSurviveRestartAndIntersectNewSettings() = runBlocking {
        var stored = ""
        val first = RetrievalBudget(cloudLimitMicros = 64, pageLimit = 2, persist = { stored = Json.encodeToString(it) })
        first.reserve("attempt", receipt(), price, false)
        first.unknown("attempt")
        assertTrue(first.reservePage())
        val reloaded = RetrievalBudget(cloudLimitMicros = 32, pageLimit = 1, initial = Json.decodeFromString<RetrievalBudgetSnapshot>(stored))
        assertEquals(32L, reloaded.snapshot().chargedCloudMicros)
        assertNull(reloaded.snapshot().measuredCloudMicros)
        assertFalse(reloaded.reservePage())
        rejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED") { reloaded.reserve("new", receipt(), price, false) }
        assertFalse(stored.contains("credential"))
        assertFalse(stored.contains("permission"))
        assertFalse(stored.contains("template"))
    }

    @Test
    fun failureOrUnknownOutcomeKeepsReservationAndCannotBeRefundedAsUnsent() = runBlocking {
        val budget = RetrievalBudget()
        budget.reserve("attempt", receipt(), price, false)
        budget.unknown("attempt")
        budget.notDispatched("attempt")
        assertEquals(32L, budget.snapshot().chargedCloudMicros)
        assertEquals(RetrievalAttemptStatus.UNKNOWN, budget.snapshot().attempts.single().status)
    }

    @Test
    fun onlyAttributedMeasuredCountersSettleOneReservation() = runBlocking {
        val budget = RetrievalBudget()
        val scope = RetrievalDispatchScope(budget, price, false) { true }
        withContext(scope) { PhysicalAttemptBoundary.dispatch(receipt()) }
        scope.finish(5, 3, RetrievalUsageSource.PROVIDER_REPORTED)
        assertEquals(8L, budget.snapshot().measuredCloudMicros)
        assertEquals(0L, budget.snapshot().reservedCloudMicros)
        assertEquals(8L, budget.snapshot().chargedCloudMicros)
    }

    @Test
    fun aggregateRetryCountersAndUnprovenCountersNeverRefundPhysicalAttempts() = runBlocking {
        val budget = RetrievalBudget()
        val scope = RetrievalDispatchScope(budget, price, false) { true }
        withContext(scope) { repeat(2) { PhysicalAttemptBoundary.dispatch(receipt()) } }
        scope.finish(5, 3, RetrievalUsageSource.PROVIDER_REPORTED)
        assertEquals(64L, budget.snapshot().chargedCloudMicros)
        assertTrue(budget.snapshot().attempts.all { it.status == RetrievalAttemptStatus.UNKNOWN })
        val other = RetrievalDispatchScope(budget, price, false) { true }
        withContext(other) { PhysicalAttemptBoundary.dispatch(receipt()) }
        other.finish(1, 1)
        assertEquals(96L, budget.snapshot().chargedCloudMicros)
        assertNull(budget.snapshot().measuredCloudMicros)
    }

    @Test
    fun higherObservedUsageRemainsChargedAndBlocksFollowingCloudRequests() = runBlocking {
        val budget = RetrievalBudget(cloudLimitMicros = 64)
        budget.reserve("attempt", receipt(), price, false)
        budget.settle("attempt", 80, 20, RetrievalUsageSource.GATEWAY_REPORTED)
        assertEquals(100L, budget.snapshot().measuredCloudMicros)
        assertEquals(0L, budget.snapshot().remainingCloudMicros)
        rejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED") { budget.reserve("next", receipt(), price, false) }
    }

    @Test
    fun durableWriteFailureBlocksDispatchAndPoisonsReuseAfterAnUncertainWrite() = runBlocking {
        var attempts = 0
        val budget = RetrievalBudget(persist = {
            attempts++
            throw IllegalStateException("storage failed")
        })
        rejected("RETRIEVAL_LEDGER_UNAVAILABLE") { budget.reserve("first", receipt(), price, false) }
        rejected("RETRIEVAL_LEDGER_UNAVAILABLE") { budget.reserve("next", receipt(), price, false) }
        assertEquals(1, attempts)
        assertEquals(0, budget.snapshot().physicalAttempts)
    }

    @Test
    fun inheritedAuthorizationFailureRefundsOnlyTheUnsentRequest() = runBlocking {
        val budget = RetrievalBudget()
        var observed = false
        val scope = RetrievalDispatchScope(budget, price, false) { true }
        try {
            withContext(scope + PhysicalAttemptBoundary { throw PhysicalAttemptRejected("parent revoked") } + PhysicalAttemptObserver { observed = true }) {
                PhysicalAttemptBoundary.dispatch(receipt())
            }
            fail("Revoked parent authority must stop dispatch")
        } catch (error: PhysicalAttemptRejected) {
            assertEquals("parent revoked", error.reason)
        }
        assertFalse(observed)
        assertEquals(0L, budget.snapshot().chargedCloudMicros)
        assertEquals(RetrievalAttemptStatus.NOT_DISPATCHED, budget.snapshot().attempts.single().status)
    }

    @Test
    fun revocationWhilePersistingCannotPassThePhysicalBoundary() = runBlocking {
        var enabled = true
        var observed = false
        val budget = RetrievalBudget(persist = { enabled = false })
        val scope = RetrievalDispatchScope(budget, price, false) { enabled }
        try {
            withContext(scope + PhysicalAttemptObserver { observed = true }) { PhysicalAttemptBoundary.dispatch(receipt()) }
            fail("The live permission check must run after durable reservation")
        } catch (error: PhysicalAttemptRejected) {
            assertEquals("RETRIEVAL_AUTHORIZATION_CHANGED", error.reason)
        }
        assertFalse(observed)
        assertEquals(0L, budget.snapshot().chargedCloudMicros)
    }

    @Test
    fun cancellationDuringDurableAdmissionCompletesLedgerThenReleasesProvenUnsentReservation() = runBlocking {
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var first = true
        val budget = RetrievalBudget(persist = {
            if (first) {
                first = false
                saving.complete(Unit)
                release.await()
            }
        })
        var sent = false
        val worker = launch(RetrievalDispatchScope(budget, price, false) { true }) {
            PhysicalAttemptBoundary.dispatch(receipt())
            sent = true
        }
        saving.await()
        worker.cancel()
        release.complete(Unit)
        worker.join()
        assertFalse(sent)
        assertEquals(0L, budget.snapshot().chargedCloudMicros)
        assertEquals(RetrievalAttemptStatus.NOT_DISPATCHED, budget.snapshot().attempts.single().status)
    }

    @Test
    fun cancellationAfterDispatchDoesNotInventAnUnsentRefund() = runBlocking {
        val budget = RetrievalBudget()
        val scope = RetrievalDispatchScope(budget, price, false) { true }
        try {
            withContext(scope) {
                PhysicalAttemptBoundary.dispatch(receipt())
                throw CancellationException("cancelled after sending")
            }
        } catch (_: CancellationException) {
            scope.finish()
        }
        assertEquals(32L, budget.snapshot().chargedCloudMicros)
        assertNull(budget.snapshot().measuredCloudMicros)
    }

    @Test
    fun duplicateAttemptIdentityCannotDispatchTwiceOrOverwriteARecordedCharge() = runBlocking {
        val budget = RetrievalBudget()
        budget.reserve("attempt", receipt(), price, false)
        rejected("RETRIEVAL_DUPLICATE_ATTEMPT") { budget.reserve("attempt", receipt(), price, false) }
        budget.notDispatched("attempt")
        rejected("RETRIEVAL_DUPLICATE_ATTEMPT") { budget.reserve("attempt", receipt(), price, false) }
        assertEquals(0L, budget.snapshot().chargedCloudMicros)
    }
}
