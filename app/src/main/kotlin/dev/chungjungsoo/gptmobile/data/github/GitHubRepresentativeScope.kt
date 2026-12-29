package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A frozen, receipt-independent sample selected before the task is accepted. */
internal object GitHubRepresentativeScope {
    private const val PREFIX = "[github-integration-sample:v1 operations="
    private val selection = Regex("^\\[github-integration-sample:v1 operations=([a-z_:,]+)]$")
    fun metadataLine(line: String): Boolean = selection.matches(line.trim())

    private data class Group(val operations: List<String>, val calls: Int)

    // Costs include a cold action schema and a required advancing collection page.
    // Catalog/context preflight and report verification keep their own four calls.
    private val groups = listOf(
        Group(listOf("github_context:repository"), 2),
        Group(listOf("github_context:branches"), 4),
        Group(listOf("github_context:checks"), 4),
        Group(listOf("github_ci:workflows"), 4),
        Group(listOf("github_ci:runs"), 4),
        Group(listOf("repository_graph:status", "repository_graph:index", "repository_graph:architecture", "github_read:ranges"), 8)
    )
    private val known = groups.flatMap { it.operations }.toSet() + "github_context:status"

    fun marker(effectiveToolCalls: Int?): String {
        var remaining = ((effectiveToolCalls ?: 32) - 4).coerceAtLeast(0)
        val selected = mutableListOf("github_context:status")
        for (group in groups) {
            if (group.calls > remaining) continue
            selected += group.operations
            remaining -= group.calls
        }
        return "$PREFIX${selected.joinToString(",")}]"
    }

    /** Invalid or conflicting metadata fails closed to the existing complete contract. */
    fun operations(task: String): Set<String>? {
        if (!GitHubChecklistScope.readOnly(task) || GitHubChecklistScope.PRESET_SCOPE in GitHubRequestMaterial.prose(task) || GitHubChecklistScope.exhaustive(task)) return null
        val markers = GitHubRequestMaterial.prose(task).lineSequence().map(String::trim).filter { it.startsWith(PREFIX) }.toList()
        if (markers.size != 1) return null
        val values = selection.matchEntire(markers.single())?.groupValues?.get(1)?.split(',') ?: return null
        return values.toSet().takeIf { it.size == values.size && it.isNotEmpty() && it.all(known::contains) && "github_context:status" in it }
    }

    /** A PR receipt outside the accepted sample cannot silently redirect checks on the selected branch. */
    fun includesPull(task: String): Boolean {
        val operations = operations(task) ?: return true
        return GitHubInspectionPlan.includesPull(operations, GitHubReviewComparison.latestPullRequested(task))
    }

    /** A previous PR's successful read or next page does not answer this branch's sample. */
    class BranchSample(private val selected: GitHubSelfTestPrerequisites.Selected) {
        private val connection = (selected.source["tool"] as JsonPrimitive).content.substringAfter("__", "")

        fun acceptsConnection(tool: String): Boolean = tool.substringAfter("__", "") == connection

        fun accepts(tool: String, args: JsonObject, row: JsonObject? = null): Boolean {
            val family = tool.githubOperationFamily()
            val checks = family == "github_context" && args["action"] == JsonPrimitive("checks")
            val runs = family == "github_ci" && args["action"] == JsonPrimitive("runs")
            if (!checks && !runs) return true
            if (!acceptsConnection(tool)) return false
            if (row != null) {
                if (row["binding"] != null && row["binding"] != selected.source["binding"]) return false
                if (row["repository"] != null && row["repository"] != selected.source["repository"]) return false
                if (row["repository_role"] == JsonPrimitive("READ_SOURCE")) return false
            }
            val selector = args["commit_sha"] ?: if (runs) args["head_sha"] else args["ref"]
            return GitHubInventoryQuery.commitSha(selector) == GitHubInventoryQuery.commitSha(selected.head)
        }

        fun accepts(row: JsonObject): Boolean {
            val args = row["arguments"] as? JsonObject ?: return true
            val tool = (row["tool"] as? JsonPrimitive)?.content ?: return true
            return accepts(tool, args, row)
        }
    }

    fun branchSample(task: String, observations: List<JsonObject>): BranchSample? =
        if (includesPull(task)) null else GitHubSelfTestPrerequisites.selected(observations)?.let(::BranchSample)

    fun includes(task: String, family: String, action: String): Boolean = operations(task)?.contains("$family:$action") ?: true

    /** Continue uses the saved selection. An older accepted contract is never downgraded by a new marker. */
    fun effectiveTask(task: String, contract: JsonObject?): String {
        if (contract == null) return task
        val prose = GitHubRequestMaterial.prose(task).lines()
        val withoutMarkers = task.lines().filterIndexed { index, _ -> !prose.getOrElse(index) { "" }.trim().startsWith(PREFIX) }.joinToString("\n").trimEnd()
        val accepted = contract["integration_sample_scope"] as? JsonObject ?: return withoutMarkers
        if (accepted["schema"] != JsonPrimitive("github.representative-scope.v1") || accepted["mode"] != JsonPrimitive("REPRESENTATIVE_READ_ONLY")) return withoutMarkers
        val raw = accepted["selected_operations"] as? JsonArray ?: return withoutMarkers
        if (raw.any { it !is JsonPrimitive || !it.isString || it.content !in known }) return withoutMarkers
        val selected = raw.map { (it as JsonPrimitive).content }
        if ("github_context:status" !in selected || selected.distinct().size != selected.size) return withoutMarkers
        return "$withoutMarkers\n$PREFIX${selected.joinToString(",")}]"
    }

    fun accepted(task: String, effectiveToolCalls: Int): JsonObject? = operations(task)?.let { selected ->
        buildJsonObject {
            put("schema", "github.representative-scope.v1")
            put("mode", "REPRESENTATIVE_READ_ONLY")
            put("selected_operations", JsonArray(selected.map(::JsonPrimitive)))
            put("effective_tool_call_limit", effectiveToolCalls.coerceAtLeast(0))
            put("selection_source", "ACCEPTED_REQUEST_BEFORE_OBSERVATION")
            put("full_inventory_claim", false)
            put("missing_inputs", "BLOCKED_OR_NOT_TESTED_NEVER_INVENTED")
        }
    }
}
