package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Retained native input, including a successful empty result, for recovery regression fixtures. */
internal object GitHubVerificationInputFixture {
    fun withSavedRead(report: JsonObject, receipts: Map<String, JsonObject>? = null): JsonObject {
        val binding = (report["binding"] as? JsonPrimitive)?.content ?: "accepted-recovery-task"
        val request = "Inspect the selected repository branch"
        val contract = buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", binding)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Identify the selected repository branch"))))
        }
        val read = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("tool", "github_context")
            put("arguments", buildJsonObject { put("action", "status") })
            put("result", buildJsonObject { put("items", JsonArray(emptyList())) })
        }
        return GitHubVerificationCheckpoint.prepare(report, contract, binding, receipts ?: mapOf("saved-read" to read))
    }
}
