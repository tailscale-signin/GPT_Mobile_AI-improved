package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebIntelligenceToolTest {
    private class Reader : AgentTool {
        var arguments = JsonObject(emptyMap())
        override val definition = AgentToolDefinition("crawler", "fixture", JsonObject(emptyMap()))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            this.arguments = arguments
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "results",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("sourceId", "source")
                                        put("contentHash", "hash")
                                        put("finalUrl", "https://example.org/")
                                        put("content", "alpha beta")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
    }

    @Test fun readUsesExistingCrawler() = runBlocking {
        val reader = Reader()
        val result = WebIntelligenceTool("web_read", reader).execute("call", buildJsonObject { put("url", "https://example.org/") })
        assertFalse(result.isError)
        assertEquals(JsonPrimitive("fetch"), reader.arguments["action"])
    }

    @Test fun verifiesOnlyExactRetainedPassage() = runBlocking {
        val tool = WebIntelligenceTool("web_verify", Reader())
        val args = buildJsonObject {
            put("jobId", "job")
            put("sourceId", "source")
            put("start", 0)
            put("end", 5)
            put("quote", "alpha")
        }
        val result = tool.execute("call", args)
        assertEquals(JsonPrimitive(true), ((result.content as ToolResultContent.Json).value as JsonObject)["exactMatch"])
        val wrong = tool.execute("call", JsonObject(args + ("quote" to JsonPrimitive("invented"))))
        assertEquals(JsonPrimitive(false), ((wrong.content as ToolResultContent.Json).value as JsonObject)["exactMatch"])
    }

    @Test fun rejectsMissingSourceAndInvalidRange() = runBlocking {
        val tool = WebIntelligenceTool("web_evidence", Reader())
        val args = buildJsonObject {
            put("jobId", "job")
            put("sourceId", "missing")
        }
        assertTrue(tool.execute("call", args).isError)
        assertTrue(tool.execute("call", JsonObject(args + mapOf("sourceId" to JsonPrimitive("source"), "end" to JsonPrimitive(100)))).isError)
    }
}
