package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Select local originals before replanning. Neither a missing ID nor a report grants a remote read. */
internal object GitHubRetainedProofRecovery {
    const val MAX_RECEIPTS = 16

    /** The saved verification owns missing IDs; current repository scope comes from the native owner. */
    fun boundReport(report: JsonObject?, saved: JsonObject?, contract: JsonObject?, binding: String, repository: String, headSha: String): JsonObject? {
        if (report == null ||
            saved == null ||
            contract == null ||
            contract["schema"] != JsonPrimitive("github.task-contract.v1") ||
            contract["binding"] != JsonPrimitive(binding) ||
            contract["repository"] != JsonPrimitive(repository) ||
            saved["binding"] != JsonPrimitive(binding) ||
            report["binding"] != JsonPrimitive(binding) ||
            (contract["request_digest"] as? JsonPrimitive)?.let { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) } != true ||
            saved["request_digest"] != contract["request_digest"] ||
            report["request_digest"] != contract["request_digest"] ||
            !headSha.matches(Regex("[a-fA-F0-9]{40}"))
        ) {
            return null
        }
        // diagnostic() may refresh only this non-authorizing choice. Every source field must match.
        if (report - "next_action_decision" != saved - "next_action_decision") return null
        if (listOf(report, saved).any { value ->
                value["repository"]?.let { it != JsonPrimitive(repository) } == true ||
                    listOf("current_head_sha", "head_sha", "accepted_head_sha").any { key ->
                        value[key]?.let { it !is JsonPrimitive || !it.isString || !it.content.equals(headSha, true) } == true
                    }
            }
        ) {
            return null
        }
        // Old protected reports do not duplicate repository/head; never rewrite their saved bytes.
        return JsonObject(report + mapOf("repository" to JsonPrimitive(repository), "current_head_sha" to JsonPrimitive(headSha)))
    }

    fun ids(report: JsonObject?, binding: String, repository: String, headSha: String?, knownIds: Set<String>): List<String> {
        if (report == null ||
            binding.isBlank() ||
            repository.isBlank() ||
            headSha?.matches(Regex("[a-fA-F0-9]{40}")) != true ||
            report["binding"] != JsonPrimitive(binding) ||
            report["repository"] != JsonPrimitive(repository)
        ) {
            return emptyList()
        }
        val head = listOf("current_head_sha", "head_sha", "accepted_head_sha").firstNotNullOfOrNull { report[it] as? JsonPrimitive }
        if (head?.isString != true || !head.content.equals(headSha, true)) return emptyList()
        val requirements = (report["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return requirements.asSequence().flatMap { (it["missing_evidence_ids"] as? JsonArray).orEmpty().asSequence() }
            .filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
            .filter { it.matches(Regex("ev_[a-f0-9]{24}")) && it in knownIds }
            .distinct().take(MAX_RECEIPTS).toList()
    }

    fun matches(receipt: JsonObject, id: String, binding: String, repository: String, headSha: String): Boolean =
        receipt["receipt_id"] == JsonPrimitive(id) &&
            receipt["binding"] == JsonPrimitive(binding) &&
            receipt["repository"] == JsonPrimitive(repository) &&
            receipt["source_head_sha"] == JsonPrimitive(headSha) &&
            receipt["trusted"] == JsonPrimitive(true) &&
            receipt["success"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false) &&
            receipt["repository_role"] != JsonPrimitive("READ_SOURCE")
}
