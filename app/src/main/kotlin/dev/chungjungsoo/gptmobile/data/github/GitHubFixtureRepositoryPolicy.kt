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
        return buildJsonObject {
            put("schema", "github.fixture-repository-policy.v1")
            put("state", if (isolated) "READY" else "BLOCKED_PREREQUISITE")
            put("allow_create", isolated)
            put("repository", fullName.ifBlank { selected })
            put("required_topic", TOPIC)
            put("blocker_code", if (isolated) "NONE" else "ISOLATED_FIXTURE_REPOSITORY_REQUIRED")
            put(
                "reason",
                if (isolated) {
                    "The selected private repository advertises the dedicated fixture topic. Current task approval and cleanup ownership are still required."
                } else {
                    "Select a dedicated private test repository carrying the $TOPIC topic and refresh its status before creating fixtures. Existing owned cleanup obligations remain active."
                }
            )
            put("cleanup_existing_owned_resources", true)
            statusReceipt?.get("receipt_id")?.let { put("source_receipt", it) }
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
