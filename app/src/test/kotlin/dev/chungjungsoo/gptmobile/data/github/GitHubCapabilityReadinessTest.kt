package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCapabilityReadinessTest {
    @Test fun fittedRoundLinksOnlyAnObservedInvocationToItsExactInventory() {
        val catalog = GitHubCapabilityReadiness.snapshot("task", emptyList(), emptyList(), emptyList())
        val ready = GitHubCapabilityReadiness.roundEvidence(catalog, 1)
        val observed = GitHubCapabilityReadiness.roundEvidence(catalog, 1, "private-invocation")
        assertEquals(catalog["digest"], ready["inventory_digest"])
        assertEquals(ready["inventory_digest"], observed["inventory_digest"])
        assertFalse("invocation_sha256" in ready)
        assertFalse("private-invocation" in observed.toString())
        assertFalse(observed["digest"] == ready["digest"])
        assertFalse(ready["digest"] == GitHubCapabilityReadiness.roundEvidence(catalog, 2)["digest"])
    }

    @Test fun authorizedInventoryWithoutAnExecutorRetainsTheCheckpointUntilRebound() {
        val known = (1..14).map { AgentToolDefinition("github_read_$it", "Read source", JsonObject(emptyMap())) }
        val blocked = requireNotNull(GitHubCapabilityReadiness.initialFailure(emptyList(), known, emptyList()))
        assertEquals("REQUIRED_TOOL_EXECUTOR_UNAVAILABLE", blocked.errorCode)
        val details = requireNotNull(blocked.failureDetails)
        assertEquals(JsonPrimitive(14), details["github_authorized_tool_count"])
        assertEquals(JsonPrimitive(0), details["github_executable_tool_count"])
        assertEquals(JsonPrimitive(0), details["github_advertised_tool_count"])
        assertEquals(JsonPrimitive("REFRESH_TOOL_CATALOG"), details["recovery_action"])
        assertEquals(JsonPrimitive(true), details["resume_from_checkpoint"])
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(known.take(1), known, known.take(1)))
    }

    @Test fun capturedReadinessBindsScopeAuthoritySchemasAndCurrentExecutors() {
        val tool = GitHubOperationTool.definition("github_context").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val read = listOf(tool)
        fun capture(binding: String, definitions: List<AgentToolDefinition>) =
            GitHubCapabilityReadiness.snapshot(binding, read, read, definitions)
        val before = capture("request-A", read)
        assertEquals(before, capture("request-A", read))
        assertFalse(before["digest"] == capture("request-B", read)["digest"])
        assertFalse(before["digest"] == capture("request-A", listOf(tool.copy(githubSelectedRef = "other")))["digest"])
        assertFalse(before["digest"] == capture("request-A", emptyList())["digest"])
        val unbound = requireNotNull(GitHubCapabilityReadiness.initialFailure(emptyList(), read, emptyList(), binding = "scope"))
        assertEquals("REQUIRED_TOOL_EXECUTOR_UNAVAILABLE", unbound.errorCode)
        assertEquals(JsonPrimitive(1), unbound.failureDetails?.get("github_authorized_tool_count"))
        assertEquals(JsonPrimitive(0), unbound.failureDetails?.get("github_executable_tool_count"))
        val acquisition = requireNotNull(GitHubCapabilityReadiness.initialFailure(emptyList(), emptyList(), acquisition = "ACQUISITION_TIMED_OUT"))
        assertEquals("REQUIRED_TOOL_ACQUISITION_TIMED_OUT", acquisition.errorCode)
        assertEquals(JsonPrimitive(true), acquisition.failureDetails?.get("retryable"))
        assertEquals(JsonPrimitive("CATALOG_CAPABILITIES_ADVERTISED"), GitHubCapabilityReadiness.observe(read, read, null)["github_prerequisite_observation"])
    }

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
        assertEquals("REQUIRED_TOOL_SCHEMA_UNAVAILABLE", GitHubCapabilityReadiness.blockerCode(known))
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
        assertEquals(JsonPrimitive("ABSENT_FROM_SELECTED_INVENTORY"), hidden["github_inventory_state"])
        assertEquals(JsonPrimitive("UNTESTED_BY_INVENTORY"), hidden["repository_authorization_state"])
        assertEquals(JsonPrimitive("AUTHORIZED_SCHEMA_NOT_EXPOSED"), missing["github_inventory_state"])
    }

    @Test fun decisionOnlyInventoryBlocksBeforeDispatchAndOffersOfflineAnalysis() {
        val decision = AgentToolDefinition("github_decide", "Saved choice", JsonObject(emptyMap()))
        val failure = requireNotNull(GitHubCapabilityReadiness.initialFailure(listOf(decision), listOf(decision)))
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive("APPLICATION"), failure.failureDetails?.get("failure_origin"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(0), failure.failureDetails?.get("github_authorized_tool_count"))
        assertTrue(failure.message.contains("Analyze GitHub evidence offline:"))
        assertTrue(failure.message.contains("gh auth status"))
        assertTrue(failure.message.contains("gh run view RUN_ID --log-failed"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("resume_from_checkpoint"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("permission_bypass_allowed"))
    }

    @Test fun authorizedReadOrAdvertisedDiscoveryCanStillProceed() {
        val read = AgentToolDefinition("github_read", "Read source", JsonObject(emptyMap()))
        val discovery = AgentToolDefinition("discover_available_tools", "Discover authorized tools", JsonObject(emptyMap()))
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(emptyList(), listOf(read)))
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(listOf(discovery), emptyList()))
        assertTrue(GitHubCapabilityReadiness.initialFailure(emptyList(), listOf(read.copy(modelVisible = false))) != null)
    }

    @Test fun repeatedAdmissionUsesCurrentInventoryAndRecoversAfterConfigurationChanges() {
        repeat(3) {
            val blocked = requireNotNull(GitHubCapabilityReadiness.initialFailure(emptyList(), emptyList()))
            assertEquals(JsonPrimitive(false), blocked.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive(false), blocked.failureDetails?.get("retryable"))
        }
        val read = AgentToolDefinition("github_read", "Read source", JsonObject(emptyMap()))
        assertEquals(null, GitHubCapabilityReadiness.initialFailure(listOf(read), listOf(read)))
        assertTrue(GitHubCapabilityReadiness.initialFailure(emptyList(), emptyList()) != null)
    }

    @Test fun localCatalogSelectionDoesNotSuppressTheLiveRepositoryPreflight() {
        val call = ProviderEvent.ToolCall("catalog", "discover_available_tools", JsonObject(mapOf("catalog_only" to JsonPrimitive(true))))
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Local inventory"), false)
        val exchange = AgentToolExchange(listOf(call), listOf(result))
        assertTrue(GitHubCapabilityReadiness.onlyLocalCatalogHistory(emptyList()))
        assertTrue(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange)))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(calls = listOf(call.copy(name = "github_context"))))))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(calls = listOf(call.copy(arguments = JsonObject(emptyMap())))))))
        val hint = JsonObject(call.arguments + ("repository_hint" to JsonObject(emptyMap())))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(calls = listOf(call.copy(arguments = hint))))))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(results = emptyList()))))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(results = listOf(result.copy(isError = true))))))
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange.copy(results = listOf(result.copy(sharedResult = true))))))
        val probe = requireNotNull(
            GitHubCapabilityReadiness.statusProbe(
                listOf(GitHubOperationTool.definition("github_context").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main"))
            )
        )
        assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(listOf(exchange, AgentToolExchange(listOf(probe), listOf(result.copy(callId = probe.callId))))))
    }

    @Test fun preflightUsesOnlyOneNativeSelectedRepositoryAndLiveStatusAction() {
        val selected = GitHubOperationTool.definition("github_context", "github_context__selected").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "feature/current"
        )
        val call = requireNotNull(GitHubCapabilityReadiness.statusProbe(listOf(selected)))
        assertEquals(selected.name, call.name)
        assertEquals(JsonPrimitive("status"), call.arguments["action"])
        assertEquals(JsonPrimitive("owner"), call.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), call.arguments["repo"])
        assertEquals(JsonPrimitive("feature/current"), call.arguments["ref"])
        assertEquals(JsonPrimitive(true), call.arguments["verify_live"])
        assertEquals(call, GitHubCapabilityReadiness.statusProbe(listOf(selected)))
        assertEquals(null, GitHubCapabilityReadiness.statusProbe(listOf(selected.copy(modelVisible = false))))
        assertEquals(null, GitHubCapabilityReadiness.statusProbe(listOf(selected.copy(githubSelectedRef = null))))
        assertEquals(null, GitHubCapabilityReadiness.statusProbe(listOf(selected, selected.copy(name = "github_context__other"))))
    }

    @Test fun preflightBlocksTypedAccessErrorsButNotRateLimitsOrUnrelatedResults() {
        val definition = GitHubOperationTool.definition("github_context").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "main"
        )
        val call = requireNotNull(GitHubCapabilityReadiness.statusProbe(listOf(definition)))
        val denied = AgentToolResult(call.callId, ToolResultContent.Text("Denied"), true, errorCode = "GITHUB_NOT_FOUND_OR_INACCESSIBLE")
        val exchange = AgentToolExchange(listOf(call), listOf(denied))
        val blocker = requireNotNull(GitHubCapabilityReadiness.probeFailure(exchange))
        assertEquals("BLOCKED", blocker.taskOutcome)
        assertEquals("GITHUB_NOT_FOUND_OR_INACCESSIBLE", blocker.errorCode)
        assertTrue(blocker.message.contains("absent or inaccessible"))
        assertEquals(null, GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(denied.copy(errorCode = "GITHUB_PRIMARY_RATE_LIMITED")))))
        assertEquals(null, GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(denied.copy(isError = false)))))
        assertEquals(null, GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(denied.copy(sharedResult = true)))))
        assertEquals(null, GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(denied.copy(callId = "different")))))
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
