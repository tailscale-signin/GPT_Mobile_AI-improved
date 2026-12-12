package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Last-page success is never proof that earlier pages were collected or passed. */
internal object GitHubWorkflowJobEvidence {
    fun completeJobs(pages: List<JsonObject>): List<JsonObject>? {
        fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val byPage = mutableMapOf<Int, JsonObject>()
        for (page in pages) {
            val index = if ("page" in page) page.number("page") ?: return null else 1
            if (index !in 1..1000) return null
            byPage[index] = page
        }
        val end = byPage.keys.maxOrNull() ?: return null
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
