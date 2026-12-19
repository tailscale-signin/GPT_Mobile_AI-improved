package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Provenance for the selectors already chosen by the dependency-aware read planner. */
internal object GitHubReadDependencyEvidence {
    private val selectors = setOf("owner", "repo", "commit_sha", "tree_sha", "branch", "ref", "expected_head_sha", "expected_base_sha", "expected_blob_sha", "pull_number", "issue_number", "workflow_id", "run_id", "job_id", "release_id", "tag", "tag_name", "path")

    fun resolve(recipe: JsonObject?, receipts: Map<String, JsonObject>): JsonObject {
        val args = recipe?.get("arguments") as? JsonObject ?: JsonObject(emptyMap())
        val family = recipe?.text("tool")?.githubOperationFamily().orEmpty()
        val selected = GitHubSelfTestPrerequisites.selected(receipts.values.toList())
        val observations = selected?.receipts.orEmpty().filter { it["success"] == JsonPrimitive(true) && it.text("receipt_id").isNotBlank() }
        val parameters = args.filterKeys { it in selectors }.toList() + (args["ranges"] as? JsonArray).orEmpty().take(20).flatMapIndexed { index, range ->
            (range as? JsonObject)?.filterKeys { it in setOf("path", "expected_blob_sha") }?.map { (field, value) -> "ranges[$index].$field" to value }.orEmpty()
        }
        val inputs = parameters.map { (parameter, value) ->
            val evidence = observations.asReversed().firstNotNullOfOrNull { receipt ->
                val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@firstNotNullOfOrNull null
                sourceField(parameter.substringAfterLast('.'), value, family, receipt, root)?.let { receipt to it }
            }
            buildJsonObject {
                put("parameter", parameter)
                put("value", value)
                put("state", if (evidence == null) "PROVENANCE_NOT_RETAINED" else "RESOLVED")
                evidence?.let { (receipt, field) ->
                    put("source_receipt_id", receipt.getValue("receipt_id"))
                    put("source_tool", receipt.getValue("tool"))
                    put("source_field", field)
                    receipt["repository"]?.let { put("repository", it) }
                    selected?.head?.let { put("selected_commit_sha", it) }
                }
            }
        }
        return buildJsonObject {
            put("schema", "github.read-dependency-inputs.v1")
            put("inputs", JsonArray(inputs))
            put("resolved_count", inputs.count { it["state"] == JsonPrimitive("RESOLVED") })
            put("unresolved_count", inputs.count { it["state"] != JsonPrimitive("RESOLVED") })
            put("fingerprint", GitHubEvidenceBook.digest(JsonArray(inputs).toString()))
            put("execution_verified", false)
        }
    }

    private fun sourceField(parameter: String, value: JsonElement, targetFamily: String, receipt: JsonObject, root: JsonObject): String? {
        val sourceFamily = receipt.text("tool").githubOperationFamily()
        val action = (receipt["arguments"] as? JsonObject)?.text("action")
        fun field(row: JsonObject, name: String, location: String): String? = if (row[name] == value) location else null
        fun records(vararg names: String, predicate: (JsonObject) -> String?): String? = names.firstNotNullOfOrNull { name ->
            (root[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstNotNullOfOrNull { row -> predicate(row)?.let { "$name.$it" } }
        }
        if (sourceFamily == "github_context" && action in setOf("status", "resolve")) {
            if (parameter in setOf("owner", "repo")) {
                val repository = receipt.text("repository").split('/')
                val index = if (parameter == "owner") 0 else 1
                if (repository.size == 2 && (value as? JsonPrimitive)?.content.equals(repository[index], true)) return "repository.$parameter"
            }
            if (parameter in setOf("commit_sha", "tree_sha", "branch", "ref")) {
                field(root, parameter, parameter)?.let { return it }
                if (parameter == "ref") field(root, "branch", "branch")?.let { return it }
            }
            if (parameter == "expected_head_sha" && targetFamily in setOf("github_ci", "github_watch_checks")) field(root, "commit_sha", "commit_sha")?.let { return it }
        }
        if (sourceFamily == "github_pr" && targetFamily == "github_pr") {
            fun pull(row: JsonObject): String? = when (parameter) {
                "pull_number" -> field(row, "number", "number")
                "expected_head_sha" -> (row["head"] as? JsonObject)?.let { field(it, "sha", "head.sha") } ?: field(row, "head_sha", "head_sha")
                "expected_base_sha" -> (row["base"] as? JsonObject)?.let { field(it, "sha", "base.sha") } ?: field(row, "base_sha", "base_sha")
                else -> null
            }
            records(*if (action == "list") arrayOf("pull_requests", "items") else arrayOf("pull_requests"), predicate = ::pull)?.let { return it }
            pull((root["pull_request"] as? JsonObject) ?: root)?.let { return it }
        }
        if (sourceFamily == "github_issue" && parameter == "issue_number") return records("issues", "items") { row -> if ("pull_request" !in row) field(row, "number", "number") else null }
        if (sourceFamily == "github_ci") {
            val collection = when (parameter) {
                "workflow_id" -> "workflows"
                "run_id" -> "workflow_runs"
                "job_id" -> "jobs"
                else -> null
            }
            val actions = when (parameter) {
                "workflow_id" -> setOf("workflows", "workflow")
                "run_id" -> setOf("runs", "run", "status", "dispatch")
                "job_id" -> setOf("jobs", "job")
                else -> emptySet()
            }
            if (collection != null && action in actions) {
                records(collection, "items") { row -> field(row, "id", "id") ?: if (parameter == "workflow_id") field(row, "path", "path") else null }?.let { return it }
                if (action == when (parameter) {
                        "run_id" -> "run"
                        "job_id" -> "job"
                        else -> "workflow"
                    }
                ) {
                    field(root, "id", "id")?.let { return it }
                }
            }
        }
        if (sourceFamily == "github_release") {
            if (parameter == "release_id") records("releases", "items") { field(it, "id", "id") }?.let { return it }
            if (parameter in setOf("tag", "tag_name")) {
                records(*if (action == "tags") arrayOf("tags", "items") else arrayOf("tags")) { field(it, "name", "name") }?.let { return it }
                records(*if (action == "list") arrayOf("releases", "items") else arrayOf("releases")) { field(it, "tag_name", "tag_name") }?.let { return it }
                field((root["release"] as? JsonObject) ?: root, "tag_name", "release.tag_name")?.let { return it }
            }
        }
        if (sourceFamily == "github_search" && parameter == "path") return records("items", "files", "matches", "results") { field(it, "path", "path") }
        if (sourceFamily == "github_search" && parameter == "expected_blob_sha") return records("items", "files", "matches", "results") { field(it, "sha", "sha") ?: field(it, "blob_sha", "blob_sha") }
        return null
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
