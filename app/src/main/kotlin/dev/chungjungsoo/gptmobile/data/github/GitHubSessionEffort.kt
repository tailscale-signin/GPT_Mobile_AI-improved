package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind

/** Bounded journal observations. Duplicate or conflicting receipts never inflate measured usage. */
internal data class GitHubSessionEffort(
    val invocations: Int,
    val runs: Int,
    val measuredInvocations: Int,
    val measuredTokens: Long?
) {
    companion object {
        fun from(events: List<RunDiagnosticEvent>): GitHubSessionEffort {
            val finished = events.asSequence()
                .filter { it.kind == RunDiagnosticKind.INVOCATION_FINISHED && !it.invocationId.isNullOrBlank() }
                .groupBy { it.runId to it.invocationId!! }
            var measured = 0
            var tokens = 0L
            for (receipts in finished.values) {
                val observations = receipts.map { Triple(it.measured, it.inputTokens, it.outputTokens) }.distinct()
                val (isMeasured, input, output) = observations.singleOrNull() ?: continue
                if (isMeasured != true || input == null || output == null || input < 0 || output < 0) continue
                if (input > Long.MAX_VALUE - output || tokens > Long.MAX_VALUE - input - output) continue
                tokens += input + output
                measured++
            }
            return GitHubSessionEffort(
                invocations = finished.size,
                runs = finished.keys.map { it.first }.distinct().size,
                measuredInvocations = measured,
                measuredTokens = tokens.takeIf { measured > 0 }
            )
        }
    }
}
