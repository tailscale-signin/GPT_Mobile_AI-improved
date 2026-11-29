package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Intent does not consume acquisition calls; observed work creates verification obligations. */
internal object GitHubProofObligations {
    private val revision = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private val pendingStates = setOf("queued", "in_progress", "waiting", "requested", "pending")

    fun observed(receipts: Map<String, JsonObject>): Boolean {
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty()) return true
        if (receipts.values.any { receipt ->
                if (receipt["trusted"] != JsonPrimitive(true) ||
                    receipt["repository_role"] == JsonPrimitive("READ_SOURCE")
                ) {
                    return@any false
                }
                val execution = receipt["execution"] as? JsonObject
                // An uncertain dispatched write retains its readback allowance. A
                // failed authorization/precheck or a source/index read creates none.
                if ((execution.number("unknown_mutations") ?: 0L) > 0L || (execution.number("accepted_mutations") ?: 0L) > 0L) return@any true
                // Immediate-commit proposals are classified as remote mutations
                // before approval. A durable resolution supersedes that intent.
                if (GitHubPendingApproval.resolution(receipt, receipts.values) != null) return@any false
                if (receipt["remote_mutation"] == JsonPrimitive(true) &&
                    receipt["dispatched"] == JsonPrimitive(true) &&
                    (receipt["success"] == JsonPrimitive(true) || GitHubExecutionLedger.receiptState(receipt) == GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME)
                ) {
                    return@any true
                }
                if (receipt["success"] != JsonPrimitive(true) || receipt["verification_eligible"] == JsonPrimitive(false)) return@any false
                if (GitHubIssueRemediation.publishedRevision(receipt) != null) return@any true
                val family = receipt.text("tool").githubOperationFamily()
                family in setOf("github_write", "github_commit", "github") &&
                    GitHubOperationOutcome.snapshot(receipt)["proposal_prepared"] == JsonPrimitive(true)
            }
        ) {
            return true
        }
        return pendingChecks(receipts.values)
    }

    /** A later terminal observation replaces its run/job/check; old revisions cannot restart a reserve. */
    private fun pendingChecks(receipts: Collection<JsonObject>): Boolean {
        val eligible = receipts.filter { receipt ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        fun scope(receipt: JsonObject) = listOf(receipt.text("binding"), receipt.text("repository"))
        val heads = eligible.mapNotNull { receipt -> receipt.text("source_head_sha").takeIf(revision::matches)?.let { scope(receipt) to it } }.toMap()
        val pending = linkedMapOf<List<String>, Boolean>()
        eligible.forEach { receipt ->
            val family = receipt.text("tool").githubOperationFamily()
            if (family !in setOf("github_ci", "github_watch_checks", "github_context")) return@forEach
            val args = receipt["arguments"] as? JsonObject ?: return@forEach
            if (family == "github_context" && args.text("action") != "checks") return@forEach
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@forEach
            val expected = receipt.text("source_head_sha").takeIf(revision::matches) ?: return@forEach
            if (!expected.equals(heads[scope(receipt)], true)) return@forEach
            val revisions = listOfNotNull(root["head_sha"], root["commit_sha"], args["head_sha"], args["expected_head_sha"])
            if (revisions.any { (it as? JsonPrimitive)?.contentOrNull?.equals(expected, true) != true }) return@forEach
            val checkRoots = listOfNotNull(root, root["checks"] as? JsonObject, root["check_details"] as? JsonObject)
            val rootKind = when {
                family != "github_ci" -> "check_runs"
                args.text("action") in setOf("job", "jobs") -> "jobs"
                else -> "workflow_runs"
            }
            checkRoots.forEach { value ->
                val rows = listOf(rootKind to value) + listOf("workflow_runs", "jobs", "check_runs").flatMap { field ->
                    (value[field] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { field to it }
                }
                rows.forEach rowLoop@{ (kind, row) ->
                    val id = row.number("id") ?: row.number("run_id") ?: row.number("job_id") ?: return@rowLoop
                    if (id <= 0L || !(row.text("head_sha").ifBlank { expected }).equals(expected, true)) return@rowLoop
                    val status = row.text("status")
                    if (status !in pendingStates && status != "completed") return@rowLoop
                    pending[scope(receipt) + listOf(expected.lowercase(), kind, id.toString())] = status in pendingStates
                }
            }
        }
        return pending.values.any { it }
    }

    private fun JsonObject?.number(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
