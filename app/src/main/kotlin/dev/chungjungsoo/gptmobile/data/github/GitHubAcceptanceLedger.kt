package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A stable, receipt-linked projection retained with every encrypted checklist/verdict checkpoint. */
internal object GitHubAcceptanceLedger {
    enum class State { PASS, FAIL, BLOCKED, NOT_TESTED }

    fun state(status: String): State = when (status) {
        "PASS", "PASSED", "RECOVERED" -> State.PASS
        "FAIL", "FAILED" -> State.FAIL
        "BLOCKED", "PREFLIGHT_REJECTED" -> State.BLOCKED
        else -> State.NOT_TESTED
    }

    /** Explanatory progress never feeds the PASS predicate or authorizes execution. */
    enum class Progress(val label: String) {
        PASSED("Passed"),
        FAILED("Failed"),
        BLOCKED("Blocked"),
        PARTIAL("Partial"),
        UNATTEMPTED("Not attempted"),
        NOT_APPLICABLE("Not applicable")
    }

    fun progress(row: JsonObject): Progress {
        val status = row.text("acceptance_state").ifBlank { row.text("state").ifBlank { row.text("status") } }
        val evidence = listOf("receipt_ids", "evidence_receipt_ids").any { key ->
            (row[key] as? JsonArray).orEmpty().any { it is JsonPrimitive && it.isString && it.content.isNotBlank() }
        }
        return when {
            row["required"] == JsonPrimitive(false) || row.text("status") in setOf("OUT_OF_SCOPE", "NOT_REQUESTED", "NOT_APPLICABLE") -> Progress.NOT_APPLICABLE
            state(status) == State.FAIL -> Progress.FAILED
            (row["pending_dependencies"] as? JsonArray).orEmpty().isNotEmpty() || row.text("blocker_code").isNotBlank() -> Progress.BLOCKED
            state(status) == State.PASS -> Progress.PASSED
            state(status) == State.BLOCKED && row.text("acceptance_mismatch") !in setOf("PINNED_SOURCE_ASSESSMENT_REQUIRED", "SUBORDINATE_PROOF_REQUIRED") -> Progress.BLOCKED
            evidence || row["attempted"] == JsonPrimitive(true) || ((row["attempted"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 -> Progress.PARTIAL
            state(status) == State.BLOCKED -> Progress.BLOCKED
            else -> Progress.UNATTEMPTED
        }
    }

    fun attempted(row: JsonObject, phase: Progress = progress(row)): Boolean =
        phase != Progress.NOT_APPLICABLE &&
            (
                phase in setOf(Progress.PASSED, Progress.FAILED, Progress.PARTIAL) ||
                    row["attempted"] == JsonPrimitive(true) ||
                    ((row["attempted"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 ||
                    listOf("receipt_ids", "evidence_receipt_ids").any { (row[it] as? JsonArray).orEmpty().isNotEmpty() }
                )

    fun snapshot(
        requirements: JsonArray = JsonArray(emptyList()),
        capabilities: JsonArray = JsonArray(emptyList()),
        requestDigest: String? = null
    ): JsonObject {
        fun entries(rows: JsonArray, kind: String) = rows.filterIsInstance<JsonObject>().map { row ->
            val excluded = row["required"] == JsonPrimitive(false) || row.text("status") in setOf("OUT_OF_SCOPE", "NOT_REQUESTED")
            val proof = subordinateProof(row)
            val reported = state(row.text("acceptance_state").ifBlank { row.text("status") })
            val requiresProof = kind == "REQUIREMENT" &&
                ("proof_obligations" in row || row.text("acceptance_evaluator_branch") == "SUBORDINATE_PROOF_ACCEPTANCE")
            // Never restore a parent PASS after a child was lost, rejected
            // during projection, or still depends on an unverified sibling.
            val incomplete = requiresProof &&
                reported == State.PASS &&
                (proof == null || proof.any { (it as? JsonObject)?.text("acceptance_state") != State.PASS.name })
            buildJsonObject {
                put("id", row.text("id"))
                put("kind", kind)
                for (key in listOf("criterion_contract", "pending_dependencies")) row[key]?.let { put(key, it) }
                proof?.let { put("proof_obligations", it) }
                taskSource(row["task_source_binding"] as? JsonObject)?.let { put("task_source_binding", it) }
                row["acceptance_role"]?.let { put("acceptance_role", it) }
                for (key in listOf("issue_group", "issue_number", "issue_revisions", "issue_test_revision_scope", "issue_phases", "repair_verification", "issue_resolution")) row[key]?.let { put(key, it) }
                put("criterion", row.text(if (kind == "REQUIREMENT") "requirement" else "scope"))
                if (kind == "REQUIREMENT") {
                    put("category", GitHubAcceptanceDiagnostics.category(row.text("requirement"), row["criterion_contract"] as? JsonObject))
                    val phase = if (incomplete) Progress.BLOCKED else progress(row)
                    put("progress_state", phase.name)
                    put("attempted", attempted(row, phase))
                }
                put("required", !excluded)
                put("state", if (incomplete) State.BLOCKED.name else reported.name)
                row.text("evaluation_state").takeIf { it in setOf("EVALUATED", "NOT_REEVALUATED", "INVALIDATED") }?.let { put("evaluation_state", it) }
                if (row["retained_assessment"] == JsonPrimitive(true)) put("retained_assessment", true)
                row.text("invalidation_reason").takeIf { it in setOf("TASK_SCOPE_CHANGED", "CRITERION_CHANGED", "QUALIFICATION_BASIS_UNAVAILABLE", "QUALIFICATION_BASIS_MISMATCH", "SOURCE_OR_POLICY_CHANGED", "QUALIFICATION_TIME_INVALID", "SUPPORT_LINKS_CHANGED", "SUPPORT_RECEIPT_MISSING", "SUPPORT_RECEIPT_INELIGIBLE", "SUPPORT_SCOPE_CHANGED", "SUPPORT_RECEIPT_CHANGED", "OBSERVATION_TIME_INVALID", "MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED") }?.let { put("invalidation_reason", it) }
                (row[GitHubCriterionContinuity.KEY] as? JsonObject)?.takeIf { it["schema"] == JsonPrimitive("github.criterion-continuity.v1") && it["authorization"] == JsonPrimitive("EVIDENCE_ONLY") }?.let { basis ->
                    put("qualification_basis_sha256", GitHubReceiptLedger.fingerprint(basis))
                    (basis["assessed_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.let { put("last_assessed_at_ms", it) }
                }
                row.text("acceptance_evaluator_branch").takeIf { it in setOf("INCREMENTAL_NATIVE_PROOF", "STATUS_OBSERVATION", "STATUS_UNCERTAINTY_REPORT", "INFORMATIONAL_CLAIMS", "OPERATION_ACCEPTANCE", "REVISION_TEST_ACCEPTANCE", "ACCEPTANCE_MAPPING_REQUIRED", "CRITERION_SPECIFIC_ACCEPTANCE", "SUBORDINATE_PROOF_ACCEPTANCE") }?.let { put("acceptance_evaluator_branch", it) }
                row.text("acceptance_mismatch").takeIf { it in setOf("MATCHING_OBSERVATION_INCOMPLETE", "UNSUPPORTED_CRITERION", "UNRESOLVED_USER_DECISION", "COMPARISON_REQUIRED", "NO_MATCHING_CLAIMS", "LINKED_RECEIPT_INELIGIBLE", "UNSUPPORTED_CLAIMS", "PINNED_SOURCE_ASSESSMENT_REQUIRED", "ACCEPTANCE_EVIDENCE_MISSING", "ACCEPTANCE_MAPPING_REQUIRED", "NO_EXECUTION_PROOF", "DEPENDENCIES_INCOMPLETE", "SUBORDINATE_PROOF_REQUIRED") }?.let { put("acceptance_mismatch", it) }
                for (key in listOf("eligible_receipt_count", "excluded_receipt_count")) {
                    (row[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it in 0..16_000_000 }?.let { put(key, it) }
                }
                row.text("receipt_count_scope").takeIf { it == "LINKED_CRITERION_EVIDENCE" }?.let { put("receipt_count_scope", it) }
                (row["receipt_exclusion_reasons"] as? JsonArray)?.takeIf { values -> values.size <= 3 && values.all { it in listOf("MISSING_IDENTITY", "UNVERIFIED", "NOT_SUCCESSFUL").map(::JsonPrimitive) } }?.let { put("receipt_exclusion_reasons", it) }
                GitHubCriterionBlocker.from(row.text("blocker_code"))?.let {
                    put("blocker_code", it.name)
                    put("next_action", it.nextAction)
                }
                put("applicability", if (excluded) "NOT_APPLICABLE" else "REQUIRED")
                val minimum = (row["minimum_remaining_page_calls"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it >= 0 }
                if (minimum != null) {
                    put("estimated_minimum_calls", minimum)
                    put("estimate_scope", "REMAINING_INVENTORY_PAGES")
                }
                row.text("verification_reserve_state").takeIf { it in setOf("PRESERVED", "EXHAUSTED", "UNKNOWN") }?.let { put("verification_reserve_state", it) }
                if (kind == "CAPABILITY") (row["attempted"] as? JsonPrimitive)?.content?.toIntOrNull()?.let { put("attempted", it > 0) }
                if (incomplete) {
                    put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
                    put("reason", "Recheck the missing or incomplete subordinate observations before accepting this requirement")
                } else {
                    put("reason", row.text("acceptance").ifBlank { row.text("blocker").ifBlank { row.text("reason").ifBlank { row.text("next_action") } } })
                }
                put(
                    "receipt_ids",
                    JsonArray(
                        listOf("evidence_receipt_ids", "receipt_ids", "implementation_receipts", "test_receipts", "operation_receipts", "verification_receipts")
                            .flatMap { (row[it] as? JsonArray).orEmpty() }.distinct()
                    )
                )
                (row["readiness"] as? JsonObject)?.let { put("readiness", it) }
                if (kind == "CAPABILITY") {
                    listOf("requires_live_transport", "live_verified", "response_validated", "evidence_origins", "acceptance_basis").forEach { key -> row[key]?.let { put(key, it) } }
                }
            }
        }
        val required = entries(requirements, "REQUIREMENT")
        val catalog = entries(capabilities, "CAPABILITY")
        val operations = catalog.filter { it["acceptance_role"] != JsonPrimitive("DIAGNOSTIC_ONLY") }
        val inventory = catalog.filter { it["acceptance_role"] == JsonPrimitive("DIAGNOSTIC_ONLY") }
        val requiredCriteria = required.filter { it["required"] == JsonPrimitive(true) }
        return buildJsonObject {
            put("schema", "github.acceptance-ledger.v1")
            requestDigest?.let { put("request_digest", it) }
            put("requirements", JsonArray(required))
            put("capabilities", JsonArray(operations))
            put("capability_inventory", JsonArray(inventory))
            put("capability_inventory_scope", "Diagnostic observations; these are not task acceptance criteria or prerequisites.")
            // Capability success proves only that API action. It cannot satisfy a product requirement.
            put("completion_verified", requiredCriteria.isNotEmpty() && requiredCriteria.all { it["state"] == JsonPrimitive(State.PASS.name) && (it["pending_dependencies"] as? JsonArray).orEmpty().isEmpty() })
            put("state_counts", buildJsonObject { State.entries.forEach { state -> put(state.name, (required + operations).count { it["state"] == JsonPrimitive(state.name) }) } })
            put("state_counts_scope", "All retained requirement and capability rows, including excluded rows; not an acceptance denominator.")
            put("requirement_counts", counts(required))
            put(
                "criterion_progress",
                buildJsonObject {
                    put("required", requiredCriteria.size)
                    put("attempted", requiredCriteria.count { it["attempted"] == JsonPrimitive(true) })
                    for (phase in Progress.entries) put(phase.name, required.count { it["progress_state"] == JsonPrimitive(phase.name) })
                }
            )
            put("capability_counts", counts(operations))
            put("capability_inventory_counts", counts(inventory))
        }
    }

    /** Retained execution progress is subordinate to the unchanged accepted child definitions. */
    private fun subordinateProof(row: JsonObject): JsonArray? {
        val contract = row["criterion_contract"] as? JsonObject ?: return null
        val definitions = (contract["proof_obligations"] as? JsonArray) ?: return null
        val evaluated = (row["proof_obligations"] as? JsonArray) ?: return null
        if (contract["id"] != row["id"] || definitions.size !in 1..12 || evaluated.size != definitions.size) return null
        val expected = definitions.filterIsInstance<JsonObject>()
        val observed = evaluated.filterIsInstance<JsonObject>()
        val identifiers = expected.map { (it["id"] as? JsonPrimitive)?.takeIf { value -> value.isString }?.content.orEmpty() }
        if (expected.size != definitions.size ||
            observed.size != evaluated.size ||
            identifiers.any { !it.matches(Regex("[a-f0-9]{24}")) } ||
            identifiers.distinct().size != identifiers.size ||
            observed.map { it.text("id") }.toSet() != identifiers.toSet()
        ) {
            return null
        }
        val definitionFields = setOf("id", "parent_criterion_id", "text", "phase", "evidence_producer", "depends_on", "condition_scope", "conditional", "execution_authority", "source")
        val phases = setOf("DIAGNOSIS", "REPORT", "CHANGE", "VALIDATION", "CONDITIONAL_RESOLUTION", "ACCEPTED_CONDITIONS")
        val receiptIds = (row["receipt_ids"] as? JsonArray).orEmpty().toSet()
        val completed = mutableSetOf<String>()
        val prior = mutableSetOf<String>()
        val retained = expected.map { definition ->
            val current = observed.singleOrNull { it["id"] == definition["id"] } ?: return null
            if (definition.keys != definitionFields ||
                definition["parent_criterion_id"] != row["id"] ||
                listOf("id", "parent_criterion_id", "text", "phase", "evidence_producer", "condition_scope", "source").any { (definition[it] as? JsonPrimitive)?.isString != true } ||
                definition.text("phase") !in phases ||
                definition.text("evidence_producer") !in GitHubAcceptanceContract.Producer.entries.map { it.name } ||
                definition["execution_authority"] != JsonPrimitive(false) ||
                definition["source"] != JsonPrimitive("SUBORDINATE_PROOF_OBLIGATION") ||
                definition["condition_scope"] != JsonPrimitive("COMPLETE_ORIGINAL_CRITERION") ||
                definition["conditional"] !in setOf(JsonPrimitive(true), JsonPrimitive(false)) ||
                definitionFields.any { field ->
                    current[field] != definition[field] && !(field == "text" && definition.text("text").length > 2048 && current[field] == null && current["text_from_criterion_contract"] == JsonPrimitive(true))
                }
            ) {
                return null
            }
            val dependencies = (definition["depends_on"] as? JsonArray) ?: return null
            if (dependencies.any { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content !in prior } || dependencies.distinct().size != dependencies.size) return null
            val pending = JsonArray(dependencies.filter { (it as JsonPrimitive).content !in completed })
            val state = current.text("acceptance_state")
            if (state !in State.entries.map { it.name } || current["pending_dependencies"] != pending || pending.isNotEmpty() && state != State.BLOCKED.name) return null
            val reason = (current["acceptance"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val links = current["receipt_ids"] as? JsonArray ?: return null
            if (links.any { it !in receiptIds || (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content?.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) != true } || links.distinct().size != links.size) return null
            val text = (definition["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (state == State.PASS.name) completed += definition.text("id")
            prior += definition.text("id")
            buildJsonObject {
                definition.filterKeys { it != "text" || text.length <= 2048 }.forEach { (key, value) -> put(key, value) }
                if (text.length > 2048) put("text_from_criterion_contract", true)
                put("acceptance_state", state)
                put("pending_dependencies", pending)
                put("acceptance", reason.take(512))
                put("receipt_ids", JsonArray(links.take(64)))
                val earlierCount = (current["receipt_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    ?.takeIf { current["receipt_ids_complete"] == JsonPrimitive(false) && it in (links.size + 1)..receiptIds.size }
                if (links.size > 64 || earlierCount != null) {
                    put("receipt_count", earlierCount ?: links.size)
                    put("receipt_ids_complete", false)
                }
            }
        }
        return JsonArray(retained)
    }

    /** This bounded source observation remains evidence, never a dispatch grant. */
    private fun taskSource(source: JsonObject?): JsonObject? {
        if (source == null ||
            listOf("schema", "selector", "request_digest", "repository", "head_sha", "base_sha", "head_observation_receipt_id", "selection_receipt_id", "authorization_source").any { (source[it] as? JsonPrimitive)?.isString != true } ||
            source["schema"] != JsonPrimitive("github.task-source-binding.v1") ||
            source["selector"] != JsonPrimitive("LATEST_OPEN_PR") ||
            source["authorization_source"] != JsonPrimitive("CURRENT_ACCEPTED_TASK_AND_DISPATCH_POLICY") ||
            source["changes_saved_workspace"] != JsonPrimitive(false) ||
            !source.text("request_digest").matches(Regex("[a-f0-9]{64}")) ||
            !source.text("repository").matches(Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) ||
            listOf("head_sha", "base_sha").any { !source.text(it).matches(Regex("[a-f0-9]{40}")) } ||
            (source["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } != true ||
            listOf("head_observation_receipt_id", "selection_receipt_id").any { !source.text(it).matches(Regex("[A-Za-z0-9_.:-]{1,128}")) } ||
            (source["binding"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { it.length in 1..1024 && it.none(Char::isISOControl) } != true ||
            (source["tool_connection"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { it.length <= 128 && it.none(Char::isISOControl) } != true ||
            source["branch"]?.let { it !is JsonPrimitive || !it.isString || !it.content.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._/+@-]{0,254}")) } == true
        ) {
            return null
        }
        source["read_base_shas"]?.let { value ->
            val revisions = value as? JsonArray ?: return null
            if (revisions.size !in 1..3 ||
                revisions.first() != source["base_sha"] ||
                revisions.distinct().size != revisions.size ||
                revisions.any { it !is JsonPrimitive || !it.isString || !it.content.matches(Regex("[a-f0-9]{40}")) }
            ) {
                return null
            }
        }
        return JsonObject(source.filterKeys { it in setOf("schema", "selector", "request_digest", "repository", "binding", "tool_connection", "pull_number", "branch", "head_sha", "base_sha", "read_base_shas", "head_observation_receipt_id", "selection_receipt_id", "authorization_source", "changes_saved_workspace") })
    }

    fun counts(rows: List<JsonObject>): JsonObject = buildJsonObject {
        val required = rows.filter { it["required"] == JsonPrimitive(true) }
        put("total", rows.size)
        put("required", required.size)
        put("excluded", rows.size - required.size)
        put("required_passed", required.count { it["state"] == JsonPrimitive(State.PASS.name) })
        put("required_state_counts", buildJsonObject { State.entries.forEach { state -> put(state.name, required.count { it["state"] == JsonPrimitive(state.name) }) } })
    }

    fun attach(value: JsonObject): JsonObject = attach(value, emptyMap())

    fun attach(value: JsonObject, receipts: Map<String, JsonObject>): JsonObject {
        val requirements = value["requirements"] as? JsonArray ?: JsonArray(emptyList())
        val capabilities = value["capabilities"] as? JsonArray ?: (value["test_checklist"] as? JsonObject)?.get("capabilities") as? JsonArray ?: JsonArray(emptyList())
        val ledger = snapshot(requirements, capabilities, value.text("request_digest").takeIf(String::isNotBlank))
        val pages = GitHubAcceptanceDiagnostics.pages(ledger, receipts)
        val diagnostics = pages.firstOrNull() ?: GitHubAcceptanceDiagnostics.snapshot(ledger, receipts)
        val knowledge = GitHubRepositoryKnowledge.snapshot(ledger, receipts)
        return JsonObject(
            value + (
                "acceptance_ledger" to JsonObject(
                    ledger + mapOf(
                        "diagnostic_projection" to diagnostics,
                        "diagnostic_pages" to JsonArray(pages),
                        "revision_evidence" to revisionEvidence(receipts),
                        "ci_diagnostic_evidence" to GitHubCiDiagnosticEvidence.ledger(receipts),
                        "repository_knowledge" to knowledge
                    )
                )
                )
        )
    }

    /** Receipt-linked revisions survive cache expiry; observation alone is never a test pass. */
    internal fun revisionEvidence(receipts: Map<String, JsonObject>): JsonObject {
        val rows = receipts.values.filter { it["trusted"] == JsonPrimitive(true) }.mapNotNull { receipt ->
            val sha = receipt.text("source_head_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return@mapNotNull null
            buildJsonObject {
                put("receipt_id", receipt.text("receipt_id"))
                put("source_head_sha", sha)
                put("success", receipt["success"] == JsonPrimitive(true))
                put("verification_eligible", receipt["verification_eligible"] != JsonPrimitive(false))
                put("epoch", receipt["epoch"] ?: kotlinx.serialization.json.JsonNull)
            }
        }
        return buildJsonObject {
            put("schema", "github.revision-evidence.v1")
            put("revision_state", if (rows.isEmpty()) "NOT_RECORDED" else "RECEIPT_LINKED")
            put("total", rows.size)
            put("retained", minOf(rows.size, 64))
            put("truncated", rows.size > 64)
            put("receipts", JsonArray(rows.takeLast(64)))
            put("proof_scope", "Observed revisions only. Test acceptance requires matching successful test receipts at that exact SHA.")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
