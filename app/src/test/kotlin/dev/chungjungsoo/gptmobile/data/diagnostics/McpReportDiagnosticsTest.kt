package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class McpReportDiagnosticsTest {
    @Test fun privacyPolicyCategorySurvivesTheReportProjectionWithoutChangingRetainedHealth() {
        val fields = McpReportDiagnostics.fields("private-connection", "local_validation", "POLICY_BLOCKED", "UNREACHABLE", "STALE", "CONNECTION_REFUSED", 800)
        val diagnostic = requireNotNull(IssueReportDiagnostics.fromFields("TOOL_RESULT", fields + mapOf("diagnostic_area" to "TOOL", "tool_error_code" to "PRIVACY_SERVICE_UNVERIFIED"), 1_800_000_000_000))
        assertEquals("PRIVACY_SERVICE_UNVERIFIED", IssueReportCodes.toolResult("PRIVACY_SERVICE_UNVERIFIED"))
        assertEquals(JsonPrimitive("PRIVACY_SERVICE_UNVERIFIED"), diagnostic.values["tool_error_code"])
        assertEquals(JsonPrimitive("local_validation"), diagnostic.values["mcp_failure_phase"])
        assertEquals(JsonPrimitive("POLICY_BLOCKED"), diagnostic.values["mcp_failure_category"])
        assertEquals(JsonPrimitive("CONNECTION_REFUSED"), diagnostic.values["mcp_connection_health"])
        assertEquals(JsonPrimitive("RETAINED_SNAPSHOT"), diagnostic.values["mcp_health_observation"])
        assertFalse(diagnostic.values.toString().contains("private"))
        assertNull(IssueReportCodes.toolResult("PRIVACY_SERVICE_UNVERIFIED private detail"))
        assertNull(McpReportDiagnostics.fields(null, "local_validation", "POLICY_BLOCKED private detail")["mcp_failure_category"])
    }

    @Test fun typedPrecheckFailureSurvivesHealthyRetainedSnapshot() {
        val fields = McpReportDiagnostics.fields(null, "arguments", "INVALID_ARGUMENTS", "CONNECTED", "READY", "HEALTHY", 25)
        val diagnostic = requireNotNull(IssueReportDiagnostics.fromFields("TOOL_RESULT", fields + mapOf("diagnostic_area" to "TOOL"), 1_800_000_000_000))
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), diagnostic.values["mcp_failure_category"])
        assertEquals(JsonPrimitive("arguments"), diagnostic.values["mcp_failure_phase"])
        assertEquals(JsonPrimitive("HEALTHY"), diagnostic.values["mcp_connection_health"])
        assertEquals(JsonPrimitive("MCP_DISCOVERY_REQUIRED"), McpReportDiagnostics.fields(null, "catalog", "MCP_DISCOVERY_REQUIRED")["mcp_failure_category"])
    }

    @Test fun reportingAliasesPreserveTypedSearchAndValidationCategories() {
        assertEquals("DNS_RESOLUTION_FAILED", IssueReportCodes.toolResult("DNS_RECOVERY"))
        assertEquals("SAVED_VIEW_UNAVAILABLE", IssueReportCodes.toolResult("GITHUB_SEARCH_CURSOR_UNAVAILABLE"))
        assertEquals("GITHUB_VALIDATION_FAILED", IssueReportCodes.toolResult("GITHUB_PR_VALIDATION_FAILED"))
    }

    @Test fun currentFailureDoesNotInheritRetainedConnectionCauseOrDispatch() {
        val fields = McpReportDiagnostics.fields("private-connection", "configuration", "UNKNOWN", "UNREACHABLE", "STALE", "CONNECTION_REFUSED", 800)
        val diagnostic = requireNotNull(IssueReportDiagnostics.fromFields("TOOL_RESULT", fields + mapOf("diagnostic_area" to "TOOL"), 1_800_000_000_000))
        assertEquals(JsonPrimitive("UNKNOWN"), diagnostic.values["mcp_failure_category"])
        assertEquals(JsonPrimitive("CONNECTION_REFUSED"), diagnostic.values["mcp_connection_health"])
        assertEquals(JsonPrimitive("RETAINED_SNAPSHOT"), diagnostic.values["mcp_health_observation"])
        assertEquals(JsonPrimitive(800), diagnostic.values["mcp_health_age_ms"])
        assertFalse(diagnostic.values.toString().contains("private"))
        assertNull(diagnostic.values["dispatched"])
        assertNull(diagnostic.values["retryable"])
    }

    @Test fun missingHealthAndUnknownValuesStayUnavailableWithoutEndpointLeakage() {
        val fields = McpReportDiagnostics.fields(null, "initialization", "CONNECTION_REFUSED")
        assertEquals(JsonPrimitive("UNAVAILABLE"), fields["mcp_health_observation"])
        assertNull(fields["mcp_connection_hash"])
        assertNull(fields["mcp_readiness_state"])
        val invalid = McpReportDiagnostics.fields("private", "http://private:8101", "private-server-error", observedAgeMs = -1)
        assertNull(invalid["mcp_failure_phase"])
        assertNull(invalid["mcp_failure_category"])
        assertNull(invalid["mcp_health_age_ms"])
        assertFalse(invalid.toString().contains("private"))
    }
}
