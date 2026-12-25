package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Projects the existing verifier's accepted criteria onto the exact approved design revision. */
internal object GitHubDesignVerification {
    private const val PREFIX = "Implement design criterion "
    private val marker = Regex("Implement design criterion ([a-f0-9]{64}) — .+")
    private val tracking = Regex("Design tracking: [0-9]+:[a-f0-9]{64}:[A-Za-z0-9_-]{1,64}")

    fun isCriterion(text: String): Boolean = marker.matches(text)

    fun criteria(design: GitHubDesign, feature: GitHubDesignFeature): List<String> =
        feature.acceptance.mapIndexedNotNull { index, text ->
            val clean = text.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            val id = GitHubEvidenceBook.digest("${design.id}: ${design.revision}: ${feature.id}:$index:$clean")
            "$PREFIX$id — $clean"
        }

    /** Only the accepted user request and the run-owned verifier ledger can establish a match. */
    fun project(report: JsonObject, runId: String, request: String?): List<String> {
        if (request == null ||
            !request.startsWith("Implement the selected GitHub design features") ||
            request.lineSequence().lastOrNull()?.let(tracking::matches) != true ||
            report["response_delivered"] != JsonPrimitive(true) ||
            report["evidence_retention_complete"] != JsonPrimitive(true) ||
            (report["verdict_evidence_provenance"] as? JsonObject)?.get("run_id") != JsonPrimitive(runId) ||
            GitHubExecutionLedger.hasPrimaryFailure(report)
        ) {
            return emptyList()
        }
        val execution = report["execution_ledger"] as? JsonObject ?: return emptyList()
        if (execution["unresolved_remote_outcomes"] != JsonPrimitive(0)) return emptyList()
        val approved = request.lineSequence().filter { it.startsWith("- $PREFIX") }
            .map { it.removePrefix("- ") }.filter { marker.matches(it) }.toSet()
        if (approved.isEmpty()) return emptyList()
        val ledger = report["acceptance_ledger"] as? JsonObject ?: return emptyList()
        return (ledger["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
            val criterion = (row["criterion"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val receipts = row["receipt_ids"] as? JsonArray ?: return@mapNotNull null
            val contract = row["criterion_contract"] as? JsonObject ?: return@mapNotNull null
            val obligations = (row["proof_obligations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val phases = obligations.mapNotNull { (it["phase"] as? JsonPrimitive)?.contentOrNull }.toSet()
            if (criterion !in approved ||
                row["required"] != JsonPrimitive(true) ||
                row["state"] != JsonPrimitive("PASS") ||
                receipts.isEmpty() ||
                receipts.any { (it as? JsonPrimitive)?.contentOrNull.isNullOrBlank() } ||
                contract["text"] != JsonPrimitive(criterion) ||
                contract["evidence_producer"] != JsonPrimitive("REVISION_AND_TESTS") ||
                !phases.containsAll(setOf("CHANGE", "VALIDATION")) ||
                obligations.any { it["acceptance_state"] != JsonPrimitive("PASS") || (it["receipt_ids"] as? JsonArray).isNullOrEmpty() }
            ) {
                return@mapNotNull null
            }
            marker.matchEntire(criterion)?.groupValues?.get(1)
        }.distinct().take(500)
    }

    fun verifiedFeatures(design: GitHubDesign, proof: Set<String>): Set<String> =
        design.features.filter { feature ->
            val expected = criteria(design, feature)
            expected.isNotEmpty() && expected.all { line -> marker.matchEntire(line)?.groupValues?.get(1)?.let { it in proof } == true }
        }.map { it.id }.toSet()

    /** Read only an owner- and response-bound protected acceptance receipt. */
    fun read(value: JsonObject?, runId: String, fence: Long, chatId: Int, messageId: Int, response: String): Set<String> {
        val assessment = GitHubRunAcceptance.assess(value, runId, fence, chatId, messageId, response) ?: return emptySet()
        if (value == null ||
            !assessment.diagnosticsComplete ||
            assessment.verification !in setOf("VERIFIED", "PARTIAL") ||
            value["response_delivered"] != JsonPrimitive(true) ||
            value["response_sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(response)) ||
            value["diagnostics_complete"] != JsonPrimitive(true) ||
            value["unresolved_remote_outcomes"] != JsonPrimitive(0) ||
            value["verification"] !in listOf(JsonPrimitive("VERIFIED"), JsonPrimitive("PARTIAL"))
        ) {
            return emptySet()
        }
        return (value["design_criterion_proofs"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { hash -> hash.matches(Regex("[a-f0-9]{64}")) } }.toSet()
    }
}
