package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffortController
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Optional work is bounded independently of the immutable task's required work and hard ceiling. */
internal object GitHubVerificationExecution {
    const val POLICY = "verification_execution_policy"
    const val PROGRESS = "verification_execution"
    const val PLAN = "evidence_plan"
    private const val POLICY_SCHEMA = "github.verification-execution-policy.v1"
    private const val PROGRESS_SCHEMA = "github.verification-execution.v1"
    private const val UNCHANGED_ROUNDS = 3

    /** Called only while accepting a new task. A missing legacy policy is never synthesized on resume. */
    fun accepted(effort: IntelligenceEffort?, hardCalls: Int, criteria: JsonArray): JsonObject? {
        if (effort == null) return null
        val required = criteria.filterIsInstance<JsonObject>().count { it["required"] != JsonPrimitive(false) && it.text("evidence_producer") != "EVIDENCE_REPORT" }
        return buildJsonObject {
            put("schema", POLICY_SCHEMA)
            put("effort", effort.name)
            put("optional_call_allowance", minOf(effort.optionalToolCalls, hardCalls.coerceAtLeast(0)))
            put("required_acquisition_minimum", required)
            put("acquisition_call_allowance", IntelligenceEffortController.toolAllowance(effort, hardCalls.coerceAtLeast(0), required))
            put("unchanged_round_limit", UNCHANGED_ROUNDS)
            put("optional_specialists", effort != IntelligenceEffort.PRO && effort != IntelligenceEffort.INSTANT)
            put("required_work_policy", "Required verification, reconciliation and cleanup retain their accepted allowance; this policy bounds optional acquisition and replanning only.")
            put("completion_policy", "Only the native acceptance verifier can complete a criterion.")
        }
    }

    fun policy(contract: JsonObject?): JsonObject? = (contract?.get(POLICY) as? JsonObject)?.takeIf {
        it["schema"] == JsonPrimitive(POLICY_SCHEMA) &&
            IntelligenceEffort.entries.any { effort -> effort.name == it.text("effort") } &&
            it.number("acquisition_call_allowance")?.let { calls -> calls >= 0 } == true &&
            it.number("unchanged_round_limit") == UNCHANGED_ROUNDS
    }

