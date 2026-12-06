package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
enum class ResearchReplayComparisonKind { MATCHED_INPUTS, INPUTS_CHANGED, INPUTS_UNAVAILABLE, DIFFERENT_SCOPE }

data class ResearchReplayComparison(val kind: ResearchReplayComparisonKind, val changedInputs: Set<String>, val unavailableInputs: Set<String>, val observedFindingsChanged: Boolean)

/** Saved with the existing immutable evidence page; identity is evidence, never replay authority. */
@Serializable
data class ResearchReplayManifest(
    val schemaVersion: Int = 1,
    val scopeDigest: String,
    val originalTaskDigest: String,
    val sourceSnapshotDigest: String,
    val questionPlanDigest: String,
    val queryHistoryDigest: String,
    val modelConfigurationDigest: String?,
    val observedRequestsDigest: String?,
    val observedFindingsDigest: String
) {
    init {
        require(schemaVersion == 1)
        require(listOfNotNull(scopeDigest, originalTaskDigest, sourceSnapshotDigest, questionPlanDigest, queryHistoryDigest, modelConfigurationDigest, observedRequestsDigest, observedFindingsDigest).all { it.matches(Regex("[a-f0-9]{64}")) })
    }

    fun compare(other: ResearchReplayManifest): ResearchReplayComparison {
        val unavailable = buildSet {
            if (modelConfigurationDigest == null || other.modelConfigurationDigest == null) add("MODEL_CONFIGURATION")
            if (observedRequestsDigest == null || other.observedRequestsDigest == null) add("OBSERVED_REQUESTS")
        }
        val changes = buildSet {
            if (originalTaskDigest != other.originalTaskDigest) add("ORIGINAL_TASK")
            if (sourceSnapshotDigest != other.sourceSnapshotDigest) add("SOURCE_SNAPSHOT")
            if (questionPlanDigest != other.questionPlanDigest) add("QUESTION_PLAN")
            if (queryHistoryDigest != other.queryHistoryDigest) add("QUERY_HISTORY")
            if (modelConfigurationDigest != other.modelConfigurationDigest && "MODEL_CONFIGURATION" !in unavailable) add("MODEL_CONFIGURATION")
            if (observedRequestsDigest != other.observedRequestsDigest && "OBSERVED_REQUESTS" !in unavailable) add("OBSERVED_REQUESTS")
        }
        val kind = when {
            schemaVersion != 1 || other.schemaVersion != 1 || scopeDigest != other.scopeDigest -> ResearchReplayComparisonKind.DIFFERENT_SCOPE
            changes.isNotEmpty() -> ResearchReplayComparisonKind.INPUTS_CHANGED
            unavailable.isNotEmpty() -> ResearchReplayComparisonKind.INPUTS_UNAVAILABLE
            else -> ResearchReplayComparisonKind.MATCHED_INPUTS
        }
        return ResearchReplayComparison(kind, changes, unavailable, observedFindingsDigest != other.observedFindingsDigest)
    }

    companion object {
        internal fun capture(task: AcceptedResearchTask, authority: String, snapshot: ResearchSnapshot): ResearchReplayManifest = capture(task, authority, snapshot.json())

        /** Hash retained bytes before parsing can discard an expired claim or legacy field. */
        internal fun capture(task: AcceptedResearchTask, authority: String, snapshot: JsonObject): ResearchReplayManifest {
            require(snapshot.text("task") == task.taskText)
            fun digest(value: kotlinx.serialization.json.JsonElement) = researchHash(value.toString())
            val sources = snapshot.rows("sources").sortedBy { it.text("id") }
            val policy = task.acceptedPolicyJson.takeIf(String::isNotBlank)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val configuration = if (task.requestedModels.isEmpty() || task.requestedModels.any { it.key.isBlank() || it.value.isBlank() } || task.settingsRevision.isBlank() || policy == null) {
                null
            } else {
                digest(
                    buildJsonObject {
                        put("settingsRevision", task.settingsRevision)
                        put("acceptedPolicy", policy)
                        put("models", JsonObject(task.requestedModels.toSortedMap().mapValues { JsonPrimitive(it.value) }))
                    }
                )
            }
            val events = snapshot.rows("modelEvents")
            // At the retention cap completeness is unknown, even if the last event is successful.
            val requests = if (events.isEmpty() || events.size >= 200 || events.any { !it.text("requestDigest").matches(Regex("[a-f0-9]{64}")) || it.text("profileUid").isBlank() || it.text("model").isBlank() }) {
                null
            } else {
                digest(
                    JsonArray(
                        events.map { event ->
                            buildJsonObject {
                                listOf("stage", "profileUid", "model", "local", "requestDigest").forEach { key -> put(key, event[key] ?: kotlinx.serialization.json.JsonNull) }
                            }
                        }
                    )
                )
            }
            val findings = snapshot.rows("claims").sortedWith(compareBy<JsonObject> { it.text("sourceId") }.thenBy { it.text("questionId") }.thenBy { it.text("text") }.thenBy { it.text("quote") }).map { claim ->
                JsonObject(claim - setOf("extractionInvocationId", "reviewInvocationId"))
            }
            return ResearchReplayManifest(
                scopeDigest = researchHash("${task.taskId}\n${task.rootWorkId}\n${task.chatId}\n$authority\n${task.sourceAuthorityRevision}"),
                originalTaskDigest = researchHash(task.taskText),
                sourceSnapshotDigest = digest(JsonArray(sources)),
                questionPlanDigest = digest(JsonArray(snapshot.rows("questionPlan"))),
                queryHistoryDigest = digest(
                    buildJsonObject {
                        put("queries", JsonArray(snapshot.strings("queries").map(::JsonPrimitive)))
                        put("frontierCursors", JsonObject((snapshot["frontierCursors"] as? JsonObject).orEmpty().toSortedMap()))
                    }
                ),
                modelConfigurationDigest = configuration,
                observedRequestsDigest = requests,
                observedFindingsDigest = digest(JsonArray(findings))
            )
        }
    }
}
