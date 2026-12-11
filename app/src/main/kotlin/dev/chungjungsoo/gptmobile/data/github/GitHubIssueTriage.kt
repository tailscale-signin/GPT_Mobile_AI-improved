package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal object GitHubIssueTriage {
    private val categories = mapOf(
        "bug" to "bug", "defect" to "bug", "regression" to "bug",
        "feature" to "enhancement", "enhancement" to "enhancement", "feature request" to "enhancement",
        "maintenance" to "maintenance", "chore" to "maintenance", "dependencies" to "maintenance", "refactor" to "maintenance"
    )
    private val titlePrefix = Regex("""^\s*(?:\[([^]]{1,35})]|([\p{L} ]{1,35})(?:\([^)]{1,50}\))?:)""")
    private val heading = Regex("""^ {0,3}(#{1,6})\s+(.+?)\s*#*\s*$""")
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val generic = setOf("the", "a", "an", "is", "in", "to", "of", "for", "on", "with", "bug", "report", "issue", "feature", "request")

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun category(value: String?) = value?.trim()?.lowercase(Locale.ROOT)?.let(categories::get)

    fun detail(issue: JsonObject): JsonObject = buildJsonObject {
        val type = (issue["type"] as? JsonObject)?.text("name")
        val labels = (issue["labels"] as? JsonArray).orEmpty().mapNotNull {
            if (it is JsonObject) it.text("name") else (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull
        }
        val prefix = issue.text("title")?.let(titlePrefix::find)?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)
        val typed = category(type)
        val labelled = labels.mapNotNull(::category).distinct().sorted()
        val title = category(prefix)
        val source = when {
            typed != null -> "issue_type"
            labelled.isNotEmpty() -> "labels"
            title != null -> "title_prefix"
            else -> "unclassified"
        }
        put("classification_basis", source)
        put("categories", JsonArray((typed?.let(::listOf) ?: labelled.ifEmpty { listOfNotNull(title) }).map(::JsonPrimitive)))
        issue["updated_at"]?.let { put("issue_updated_at", it) }
        put("reported_sections", sections(issue.text("body").orEmpty()))
    }

    private fun sections(body: String): JsonObject {
        val rows = mutableMapOf<String, MutableList<JsonPrimitive>>()
        val omitted = mutableSetOf<String>()
        var section: String? = null
        var depth = 0
        var delimiter = ""
        for (line in body.lineSequence()) {
            val block = fence.matchEntire(line)
            val inside = delimiter.isNotEmpty()
            if (block != null) {
                val mark = block.groupValues[1]
                if (!inside) {
                    delimiter = mark
                } else if (mark.startsWith(delimiter) && block.groupValues[2].isBlank()) {
                    delimiter = ""
                }
            }
            val header = if (inside || block != null) null else heading.matchEntire(line)
            if (header != null) {
                val level = header.groupValues[1].length
                val key = when (header.groupValues[2].trim().lowercase(Locale.ROOT).removeSuffix(":")) {
                    "steps to reproduce", "reproduction", "reproduction steps", "how to reproduce" -> "reproduction_steps"
                    "acceptance criteria", "acceptance tests", "definition of done" -> "acceptance_criteria"
                    "expected behavior", "expected behaviour", "expected result" -> "expected_behavior"
                    else -> null
                }
                if (key != null || level <= depth) {
                    section = key
                    depth = level
                    continue
                }
            }
            val key = section ?: continue
            if (line.isBlank()) continue
            val result = rows.getOrPut(key) { mutableListOf() }
            if (result.size >= 12) {
                omitted += key
            } else {
                result += JsonPrimitive(line.take(240))
                if (line.length > 240) omitted += key
            }
        }
        return buildJsonObject {
            rows.forEach { (key, lines) -> put(key, JsonArray(lines)) }
            put("truncated_sections", JsonArray(omitted.sorted().map(::JsonPrimitive)))
        }
    }

    fun duplicateCandidates(items: List<JsonElement>): JsonObject {
        val grouped = linkedMapOf<List<String>, MutableSet<Int>>()
        for (item in items.filterIsInstance<JsonObject>()) {
            if ("pull_request" in item || item.text("resource_type") == "pull_request") continue
            val number = (item["number"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: continue
            val title = item.text("title")?.takeIf { it.length <= 512 } ?: continue
            val prefix = titlePrefix.find(title)
            val unprefixed = if (prefix != null && prefix.groupValues.drop(1).any { category(it) != null }) title.removeRange(prefix.range) else title
            val normalized = words.findAll(unprefixed.lowercase(Locale.ROOT)).map { it.value }.toList()
            if (normalized.filter { it !in generic }.distinct().size >= 3) grouped.getOrPut(normalized) { sortedSetOf() } += number
        }
        val groups = grouped.values.filter { it.size > 1 }
        return buildJsonObject {
            put("basis", "matching_normalized_titles_on_this_page")
            put("groups", JsonArray(groups.take(12).map { numbers -> JsonArray(numbers.map(::JsonPrimitive)) }))
            put("group_count", groups.size)
        }
    }
}
