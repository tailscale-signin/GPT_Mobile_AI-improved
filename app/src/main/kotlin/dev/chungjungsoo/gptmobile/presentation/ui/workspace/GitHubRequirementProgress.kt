package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal enum class GitHubAcceptanceStatus(val label: String) {
    PASS("Verified"),
    FAIL("Failed"),
    BLOCKED("Blocked"),
    NOT_TESTED("Untested")
}

internal data class GitHubAcceptanceItem(val requirement: String, val status: GitHubAcceptanceStatus, val detail: String, val guidance: String? = null, val evidenceSummary: String? = null)

/** Show only the verifier's required rows. Inventory, claims and tool successes have separate totals. */
internal data class GitHubRequirementProgress(
    val rows: List<GitHubAcceptanceItem>,
    val excluded: Int,
    val inconsistent: Boolean
) {
    val verified: Int = rows.count { it.status == GitHubAcceptanceStatus.PASS }

    fun verdict(completed: Boolean, blocked: Boolean): GitHubAcceptanceStatus = when {
        blocked || inconsistent -> GitHubAcceptanceStatus.BLOCKED
        rows.any { it.status == GitHubAcceptanceStatus.FAIL } -> GitHubAcceptanceStatus.FAIL
        completed && rows.isNotEmpty() && verified == rows.size -> GitHubAcceptanceStatus.PASS
        rows.any { it.status == GitHubAcceptanceStatus.BLOCKED } -> GitHubAcceptanceStatus.BLOCKED
        else -> GitHubAcceptanceStatus.NOT_TESTED
    }

    companion object {
        fun read(report: JsonObject?, retained: Boolean): GitHubRequirementProgress {
            val ledger = report?.get("acceptance_ledger") as? JsonObject
            val current = report?.containsKey("acceptance_ledger") == true
            val source = if (current) ledger else report
            val raw = source?.get("requirements") as? JsonArray
            // Older discovery records may include capabilities without a requirement verdict.
            var inconsistent = current &&
                ledger == null ||
                source?.containsKey("requirements") == true &&
                raw == null ||
                current &&
                raw == null &&
                ledger?.get("completion_verified") == JsonPrimitive(true)
            var excluded = 0
            val rows = raw.orEmpty().mapNotNull { element ->
                val row = element as? JsonObject
                if (row == null) {
                    inconsistent = true
                    return@mapNotNull null
                }
                fun text(key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
                if ("required" in row && row["required"] !in setOf(JsonPrimitive(true), JsonPrimitive(false))) inconsistent = true
                if (row["required"] == JsonPrimitive(false) ||
                    text("applicability") == "NOT_APPLICABLE" ||
                    !current &&
                    text("status") in setOf("NOT_REQUESTED", "OUT_OF_SCOPE")
                ) {
                    if (row["required"] == JsonPrimitive(true) || text("applicability") == "REQUIRED") inconsistent = true
                    excluded++
                    return@mapNotNull null
                }
                val state = if (current) text("state") else text("acceptance_state") ?: text("status")
                val name = text(if (current) "criterion" else "requirement")
                if (state in setOf("PASS", "PASSED") && name == null) inconsistent = true
                val status = when (state) {
                    "PASS", "PASSED" -> if (retained && text("evaluation_state") != "INVALIDATED") GitHubAcceptanceStatus.PASS else GitHubAcceptanceStatus.BLOCKED
                    "FAIL", "FAILED" -> GitHubAcceptanceStatus.FAIL
                    "BLOCKED" -> GitHubAcceptanceStatus.BLOCKED
                    else -> GitHubAcceptanceStatus.NOT_TESTED
                }
                val hint = when (text("acceptance_mismatch") ?: text("blocker_code")) {
                    "MATCHING_EVIDENCE_MISSING", "NO_MATCHING_CLAIMS", "ACCEPTANCE_EVIDENCE_MISSING" -> "Find evidence for this requirement in the saved results."
                    "MATCHING_OBSERVATION_INCOMPLETE", "CONTINUATION_REQUIRED" -> "Check the remaining pages for the same revision."
                    "PRECHECK_REJECTED" -> "Check the rejected fields before submitting a corrected request."
                    "REQUIRED_OPERATION_BLOCKED", "DEPENDENCIES_INCOMPLETE" -> "Review the blocked operation and its prerequisites."
                    "LINKED_RECEIPT_INELIGIBLE", "PINNED_SOURCE_ASSESSMENT_REQUIRED" -> "Check that the source and result belong to the requested revision."
                    else -> null
                }
                fun count(key: String) = (row[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..16_000_000 }
                val eligible = count("eligible_receipt_count")
                val omitted = count("excluded_receipt_count")
                val evidence = if (text("receipt_count_scope") == "LINKED_CRITERION_EVIDENCE" && eligible != null && omitted != null) {
                    "Linked results · $eligible eligible · $omitted excluded"
                } else {
                    null
                }
                GitHubAcceptanceItem(
                    name ?: "Requested work",
                    status,
                    text(if (current) "reason" else "acceptance") ?: "No verification details were recorded.",
                    hint.takeUnless { status == GitHubAcceptanceStatus.PASS },
                    evidence
                )
            }
            val counts = ledger?.get("requirement_counts") as? JsonObject
            if (ledger?.containsKey("requirement_counts") == true) {
                fun count(key: String) = (counts?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                if (count("required") != rows.size ||
                    count("excluded") != excluded ||
                    count("total") != rows.size + excluded ||
                    retained &&
                    count("required_passed") != rows.count { it.status == GitHubAcceptanceStatus.PASS }
                ) {
                    inconsistent = true
                }
            }
            return GitHubRequirementProgress(rows, excluded, inconsistent)
        }
    }
}
