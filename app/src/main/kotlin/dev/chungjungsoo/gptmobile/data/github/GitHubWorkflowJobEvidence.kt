package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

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
        val jobs = (1..end).flatMap { ((byPage[it]?.get("jobs") as? JsonArray) ?: return null).map { row -> row as? JsonObject ?: return null } }
        val ids = jobs.map { (it["id"] as? JsonPrimitive)?.contentOrNull ?: return null }
        if (ids.distinct().size != ids.size || totals.singleOrNull()?.let { it != jobs.size } == true) return null
        return jobs.takeIf { it.isNotEmpty() }
    }
}
