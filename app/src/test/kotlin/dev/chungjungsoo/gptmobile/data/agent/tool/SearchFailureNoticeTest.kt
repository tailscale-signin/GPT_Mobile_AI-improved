package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFailureNoticeTest {
    @Test fun aSingleRefusingEngineExplainsWhyNothingTookOver() = runBlocking {
        val result = search("CHALLENGE")
        val notice = notice(result)
        assertTrue(notice, notice.contains("challenge"))
        assertTrue(notice, notice.contains("returns the same refusal"))
        assertTrue(notice, notice.contains("Settings › Plugins & Tools"))
        assertEquals("PROVIDER", cause(result))
        assertEquals("SOURCE_ACCESS_BLOCKED", report(result))
    }

    @Test fun severalFailedEnginesNameEachOutcomeWithoutBlamingTheSelection() = runBlocking {
        val result = search("TIMEOUT", "CHALLENGE", "DNS_FAILED")
        val notice = notice(result)
        for (outcome in listOf("engine-0: timeout", "engine-1: challenge", "engine-2: dns failed")) assertTrue(notice, notice.contains(outcome))
        assertFalse(notice, notice.contains("only search engine"))
        assertEquals("PROVIDER", cause(result))
        assertEquals("SOURCE_UNAVAILABLE", report(result))
    }

    @Test fun aReplyTheAppCannotReadIsReportedAsItsOwnDefect() = runBlocking {
        val result = search("TIMEOUT", "PARSE_FAILED")
        assertEquals("UNREADABLE", cause(result))
        assertEquals("PARSING_ERROR", report(result))
        val unexplained = search("TIMEOUT", "UNAVAILABLE")
        assertEquals("UNKNOWN", cause(unexplained))
        assertEquals("TOOL_FAILURE", report(unexplained))
    }

    /** #4211: one engine refused the connection. That code was not known, so the search was filed as a fault of the app. */
    @Test fun aRefusedConnectionAndAnErrorStatusAreConditionsOfTheEngine() = runBlocking {
        for (code in listOf("CONNECTION_REFUSED", "ROUTE_UNAVAILABLE", "TOOL_TIMEOUT", "TLS_FAILURE", "HTTP_503", "HTTP_404")) {
            val result = search("TIMEOUT", "RATE_LIMITED", code)
            assertEquals(code, "PROVIDER", cause(result))
            assertEquals(code, "SOURCE_UNAVAILABLE", report(result))
            assertFalse("unexplainedCode" in requireNotNull(result.executionReceipt))
        }
        val failure = SearchFailureNotice::Failure
        assertEquals("PROVIDER", SearchFailureNotice.cause(listOf(failure("UNAVAILABLE", 500), failure("UNAVAILABLE", 404))))
        assertEquals("UNKNOWN", SearchFailureNotice.cause(listOf(failure("UNAVAILABLE", null))))
        assertEquals("UNKNOWN", SearchFailureNotice.cause(listOf(failure("UNAVAILABLE", 200))))
        assertEquals("UNKNOWN", SearchFailureNotice.cause(listOf(failure("HTTP_200", null), failure("TIMEOUT", null))))
    }

    @Test fun anUnexplainedFailureNamesTheCodeThatNobodyKnew() = runBlocking {
        val result = search("TIMEOUT", "INVALID_ARGUMENTS")
        assertEquals("UNKNOWN", cause(result))
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), requireNotNull(result.executionReceipt)["unexplainedCode"])
        assertEquals("INVALID_ARGUMENTS", ToolReportDiagnostics.fields(event(result), result)["tool_error_code"])
        val internal = search("TIMEOUT", "UNAVAILABLE")
        assertEquals("APP_ERROR", ToolReportDiagnostics.fields(event(internal), internal)["tool_error_code"])
    }

    @Test fun anAnsweredSearchCarriesNoFailureNotice() = runBlocking {
        val result = search("CHALLENGE", null)
        assertFalse(result.isError)
        assertFalse("notice" in body(result))
        assertNull(cause(result))
    }

    private fun body(result: AgentToolResult) = (result.content as ToolResultContent.Json).value as JsonObject
    private fun notice(result: AgentToolResult) = (body(result)["notice"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun cause(result: AgentToolResult) = (result.executionReceipt?.get("failureCause") as? JsonPrimitive)?.contentOrNull
    private fun event(result: AgentToolResult) = ToolEvent(eventId = "event", runId = "run", sequence = 1, callId = result.callId, connectionUidSnapshot = null, connectionNameSnapshot = null, toolName = "web_search", modelToolName = "web_search", arguments = "{}", result = null, resultType = null, status = ToolEventStatus.COMPLETED)
    private fun report(result: AgentToolResult): String? = ToolReportDiagnostics.reportCode(event(result), result)

    /** One engine per code; null answers with a source. */
    private suspend fun search(vararg codes: String?): AgentToolResult = MultiEngineSearchTool(
        codes.mapIndexed { index, code ->
            val name = "engine-$index"
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition(
                    name,
                    "Web search",
                    buildJsonObject {
                        put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                        put("required", JsonArray(listOf(JsonPrimitive("query"))))
                    }
                )

                override suspend fun execute(callId: String, arguments: JsonObject) = if (code == null) {
                    AgentToolResult(callId, ToolResultContent.Text("Title: Captured source\nURL: https://example.org/1\nDescription: Evidence"), false)
                } else {
                    AgentToolResult(callId, ToolResultContent.Text("Engine failed"), true, errorCode = code, dispatched = true)
                }
            }
            ResolvedAgentTool(tool, name, name, "web_search", name)
        }
    ).execute("search", buildJsonObject { put("query", "current release notes") })
}
