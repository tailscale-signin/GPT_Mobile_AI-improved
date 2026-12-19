package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayEngineeringControlPolicyTest {
    private val job = GatewayEngineeringControlPolicy.Snapshot(
        "eng_" + "a".repeat(32), "original-request", "owner/repo", "feature/work", "implement", "IMPLEMENT", 4,
        "b".repeat(40), acceptedOwner = true, supported = true, deadline = 200.0, observedAt = 100.0, pause = null, observationAgeMillis = 0
    )
    private val pending = GatewayEngineeringPause(
        schema = "gateway.engineering-pause.v1", status = "REQUESTED", pauseId = "pause_" + "c".repeat(32),
        jobId = job.jobId, requestId = requireNotNull(job.requestId), repository = job.repository, branch = job.branch,
        taskScope = "implement", checkpointRevision = 4, requestRevision = 3, requestedAt = 90.0, reason = "CURRENT_STEP_ACTIVE"
    )
    private val paused = pending.copy(status = "PAUSED", confirmedRevision = 4, confirmedAt = 95.0, phase = "IMPLEMENT", headSha = job.headSha)

    @Test fun activeAcceptedJobCanRequestPauseWithoutInventingPausedStatus() {
        val result = GatewayEngineeringControlPolicy.present(job)
        assertEquals(GatewayEngineeringControlPolicy.Status.AVAILABLE, result.status)
        assertTrue(result.canPause)
        assertFalse(result.canResume)
        assertFalse(result.canWithdraw)
    }

    @Test fun pendingPauseOffersWithdrawalAndNeverClaimsQuiescence() {
        val result = GatewayEngineeringControlPolicy.present(job.copy(pause = pending))
        assertEquals(GatewayEngineeringControlPolicy.Status.PAUSE_PENDING, result.status)
        assertTrue(result.canWithdraw)
        assertFalse(result.canResume)
        assertFalse(result.canPause)
        assertTrue(result.detail.orEmpty().contains("current step"))
        assertTrue(result.progressActive)
        assertTrue(result.progressLabel.orEmpty().startsWith("Pause pending"))
    }

    @Test fun onlyExactConfirmedCheckpointOffersResume() {
        val result = GatewayEngineeringControlPolicy.present(job.copy(pause = paused))
        assertEquals(GatewayEngineeringControlPolicy.Status.PAUSED, result.status)
        assertTrue(result.canResume)
        assertFalse(result.canWithdraw)
        assertFalse(result.canPause)
        assertFalse(result.progressActive)
        assertEquals("Paused at a saved checkpoint", result.progressLabel)
    }

    @Test fun staleOrForeignPauseCannotProducePausedLabelOrResume() {
        val invalid = listOf(
            paused.copy(jobId = "foreign"), paused.copy(requestId = "foreign"), paused.copy(repository = "other/repo"),
            paused.copy(branch = "other"), paused.copy(taskScope = "read"), paused.copy(checkpointRevision = 3),
            paused.copy(confirmedRevision = 3), paused.copy(headSha = "d".repeat(40)), paused.copy(phase = "MERGE"),
            paused.copy(schema = "unrecognized"), paused.copy(pauseId = "unexpected"), paused.copy(requestRevision = 5),
            paused.copy(confirmedAt = 89.0), paused.copy(requestedAt = Double.NaN)
        )
        invalid.forEach { observation ->
            val result = GatewayEngineeringControlPolicy.present(job.copy(pause = observation))
            assertEquals(observation.toString(), GatewayEngineeringControlPolicy.Status.UNCONFIRMED, result.status)
            assertFalse(result.canResume)
            assertFalse(result.canWithdraw)
            assertFalse(result.canPause)
        }
    }

    @Test fun pendingMayObserveNewHeadButConfirmedPauseMustMatchIt() {
        assertEquals(GatewayEngineeringControlPolicy.Status.PAUSE_PENDING, GatewayEngineeringControlPolicy.present(job.copy(headSha = "d".repeat(40), pause = pending)).status)
        assertEquals(GatewayEngineeringControlPolicy.Status.UNCONFIRMED, GatewayEngineeringControlPolicy.present(job.copy(headSha = "d".repeat(40), pause = paused)).status)
    }

    @Test fun missingOwnerSupportOrKnownPhaseCannotEnableExecutionControls() {
        for (snapshot in listOf(job.copy(acceptedOwner = false), job.copy(supported = false), job.copy(state = "UNRECOGNIZED"))) {
            assertFalse(GatewayEngineeringControlPolicy.present(snapshot).canPause)
            assertFalse(GatewayEngineeringControlPolicy.present(snapshot.copy(pause = paused.copy(phase = snapshot.state))).canResume)
        }
    }

    @Test fun missingOrExpiredClockCannotExtendOriginalDeadline() {
        for (now in listOf(null, 200.0, 201.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val result = GatewayEngineeringControlPolicy.present(job.copy(observedAt = now, pause = paused))
            assertEquals(GatewayEngineeringControlPolicy.Status.PAUSED, result.status)
            assertFalse(result.canResume)
        }
    }

    @Test fun terminalAndCancellationTakePrecedenceOverOldPauseObservation() {
        for (state in listOf("COMPLETED", "CANCELLED", "FAILED", "CANCELLING")) {
            val result = GatewayEngineeringControlPolicy.present(job.copy(state = state, pause = paused))
            assertEquals(GatewayEngineeringControlPolicy.Status.TERMINAL, result.status)
            assertFalse(result.canResume)
            assertFalse(result.canPause)
        }
    }

    @Test fun withdrawnRequestDoesNotPretendItWasEverPaused() {
        val observation = pending.copy(status = "WITHDRAWN", resumedRevision = 4, resumedAt = 96.0)
        val result = GatewayEngineeringControlPolicy.present(job.copy(pause = observation))
        assertEquals(GatewayEngineeringControlPolicy.Status.AVAILABLE, result.status)
        assertTrue(result.canPause)
        assertFalse(result.canResume)
        assertEquals(GatewayEngineeringControlPolicy.Status.UNCONFIRMED, GatewayEngineeringControlPolicy.present(job.copy(pause = observation.copy(confirmedRevision = 4))).status)
    }

    @Test fun completedResumeReceiptRetainsItsOriginalCheckpointAndMayBeObservedLater() {
        val observation = paused.copy(status = "RESUMED", resumedRevision = 5, resumedAt = 110.0, checkpointRevision = 6)
        val result = GatewayEngineeringControlPolicy.present(job.copy(revision = 6, state = "REVIEW", pause = observation))
        assertEquals(GatewayEngineeringControlPolicy.Status.AVAILABLE, result.status)
        assertTrue(result.canPause)
        assertEquals(GatewayEngineeringControlPolicy.Status.UNCONFIRMED, GatewayEngineeringControlPolicy.present(job.copy(pause = observation)).status)
    }

    @Test fun unknownRemoteModelAndTerminalReasonsRemainExplicitPendingObservations() {
        for (reason in listOf("EXTERNAL_OUTCOME_UNCONFIRMED", "AGENT_OPERATION_UNCONFIRMED", "DELEGATED_WORK_ACTIVE", "MODEL_OUTCOME_UNCONFIRMED", "TERMINAL_WORK_UNCONFIRMED")) {
            val result = GatewayEngineeringControlPolicy.present(job.copy(pause = pending.copy(reason = reason)))
            assertEquals(GatewayEngineeringControlPolicy.Status.PAUSE_PENDING, result.status)
            assertTrue(result.detail.orEmpty().startsWith("Pause pending:"))
            assertFalse(result.canResume)
        }
    }

    @Test fun firstPlanCanPauseBeforeASourceHasBeenPinned() {
        val plan = job.copy(state = "PLAN", headSha = null, revision = 0)
        val observed = paused.copy(phase = "PLAN", headSha = null, requestRevision = 0, confirmedRevision = 0, checkpointRevision = 0)
        assertTrue(GatewayEngineeringControlPolicy.present(plan).canPause)
        assertTrue(GatewayEngineeringControlPolicy.present(plan.copy(pause = observed)).canResume)
    }

    @Test fun restoredAndExpiredObservationsNeverOfferLiveExecutionControls() {
        for (age in listOf(null, -1L, 30_001L, Long.MAX_VALUE)) {
            val restored = job.copy(observationAgeMillis = age)
            assertFalse(GatewayEngineeringControlPolicy.present(restored).canPause)
            val pendingView = GatewayEngineeringControlPolicy.present(restored.copy(pause = pending))
            assertFalse(pendingView.canWithdraw)
            assertFalse(pendingView.progressActive)
            assertEquals("Last observed pause pending", pendingView.progressLabel)
            val pausedView = GatewayEngineeringControlPolicy.present(restored.copy(pause = paused))
            assertFalse(pausedView.canResume)
            assertFalse(pausedView.isCurrent)
            assertEquals("Last observed paused", pausedView.progressLabel)
        }
    }

    @Test fun monotonicElapsedTimeExpiresTheOriginalDeadlineWithoutAnotherServerResponse() {
        val before = job.copy(deadline = 105.0, pause = paused, observationAgeMillis = 4_999)
        assertTrue(GatewayEngineeringControlPolicy.present(before).canResume)
        assertFalse(GatewayEngineeringControlPolicy.present(before.copy(observationAgeMillis = 5_000)).canResume)
        assertFalse(GatewayEngineeringControlPolicy.present(before.copy(pause = pending, observationAgeMillis = 5_000)).canWithdraw)
        assertEquals(2L, GatewayEngineeringControlPolicy.refreshAfterMillis(before))
    }

    @Test fun localExpirySchedulesOneBoundedRefreshThenStopsWithoutPolling() {
        assertEquals(30_001L, GatewayEngineeringControlPolicy.refreshAfterMillis(job))
        assertEquals(1L, GatewayEngineeringControlPolicy.refreshAfterMillis(job.copy(observationAgeMillis = 30_000)))
        assertEquals(null, GatewayEngineeringControlPolicy.refreshAfterMillis(job.copy(observationAgeMillis = 30_001)))
        assertEquals(null, GatewayEngineeringControlPolicy.refreshAfterMillis(job.copy(observationAgeMillis = null)))
    }

    @Test fun explicitControlRefreshMayUpdateOnlyItsClockAndObservationAge() {
        val selected = job.copy(pause = paused, observationAgeMillis = null)
        assertTrue(GatewayEngineeringControlPolicy.sameControlTarget(selected, selected.copy(observedAt = 110.0, observationAgeMillis = 0)))
        for (changed in listOf(
            selected.copy(jobId = "foreign"), selected.copy(requestId = "another-request"), selected.copy(repository = "another/repo"),
            selected.copy(branch = "another"), selected.copy(taskScope = "read"), selected.copy(state = "MERGE"),
            selected.copy(revision = 5), selected.copy(headSha = "d".repeat(40)), selected.copy(acceptedOwner = false),
            selected.copy(supported = false), selected.copy(deadline = 205.0), selected.copy(pause = pending)
        )) {
            assertFalse(changed.toString(), GatewayEngineeringControlPolicy.sameControlTarget(selected, changed))
        }
    }
}
