package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Declared non-qualified boundaries. Any unexpected feature path fails this host run. */
internal object CriterionHostPorts {
    var absentRepositoryLifecycleChecks = 0
    var absentRecoveryChecks = 0

    fun unavailable(name: String): Nothing = error("Unqualified criterion-host boundary reached: $name")

    fun noRepositoryLifecycle(requirement: String) {
        check(GitHubRepositoryLifecycle.intent(requirement) == null) { "Repository lifecycle is outside this host suite" }
        absentRepositoryLifecycleChecks++
    }

    fun absentReconciliations(receipts: Map<String, JsonObject>): Set<String> {
        // This existing suite has native source reads and issue write/readback only.
        // It does not establish any remote reconciliation proof. Reject a fixture
        // expansion instead of silently claiming an unexecuted recovery path.
        for (receipt in receipts.values) {
            check(receipt["tool"] == JsonPrimitive("github")) { "Recovery port accepts only the suite's original native GitHub receipts" }
            val arguments = receipt["arguments"] as? JsonObject ?: error("Native arguments required")
            check(arguments["action"] in setOf(JsonPrimitive("read_ranges"), JsonPrimitive("update_issue"), JsonPrimitive("issue_context"))) { "Recovery path is outside this host suite" }
            val result = receipt["result"] as? JsonObject ?: error("Native result required")
            check(listOf("reconciled", "reconciliation", "recovery", "execution").none { it in result }) { "Recovery proof is outside this host suite" }
        }
        absentRecoveryChecks++
        return emptySet()
    }
}

internal object GitHubRepositoryAcceptance {
    fun evaluate(requirement: String, acceptance: JsonObject, receipts: Map<String, JsonObject>, now: Long): GitHubOperationAcceptance.Assessment? {
        CriterionHostPorts.noRepositoryLifecycle(requirement)
        return null
    }
}

internal object GitHubComparisonCoverage {
    data class Coverage(val receipts: Map<String, JsonObject>, val complete: Boolean)
    fun observe(receipts: Map<String, JsonObject>, comparison: (JsonObject) -> Boolean): Coverage? = CriterionHostPorts.unavailable("comparison traversal")
}

internal object GitHubIssueRemediation {
    fun publishedRevision(receipt: JsonObject): String? = CriterionHostPorts.unavailable("semantic implementation proof")
}

internal object GitHubApprovalBinding {
    fun dedupeKey(chatId: Int, repository: String, branch: String, expectedHeadSha: String, patchDigest: String, taskId: String): String = CriterionHostPorts.unavailable("approval binding/UI")
}

internal object GitHubStatusRequest {
    fun matches(task: String): Boolean = CriterionHostPorts.unavailable("status request projection")
}

internal object GitHubTestChecklist {
    fun integration(task: String): Boolean = CriterionHostPorts.unavailable("integration checklist projection")
}
