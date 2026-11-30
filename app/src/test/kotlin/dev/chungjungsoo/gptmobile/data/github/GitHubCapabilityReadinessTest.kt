package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCapabilityReadinessTest {
    @Test fun absentCatalogWithZeroOperationsNamesTheLocalPrerequisiteWithoutInventingRemoteDenial() {
        val unavailable = GitHubCapabilityReadiness.observe(emptyList(), emptyList(), "CATALOG_TOOL_NOT_EXPOSED")
        assertEquals(JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES"), unavailable["github_prerequisite_observation"])
        assertEquals(JsonPrimitive(0), unavailable["github_authorized_tool_count"])
        assertEquals(JsonPrimitive(0), unavailable["github_advertised_tool_count"])
        val guidance = GitHubCapabilityReadiness.guidance((unavailable["github_prerequisite_observation"] as JsonPrimitive).content)
        assertTrue(guidance.contains("profile's tool switches"))
        assertTrue(guidance.contains("chat's GitHub tool selection"))
        assertTrue(guidance.contains("selected GitHub connection"))
        assertTrue(guidance.contains("resume the saved task"))
        assertTrue(guidance.contains("repository authorization remains untested"))
        assertFalse(guidance.contains("authorization failed"))
    }

    @Test fun missingDirectoryWithKnownOperationsAndFailedInitialDiscoveryRemainDistinct() {
        val operation = AgentToolDefinition("github_read", "Read source", JsonObject(emptyMap()))
        val known = GitHubCapabilityReadiness.observe(emptyList(), listOf(operation), "CATALOG_TOOL_NOT_EXPOSED")
        assertEquals(JsonPrimitive("CATALOG_TOOL_NOT_EXPOSED"), known["github_prerequisite_observation"])
        val unobserved = GitHubCapabilityReadiness.observe(emptyList(), emptyList(), "CATALOG_INITIAL_REQUEST_UNAVAILABLE")
        assertEquals(JsonPrimitive("CATALOG_INITIAL_REQUEST_UNAVAILABLE"), unobserved["github_prerequisite_observation"])
    }

    @Test fun inventoriesDistinguishAbsentAuthorizationFromMissingAdvertisement() {
        val operation = AgentToolDefinition("github_read", "Read source", JsonObject(emptyMap()))
        val unrelated = operation.copy(name = "weather")
        val absent = GitHubCapabilityReadiness.observe(listOf(unrelated), emptyList(), null)
        assertEquals(JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES"), absent["github_prerequisite_observation"])
        val missing = GitHubCapabilityReadiness.observe(listOf(unrelated), listOf(operation, operation), null)
        assertEquals(JsonPrimitive("CATALOG_CAPABILITIES_NOT_ADVERTISED"), missing["github_prerequisite_observation"])
        assertEquals(JsonPrimitive(1), missing["github_authorized_tool_count"])
        assertEquals(JsonPrimitive(0), missing["github_advertised_tool_count"])
        val hidden = GitHubCapabilityReadiness.observe(emptyList(), listOf(operation.copy(modelVisible = false)), null)
        assertEquals(JsonPrimitive(0), hidden["github_authorized_tool_count"])
    }

    @Test fun decisionOnlyInventoryBlocksBeforeDispatchAndOffersOfflineAnalysis() {
        val decision = AgentToolDefinition("github_decide", "Saved choice", JsonObject(emptyMap()))
        val failure = requireNotNull(GitHubCapabilityReadiness.initialFailure(listOf(decision), listOf(decision)))
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(0), failure.failureDetails?.get("github_authorized_tool_count"))
        assertTrue(failure.message.contains("offline analysis"))
    }

    @Test fun authorizedReadOrAdvertisedDiscoveryCanStillProceed() {
        val read = AgentToolDefinition("github_read", "Read source", JsonObject(emptyMap()))
        val discovery = AgentToolDefinition("discover_available_tools", "Discover authorized tools", JsonObject(emptyMap()))
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(emptyList(), listOf(read)))
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(listOf(discovery), emptyList()))
        assertTrue(GitHubCapabilityReadiness.initialFailure(emptyList(), listOf(read.copy(modelVisible = false))) != null)
    }

    @Test fun bothCapabilityCausesAndCountsSurviveReportSanitization() {
        for (reason in GitHubCapabilityReadiness.observations) {
            for (area in listOf("INCIDENT", "ACCEPTANCE")) {
                val snapshot = requireNotNull(
                    IssueReportDiagnostics.fromFields(
                        "CHAT_FAILURE",
                        mapOf(
                            "diagnostic_area" to area,
                            "github_prerequisite_observation" to reason,
                            "github_authorized_tool_count" to 7,
                            "github_advertised_tool_count" to 0
                        ),
                        1000L
                    )
                )
                assertEquals(JsonPrimitive(reason), snapshot.values["github_prerequisite_observation"])
                assertEquals(JsonPrimitive(7), snapshot.values["github_authorized_tool_count"])
                assertEquals(JsonPrimitive(0), snapshot.values["github_advertised_tool_count"])
                assertTrue(GitHubCapabilityReadiness.FEATURE in snapshot.requiredServiceFeatures())
                assertTrue(snapshot.isValid())
                assertEquals(snapshot, IssueReportDiagnostics.fromJson(IssueReport.json.encodeToJsonElement(IssueReportDiagnostics.serializer(), snapshot)))
            }
        }
        val invalid = requireNotNull(
            IssueReportDiagnostics.fromFields(
                "CHAT_FAILURE",
                mapOf(
                    "diagnostic_area" to "INCIDENT",
                    "github_authorized_tool_count" to -1,
                    "github_advertised_tool_count" to "private tool name",
                    "github_prerequisite_observation" to "private connection name"
                ),
                1000L
            )
        )
        assertTrue(invalid.isValid())
        assertFalse(invalid.values.keys.any { it in GitHubCapabilityReadiness.countFields || it == "github_prerequisite_observation" })
    }
}
