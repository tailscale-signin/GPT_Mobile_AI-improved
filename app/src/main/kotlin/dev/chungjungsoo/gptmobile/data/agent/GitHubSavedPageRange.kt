package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Native range coordinates, independent of a page's presentation size or tool-call identity. */
internal data class GitHubSavedPageRange(val start: Int, val end: Int, val total: Int, val unit: String) {
    fun receipt(): JsonObject = buildJsonObject {
        put("start", start)
        put("end", end)
        put("total", total)
        put("unit", unit)
    }

    /** Overlapping witnesses may join, but an unread gap never counts as delivery. */
    fun coveredBy(ranges: Collection<GitHubSavedPageRange>): Boolean = firstUnread(ranges) == null

    fun firstUnread(ranges: Collection<GitHubSavedPageRange>): Int? {
        var next = start
        for (range in ranges.filter { it.unit == unit && it.total == total }.sortedBy { it.start }) {
            if (range.end <= next) continue
            if (range.start > next) return next
            next = range.end
            if (next >= end) return null
        }
        return next
    }

    companion object {
        private const val FRAGMENTS = "JSON_FRAGMENTS"
        private const val SOURCE = "UTF16_WITH_RANGE_SEPARATORS"

        fun fromReceipt(receipt: JsonObject?): GitHubSavedPageRange? {
            val range = receipt?.get("saved_view_page_range") as? JsonObject ?: return null
            fun number(key: String) = (range[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            return checked(number("start"), number("end"), number("total"), (range["unit"] as? JsonPrimitive)?.content)
        }

        fun fromPage(page: JsonObject): GitHubSavedPageRange? {
            if (page["schema"] != JsonPrimitive("github.operation.v1") ||
                page["page_capacity_exceeded"] == JsonPrimitive(true) ||
                page["replay_compacted"] == JsonPrimitive(true) ||
                page["observationTruncated"] == JsonPrimitive(true)
            ) {
                return null
            }
            fun number(key: String) = (page[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val range = if (page["source_page"] == JsonPrimitive(true)) {
                if (page["operation"] != JsonPrimitive("github_read") || page["items"] !is JsonArray) return null
                checked(number("source_view_offset"), number("source_view_end"), number("source_view_total"), (page["source_view_unit"] as? JsonPrimitive)?.content)
            } else {
                if (page["fragments"] !is JsonArray) return null
                checked(number("fragment_offset"), number("fragment_end"), number("total_fragments"), FRAGMENTS)
            } ?: return null
            return range.takeIf { page["local_page_complete"] == JsonPrimitive(it.end == it.total) }
        }

        private fun checked(start: Int?, end: Int?, total: Int?, unit: String?): GitHubSavedPageRange? {
            if (start == null || end == null || total == null || start < 0 || end <= start || end > total || unit !in setOf(FRAGMENTS, SOURCE)) return null
            if (unit == SOURCE && start < dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSourcePages.FIRST) return null
            return GitHubSavedPageRange(start, end, total, requireNotNull(unit))
        }
    }
}
