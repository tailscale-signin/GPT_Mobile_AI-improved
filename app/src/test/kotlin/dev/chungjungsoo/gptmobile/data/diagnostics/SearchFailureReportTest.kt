package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFailureReportTest {
    @Test fun cooldownRetainsItsLocalObservationAndBackoffWithoutInventingDispatch() {
        val result = cooldown()
        assertEquals("NO_ENGINE_SUCCEEDED", SearchFailureReport.observation("web_search", "search-call", result))
        assertEquals(
            mapOf("failed_stage" to "tool_precheck", "recovery_action" to "RETRY_AFTER_BACKOFF"),
            SearchFailureReport.recoveryFields("web_search", "search-call", result)
        )
        assertFalse(result.dispatched)
        assertFalse(result.outputBudgetExhausted)
        assertFalse(result.toolCallBudgetExhausted)
        assertEquals("PROVIDER_COOLDOWN", result.errorCode)
        assertFalse(SearchFailureReport.recoveryFields("web_search", "search-call", result).toString().contains("private"))
    }

    @Test fun cooldownCannotBeInferredFromForeignCallsProvidersOrContradictoryReceipts() {
        val original = cooldown()
        val receipt = requireNotNull(original.executionReceipt)
        for ((key, value) in listOf(
            "schema" to JsonPrimitive("foreign"),
            "callId" to JsonPrimitive("other-call"),
            "errorCode" to JsonPrimitive("TIMEOUT"),
            "provider" to JsonPrimitive("external_tool"),
            "phase" to JsonPrimitive("SEARCH_DISPATCH"),
            "state" to JsonPrimitive("FAILED"),
            "completedProviders" to JsonPrimitive(1),
            "dispatchedAttemptCount" to JsonPrimitive(1),
            "budgetRejectedAttemptCount" to JsonPrimitive(1)
        )) {
            for (changed in listOf(JsonObject(receipt + (key to value)), JsonObject(receipt - key))) {
                val result = original.copy(executionReceipt = changed)
                assertNull(key, SearchFailureReport.observation("web_search", "search-call", result))
                assertTrue(key, SearchFailureReport.recoveryFields("web_search", "search-call", result).isEmpty())
            }
        }
        for (result in listOf(original.copy(callId = "other"), original.copy(isError = false), original.copy(dispatched = true), original.copy(errorCode = null), original.copy(executionReceipt = null))) {
            assertNull(SearchFailureReport.observation("web_search", "search-call", result))
            assertTrue(SearchFailureReport.recoveryFields("web_search", "search-call", result).isEmpty())
        }
        for (tool in listOf("mcp__search", "read_url", "web_search__foreign")) {
            assertNull(SearchFailureReport.observation(tool, "search-call", original))
            assertTrue(SearchFailureReport.recoveryFields(tool, "search-call", original).isEmpty())
        }
        assertNull(SearchFailureReport.observation("web_search", "other-call", original))
    }

    @Test fun searchOutagesAndChallengesKeepTheirExistingCategories() {
        val original = cooldown()
        val receipt = requireNotNull(original.executionReceipt)
        val outage = original.copy(
            errorCode = "SEARCH_PROVIDERS_UNAVAILABLE",
            dispatched = true,
            executionReceipt = JsonObject(receipt + mapOf("errorCode" to JsonPrimitive("SEARCH_PROVIDERS_UNAVAILABLE"), "state" to JsonPrimitive("FAILED"), "dispatchedAttemptCount" to JsonPrimitive(1)))
        )
        assertEquals("NO_ENGINE_SUCCEEDED", SearchFailureReport.observation("web_search", "search-call", outage))
        assertEquals("NO_ENGINE_SUCCEEDED", SearchFailureReport.observation("web_search__selected", "search-call", outage))
        assertNull(SearchFailureReport.observation("other_search__selected", "search-call", outage))
        assertNull(SearchFailureReport.observation("web_search__selected", "other-call", outage))
        val mixed = outage.copy(executionReceipt = JsonObject(requireNotNull(outage.executionReceipt) + ("attemptCount" to JsonPrimitive(2))))
        assertEquals(mapOf("failed_stage" to "tool_execution"), SearchFailureReport.recoveryFields("web_search", "search-call", mixed))
        for (sent in listOf(JsonPrimitive(0), JsonPrimitive(3), JsonPrimitive("1"))) {
            val invalid = mixed.copy(executionReceipt = JsonObject(requireNotNull(mixed.executionReceipt) + ("dispatchedAttemptCount" to sent)))
            assertTrue(SearchFailureReport.recoveryFields("web_search", "search-call", invalid).isEmpty())
        }
        val challenge = outage.copy(
            errorCode = "CHALLENGE",
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.search-operation.v1")
                put("callId", "search-call")
                put("errorCode", "CHALLENGE")
                put("state", "FAILED")
                put("phase", "PROVIDER_RESPONSE")
                put("requestSent", true)
            }
        )
        assertEquals("UPSTREAM_CHALLENGE", SearchFailureReport.observation("web_search__selected", "search-call", challenge))
        assertTrue(SearchFailureReport.recoveryFields("web_search__selected", "search-call", challenge).isEmpty())
    }

    @Test fun documentAndSchemaAliasesKeepExactNativeCodesWithoutPublishingFreeText() {
        assertEquals("OUTPUT_LIMIT", IssueReportCodes.toolResult("DOCUMENT_EXTRACTION_REQUIRED"))
        assertEquals("TOOL_UNAVAILABLE", IssueReportCodes.toolResult("UNSUPPORTED_TOOL_SCHEMA"))
        for (code in listOf("DOCUMENT_EXTRACTION_REQUIRED private URL", "UNSUPPORTED_TOOL_SCHEMA private payload", "document_extraction_required", "unsupported_tool_schema")) assertNull(IssueReportCodes.toolResult(code))
        assertNull(IssueReportCodes.toolResult("PROVIDER_COOLDOWN"))
    }

    // Eleven reports of one run read TOOL_FAILURE although the app had only reached its own page allowance.
    @Test fun pageAllowancesAreReportedAsBudgetsNotToolFailures() {
        for (code in listOf("RETRIEVAL_PAGE_BUDGET_EXHAUSTED", "PAGE_EFFORT_EXHAUSTED")) {
            assertEquals("TOOL_BUDGET_EXHAUSTED", IssueReportCodes.toolResult(code))
            assertNull(IssueReportCodes.toolResult("$code private value"))
        }
    }

    @Test fun searchEffortExhaustionIsASeparateLocalBudgetAndKeepsItsPhase() {
        val original = cooldown()
        val result = original.copy(
            errorCode = "SEARCH_EFFORT_EXHAUSTED",
            executionReceipt = JsonObject(requireNotNull(original.executionReceipt) + ("errorCode" to JsonPrimitive("SEARCH_EFFORT_EXHAUSTED")))
        )
        assertEquals("TOOL_BUDGET_EXHAUSTED", IssueReportCodes.toolResult(result.errorCode))
        assertEquals("NO_ENGINE_SUCCEEDED", SearchFailureReport.observation("web_search", "search-call", result))
        assertEquals(mapOf("failed_stage" to "tool_precheck"), SearchFailureReport.recoveryFields("web_search", "search-call", result))
        assertEquals("SEARCH_EFFORT_EXHAUSTED", result.errorCode)
        assertNull(SearchFailureReport.observation("web_search__foreign", "search-call", result))
        fun withRefusals(value: JsonPrimitive) = result.copy(
            executionReceipt = JsonObject(requireNotNull(result.executionReceipt) + ("budgetRejectedAttemptCount" to value))
        )
        assertEquals("NO_ENGINE_SUCCEEDED", SearchFailureReport.observation("web_search", "search-call", withRefusals(JsonPrimitive(3))))
        for (badCount in listOf(JsonPrimitive(1), JsonPrimitive(4), JsonPrimitive("3"))) {
            assertNull(SearchFailureReport.observation("web_search", "search-call", withRefusals(badCount)))
        }
        val context = IssueReportContext.fromFields(
            "TOOL_RESULT",
            SearchFailureReport.recoveryFields("web_search", "search-call", result) + mapOf("operation" to "web_search", "dispatched" to result.dispatched, "retryable" to false),
            1_800_000_000_000L
        )
        assertEquals("tool_precheck", context.stage)
        assertEquals("web_search", context.operation)
        assertEquals(false, context.dispatched)
        assertEquals(false, context.retryable)
        assertNull(context.recoveryAction)
        assertFalse(result.dispatched)
        assertFalse(result.outputBudgetExhausted)
        assertFalse(result.toolCallBudgetExhausted)
        assertNull(IssueReportCodes.toolResult("SEARCH_EFFORT_EXHAUSTED private value"))
        assertNull(SearchFailureReport.observation("web_search", "foreign-call", result))
        assertNull(SearchFailureReport.observation("read_url", "search-call", result))
        assertTrue(SearchFailureReport.recoveryFields("web_search", "search-call", result.copy(dispatched = true)).isEmpty())
    }

    private fun cooldown() = AgentToolResult(
        "search-call",
        ToolResultContent.Text("private provider details"),
        true,
        errorCode = "PROVIDER_COOLDOWN",
        dispatched = false,
        executionReceipt = buildJsonObject {
            put("schema", "gptmobile.search-operation.v1")
            put("callId", "search-call")
            put("errorCode", "PROVIDER_COOLDOWN")
            put("phase", "SEARCH_AGGREGATION")
            put("provider", "selected_search_engines")
            put("state", "PRECHECK_REJECTED")
            put("completedProviders", 0)
            put("attemptCount", 3)
            put("dispatchedAttemptCount", 0)
            put("budgetRejectedAttemptCount", 0)
        }
    )
}
