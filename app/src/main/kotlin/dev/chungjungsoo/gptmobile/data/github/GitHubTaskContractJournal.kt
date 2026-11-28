package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Derived interpretation and local wait timing never replace the immutable accepted task. */
internal class GitHubTaskContractJournal(
    private val binding: String,
    private val repository: String,
    private val load: suspend (String) -> JsonObject?,
    private val save: suspend (String, JsonObject) -> Unit
) {
    @Volatile private var accepted: JsonObject? = null
    private val pointerKey = "task_refinement_current_" + digest(binding).take(24)

    /** Temporary conversations retain the same identity without requiring durable storage. */
    fun rememberAccepted(contract: JsonObject) {
        requireScope(contract)
        check(accepted == null || accepted == contract) { "GITHUB_TASK_IDENTITY_CHANGED: The accepted task cannot be replaced by derived state." }
        accepted = contract
    }

    suspend fun read(): JsonObject? {
        val original = original() ?: return null
        val pointer = load(pointerKey) ?: return original
        requireCheckpoint(pointer["schema"] == JsonPrimitive("github.task-refinement-pointer.v1"))
        requireCheckpoint(pointer["binding"] == JsonPrimitive(binding) && pointer["accepted_contract_sha256"] == JsonPrimitive(digest(original.toString())))
        val versionDigest = (pointer["version_sha256"] as? JsonPrimitive)?.contentOrNull
        requireCheckpoint(versionDigest?.matches(Regex("[a-f0-9]{64}")) == true)
        val versionKey = "task_refinement_" + requireNotNull(versionDigest).take(24)
        requireCheckpoint(pointer["version_id"] == JsonPrimitive(versionKey))
        val version = load(versionKey)
        requireCheckpoint(version != null && digest(version.toString()) == versionDigest)
        val retained = requireNotNull(version)
        requireCheckpoint(retained["schema"] == JsonPrimitive("github.task-refinement.v1") && retained["binding"] == JsonPrimitive(binding) && retained["repository"] == JsonPrimitive(repository))
        requireCheckpoint(retained["accepted_contract_sha256"] == pointer["accepted_contract_sha256"])
        val derived = retained["derived"] as? JsonObject
        requireCheckpoint(derived != null && validDerived(derived))
        return JsonObject(original + requireNotNull(derived))
    }

    suspend fun retain(updated: JsonObject) {
        val original = checkNotNull(original()) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The accepted task must be retained before its derived state." }
        requireScope(updated)
        // Equality of the entire complement protects future authority fields too.
        check(updated.filterKeys { it !in derivedFields } == original.filterKeys { it !in derivedFields }) {
            "GITHUB_TASK_IDENTITY_CHANGED: A refinement cannot change the accepted request, repository, revision, deadline, tool authority or limits."
        }
        val derived = JsonObject(updated.filterKeys { it in derivedFields })
        requireCheckpoint(validDerived(derived))
        val originalDigest = digest(original.toString())
        val version = buildJsonObject {
            put("schema", "github.task-refinement.v1")
            put("binding", binding)
            put("repository", repository)
            put("accepted_contract_sha256", originalDigest)
            put("derived", derived)
        }
        val versionDigest = digest(version.toString())
        val versionKey = "task_refinement_" + versionDigest.take(24)
        // The immutable version must exist before a reader can observe its pointer.
        // Both writes use the caller's existing protected-store ownership fence.
        save(versionKey, version)
        save(
            pointerKey,
            buildJsonObject {
                put("schema", "github.task-refinement-pointer.v1")
                put("binding", binding)
                put("accepted_contract_sha256", originalDigest)
                put("version_id", versionKey)
                put("version_sha256", versionDigest)
            }
        )
    }

    private suspend fun original(): JsonObject? {
        val stored = load("task_contract") ?: return accepted
        rememberAccepted(stored)
        return stored
    }

    private fun requireScope(contract: JsonObject) {
        check(contract["binding"] == JsonPrimitive(binding) && contract["repository"] == JsonPrimitive(repository)) {
            "GITHUB_TASK_IDENTITY_CHANGED: The retained task belongs to another accepted request."
        }
    }

    private fun validDerived(value: JsonObject): Boolean = value.isNotEmpty() &&
        value.keys.all { it in derivedFields } &&
        value.all { (key, field) ->
            if (key == "acceptance_criteria") field is JsonArray && field.all { it is JsonPrimitive && it.isString } else field is JsonObject
        }

    private fun requireCheckpoint(valid: Boolean) {
        check(valid) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The derived task checkpoint is missing or does not match its immutable accepted task and saved version." }
    }

    companion object {
        private val derivedFields = setOf("acceptance_criteria", "acceptance_contract", "semantic_criteria", "decision_waits")
        private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
