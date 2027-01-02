package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Read-only planning view over the accepted ledger. Tool families are discovery hints. */
internal object GitHubAcceptanceWork {
    data class Step(val action: String, val tools: List<String> = emptyList())

    /** Retire acquisition only for a consistent native verdict over the complete accepted ledger. */
    fun verifiedComplete(report: JsonObject?): Boolean {
        if (report?.get("completion_verified") != JsonPrimitive(true)) return false
        return completedAcceptance(report)
    }

    private fun completedAcceptance(report: JsonObject): Boolean {
        val ledger = report["acceptance_ledger"] as? JsonObject ?: return false
        if (ledger["completion_verified"] != JsonPrimitive(true)) return false
        val rows = ledger["requirements"] as? JsonArray ?: return false
        val criteria = rows.filterIsInstance<JsonObject>()
        if (criteria.none { it["required"] != JsonPrimitive(false) } ||
            criteria.size != rows.size ||
            criteria.any { (it["id"] as? JsonPrimitive)?.isString != true || it.text("id").isBlank() } ||
            criteria.map { it.text("id") }.distinct().size != criteria.size
        ) {
            return false
        }
        return criteria.filter { it["required"] != JsonPrimitive(false) }.all { it["state"] == JsonPrimitive("PASS") }
    }

    /** Verified work can need an output repair without reopening completed external operations. */
    fun outputValidationPending(report: JsonObject): Boolean {
        if (report["completion_verified"] != JsonPrimitive(false) ||
            report["work_completion_verified"] != JsonPrimitive(true) ||
            report["task_outcome"] != JsonPrimitive("PARTIAL") ||
            !completedAcceptance(report)
        ) {
            return false
        }
        val output = report["final_output"] as? JsonObject ?: return false
        val ledger = report["acceptance_ledger"] as JsonObject
        val binding = (report["binding"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: return false
        val request = (report["request_digest"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return false
        val failure = output.text("failure_code").takeIf { it.startsWith("FINAL_OUTPUT_") } ?: return false
        if (output["schema"] != JsonPrimitive("github.final-output.v1") ||
            ledger["schema"] != JsonPrimitive("github.acceptance-ledger.v1") ||
            output["status"] != JsonPrimitive("UNRESOLVED") ||
            output.text("kind") !in setOf("EXACT_FIELD", "JSON_OBJECT", "MARKDOWN_TABLE", "CONSTRAINED_PROSE", "UNRESOLVED") ||
            !output.text("verified_report_sha256").matches(Regex("[a-f0-9]{64}")) ||
            output["binding"] != JsonPrimitive(binding) ||
            output["accepted_request_sha256"] != JsonPrimitive(request) ||
            ledger["request_digest"] != JsonPrimitive(request) ||
            report["verification_failure"] != JsonPrimitive(failure)
        ) {
            return false
        }
        val execution = report["execution_ledger"] as? JsonObject ?: return false
        if (execution["schema"] != JsonPrimitive("github.execution-ledger.v1") ||
            execution.text("recovery") !in setOf("NONE", "DELIVER_VERIFIED_RESPONSE", "RESUME_UNFINISHED_WORK", "RESUME_VERIFICATION") ||
            (execution["unresolved_remote_outcomes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull != 0 ||
            listOf(report, execution).any {
                it["evidence_retention_complete"] == JsonPrimitive(false) ||
                    it["user_input_required"] == JsonPrimitive(true) ||
                    (it["pending_approvals"] as? JsonArray).orEmpty().isNotEmpty()
            }
        ) {
            return false
        }
        val rows = (ledger.getValue("requirements") as JsonArray).filterIsInstance<JsonObject>().filter { it["required"] != JsonPrimitive(false) }
        if (rows.isEmpty() ||
            rows.any {
                it.text("evaluation_state") == "INVALIDATED" ||
                    it.text("invalidation_reason").isNotBlank() ||
                    it.text("acceptance_mismatch") == "UNRESOLVED_USER_DECISION" ||
                    it["waiting_for_approval"] == JsonPrimitive(true) ||
                    (it["readiness"] as? JsonObject)?.text("authorization") in setOf("DENIED", "NOT_AUTHORIZED", "REVALIDATION_REQUIRED")
            }
        ) {
            return false
        }
        val head = output.text("source_head_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return false
        val epoch = (output["verification_epoch"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 } ?: return false
        if (report["current_head_sha"]?.let { it != JsonPrimitive(head) } == true ||
            report["verification_epoch"]?.let { it != JsonPrimitive(epoch) } == true
        ) {
            return false
        }
        val linked = rows.flatMap { (it["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().filter { receipt -> receipt.isString }.map { receipt -> receipt.content } }.toSet()
        val revisions = ledger["revision_evidence"] as? JsonObject ?: return false
        if (revisions["schema"] != JsonPrimitive("github.revision-evidence.v1")) return false
        val observations = (revisions["receipts"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (observations.any { (it["epoch"] as? JsonPrimitive)?.takeUnless { value -> value.isString }?.longOrNull?.let { observed -> observed > epoch } == true }) return false
        // The marker belongs to this completed proof and current source epoch;
        // an unrelated or stale eligible receipt cannot close acquisition.
        return observations.any {
            it.text("receipt_id") in linked &&
                it["source_head_sha"] == JsonPrimitive(head) &&
                it["epoch"] == JsonPrimitive(epoch) &&
                it["success"] == JsonPrimitive(true) &&
                it["verification_eligible"] == JsonPrimitive(true)
        }
    }

    /** An absent inventory is legacy/unknown; a present damaged inventory cannot schedule work. */
    fun inventoryMalformed(report: JsonObject?): Boolean {
        if (report == null) return false
        val source = if ("acceptance_ledger" in report) {
            val ledger = report["acceptance_ledger"] as? JsonObject ?: return true
            ledger["requirements"] ?: return true
        } else {
            report["requirements"] ?: report["remaining_requirements"] ?: return false
        }
        val rows = source as? JsonArray ?: return true
        val seen = mutableSetOf<String>()
        return rows.any { value ->
            val row = value as? JsonObject ?: return@any true
            val id = (row["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                ?: return@any true
            !seen.add(id)
        }
    }

    fun outstanding(report: JsonObject?): List<JsonObject> {
        if (inventoryMalformed(report)) return emptyList()
        // A present canonical ledger owns the work inventory. A malformed or
        // incomplete ledger must not silently revive stale projected criteria.
        val rows = if (report != null && "acceptance_ledger" in report) {
            val ledger = report["acceptance_ledger"] as? JsonObject ?: return emptyList()
            ledger["requirements"] as? JsonArray ?: return emptyList()
        } else {
            (report?.get("requirements") ?: report?.get("remaining_requirements")) as? JsonArray
        }
        return rows.orEmpty().filterIsInstance<JsonObject>().filter {
            it["required"] != JsonPrimitive(false) &&
                it.text("state").ifBlank { it.text("acceptance_state").ifBlank { it.text("status") } } !in setOf("PASS", "PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED")
        }.sortedWith(
            compareBy<JsonObject> { deferred(it) }
                .thenBy { it.text("progress_state") in setOf("BLOCKED", "FAILED") }
        )
    }

    data class RecoveryPlan(val criteria: List<JsonObject>, val selected: JsonObject?, val linkedReceipts: Set<String>)

    /** Keep the active criterion and its prerequisites available even when the prompt is compacted. */
    fun recoveryPlan(report: JsonObject?): RecoveryPlan {
        val rows = outstanding(report)
        val decision = GitHubNextActionPolicy.activeDecision(report)
        val selected = decision?.takeIf { it.text("action") in setOf("ACQUIRE", "REUSE_EVIDENCE") }
            ?.let { GitHubNextActionPolicy.selectedCriterion(rows, it) }
            ?.takeUnless { deferred(it) || proofDeferred(it) }
            ?: return RecoveryPlan(rows, null, emptySet())
        val ordered = listOf(selected) + rows.filterNot { it === selected }
        return RecoveryPlan(ordered, selected, replayReceiptIds(report))
    }

    /** Rehydrate proof for actionable criteria and their prerequisites, including already-passed prerequisites. */
    fun replayReceiptIds(report: JsonObject?): Set<String> {
        if (report == null || inventoryMalformed(report)) return emptySet()
        // Older saved verdicts carry the same criterion rows directly on the report.
        // A present ledger is authoritative even when damaged or empty.
        val source = if ("acceptance_ledger" in report) report["acceptance_ledger"] as? JsonObject ?: return emptySet() else report
        val all = (source["requirements"] ?: source["remaining_requirements"]) as? JsonArray ?: return emptySet()
        val rows = all.filterIsInstance<JsonObject>().groupBy { it.text("id") }.mapNotNull { (id, candidates) ->
            candidates.singleOrNull()?.let { id to it }
        }.toMap()
        val outstanding = outstanding(report).mapNotNull { rows[it.text("id")] }
        val decision = (report["next_action_decision"] as? JsonObject)?.takeIf {
            it["schema"] == JsonPrimitive("github.next-action.v1") &&
                it["mode"] == JsonPrimitive("ACTIVE") &&
                it.text("action") in setOf("ACQUIRE", "REUSE_EVIDENCE")
        }
        val selected = decision?.text("criterion_digest")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { digest ->
            outstanding.singleOrNull { GitHubEvidenceBook.digest(it.text("id")) == digest }
        }
        // Only the native active decision narrows priority. Unknown or restored
        // legacy decisions retain the conservative complete outstanding view.
        // Source receipts remain in durable storage; this only sizes the replay.
        val pending = ArrayDeque(selected?.let(::listOf) ?: outstanding)
        val visited = mutableSetOf<String>()
        val receipts = linkedSetOf<String>()
        while (pending.isNotEmpty()) {
            val row = pending.removeFirst()
            val id = row.text("id")
            if (id.isBlank() || !visited.add(id) || row["required"] == JsonPrimitive(false) || gated(row)) continue
            (row["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().forEach { receipts += it.content }
            (row["proof_obligations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { proof ->
                (proof["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().forEach { receipts += it.content }
            }
            val contract = row["criterion_contract"] as? JsonObject
            for (dependencies in listOf(row["pending_dependencies"], contract?.get("depends_on"))) {
                (dependencies as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().forEach { rows[it.content]?.let(pending::addLast) }
            }
        }
        return receipts
    }

    private fun gated(row: JsonObject): Boolean = row.text("acceptance_mismatch") == "UNRESOLVED_USER_DECISION" ||
        row.text("blocker_code") in setOf("AUTHORIZATION_REQUIRED", "USER_DECISION_REQUIRED", "APPROVAL_REQUIRED", "USER_INPUT_REQUIRED", "OUT_OF_SCOPE", "REPOSITORY_SCOPE_EXCLUDED", "FIXTURE_APPROVAL_STATE_UNKNOWN", "FIXTURE_APPROVAL_MODE_REQUIRED") ||
        row["waiting_for_approval"] == JsonPrimitive(true) ||
        (row["readiness"] as? JsonObject)?.text("authorization") in setOf("DENIED", "NOT_AUTHORIZED", "REVALIDATION_REQUIRED")

    fun deferred(row: JsonObject): Boolean = gated(row) || (row["pending_dependencies"] as? JsonArray).orEmpty().isNotEmpty()

    private fun invalidated(row: JsonObject): Boolean =
        row.text("evaluation_state") == "INVALIDATED" || row.text("invalidation_reason").isNotBlank()

    /** Only a missing mapping can justify reuse; rejected evidence needs a different observation. */
    fun reuseLinkedEvidence(row: JsonObject): Boolean =
        !invalidated(row) &&
            !deferred(row) &&
            !proofDeferred(row) &&
            ((row["eligible_receipt_count"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 &&
            (row.text("acceptance_mismatch") in setOf("NO_MATCHING_CLAIMS", "ACCEPTANCE_MAPPING_REQUIRED") || missingOperationLink(row))

    private fun missingOperationLink(row: JsonObject): Boolean {
        if (row.text("acceptance_mismatch") != "SUBORDINATE_PROOF_REQUIRED" ||
            row.text("blocker_code") !in setOf("", "MATCHING_EVIDENCE_MISSING") ||
            row.text("state").ifBlank { row.text("acceptance_state") } != "NOT_TESTED" ||
            row["excluded_receipt_count"] != JsonPrimitive(0)
        ) {
            return false
        }
        val proof = nextProof(row) ?: return false
        return proof.text("phase") == "ACCEPTED_CONDITIONS" &&
            proof.text("evidence_producer") == "REQUEST_SPECIFIC" &&
            proof.text("acceptance_state") == "NOT_TESTED" &&
            proof["conditional"] == JsonPrimitive(false) &&
            proof["execution_authority"] == JsonPrimitive(false) &&
            GitHubOperationAcceptance.supports(proof.text("text"))
    }

    fun rejectedLinkedEvidence(row: JsonObject): Boolean =
        invalidated(row) || row.text("acceptance_mismatch") in setOf("UNSUPPORTED_CLAIMS", "LINKED_RECEIPT_INELIGIBLE")

    /** A generic blocker can name a missing observation only for a known read-only producer. */
    private fun missingReadObservation(row: JsonObject): Boolean =
        !invalidated(row) &&
            row.text("acceptance_evaluator_branch") == "INFORMATIONAL_CLAIMS" &&
            row.text("acceptance_mismatch") == "NO_MATCHING_CLAIMS" &&
            row["eligible_receipt_count"] == JsonPrimitive(0) &&
            row.text("blocker_code") in setOf("", "REQUIRED_OPERATION_BLOCKED") &&
            (row["criterion_contract"] as? JsonObject)?.text("evidence_producer") in setOf("VALIDATION_JOBS", "SOURCE_OBSERVATION", "DEFECT_ANALYSIS") &&
            row["proof_obligations"].let { it == null || it is JsonArray && it.isEmpty() }

    // Some informational claims cite real observations that do not prove the
    // statement. Allow a different authorized read, never reuse of that proof.
    private fun unsupportedReadObservation(row: JsonObject): Boolean =
        !invalidated(row) &&
            row.text("state").ifBlank { row.text("acceptance_state") } == "BLOCKED" &&
            row.text("blocker_code") == "REQUIRED_OPERATION_BLOCKED" &&
            row.text("acceptance_evaluator_branch") == "INFORMATIONAL_CLAIMS" &&
            row.text("acceptance_mismatch") == "UNSUPPORTED_CLAIMS" &&
            row.text("receipt_count_scope") == "LINKED_CRITERION_EVIDENCE" &&
            ((row["eligible_receipt_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0) > 0 &&
            row["excluded_receipt_count"] == JsonPrimitive(0) &&
            (row["criterion_contract"] as? JsonObject)?.text("evidence_producer") in setOf("SOURCE_OBSERVATION", "DEFECT_ANALYSIS", "VALIDATION_JOBS") &&
            row["proof_obligations"].let { it == null || it is JsonArray && it.isEmpty() }

    /** A parent with an unresolved child decision cannot select a read on the child's behalf. */
    fun proofDeferred(row: JsonObject): Boolean = nextProof(row)?.let(::deferred) == true

    /** BLOCKED can mean a missing proof, rather than an execution or authorization failure. */
    fun recoverableProofGap(row: JsonObject): Boolean =
        !deferred(row) &&
            !proofDeferred(row) &&
            (row.text("blocker_code").isBlank() || missingReadObservation(row) || unsupportedReadObservation(row)) &&
            row.text("acceptance_mismatch") in setOf(
                "NO_MATCHING_CLAIMS",
                "UNSUPPORTED_CLAIMS",
                "LINKED_RECEIPT_INELIGIBLE",
                "PINNED_SOURCE_ASSESSMENT_REQUIRED",
                "ACCEPTANCE_EVIDENCE_MISSING",
                "MATCHING_OBSERVATION_INCOMPLETE",
                "SUBORDINATE_PROOF_REQUIRED",
                "COMPARISON_REQUIRED"
            )

    /** Select a proof for an already read-only continuation. This does not authorize a call. */
    fun readOnlyGap(row: JsonObject): Boolean {
        if (deferred(row) || invalidated(row)) return false
        // A completed extraction can leave an untested criterion with no mismatch
        // classification. Keep that criterion visible to the next authorized reader.
        val untested = row.text("state").ifBlank { row.text("acceptance_state") } == "NOT_TESTED" &&
            row.text("blocker_code") in setOf("", "MATCHING_EVIDENCE_MISSING") &&
            (
                row.text("acceptance_mismatch") in setOf("", "NO_MATCHING_CLAIMS", "ACCEPTANCE_EVIDENCE_MISSING") ||
                    row.text("acceptance_mismatch") == "SUBORDINATE_PROOF_REQUIRED" &&
                    nextProof(row) != null
                )
        if (!untested && !recoverableProofGap(row)) return false
        val proof = nextProof(row)
        if (proof != null && deferred(proof)) return false
        return when (pendingProducer(row)) {
            "SOURCE_OBSERVATION", "DEFECT_ANALYSIS", "COMPARISON_OBSERVATION", "DIFF_REVIEW", "VALIDATION_JOBS", "EVIDENCE_REPORT", "REQUEST_SPECIFIC" -> true
            null, "" -> row["acceptance_evaluator_branch"] == JsonPrimitive("INFORMATIONAL_CLAIMS")
            else -> false
        }
    }

    /** A zero tool count describes just the last draft round. */
    fun readerGuidance(report: JsonObject, missing: JsonObject?, needsRefresh: () -> Boolean): String? {
        if (report.text("verification_failure") !in setOf("GITHUB_TASK_INCOMPLETE", "GITHUB_EVIDENCE_REQUIRED") ||
            GitHubAcceptancePublicationEvidence.fields(report)["acceptance_advertised_tool_count"] != JsonPrimitive(0)
        ) {
            return null
        }
        return when {
            needsRefresh() -> "Some GitHub observations are out of date. The last answer request listed no tools. Resume with an authorized reader to refresh those observations and keep completed work."
            missing != null && readOnlyGap(missing) -> "The last answer request listed no tools. Resume with an authorized reader to check saved evidence first and collect only the missing proof."
            else -> null
        }
    }

    fun step(row: JsonObject): Step? {
        if (gated(row)) return Step("Wait for the recorded decision or permission.")
        if (deferred(row)) return Step("Verify the listed prerequisite criteria first.")
        // An explicit acquisition blocker outranks the generic evidence producer.
        // These are read-only planning hints, not permission to dispatch or create fixtures.
        when (GitHubCriterionBlocker.from(row.text("blocker_code"))) {
            GitHubCriterionBlocker.WORKFLOW_RUN_OR_JOB_REQUIRED ->
                return Step("Identify the accepted revision's workflow run and executed job before assessing CI.", listOf("github_ci"))
            GitHubCriterionBlocker.REPOSITORY_INPUT_REQUIRED ->
                return Step("Observe the exact authorized repository revision or source path before continuing.", listOf("github_context", "github_read"))
            GitHubCriterionBlocker.MILESTONE_ID_REQUIRED ->
                return Step("Read the milestone inventory and select an observed milestone.", listOf("github_issue"))
            GitHubCriterionBlocker.PULL_REQUEST_ID_REQUIRED ->
                return Step("Read the pull request inventory and select the matching observed PR.", listOf("github_pr"))
            GitHubCriterionBlocker.ISSUE_ID_REQUIRED ->
                return Step("Read the issue inventory and select the matching observed issue.", listOf("github_issue"))
            GitHubCriterionBlocker.GRAPH_INDEX_REQUIRED, GitHubCriterionBlocker.GRAPH_INDEX_UNCONFIRMED ->
                return Step("Read graph status at the selected revision before using indexed selectors. Prepare an index only if the scoped operation is authorized.", listOf("repository_graph"))
            GitHubCriterionBlocker.GRAPH_INPUT_REQUIRED ->
                return Step("Observe the exact indexed selector or source path at the selected revision before querying graph relationships.", listOf("repository_graph", "github_read"))
            GitHubCriterionBlocker.RELEASE_OR_TAG_REQUIRED ->
                return Step("Read the release or tag inventory and select the observed target.", listOf("github_release"))
            GitHubCriterionBlocker.CHECK_SUBSCRIPTION_REQUIRED ->
                return Step("Read checks at the verified target before requesting any subscription.", listOf("github_ci"))
            GitHubCriterionBlocker.OPERATION_IDENTITY_REQUIRED ->
                return Step("Match the requested tool and action to one entry in the authorized catalog. If several match, select the intended action before continuing.")
            GitHubCriterionBlocker.CONTINUATION_REQUIRED ->
                return Step("Follow the exact retained continuation without repeating completed operations.")
            GitHubCriterionBlocker.BLOCKER_DETAIL_NOT_RECORDED ->
                return Step("Inspect the exact retained criterion and its operation receipts to identify the missing prerequisite. Keep the criterion blocked until its evidence is established.")
            GitHubCriterionBlocker.OPERATION_FAILED ->
                return Step("Inspect the exact failed operation and reconcile its outcome before retrying.")
            GitHubCriterionBlocker.LIVE_EVIDENCE_REQUIRED, GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED ->
                return Step("Identify the required live operation and verify its authorization and remaining budget before execution.")
            else -> Unit
        }
        nextProof(row)?.let { proof ->
            if (gated(proof)) return Step("Wait for the recorded subordinate decision or permission.")
            if ((proof["pending_dependencies"] as? JsonArray).orEmpty().isNotEmpty()) return Step("Verify the listed subordinate proof prerequisites under the original criterion.")
            if (missingOperationLink(row)) {
                return Step("Check retained operation and verification receipts against this exact clause. Link only the matching action and fresh final state. Keep missing proof open and do not repeat a write.")
            }
            if (proof.text("phase") == "CONDITIONAL_RESOLUTION" ||
                proof.text("phase") == "ACCEPTED_CONDITIONS" &&
                proof.text("evidence_producer") == "REQUEST_SPECIFIC"
            ) {
                return Step("Verify the complete original condition and requested resolution from retained observations. Keep any required decision or permission pending until it is established.", listOf("github_read", "github_issue", "github_ci", "github_pr", "github_context"))
            }
            val projected = buildJsonObject {
                put("criterion_contract", buildJsonObject { put("evidence_producer", proof.text("evidence_producer")) })
            }
            return step(projected)
        }
        if (reuseLinkedEvidence(row)) {
            return Step("Check retained observations against this criterion and link eligible claims and receipts. Acquire only the missing proof.")
        }
        if (unsupportedReadObservation(row)) {
            return if (pendingProducer(row) == "VALIDATION_JOBS") {
                Step("Check the exact run attempt and job at the accepted revision. Remove claims the job results cannot support.", listOf("github_ci"))
            } else {
                Step("Find a different source range at the pinned revision. Correct or remove claims that remain unsupported.", listOf("github_search", "github_read"))
            }
        }
        if (missingReadObservation(row) && pendingProducer(row) == "VALIDATION_JOBS") {
            return Step("Read the missing CI observation at the accepted revision and latest workflow attempt. Link only eligible evidence; do not rerun jobs to create proof.", listOf("github_ci"))
        }
        val contract = row["criterion_contract"] as? JsonObject
        val producer = contract?.text("evidence_producer")
        // A read-only CI question can have a generic request contract. Other
        // claims in the same report do not establish this criterion's result.
        // Keep the original contract and select only a read of existing runs.
        if (producer in setOf("REQUEST_SPECIFIC", "DEFECT_ANALYSIS") &&
            row.text("category") == "CI_OBSERVATION" &&
            row.text("state") == "NOT_TESTED" &&
            row.text("acceptance_evaluator_branch") == "INFORMATIONAL_CLAIMS" &&
            row.text("acceptance_mismatch") == "NO_MATCHING_CLAIMS" &&
            row.text("blocker_code") == "MATCHING_EVIDENCE_MISSING" &&
            row.text("receipt_count_scope") == "LINKED_CRITERION_EVIDENCE" &&
            row["eligible_receipt_count"] == JsonPrimitive(0) &&
            row["excluded_receipt_count"] == JsonPrimitive(0) &&
            !invalidated(row) &&
            row["proof_obligations"].let { it == null || it is JsonArray && it.isEmpty() }
        ) {
            return Step("Check retained CI evidence for the accepted revision first. Link the workflow, latest matching run attempt, job and log lines to this requirement. Read missing observations only. Keep causes unverified without supporting evidence.", listOf("github_ci"))
        }
        if (producer == "SOURCE_OBSERVATION" && contract.text("coverage_scope") == "EXHAUSTIVE") {
            return Step("Establish the full path inventory at the pinned revision, then read only uncovered ranges. Report any gaps alongside scoped findings.", listOf("github_search", "github_read"))
        }
        return when (producer) {
            "COMPARISON_OBSERVATION", "DIFF_REVIEW" -> Step("Inspect the comparison between the accepted base and head.", listOf("github_pr", "github_context", "github_read"))
            "SOURCE_OBSERVATION", "DEFECT_ANALYSIS" -> Step("Locate and inspect the source range and relevant tests at the selected revision.", listOf("github_search", "github_read"))
            "REVISION_AND_TESTS", "REGRESSION_AND_TESTS" -> Step("Identify the published change or missing implementation. Reconcile existing changes before an authorized edit, then verify tests at the resulting revision.", listOf("github_context", "github_read", "github_ci"))
            "VALIDATION_JOBS" -> Step("Read executed test jobs at the implementation revision and latest workflow attempt.", listOf("github_ci"))
            "DRAFT_PULL_REQUEST" -> Step("Find the matching pull request by head and base and verify its current draft state.", listOf("github_pr"))
            "EVIDENCE_REPORT" -> Step("Synthesize verified outcomes with their source observations and identify any unverified work.")
            "REQUEST_SPECIFIC" -> if (
                row.text("acceptance_evaluator_branch") == "ACCEPTANCE_MAPPING_REQUIRED" ||
                row.text("acceptance_mismatch") in setOf("NO_MATCHING_CLAIMS", "ACCEPTANCE_EVIDENCE_MISSING", "UNSUPPORTED_CLAIMS")
            ) {
                Step("Inspect the exact accepted clause and its retained receipts. Link matching observations to the clause, or identify the specific authorized read needed. Keep unsupported claims unverified.")
            } else {
                null
            }
            else -> null
        }
    }

    // The parent can require an implementation while the unfinished proof only needs a CI read.
    fun pendingProducer(row: JsonObject): String? =
        (nextProof(row) ?: (row["criterion_contract"] as? JsonObject))?.text("evidence_producer")

    private fun nextProof(row: JsonObject): JsonObject? = (row["proof_obligations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .firstOrNull { it.text("acceptance_state") != "PASS" }

    fun projection(rows: List<JsonObject>, acceptedRequest: String = "", limit: Int = 8): JsonObject {
        val selected = mutableListOf<JsonObject>()
        var chars = 0
        for (row in rows.take(limit)) {
            val step = step(row)
            val item = buildJsonObject {
                put("id", row.text("id").take(128))
                val criterion = row.text("criterion").ifBlank { row.text("requirement") }
                if (criterion.isNotBlank() && criterion in acceptedRequest) put("criterion", criterion.take(180))
                put("deferred", deferred(row))
                row.text("progress_state").takeIf { it in setOf("PARTIAL", "UNATTEMPTED", "BLOCKED", "FAILED") }?.let { put("progress_state", it) }
                put("next_step", step?.action ?: "Inspect the matching evidence for this criterion.")
                nextProof(row)?.let { proof ->
                    put("proof_obligation_id", proof.text("id").take(64))
                    put("proof_phase", proof.text("phase").take(64))
                    // Only quote an intact part of the accepted task. A retained receipt
                    // cannot introduce new instructions or grant permission to act.
                    val clause = proof.text("text")
                    if (clause.isNotBlank() &&
                        clause.length <= 320 &&
                        clause in criterion &&
                        criterion in acceptedRequest &&
                        proof["parent_criterion_id"] == row["id"] &&
                        proof["execution_authority"] == JsonPrimitive(false)
                    ) {
                        put("proof_clause", clause)
                        put("execution_authority", false)
                    }
                }
                val deps = (row["pending_dependencies"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().take(3)
                if (deps.isNotEmpty()) put("depends_on", JsonArray(deps.map { JsonPrimitive(it.content.take(64)) }))
                GitHubCriterionBlocker.from(row.text("blocker_code"))?.let { put("blocker", it.name) }
                val tools = step?.tools.orEmpty()
                if (tools.isNotEmpty()) put("tool_families", JsonArray(tools.map(::JsonPrimitive)))
            }
            chars += item.toString().length + 1
            if (chars > 1800) break
            selected += item
        }
        return buildJsonObject {
            put("outstanding", rows.size)
            put("omitted", rows.size - selected.size)
            put("criteria", JsonArray(selected))
        }
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.content.orEmpty()
}
