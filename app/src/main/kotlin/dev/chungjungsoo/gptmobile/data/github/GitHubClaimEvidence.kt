package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Evidence classes describe proof, never a model's self-assessment or an execution grant. */
internal object GitHubClaimEvidence {
    private val executedAssertion = Regex("(?i)\\b(?:(?:tests?|checks?|build|validation)\\s+(?:(?:have|has)\\s+)?(?:passed|succeeded)|(?:fixed|patched|implemented|merged|published|deployed)\\s+(?:the|this|all)|(?:code|bug|issue|repair|change)\\s+(?:(?:has|have)\\s+been|was|is|were)\\s+(?:fixed|implemented|merged|published|deployed))\\b")

    fun assertsExecution(text: String) = executedAssertion.containsMatchIn(text)

    fun ciObservation(claim: JsonObject, receipts: Map<String, JsonObject>): Boolean {
        val row = receipts[claim.text("receipt_id")] ?: return false
        val args = row["arguments"] as? JsonObject ?: return false
        return row.text("tool").githubOperationFamily() == "github_ci" &&
            GitHubVerificationCatalog.receiptKind(row, receipts) in setOf(GitHubVerificationCatalog.Kind.CI_RUN, GitHubVerificationCatalog.Kind.CI_JOBS, GitHubVerificationCatalog.Kind.CI_LOG) ||
            row.text("tool").githubOperationFamily() in setOf("github_ci", "github_context") &&
            args.text("action") in setOf("checks", "status")
    }

    fun sourceCorrectness(sources: List<JsonObject>, receipts: Map<String, JsonObject>): Boolean = sources.any { source ->
        val receipt = receipts[source.text("receipt_id")] ?: return@any false
        GitHubEvidenceExcerpts.collect(receipt).containsKey(source.text("pointer")) && receipt.text("tool").githubOperationFamily() in setOf("github_read", "github_pr")
    }

    fun executedRepair(answer: JsonObject, claimIndex: Int, receipts: Map<String, JsonObject>): Boolean {
        val mapping = answer["requirement_claims"] as? JsonObject ?: return false
        val acceptance = answer["acceptance"] as? JsonObject ?: return false
        return mapping.any { (id, indexes) ->
            (indexes as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.intOrNull == claimIndex } &&
                (acceptance[id] as? JsonObject)?.let {
                    GitHubRequestCompletion.engineeringAcceptance(it, receipts).state == GitHubAcceptanceLedger.State.PASS
                } == true
        }
    }

    fun type(kind: String, claim: JsonObject, receipts: Map<String, JsonObject>): String = when (kind) {
        "ci_observation" -> "CI_OBSERVATION"
        "hypothesis" -> "DIAGNOSIS_HYPOTHESIS"
        "recommendation" -> "RECOMMENDATION"
        "source_correctness" -> "SOURCE_CORRECTNESS_REVIEW"
        "executed_repair" -> "EXECUTED_REPAIR"
        "fact" -> if (ciObservation(claim, receipts)) "CI_OBSERVATION" else "OBSERVATION"
        "excerpt" -> "SOURCE_OBSERVATION"
        "inferred" -> "HYPOTHESIS"
        else -> kind.uppercase(java.util.Locale.ROOT)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
