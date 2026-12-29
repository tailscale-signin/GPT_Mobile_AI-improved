package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Exact verdict/checkpoint only. Missing counters stay absent, and no retained operation is replayed. */
internal object GitHubAcceptanceReportDiagnostics {
    fun fields(verdict: JsonObject, retainedReport: Boolean): JsonObject = buildJsonObject {
        val ledger = verdict["acceptance_ledger"] as? JsonObject
        val compact = if (ledger == null) GitHubAcceptanceRecoveryEvidence.compactPrerequisites(verdict) else null
        if (compact != null && compact.isEmpty()) return@buildJsonObject
        put("diagnostic_area", "ACCEPTANCE")
        put("diagnostic_capture_mode", "INCIDENT")
        put("acceptance_evidence_scope", if (retainedReport) "RETAINED_VERDICT" else "CURRENT_VERDICT")
        if (ledger == null) {
            compact?.forEach { (key, value) -> put(key, value) }
            return@buildJsonObject
        }
        GitHubAcceptanceExplanation.fields(verdict).forEach { (key, value) -> put(key, value) }
        GitHubAcceptancePublicationEvidence.fields(verdict).forEach { (key, value) -> put(key, value) }
        GitHubAcceptanceRecoveryEvidence.fields(verdict).forEach { (key, value) -> put(key, value) }
        (verdict["unresolved_claims"] as? JsonArray)?.let { claims ->
            put("acceptance_unresolved_claim_count", claims.size)
            val reasons = claims.filterIsInstance<JsonObject>().map { it.text("reason") }
                .filter { it in setOf("RECEIPT_NOT_FOUND", "UNTRUSTED_RECEIPT", "AUTHORIZATION_REVALIDATION_REQUIRED", "OPERATION_FAILED", "CLAIM_VALUE_MISSING", "POINTER_NOT_IN_EVIDENCE", "FIELD_SEMANTICS_MISMATCH", "OBSERVATION_TIME_UNKNOWN", "HISTORICAL_OBSERVATION", "MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED", "VALUE_MISMATCH", "EXACT_RECEIPT_MATCH") }.distinct().take(8)
            if (reasons.isNotEmpty()) put("acceptance_claim_failure_reasons", JsonArray(reasons.map(::JsonPrimitive)))
        }
        (verdict["claims"] as? JsonArray)?.let { claims ->
            val rows = claims.filterIsInstance<JsonObject>()
            if (rows.size == claims.size && rows.all { it.text("status") in setOf("VERIFIED", "HISTORICAL", "STALE", "CONTRADICTED", "NOT_MEASURED", "INFERRED") }) {
                put("acceptance_verified_claim_count", rows.count { it.text("status") == "VERIFIED" })
                put("acceptance_unmeasured_claim_count", rows.count { it.text("status") == "NOT_MEASURED" })
            }
        }
        val unresolved = (verdict["unresolved_claims"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { it.text("reason") == "POINTER_NOT_IN_EVIDENCE" }
        unresolved?.let { claim ->
            IssueReportContext.identifierHash("claim-pointer", claim.text("pointer"))?.let { put("acceptance_missing_pointer_hash", it) }
            IssueReportContext.identifierHash("claim-receipt", claim.text("receipt_id"))?.let { put("acceptance_pointer_receipt_hash", it) }
        }
        recordedFreshnessPredicates(verdict)?.let { put("acceptance_claim_freshness_predicates", it) }
        val requirements = (ledger["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val unmetRequirements = requirements.filter { it["required"] == JsonPrimitive(true) && it["state"] != JsonPrimitive("PASS") }
        val checklist = verdict["test_checklist"] as? JsonObject
        val capabilities = diagnosticCapabilities(ledger, checklist, verdict)
        if (ledger["capabilities"] is JsonArray) {
            val observed = (ledger["capabilities"] as JsonArray).filterIsInstance<JsonObject>().filter { it["required"] == JsonPrimitive(true) }
            put("observed_capability_pass_count", observed.count { it.text("state") == "PASS" })
            put("qualification_downgrade_count", capabilities.count { "qualification_gap" in it })
            put("required_capability_count", capabilities.size)
            put("verified_capability_count", capabilities.count { it["state"] == JsonPrimitive("PASS") })
            put("blocked_capability_count", capabilities.count { it["state"] == JsonPrimitive("BLOCKED") })
            put("untested_capability_count", capabilities.count { it["state"] == JsonPrimitive("NOT_TESTED") })
            put("acceptance_failed_operation_count", capabilities.count { it["state"] == JsonPrimitive("FAIL") })
        }
        for (key in listOf("task_kind", "acceptance_evaluator_branch", "acceptance_mismatch", "expected_operation", "expected_action", "eligible_receipt_count", "excluded_receipt_count", "receipt_count_scope")) {
            val observed = unmetRequirements.map { it[key] }
            val value = verdict[key] ?: observed.takeIf { rows -> rows.isNotEmpty() && rows.all { it != null } }?.distinct()?.singleOrNull()
            value?.let { IssueReportIncidentCapsule.validValue(key, it) }?.let { put(key, it) }
        }
        // A report with several blockers should retain known reasons even when
        // different criteria excluded receipts for different reasons.
        val exclusionReasons = (listOfNotNull(verdict["receipt_exclusion_reasons"]) + unmetRequirements.mapNotNull { it["receipt_exclusion_reasons"] })
            .mapNotNull { IssueReportIncidentCapsule.validValue("receipt_exclusion_reasons", it) as? JsonArray }
            .flatten().distinct().take(8)
        if (exclusionReasons.isNotEmpty()) put("receipt_exclusion_reasons", JsonArray(exclusionReasons))
        val evidence = (unmetRequirements + capabilities.filter { it["state"] != JsonPrimitive("PASS") }).flatMap { row ->
            (row["receipt_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.contentOrNull }
        }.distinct().take(8).mapNotNull { IssueReportContext.identifierHash("acceptance-receipt", it) }
        if (evidence.isNotEmpty()) put("evidence_ref_hashes", JsonArray(evidence.map(::JsonPrimitive)))
        (verdict["stop_reason"] as? JsonObject)?.number("pending_remote_continuations")?.let {
            put("acceptance_pending_remote_continuations", it)
        }
        val unmetCapabilities = capabilities.filter { it["state"] != JsonPrimitive("PASS") }
        val unmet = unmetRequirements + unmetCapabilities
        put("unmet_criterion_count", unmet.size)
        if (ledger["requirements"] is JsonArray) put("unmet_requirement_count", unmetRequirements.size)
        if (ledger["capabilities"] is JsonArray) put("unmet_capability_count", unmetCapabilities.size)
        // Counts describe recorded blocker codes, including rows omitted from the compact sample.
        val blockers = unmet.map { it.text("blocker_code") }
        put("acceptance_approval_blocked_total", blockers.count { it in setOf("FIXTURE_APPROVAL_MODE_REQUIRED", "FIXTURE_APPROVAL_STATE_UNKNOWN", "APPROVAL_REQUIRED", "AUTHORIZATION_REQUIRED") })
        put("acceptance_input_blocked_total", blockers.count { it in setOf("REPOSITORY_INPUT_REQUIRED", "WORKFLOW_RUN_OR_JOB_REQUIRED", "ISSUE_ID_REQUIRED", "PULL_REQUEST_ID_REQUIRED", "RELEASE_OR_TAG_REQUIRED", "MILESTONE_ID_REQUIRED", "OPERATION_IDENTITY_REQUIRED", "OWNED_FIXTURE_REQUIRED", "GRAPH_INDEX_REQUIRED", "GRAPH_INPUT_REQUIRED") })
        put("acceptance_live_blocked_total", blockers.count { it == "LIVE_EVIDENCE_REQUIRED" })
        put("acceptance_continuation_blocked_total", blockers.count { it == "CONTINUATION_REQUIRED" })
        // Keep recorded failures first: public byte compaction removes rows
        // from the end, and prerequisite rows must not hide failed operations.
        // Then retain distinct prerequisite blockers before their duplicates.
        val (failures, prerequisites) = unmet.partition { it["state"] == JsonPrimitive("FAIL") }
        val firstByBlocker = prerequisites.distinctBy { it.text("blocker_code").ifBlank { it.text("state") } }.take(8)
        val selected = (failures + firstByBlocker + prerequisites.filter { it !in firstByBlocker }).take(8)
        put("unmet_criterion_omitted_count", unmet.size - selected.size)
        if (selected.isNotEmpty()) {
            val projection = GitHubAcceptanceDiagnostics.snapshot(buildJsonObject { put("requirements", JsonArray(selected)) }, limit = 8)
            val rows = (projection["criteria"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            // An absent source ID or reason is unknown; do not invent a hashed placeholder.
            if (selected.all { it.text("id").isNotBlank() }) {
                put("unmet_criterion_id_hashes", JsonArray(rows.map { requireNotNull(it["id_sha256"]) }))
            }
            if (selected.all { it.text("reason").isNotBlank() }) {
                put("unmet_criterion_reason_hashes", JsonArray(selected.map { JsonPrimitive(GitHubEvidenceBook.digest("gptmobile.acceptance-reason.v1:${it.text("reason")}")) }))
            }
            for ((source, target) in listOf("category" to "unmet_criterion_categories", "state" to "unmet_criterion_states", "blocker" to "unmet_criterion_blockers")) {
                put(target, JsonArray(rows.map { requireNotNull(it[source]) }))
            }
        }
        (verdict["status_coverage"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .firstOrNull { it.text("item") == "Required-check policy" }?.let { coverage ->
                if (coverage.text("branch_protection_observation") in setOf("NOT_FOUND_OR_INACCESSIBLE", "ACCESS_DENIED") &&
                    coverage.text("status_policy_protection_404_kind") != "EXPLICIT_BRANCH_NOT_PROTECTED"
                ) {
                    put("status_policy_recovery", "CHECK_PROTECTION_READ_PERMISSION")
                } else if (coverage.text("branch_rules_observation") in setOf("NOT_FOUND_OR_INACCESSIBLE", "ACCESS_DENIED")) {
                    put("status_policy_recovery", "CHECK_RULES_READ_PERMISSION")
                }
                for (key in listOf("branch_protection_observation", "branch_rules_observation")) {
                    coverage[key]?.let { IssueReportIncidentCapsule.validValue(key, it) }?.let { put(key, it) }
                }
                for (key in listOf("branch_protection_http_status", "branch_rules_http_status")) {
                    coverage.number(key)?.takeIf { it in 100..599 }?.let { put(key, it) }
                }
            }
        val graphInputs = (checklist?.get("capabilities") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter {
            it["required"] == JsonPrimitive(true) && it.text("id").startsWith("repository_graph:") && it.text("blocker_code") in GitHubSelfTestPrerequisites.graphInputBlockerCodes
        }
        if (graphInputs.isNotEmpty()) {
            put("graph_input_blocked_count", graphInputs.size)
            graphInputs.map { it.text("repository_graph_observation") }.distinct().singleOrNull()
                ?.takeIf { it in setOf("NOT_INDEXED", "OBSERVED", "UNOBSERVED", "REVISION_MISMATCH", "UNAVAILABLE") }
                ?.let { put("repository_graph_observation", it) }
        }
        (checklist?.get("pagination_resume") as? JsonObject)?.text("workflow_dependency_observation")
            ?.takeIf { it in setOf("UNOBSERVED", "READ_FAILED", "OBSERVED_EXECUTED_JOB", "RUN_READ_PENDING", "MISSING_EXECUTED_JOB", "RUN_PAGE_AVAILABLE") }
            ?.let { put("workflow_dependency_observation", it) }
        checklist?.text("coverage_scope")?.takeIf { it in setOf("FULL_CATALOG", "OBSERVED_CAPABILITIES") }?.let {
            put("acceptance_capability_scope", it)
        }
        (checklist?.get("pagination_resume") as? JsonObject)?.text("mode")?.takeIf { it in setOf("COMPLETE_INVENTORY_REQUESTED", "BOUNDED_SMOKE_SAMPLE", "BOUNDED_CONFORMANCE") }?.let {
            put("acceptance_pagination_mode", it)
        }
        val approval = checklist?.get("fixture_approval_preflight") as? JsonObject
        approval?.get("state")?.let { put("fixture_approval_state", it) }
        approval?.get("decision_mode")?.let { IssueReportIncidentCapsule.validValue("fixture_decision_mode", it) }?.let {
            put("fixture_decision_mode", it)
        }
        val admission = GitHubConformanceAdmissionDiagnostics.project((verdict["stop_reason"] as? JsonObject)?.get("admission_snapshot") as? JsonObject)
        admission?.let { put("conformance_admission", it) }
        val budget = checklist?.get("stage_budget") as? JsonObject ?: verdict["stage_budget"] as? JsonObject
        for (key in listOf("effective_call_limit", "used_calls", "remaining_calls", "verification_reserve")) {
            val value = budget?.number(key) ?: when (key) {
                "remaining_calls" -> admission?.takeIf { it["remaining_tool_calls_known"] == JsonPrimitive(true) }?.number("remaining_tool_calls")
                "verification_reserve" -> admission?.number("verification_reserve")
                else -> null
            }
            value?.takeIf { it >= 0 }?.let { put(key, it) }
        }
        (verdict["stop_reason"] as? JsonObject)?.let { stop ->
            for (key in listOf("pending_continuations", "pending_local_fragments", "pending_remote_continuations")) {
                stop.number(key)?.let { put(key, it) }
            }
            (stop["required_capability_blocker_counts"] as? JsonObject)?.let { counts ->
                counts.number("FIXTURE_APPROVAL_MODE_REQUIRED")?.let { put("fixture_approval_blocked_count", it) }
                counts.number("OWNED_FIXTURE_REQUIRED")?.let { put("owned_fixture_blocked_count", it) }
                counts.number("REPOSITORY_INPUT_REQUIRED")?.let { put("repository_input_blocked_count", it) }
                counts.number("WORKFLOW_RUN_OR_JOB_REQUIRED")?.let { put("workflow_input_blocked_count", it) }
                counts.number("LIVE_EVIDENCE_REQUIRED")?.let { put("live_evidence_blocked_count", it) }
            }
        }
        (verdict["execution_ledger"] as? JsonObject)?.number("unresolved_remote_outcomes")?.let { put("unresolved_outcomes", it) }
        val checkpoint = buildJsonObject {
            put("acceptance_ledger", ledger)
            if (checklist?.containsKey("conformance_report") == true) put("conformance_capabilities", JsonArray(capabilities))
            budget?.let { put("stage_budget", it) }
        }
        put("checkpoint_hash", GitHubEvidenceBook.digest(checkpoint.toString()))
    }

    /**
     * Integration receipt acceptance and authoritative suite qualification are distinct.
     * Do not promote a response observation when the same checkpoint cannot qualify it.
     * Older non-conformance ledgers keep their recorded meaning and are never rewritten.
     */
    fun qualificationNote(checkpoint: JsonObject): String {
        val ledger = checkpoint["acceptance_ledger"] as? JsonObject ?: return ""
        val rows = diagnosticCapabilities(ledger, checkpoint)
        val gaps = rows.filter { it["qualification_gap"] != null }
        if (gaps.isEmpty()) return ""
        val accepted = rows.count { it.text("state") == "PASS" }
        val reasons = gaps.groupingBy { it.text("qualification_gap").lowercase().replace('_', ' ') }.eachCount()
        return "The operation ledger recorded ${accepted + gaps.size} passes. ${gaps.size} lacked qualifying evidence (${reasons.entries.joinToString { "${it.key} ${it.value}" }}).\n\n"
    }

    internal fun diagnosticCapabilities(ledger: JsonObject, checklist: JsonObject?, verdict: JsonObject? = null): List<JsonObject> {
        val rows = (ledger["capabilities"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["required"] == JsonPrimitive(true) }
        if (checklist == null || !checklist.containsKey("conformance_report")) return rows
        val report = checklist["conformance_report"] as? JsonObject
        val request = ledger.text("request_digest")
        val checklistRequest = checklist.text("request_digest")
        val matchesRequest = request == checklistRequest ||
            (
                verdict != null &&
                    GitHubVerificationCheckpoint.canVerify(verdict) &&
                    verdict.text("request_digest") == request &&
                    checklist.text("schema") == "github.test-checklist.v3" &&
                    checklistRequest.matches(Regex("[a-f0-9]{64}")) &&
                    (verdict[GitHubVerificationCheckpoint.INPUT_KEY] as? JsonObject)?.text("integration_request_sha256") == checklistRequest &&
                    (checklist["acceptance_ledger"] as? JsonObject)?.text("request_digest") == checklistRequest
                )
        val revision = report?.get("revision_state") as? JsonObject
        val matrix = (report?.get("per_operation_results") as? JsonArray)?.takeIf {
            report.text("schema") == "github.capability-conformance-report.v1" &&
                request.matches(Regex("[a-f0-9]{64}")) &&
                matchesRequest &&
                revision?.get("state") != JsonPrimitive("INVALIDATED") &&
                it.all { entry -> entry is JsonObject }
        }.orEmpty().filterIsInstance<JsonObject>().groupBy { it.text("operation") }
        return rows.map { row ->
            val proof = matrix[row.text("id")]?.singleOrNull()?.takeIf {
                row.text("id").isNotBlank() && it["required"] == JsonPrimitive(true) && it["terminal"] == JsonPrimitive(true)
            }
            val observed = proof?.get("execution_observed") == JsonPrimitive(true)
            val linked = (row["receipt_ids"] as? JsonArray).orEmpty()
            val qualifying = (proof?.get("qualifying_receipt_ids") as? JsonArray).orEmpty()
            val pass = proof?.text("status") == "PASSED" &&
                revision?.get("qualification_eligible") == JsonPrimitive(true) &&
                observed &&
                qualifying.isNotEmpty() &&
                qualifying.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() && it in linked }
            // A conformance report can constrain acceptance, but cannot supply a
            // missing ledger pass or qualify unrelated receipts.
            val state = when {
                pass -> row.text("state")
                proof?.text("status") == "FAILED" && observed || proof?.text("status") == "CLEANUP_FAILED" -> "FAIL"
                proof?.text("status") in setOf("BLOCKED_PREREQUISITE", "NOT_AUTHORIZED", "PARTIAL") -> "BLOCKED"
                proof?.text("status") == "INCONCLUSIVE" -> if (observed) "BLOCKED" else "NOT_TESTED"
                row.text("state") == "PASS" -> "BLOCKED"
                else -> row.text("state")
            }
            if (state == row.text("state")) {
                row
            } else {
                val blocker = when {
                    state == "FAIL" -> GitHubCriterionBlocker.OPERATION_FAILED
                    proof?.text("status") == "NOT_AUTHORIZED" -> GitHubCriterionBlocker.AUTHORIZATION_REQUIRED
                    else -> GitHubCriterionBlocker.from(proof?.text("blocker_code").orEmpty())
                        ?: GitHubCriterionBlocker.BLOCKER_DETAIL_NOT_RECORDED
                }
                JsonObject(
                    (row - "reason" - "blocker_code") + buildJsonObject {
                        put("state", state)
                        put("blocker_code", blocker.name)
                        if (row.text("state") == "PASS") {
                            val gap = when {
                                revision?.get("state") == JsonPrimitive("INVALIDATED") -> "REVISION_INVALIDATED"
                                proof == null -> "MISSING_OR_AMBIGUOUS_OPERATION"
                                proof.text("status") != "PASSED" -> "OPERATION_NOT_PASSED"
                                revision?.get("qualification_eligible") != JsonPrimitive(true) -> "REVISION_UNQUALIFIED"
                                !observed -> "EXECUTION_UNOBSERVED"
                                qualifying.isEmpty() -> "MISSING_RECEIPTS"
                                else -> "UNLINKED_RECEIPTS"
                            }
                            put("qualification_gap", gap)
                            put("reason", gap)
                        } else {
                            proof?.text("prerequisite")?.takeIf(String::isNotBlank)?.let { put("reason", it) }
                        }
                    }
                )
            }
        }
    }

    private fun recordedFreshnessPredicates(verdict: JsonObject): JsonArray? {
        val claims = verdict["claims"] as? JsonArray ?: return null
        if (claims.size !in 1..128 || claims.any { it !is JsonObject }) return null
        val rows = claims.filterIsInstance<JsonObject>()
        if (rows.any { it.text("status") !in setOf("VERIFIED", "HISTORICAL", "STALE", "CONTRADICTED", "NOT_MEASURED", "INFERRED") }) return null
        val checked = rows.filter { it.text("status") !in setOf("NOT_MEASURED", "INFERRED") }
        if (checked.isEmpty()) return null
        val values = checked.flatMap { claim ->
            // Old or incomplete checkpoints are unavailable, not an observed
            // empty result. Never infer a predicate from a reason or timestamp.
            if (claim.text("reason") !in setOf("EXACT_RECEIPT_MATCH", "HISTORICAL_OBSERVATION", "OBSERVATION_TIME_UNKNOWN", "MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED", "VALUE_MISMATCH")) return null
            val recorded = claim["freshness_predicates"] as? JsonArray ?: return null
            if (recorded.size > 4 || recorded.distinct().size != recorded.size) return null
            val invalid = recorded.any {
                it !is JsonPrimitive || !it.isString || it.contentOrNull !in GitHubEvidencePolicy.freshnessPredicateValues
            }
            if (invalid) return null
            recorded
        }.distinct()
        return JsonArray(values)
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String): Int? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..16_000_000 }
}
