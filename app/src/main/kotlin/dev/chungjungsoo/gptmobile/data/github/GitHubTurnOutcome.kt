package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Decides how a delivered GitHub report ends.
 *
 * A read that GitHub refused leaves its criterion unverified, in the saved checkpoint and in the report. It
 * must not turn everything else that the task established into a failed run. This rule accepts only finished
 * read-only work whose every gap has a recorded reason outside the app. It never verifies a criterion.
 */
internal enum class GitHubTurnOutcome {
    DONE,
    DONE_WITH_GAPS,
    UNFINISHED;

    companion object {
        /** The durable acceptance state of [DONE_WITH_GAPS], next to the unchanged criterion counts. */
        const val ACCEPTANCE_STATE = "VERIFIED_WITH_GAPS"
        private val refused = setOf(403, 404)

        fun of(report: JsonObject): GitHubTurnOutcome = when {
            report["completion_verified"] == JsonPrimitive(true) -> DONE
            settledReadOnly(report) && (statusGaps(report).isNotEmpty() || conformance(report) != null) -> DONE_WITH_GAPS
            else -> UNFINISHED
        }

        /** Delivery is distinct from complete verification, including on an exported reply. */
        fun notice(report: JsonObject): String {
            val gaps = statusGaps(report)
            if (gaps.isNotEmpty()) {
                // Multiple observations may satisfy one requirement. Match the durable
                // export when the saved criteria include the unavailable policy.
                val total = requiredCriteria(report)?.takeIf { rows -> rows.any { it.text("state") == "BLOCKED" } }?.size
                    ?: (report["status_coverage"] as JsonArray).size
                val missing = gaps.joinToString(", ") { if (it == "Required-check policy") "the required-check policy" else it }
                return "Report ready · ${total - gaps.size} of $total checked. I couldn’t read $missing. Merge readiness remains unknown."
            }
            val summary = conformance(report) ?: return "Report ready."
            val open = summary.number("not_verified")
            return "Report ready · ${summary.number("verified")} of ${summary.number("requested")} checks passed. No checks failed. $open ${if (open == 1) "remains" else "remain"} unconfirmed."
        }

        private fun settledReadOnly(report: JsonObject): Boolean {
            val execution = report["execution_ledger"] as? JsonObject ?: return false
            val kinds = execution["observation_kinds"] as? JsonObject ?: return false
            return report["response_delivered"] == JsonPrimitive(true) &&
                report["evidence_retention_complete"] == JsonPrimitive(true) &&
                report["owned_descendants_settled"] != JsonPrimitive(false) &&
                report["verification_internal_error"] != JsonPrimitive(true) &&
                report["requires_reconciliation"] != JsonPrimitive(true) &&
                execution.number("unresolved_remote_outcomes") == 0 &&
                (execution["pending_approvals"] as? JsonArray)?.isEmpty() == true &&
                (execution.number("receipt_count") ?: 0) > 0 &&
                kinds.keys.containsAll(setOf("MUTATION_COMPLETED", "MUTATION_ACCEPTED", "MUTATION_VERIFIED")) &&
                kinds.filterKeys { it.startsWith("MUTATION_") || it in setOf("PROPOSAL_PREPARED", "PENDING_APPROVAL", "UNKNOWN_OUTCOME") }.values.all { it == JsonPrimitive(0) }
        }

        private fun requiredCriteria(report: JsonObject): List<JsonObject>? {
            val rows = (report["acceptance_ledger"] as? JsonObject)?.get("requirements") as? JsonArray ?: return null
            return rows.filterIsInstance<JsonObject>().filter { it["required"] != JsonPrimitive(false) }
        }

        /** Names of the missing status items, or nothing when even one of them lacks a recorded refusal. */
        private fun statusGaps(report: JsonObject): List<String> {
            if (report.text("task_kind") !in setOf("STATUS_HEALTH", "STATUS_SNAPSHOT")) return emptyList()
            val stop = report["stop_reason"] as? JsonObject ?: return emptyList()
            if (stop.text("code") != "STATUS_OBSERVATION_UNAVAILABLE" || stop.number("pending_continuations") != 0) return emptyList()
            val rows = report["status_coverage"] as? JsonArray ?: return emptyList()
            val items = rows.filterIsInstance<JsonObject>()
            if (items.size != rows.size ||
                items.distinctBy { it.text("item") }.size != items.size ||
                items.any { it.text("item").isBlank() || (it["item"] as? JsonPrimitive)?.isString != true || it["observed"] !in setOf(JsonPrimitive(true), JsonPrimitive(false)) }
            ) {
                return emptyList()
            }
            val missing = items.filter { it["observed"] == JsonPrimitive(false) }
            val required = requiredCriteria(report)
            if (required != null) {
                val open = required.filter { it.text("state") != "PASS" }
                if (open.size > missing.size ||
                    open.any {
                        it.text("state") != "BLOCKED" ||
                            "acceptance_mismatch" in it &&
                            it.text("acceptance_mismatch") != "MATCHING_OBSERVATION_INCOMPLETE"
                    }
                ) {
                    return emptyList()
                }
            }
            val explained = missing.all { row ->
                // A refusal on one endpoint cannot settle an outage on the other.
                // Older reports retained only the unavailable endpoint's HTTP code.
                if (row.text("item") != "Required-check policy") return@all false
                val statuses = listOf("branch_protection_http_status", "branch_rules_http_status").filter(row::containsKey)
                statuses.any { row.number(it) in refused } &&
                    statuses.all { row.number(it) in refused || row.number(it) == 200 } &&
                    listOf("branch_protection_observation", "branch_rules_observation").none {
                        it in row && row.text(it) !in setOf("ACCESS_DENIED", "NOT_FOUND_OR_INACCESSIBLE", "OBSERVED")
                    }
            }
            return if (missing.isEmpty() || missing.size == items.size || !explained) emptyList() else missing.map { it.text("item") }
        }

        /** The self-test ends when every requested check has a final result, none failed and most passed. */
        private fun conformance(report: JsonObject): JsonObject? {
            val result = (report["test_checklist"] as? JsonObject)?.get("conformance_report") as? JsonObject ?: return null
            val summary = result["verification_summary"] as? JsonObject ?: return null
            val counts = result["requested_counts"] as? JsonObject ?: return null
            val requested = summary.number("requested") ?: return null
            val verified = summary.number("verified") ?: return null
            return summary.takeIf {
                result["catalog_denominator_final"] == JsonPrimitive(true) &&
                    result["all_requested_capabilities_have_terminal_result"] == JsonPrimitive(true) &&
                    result.text("cleanup_status") == "NO_OWNED_RESOURCES_OBSERVED" &&
                    result.text("source_changes_made") == "NOT_OBSERVED" &&
                    summary.number("failed") == 0 &&
                    summary.number("cleanup_unverified_count") == 0 &&
                    listOf("FAILED", "INCONCLUSIVE", "CLEANUP_FAILED").all { counts.number(it) == 0 } &&
                    verified in 1 until requested &&
                    summary.number("not_verified") == requested - verified &&
                    verified > requested / 2
            }
        }

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    }
}
