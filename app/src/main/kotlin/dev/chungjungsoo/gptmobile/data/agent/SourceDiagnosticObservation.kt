package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Read-only probe evidence for this response. Discovery and reused answers are not executed tests. */
internal class SourceDiagnosticObservation(private val intent: SourceAcquisitionIntent) {
    private data class Counts(var executed: Int = 0, var failed: Int = 0, var blocked: Int = 0, var reused: Int = 0)
    private val search = Counts()
    private val crawl = Counts()
    private val pageReads = Counts()
    private val observedCalls = mutableSetOf<String>()
    private val errors = linkedSetOf<String>()

    @Synchronized
    fun observe(callId: String, toolName: String, dispatched: Boolean, failed: Boolean, reused: Boolean, errorCode: String?) {
        val category = category(toolName) ?: return
        if (observedCalls.size >= 256 || !observedCalls.add(callId)) return
        val count = when {
            category == "search" -> search
            category == "page" && intent.requiresCrawler -> pageReads
            else -> crawl
        }
        when {
            reused -> count.reused++
            !dispatched -> count.blocked++
            else -> {
                count.executed++
                if (failed) count.failed++
            }
        }
        if (failed && errors.size < 16 && errorCode?.matches(Regex("[A-Z0-9_]{1,96}")) == true) errors += errorCode
    }

    @Synchronized
    fun receipt(responseDelivered: Boolean, blocked: Boolean = false): JsonObject = buildJsonObject {
        val required = listOfNotNull(search.takeIf { intent.search }, crawl.takeIf { intent.crawl })
        val observed = required.count { it.executed > 0 }
        put("schema", "gptmobile.source-diagnostics.v1")
        put("response_delivered", responseDelivered)
        put(
            "task_outcome",
            when {
                blocked -> "BLOCKED"
                observed == 0 -> "NOT_EXECUTED"
                observed < required.size -> "PARTIAL"
                else -> "PROBES_EXECUTED"
            }
        )
        put(
            "task_verification",
            when {
                observed == 0 -> "NOT_MEASURED"
                required.any { it.failed > 0 } -> "OBSERVED_ERRORS"
                else -> "LIMITED_PROBE_EVIDENCE"
            }
        )
        put("exhaustive_coverage_verified", false)
        put("independent_verification", false)
        fun details(requested: Boolean, counts: Counts) = buildJsonObject {
            put("requested", requested)
            put("executed", counts.executed)
            put("failed", counts.failed)
            put("blocked", counts.blocked)
            put("reused", counts.reused)
        }
        put("search", details(intent.search, search))
        put("crawl", details(intent.crawl, crawl))
        put("auxiliary_page_reads", details(false, pageReads))
        put("error_codes", JsonArray(errors.map(::JsonPrimitive)))
    }

    @Synchronized
    fun summary(): String {
        fun row(name: String, counts: Counts) = if (counts.executed == 0) "$name: not executed" else "$name: ${counts.executed} probes executed, ${counts.failed} failed"
        val rows = listOfNotNull(row("Search", search).takeIf { intent.search }, row(if (intent.requiresCrawler) "Crawler" else "Page reader", crawl).takeIf { intent.crawl })
        return rows.joinToString(" · ") + ". These observations do not establish exhaustive coverage or independent verification."
    }

    companion object {
        fun category(name: String): String? {
            val normalized = name.substringAfterLast("__").lowercase(java.util.Locale.ROOT)
            if (normalized == "discover_available_tools") return null
            return when {
                normalized == "crawler" || normalized.endsWith("_crawl") -> "crawl"
                normalized == "read_url" || normalized.endsWith("_scrape") -> "page"
                normalized in setOf("web_search", "brave_search", "brave_web_search", "brave_news_search", "bing_search", "google_search", "tavily-search", "tavily_search", "exa_search", "duckduckgo_search", "searxng_search", "firecrawl_search", "multi_web_search", "web_search_multi") -> "search"
                else -> null
            }
        }

        fun readinessMissing(intent: SourceAcquisitionIntent, names: Collection<String>): Set<String> {
            val categories = names.mapNotNull(::category).toSet()
            val readerReady = "crawl" in categories || !intent.requiresCrawler && "page" in categories
            return listOfNotNull("search".takeIf { intent.search && "search" !in categories }, "crawl".takeIf { intent.crawl && !readerReady }).toSet()
        }

        fun blockedReport(missing: Set<String>): String =
            "Search/crawler tests were not executed. The selected profile has no ready authorized ${missing.sorted().joinToString(" or ")} capability. " +
                "This is a capability-readiness blocker, not a failed provider request. Check the service and profile tool selections, then inspect the selected connection's status if it uses a connector. " +
                "Keep existing permissions unchanged until you choose the intended capability. A crawler probe also needs a seed URL. " +
                "After readiness and required inputs are available, run bounded probes and retain their errors and results before claiming test coverage."

        fun acceptedReceipt(value: JsonObject?): JsonObject? = value?.takeIf {
            it["schema"] == JsonPrimitive("gptmobile.source-diagnostics.v1") &&
                (it["task_outcome"] as? JsonPrimitive)?.content in setOf("BLOCKED", "NOT_EXECUTED", "PARTIAL", "PROBES_EXECUTED") &&
                (it["task_verification"] as? JsonPrimitive)?.content in setOf("NOT_MEASURED", "OBSERVED_ERRORS", "LIMITED_PROBE_EVIDENCE")
        }
    }
}
