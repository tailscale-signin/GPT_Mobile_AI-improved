package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

@Serializable
enum class TaskProgressSource { GITHUB_SOURCE_OBSERVATION, GITHUB_ACCEPTANCE_CHECKPOINT }

@Serializable
enum class TaskCriterionState { PASS, FAIL, BLOCKED, NOT_TESTED }

/** Observes an existing owner's admitted fact or committed criterion state. Never grants authority. */
@Serializable
data class TaskProgressObservation(
    val source: TaskProgressSource,
    val scopeDigest: String,
    val requestDigest: String,
    val subjectDigest: String,
    val evidenceDigest: String? = null,
    val criterionState: TaskCriterionState? = null,
    val previousCriterionState: TaskCriterionState? = null,
    val correction: Boolean = false,
    val schema: Int = 1
) {
    fun valid(): Boolean = schema == 1 &&
        listOf(scopeDigest, requestDigest, subjectDigest).all { it.matches(digest) } &&
        (evidenceDigest == null || evidenceDigest.matches(digest)) &&
        when (source) {
            TaskProgressSource.GITHUB_SOURCE_OBSERVATION -> evidenceDigest != null && criterionState == null && previousCriterionState == null
            TaskProgressSource.GITHUB_ACCEPTANCE_CHECKPOINT ->
                !correction &&
                    criterionState != null &&
                    criterionState != previousCriterionState &&
                    (criterionState !in setOf(TaskCriterionState.PASS, TaskCriterionState.FAIL) || evidenceDigest != null) &&
                    (criterionState != TaskCriterionState.NOT_TESTED || previousCriterionState != null)
        }

    fun matches(kind: RunDiagnosticKind): Boolean = valid() &&
        when (source) {
            TaskProgressSource.GITHUB_SOURCE_OBSERVATION -> kind == RunDiagnosticKind.USEFUL_FINDING
            TaskProgressSource.GITHUB_ACCEPTANCE_CHECKPOINT -> kind == RunDiagnosticKind.CRITERION_PROGRESS
        }

    /** Fixed fields contain only bounded hashes and closed states, never finding or request text. */
    fun json(): JsonObject = buildJsonObject {
        put("schema", schema)
        put("source", source.name)
        put("scopeDigest", scopeDigest)
        put("requestDigest", requestDigest)
        put("subjectDigest", subjectDigest)
        evidenceDigest?.let { put("evidenceDigest", it) }
        criterionState?.let { put("criterionState", it.name) }
        previousCriterionState?.let { put("previousCriterionState", it.name) }
        put("correction", correction)
    }

    companion object {
        private val digest = Regex("[a-f0-9]{64}")

        internal fun from(value: JsonObject, kind: RunDiagnosticKind): TaskProgressObservation? =
            runCatching { Json.decodeFromJsonElement<TaskProgressObservation>(value) }.getOrNull()?.takeIf { it.matches(kind) }
    }
}
