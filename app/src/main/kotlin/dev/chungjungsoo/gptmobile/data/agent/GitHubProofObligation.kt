package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceContract
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceWork
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Compact planning context compiled from one accepted criterion, never a completion or execution grant. */
internal object GitHubProofObligation {
    fun from(row: JsonObject, stage: String): JsonObject = buildJsonObject {
        val contract = row["criterion_contract"] as? JsonObject
        val producerName = if (stage == "ACCEPTANCE_GAP") {
            GitHubAcceptanceWork.pendingProducer(row)
        } else {
            (contract?.get("evidence_producer") as? JsonPrimitive)?.content
        }
        val producer = GitHubAcceptanceContract.Producer.entries.singleOrNull { it.name == producerName }
        val dependencies = (row["pending_dependencies"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().map { it.content }.distinct()
        put("schema", "github.proof-obligation.v1")
        put("criterion_digest", GitHubEvidenceBook.digest((row["id"] as? JsonPrimitive)?.content.orEmpty()))
        put("stage", stage.substringBefore(':').take(64))
        put("pending_prerequisite_count", dependencies.size)
        put("pending_prerequisite_digests", JsonArray(dependencies.take(64).map { JsonPrimitive(GitHubEvidenceBook.digest(it)) }))
        put("prerequisites_truncated", dependencies.size > 64)
        producer?.let {
            put("evidence_producer", it.name)
            put("expected_subject", it.subject)
            it.predicate?.let { predicate -> put("verification_predicate", predicate) }
            put("required_observation_types", JsonArray(it.observations.map(::JsonPrimitive)))
        }
        put("interpretation_required", producer == null || producer.predicate == null)
        put("authorization_source", "CURRENT_ACCEPTED_TASK_AND_DISPATCH_POLICY")
        put("completion_authority", false)
    }
}
