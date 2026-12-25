package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalPageEnrichmentTest {
    private val originalUrl = "https://example.org/source?utm_source=search"
    private val secondUrl = "https://example.org/second"
    private val captured = "The captured report supplies direct evidence for this bounded retrieval fixture. Its passage remains tied to the discovered URL and does not add a search-engine vote."
    private fun pages(vararg values: JsonObject) = buildJsonObject { put("results", JsonArray(values.toList())) }
    private fun page(url: String, content: String, truncated: Boolean = false) = buildJsonObject {
        put("url", url)
        put("status", "completed")
        put("content", content)
        put("truncated", truncated)
        put("capturedAtMillis", 1_800_000_000_000L)
    }
    private fun source(url: String, title: String) = buildJsonObject {
        put("url", url)
        put("title", title)
        put("snippet", "Search lead for the project evidence.")
        put("publishedDate", "2026-12-01T00:00:00Z")
        put("engine", "fixture")
    }
    private fun search() = object : AgentTool {
        override val definition = AgentToolDefinition("web_search", "fixture", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("sources", JsonArray(listOf(source(originalUrl, "Original report"), source(secondUrl, "Second report"))))
                }
            ),
            false
        )
    }
    private fun runtime(queries: Int = 1) = RetrievalRuntime(
        RetrievalIntelligenceSettings(),
        RetrievalLimits(queries, 3, 2, 1, 1),
        { true },
        generate = { stage, _, _ -> if (stage == RetrievalStage.PLAN) RetrievalModelOutput("{\"queries\":[\"focused variant\"]}", "fixture", "fixture") else null },
        budget = RetrievalBudget()
    )
    private fun sources(result: AgentToolResult): List<JsonObject> = (((result.content as ToolResultContent.Json).value.jsonObject["sources"]) as JsonArray).map { it.jsonObject }

    @Test
    fun readingPreservesOriginalRankAndSameUrlPublicationMetadata() = runBlocking {
        val tool = RetrievalIntelligenceTool(search(), runtime(), "Project details", true, readPages = { _, _ -> pages(page("https://example.org/source", captured)) })
        val result = sources(tool.execute("read", buildJsonObject { put("query", "Project details") }))
        assertEquals(2, result.size)
        val read = result.single { it["url"] == JsonPrimitive(originalUrl) }
        assertEquals(1.0 / 61, read["rankScore"]!!.jsonPrimitive.double, 0.00000001)
        assertEquals(JsonPrimitive("Original report"), read["title"])
        assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(), read["publishedAt"]!!.jsonPrimitive.long)
        assertEquals(JsonPrimitive("CAPTURED_PASSAGE"), read["evidenceKind"])
        assertTrue(read["passage"]!!.jsonPrimitive.content.contains("captured report"))
    }

    @Test
    fun unrequestedPageUrlsCannotEnterTheAdmittedEvidenceSet() = runBlocking {
        val tool = RetrievalIntelligenceTool(search(), runtime(), "Project details", true, readPages = { _, _ ->
            pages(page("https://example.org/source", captured), page("https://invented.example.org/not-discovered", "Unrequested material"))
        })
        val result = sources(tool.execute("read", buildJsonObject { put("query", "Project details") }))
        assertEquals(setOf(originalUrl, secondUrl), result.map { it["url"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun eachRealQueryContributesOnceAfterPageEnrichment() = runBlocking {
        val tool = RetrievalIntelligenceTool(search(), runtime(queries = 2), "Project details", true, readPages = { _, _ -> pages(page("https://example.org/source", captured)) })
        val read = sources(tool.execute("read", buildJsonObject { put("query", "Project details") })).single { it["url"] == JsonPrimitive(originalUrl) }
        assertEquals(2.0 / 61, read["rankScore"]!!.jsonPrimitive.double, 0.00000001)
    }

    @Test
    fun explicitLossMarkersCannotBeCancelledByReaderFalseFlag() = runBlocking {
        val tool = RetrievalIntelligenceTool(search(), runtime(), "Project details", true, readPages = { _, _ -> pages(page("https://example.org/source", "$captured [truncated]")) })
        val read = sources(tool.execute("read", buildJsonObject { put("query", "Project details") })).single { it["url"] == JsonPrimitive(originalUrl) }
        assertEquals(JsonPrimitive(true), read["truncated"])
    }
}
