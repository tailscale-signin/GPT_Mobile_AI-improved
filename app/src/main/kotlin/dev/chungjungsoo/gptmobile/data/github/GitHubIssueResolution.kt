package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Deterministic resolution prose from the revalidated issue assessment, never from a model claim. */
internal object GitHubIssueResolution {
    private val sha = Regex("[a-fA-F0-9]{40}")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
    private fun root(receipt: JsonObject) = (receipt["result"] as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it }

    fun snapshot(
        issue: Int,
        repository: String,
        phases: Map<String, String>,
        diagnosis: Map<String, JsonObject>,
        implementation: Map<String, JsonObject>,
        tests: Map<String, JsonObject>,
        linked: Map<String, JsonObject>,
        repair: JsonObject
    ): JsonObject {
        val sourceLocations = if (phases["DIAGNOSIS"] == "PASS") sourceLocations(diagnosis) else emptyList()
        val commits = if (phases["CHANGE"] == "PASS") {
            implementation.mapNotNull { (id, receipt) ->
                val revision = GitHubIssueRemediation.publishedRevision(receipt) ?: return@mapNotNull null
                buildJsonObject {
                    put("receipt_id", id)
                    put("commit_sha", revision)
                    GitHubEvidenceLink.recordedRepositoryUrl(receipt)?.let { put("url", "$it/commit/$revision") }
                }
            }
        } else {
            emptyList()
        }
        val revisions = commits.map { it.text("commit_sha") }.toSet()
        val pulls = linked.mapNotNull { (id, receipt) ->
            if (receipt.text("tool").githubOperationFamily() != "github_pr") return@mapNotNull null
            val data = root(receipt) ?: return@mapNotNull null
            val pull = (data["pull_request"] as? JsonObject) ?: data
            val number = pull.number("number")?.takeIf { it > 0 } ?: return@mapNotNull null
            val head = (pull["head"] as? JsonObject)?.text("sha") ?: return@mapNotNull null
            if (head !in revisions) return@mapNotNull null
            buildJsonObject {
                put("receipt_id", id)
                put("pull_number", number)
                put("head_sha", head)
                GitHubEvidenceLink.recordedRepositoryUrl(receipt)?.let { put("url", "$it/pull/$number") }
            }
        }.distinct().take(8)
        val outstanding = phases.filterValues { it != "PASS" }.keys.toList()
        val comment = buildString {
            append("## Issue #").append(issue).append(" work record\n\n")
            if ("CHANGE" in phases) {
                append("Source change: ").append(phases.getValue("CHANGE")).append(". Exact-revision tests: ").append(phases.getValue("TEST")).append(".\n\n")
            }
            if (commits.isNotEmpty()) {
                append("Published revisions:\n\n")
                commits.forEach { commit -> append("- ").append(reference(commit.text("commit_sha"), commit.text("url"))).append(" (receipt `").append(safeId(commit.text("receipt_id"))).append("`).\n") }
                append('\n')
            }
            if (phases["TEST"] == "PASS") {
                append("Verified test receipts: ").append(tests.keys.sorted().joinToString(", ") { "`${safeId(it)}`" }).append(".\n\n")
            }
            if (sourceLocations.isNotEmpty()) {
                append("Linked diagnosis source observations:\n\n")
                sourceLocations.forEach { source ->
                    val label = "${source.text("path")}:${source.number("start_line")}-${source.number("end_line")} at ${source.text("commit_sha")}"
                    append("- ").append(reference(label, source.text("url"))).append(".\n")
                }
                append('\n')
            }
            if ("CLOSURE_EXCLUSION" in phases) {
                append("The accepted request keeps this issue open. Closure constraint: ").append(phases.getValue("CLOSURE_EXCLUSION")).append(".\n\n")
            } else {
                append("Issue closure: ").append(phases["CLOSURE"] ?: "NOT_TESTED").append(".\n\n")
            }
            if (outstanding.isNotEmpty()) append("Outstanding required work: ").append(outstanding.joinToString(", ")).append(".\n\n")
            append("Release publication: ").append(repair.text("release_publication").ifBlank { "NOT_VERIFIED" }).append(". Installed runtime: ")
                .append(repair.text("installed_runtime").ifBlank { "UNOBSERVED" }).append(".\n\n")
            append("The affected device or Gateway scenario still needs an execution receipt. A source change, test result or issue closure does not establish runtime resolution.")
        }
        return buildJsonObject {
            put("schema", "github.issue-resolution.v1")
            put("issue_number", issue)
            put("repository", repository)
            put("basis", "REVALIDATED_ISSUE_PHASES_AND_LINKED_RECEIPTS")
            put("source_locations", JsonArray(sourceLocations))
            put("published_commits", JsonArray(commits))
            put("matching_pull_requests", JsonArray(pulls))
            put("verified_test_receipts", JsonArray(if (phases["TEST"] == "PASS") tests.keys.sorted().map(::JsonPrimitive) else emptyList()))
            put("outstanding_required_phases", JsonArray(outstanding.map(::JsonPrimitive)))
            put("runtime_resolution_verified", false)
            put("comment_draft", comment)
            put("comment_posted", false)
            put("mutation_authorized", false)
        }
    }

