package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Derived interpretation and local wait timing never replace the immutable accepted task. */
internal class GitHubTaskContractJournal(
    private val binding: String,
    private val repository: String,
    private val load: suspend (String) -> JsonObject?,
    private val save: suspend (String, JsonObject) -> Unit,
    private val exists: suspend (String) -> Boolean = { false },
    private val validate: (JsonObject, JsonObject) -> Unit = { _, _ -> }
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
        return read(original)
    }

    private suspend fun read(original: JsonObject): JsonObject {
        val pointer = loadRetained(pointerKey, original) ?: return original
        requireCheckpoint(pointer["schema"] == JsonPrimitive("github.task-refinement-pointer.v1"), original, pointer)
        requireCheckpoint(pointer["binding"] == JsonPrimitive(binding) && pointer["accepted_contract_sha256"] == JsonPrimitive(digest(original.toString())), original, pointer)
        requireCheckpoint(pointer.keys == setOf("schema", "binding", "accepted_contract_sha256", "version_id", "version_sha256"), original, pointer)
        val versionDigest = (pointer["version_sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        requireCheckpoint(versionDigest?.matches(Regex("[a-f0-9]{64}")) == true, original, pointer)
        val versionKey = "task_refinement_" + requireNotNull(versionDigest).take(24)
        requireCheckpoint(pointer["version_id"] == JsonPrimitive(versionKey), original, pointer)
        val version = load(versionKey)
        requireCheckpoint(version != null && digest(version.toString()) == versionDigest, original, version)
        val retained = requireNotNull(version)
        requireCheckpoint(retained["schema"] == JsonPrimitive("github.task-refinement.v1") && retained["binding"] == JsonPrimitive(binding) && retained["repository"] == JsonPrimitive(repository), original, retained)
        requireCheckpoint(retained["accepted_contract_sha256"] == pointer["accepted_contract_sha256"], original, retained)
        requireCheckpoint(retained.keys == setOf("schema", "binding", "repository", "accepted_contract_sha256", "derived"), original, retained)
        val derived = retained["derived"] as? JsonObject
        requireCheckpoint(derived != null && validDerived(derived), original, retained)
        return JsonObject(original + requireNotNull(derived)).also { validateState(original, it) }
    }

    suspend fun retain(updated: JsonObject): JsonObject = publicationMutex.withLock {
        val original = checkNotNull(original()) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The accepted task must be retained before its derived state." }
        requireScope(updated)
        // Equality of the entire complement protects future authority fields too.
        check(updated.filterKeys { it !in derivedFields } == original.filterKeys { it !in derivedFields }) {
            "GITHUB_TASK_IDENTITY_CHANGED: A refinement cannot change the accepted request, repository, revision, deadline, tool authority or limits."
        }
        validateState(original, updated)
        // Re-read and validate under the publication lock before either write. A cached
        // caller cannot overwrite a completed choice or discard accepted criteria.
        val previous = read(original)
        val merged = merge(original, previous, updated)
        validateState(original, merged)
        if (previous == merged) return@withLock merged
        val derived = JsonObject(merged.filterKeys { it in derivedFields })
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
        merged
    }

    private suspend fun original(): JsonObject? {
        val expected = accepted ?: JsonObject(emptyMap())
        val stored = loadRetained("task_contract", expected)
        if (stored == null) {
            // A retained refinement proves this is not a never-persisted temporary task.
            if (loadRetained(pointerKey, expected) != null) conflict("task_contract", expected, null)
            return accepted
        }
        rememberAccepted(stored)
        return stored
    }

    private suspend fun loadRetained(key: String, proposed: JsonObject): JsonObject? = load(key) ?: if (exists(key)) {
        // A row may appear between reads. Existing unreadable evidence is never an absent legacy checkpoint.
        load(key) ?: conflict(key, proposed, null)
    } else {
        null
    }

    private fun validateState(original: JsonObject, value: JsonObject) {
        requireCheckpoint(validDerived(JsonObject(value.filterKeys { it in derivedFields })), original, value)
        try {
            validate(original, value)
        } catch (_: IllegalStateException) {
            conflict(pointerKey, original, value)
        }
    }

    private fun merge(original: JsonObject, previous: JsonObject, proposed: JsonObject): JsonObject {
        val semantic = previous["semantic_criteria"]
        if (semantic != null && proposed["semantic_criteria"] != null && semantic != proposed["semantic_criteria"]) conflict(pointerKey, proposed, previous)
        val interpretation = when {
            semantic != null -> previous
            proposed["semantic_criteria"] != null -> proposed
            previous.filterKeys { it in interpretationFields } == original.filterKeys { it in interpretationFields } -> proposed
            else -> previous
        }
        val waits = (previous["decision_waits"] as? JsonObject).orEmpty().toMutableMap()
        (proposed["decision_waits"] as? JsonObject).orEmpty().forEach { (id, value) ->
            val next = value as? JsonObject ?: conflict(pointerKey, proposed, previous)
            val old = waits[id] as? JsonObject
            if (old != null &&
                (
                    old["offered_at_ms"] != next["offered_at_ms"] ||
                        old["answered_at_ms"] != null &&
                        next["answered_at_ms"] != null &&
                        old["answered_at_ms"] != next["answered_at_ms"]
                    )
            ) {
                conflict(pointerKey, proposed, previous)
            }
            waits[id] = if (old?.get("answered_at_ms") != null) old else next
        }
        return JsonObject(
            previous + proposed + interpretation.filterKeys { it in interpretationFields } + buildMap {
                if (waits.isNotEmpty()) put("decision_waits", JsonObject(waits))
            }
        )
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
        } &&
        (value["decision_waits"] as? JsonObject).orEmpty().values.all { field ->
            val row = field as? JsonObject ?: return@all false
            val offered = (row["offered_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return@all false
            val answered = (row["answered_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            row.keys.all { it in setOf("offered_at_ms", "answered_at_ms") } &&
                offered >= 0 &&
                ("answered_at_ms" !in row || answered != null && answered >= offered)
        }

    private fun requireCheckpoint(valid: Boolean, original: JsonObject, retained: JsonObject?) {
        if (!valid) conflict(pointerKey, original, retained)
    }

    private fun conflict(key: String, proposed: JsonObject, retained: JsonObject?): Nothing = throw WorkspaceEvidenceConflict(
        key,
        digest(proposed.toString()),
        retained?.let { digest(it.toString()) },
        if (retained == null) "RETAINED_PAYLOAD_UNAVAILABLE" else "IMMUTABLE_PAYLOAD_CHANGED",
        recordKind = "synthesis_checkpoint",
        writerPhase = "CHECKPOINT_REPLACE"
    )

    companion object {
        private val publicationMutex = Mutex()
        private val derivedFields = setOf("acceptance_criteria", "acceptance_contract", "semantic_criteria", "decision_waits")
        private val interpretationFields = derivedFields - "decision_waits"
        private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
