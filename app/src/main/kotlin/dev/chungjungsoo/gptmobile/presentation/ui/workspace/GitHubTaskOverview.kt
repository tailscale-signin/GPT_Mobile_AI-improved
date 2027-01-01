package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Accepted task data only. Changing the workspace picker cannot rename work already in progress. */
internal data class GitHubTaskOverview(
    val repository: String,
    val target: String,
    val commit: String?,
    val selecting: Boolean,
    val next: String,
    val requirement: String?,
    val working: Boolean
) {
    companion object {
        fun project(target: JsonObject?, run: AgentRun, snapshot: GitHubWorkflowSnapshot, verification: JsonObject?): GitHubTaskOverview? {
            if (target?.get("schema") != JsonPrimitive("github.task-target.v1") || target["execution_authority"] != JsonPrimitive(false)) return null
            val repository = target.text("repository")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) } ?: return null
            if (target.text("binding")?.matches(Regex("[a-f0-9]{64}")) != true || target.text("request_digest")?.matches(Regex("[a-f0-9]{64}")) != true) return null
            if (verification?.get("binding") != null && verification["binding"] != target["binding"]) return null
            val selecting = target.text("state") == "AWAITING_PULL_SELECTION"
            if (!selecting && target.text("state") != "BOUND") return null
            val branch = target.text("branch")?.take(200)
            val pull = (target["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
            val commit = target.text("head_sha")?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
            val identity = when {
                selecting -> "Selecting the latest PR…"
                pull != null && !branch.isNullOrBlank() -> "PR #$pull · $branch"
                pull != null -> "PR #$pull"
                !branch.isNullOrBlank() -> branch
                else -> "Accepted repository"
            }
            val next = next(snapshot, selecting)
            val retainedNext = verification?.get("next_requirement") as? JsonObject
            val required = snapshot.criteria.firstOrNull { it.status != GitHubAcceptanceStatus.PASS }
            // A retained suggestion cannot replace the actual unmet required row.
            val requirement = required?.requirement?.take(1_000)
                ?: retainedNext?.text("requirement")?.take(1_000)?.takeIf { snapshot.criteria.isEmpty() && !snapshot.inconsistentRequirements }
            return GitHubTaskOverview(
                repository,
                identity,
                commit.takeUnless { selecting },
                selecting,
                next,
                requirement,
                run.status == AgentRunStatus.RUNNING && !snapshot.approvalRequired && !snapshot.reconciliationRequired && !snapshot.inconsistentRequirements && !snapshot.authorityReviewAvailable && snapshot.effectiveRecoveryAction != "WAIT_PROVIDER_DEADLINE"
            )
        }

        fun next(snapshot: GitHubWorkflowSnapshot, selecting: Boolean = false): String = when {
            snapshot.reconciliationRequired -> "Review the saved operation before continuing."
            snapshot.approvalRequired -> "Review the proposed changes."
            snapshot.inconsistentRequirements -> "Review the saved verification details."
            snapshot.authorityReviewAvailable -> "Review the saved profile and connection."
            snapshot.effectiveRecoveryAction == "WAIT_PROVIDER_DEADLINE" -> "Wait for the saved provider deadline."
            selecting -> "Confirm the newest eligible PR from its complete inventory."
            snapshot.acceptance == GitHubAcceptanceStatus.PASS -> "All requested requirements are verified."
            else -> snapshot.criteria.firstOrNull { it.status != GitHubAcceptanceStatus.PASS }?.guidance
                ?: if (snapshot.criteria.isEmpty()) "Prepare the requirements and their evidence plan." else "Check the first unfinished requirement against its evidence."
        }

        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotBlank() }
    }
}
