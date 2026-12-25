package dev.chungjungsoo.gptmobile.data.crawl

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class GatewayCrawlProgress(
    val owner: String,
    val level: String,
    val maxSources: Int,
    val jobId: String = "",
    val attemptedPages: Int = 0,
    val uniqueSources: Int = 0,
    val physicalRequests: Int = 0,
    val downloadedBytes: Long = 0,
    val receipts: Map<String, JsonObject> = emptyMap()
)

internal data class GatewayCrawlPlan(
    val level: String,
    val sources: Int,
    val pages: Int,
    val requests: Int,
    val depth: Int,
    val seconds: Int,
    val bytes: Int = 128 * 1024 * 1024
) {
    fun bounded(maxPages: Int, maxDepth: Int): GatewayCrawlPlan {
        require(maxPages in 1..100 && maxDepth in 0..5)
        return copy(sources = minOf(sources, maxPages), pages = minOf(pages, maxPages), depth = minOf(depth, maxDepth))
    }

    fun request(id: String, seeds: List<String>, query: String, searchAllowed: Boolean, background: Boolean = true): JsonObject {
        require(seeds.size <= pages) { "Use at most $pages public URLs at the selected research depth." }
        require(query.length <= 4000)
        require(seeds.isNotEmpty() || searchAllowed && query.isNotBlank()) { "Provide public URLs or enable Web search and configure a search provider on the Gateway." }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("operation", "web_research")
            put("operationId", id)
            put("rootRunId", id)
            // Supplying URLs never discloses the accompanying question to a search provider.
            if (seeds.isEmpty()) put("query", query) else put("seeds", JsonArray(seeds.map(::JsonPrimitive)))
            put(
                "options",
                buildJsonObject {
                    put("level", level)
                    put("automatic", true)
                    put("background", background)
                    put("maxSources", sources)
                    put("maxPages", pages)
                    put("maxDepth", depth)
                    put("maxPhysicalRequests", requests)
                    put("maxBytes", bytes)
                    put("timeSeconds", seconds)
                }
            )
        }
    }

    companion object {
        fun forLevel(level: String): GatewayCrawlPlan = when (level) {
            "instant" -> GatewayCrawlPlan(level, 2, 4, 12, 0, 15)
            "medium" -> GatewayCrawlPlan(level, 5, 10, 35, 1, 40)
            "high" -> GatewayCrawlPlan(level, 10, 20, 85, 1, 90)
            "extra_high" -> GatewayCrawlPlan(level, 20, 50, 220, 2, 300)
            "pro" -> GatewayCrawlPlan(level, 40, 100, 500, 3, 900)
            else -> error("Unknown crawler effort")
        }
    }
}

internal fun JsonObject.crawlString(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
internal fun JsonObject.crawlInt(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

internal fun GatewayCrawlProgress.command(root: String, action: String, cursor: Int = 0): JsonObject = buildJsonObject {
    require(action in setOf("status", "results", "cancel", "pause", "resume"))
    put("schemaVersion", 1)
    put("operation", "web_job_status")
    put("action", action)
    if (jobId.isEmpty()) put("rootRunId", root) else put("jobId", jobId)
    if (action == "results") put("cursor", cursor)
}

internal fun GatewayCrawlProgress.observe(status: JsonObject, maxPages: Int): GatewayCrawlProgress {
    val id = status.crawlString("jobId")
    require(id.matches(Regex("[a-f0-9]{64}")) && (jobId.isEmpty() || id == jobId))
    val attempts = requireNotNull(status.crawlInt("attemptedPages"))
    val sources = requireNotNull(status.crawlInt("uniqueSources"))
    val requests = requireNotNull(status.crawlInt("physicalRequests"))
    val bytes = requireNotNull((status["downloadedBytes"] as? JsonPrimitive)?.longOrNull)
    require(attempts in attemptedPages..maxPages && sources in uniqueSources..maxSources && requests in physicalRequests..500 && bytes in downloadedBytes..134217728L)
    // Cache use, discovery and duplicate status belong to this job. A cached source can be reused
    // by another job with a different observation without mutating the original capture.
    val observations = (status["receipts"] as? JsonArray).orEmpty().map { it as JsonObject }
    require(observations.size <= maxPages)
    val records = observations.associate { row ->
        val source = row.crawlString("evidenceId")
        require(source.matches(Regex("[a-f0-9]{64}")))
        source to JsonObject(row.filterKeys { it in setOf("cacheHit", "duplicateOf", "nearDuplicateOf", "foundBy", "contentHash") })
    }
    require(records.size == observations.size)
    return copy(jobId = id, attemptedPages = attempts, uniqueSources = sources, physicalRequests = requests, downloadedBytes = bytes, receipts = records)
}

/** The hash covers the original UTF-8 text, before any display excerpt or passage projection. */
internal fun gatewayCapture(row: JsonObject): CrawlPage {
    val source = row.crawlString("evidenceId")
    val text = row.crawlString("text")
    require(source.matches(Regex("[a-f0-9]{64}")) && row.crawlString("sourceId") == source)
    require(text.isNotBlank() && text.toByteArray().size <= 256_000 && crawlHash(text) == row.crawlString("contentHash"))
    val time = requireNotNull((row["retrievedAt"] as? JsonPrimitive)?.longOrNull)
    require(time > 0)
    val backend = row.crawlString("backend")
    val type = row.crawlString("sourceType")
    require(backend.length in 1..96 && type in setOf("live", "archive"))
    val metadata = JsonObject(row.filterKeys { it in setOf("evidenceId", "backend", "sourceType", "complete", "archiveProvenance", "imageId", "artifactHash", "engines") })
    return CrawlPage(
        url = CrawlPolicy.url(row.crawlString("url")),
        finalUrl = CrawlPolicy.url(row.crawlString("finalUrl")),
        title = row.crawlString("title").take(512),
        content = text,
        links = (row["links"] as? JsonArray).orEmpty().take(32).mapNotNull { link ->
            runCatching { CrawlPolicy.url((link as JsonPrimitive).content) }.getOrNull()
        },
        engine = "Gateway · $backend" + if (type == "archive") " · archive" else "",
        truncated = (row["complete"] as? JsonPrimitive)?.booleanOrNull != true,
        retrievedAt = time,
        metadata = metadata,
        sourceId = source
    )
}
