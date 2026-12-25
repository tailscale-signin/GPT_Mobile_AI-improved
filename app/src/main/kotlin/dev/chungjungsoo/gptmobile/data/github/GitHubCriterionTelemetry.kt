package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.TaskCriterionState
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A metadata projection after canonical checkpoint persistence; it cannot assess or alter a criterion. */
internal object GitHubCriterionTelemetry {
    fun transitions(previous: JsonObject?, current: JsonObject, receipts: Map<String, JsonObject>): List<TaskProgressObservation> {
        val binding = current.text("binding")
        val request = current.text("request_digest")
        if (binding.isBlank() || !request.matches(digest)) return emptyList()
        val rows = rows(current) ?: return emptyList()
        val prior = previous?.takeIf { it["binding"] == current["binding"] && it["request_digest"] == current["request_digest"] }
            ?.let(::rows).orEmpty().associateBy(GitHubCriterionContinuity::criterionDigest)
        val fingerprints = mutableMapOf<String, String>()
        return rows.mapNotNull { row ->
            if (row["required"] == JsonPrimitive(false) || row.text("status") in setOf("OUT_OF_SCOPE", "NOT_REQUESTED") || row.text("evaluation_state") == "NOT_REEVALUATED") return@mapNotNull null
            val state = state(row) ?: return@mapNotNull null
            val subject = GitHubCriterionContinuity.criterionDigest(row)
            val before = prior[subject]?.let(::state)
            if (state == before || state == TaskCriterionState.NOT_TESTED && before == null) return@mapNotNull null
            val basis = row[GitHubCriterionContinuity.KEY] as? JsonObject
            val links = basis?.get("receipt_fingerprints") as? JsonObject
            val qualified = basis?.get("schema") == JsonPrimitive("github.criterion-continuity.v1") &&
                basis["authorization"] == JsonPrimitive("EVIDENCE_ONLY") &&
                basis["binding"] == current["binding"] &&
                basis["request_digest"] == current["request_digest"] &&
                basis.text("criterion_sha256") == subject &&
                basis.text("context_sha256").matches(digest) &&
                row.text("evaluation_state") == "EVALUATED" &&
                links != null &&
                links.size in 1..4096 &&
                links.all { (id, fingerprint) ->
                    val receipt = receipts[id]
                    receipt != null &&
                        receipt["binding"] == current["binding"] &&
                        receipt["trusted"] == JsonPrimitive(true) &&
                        receipt["success"] == JsonPrimitive(true) &&
                        receipt["verification_eligible"] != JsonPrimitive(false) &&
                        fingerprint == JsonPrimitive(fingerprints.getOrPut(id) { GitHubReceiptLedger.fingerprint(receipt) })
                }
            if (state in setOf(TaskCriterionState.PASS, TaskCriterionState.FAIL) && !qualified) return@mapNotNull null
            TaskProgressObservation(
                source = TaskProgressSource.GITHUB_ACCEPTANCE_CHECKPOINT,
                scopeDigest = GitHubEvidenceBook.digest(binding),
                requestDigest = request,
                subjectDigest = subject,
                evidenceDigest = links?.takeIf { qualified }?.let(GitHubReceiptLedger::fingerprint),
                criterionState = state,
                previousCriterionState = before
            ).takeIf(TaskProgressObservation::valid)
        }
    }

    private val digest = Regex("[a-f0-9]{64}")
    private fun rows(value: JsonObject): List<JsonObject>? {
        val array = value["requirements"] as? JsonArray ?: return null
        val rows = array.filterIsInstance<JsonObject>()
        return rows.takeIf { it.size == array.size && it.size <= 4096 && it.all { row -> row.text("id").isNotBlank() } && it.map { row -> row.text("id") }.distinct().size == it.size }
    }

    private fun state(row: JsonObject): TaskCriterionState? = when (row.text("acceptance_state").ifBlank { row.text("status") }) {
        "PASS", "PASSED", "RECOVERED" -> TaskCriterionState.PASS
        "FAIL", "FAILED" -> TaskCriterionState.FAIL
        "BLOCKED", "PREFLIGHT_REJECTED" -> TaskCriterionState.BLOCKED
        "NOT_TESTED", "UNTESTED" -> TaskCriterionState.NOT_TESTED
        else -> null
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull.orEmpty()
}