    private fun sourceLocations(receipts: Map<String, JsonObject>): List<JsonObject> = receipts.entries.flatMap { (id, receipt) ->
        val data = root(receipt) ?: return@flatMap emptyList()
        if (receipt.text("tool").githubOperationFamily() != "github_read") return@flatMap emptyList()
        val revision = receipt.text("source_head_sha").takeIf(sha::matches) ?: return@flatMap emptyList()
        if (data.text("commit_sha").let { it.isNotBlank() && it != revision }) return@flatMap emptyList()
        val rows = listOf(data) + listOf("items", "files", "ranges").flatMap { (data[it] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        rows.mapNotNull { row ->
            if (row.text("commit_sha").let { it.isNotBlank() && it != revision }) return@mapNotNull null
            val path = row.text("path")
            if (path.isBlank() || path.length > 512 || path.any { it.isISOControl() || it == '\\' || it == '`' } || path.split('/').any { it in setOf("", ".", "..") }) return@mapNotNull null
            if (row.text("content").isBlank()) return@mapNotNull null
            val captured = "captured_start_line" in row || "captured_end_line" in row
            if (!captured && row["truncated"] == JsonPrimitive(true) && row["range_complete"] != JsonPrimitive(true)) return@mapNotNull null
            val first = row.number(if (captured) "captured_start_line" else "start_line") ?: return@mapNotNull null
            val last = row.number(if (captured) "captured_end_line" else "end_line") ?: return@mapNotNull null
            if (first < 1 || last < first || last - first >= 2000) return@mapNotNull null
            val requestedFirst = row.number("start_line") ?: return@mapNotNull null
            val requestedLast = row.number("end_line") ?: return@mapNotNull null
            if (first < requestedFirst || last > requestedLast || row.text("content").count { it == '\n' } + 1 < last - first + 1) return@mapNotNull null
            val blob = row.text("sha").takeIf(sha::matches) ?: return@mapNotNull null
            buildJsonObject {
                put("receipt_id", id)
                put("path", path)
                put("commit_sha", revision)
                put("blob_sha", blob)
                put("start_line", first)
                put("end_line", last)
                put("relation", "LINKED_DIAGNOSIS_OBSERVATION")
                put("root_cause_verified", false)
                GitHubEvidenceLink.recordedRepositoryUrl(receipt)?.let { origin ->
                    GitHubEvidenceLink.sourceUrl(origin, path, revision, first, last)?.let { put("url", it) }
                }
            }
        }
    }.distinct().take(12)

    private fun safeId(value: String) = value.filter { it.isLetterOrDigit() || it in "_-.:" }.take(160)
    private fun reference(label: String, url: String): String =
        if (url.isBlank()) "`${label.replace("`", "")}`" else "[${label.replace("[", "\\[").replace("]", "\\]")}]($url)"
}
