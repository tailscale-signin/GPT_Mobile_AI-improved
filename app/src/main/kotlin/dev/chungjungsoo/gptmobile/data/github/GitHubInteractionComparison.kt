package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal object GitHubInteractionComparison {
    private val revision = Regex("[a-f0-9]{40}")
    private fun JsonObject?.text(field: String) = (this?.get(field) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun data(row: JsonObject) = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: JsonObject(emptyMap()))
    data class Result(val observations: List<JsonObject>, val work: GitHubReviewSourceQueue.Work? = null, val next: ProviderEvent.ToolCall? = null, val state: String = "", val detail: String = "")

    fun plan(
        task: String,
        observed: List<JsonObject>,
        current: JsonObject,
        head: String,
        prBase: String,
        repository: String,
        binding: String?,
        receipts: Map<String, JsonObject>,
        acquire: Boolean,
        matchesTarget: (JsonObject) -> Boolean,
        call: (String, JsonObject, String?) -> ProviderEvent.ToolCall?
    ): Result {
        val observations = mutableListOf<JsonObject>()
        val runtime = current["runtime_identity"] as? JsonObject
        val installed = runtime?.takeIf { it.text("identity_source") == "RUNNING_PROCESS_BUILD_CONFIG" && it.text("app_source_repository").equals(repository, true) }?.text("app_source_sha")
        val oldHead = observed.takeWhile { it !== current }.asReversed().firstNotNullOfOrNull { row ->
            if (row["success"] != JsonPrimitive(true)) return@firstNotNullOfOrNull null
            val pull = data(row)["pull_request"] as? JsonObject ?: return@firstNotNullOfOrNull null
            val source = pull["head"] as? JsonObject
            val base = pull["base"] as? JsonObject
            val previous = source.text("sha")
            previous.takeIf {
                revision.matches(it) &&
                    it != head &&
                    base.text("sha") == prBase &&
                    listOf(source, base).all { ref -> (ref?.get("repo") as? JsonObject).text("full_name").equals(repository, true) }
            }
        }
        for ((role, from) in listOf("RUNNING_BUILD" to installed, "PREVIOUS_PR_HEAD" to oldHead)) {
            if (from == null || !revision.matches(from)) {
                if (role == "RUNNING_BUILD") {
                    observations += buildJsonObject {
                        put("origin", role)
                        put("state", "SOURCE_IDENTITY_UNAVAILABLE")
                    }
                }
                continue
            }
            val arguments = buildJsonObject {
                put("action", "changes")
                put("base_sha", from)
                put("commit_sha", head)
                put("include_patches", true)
            }
            val delta = receipts.values.lastOrNull { row ->
                val args = row["arguments"] as? JsonObject
                matchesTarget(row) &&
                    row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    row.text("tool").githubOperationFamily() == "github_context" &&
                    args.text("action") == "changes" &&
                    args.text("base_sha") == from &&
                    args.text("commit_sha") == head
            }
            val result = delta?.takeIf { it["success"] == JsonPrimitive(true) }?.let(::data)?.takeIf { it.text("base_sha") == from && it.text("head_sha") == head }
            val files = (result?.get("files") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val changed = files.flatMap { listOf(it.text("filename"), it.text("previous_filename")) }.filter(String::isNotBlank).toSet()
            val previousPaths = if (role == "PREVIOUS_PR_HEAD" && result != null) {
                receipts.values.filter { row ->
                    matchesTarget(row) &&
                        row["trusted"] == JsonPrimitive(true) &&
                        row["success"] == JsonPrimitive(true) &&
                        row["verification_eligible"] != JsonPrimitive(false) &&
                        row.text("tool").githubOperationFamily() == "github_read" &&
                        data(row).text("commit_sha") == from
                }.flatMap(GitHubCriterionAcceptance::observedSourcePaths).toSet()
            } else {
                emptySet()
            }
            val affected = previousPaths.intersect(changed)
            observations += buildJsonObject {
                put("origin", role)
                put("base_sha", from)
                put("head_sha", head)
                put(
                    "state",
                    when {
                        from == head -> "IDENTICAL_REVISIONS"
                        result != null -> "PINNED_CHANGE_OBSERVATION"
                        delta == null -> "OBSERVATION_REQUIRED"
                        else -> "OBSERVATION_UNAVAILABLE"
                    }
                )
                delta?.get("receipt_id")?.let { put("receipt_id", it) }
                if (result != null) {
                    put("paths_in_observation", files.size)
                    put("source_review_verified", false)
                    if (role == "PREVIOUS_PR_HEAD") {
                        put("previously_observed_paths", previousPaths.size)
                        put("directly_affected_paths", affected.size)
                        put("affected_path_preview", JsonArray(affected.sorted().take(8).map(::JsonPrimitive)))
                        put("historical_claims_remain_bound_to", from)
                        put("dependency_coverage", "UNVERIFIED")
                    }
                }
            }
            if (from == head || !acquire) continue
            if (result != null && delta != null) {
                // Recheck the observed paths that this delta touched before unrelated changes.
                val preferred = if (affected.isEmpty()) {
                    delta
                } else {
                    val relevant = JsonArray(files.filter { it.text("filename") in affected || it.text("previous_filename") in affected })
                    JsonObject(delta + ("result" to JsonObject(result + ("files" to relevant))))
                }
                val work = GitHubReviewSourceQueue.plan(task, mapOf(delta.text("receipt_id") to preferred), receipts, from, head, repository, binding, preview = true)
                val next = work.recipes.firstNotNullOfOrNull { recipe ->
                    val range = recipe["arguments"] as? JsonObject ?: return@firstNotNullOfOrNull null
                    call("github_read", range, recipe.text("tool").takeIf { "view_cursor" in range })
                }
                if (next != null) return Result(observations, work, next, "INTERACTION_SOURCE_REQUIRED", "Inspect the changed source at the recorded revision and PR head before attributing a fix.")
            } else if (delta == null) {
                val next = call("github_context", arguments, null)
                if (next != null) return Result(observations, next = next, state = "INTERACTION_DELTA_REQUIRED", detail = "Read the changes between the recorded revision and the current PR head.")
            }
        }
        return Result(observations)
    }
}
