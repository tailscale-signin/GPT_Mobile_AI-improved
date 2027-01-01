package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Display only the accepted task target; a workspace selection is not a task revision. */
internal object GitHubTaskTarget {
    /** Only protected progress for this exact accepted task may supply a resolved selection. */
    fun retained(contract: JsonObject?, verification: JsonObject?): JsonObject? {
        val accepted = project(contract, null) ?: return null
        val observed = verification ?: return null
        if (observed["binding"] != accepted["binding"] ||
            observed["request_digest"]?.let { it != accepted["request_digest"] } == true
        ) {
            return null
        }
        val target = observed["task_target"] as? JsonObject ?: return null
        if (target["schema"] != accepted["schema"] ||
            target["binding"] != accepted["binding"] ||
            target["request_digest"] != accepted["request_digest"] ||
            target["repository"] != accepted["repository"] ||
            target["execution_authority"] != JsonPrimitive(false)
        ) {
            return null
        }
        if (accepted["selector"] == null || target["state"] == JsonPrimitive("AWAITING_PULL_SELECTION")) return target.takeIf { it == accepted }
        if (target["state"] != JsonPrimitive("BOUND") ||
            target["source"] != JsonPrimitive("VERIFIED_PULL_SELECTION") ||
            target["selector"] != JsonPrimitive("LATEST_OPEN_PR") ||
            target.text("head_sha")?.matches(revision) != true ||
            target.text("base_sha")?.matches(revision) != true ||
            (target["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } != true ||
            (target["branch"] != null && target.text("branch")?.let(::branchName) != true)
        ) {
            return null
        }
        val canonical = buildJsonObject {
            accepted.filterKeys { it !in setOf("state", "source") }.forEach { (key, value) -> put(key, value) }
            put("state", "BOUND")
            put("source", "VERIFIED_PULL_SELECTION")
            put("pull_number", target.getValue("pull_number"))
            put("head_sha", requireNotNull(target.text("head_sha")).lowercase(java.util.Locale.ROOT))
            put("base_sha", requireNotNull(target.text("base_sha")).lowercase(java.util.Locale.ROOT))
            target.text("branch")?.let { put("branch", it) }
        }
        return canonical.takeIf { it == target }
    }

    fun project(contract: JsonObject?, source: JsonObject?): JsonObject? {
        val accepted = contract ?: return null
        val request = accepted.text("requested_actions") ?: return null
        val binding = accepted.text("binding")?.takeIf { it.matches(hash) } ?: return null
        val repository = accepted.text("repository")?.takeIf { it.matches(repositoryName) } ?: return null
        val requestDigest = accepted.text("request_digest")?.takeIf { it == GitHubEvidenceBook.digest(request) } ?: return null
        if (accepted["schema"] != JsonPrimitive("github.task-contract.v1")) return null
        val latest = GitHubReviewComparison.latestPullRequested(request)
        val selected = source?.takeIf {
            latest &&
                it["schema"] == JsonPrimitive("github.task-source-binding.v1") &&
                it["selector"] == JsonPrimitive("LATEST_OPEN_PR") &&
                it["binding"] == JsonPrimitive(binding) &&
                it.text("repository")?.equals(repository, true) == true &&
                it["request_digest"] == JsonPrimitive(GitHubEvidenceBook.digest(GitHubTaskContinuity.request(request))) &&
                it.text("head_sha")?.matches(revision) == true &&
                it.text("base_sha")?.matches(revision) == true &&
                (it["pull_number"] as? JsonPrimitive)?.takeUnless { value -> value.isString }?.intOrNull?.let { number -> number > 0 } == true &&
                it.text("head_observation_receipt_id")?.isNotBlank() == true
        }
        return buildJsonObject {
            put("schema", "github.task-target.v1")
            put("binding", binding)
            put("request_digest", requestDigest)
            put("repository", repository)
            put("state", if (latest && selected == null) "AWAITING_PULL_SELECTION" else "BOUND")
            put("source", if (selected != null) "VERIFIED_PULL_SELECTION" else "ACCEPTED_TASK_CONTRACT")
            if (latest) put("selector", "LATEST_OPEN_PR")
            if (selected != null) {
                put("pull_number", selected.getValue("pull_number"))
                put("head_sha", requireNotNull(selected.text("head_sha")).lowercase(java.util.Locale.ROOT))
                put("base_sha", requireNotNull(selected.text("base_sha")).lowercase(java.util.Locale.ROOT))
                selected.text("branch")?.takeIf(::branchName)?.let { put("branch", it) }
            } else if (!latest) {
                accepted.text("accepted_branch")?.takeIf(::branchName)?.let { put("branch", it) }
                accepted.text("accepted_head_sha")?.takeIf { it.matches(revision) }?.let { put("head_sha", it.lowercase(java.util.Locale.ROOT)) }
            }
            put("execution_authority", false)
        }
    }

    private val hash = Regex("[a-f0-9]{64}")
    private val revision = Regex("[a-fA-F0-9]{40}")
    private val repositoryName = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
    private fun branchName(value: String): Boolean = value.length in 1..512 && value.none { it.isISOControl() }
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
