package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Last-page success is never proof that earlier pages were collected or passed. */
internal object GitHubWorkflowJobEvidence {
    /** A page belongs to one authenticated traversal. The operation selectors,
     * envelope and response must agree before projecting the job rows. */
    fun completeReceipts(receipts: List<JsonObject>): List<JsonObject>? {
        val pages = mutableListOf<JsonObject>()
        var generation: JsonObject? = null
        // Only a new first page can recover from a changed or broken traversal.
        val start = receipts.indexOfLast { receipt ->
            val args = receipt["arguments"] as? JsonObject
            val result = receipt["result"] as? JsonObject
            val body = result?.get("data") as? JsonObject ?: result
            (args?.get("page") ?: body?.get("page") ?: JsonPrimitive(1)) == JsonPrimitive(1)
        }
        if (start < 0) return null
        for (receipt in receipts.subList(start, receipts.size)) {
            val args = receipt["arguments"] as? JsonObject ?: return null
            val result = receipt["result"] as? JsonObject ?: return null
            val body = result["data"] as? JsonObject ?: result
            val execution = receipt["execution"] as? JsonObject
            if (result["observationTruncated"] == JsonPrimitive(true) ||
                args["action"] != JsonPrimitive("jobs") ||
                receipt["requires_reconciliation"] == JsonPrimitive(true) ||
                execution?.get("requires_reconciliation") == JsonPrimitive(true) ||
                receipt["verification_eligible"] == JsonPrimitive(false)
            ) {
                return null
            }
            val page = args["page"] ?: body["page"] ?: JsonPrimitive(1)
            for (key in listOf("page", "per_page", "run_id", "run_attempt")) {
                if (key in args && key in body && args[key] != body[key]) return null
            }
            if (listOf("expected_head_sha", "head_sha", "commit_sha").any { it in args && args[it] != body["head_sha"] }) return null
            val token = execution?.get("pagination_generation")
            if (token != null && token !is JsonObject) return null
            if (page == JsonPrimitive(1)) {
                generation = token
            } else if (pages.isEmpty() || token != generation) {
                return null
            }
            pages += JsonObject(args.filterKeys { it in setOf("page", "per_page") } + body)
        }
        return completeJobs(pages)
    }

    fun completeJobs(pages: List<JsonObject>): List<JsonObject>? {
        fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val byPage = mutableMapOf<Int, JsonObject>()
        for (page in pages) {
            val index = if ("page" in page) page.number("page") ?: return null else 1
            if (index !in 1..1000) return null
            // A replacement page invalidates every later offset. Otherwise a
            // new prefix could silently borrow a stale passing suffix.
            if (index <= byPage.size) byPage.keys.removeAll { it >= index }
            if (index != byPage.size + 1) return null
            byPage[index] = page
        }
        val end = byPage.keys.maxOrNull() ?: return null
        val first = byPage.getValue(1)
        for (key in listOf("run_id", "run_attempt", "head_sha", "per_page")) {
            if (byPage.values.any { it[key] != first[key] }) return null
        }
        if ("per_page" in first && first.number("per_page") !in 1..100) return null
        // The latest receipt for each page must describe one contiguous traversal.
        // A terminal prefix, a page beyond the terminal, or an unstable inventory
        // cannot establish that all jobs were observed.
        for (index in 1..end) {
            val page = byPage[index] ?: return null
            if (page["has_more"] != JsonPrimitive(index < end) ||
                page["pagination_inconsistent"] == JsonPrimitive(true) ||
                page["upstream_changed_during_traversal"] == JsonPrimitive(true) ||
                (page["pagination_progress"] as? JsonObject)?.get("upstream_changed_during_traversal") == JsonPrimitive(true)
            ) {
                return null
            }
            if ("total_count" in page && (page.number("total_count") ?: return null) < 0) return null
        }
        val totals = byPage.values.mapNotNull { it.number("total_count") }.distinct()
        if (totals.size > 1) return null
        // Use the same numeric identity for either supported ID encoding.
        // Validate retained children again: old receipts or projected pages
        // must not introduce duplicate jobs or override their scoped identity.
        fun JsonObject.id(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
        fun JsonObject.head() = (get("head_sha") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val ids = hashSetOf<Long>()
        val jobs = mutableListOf<JsonObject>()
        for (index in 1..end) {
            val page = byPage.getValue(index)
            if (page["observationTruncated"] == JsonPrimitive(true) || page["truncated"] == JsonPrimitive(true)) return null
            val rows = page["jobs"] as? JsonArray ?: return null
            if (rows.isEmpty() ||
                page.number("per_page")?.let { rows.size > it } == true ||
                "returned" in page &&
                page.number("returned") != rows.size
            ) {
                return null
            }
            for (row in rows) {
                val job = row as? JsonObject ?: return null
                val id = job.id("id") ?: return null
                if (!ids.add(id)) return null
                for (field in listOf("run_id", "run_attempt")) {
                    if (field in job && (job.id(field) == null || job.id(field) != page.id(field))) return null
                }
                if ("head_sha" in job && (job.head() == null || !job.head().equals(page.head(), ignoreCase = true))) return null
                jobs += job
                if (totals.singleOrNull()?.let { jobs.size > it } == true) return null
            }
        }
        if (totals.singleOrNull()?.let { it != jobs.size } == true) return null
        return jobs.takeIf { it.isNotEmpty() }
    }
}
