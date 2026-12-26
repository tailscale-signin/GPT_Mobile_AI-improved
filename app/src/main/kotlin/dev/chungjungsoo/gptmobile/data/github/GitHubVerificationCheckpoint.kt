package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Native task identity survives a failed renderer; this projection never grants execution or proof. */
internal object GitHubVerificationCheckpoint {
    private const val INPUT_SCHEMA = "github.verification-input.v1"
    const val INPUT_KEY = "verification_input"

    fun prepare(report: JsonObject, contract: JsonObject?, binding: String, receipts: Map<String, JsonObject>): JsonObject {
        val accepted = contract?.takeIf {
            it["schema"] == JsonPrimitive("github.task-contract.v1") && it["binding"] == JsonPrimitive(binding)
        }
        val criteria = (accepted?.get("acceptance_criteria") as? JsonArray)?.takeIf { rows ->
            rows.isNotEmpty() && rows.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() }
        }
        val compiled = ((accepted?.get("acceptance_contract") as? JsonObject)?.get("criteria") as? JsonArray)
            .orEmpty().filterIsInstance<JsonObject>().associateBy { it.text("text") }
        val reportRequirements = report["requirements"] as? JsonArray
        val reportRows = reportRequirements.orEmpty().filterIsInstance<JsonObject>()
        val acceptedById = criteria.orEmpty().associate { value ->
            val text = (value as JsonPrimitive).content
            GitHubRequestCompletion.id(text) to text
        }
        val matching = acceptedById.mapValues { (id, text) ->
            // Conflicting duplicate identities cannot preserve a passing state.
            reportRows.singleOrNull { it.text("id") == id }?.takeIf { it.text("requirement") == text }
        }
        val missing = acceptedById.filterKeys { matching[it] == null }
        val malformed = reportRequirements == null || reportRows.size != reportRequirements.size
        val restored = if (criteria != null && (malformed || missing.isNotEmpty())) {
            val preserved = reportRows.filter { row -> row.text("id") !in acceptedById || matching[row.text("id")] === row }
            JsonArray(
                preserved + missing.map { (id, text) ->
                    buildJsonObject {
                        put("id", id)
                        put("requirement", text)
                        compiled[text]?.let { put("criterion_contract", it) }
                        put("status", "BLOCKED")
                        put("acceptance_state", "BLOCKED")
                        put("acceptance", "Verification did not establish this accepted requirement. Its original contract remains in force.")
                    }
                }
            )
        } else {
            null
        }
        val digest = accepted?.text("request_digest")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        // The checklist includes saved integration defaults while the accepted contract
        // retains the exact original bytes. Bind both only for this native projection.
        val integrationRequest = accepted?.text("requested_actions")?.takeIf {
            report["test_checklist"] is JsonObject && it.isNotBlank() && GitHubEvidenceBook.digest(it) == digest && GitHubTestChecklist.integration(it)
        }?.let { task ->
            GitHubRepresentativeScope.effectiveTask(GitHubIntegrationTestMode.effectiveTask(task, accepted), accepted)
        }?.let(GitHubEvidenceBook::digest)
        val eligible = receipts.filterValues {
            it["trusted"] == JsonPrimitive(true) && it["success"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false)
        }
        return JsonObject(
            report + buildJsonObject {
                put("binding", binding)
                digest?.let { put("request_digest", it) }
                if (restored != null) {
                    put("requirements", restored)
                    put(
                        "remaining_requirements",
                        JsonArray(
                            restored.filter { row ->
                                val value = row as JsonObject
                                value.text("acceptance_state").ifBlank { value.text("status") } !in setOf("PASS", "PASSED", "RECOVERED")
                            }
                        )
                    )
                    put("completion_verified", false)
                    put("accepted_criteria_restored", true)
                }
                put(
                    INPUT_KEY,
                    buildJsonObject {
                        put("schema", INPUT_SCHEMA)
                        put("binding", binding)
                        digest?.let { put("request_digest", it) }
                        integrationRequest?.let { put("integration_request_sha256", it) }
                        put("accepted_criteria_count", criteria?.size ?: 0)
                        criteria?.let { put("accepted_criteria_sha256", GitHubEvidenceBook.digest(it.toString())) }
                        put("eligible_receipt_count", eligible.size)
                        put("eligible_receipt_ids_sha256", GitHubEvidenceBook.digest(eligible.keys.sorted().joinToString("\n")))
                        put("scope", "Native retained contract and eligible receipts; not permission, freshness or task completion")
                    }
                )
            }
        )
    }

    /** A retained empty API result is useful proof; an empty receipt store is not. */
    fun canVerify(report: JsonObject): Boolean {
        val input = report[INPUT_KEY] as? JsonObject ?: return false
        return input["schema"] == JsonPrimitive(INPUT_SCHEMA) &&
            input.text("binding").isNotBlank() &&
            input["binding"] == report["binding"] &&
            input.text("request_digest").matches(Regex("[a-f0-9]{64}")) &&
            input["request_digest"] == report["request_digest"] &&
            input.text("accepted_criteria_sha256").matches(Regex("[a-f0-9]{64}")) &&
            input.text("eligible_receipt_ids_sha256").matches(Regex("[a-f0-9]{64}")) &&
            input.number("accepted_criteria_count")?.let { it > 0 } == true &&
            input.number("eligible_receipt_count")?.let { it > 0 } == true
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
}
