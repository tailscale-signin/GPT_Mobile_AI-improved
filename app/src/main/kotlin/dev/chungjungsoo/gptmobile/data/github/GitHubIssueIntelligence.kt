package dev.chungjungsoo.gptmobile.data.github

import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Report-derived triage hints. They neither prove a root cause nor authorize issue mutations. */
internal object GitHubIssueIntelligence {
    private const val MAX_ISSUES = 100
    private const val MAX_BODY = 32_768
    private const val MAX_SIGNALS = 12
    private val priorities = mapOf(
        "p0" to 0, "priority: critical" to 0, "severity: critical" to 0,
        "p1" to 1, "priority: high" to 1, "severity: high" to 1,
        "p2" to 2, "priority: medium" to 2, "severity: medium" to 2,
        "p3" to 3, "priority: low" to 3, "severity: low" to 3
    )
    private val dependency = Regex("""(?im)^\s*(?:[-*]\s+)?(?:blocked by|depends on|requires issue)\s*:?\s*((?:[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)?#[1-9][0-9]{0,8}(?:\s*(?:,|and)\s*(?:[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)?#[1-9][0-9]{0,8})*)\s*[.]?\s*$""")
    private val issueRef = Regex("""(?:([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+))?#([1-9][0-9]{0,8})""")
    private val failure = Regex("""(?m)^\s*(?:[-*]\s+)?(?:Error code|Failure code|Exception)\s*:\s*`?([A-Z][A-Z0-9_]{3,95}|(?:[A-Za-z_$][A-Za-z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:Exception|Error))`?\s*$""")
    private val source = Regex("""https://[^\s<>\[\]()]+/blob/[a-fA-F0-9]{40}/[^\s<>\[\]()]+#L[1-9][0-9]{0,7}(?:-L[1-9][0-9]{0,7})?""")
    private val sourcePath = Regex("""^/([^/]+/[^/]+)/blob/([a-fA-F0-9]{40})/(.+)$""")
    private val sourceLines = Regex("""^L([1-9][0-9]{0,7})(?:-L([1-9][0-9]{0,7}))?$""")
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun number(issue: JsonObject) = (issue["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
    private fun isIssue(issue: JsonObject) = "pull_request" !in issue && issue.text("resource_type") != "pull_request"
    private fun body(issue: JsonObject) = issue.text("body").orEmpty().take(MAX_BODY)
    private fun rank(issue: JsonObject): Int? = labels(issue).mapNotNull { priorities[it.lowercase(Locale.ROOT)] }.minOrNull()
    private fun labels(issue: JsonObject): List<String> = (issue["labels"] as? JsonArray).orEmpty().take(100).mapNotNull {
        when (it) {
            is JsonObject -> it.text("name")
            is JsonPrimitive -> it.takeIf(JsonPrimitive::isString)?.contentOrNull
            else -> null
        }?.trim()?.takeIf { value -> value.length <= 100 }
    }.distinct()

    private fun dependencyProse(issue: JsonObject): String {
        var delimiter = ""
        return body(issue).lineSequence().joinToString("\n") { line ->
            val mark = fence.matchEntire(line)
            val inside = delimiter.isNotEmpty()
            if (mark != null) {
                val current = mark.groupValues[1]
                if (!inside) {
                    delimiter = current
                } else if (current.startsWith(delimiter) && mark.groupValues[2].isBlank()) {
                    delimiter = ""
                }
            }
            if (inside || mark != null || line.trimStart().startsWith(">")) "" else line
        }
    }

    private fun dependencies(issue: JsonObject, repository: String): List<Pair<String, Int>> = dependency.findAll(dependencyProse(issue)).flatMap { line ->
        issueRef.findAll(line.groupValues[1]).mapNotNull { ref ->
            val target = ref.groupValues[1].ifBlank { repository }
            val id = ref.groupValues[2].toIntOrNull()
            if (target.isBlank() || id == null) null else target to id
        }
    }.distinct().take(MAX_SIGNALS + 1).toList()

    private fun signatures(issue: JsonObject): List<String> = failure.findAll(body(issue)).map { it.groupValues[1] }.distinct().take(MAX_SIGNALS + 1).toList()

    fun detail(issue: JsonObject, repository: String): JsonObject = buildJsonObject {
        val observedDependencies = dependencies(issue, repository)
        val observedSignatures = signatures(issue)
        put("basis", "REPORTED_ISSUE_CONTENT")
        put("verified_root_cause", false)
        put("execution_authority", false)
        put("body_observed", issue.text("body") != null)
        put("body_truncated", issue.text("body")?.length?.let { it > MAX_BODY } == true)
        put("labels_observed", issue["labels"] is JsonArray)
        put("reported_dependencies_truncated", observedDependencies.size > MAX_SIGNALS)
        put(
            "reported_priority",
            buildJsonObject {
                rank(issue)?.let { put("rank", it) }
                put("basis", "EXPLICIT_LABELS")
                put("labels", JsonArray(labels(issue).filter { it.lowercase(Locale.ROOT) in priorities }.map(::JsonPrimitive)))
            }
        )
        put(
            "reported_dependencies",
            JsonArray(
                observedDependencies.take(MAX_SIGNALS).map { (target, id) ->
                    buildJsonObject {
                        put("repository", target)
                        put("issue_number", id)
                        put("same_repository", target.equals(repository, true))
                        put("state_verified", false)
                    }
                }
            )
        )
        put("reported_failure_signatures", JsonArray(observedSignatures.take(MAX_SIGNALS).map(::JsonPrimitive)))
        put("reported_failure_signatures_truncated", observedSignatures.size > MAX_SIGNALS)
        val hints = source.findAll(body(issue)).mapNotNull { match ->
            val uri = runCatching { URI(match.value) }.getOrNull() ?: return@mapNotNull null
            val path = sourcePath.matchEntire(uri.rawPath.orEmpty()) ?: return@mapNotNull null
            val lines = sourceLines.matchEntire(uri.rawFragment.orEmpty()) ?: return@mapNotNull null
            val first = lines.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val last = lines.groupValues[2].ifBlank { lines.groupValues[1] }.toIntOrNull() ?: return@mapNotNull null
            if (uri.userInfo != null || uri.port != -1 || uri.query != null || first > last) return@mapNotNull null
            buildJsonObject {
                put("url", match.value)
                put("repository", path.groupValues[1])
                put("commit_sha", path.groupValues[2].lowercase(Locale.ROOT))
                put("path", path.groupValues[3])
                put("first_line", first)
                put("last_line", last)
                put("same_repository_slug", path.groupValues[1].equals(repository, true))
                put("origin_verified", false)
                put("source_read_verified", false)
            }
        }.distinct().take(MAX_SIGNALS + 1).toList()
        put("reported_source_locations", JsonArray(hints.take(MAX_SIGNALS)))
        put("reported_source_locations_truncated", hints.size > MAX_SIGNALS)
    }

    /** Keep a bounded page advisory; missing pages and unknown dependencies never count as satisfied. */
    fun inventory(items: List<JsonElement>, repository: String): JsonObject {
        val valid = items.filterIsInstance<JsonObject>().filter { isIssue(it) && number(it) != null }
        val duplicateIds = valid.groupingBy { number(it) }.eachCount().filterValues { it > 1 }.keys
        val rows = valid.take(MAX_ISSUES).filter { number(it) !in duplicateIds }.associateBy { requireNotNull(number(it)) }
        val reportedDependencies = rows.mapValues { (_, issue) -> dependencies(issue, repository) }
        val reportedPriorities = rows.mapValues { (_, issue) -> rank(issue) }
        val unresolved = reportedDependencies.mapValues { (_, references) ->
            references.filter { (target, id) ->
                !target.equals(repository, true) || rows[id]?.text("state")?.equals("closed", true) != true
            }
        }
        fun dependencyReview(id: Int): Boolean = unresolved.getValue(id).isNotEmpty() ||
            reportedDependencies.getValue(id).size > MAX_SIGNALS ||
            rows.getValue(id).text("body")?.length?.let { it > MAX_BODY } == true
        val ordered = rows.keys.sortedWith(compareBy<Int>({ dependencyReview(it) }, { reportedPriorities[it] ?: Int.MAX_VALUE }, { it }))
        val grouped = linkedMapOf<String, MutableList<Int>>()
        for ((id, issue) in rows) signatures(issue).take(MAX_SIGNALS).forEach { grouped.getOrPut(it) { mutableListOf() } += id }
        val candidates = grouped.filterValues { it.size > 1 }
        return buildJsonObject {
            put("scope", "OBSERVED_PAGE_ONLY")
            put("basis", "REPORTED_LABELS_DEPENDENCIES_AND_EXACT_FAILURE_SIGNATURES")
            put("execution_authority", false)
            put("all_issues_triaged", false)
            put("input_truncated", valid.size > MAX_ISSUES)
            put("ambiguous_issue_numbers", JsonArray(duplicateIds.filterNotNull().sorted().take(MAX_ISSUES).map(::JsonPrimitive)))
            put(
                "reported_priority_order",
                JsonArray(
                    ordered.map { id ->
                        val issue = rows.getValue(id)
                        buildJsonObject {
                            put("issue_number", id)
                            reportedPriorities[id]?.let { put("reported_priority_rank", it) }
                            put("reported_dependency_count", minOf(MAX_SIGNALS, reportedDependencies.getValue(id).size))
                            put("reported_dependencies_truncated", reportedDependencies.getValue(id).size > MAX_SIGNALS)
                            put("unresolved_reported_dependencies", minOf(MAX_SIGNALS, unresolved.getValue(id).size))
                            put("readiness", if (dependencyReview(id)) "DEPENDENCY_REVIEW_REQUIRED" else "NO_REPORTED_OPEN_DEPENDENCY_ON_THIS_PAGE")
                            put("body_observed", issue.text("body") != null)
                            put("labels_observed", issue["labels"] is JsonArray)
                        }
                    }
                )
            )
            put(
                "shared_failure_candidates",
                JsonArray(
                    candidates.entries.take(MAX_SIGNALS).map { (signature, ids) ->
                        buildJsonObject {
                            put("reported_signature", signature)
                            put("issue_numbers", JsonArray(ids.sorted().map(::JsonPrimitive)))
                            put("same_root_cause_verified", false)
                        }
                    }
                )
            )
            put("shared_failure_group_count", candidates.size)
            put("shared_failure_groups_truncated", candidates.size > MAX_SIGNALS)
        }
    }
}
