package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Canonical operations over the existing scoped crawler. The crawler remains the
 * authority for dispatch, budgets, storage, recovery and current permissions.
 */
internal class WebIntelligenceTool(
    private val operation: String,
    private val crawler: AgentTool
) : AgentTool {
    override val managesExecutionBudget = true
    override val coordinatesChildWork = true
    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool =
        WebIntelligenceTool(operation, bind(crawler))

    override val definition = AgentToolDefinition(
        operation,
        when (operation) {
            "web_read" -> "Read one public page with authorized readers and bounded recovery. Returns source provenance."
            "web_extract" -> "Read a page and optionally project named fields from a JSON document."
            "web_crawl" -> "Explore bounded same-host pages from explicit seeds."
            "web_research" -> "Research public URLs. On a verified Gateway with authorized Web search, you can supply a question without seeds. Check running jobs with web_job_status."
            "web_job_status" -> "Refresh a research job, read its results, pause, resume, or cancel. Only resume continues acquisition."
            "web_evidence" -> "Retrieve an exact passage from a retained scoped job source."
            else -> "Check an exact quote against a retained scoped job source. A match establishes provenance only."
        },
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    fun string(name: String) = put(name, buildJsonObject { put("type", "string") })
                    fun integer(name: String, minimum: Int, maximum: Int) = put(
                        name,
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", minimum)
                            put("maximum", maximum)
                        }
                    )
                    when (operation) {
                        "web_read", "web_extract" -> string("url")
                        "web_crawl", "web_research" -> {
                            put(
                                "seeds",
                                buildJsonObject {
                                    put("type", "array")
                                    put("maxItems", 100)
                                    put("items", buildJsonObject { put("type", "string") })
                                }
                            )
                            string("query")
                            if (operation == "web_research") string("jobId")
                            integer("maxPages", 1, 100)
                            integer("maxDepth", 0, 5)
                        }
                        else -> {
                            string("jobId")
                            if (operation == "web_job_status") {
                                integer("cursor", 0, 100)
                                put(
                                    "action",
                                    buildJsonObject {
                                        put("type", "string")
                                        put("enum", JsonArray(jobActions.map(::JsonPrimitive)))
                                    }
                                )
                            }
                            if (operation != "web_job_status") {
                                string("sourceId")
                                integer("cursor", 0, 100)
                                integer("start", 0, 256000)
                                integer("end", 0, 256000)
                                if (operation == "web_verify") string("quote")
                            }
                        }
                    }
                    if (operation == "web_extract") {
                        put(
                            "fields",
                            buildJsonObject {
                                put("type", "array")
                                put("maxItems", 50)
                                put("items", buildJsonObject { put("type", "string") })
                            }
                        )
                    }
                }
            )
            val required = when (operation) {
                "web_read", "web_extract" -> listOf("url")
                "web_crawl" -> listOf("seeds")
                "web_research" -> emptyList()
                "web_job_status" -> listOf("jobId")
                "web_verify" -> listOf("jobId", "sourceId", "quote")
                else -> listOf("jobId", "sourceId")
            }
            put("required", JsonArray(required.map(::JsonPrimitive)))
            put("additionalProperties", false)
        }
    )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        fun failure(message: String) = AgentToolResult(callId, ToolResultContent.Text(message), true, errorCode = "WEB_INVALID_REQUEST", dispatched = false)
        val action = when (operation) {
            "web_read", "web_extract" -> "fetch"
            "web_crawl" -> "start"
            "web_research" -> if ("jobId" in arguments) "resume" else "start"
            "web_job_status" -> ((arguments["action"] as? JsonPrimitive)?.contentOrNull ?: "status")
                .takeIf { it in jobActions } ?: return failure("Unsupported job action")
            else -> "results"
        }
        val forwarded = arguments.filterKeys { it in setOf("url", "seeds", "query", "maxPages", "maxDepth", "jobId", "cursor") }.toMutableMap()
        forwarded["action"] = JsonPrimitive(action)
        if (action == "start" || action == "resume") forwarded["mode"] = JsonPrimitive("deep")
        val result = crawler.execute(callId, JsonObject(forwarded))
        if (result.isError) return result
        if (operation !in setOf("web_evidence", "web_verify", "web_extract")) return result
        val payload = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject
            ?: return failure("Crawler did not return structured evidence")
        if (operation == "web_extract") {
            val fields = (arguments["fields"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.take(50)
            val pages = (payload["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { page ->
                val parsed = runCatching { Json.parseToJsonElement((page["content"] as? JsonPrimitive)?.content.orEmpty()) as? JsonObject }.getOrNull()
                val projection = if (fields.isEmpty()) parsed else parsed?.filterKeys { it in fields }?.let(::JsonObject)
                JsonObject(page + mapOf("structured" to (projection ?: JsonObject(emptyMap()))))
            }
            val projected = ToolResultContent.Json(JsonObject(payload + ("results" to JsonArray(pages))))
            return result.copy(content = projected, retainedContent = projected)
        }
        val sourceId = (arguments["sourceId"] as? JsonPrimitive)?.contentOrNull
        val page = (payload["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .firstOrNull { (it["sourceId"] as? JsonPrimitive)?.contentOrNull == sourceId }
            ?: return failure("Source is absent from this results window; use its cursor")
        val content = (page["content"] as? JsonPrimitive)?.content.orEmpty()
        val start = (arguments["start"] as? JsonPrimitive)?.intOrNull ?: 0
        fun splitsCharacter(offset: Int) = offset in 1 until content.length && content[offset - 1].isHighSurrogate() && content[offset].isLowSurrogate()
        if (start !in 0..content.length || splitsCharacter(start)) return failure("Invalid UTF-16 start offset")
        val limit = minOf(content.length, start + 4000)
        val end = (arguments["end"] as? JsonPrimitive)?.intOrNull ?: if (splitsCharacter(limit)) limit - 1 else limit
        if (end <= start || end > content.length || end - start > 8000 || splitsCharacter(end)) return failure("Invalid UTF-16 passage range")
        val passage = content.substring(start, end)
        val receipt = buildJsonObject {
            put("schemaVersion", 1)
            put("sourceId", requireNotNull(sourceId))
            put("contentHash", (page["contentHash"] as? JsonPrimitive)?.content.orEmpty())
            put("url", (page["finalUrl"] as? JsonPrimitive)?.content.orEmpty())
            put("start", start)
            put("end", end)
            put("offsetUnit", "utf16")
            put("startCodePoint", content.codePointCount(0, start))
            put("endCodePoint", content.codePointCount(0, end))
            page["citationMetadata"]?.let { put("citationMetadata", it) }
            put("passage", passage)
            put("verificationScope", "exact_source_passage")
            if (operation == "web_verify") put("exactMatch", passage == (arguments["quote"] as? JsonPrimitive)?.contentOrNull)
        }
        return result.copy(content = ToolResultContent.Json(receipt), retainedContent = ToolResultContent.Json(receipt))
    }

    companion object {
        private val jobActions = listOf("status", "results", "pause", "resume", "cancel")
        val operations = listOf("web_read", "web_extract", "web_crawl", "web_research", "web_job_status", "web_evidence", "web_verify")
    }
}