    /** Every accepted criterion is represented, including unmapped and conditional obligations. */
    fun plan(contract: JsonObject?, report: JsonObject?): JsonObject? {
        val accepted = contract ?: return null
        val compiled = accepted["acceptance_contract"] as? JsonObject ?: return null
        val criteria = compiled["criteria"] as? JsonArray ?: return null
        val verifiedReport = boundReport(accepted, report)
        val observed = (verifiedReport?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().groupBy { it.text("id") }
        val complete = criteria.isNotEmpty() &&
            criteria.all { value ->
                val criterion = value as? JsonObject ?: return@all false
                val assessment = observed[criterion.text("id")]?.singleOrNull()
                criterion["required"] == JsonPrimitive(false) || (assessment?.text("acceptance_state") ?: assessment?.text("status")) in completedStates
            }
        return buildJsonObject {
            put("schema", "github.evidence-plan.v1")
            accepted["binding"]?.let { put("binding", it) }
            accepted["request_digest"]?.let { put("request_digest", it) }
            put(
                "requirements",
                JsonArray(
                    criteria.filterIsInstance<JsonObject>().map { criterion ->
                        val assessment = observed[criterion.text("id")]?.singleOrNull()
                        buildJsonObject {
                            listOf("id", "text", "depends_on", "coverage_scope", "evidence_producer", "proof_route", "proof_obligations").forEach { key -> criterion[key]?.let { put(key, it) } }
                            put("required", criterion["required"] != JsonPrimitive(false))
                            put("state", assessment?.get("acceptance_state") ?: assessment?.get("status") ?: JsonPrimitive("NOT_TESTED"))
                            put("execution_authority", false)
                        }
                    }
                )
            )
            put("criterion_count", criteria.size)
            put("completion_verified", complete && verifiedReport?.get("completion_verified") == JsonPrimitive(true))
        }
    }

    fun nextRequirement(report: JsonObject?, evidencePlan: JsonObject?): JsonObject? {
        val current = if (evidencePlan == null) report else boundReport(evidencePlan, report)
        val reported = (current?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val planned = (evidencePlan?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val decision = (current?.get("next_action_decision") as? JsonObject)?.takeIf { it["mode"] == JsonPrimitive("ACTIVE") }
        val selected = decision?.text("criterion_digest")
        // A partial assessment may omit every unfinished criterion. Use the accepted
        // plan for missing or ambiguous rows and preserve dynamically frozen issue work.
        val byId = reported.groupBy { it.text("id") }
        val acceptedIds = planned.mapNotNull { it.text("id") }.toSet()
        val rows = planned.map { criterion ->
            byId[criterion.text("id")]?.singleOrNull()?.takeIf {
                (it["required"] != JsonPrimitive(false)) == (criterion["required"] != JsonPrimitive(false))
            } ?: criterion
        } + reported.filterNot { it.text("id") in acceptedIds }
        fun JsonObject.state() = text("acceptance_state") ?: text("state") ?: text("status")
        val pending = rows.filter { row -> row["required"] != JsonPrimitive(false) && row.state() !in completedStates }
        // A partial report may omit dependency edges. Preserve the accepted plan
        // as well as any live blockers and require unambiguous completion.
        val completedIds = rows.groupBy { it.text("id") }.mapNotNull { (id, matches) ->
            id?.takeIf { matches.singleOrNull()?.state() in completedStates }
        }.toSet()
        val plannedById = planned.groupBy { it.text("id") }
        fun available(row: JsonObject): Boolean {
            if (row.state() in setOf("BLOCKED", "WAITING_FOR_APPROVAL", "WAITING_FOR_INPUT") ||
                row["waiting_for_approval"] == JsonPrimitive(true) ||
                (row["pending_dependencies"] as? JsonArray).orEmpty().isNotEmpty()
            ) {
                return false
            }
            return (plannedById[row.text("id")].orEmpty() + listOf(row)).all { criterion ->
                val dependencies = criterion["depends_on"] ?: return@all true
                dependencies is JsonArray && dependencies.all { it is JsonPrimitive && it.isString && it.content in completedIds }
            }
        }
        // The native active decision still owns the next step when present.
        // Current decisions digest the criterion ID. Older saved decisions may
        // use its wording instead. Never substitute a text match for a known ID.
        val selectedById = if (selected == null) emptyList() else rows.filter { it.text("id")?.let(GitHubEvidenceBook::digest) == selected }
        val focused = if (selectedById.isNotEmpty()) {
            selectedById.singleOrNull()?.takeIf { it in pending }
        } else {
            pending.singleOrNull { row -> selected != null && (row.text("requirement") ?: row.text("text"))?.let(GitHubEvidenceBook::digest) == selected }
        }
        val next = focused
            ?: pending.firstOrNull(::available)
            ?: pending.firstOrNull() ?: return null
        val step = when (decision?.text("action")) {
            "RECONCILE" -> "Reconcile the previous operation before any retry."
            "WAIT" -> "Wait for the pending check or decision."
            "DISCOVER" -> "Check which authorized operations are available."
            else -> GitHubAcceptanceWork.step(next)?.action
        }
        return buildJsonObject {
            step?.let { put("next_step", it.take(280)) }
            put("execution_authority", false)
            next["id"]?.let { put("id", it) }
            (next.text("requirement") ?: next.text("text"))?.let { put("requirement", it.take(512)) }
            put("status", next.text("acceptance_state") ?: next.text("state") ?: next.text("status") ?: "NOT_TESTED")
            next["next_action"]?.let { put("next_action", it) }
            next["blocker_code"]?.let { put("blocker_code", it) }
        }
    }

    /** This never authorizes searches, retries or a new optional investigation. */
    fun mayFinishIssuedRead(progress: JsonObject): Boolean {
        val calls = progress.number("observed_calls") ?: return false
        return progress["schema"] == JsonPrimitive(PROGRESS_SCHEMA) &&
            progress["optional_work_allowed"] == JsonPrimitive(false) &&
            progress["stop_reason"] == JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS") &&
            calls > 0 &&
            progress["calls_at_stall"] == JsonPrimitive(calls) &&
            (progress.number("optional_acquisition_remaining") ?: 0) > 0
    }

    /** Durable counters count attempts, not only dispatched successes. Cached replays cannot renew them. */
    fun advance(contract: JsonObject, previous: JsonObject?, receipts: Map<String, JsonObject>, report: JsonObject?): JsonObject? {
        val policy = policy(contract) ?: return null
        val verifiedReport = boundReport(contract, report)
        val identity = buildJsonObject {
            contract["binding"]?.let { put("binding", it) }
            contract["request_digest"]?.let { put("request_digest", it) }
            put("policy_sha256", GitHubEvidenceBook.digest(policy.toString()))
        }
        val old = previous?.takeIf { it["schema"] == JsonPrimitive(PROGRESS_SCHEMA) && identity.all { (key, value) -> it[key] == value } }
        val invalid = previous != null && old == null
        val owned = receipts.filterValues { it["binding"] == contract["binding"] && !it.text("call_id").isNullOrBlank() && !it.text("tool").isNullOrBlank() }
        val calls = owned.values.mapNotNull { it.text("call_id") }.toSet().size
        val priorCalls = old?.number("observed_calls") ?: 0
        val advancedCalls = (calls - priorCalls).coerceAtLeast(0)
        val processed = (old?.get("processed_receipt_ids") as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().map { it.content }.toSet()
        val fresh = owned.filter { (id, row) -> id !in processed && row["trusted"] == JsonPrimitive(true) && row["verification_eligible"] == JsonPrimitive(true) && row["success"] == JsonPrimitive(true) }
        // Original receipt identities are immutable. Rechecking an unchanged
        // progress checkpoint must not rehash all retained source bodies.
        val evidence = fresh.values.mapNotNull(::materialEvidence).toSet()
        val oldEvidence = (old?.get("evidence_digests") as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().map { it.content }.toSet()
        val verified = (verifiedReport?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { (it.text("acceptance_state") ?: it.text("status")) in completedStates }.mapNotNull { it.text("id") }.toSet()
        val oldVerified = (old?.get("verified_ids") as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().map { it.content }.toSet()
        val advanced = (evidence - oldEvidence).isNotEmpty() || (verified - oldVerified).isNotEmpty()
        val unchanged = when {
            advanced -> 0
            advancedCalls > 0 -> ((old?.number("unchanged_rounds") ?: 0).toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            else -> old?.number("unchanged_rounds") ?: 0
        }
        val limit = requireNotNull(policy.number("acquisition_call_allowance"))
        val stop = when {
            invalid || calls < priorCalls -> "VERIFICATION_EXECUTION_STATE_CHANGED"
            old?.get("optional_work_allowed") == JsonPrimitive(false) -> old.text("stop_reason") ?: "OPTIONAL_WORK_NO_PROGRESS"
            calls >= limit -> "OPTIONAL_ACQUISITION_ALLOWANCE_REACHED"
            unchanged >= UNCHANGED_ROUNDS -> "OPTIONAL_WORK_NO_PROGRESS"
            else -> null
        }
        val evidencePlan = plan(contract, verifiedReport)
        return buildJsonObject {
            put("schema", PROGRESS_SCHEMA)
            identity.forEach { (key, value) -> put(key, value) }
            put("observed_calls", maxOf(calls, priorCalls))
            if (stop == "OPTIONAL_WORK_NO_PROGRESS") {
                // Preserve the first boundary across process death. Any later attempt
                // consumes the one chance to finish a previously issued source read.
                put("calls_at_stall", old?.number("calls_at_stall") ?: if (old?.get("optional_work_allowed") == JsonPrimitive(false)) priorCalls else calls)
            }
            put("acquisition_call_allowance", limit)
            put("optional_acquisition_remaining", (limit - maxOf(calls, priorCalls)).coerceAtLeast(0))
            put("unchanged_rounds", unchanged)
            put("unchanged_round_limit", UNCHANGED_ROUNDS)
            put("evidence_digests", JsonArray((oldEvidence + evidence).sorted().map(::JsonPrimitive)))
            put("processed_receipt_ids", JsonArray((processed + fresh.keys).sorted().map(::JsonPrimitive)))
            put("verified_ids", JsonArray((oldVerified + verified).sorted().map(::JsonPrimitive)))
            put("advanced", advanced)
            put("optional_work_allowed", stop == null)
            stop?.let { put("stop_reason", it) }
            evidencePlan?.let { put(PLAN, it) }
            nextRequirement(verifiedReport, evidencePlan)?.let { put("next_requirement", it) }
            put("required_verification_allowed", true)
            put("completion_verified", evidencePlan?.get("completion_verified") == JsonPrimitive(true))
        }
    }

    fun preview(progress: JsonObject): JsonObject = JsonObject(progress.filterKeys { it !in setOf("evidence_digests", "verified_ids", "processed_receipt_ids") })

    fun progressText(progress: JsonObject): String {
        val rows = ((progress[PLAN] as? JsonObject)?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["required"] != JsonPrimitive(false) }
        val verified = rows.filter { it.text("state") in completedStates }
        val findings = verified.takeLast(2).mapNotNull { it.text("text") }.joinToString("; ") { it.take(160) }
        val remaining = progress["next_requirement"] as? JsonObject
        val next = remaining?.text("requirement")
        return buildString {
            append("Verified ${verified.size} of ${rows.size} required outcomes.")
            if (findings.isNotBlank()) append(" Saved findings: $findings.")
            if (!next.isNullOrBlank()) append(" Next evidence: ${next.take(180)}.")
            remaining?.text("next_step")?.let { append(" ").append(it.take(280)) }
        }
    }

    /** Use the same configured outputs already admitted for claim verification and delivery. */
    fun finalizationReserve(verificationInput: Int, verificationOutput: Int, finalInput: Int, finalOutput: Int): Int =
        listOf(verificationInput, verificationOutput, finalInput, finalOutput).sumOf { it.coerceAtLeast(0).toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** Applied by the existing atomic invocation ledger, never merely as a steering prompt. */
    fun accountingCeiling(total: Int, contract: JsonObject?, role: String, reserve: Int): Int {
        if (total == Int.MAX_VALUE || policy(contract) == null || role in finalizationRoles) return total
        return (total.toLong().coerceAtLeast(0) - reserve.toLong().coerceAtLeast(0)).coerceAtLeast(0).toInt()
    }

    fun automaticSpecialists(contract: JsonObject?): Boolean = contract?.containsKey(POLICY) != true || policy(contract)?.get("optional_specialists") == JsonPrimitive(true)

    private fun boundReport(contract: JsonObject, report: JsonObject?): JsonObject? = report?.takeIf {
        it["binding"] == contract["binding"] && (it["request_digest"] == null || it["request_digest"] == contract["request_digest"])
    }

    private fun materialEvidence(receipt: JsonObject): String? {
        val result = receipt["result"] ?: return null
        val tool = receipt.text("tool")
        val arguments = receipt["arguments"] as? JsonObject
        val observation = if (tool != null && arguments != null && receipt["remote_mutation"] != JsonPrimitive(true)) {
            val execution = receipt["execution"] as? JsonObject
            GitHubReviewObservation.resolvedRevision(tool, arguments, execution) { result as? JsonObject }
                ?: GitHubReviewObservation.key(tool, arguments, execution) { result as? JsonObject }
        } else {
            null
        }
        val material = observation?.let(::JsonPrimitive) ?: material(result) ?: return null
        return GitHubEvidenceBook.digest(
            buildJsonObject {
                receipt["repository"]?.let { put("repository", it) }
                receipt["source_head_sha"]?.let { put("source_head_sha", it) }
                put("evidence", material)
            }.toString()
        )
    }

    /** Receipt IDs, clocks, cursors, cache hits and query rewrites alone are not new evidence. */
    private fun material(value: JsonElement): JsonElement? = when (value) {
        is JsonObject -> value.toSortedMap().mapNotNull { (key, item) ->
            if (key in materialFields) material(item)?.let { key to it } else null
        }.toMap().takeIf { it.isNotEmpty() }?.let(::JsonObject)
        is JsonArray -> value.mapNotNull(::material).takeIf { it.isNotEmpty() }?.let(::JsonArray)
        is JsonPrimitive -> value.takeIf { it.contentOrNull?.isNotBlank() == true && it != kotlinx.serialization.json.JsonNull }
    }

    private val completedStates = setOf("PASS", "PASSED", "RECOVERED")
    private val finalizationRoles = setOf("github-claim-extraction", "github-final-explanation", "github-review", "github-review-repair", "github-review-output-retry", "github-evidence-repair")
    private val materialFields = setOf(
        "data", "result", "items", "matches", "results", "search_results", "text_matches", "fragments", "fragment", "files", "source_excerpts", "source_ranges", "source_range", "source_observations", "path_observations", "observations", "issue", "pull_request", "commit", "tools", "contracts", "operations",
        "commit_sha", "head_sha", "base_sha", "sha", "source_sha256", "content_sha256", "path", "file", "filename", "previous_filename", "start_line", "end_line", "content_start_line", "content_end_line", "start_offset", "end_offset", "content_start_offset", "content_end_offset", "line", "lines", "text", "content", "excerpt", "quote", "patch", "diff", "hunk_headers", "additions", "deletions", "changes",
        "status", "conclusion", "error_code", "checks", "check_runs", "workflow_runs", "jobs", "tests", "failure", "number", "state", "name", "id", "body", "title", "run_attempt", "required_checks_state", "schema_fingerprint", "contract_version", "complete", "traversal_state"
    )
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.number(key: String): Int? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
}
