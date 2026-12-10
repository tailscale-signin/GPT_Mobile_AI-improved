package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTimingTest {
    private val finding = TaskProgressObservation(TaskProgressSource.GITHUB_SOURCE_OBSERVATION, "a".repeat(64), "b".repeat(64), "c".repeat(64), "d".repeat(64))
    private val criterion = finding.copy(source = TaskProgressSource.GITHUB_ACCEPTANCE_CHECKPOINT, criterionState = TaskCriterionState.PASS, previousCriterionState = TaskCriterionState.NOT_TESTED)

    @Test fun progressTextModelTextAndFinalDeliveryCannotSupplyAUsefulFinding() {
        val events = listOf(
            event(1, RunDiagnosticKind.INPUT_PERSISTED, 10),
            event(2, RunDiagnosticKind.FIRST_PROGRESS, 20),
            event(3, RunDiagnosticKind.FIRST_TEXT, 30),
            event(4, RunDiagnosticKind.SEGMENT_COMMITTED, 40),
            event(5, RunDiagnosticKind.FIRST_VISIBLE_ANSWER, 50),
            event(6, RunDiagnosticKind.FIRST_VISIBLE_TEXT, 60)
        )
        assertEquals(TaskProgressTimingState.UNOBSERVED, TaskProgressTiming.firstFinding(events, "run").state)
        assertEquals(emptyList<TaskCriterionProgressTiming>(), TaskProgressTiming.criteria(events, "run"))
        assertEquals(null, linkedFinalReportToDrawMillis(events))
    }

    @Test fun causalSequenceSelectsFirstFindingIndependentlyOfInputOrderOrWallTime() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val first = event(3, RunDiagnosticKind.USEFUL_FINDING, 40, finding).copy(capturedAtMillis = 9_000)
        val later = event(4, RunDiagnosticKind.USEFUL_FINDING, 80, finding.copy(correction = true)).copy(capturedAtMillis = 1)
        val observed = TaskProgressTiming.firstFinding(listOf(later, first, input, first), "run")
        assertEquals(TaskProgressTimingState.OBSERVED, observed.state)
        assertEquals(30L, observed.elapsedMillis)
        assertEquals(first.eventId, observed.eventId)
        assertEquals(RunDiagnosticKind.INPUT_PERSISTED, observed.anchor)
    }

    @Test fun criterionChangesHaveTheirOwnStateAndLatencyWithoutCreatingAFinding() {
        val input = event(1, RunDiagnosticKind.DISPATCH_ELIGIBLE, 10)
        val passed = event(2, RunDiagnosticKind.CRITERION_PROGRESS, 25, criterion)
        val invalidated = event(3, RunDiagnosticKind.CRITERION_PROGRESS, 40, criterion.copy(criterionState = TaskCriterionState.BLOCKED, previousCriterionState = TaskCriterionState.PASS, evidenceDigest = null))
        val events = listOf(input, passed, invalidated)
        assertEquals(TaskProgressTimingState.UNOBSERVED, TaskProgressTiming.firstFinding(events, "run").state)
        val observations = TaskProgressTiming.criteria(events, "run")
        assertEquals(listOf(TaskCriterionState.PASS, TaskCriterionState.BLOCKED), observations.map { it.observation.criterionState })
        assertEquals(listOf(15L, 30L), observations.map { it.latency.elapsedMillis })
        assertEquals(listOf(RunDiagnosticKind.DISPATCH_ELIGIBLE, RunDiagnosticKind.DISPATCH_ELIGIBLE), observations.map { it.latency.anchor })
    }

    @Test fun restartedDifferentOwnedOrMissingClocksRemainUnavailable() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val observed = event(3, RunDiagnosticKind.USEFUL_FINDING, 50, finding)
        val invalidAnchors = listOf(
            input.copy(processSession = "other", streamId = "other:run"),
            input.copy(runId = "other", streamId = "process:other"),
            input.copy(fence = 8),
            input.copy(sequence = 4),
            input.copy(monotonicNanos = null),
            input.copy(monotonicNanos = 100_000_000)
        )
        for (anchor in invalidAnchors) {
            val timing = TaskProgressTiming.firstFinding(listOf(anchor, observed), "run")
            assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, timing.state)
            assertNull(timing.elapsedMillis)
        }
        val missing = TaskProgressTiming.firstFinding(listOf(input, observed.copy(monotonicNanos = null)), "run")
        assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, missing.state)
    }

    @Test fun separateProcessesCannotManufactureOneFirstFindingByWallClock() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val first = event(2, RunDiagnosticKind.USEFUL_FINDING, 20, finding)
        val restart = first.copy(eventId = "restart", processSession = "restarted", streamId = "restarted:run", capturedAtMillis = 0)
        assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.firstFinding(listOf(input, first, restart), "run").state)
    }

    @Test fun missingEarliestClockCannotBeReplacedByALaterFasterObservation() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val first = event(2, RunDiagnosticKind.USEFUL_FINDING, 20, finding).copy(monotonicNanos = null)
        val later = event(3, RunDiagnosticKind.USEFUL_FINDING, 30, finding)
        assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.firstFinding(listOf(input, first, later), "run").state)
        val overflow = listOf(input.copy(monotonicNanos = Long.MIN_VALUE), later.copy(monotonicNanos = Long.MAX_VALUE))
        assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.firstFinding(overflow, "run").state)
    }

    @Test fun invalidMetadataCannotAcquireUsefulOrCriterionMeaning() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val invalid = listOf(
            event(2, RunDiagnosticKind.USEFUL_FINDING, 20, criterion),
            event(3, RunDiagnosticKind.USEFUL_FINDING, 30, finding.copy(evidenceDigest = "private text")),
            event(4, RunDiagnosticKind.USEFUL_FINDING, 40, finding).copy(streamId = "another-stream"),
            event(5, RunDiagnosticKind.CRITERION_PROGRESS, 50, criterion.copy(evidenceDigest = null))
        )
        assertEquals(TaskProgressTimingState.UNOBSERVED, TaskProgressTiming.firstFinding(listOf(input) + invalid, "run").state)
        assertEquals(emptyList<TaskCriterionProgressTiming>(), TaskProgressTiming.criteria(invalid, "run"))
    }

    @Test fun indexedAnchorsKeepEachOwnershipFenceAndPreferOnlyEarlierInput() {
        val dispatch = event(1, RunDiagnosticKind.DISPATCH_ELIGIBLE, 10)
        val beforeInput = event(2, RunDiagnosticKind.CRITERION_PROGRESS, 20, criterion)
        val input = event(3, RunDiagnosticKind.INPUT_PERSISTED, 30)
        val afterInput = event(4, RunDiagnosticKind.CRITERION_PROGRESS, 40, criterion)
        val nextFenceInput = event(5, RunDiagnosticKind.INPUT_PERSISTED, 50).copy(fence = 8)
        val nextFence = event(6, RunDiagnosticKind.CRITERION_PROGRESS, 60, criterion).copy(fence = 8)
        val retained = listOf(dispatch, beforeInput, input, afterInput, nextFenceInput, nextFence)
        val timings = TaskProgressTiming.criteria(retained.reversed(), "run").map { it.latency }
        assertEquals(listOf(nextFence.eventId, afterInput.eventId, beforeInput.eventId), timings.map { it.eventId })
        assertEquals(listOf(10L, 10L, 10L), timings.map { it.elapsedMillis })
        assertEquals(
            listOf(RunDiagnosticKind.INPUT_PERSISTED, RunDiagnosticKind.INPUT_PERSISTED, RunDiagnosticKind.DISPATCH_ELIGIBLE),
            timings.map { it.anchor }
        )
    }

    @Test fun conflictingEarliestAnchorCannotManufactureLatencyFromInputOrder() {
        val anchor = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val conflicting = anchor.copy(monotonicNanos = 15_000_000)
        val dispatch = event(2, RunDiagnosticKind.DISPATCH_ELIGIBLE, 20)
        val findingEvent = event(3, RunDiagnosticKind.USEFUL_FINDING, 30, finding)
        val criterionEvent = event(4, RunDiagnosticKind.CRITERION_PROGRESS, 40, criterion)
        val retained = listOf(anchor, conflicting, dispatch, findingEvent, criterionEvent)
        for (events in listOf(retained, retained.reversed())) {
            assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.firstFinding(events, "run").state)
            assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.criteria(events, "run").single().latency.state)
        }
        val identical = listOf(anchor, anchor, findingEvent, criterionEvent)
        assertEquals(20L, TaskProgressTiming.firstFinding(identical, "run").elapsedMillis)
        assertEquals(30L, TaskProgressTiming.criteria(identical, "run").single().latency.elapsedMillis)
    }

    @Test fun contradictoryFindingCopiesAndSequenceCollisionsNeverReportAnArbitraryFirstTime() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val first = event(2, RunDiagnosticKind.USEFUL_FINDING, 20, finding)
        val later = event(3, RunDiagnosticKind.USEFUL_FINDING, 30, finding)
        val conflictingCopies = listOf(
            first.copy(monotonicNanos = 25_000_000),
            first.copy(fence = 8),
            first.copy(sequence = 4),
            first.copy(taskProgress = finding.copy(correction = true)),
            first.copy(eventId = "different-finding")
        )
        for (conflict in conflictingCopies) {
            val events = listOf(input, first, later, conflict)
            for (order in listOf(events, events.reversed())) {
                assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, TaskProgressTiming.firstFinding(order, "run").state)
            }
        }
        assertEquals(10L, TaskProgressTiming.firstFinding(listOf(input, first, first, later), "run").elapsedMillis)
    }

    @Test fun conflictingCriterionClockIsUnavailableAndContradictoryStateIsNotProjected() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val passed = event(2, RunDiagnosticKind.CRITERION_PROGRESS, 20, criterion)
        val differentClock = passed.copy(monotonicNanos = 25_000_000)
        val differentState = passed.copy(taskProgress = criterion.copy(criterionState = TaskCriterionState.FAIL))
        val independent = event(3, RunDiagnosticKind.CRITERION_PROGRESS, 30, criterion)
        for (events in listOf(listOf(input, passed, differentClock), listOf(differentClock, passed, input))) {
            val result = TaskProgressTiming.criteria(events, "run").single()
            assertEquals(criterion, result.observation)
            assertEquals(TaskProgressTimingState.CLOCK_UNAVAILABLE, result.latency.state)
        }
        for (events in listOf(listOf(input, passed, differentState, independent), listOf(independent, differentState, passed, input))) {
            val result = TaskProgressTiming.criteria(events, "run").single()
            assertEquals(independent.eventId, result.latency.eventId)
            assertEquals(20L, result.latency.elapsedMillis)
        }
        val collision = passed.copy(eventId = "different-criterion")
        val results = TaskProgressTiming.criteria(listOf(input, passed, collision), "run")
        assertEquals(2, results.size)
        assertTrue(results.all { it.latency.state == TaskProgressTimingState.CLOCK_UNAVAILABLE })
    }

    @Test fun largeRetainedCriterionWindowUsesTheSameScopedAnchorWithoutDroppingRows() {
        val input = event(1, RunDiagnosticKind.INPUT_PERSISTED, 10)
        val observations = (2L..4096L).map { sequence ->
            event(sequence, RunDiagnosticKind.CRITERION_PROGRESS, 10 + sequence, criterion)
        }
        val timings = TaskProgressTiming.criteria(observations + input, "run")
        assertEquals(4095, timings.size)
        assertTrue(timings.all { it.latency.state == TaskProgressTimingState.OBSERVED })
        assertEquals((2L..4096L).toList(), timings.map { it.latency.elapsedMillis })
    }

    private fun event(sequence: Long, kind: RunDiagnosticKind, millis: Long, progress: TaskProgressObservation? = null) = RunDiagnosticEvent(
        eventId = "event-$sequence", processSession = "process", runId = "run", streamId = "process:run", sequence = sequence,
        capturedAtMillis = 1_000 + millis, monotonicNanos = millis * 1_000_000, kind = kind, role = RunDiagnosticRole.PRIMARY, fence = 7, taskProgress = progress
    )
}
