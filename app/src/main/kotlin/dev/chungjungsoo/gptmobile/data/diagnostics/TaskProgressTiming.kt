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
        return latency(events, findings.minBy { it.sequence })
    }

    fun criteria(events: List<RunDiagnosticEvent>, runId: String): List<TaskCriterionProgressTiming> =
        accepted(events, runId, RunDiagnosticKind.CRITERION_PROGRESS).map { event ->
            TaskCriterionProgressTiming(requireNotNull(event.taskProgress), latency(events, event))
        }

    private fun accepted(events: List<RunDiagnosticEvent>, runId: String, kind: RunDiagnosticKind): List<RunDiagnosticEvent> = events.filter {
        it.runId == runId &&
            it.kind == kind &&
            it.taskProgress?.matches(kind) == true &&
            it.sequence > 0 &&
            it.processSession.isNotBlank() &&
            it.streamId == "${it.processSession}:${it.runId}"
    }.distinctBy { it.eventId }

    private fun latency(events: List<RunDiagnosticEvent>, observation: RunDiagnosticEvent): TaskProgressLatency {
        fun unavailable() = TaskProgressLatency(TaskProgressTimingState.CLOCK_UNAVAILABLE, eventId = observation.eventId)
        val last = observation.monotonicNanos ?: return unavailable()
        val candidates = events.filter {
            it.runId == observation.runId &&
                it.processSession == observation.processSession &&
                it.streamId == observation.streamId &&
                it.sequence in 1 until observation.sequence &&
                it.fence == observation.fence &&
                it.kind in setOf(RunDiagnosticKind.INPUT_PERSISTED, RunDiagnosticKind.DISPATCH_ELIGIBLE)
        }
        val anchor = candidates.filter { it.kind == RunDiagnosticKind.INPUT_PERSISTED }.minByOrNull { it.sequence }
            ?: candidates.filter { it.kind == RunDiagnosticKind.DISPATCH_ELIGIBLE }.minByOrNull { it.sequence }
            ?: return unavailable()
        val first = anchor.monotonicNanos ?: return unavailable()
        if (last < first) return unavailable()
        val elapsed = runCatching { Math.subtractExact(last, first) / 1_000_000 }.getOrNull() ?: return unavailable()
        return TaskProgressLatency(TaskProgressTimingState.OBSERVED, elapsed, anchor.kind, observation.eventId)
    }
}
