package dev.chungjungsoo.gptmobile.data.diagnostics

internal enum class TaskProgressTimingState { OBSERVED, UNOBSERVED, CLOCK_UNAVAILABLE }

internal data class TaskProgressLatency(
    val state: TaskProgressTimingState,
    val elapsedMillis: Long? = null,
    val anchor: RunDiagnosticKind? = null,
    val eventId: String? = null
)

internal data class TaskCriterionProgressTiming(val observation: TaskProgressObservation, val latency: TaskProgressLatency)

/** Latencies describe the retained run segment, never inferred time across a process restart. */
internal object TaskProgressTiming {
    fun firstFinding(events: List<RunDiagnosticEvent>, runId: String): TaskProgressLatency {
        val findings = accepted(events, runId, RunDiagnosticKind.USEFUL_FINDING)
        if (findings.isEmpty()) return TaskProgressLatency(TaskProgressTimingState.UNOBSERVED)
        // A stream's sequence is causal. Wall clocks cannot choose the first of unrelated processes.
        if (findings.map { it.processSession to it.streamId }.distinct().size != 1) return TaskProgressLatency(TaskProgressTimingState.CLOCK_UNAVAILABLE)
        return latency(indexAnchors(events, runId), findings.minBy { it.sequence })
    }

    fun criteria(events: List<RunDiagnosticEvent>, runId: String): List<TaskCriterionProgressTiming> {
        val observations = accepted(events, runId, RunDiagnosticKind.CRITERION_PROGRESS)
        if (observations.isEmpty()) return emptyList()
        val anchors = indexAnchors(events, runId)
        return observations.map { event ->
            TaskCriterionProgressTiming(requireNotNull(event.taskProgress), latency(anchors, event))
        }
    }

    private data class AnchorKey(val processSession: String, val streamId: String, val fence: Long?)

    private data class Anchor(val event: RunDiagnosticEvent, val conflicting: Boolean = false)

    private class Anchors {
        var input: Anchor? = null
        var dispatch: Anchor? = null
    }

    private fun RunDiagnosticEvent.anchorKey() = AnchorKey(processSession, streamId, fence)

    // Only the earliest candidate of each kind can be an anchor. Index once
    // rather than constructing a new event-sized list for every criterion.
    private fun indexAnchors(events: List<RunDiagnosticEvent>, runId: String): Map<AnchorKey, Anchors> {
        val result = mutableMapOf<AnchorKey, Anchors>()
        for (event in events) {
            if (event.runId != runId || event.sequence <= 0) continue
            if (event.kind != RunDiagnosticKind.INPUT_PERSISTED && event.kind != RunDiagnosticKind.DISPATCH_ELIGIBLE) continue
            val anchors = result.getOrPut(event.anchorKey()) { Anchors() }
            if (event.kind == RunDiagnosticKind.INPUT_PERSISTED) {
                anchors.input = earliest(anchors.input, event)
            } else {
                anchors.dispatch = earliest(anchors.dispatch, event)
            }
        }
        return result
    }

    private fun earliest(current: Anchor?, candidate: RunDiagnosticEvent): Anchor = when {
        current == null || candidate.sequence < current.event.sequence -> Anchor(candidate)
        candidate.sequence > current.event.sequence -> current
        candidate.eventId != current.event.eventId || candidate.monotonicNanos != current.event.monotonicNanos -> current.copy(conflicting = true)
        else -> current
    }

    private fun accepted(events: List<RunDiagnosticEvent>, runId: String, kind: RunDiagnosticKind): List<RunDiagnosticEvent> = events.filter {
        it.runId == runId &&
            it.kind == kind &&
            it.taskProgress?.matches(kind) == true &&
            it.sequence > 0 &&
            it.processSession.isNotBlank() &&
            it.streamId == "${it.processSession}:${it.runId}"
    }.distinctBy { it.eventId }

    private fun latency(anchors: Map<AnchorKey, Anchors>, observation: RunDiagnosticEvent): TaskProgressLatency {
        fun unavailable() = TaskProgressLatency(TaskProgressTimingState.CLOCK_UNAVAILABLE, eventId = observation.eventId)
        val last = observation.monotonicNanos ?: return unavailable()
        val scoped = anchors[observation.anchorKey()] ?: return unavailable()
        val candidate = scoped.input?.takeIf { it.event.sequence < observation.sequence }
            ?: scoped.dispatch?.takeIf { it.event.sequence < observation.sequence }
            ?: return unavailable()
        if (candidate.conflicting) return unavailable()
        val anchor = candidate.event
        val first = anchor.monotonicNanos ?: return unavailable()
        if (last < first) return unavailable()
        val elapsed = runCatching { Math.subtractExact(last, first) / 1_000_000 }.getOrNull() ?: return unavailable()
        return TaskProgressLatency(TaskProgressTimingState.OBSERVED, elapsed, anchor.kind, observation.eventId)
    }
}
