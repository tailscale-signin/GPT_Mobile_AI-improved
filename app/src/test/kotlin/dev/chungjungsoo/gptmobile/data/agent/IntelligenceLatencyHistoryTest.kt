package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntelligenceLatencyHistoryTest {
    @Test
    fun instantCompactionUsesQualifiedConsistentSlowHistoryAndRollsBackAfterFailure() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        listOf(2500L, 3100L, 3200L, 3400L, 3500L).forEach { history.record("slow", it) }
        listOf(2500L, 2900L, 3200L, 3400L, 6500L).forEach { history.record("variable", it) }
        val slow = WriterLatencyHint(requireNotNull(history.forecast(history.begin("slow"))))
        val variable = WriterLatencyHint(requireNotNull(history.forecast(history.begin("variable"))))
        org.junit.Assert.assertTrue(slow.compactInstantLookup())
        org.junit.Assert.assertFalse(variable.compactInstantLookup())
        history.recordCommittedOutcome(history.begin("slow"), AgentRunStatus.PARTIAL, false, 1000L)
        org.junit.Assert.assertFalse(slow.compactInstantLookup())
        assertNull(history.forecast(history.begin("slow")))
    }

    @Test
    fun insufficientOrDifferentCohortIsUnknown() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(4) { history.record("A", 2000L) }
        assertNull(history.estimate("A"))
        history.record("A", 4100L)
        assertEquals(IntelligenceLatencyEstimate(2000L, 4100L, 5), history.estimate("A"))
        assertNull(history.estimate("B"))
    }

    @Test
    fun rollingBoundsExpiryAndUnstableSamples() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumSamples = 3, maximumCohorts = 1)
        listOf(100L, 200L, 300L).forEach { history.record("A", it) }
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
        history.record("A", 400L)
        assertEquals(IntelligenceLatencyEstimate(200L, 400L, 3), history.estimate("A"))
        history.record("A", 5000L)
        assertNull(history.estimate("A"))
        repeat(3) { history.record("B", 300L) }
        assertNull(history.estimate("A"))
        now = 100L
        assertNull(history.estimate("B"))
    }

    @Test
    fun elapsedAdvisoryNeverPretendsOverdueWorkIsNearlyDone() {
        val estimate = IntelligenceLatencyEstimate(2000L, 4100L, 5)
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 0s · Indicative remaining: 2–5s",
            estimate.liveLabel(0L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 1s · Indicative remaining: 1–4s",
            estimate.liveLabel(1000L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 2s · Within recent range; remaining time uncertain",
            estimate.liveLabel(2000L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 4s · At or beyond recent range; remaining time unknown",
            estimate.liveLabel(4100L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 120s · At or beyond recent range; remaining time unknown",
            estimate.liveLabel(120_000L)
        )
    }

    @Test
    fun subsecondSamplesAndRemainingRangesKeepTheirMeasuredScale() {
        val fast = IntelligenceLatencyEstimate(100L, 800L, 5)
        assertEquals("Recent comparable runs: 100–800ms (5)", fast.label())
        assertEquals(
            "Recent comparable runs: 100–800ms (5) · Elapsed: 50ms · Indicative remaining: 50–750ms",
            fast.liveLabel(50L)
        )
        assertEquals(
            "Recent comparable runs: 100–800ms (5) · Elapsed: 800ms · At or beyond recent range; remaining time unknown",
            fast.liveLabel(800L)
        )
        assertEquals("Recent comparable runs: 500ms–2s (5)", IntelligenceLatencyEstimate(500L, 1500L, 5).label())
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 1s · Indicative remaining: 100ms–3s",
            IntelligenceLatencyEstimate(2000L, 4100L, 5).liveLabel(1900L)
        )
    }

    @Test
    fun settledIncompleteOutcomeRequiresFreshComparableSuccessfulMeasurements() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(5) {
            history.record("A", 2000L)
            history.record("B", 3000L)
        }
        assertEquals(IntelligenceLatencyEstimate(2000L, 2000L, 5), history.estimate("A"))
        history.discard(history.begin("A"))
        assertNull(history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
        repeat(4) { history.record("A", 4000L) }
        assertNull(history.estimate("A"))
        history.record("A", 5000L)
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate("A"))
        history.discard(history.begin("missing"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
    }

    @Test
    fun completionsAdmittedBeforeFailureCannotRestoreTheInvalidatedForecast() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(5) {
            history.record("A", 2000L)
            history.record("B", 3000L)
        }
        val stale = List(5) { history.begin("A") }
        assertEquals(5, history.estimate(stale.first())?.sampleCount)
        history.discard(history.begin("A"))
        stale.forEach { history.record(it, 2000L) }
        assertNull(history.estimate("A"))
        repeat(4) { history.record(history.begin("A"), 4000L) }
        assertNull(history.estimate("A"))
        val current = history.begin("A")
        history.record(current, 5000L)
        assertNull(history.estimate(current))
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate("A"))
        stale.forEach { history.record(it, 2000L) }
        assertNull(history.estimate(stale.first()))
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
    }

    @Test
    fun expiredAndEvictedAdmissionsCannotCreateFreshTimingHistory() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumCohorts = 1)
        val expired = history.begin("A")
        now = 100L
        val evicted = history.begin("A")
        history.record(expired, 100L)
        history.begin("B")
        history.record(evicted, 100L)
        repeat(2) { history.record(history.begin("A"), 200L) }
        history.record(expired, 100L)
        history.record(evicted, 100L)
        assertNull(history.estimate("A"))
        val fresh = history.begin("A")
        history.record(fresh, 300L)
        assertNull(history.estimate(fresh))
        assertEquals(IntelligenceLatencyEstimate(200L, 300L, 3), history.estimate("A"))
        assertNull(history.estimate(expired))
        assertNull(history.estimate(evicted))
    }

    @Test
    fun eachAdmittedRunCanContributeAtMostOneTerminalObservation() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        val first = history.begin("A")
        repeat(5) { history.record(first, 100L) }
        assertNull(history.estimate("A"))
        val second = history.begin("A")
        history.record(second, 200L)
        history.discard(first)
        history.record(history.begin("A"), 300L)
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
        history.record(second, 800L)
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
    }

    @Test
    fun lateIncompleteOutcomesCannotInvalidateNewlyQualifiedCohorts() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumCohorts = 2)
        val expired = history.begin("A")
        now = 100L
        val stale = history.begin("A")
        history.discard(history.begin("A"))
        repeat(3) { history.record("A", 300L) }
        repeat(3) { history.record("B", 400L) }
        history.discard(expired)
        history.discard(stale)
        assertEquals(IntelligenceLatencyEstimate(300L, 300L, 3), history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), history.estimate("B"))
        val evicted = history.begin("C")
        history.begin("D")
        history.begin("A")
        repeat(3) { history.record("C", 500L) }
        history.discard(evicted)
        assertEquals(IntelligenceLatencyEstimate(500L, 500L, 3), history.estimate("C"))
        history.discard(history.begin("C"))
        assertNull(history.estimate("C"))
    }

    @Test
    fun activeForecastCannotBorrowNewEvidenceAfterFailureOrWidening() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumSamples = 6)
        repeat(3) {
            history.record("A", 200L)
            history.record("B", 400L)
        }
        val original = requireNotNull(history.forecast(history.begin("A")))
        val independent = requireNotNull(history.forecast(history.begin("B")))
        assertEquals(IntelligenceLatencyEstimate(200L, 200L, 3), original.currentEstimate())
        history.record("A", 200L)
        assertEquals(IntelligenceLatencyEstimate(200L, 200L, 3), original.currentEstimate())
        history.discard(history.begin("A"))
        assertNull(original.currentEstimate())
        repeat(3) { history.record("A", 200L) }
        assertNull(original.currentEstimate())
        assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), independent.currentEstimate())
        val wider = requireNotNull(history.forecast(history.begin("A")))
        history.record("A", 400L)
        assertNull(wider.currentEstimate())
        val unstable = requireNotNull(history.forecast(history.begin("A")))
        history.record("A", 5000L)
        assertNull(unstable.currentEstimate())
    }

    @Test
    fun activeForecastExpiresEvenWhenTheCohortHasNewIdenticalSamples() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumSamples = 6, maximumCohorts = 2)
        repeat(3) { history.record("A", 400L) }
        val evicted = requireNotNull(history.forecast(history.begin("A")))
        history.begin("B")
        history.begin("C")
        assertNull(evicted.currentEstimate())
        repeat(3) { history.record("A", 400L) }
        assertNull(evicted.currentEstimate())
        val expired = requireNotNull(history.forecast(history.begin("A")))
        now = 50L
        repeat(3) { history.record("A", 400L) }
        assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), expired.currentEstimate())
        now = 100L
        assertNull(expired.currentEstimate())
        assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), history.estimate("A"))
        val active = history.begin("A")
        val terminal = requireNotNull(history.forecast(active))
        history.record(active, 400L)
        assertNull(terminal.currentEstimate())
        assertNull(history.forecast(active))
        val rolling = requireNotNull(history.forecast(history.begin("A")))
        repeat(6) { history.record("A", 400L) }
        assertNull(rolling.currentEstimate())
    }

    @Test
    fun busyCohortCannotExtendAnEarlierAdmissionsLifetime() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3)
        val staleSuccess = history.begin("A")
        val staleFailure = history.begin("A")
        now = 50L
        repeat(3) { history.record("A", 200L) }
        now = 99L
        val current = history.begin("A")
        val historical = IntelligenceLatencyEstimate(200L, 200L, 3)
        assertEquals(historical, history.estimate(staleSuccess))
        assertEquals(historical, history.estimate(current))
        now = 100L
        history.record(staleSuccess, 900L)
        history.discard(staleFailure)
        assertNull(history.estimate(staleSuccess))
        assertNull(history.forecast(staleFailure))
        assertEquals(historical, history.estimate(current))
        assertEquals(historical, history.estimate("A"))
        history.record(current, 300L)
        assertEquals(IntelligenceLatencyEstimate(200L, 300L, 4), history.estimate("A"))
        val currentFailure = history.begin("A")
        history.discard(currentFailure)
        assertNull(history.estimate("A"))
    }

    @Test
    fun committedIncompleteOutcomesInvalidateOnlyTheirOwnTimingCohort() {
        val incomplete = setOf(
            AgentRunStatus.FAILED,
            AgentRunStatus.BLOCKED,
            AgentRunStatus.PARTIAL,
            AgentRunStatus.EVIDENCE_MISSING,
            AgentRunStatus.INTERRUPTED,
            AgentRunStatus.COMPLETED
        )
        for (status in incomplete) {
            val history = IntelligenceLatencyHistory(clockMillis = { 10L })
            repeat(5) {
                history.record("A", 200L)
                history.record("B", 300L)
            }
            val admission = history.begin("A")
            val forecast = requireNotNull(history.forecast(admission))
            history.recordCommittedOutcome(admission, status, false, 100L)
            assertNull(forecast.currentEstimate())
            assertNull(history.estimate("A"))
            assertEquals(IntelligenceLatencyEstimate(300L, 300L, 5), history.estimate("B"))
        }
    }

    @Test
    fun pausedCanceledAndUncommittedAttemptsReleaseTheirForecastWithoutInventingObservations() {
        val neutral = listOf(
            AgentRunStatus.CANCELED,
            AgentRunStatus.WAITING_FOR_APPROVAL,
            AgentRunStatus.WAITING_MEMORY,
            AgentRunStatus.WAITING_PROVIDER_LIMIT,
            AgentRunStatus.WAITING_REMOTE_JOB,
            AgentRunStatus.QUEUED,
            AgentRunStatus.RUNNING
        )
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(5) { history.record("A", 200L) }
        val original = IntelligenceLatencyEstimate(200L, 200L, 5)
        for (status in neutral) {
            val admission = history.begin("A")
            val forecast = requireNotNull(history.forecast(admission))
            history.recordCommittedOutcome(admission, status, false, 900L)
            assertNull(forecast.currentEstimate())
            assertEquals(original, history.estimate("A"))
            history.recordCommittedOutcome(admission, AgentRunStatus.COMPLETED, true, 900L)
            assertEquals(original, history.estimate("A"))
        }
        val uncommitted = history.begin("A")
        val forecast = requireNotNull(history.forecast(uncommitted))
        history.abandon(uncommitted)
        assertNull(forecast.currentEstimate())
        history.recordCommittedOutcome(uncommitted, AgentRunStatus.FAILED, false, 900L)
        assertEquals(original, history.estimate("A"))
        history.recordCommittedOutcome(history.begin("A"), AgentRunStatus.COMPLETED, true, 400L)
        assertEquals(IntelligenceLatencyEstimate(200L, 400L, 6), history.estimate("A"))
    }

    @Test
    fun repeatedForecastRequestsShareTheFirstDecisionAndOriginalEvidence() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumSamples = 6)
        repeat(2) { history.record("A", 6000L) }
        val insufficient = history.begin("A")
        assertNull(history.forecast(insufficient))
        history.record("A", 6000L)
        assertNull(history.forecast(insufficient))

        val admitted = history.begin("A")
        val first = requireNotNull(history.forecast(admitted))
        val original = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        assertEquals(original, first.currentEstimate())
        history.record("A", 6000L)
        org.junit.Assert.assertSame(first, history.forecast(admitted))
        assertEquals(original, history.forecast(admitted)?.currentEstimate())
        org.junit.Assert.assertTrue(WriterLatencyHint(first).compactInstantLookup())

        history.record("A", 7000L)
        assertNull(first.currentEstimate())
        assertNull(history.forecast(admitted))
        org.junit.Assert.assertFalse(WriterLatencyHint(first).compactInstantLookup())
        val independent = requireNotNull(history.forecast(history.begin("A")))
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 5), independent.currentEstimate())
        history.abandon(admitted)
        assertNull(history.forecast(admitted))
    }

    @Test
    fun revokedOrUnreadablePrivacyReleasesOnlyTheOriginalForecast() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val independent = requireNotNull(history.forecast(history.begin("A")))
        for (unreadable in listOf(false, true)) {
            val admission = history.begin("A")
            val original = requireNotNull(history.forecast(admission))
            org.junit.Assert.assertTrue(history.revalidatePrivacy(admission) { true })
            org.junit.Assert.assertSame(original, history.forecast(admission))
            org.junit.Assert.assertFalse(
                history.revalidatePrivacy(admission) {
                    if (unreadable) error("Policy unavailable")
                    false
                }
            )
            assertNull(original.currentEstimate())
            org.junit.Assert.assertFalse(WriterLatencyHint(original).compactInstantLookup())
            assertNull(history.forecast(admission))
            history.recordCommittedOutcome(admission, AgentRunStatus.COMPLETED, true, 9000L)
            assertEquals(expected, history.estimate("A"))
            assertEquals(expected, independent.currentEstimate())
        }
    }

    @Test
    fun cancellationOfPrivacyReadIsPropagatedAndReleasesForecast() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val admission = history.begin("A")
        val forecast = requireNotNull(history.forecast(admission))
        val cancellation = kotlin.coroutines.cancellation.CancellationException("Privacy read canceled")
        val thrown = runCatching { history.revalidatePrivacy(admission) { throw cancellation } }.exceptionOrNull()
        org.junit.Assert.assertSame(cancellation, thrown)
        assertNull(forecast.currentEstimate())
        assertNull(history.forecast(admission))
        assertEquals(IntelligenceLatencyEstimate(6000L, 6000L, 3), history.estimate("A"))
    }

    @Test
    fun invalidCommittedDurationsInvalidateOnlyTheOriginalCohort() {
        for (duration in listOf(-1L, 0L, 86_400_001L, Long.MAX_VALUE)) {
            val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
            repeat(3) {
                history.record("A", 200L)
                history.record("B", 300L)
            }
            val invalid = history.begin("A")
            val otherActive = requireNotNull(history.forecast(history.begin("A")))
            val independent = requireNotNull(history.forecast(history.begin("B")))
            history.recordCommittedOutcome(invalid, AgentRunStatus.COMPLETED, true, duration)
            assertNull(otherActive.currentEstimate())
            assertNull(history.estimate("A"))
            assertEquals(IntelligenceLatencyEstimate(300L, 300L, 3), independent.currentEstimate())
            repeat(3) { history.record("A", 400L) }
            history.recordCommittedOutcome(invalid, AgentRunStatus.COMPLETED, true, duration)
            assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), history.estimate("A"))
        }
        for (duration in listOf(1L, 86_400_000L)) {
            val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
            repeat(3) { history.recordCommittedOutcome(history.begin("A"), AgentRunStatus.COMPLETED, true, duration) }
            assertEquals(IntelligenceLatencyEstimate(duration, duration, 3), history.estimate("A"))
        }
    }

    @Test
    fun localAdmissionRequiresOwnershipAndLivePrivacyBeforeTouchingHistory() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumCohorts = 1)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val active = requireNotNull(history.forecast(history.begin("A")))
        var privacyReads = 0
        var keyReads = 0
        val key = {
            keyReads++
            "B"
        }
        repeat(3) {
            assertNull(
                history.beginLocalExecution(
                    false,
                    {
                        privacyReads++
                        true
                    },
                    key
                )
            )
        }
        assertEquals(0, privacyReads)
        assertEquals(0, keyReads)
        assertNull(
            history.beginLocalExecution(
                true,
                {
                    privacyReads++
                    false
                },
                key
            )
        )
        assertNull(
            history.beginLocalExecution(
                true,
                {
                    privacyReads++
                    error("Policy unavailable")
                },
                key
            )
        )
        val cancellation = kotlin.coroutines.cancellation.CancellationException("Policy read canceled")
        val thrown = runCatching {
            history.beginLocalExecution(
                true,
                {
                    privacyReads++
                    throw cancellation
                },
                key
            )
        }.exceptionOrNull()
        org.junit.Assert.assertSame(cancellation, thrown)
        assertEquals(3, privacyReads)
        assertEquals(0, keyReads)
        assertEquals(expected, active.currentEstimate())
        assertEquals(expected, history.estimate("A"))
        assertNull(history.estimate("B"))
        assertNull(history.beginLocalExecution(true, { true }) { null })
        assertEquals(expected, active.currentEstimate())
        val admitted = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        assertEquals(expected, history.forecast(admitted)?.currentEstimate())
        history.recordCommittedOutcome(admitted, AgentRunStatus.FAILED, false, 9000L)
        assertNull(active.currentEstimate())
        assertNull(history.estimate("A"))
    }

    @Test
    fun privacyRevalidationCannotReviveReleasedExpiredOrEvictedAdmissions() = kotlinx.coroutines.runBlocking {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumCohorts = 2)
        repeat(3) { history.record("A", 6000L) }
        val released = history.begin("A")
        val forecast = requireNotNull(history.forecast(released))
        org.junit.Assert.assertFalse(history.revalidatePrivacy(released) { false })
        var policyReads = 0
        val allow = {
            policyReads++
            true
        }
        org.junit.Assert.assertFalse(history.revalidatePrivacy(released) { allow() })
        assertEquals(0, policyReads)
        assertNull(forecast.currentEstimate())

        val settledDuringRead = history.begin("A")
        org.junit.Assert.assertFalse(
            history.revalidatePrivacy(settledDuringRead) {
                history.abandon(settledDuringRead)
                allow()
            }
        )
        assertEquals(1, policyReads)

        val expired = history.begin("A")
        now = 100L
        repeat(3) { history.record("A", 7000L) }
        org.junit.Assert.assertFalse(history.revalidatePrivacy(expired) { allow() })
        val evicted = history.begin("B")
        history.begin("A")
        history.begin("C")
        org.junit.Assert.assertFalse(history.revalidatePrivacy(evicted) { allow() })
        assertEquals(1, policyReads)
        val fresh = history.begin("A")
        org.junit.Assert.assertTrue(history.revalidatePrivacy(fresh) { allow() })
        assertEquals(2, policyReads)
        assertEquals(IntelligenceLatencyEstimate(7000L, 7000L, 3), history.forecast(fresh)?.currentEstimate())
    }

    @Test
    fun localExecutionForecastCannotBorrowSamplesArrivingAfterAdmission() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumSamples = 6)
        repeat(2) { history.record("A", 6000L) }
        val insufficient = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        history.record("A", 6000L)
        assertNull(history.forecast(insufficient))
        assertNull(history.estimate(insufficient))
        val frozen = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        history.record("A", 6000L)
        val original = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val forecast = requireNotNull(history.forecast(frozen))
        assertEquals(original, forecast.currentEstimate())
        org.junit.Assert.assertSame(forecast, history.forecast(frozen))
        assertEquals(original, history.estimate(frozen))
        val widened = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        history.record("A", 7000L)
        assertNull(history.forecast(widened))
        assertNull(history.estimate(widened))
        assertNull(history.estimate(frozen))
        assertNull(forecast.currentEstimate())
        val fresh = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 5), history.forecast(fresh)?.currentEstimate())
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 5), history.estimate(fresh))
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 5), history.estimate("A"))
    }

    @Test
    fun pendingPrivacyReadsSuspendOnlyTheOriginalForecast() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val independent = requireNotNull(history.forecast(history.begin("A")))
        val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        val forecast = requireNotNull(history.forecast(admission))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Boolean>()
        val read = async {
            history.revalidatePrivacy(admission) {
                started.complete(Unit)
                release.await()
            }
        }
        started.await()
        try {
            assertNull(forecast.currentEstimate())
            assertNull(history.forecast(admission))
            org.junit.Assert.assertFalse(WriterLatencyHint(forecast).compactInstantLookup())
            assertEquals(expected, independent.currentEstimate())
            org.junit.Assert.assertFalse(history.revalidatePrivacy(admission) { true })
            assertNull(forecast.currentEstimate())
        } finally {
            release.complete(true)
        }
        org.junit.Assert.assertTrue(read.await())
        assertEquals(expected, forecast.currentEstimate())
        org.junit.Assert.assertTrue(WriterLatencyHint(forecast).compactInstantLookup())
        org.junit.Assert.assertSame(forecast, history.forecast(admission))

        val denied = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        val deniedForecast = requireNotNull(history.forecast(denied))
        org.junit.Assert.assertFalse(
            history.revalidatePrivacy(denied) {
                org.junit.Assert.assertFalse(history.revalidatePrivacy(denied) { false })
                true
            }
        )
        assertNull(deniedForecast.currentEstimate())
        assertEquals(expected, history.estimate("A"))
    }

    @Test
    fun committedOutcomeCannotAlterHistoryDuringUnresolvedPrivacy() = kotlinx.coroutines.runBlocking {
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        for (status in listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED)) {
            val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
            repeat(3) { history.record("A", 6000L) }
            val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
            val forecast = requireNotNull(history.forecast(admission))
            org.junit.Assert.assertFalse(
                history.revalidatePrivacy(admission) {
                    history.recordCommittedOutcome(admission, status, true, 9000L)
                    true
                }
            )
            assertEquals(expected, history.estimate("A"))
            assertNull(forecast.currentEstimate())

            val normal = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
            org.junit.Assert.assertTrue(history.revalidatePrivacy(normal) { true })
            history.recordCommittedOutcome(normal, AgentRunStatus.COMPLETED, true, 7000L)
            assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 4), history.estimate("A"))
        }
    }

    @Test
    fun ownerDroppingAdmissionCannotReviveRetainedForecastAfterOverlappingPrivacyRead() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val independent = requireNotNull(history.forecast(history.begin("A")))
        val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        val forecast = requireNotNull(history.forecast(admission))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Boolean>()
        val pending = async {
            history.revalidateOwnedPrivacy(admission) {
                started.complete(Unit)
                release.await()
            }
        }
        started.await()
        try {
            org.junit.Assert.assertFalse(history.revalidateOwnedPrivacy(admission) { true })
            assertNull(forecast.currentEstimate())
        } finally {
            release.complete(true)
        }
        org.junit.Assert.assertFalse(pending.await())
        assertNull(history.forecast(admission))
        assertNull(forecast.currentEstimate())
        org.junit.Assert.assertFalse(WriterLatencyHint(forecast).compactInstantLookup())
        history.recordCommittedOutcome(admission, AgentRunStatus.COMPLETED, true, 9000L)
        assertEquals(expected, history.estimate("A"))
        assertEquals(expected, independent.currentEstimate())

        val fresh = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        org.junit.Assert.assertTrue(history.revalidateOwnedPrivacy(fresh) { true })
        assertEquals(expected, history.forecast(fresh)?.currentEstimate())
    }

    @Test
    fun nonCooperativeCanceledAdmissionCannotAllocateOrEvictTimingHistory() = kotlinx.coroutines.runBlocking {
        for (cancelDuringPolicy in listOf(true, false)) {
            val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumCohorts = 1)
            repeat(3) { history.record("A", 6000L) }
            val original = requireNotNull(history.forecast(history.begin("A")))
            var keyReads = 0
            val canceled = async {
                val job = requireNotNull(coroutineContext[Job])
                history.beginLocalExecution(true, {
                    if (cancelDuringPolicy) job.cancel()
                    true
                }) {
                    keyReads++
                    if (!cancelDuringPolicy) job.cancel()
                    "B"
                }
            }
            org.junit.Assert.assertTrue(runCatching { canceled.await() }.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException)
            assertEquals(if (cancelDuringPolicy) 0 else 1, keyReads)
            assertEquals(IntelligenceLatencyEstimate(6000L, 6000L, 3), original.currentEstimate())
            assertNull(history.estimate("B"))
        }
    }

    @Test
    fun canceledAdmissionWaitingForHistoryMonitorCannotEvictExistingCohort() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3, maximumCohorts = 1)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val original = requireNotNull(history.forecast(history.begin("A")))
        val entered = java.util.concurrent.CountDownLatch(1)
        val worker = java.util.concurrent.atomic.AtomicReference<Thread>()
        val canceled = synchronized(history) {
            val job = async(kotlinx.coroutines.Dispatchers.Default) {
                history.beginLocalExecution(true, { true }) {
                    worker.set(Thread.currentThread())
                    entered.countDown()
                    "B"
                }
            }
            org.junit.Assert.assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while (worker.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield()
            }
            org.junit.Assert.assertEquals(Thread.State.BLOCKED, worker.get().state)
            job.cancel()
            job
        }
        org.junit.Assert.assertTrue(runCatching { canceled.await() }.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException)
        assertEquals(expected, original.currentEstimate())
        assertEquals(expected, history.estimate("A"))
        assertNull(history.estimate("B"))
        val admitted = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        assertEquals(expected, history.forecast(admitted)?.currentEstimate())
    }

    @Test
    fun nonCooperativeCanceledPrivacyReadCannotRetainForecast() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        val forecast = requireNotNull(history.forecast(admission))
        val canceled = async {
            val job = requireNotNull(coroutineContext[Job])
            history.revalidatePrivacy(admission) {
                job.cancel()
                true
            }
        }
        org.junit.Assert.assertTrue(runCatching { canceled.await() }.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException)
        assertNull(forecast.currentEstimate())
        assertNull(history.forecast(admission))
        org.junit.Assert.assertFalse(WriterLatencyHint(forecast).compactInstantLookup())
        history.recordCommittedOutcome(admission, AgentRunStatus.COMPLETED, true, 9000L)
        assertEquals(IntelligenceLatencyEstimate(6000L, 6000L, 3), history.estimate("A"))
    }

    @Test
    fun canceledPrivacyReadWaitingForHistoryMonitorCannotRetainForecast() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val independent = requireNotNull(history.forecast(history.begin("A")))
        val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        val forecast = requireNotNull(history.forecast(admission))
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val worker = java.util.concurrent.atomic.AtomicReference<Thread>()
        val canceled = async(kotlinx.coroutines.Dispatchers.Default) {
            history.revalidatePrivacy(admission) {
                worker.set(Thread.currentThread())
                entered.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                true
            }
        }
        try {
            org.junit.Assert.assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            synchronized(history) {
                release.countDown()
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while (worker.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.yield()
                }
                org.junit.Assert.assertEquals(Thread.State.BLOCKED, worker.get().state)
                canceled.cancel()
            }
        } finally {
            release.countDown()
        }
        org.junit.Assert.assertTrue(runCatching { canceled.await() }.exceptionOrNull() is kotlin.coroutines.cancellation.CancellationException)
        assertNull(forecast.currentEstimate())
        assertNull(history.forecast(admission))
        org.junit.Assert.assertFalse(WriterLatencyHint(forecast).compactInstantLookup())
        history.recordCommittedOutcome(admission, AgentRunStatus.COMPLETED, true, 9000L)
        assertEquals(expected, history.estimate("A"))
        assertEquals(expected, independent.currentEstimate())
        val fresh = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        org.junit.Assert.assertTrue(history.revalidatePrivacy(fresh) { true })
        assertEquals(expected, history.forecast(fresh)?.currentEstimate())
    }

    @Test
    fun directAdmissionEstimateRequiresSettledPrivacyAndUnsettledExecution() = kotlinx.coroutines.runBlocking {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) { history.record("A", 6000L) }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val independent = history.begin("A")
        val admission = requireNotNull(history.beginLocalExecution(true, { true }) { "A" })
        assertEquals(expected, history.estimate(admission))
        org.junit.Assert.assertTrue(
            history.revalidatePrivacy(admission) {
                assertNull(history.estimate(admission))
                assertEquals(expected, history.estimate(independent))
                true
            }
        )
        assertEquals(expected, history.estimate(admission))
        org.junit.Assert.assertFalse(history.revalidatePrivacy(admission) { false })
        assertNull(history.estimate(admission))
        val abandoned = history.begin("A")
        history.abandon(abandoned)
        assertNull(history.estimate(abandoned))
        val completed = history.begin("A")
        history.record(completed, 7000L)
        assertNull(history.estimate(completed))
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 4), history.estimate(independent))
        assertEquals(IntelligenceLatencyEstimate(6000L, 7000L, 4), history.estimate("A"))
    }

    @Test
    fun invalidDurationsNeverContribute() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        listOf(-1L, 0L, Long.MAX_VALUE, 100L, 100L).forEach { history.record("A", it) }
        assertNull(history.estimate("A"))
        history.record("A", 100L)
        assertEquals(3, history.estimate("A")?.sampleCount)
    }

    @Test
    fun foreignHistoryCannotReadOrFreezeAnotherOwnersAdmission() {
        val owner = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        val foreign = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        repeat(3) {
            owner.record("A", 6000L)
            foreign.record("A", 2000L)
        }
        val expected = IntelligenceLatencyEstimate(6000L, 6000L, 3)
        val ownAdmission = owner.begin("A")
        val frozen = requireNotNull(owner.forecast(ownAdmission))
        assertNull(foreign.estimate(ownAdmission))
        assertNull(foreign.forecast(ownAdmission))
        assertEquals(expected, owner.estimate(ownAdmission))
        org.junit.Assert.assertSame(frozen, owner.forecast(ownAdmission))

        val notYetFrozen = owner.begin("A")
        assertNull(foreign.estimate(notYetFrozen))
        assertNull(foreign.forecast(notYetFrozen))
        assertEquals(expected, owner.forecast(notYetFrozen)?.currentEstimate())
        assertEquals(IntelligenceLatencyEstimate(2000L, 2000L, 3), foreign.estimate("A"))
        assertEquals(expected, owner.estimate("A"))
    }
}
