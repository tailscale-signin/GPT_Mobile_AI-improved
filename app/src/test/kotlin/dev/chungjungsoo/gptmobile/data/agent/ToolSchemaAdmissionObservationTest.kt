package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ToolSchemaAdmissionObservationTest {
    private var priorEnabled = false

    @Before fun track() {
        priorEnabled = AppLogRecorder.enabled.value
        AppLogRecorder.setEnabled(true)
        ToolCatalogDiagnostics.clear()
    }

    @After fun restore() {
        ToolCatalogDiagnostics.clear()
        AppLogRecorder.setEnabled(priorEnabled)
    }

    private fun definition(name: String, description: String) = AgentToolDefinition(name, description, buildJsonObject { put("type", "object") })

    private fun snapshot() = ToolCatalogDiagnostics.snapshot().single { it["kind"] == JsonPrimitive("tool_catalog_stage") && it["stage"] == JsonPrimitive("provider_round") }

    @Test fun ordinaryExplicitRequirementSurvivesReplayAndReportsIndependentBudgetUnits() {
        val search = definition("web_search", "Search current sources")
        val optional = definition("unrelated_reader", "Optional reference ".repeat(18))
        val limits = AgentRunLimits(contextTokens = 2048, initialContextTokens = 1000, finalResponseReserveTokens = 512, maxToolCalls = 256, maxToolOutputBytes = 24576, taskObjectiveRequest = "Call web_search.")
        val fitted = fitProviderToolSchemas(listOf(optional, search), limits, initialSchemaTokens = 0, replayTokens = 100)
        assertEquals(listOf(search), fitted)
        val budget = GitHubSchemaBudget(2048, 1100, 512, 128, wireSafety = true)
        assertTrue(providerSchemaTokens(optional, false) <= budget.available)
        assertTrue(providerSchemaTokens(optional, false) + providerSchemaTokens(search, false) > budget.available)
        val row = snapshot()
        assertEquals(JsonPrimitive(budget.available), row["schemaAllowance"])
        val observed = row.getValue("schemaBudget").jsonObject
        assertEquals(JsonPrimitive(1000), observed["inputTokens"])
        assertEquals(JsonPrimitive(100), observed["replayTokens"])
        assertEquals(JsonPrimitive(512), observed["replyReserveTokens"])
        assertEquals(JsonPrimitive(budget.reservedSafety), observed["safetyReserveTokens"])
        assertEquals(JsonPrimitive(providerSchemaTokens(search, false)), observed["requiredSchemaTokens"])
        assertEquals(JsonPrimitive(providerSchemaTokens(search, false)), observed["admittedSchemaTokens"])
        assertEquals(JsonPrimitive(24576), observed["configuredToolOutputByteLimit"])
        assertEquals(JsonPrimitive(256), observed["configuredToolCallLimit"])
        assertEquals(JsonPrimitive("UTF8_ESTIMATE"), observed["measurement"])
        assertEquals(JsonPrimitive(false), observed["executionAuthority"])
        assertFalse(row.toString().contains("Optional reference"))
        assertFalse(row.toString().contains("Call web_search"))
    }

    @Test fun requiredSchemaShortfallRejectsBeforeDispatchWithoutSpendingTheReplyReserve() {
        val search = definition("web_search", "Required constraints ".repeat(500))
        val limits = AgentRunLimits(contextTokens = 2048, initialContextTokens = 1000, finalResponseReserveTokens = 512, maxToolCalls = 256, taskObjectiveRequest = "Use web_search.")
        val error = assertThrows(GitHubToolContextBudgetException::class.java) { fitProviderToolSchemas(listOf(search), limits, 0, 100) }
        assertTrue(error.requiredSchemaTokens > error.availableSchemaTokens)
        assertEquals(JsonPrimitive(false), error.providerFailure().failureDetails?.get("dispatched"))
        val observed = snapshot().getValue("schemaBudget").jsonObject
        assertEquals(JsonPrimitive(false), observed["requiredSchemasFit"])
        assertEquals(JsonPrimitive(0), observed["admittedSchemaCount"])
        assertEquals(JsonPrimitive(1), observed["omittedSchemaCount"])
        assertEquals(JsonPrimitive(512), observed["replyReserveTokens"])
        assertEquals(JsonPrimitive(256), observed["configuredToolCallLimit"])
    }

    @Test fun aFocusedGithubDependencyRetainsItsMeasuredWindowAheadOfOptionalReads() {
        val required = definition("github_watch_checks", "Observe required checks")
        val optional = definition("github_issue", "Optional issue fields ".repeat(100))
        val cap = providerSchemaTokens(required, true).toInt()
        val limits = AgentRunLimits(githubTask = true, githubMode = true, contextTokens = 8192, finalResponseReserveTokens = 1024)
        val fitted = fitProviderToolSchemas(listOf(optional, required), limits, 0, 256, maxSchemaTokens = cap, focusedOperation = required.name)
        assertEquals(listOf(required), fitted)
        val observed = snapshot().getValue("schemaBudget").jsonObject
        assertEquals(JsonPrimitive(cap), observed["schemaAllowanceTokens"])
        assertEquals(JsonPrimitive(0), observed["remainingSchemaTokens"])
        assertEquals(JsonPrimitive(1024), observed["replyReserveTokens"])
        assertEquals(JsonPrimitive(true), observed["requiredSchemasFit"])
    }
}
