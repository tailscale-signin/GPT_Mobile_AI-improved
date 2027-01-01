package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticJsonShapeFailure
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.Json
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
    private const val MAX_REPORT_INCIDENTS = 32
    private val priorities = mapOf(
        "p0" to 0, "priority: critical" to 0, "severity: critical" to 0,
        "p1" to 1, "priority: high" to 1, "severity: high" to 1,
        "p2" to 2, "priority: medium" to 2, "severity: medium" to 2,
        "p3" to 3, "priority: low" to 3, "severity: low" to 3
    )
    private val impacts = mapOf(
        "security" to "SECURITY",
        "security vulnerability" to "SECURITY",
        "data loss" to "DATA_LOSS",
        "data-loss" to "DATA_LOSS",
        "outage" to "AVAILABILITY",
        "crash" to "AVAILABILITY",
        "accessibility" to "ACCESSIBILITY",
        "performance" to "PERFORMANCE"
    )
    private val riskLabels = mapOf(
        "security" to 0,
        "security vulnerability" to 0,
        "data loss" to 0,
        "data-loss" to 0,
        "breaking change" to 1,
        "breaking-change" to 1,
        "regression" to 1
    )
    private val dependency = Regex("""(?im)^\s*(?:[-*]\s+)?(?:blocked by|depends on|requires issue)\s*:?\s*((?:[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)?#[1-9][0-9]{0,8}(?:\s*(?:,|and)\s*(?:[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)?#[1-9][0-9]{0,8})*)\s*[.]?\s*$""")
    private val issueRef = Regex("""(?:([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+))?#([1-9][0-9]{0,8})""")
    private val failure = Regex("""(?m)^\s*(?:[-*]\s+)?(?:Error code|Failure code|Exception)\s*:\s*`?([A-Z][A-Z0-9_]{3,95}|(?:[A-Za-z_$][A-Za-z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:Exception|Error))`?\s*$""")
    private val failureCode = Regex("[A-Z][A-Z0-9_]{3,95}")
    private val debugTitle = Regex("""^\[Debug] [a-z][a-z0-9_-]{0,31} · ([A-Z][A-Z0-9_]{3,95})(?: · [A-Za-z0-9_ -]{1,96})?$""")
    private val reportMarker = Regex("""^<!-- gpt-mobile-report:([a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}) -->$""")
    private val source = Regex("""https://[^\s<>\[\]()]+/blob/[a-fA-F0-9]{40}/[^\s<>\[\]()]+#L[1-9][0-9]{0,7}(?:-L[1-9][0-9]{0,7})?""")
    private val sourcePath = Regex("""^/([^/]+/[^/]+)/blob/([a-fA-F0-9]{40})/(.+)$""")
    private val sourceLines = Regex("""^L([1-9][0-9]{0,7})(?:-L([1-9][0-9]{0,7}))?$""")
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun number(issue: JsonObject) = (issue["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
    private fun isIssue(issue: JsonObject) = "pull_request" !in issue && issue.text("resource_type") != "pull_request"
    private fun body(issue: JsonObject) = issue.text("body").orEmpty().take(MAX_BODY)
    fun rank(issue: JsonObject): Int? = labels(issue).mapNotNull { priorities[it.lowercase(Locale.ROOT)] }.minOrNull()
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

    private data class FailureSignatures(val values: List<String> = emptyList(), val truncated: Boolean = false)

    private fun signatures(issue: JsonObject): FailureSignatures {
        val reported = reportSignatures(issue)
        val title = issue.text("title")?.takeIf { it.length <= 160 }?.let(debugTitle::matchEntire)?.groupValues?.get(1)
        // Free-form text must not crowd direct incident codes out of a bounded result.
        val values = (reported.values.asSequence() + sequenceOf(title).filterNotNull() + failure.findAll(body(issue)).map { it.groupValues[1] })
            .distinct().take(MAX_SIGNALS + 1).toList()
        return FailureSignatures(values.take(MAX_SIGNALS), reported.truncated || values.size > MAX_SIGNALS)
    }

    /** Read only the app report's declared codes, never arbitrary nested claims or instructions. */
    /** Only codes in the structured report may supply additional literal search hints. */
    fun investigationCodes(issue: JsonObject): List<String> = reportSignatures(issue).values.take(MAX_SIGNALS)

    private fun reportSignatures(issue: JsonObject): FailureSignatures {
        val text = issue.text("body")?.takeIf { it.length <= MAX_BODY } ?: return FailureSignatures()
        val lines = text.lines()
        val header = lines.indices.filter { lines[it] == "### Approved app report" }.singleOrNull() ?: return FailureSignatures()
        val section = lines.drop(header + 1).dropWhile(String::isBlank)
        val encoded = section.takeWhile { it.startsWith("    ") }
        if (encoded.isEmpty()) return FailureSignatures()
        val marker = section.drop(encoded.size).dropWhile(String::isBlank).firstOrNull()?.let(reportMarker::matchEntire)
            ?: return FailureSignatures()
        val payload = encoded.joinToString("\n") { it.removePrefix("    ") }
        if (diagnosticJsonShapeFailure(payload, maximumNodes = 4096, maximumDepth = 16) != null) return FailureSignatures()
        val report = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return FailureSignatures()
        // Matching markers identify a report-shaped block, not its authenticity or authority.
        if (report.text("reportId") != marker.groupValues[1]) return FailureSignatures()
        fun code(row: JsonObject) = row.text("errorCode")?.takeIf(failureCode::matches)
        return when (report.text("source")) {
            "debug" -> FailureSignatures(listOfNotNull(code(report)))
            "batch" -> {
                val incidents = (report["batch"] as? JsonObject)?.get("incidents") as? JsonArray ?: return FailureSignatures()
                FailureSignatures(incidents.take(MAX_REPORT_INCIDENTS).filterIsInstance<JsonObject>().mapNotNull(::code).distinct(), incidents.size > MAX_REPORT_INCIDENTS)
            }
            else -> FailureSignatures()
        }
    }

    // Only an explicit repository label can assign an issue to a cause group.
    // Titles, prose and crash signatures remain separate investigation candidates.
    private val causeLabel = Regex("root[-_ ]cause[:/] *([a-z0-9][a-z0-9._-]{0,63})")

    private fun assignedCause(issue: JsonObject): String? {
        val values = issue["labels"] as? JsonArray ?: return null
        if (values.size > 100 || issue["labels_truncated"] == JsonPrimitive(true)) return null
        return labels(issue).mapNotNull { causeLabel.matchEntire(it.lowercase(Locale.ROOT))?.groupValues?.get(1) }.distinct().singleOrNull()
    }

    fun detail(issue: JsonObject, repository: String): JsonObject = buildJsonObject {
        val observedDependencies = dependencies(issue, repository)
        val observedSignatures = signatures(issue)
        put("basis", "REPORTED_ISSUE_CONTENT")
        put("verified_root_cause", false)
        assignedCause(issue)?.let { put("assigned_root_cause", it) }
        put("execution_authority", false)
        put("body_observed", issue.text("body") != null)
        put("body_truncated", issue.text("body")?.length?.let { it > MAX_BODY } == true)
        put("labels_observed", issue["labels"] is JsonArray)
        put("labels_truncated", issue["labels_truncated"] == JsonPrimitive(true) || (issue["labels"] as? JsonArray)?.size?.let { it > 100 } == true)
        put("reported_dependencies_truncated", observedDependencies.size > MAX_SIGNALS)
        val normalizedLabels = labels(issue).map { it.lowercase(Locale.ROOT) }
        put("reported_impacts", JsonArray(normalizedLabels.mapNotNull(impacts::get).distinct().sorted().map(::JsonPrimitive)))
        put(
            "reported_risk",
            buildJsonObject {
                put("basis", "EXPLICIT_LABELS")
                normalizedLabels.mapNotNull(riskLabels::get).minOrNull()?.let { put("rank", it) }
                put("labels", JsonArray(normalizedLabels.filter { it in riskLabels }.map(::JsonPrimitive)))
                put("impact_or_exploit_verified", false)
            }
        )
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
        put("reported_failure_signatures", JsonArray(observedSignatures.values.map(::JsonPrimitive)))
        put("reported_failure_signatures_truncated", observedSignatures.truncated)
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
    fun inventory(items: List<JsonElement>, repository: String): JsonObject = inventory(items, repository, false)

    /** Inputs are the internally projected records of a complete, scoped inventory scan. */
    fun retainedInventory(items: List<JsonObject>, repository: String): JsonObject = inventory(items, repository, true)

    private fun inventory(items: List<JsonElement>, repository: String, retained: Boolean): JsonObject {
        val limit = if (retained) 512 else MAX_ISSUES
        val valid = items.filterIsInstance<JsonObject>().filter { isIssue(it) && number(it) != null }
        val duplicateIds = valid.groupingBy { number(it) }.eachCount().filterValues { it > 1 }.keys
        val rows = valid.take(limit).filter { number(it) !in duplicateIds }.associateBy { requireNotNull(number(it)) }
        val details = rows.mapValues { (_, issue) ->
            if (retained) (issue["issue_intelligence"] as? JsonObject) ?: detail(issue, repository) else detail(issue, repository)
        }
        val reportedDependencies = details.mapValues { (_, signal) ->
            (signal["reported_dependencies"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { dependency ->
                val target = dependency.text("repository") ?: return@mapNotNull null
                val id = (dependency["issue_number"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                target to id
            }
        }
        val reportedPriorities = details.mapValues { (_, signal) -> ((signal["reported_priority"] as? JsonObject)?.get("rank") as? JsonPrimitive)?.intOrNull }
        val reportedRisks = details.mapValues { (_, signal) -> ((signal["reported_risk"] as? JsonObject)?.get("rank") as? JsonPrimitive)?.intOrNull }
        val unresolved = reportedDependencies.mapValues { (_, references) ->
            references.filter { (target, id) ->
                !target.equals(repository, true) || rows[id]?.text("state")?.equals("closed", true) != true
            }
        }
        fun dependencyReview(id: Int): Boolean = unresolved.getValue(id).isNotEmpty() ||
            details.getValue(id)["reported_dependencies_truncated"] == JsonPrimitive(true) ||
            details.getValue(id)["body_truncated"] == JsonPrimitive(true)
        val ordered = rows.keys.sortedWith(compareBy<Int>({ dependencyReview(it) }, { reportedPriorities[it] ?: Int.MAX_VALUE }, { reportedRisks[it] ?: Int.MAX_VALUE }, { it }))
        val grouped = linkedMapOf<String, MutableList<Int>>()
        for ((id, signal) in details) {
            (signal["reported_failure_signatures"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.take(MAX_SIGNALS)
                .forEach { grouped.getOrPut(it) { mutableListOf() } += id }
        }
        val assigned = details.entries.mapNotNull { (id, signal) ->
            val cause = signal.text("assigned_root_cause") ?: return@mapNotNull null
            if (!causeLabel.matches("root-cause:$cause") || signal["labels_truncated"] != JsonPrimitive(false)) return@mapNotNull null
            cause to id
        }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.toSortedMap()
        val candidates = grouped.filterValues { it.size > 1 }
        return buildJsonObject {
            put("scope", if (retained) "COMPLETE_RETAINED_SCAN" else "OBSERVED_PAGE_ONLY")
            put("basis", "REPORTED_LABELS_DEPENDENCIES_AND_EXACT_FAILURE_SIGNATURES")
            put("execution_authority", false)
            put("priority_order_basis", "DEPENDENCY_REVIEW_THEN_EXPLICIT_PRIORITY_THEN_EXPLICIT_RISK_THEN_ISSUE_NUMBER")
            put("all_issues_triaged", false)
            put("input_truncated", valid.size > limit)
            put("ambiguous_issue_numbers", JsonArray(duplicateIds.filterNotNull().sorted().take(limit).map(::JsonPrimitive)))
            put(
                "reported_priority_order",
                JsonArray(
                    ordered.map { id ->
                        val signal = details.getValue(id)
                        buildJsonObject {
                            put("issue_number", id)
                            reportedPriorities[id]?.let { put("reported_priority_rank", it) }
                            reportedRisks[id]?.let { put("reported_risk_rank", it) }
                            put("reported_impacts", signal["reported_impacts"] ?: JsonArray(emptyList()))
                            put("reported_dependency_count", minOf(MAX_SIGNALS, reportedDependencies.getValue(id).size))
                            put("reported_dependencies_truncated", signal["reported_dependencies_truncated"] ?: JsonPrimitive(false))
                            put("unresolved_reported_dependencies", minOf(MAX_SIGNALS, unresolved.getValue(id).size))
                            put(
                                "readiness",
                                when {
                                    dependencyReview(id) -> "DEPENDENCY_REVIEW_REQUIRED"
                                    signal["body_observed"] != JsonPrimitive(true) -> "DETAIL_READ_REQUIRED"
                                    retained -> "NO_REPORTED_OPEN_DEPENDENCY_IN_RETAINED_SCAN"
                                    else -> "NO_REPORTED_OPEN_DEPENDENCY_ON_THIS_PAGE"
                                }
                            )
                            put("body_observed", signal["body_observed"] ?: JsonPrimitive(false))
                            put("labels_observed", signal["labels_observed"] ?: JsonPrimitive(false))
                            put("labels_truncated", signal["labels_truncated"] ?: JsonPrimitive(false))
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
            put(
                "assigned_root_cause_groups",
                JsonArray(
                    assigned.entries.take(MAX_SIGNALS).map { (cause, ids) ->
                        buildJsonObject {
                            put("cause", cause)
                            put("basis", "EXPLICIT_REPOSITORY_LABEL")
                            put("issue_numbers", JsonArray(ids.sorted().map(::JsonPrimitive)))
                            put("execution_authority", false)
                            put("independently_verified", false)
                        }
                    }
                )
            )
            put("assigned_root_cause_group_count", assigned.size)
            put("assigned_root_cause_groups_truncated", assigned.size > MAX_SIGNALS)
            put("shared_failure_group_count", candidates.size)
            put("shared_failure_groups_truncated", candidates.size > MAX_SIGNALS)
        }
    }
}
