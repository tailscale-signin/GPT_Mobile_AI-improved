package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportGroupingBoundaryTest {
    private val context = IssueReportContext(
        7, 1234L, "CHAT_FAILURE", emptyList(), stage = "tool_readiness", dispatched = false,
        remoteAcceptance = "NO", requiresReconciliation = false, runIdHash = "a".repeat(64)
    )
    private val original = IssueReport(
        "75d84431-c695-4ff4-973b-3a80d63d5993", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture",
        feature = "chat", errorCode = "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", context = context
    )

    @Test
    fun reportsJoinAcrossAttemptsButNeverAcrossDispatchEvidence() {
        fun matches(next: IssueReportContext) = IssueReportGrouping.sameTopic(original, original.copy(context = next))
        assertTrue(matches(context.copy(runIdHash = "b".repeat(64), occurredAtMillis = 2000L)))
        assertFalse(matches(context.copy(dispatched = true)))
        assertFalse(matches(context.copy(remoteAcceptance = "UNKNOWN")))
        assertFalse(matches(context.copy(requiresReconciliation = true)))
        assertFalse(matches(context.copy(operation = "commit")))
        assertFalse(matches(context.copy(stage = "transport")))
        assertFalse(matches(context.copy(reasonCode = "ACCESS_UNAVAILABLE")))
    }

    @Test
    fun prerequisiteCausesSurviveTheSamePublicFailureCategory() {
        fun observed(kind: String) = original.copy(
            context = context.copy(
                diagnostics = IssueReportDiagnostics(3, "TOOL", 1234L, "LIVE", mapOf("github_prerequisite_observation" to JsonPrimitive(kind)), emptyList())
            )
        )
        assertFalse(IssueReportGrouping.sameTopic(observed("SCHEMA_MISSING"), observed("EXECUTOR_MISSING")))
    }
}
