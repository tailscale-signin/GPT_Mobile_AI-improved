package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Isolation is a prerequisite in addition to the existing task-bound mutation authorization. */
internal object GitHubFixtureRepositoryPolicy {
    const val TOPIC = "gpt-mobile-integration-fixtures"

    fun metadataAllowed(repository: JsonObject?, fullName: String): Boolean = repository != null &&
        fullName.isNotBlank() &&
        repository.text("full_name").equals(fullName, ignoreCase = true) &&
        repository["private"] == JsonPrimitive(true) &&
        (repository["topics"] as? JsonArray)?.contains(JsonPrimitive(TOPIC)) == true

    fun snapshot(statusReceipt: JsonObject?): JsonObject {
        val result = statusReceipt?.get("result") as? JsonObject
        val status = (result?.get("data") as? JsonObject) ?: result
        val repository = status?.get("repository") as? JsonObject
        val selected = statusReceipt?.text("repository").orEmpty().removePrefix("/repos/")
        val fullName = repository?.text("full_name").orEmpty()
        val trusted = statusReceipt != null &&
            statusReceipt["trusted"] == JsonPrimitive(true) &&
            statusReceipt["success"] == JsonPrimitive(true) &&
            statusReceipt["verification_eligible"] != JsonPrimitive(false) &&
            statusReceipt.text("tool").githubOperationFamily() == "github_context" &&
            (statusReceipt["arguments"] as? JsonObject)?.text("action") == "status"
        val isolated = trusted && metadataAllowed(repository, selected)
        val actor = if (trusted && repository?.text("full_name").equals(selected, ignoreCase = true)) {
            GitHubRepositoryActorAccess.observe(repository)
        } else {
            GitHubRepositoryActorAccess.UNKNOWN
        }
        val eligible = isolated && actor != GitHubRepositoryActorAccess.DENIED
        return buildJsonObject {
            put("schema", "github.fixture-repository-policy.v1")
            put("state", if (eligible) "READY" else "BLOCKED_PREREQUISITE")
            put("allow_create", eligible)
            put("isolated_repository", isolated)
            put("repository_actor_write", actor.name)
            put("credential_endpoint_write", "UNVERIFIED")
            put("branch_policy", "REQUIRES_LIVE_CHECK")
            put("task_approval_granted", false)
            put("mutation_authorized", false)
            put("repository", fullName.ifBlank { selected })
            put("required_topic", TOPIC)
            put(
                "blocker_code",
                when {
                    !isolated -> "ISOLATED_FIXTURE_REPOSITORY_REQUIRED"
                    actor == GitHubRepositoryActorAccess.DENIED -> "AUTHORIZATION_REQUIRED"
                    else -> "NONE"
                }
            )
            put(
                "reason",
                when {
                    !isolated -> "Select a dedicated private test repository carrying the $TOPIC topic and refresh its status before creating fixtures. Existing owned cleanup obligations remain active."
                    actor == GitHubRepositoryActorAccess.DENIED -> "The observed repository actor lacks write access. Review the current credential and repository permissions; no fixture creation is admitted."
                    else -> "The selected private repository advertises the dedicated fixture topic. Current credential endpoint permissions, task approval, branch rules and cleanup ownership are still required."
                }
            )
            put("cleanup_existing_owned_resources", true)
            statusReceipt?.get("receipt_id")?.let { put("source_receipt", it) }
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
