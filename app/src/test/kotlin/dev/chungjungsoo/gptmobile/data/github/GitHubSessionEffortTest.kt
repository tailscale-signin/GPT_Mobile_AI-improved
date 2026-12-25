package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubSessionEffortTest {
    private fun event(id: String?, run: String = "run") = RunDiagnosticEvent(
        eventId = "event", processSession = "session", runId = run, streamId = "stream",
        sequence = 1, capturedAtMillis = 1, kind = RunDiagnosticKind.INVOCATION_FINISHED,
        role = RunDiagnosticRole.PRIMARY, invocationId = id, measured = true, inputTokens = 10, outputTokens = 5
    )

    @Test fun deduplicatesReceiptsAndKeepsRunIdentity() {
        val first = event("one")
        val events = listOf(first, first.copy(eventId = "copy"), event("one", "other"), event(null))
        assertEquals(GitHubSessionEffort(2, 2, 2, 30), GitHubSessionEffort.from(events))
    }

    @Test fun conflictingEstimatedAndIncompleteUsageRemainsUnknown() {
        val first = event("conflict")
        val events = listOf(
            first,
            first.copy(outputTokens = 6),
            event("estimated").copy(measured = false),
            event("missing").copy(inputTokens = null),
            event("negative").copy(outputTokens = -1),
            event("other").copy(kind = RunDiagnosticKind.INVOCATION_STARTED)
        )
        assertEquals(GitHubSessionEffort(4, 1, 0, null), GitHubSessionEffort.from(events))
    }

    @Test fun overflowDoesNotBecomeNegativeUsage() {
        val events = listOf(event("large").copy(inputTokens = Long.MAX_VALUE), event("valid"))
        assertEquals(GitHubSessionEffort(2, 1, 1, 15), GitHubSessionEffort.from(events))
    }
}
