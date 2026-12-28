package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDiagnostics
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceWork
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubIssueRemediation
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestCompletion
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A schema-selection hint from accepted progress, never an execution plan or authorization. */
internal object GitHubRequirementToolFocus {
    data class Focus(val identity: String, val query: String, val operations: List<String>, val actions: Map<String, String>, val criterion: String, val stage: String)

    fun next(checkpoint: JsonObject?): Focus? {
        if (checkpoint == null || GitHubAcceptanceWork.verifiedComplete(checkpoint)) return null
        return fromRows(GitHubAcceptanceWork.outstanding(checkpoint).filterNot(GitHubAcceptanceWork::deferred))
    }

    internal fun fromRows(rows: List<JsonObject>): Focus? {
        val intake = rows.firstOrNull { it.text("id") == GitHubRequestCompletion.id(GitHubIssueRemediation.INVENTORY_REQUIREMENT) }
        if (intake != null) return focus(intake, "ISSUE_INVENTORY", "List the complete open issue inventory", listOf("github_issue"), mapOf("github_issue" to "list"))
        for (row in rows) {
            val prerequisite = when (row.text("blocker_code")) {
                "ISSUE_ID_REQUIRED" -> Triple("github_issue", "list", "Read the issue inventory to obtain the missing observed issue identity.")
                "PULL_REQUEST_ID_REQUIRED" -> Triple("github_pr", "list", "Read the pull request inventory to obtain the missing observed pull request identity.")
                "WORKFLOW_RUN_OR_JOB_REQUIRED" -> Triple("github_ci", "runs", "Read workflow runs at the accepted revision before choosing an observed run and job.")
                "RELEASE_OR_TAG_REQUIRED" -> Triple("github_release", "list", "Read the release inventory before selecting the observed release or tag.")
                "REPOSITORY_INPUT_REQUIRED" -> Triple("github_context", "status", "Observe the accepted repository revision before preparing dependent evidence.")
                "GRAPH_INDEX_REQUIRED", "GRAPH_INDEX_UNCONFIRMED" -> Triple("repository_graph", "status", "Read the existing graph status at the accepted revision before preparing or resuming an index.")
                else -> null
            }
            if (prerequisite != null) return focus(row, "PREREQUISITE", prerequisite.third, listOf(prerequisite.first), mapOf(prerequisite.first to prerequisite.second))
        }
        // Specific unfinished issue phases are actionable before the encompassing
        // bulk objective. An independently blocked group does not hide another group.
        val phases = rows.mapNotNull { row ->
            val phase = (row["issue_phases"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstOrNull { state(it) != "PASS" }
            phase?.let { row to it }
        }.sortedBy { (_, phase) -> state(phase) == "BLOCKED" }
        for ((row, phase) in phases) {
            when (phase.text("stage")) {
                "DIAGNOSIS" -> return focus(row, "DIAGNOSIS", "Inspect this issue report and pinned source", listOf("github_issue", "github_read", "github_search"), mapOf("github_issue" to "context"))
                "ACTION" -> return focus(row, "ACTION", "Verify the published change explicitly references this issue before considering closure", listOf("github_context", "github_diff", "github_issue"), mapOf("github_context" to "commits"))
                "CHANGE" -> return focus(row, "CHANGE", "Prepare and commit the issue repair or targeted diagnostics", listOf("github_stage_patch", "github_commit", "github_read"))
                "TEST" -> return focus(row, "TEST", "Inspect workflow runs and test jobs at the published revision", listOf("github_ci", "github_context"))
                "CLOSURE" -> return focus(row, "CLOSURE", "Read the issue, apply the authorized guarded update, and read back its state", listOf("github_issue"))
            }
        }
        for (row in rows) {
            val id = row.text("id")
            val operation = id.substringBefore(':').githubOperationFamily()
            val action = id.substringAfter(':', "")
            if (operation in GitHubOperationTool.names && action.isNotBlank() && GitHubActionSchema.project(GitHubOperationTool.definition(operation), action) != null) {
                return focus(row, "OPERATION:$operation:$action", "$operation $action", listOf(operation), mapOf(operation to action))
            }
            val criterion = row.text("criterion").ifBlank { row.text("requirement") }.take(2048)
            GitHubAcceptanceWork.step(row)?.let { step ->
                return focus(row, "ACCEPTANCE_GAP", step.action, step.tools)
            }
            when (GitHubAcceptanceDiagnostics.category(criterion)) {
                "CI_OBSERVATION", "CI_VERIFICATION" -> return focus(row, "CI", "Observe workflow runs, jobs and exact revision checks", listOf("github_ci", "github_context"))
                "BUILD_REVISION_BINDING" -> return focus(row, "REVISION", "Read the current repository revision and branch", listOf("github_context"), mapOf("github_context" to "resolve"))
                "REPOSITORY_GRAPH" -> return focus(row, "GRAPH", "Inspect the selected repository graph", listOf("repository_graph", "repository_workspace"))
                "FIXTURE_LIFECYCLE" -> return focus(row, "FIXTURE", "Inspect retained owned fixture recovery before cleanup", listOf("github_context", "github_commit"), mapOf("github_context" to "recovery"))
                "REPOSITORY_LIFECYCLE" -> return focus(row, "REPOSITORY", "Observe the authorized repository lifecycle operation", listOf("github_repository"))
                "AUTHORIZED_CATALOG" -> return focus(row, "CATALOG", "Inspect the authorized tool inventory", emptyList())
                else -> {
                    val operations = GitHubOperationTool.taskTools(criterion).toList()
                    if (operations.isNotEmpty()) return focus(row, "REQUIREMENT", criterion, operations)
                }
            }
        }
        return null
    }

    private fun focus(row: JsonObject, step: String, query: String, operations: List<String>, actions: Map<String, String> = emptyMap()): Focus {
        // A broad family can contain mutations. For a recoverable proof gap,
        // identify the concrete read contracts rather than reopening that family.
        val recoveryActions = if (GitHubAcceptanceWork.recoverableProofGap(row) ||
            step == "ACCEPTANCE_GAP" &&
            GitHubAcceptanceWork.readOnlyGap(row)
        ) {
            when (GitHubAcceptanceWork.pendingProducer(row)) {
                "COMPARISON_OBSERVATION", "DIFF_REVIEW" -> mapOf("github_pr" to "context", "github_context" to "changes")
                "REVISION_AND_TESTS", "REGRESSION_AND_TESTS" -> mapOf("github_context" to "status", "github_ci" to "runs")
                "VALIDATION_JOBS" -> mapOf("github_ci" to "runs")
                "REQUEST_SPECIFIC" -> if (step == "ACCEPTANCE_GAP") {
                    mapOf("github_issue" to "context", "github_ci" to "runs")
                } else {
                    emptyMap()
                }
                "DRAFT_PULL_REQUEST" -> mapOf("github_pr" to "list")
                else -> when (step) {
                    "CI" -> mapOf("github_ci" to "runs", "github_context" to "checks")
                    "GRAPH" -> mapOf("repository_graph" to "status", "repository_workspace" to "status")
                    else -> emptyMap()
                }
            }
        } else {
            emptyMap()
        }
        val selected = (recoveryActions.filterKeys { it in operations } + actions)
        return Focus(GitHubEvidenceBook.digest(row.text("id") + "|" + step + "|" + query), query, operations, selected, row.text("id"), step)
    }
    private fun state(row: JsonObject) = row.text("state").ifBlank { row.text("acceptance_state").ifBlank { row.text("status") } }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
