package dev.chungjungsoo.gptmobile.data.delegation

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
enum class DelegationOutputSchema { BOUNDED_TEXT, EVIDENCE_CLAIMS }

@Serializable
enum class DelegationStoppingCondition { DELIVERABLE_OR_LIMIT, CITED_DELIVERABLE_OR_LIMIT }

/** A deliverable contract narrows existing read-only admission; it never grants a tool or source. */
@Serializable
data class DelegationStepContract(
    val scope: List<String> = emptyList(),
    val evidenceInputs: List<String> = emptyList(),
    val outputSchema: DelegationOutputSchema = DelegationOutputSchema.BOUNDED_TEXT,
    val stoppingCondition: DelegationStoppingCondition = DelegationStoppingCondition.DELIVERABLE_OR_LIMIT,
    val maximumDurationSeconds: Int = 60
) {
    fun validate() {
        require(scope.size <= 32 && scope.distinct().size == scope.size && scope.all { it.isNotBlank() && it.length <= 240 }) { "Invalid worker scope" }
        require(evidenceInputs.size <= 64 && evidenceInputs.distinct().size == evidenceInputs.size && evidenceInputs.all { it.matches(Regex("[A-Za-z][A-Za-z0-9_.:-]{0,127}")) }) { "Invalid worker evidence inputs" }
        require(maximumDurationSeconds in 1..300) { "Worker duration must be 1–300 seconds" }
        require(stoppingCondition != DelegationStoppingCondition.CITED_DELIVERABLE_OR_LIMIT || outputSchema == DelegationOutputSchema.EVIDENCE_CLAIMS) { "Cited completion requires the evidence-claims schema" }
    }

    fun prompt(): String = buildString {
        appendLine("Complete only this subtask within its declared scope. Stop after its deliverable or when its time/call allowance is exhausted. Identify missing evidence and uncertainty. The primary composer owns final acceptance.")
        appendLine(Json.encodeToString(this@DelegationStepContract))
        if (outputSchema == DelegationOutputSchema.EVIDENCE_CLAIMS) {
            append("Return exactly JSON: {\"findings\":\"brief result\",\"claims\":[{\"id\":\"claim-id\",\"claim\":\"specific assertion\",\"supportingEvidenceIds\":[\"observed source ID\"],\"opposingEvidenceIds\":[]}],\"limitations\":[\"unresolved issue\"]}. Cite only supplied or actually acquired evidence IDs. Preserve opposing evidence; a majority of workers is not proof.")
        }
    }

    /** Reference validation records disagreement without granting factual or terminal authority. */
    fun accept(output: String, observedEvidenceIds: Set<String>): String {
        validate()
        require(output.isNotBlank() && output.length <= 32768) { "Worker output exceeds its bounded deliverable" }
        require(observedEvidenceIds.containsAll(evidenceInputs)) { "Required worker evidence is unavailable" }
        if (outputSchema == DelegationOutputSchema.BOUNDED_TEXT) return output
        val result = Json.decodeFromString(DelegationClaimOutput.serializer(), output)
        require(result.findings.isNotBlank() && result.findings.length <= 8000 && result.claims.size in 1..12) { "Return bounded findings and 1–12 claims" }
        require(result.claims.map { it.id }.distinct().size == result.claims.size) { "Duplicate claim identity" }
        require(result.limitations.size <= 16 && result.limitations.all { it.isNotBlank() && it.length <= 500 }) { "Invalid worker limitations" }
        val claims = result.claims.map { claim ->
            require(claim.id.matches(Regex("[A-Za-z0-9_-]{1,64}")) && claim.claim.isNotBlank() && claim.claim.length <= 1000) { "Invalid worker claim" }
            for (references in listOf(claim.supportingEvidenceIds, claim.opposingEvidenceIds)) {
                require(references.size <= 16 && references.distinct().size == references.size && observedEvidenceIds.containsAll(references)) { "Worker claim cites unavailable evidence" }
            }
            if (stoppingCondition == DelegationStoppingCondition.CITED_DELIVERABLE_OR_LIMIT) {
                require(claim.supportingEvidenceIds.isNotEmpty() || claim.opposingEvidenceIds.isNotEmpty()) { "A cited deliverable requires observed evidence for every claim" }
            }
            buildJsonObject {
                put("id", claim.id)
                put("claim", claim.claim)
                put("supporting_evidence_ids", JsonArray(claim.supportingEvidenceIds.map(::JsonPrimitive)))
                put("opposing_evidence_ids", JsonArray(claim.opposingEvidenceIds.map(::JsonPrimitive)))
                put(
                    "state",
                    when {
                        claim.opposingEvidenceIds.isNotEmpty() -> "CONTESTED"
                        claim.supportingEvidenceIds.isNotEmpty() -> "SUPPORT_REPORTED"
                        else -> "UNVERIFIED"
                    }
                )
            }
        }
        return buildJsonObject {
            put("schema", "delegation.claims.v1")
            put("findings", result.findings)
            put("claims", JsonArray(claims))
            put("limitations", JsonArray(result.limitations.map(::JsonPrimitive)))
            put("authority", "ADVISORY_REFERENCES_ONLY")
            put("completion_authority", false)
            put("unresolved_disagreement", claims.any { it["state"] == JsonPrimitive("CONTESTED") })
        }.toString()
    }
}

@Serializable
private data class DelegationClaimOutput(val findings: String, val claims: List<DelegationClaim>, val limitations: List<String> = emptyList())

@Serializable
private data class DelegationClaim(
    val id: String,
    val claim: String,
    val supportingEvidenceIds: List<String> = emptyList(),
    val opposingEvidenceIds: List<String> = emptyList()
)
