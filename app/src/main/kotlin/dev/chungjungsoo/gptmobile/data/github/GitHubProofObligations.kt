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

    /** taskSourceBinding must be derived by the native accepted-task resolver from these receipts. */
    fun observed(receipts: Map<String, JsonObject>, taskSourceBinding: JsonObject? = null): Boolean {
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
        return pendingChecks(receipts, taskSourceBinding)
    }

    /** A later terminal observation replaces its run/job/check; old revisions cannot restart a reserve. */
    private fun pendingChecks(receipts: Map<String, JsonObject>, taskSourceBinding: JsonObject?): Boolean {
        val eligible = receipts.filterValues { receipt ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        fun namespace(receipt: JsonObject) = listOf(receipt.text("binding"), receipt.text("repository").lowercase(java.util.Locale.ROOT), receipt.text("tool").substringAfter("__", ""))
        fun scope(receipt: JsonObject, branch: String = receipt.text("branch")) = namespace(receipt) + branch
        val source = taskSourceBinding?.takeIf { source ->
            if (source["schema"] != JsonPrimitive("github.task-source-binding.v1") ||
                source["selector"] != JsonPrimitive("LATEST_OPEN_PR") ||
                source["authorization_source"] != JsonPrimitive("CURRENT_ACCEPTED_TASK_AND_DISPATCH_POLICY") ||
                source["changes_saved_workspace"] != JsonPrimitive(false) ||
                !revision.matches(source.text("head_sha")) ||
                source.text("branch").isBlank()
            ) {
                return@takeIf false
            }
            val anchor = eligible[source.text("head_observation_receipt_id")] ?: return@takeIf false
            if (anchor.text("binding").isBlank() ||
                anchor["binding"] != source["binding"] ||
                !anchor.text("repository").equals(source.text("repository"), true) ||
                anchor.text("tool").substringAfter("__", "") != source.text("tool_connection") ||
                anchor["shared_result"] == JsonPrimitive(true) ||
                anchor["source_observation_receipt_id"] != null
            ) {
                return@takeIf false
            }
            val arguments = anchor["arguments"] as? JsonObject ?: return@takeIf false
            val pull = GitHubInventoryObservation.planningRoot(anchor)?.get("pull_request") as? JsonObject
            val head = pull?.get("head") as? JsonObject
            val metadata = anchor.text("tool").githubOperationFamily() == "github_pr" &&
                arguments["action"] == JsonPrimitive("context") &&
                arguments["pull_number"] == source["pull_number"] &&
                pull?.get("number") == source["pull_number"] &&
                head?.get("ref") == source["branch"] &&
                (head?.get("repo") as? JsonObject)?.text("full_name").orEmpty().equals(source.text("repository"), true) &&
                head?.text("sha").orEmpty().equals(source.text("head_sha"), true)
            val publication = arguments["branch"] == source["branch"] && GitHubIssueRemediation.publishedRevision(anchor)?.equals(source.text("head_sha"), true) == true
            metadata || publication
        }
        val sourceAnchor = source?.text("head_observation_receipt_id")?.let(eligible::get)
        // Reuse the evidence book's native head-observation classification. A
        // captured source SHA (including the comparison base) is not a branch
        // transition, and a cached alias cannot retire a live proof obligation.
        val heads = linkedMapOf<List<String>, String>()
        eligible.forEach { (id, receipt) ->
            if (receipt["head_observation"] == JsonPrimitive(true) && receipt["shared_result"] != JsonPrimitive(true) && receipt["source_observation_receipt_id"] == null) {
                receipt.text("source_head_sha").takeIf(revision::matches)?.let { heads[scope(receipt)] = it }
            }
            // A PR context does not change the saved workspace branch. Insert
            // its independently resolved head at the original observation time;
            // a later real transition on that PR branch still supersedes it.
            if (source != null && id == source.text("head_observation_receipt_id")) heads[scope(receipt, source.text("branch"))] = source.text("head_sha")
        }
        val pending = linkedMapOf<List<String>, Boolean>()
        eligible.values.forEach { receipt ->
            val family = receipt.text("tool").githubOperationFamily()
            if (family !in setOf("github_ci", "github_watch_checks", "github_context")) return@forEach
            val args = receipt["arguments"] as? JsonObject ?: return@forEach
            if (family == "github_context" && args.text("action") != "checks") return@forEach
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@forEach
            val expected = receipt.text("source_head_sha").takeIf(revision::matches) ?: return@forEach
            val checkScope = if (source != null &&
                sourceAnchor != null &&
                namespace(receipt) == namespace(sourceAnchor) &&
                expected.equals(source.text("head_sha"), true) &&
                args.keys.none { it in setOf("ref", "branch") }
            ) {
                scope(receipt, source.text("branch"))
            } else {
                scope(receipt)
            }
            if (heads[checkScope]?.let { !expected.equals(it, true) } == true) return@forEach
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
                    pending[checkScope + listOf(expected.lowercase(), kind, id.toString())] = status in pendingStates
                }
            }
        }
        return pending.values.any { it }
    }

    private fun JsonObject?.number(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
