package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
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
        val body = issue.text("body").orEmpty()
        put("body_truncated", body.length > 32_768)
        val reported = sections(body.take(32_768))
        put("reported_sections", reported)
        put("reported_contract", contract(issue, body.take(32_768), reported, body.length > 32_768))
    }

    private fun contract(issue: JsonObject, body: String, sections: JsonObject, truncated: Boolean): JsonObject {
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val explicit = (sections["acceptance_criteria"] as? JsonArray).orEmpty()
        val origin = if (explicit.isNotEmpty()) "acceptance_criteria" else "expected_behavior"
        val lines = if (explicit.isNotEmpty()) explicit else (sections["expected_behavior"] as? JsonArray).orEmpty()
        val criteria = mutableListOf<String>()
        val listStart = Regex("""^\s*(?:[-*+]\s+(?:\[[ xX]]\s+)?|[0-9]+[.)]\s+)""")
        var delimiter = ""
        for (value in lines) {
            val line = (value as? JsonPrimitive)?.contentOrNull ?: continue
            val mark = fence.matchEntire(line)
            if (mark != null) {
                if (delimiter.isEmpty()) {
                    delimiter = mark.groupValues[1]
                } else if (mark.groupValues[1].startsWith(delimiter) && mark.groupValues[2].isBlank()) {
                    delimiter = ""
                }
                continue
            }
            if (delimiter.isNotEmpty() || line.trimStart().startsWith(">") || heading.matches(line)) continue
            val prefix = listStart.find(line)
            val text = line.removeRange(prefix?.range ?: IntRange.EMPTY).trim()
            if (text.isBlank() || text.lowercase(Locale.ROOT) in setOf("_no response_", "no response", "n/a", "none")) continue
            if (prefix != null || criteria.isEmpty()) criteria += text else criteria[criteria.lastIndex] += "\n$text"
        }
        return buildJsonObject {
            put("schema", "github.reported-issue-contract.v1")
            put("source_body_prefix_sha256", digest)
            put("source_section", origin)
            issue["number"]?.let { put("issue_number", it) }
            issue["updated_at"]?.let { put("issue_updated_at", it) }
            put("authority", "UNACCEPTED_ISSUE_REPORT")
            put("reported_reproduction_steps", sections["reproduction_steps"] ?: JsonArray(emptyList()))
            put("projection_complete", !truncated && (sections["truncated_sections"] as? JsonArray).orEmpty().isEmpty())
            put("verification_definition_required", criteria.isEmpty())
            put(
                "criteria",
                JsonArray(
                    criteria.mapIndexed { index, text ->
                        buildJsonObject {
                            put("id", "$digest:$origin:${index + 1}")
                            put("reported_text", text)
                            put("verification_state", "NOT_TESTED")
                            put("authority", "EXISTING_ACCEPTED_TASK_ONLY")
                        }
                    }
                )
            )
        }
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
