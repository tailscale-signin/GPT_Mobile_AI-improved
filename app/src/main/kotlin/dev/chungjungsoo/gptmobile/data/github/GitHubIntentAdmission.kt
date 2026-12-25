package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Additional original-task restrictions at the existing tool admission boundary. */
internal object GitHubIntentAdmission {
    fun rejection(contract: JsonObject, tool: String, arguments: JsonObject, deferRetainedTargets: Boolean = false, nativeMergeGuarded: Boolean = true): String? {
        val family = tool.substringBefore("__")
        val native = if (family == "github") arguments else GitHubOperationTool.nativeArguments(tool, arguments)
        val action = (native?.get("action") as? JsonPrimitive)?.contentOrNull
        val args = native ?: arguments
        if (action in setOf("dispatch_workflow", "rerun_workflow", "rerun_failed_jobs") && GitHubTaskIntent.hasNonVerificationRestrictions(contract)) return "TASK_INTENT_EFFECTS_UNVERIFIED"
        fun text(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun number(kind: String, key: String) = GitHubTaskIntent.target(kind, listOf(text(key)).filter(String::isNotBlank))
        val selected = when (action) {
            "merge_pull_request", "update_pull_request" -> number("PR", "pull_number")
            "update_issue" -> number("ISSUE", "issue_number")
            "update_milestone" -> number("MILESTONE", "milestone_number")
            "remove_issue_dependency" -> GitHubTaskIntent.target("DEPENDENCY")
            "pr_remove_label", "issue_remove_label" -> GitHubTaskIntent.target("LABEL")
            "pr_remove_assignees", "issue_remove_assignees" -> GitHubTaskIntent.target("ASSIGNEE")
            "pr_remove_reaction", "issue_remove_reaction" -> GitHubTaskIntent.target("REACTION")
            "pr_remove_reviewers" -> GitHubTaskIntent.target("REVIEWER")
            "delete_release" -> GitHubTaskIntent.target("RELEASE")
            "delete_tag" -> GitHubTaskIntent.target("TAG")
            "delete_branch", "delete_fixture_branch" -> GitHubTaskIntent.target("BRANCH")
            "delete_file" -> GitHubTaskIntent.target("PATH", listOf(text("path")).filter(String::isNotBlank))
            else -> GitHubTaskIntent.target("ALL")
        }
        val operations = when {
            action == "stage_patch" && args["commit_immediately"] == JsonPrimitive(true) -> listOf("SOURCE_CHANGE", "COMMIT", "PUSH")
            family == "github_stage_patch" || action == "stage_patch" -> listOf("SOURCE_CHANGE")
            action in setOf("commit_files", "commit_staged_patch", "update_file") -> listOf("SOURCE_CHANGE", "COMMIT", "PUSH")
            action in setOf("agent_merge_enable", "agent_merge_update") -> listOf("SOURCE_CHANGE", "COMMIT", "PUSH", "DELETE")
            action == "copilot_create_task" -> listOf("SOURCE_CHANGE", "COMMIT", "PUSH", "DELETE") + if (args["create_pull_request"] == JsonPrimitive(true)) listOf("CREATE_PR") else emptyList()
            action in setOf("create_branch", "create_tag") -> listOf("PUSH")
            action == "create_pull_request" -> listOf("CREATE_PR")
            action in setOf("merge_pull_request", "pr_enable_auto_merge") -> listOf("MERGE")
            action == "mark_ready_for_review" -> listOf("PUBLISH_PR")
            action in setOf("publish_release", "create_release", "update_release", "upload_release_asset") -> listOf("RELEASE")
            action in setOf("delete_branch", "delete_fixture_branch", "delete_release", "delete_tag", "delete_file", "remove_issue_dependency", "pr_remove_label", "issue_remove_label", "pr_remove_assignees", "issue_remove_assignees", "pr_remove_reaction", "issue_remove_reaction", "pr_remove_reviewers") -> listOf("DELETE")
            action in setOf("update_issue", "update_pull_request", "update_milestone") && text("state") == "closed" -> listOf("CLOSE")
            action in setOf("dispatch_workflow", "rerun_workflow", "rerun_failed_jobs") -> listOf("VERIFY")
            else -> emptyList()
        }
        // Stage IDs and delegated tasks do not authorize caller-supplied path
        // summaries. Only fields consumed as actual edits select paths here.
        val files = when (action) {
            "commit_files" -> args["files"] as? JsonArray
            "stage_patch" -> args["edits"] as? JsonArray
            else -> null
        }
        val paths = (
            files.orEmpty().filterIsInstance<JsonObject>().mapNotNull { (it["path"] as? JsonPrimitive)?.contentOrNull } + when {
                action == "update_file" -> listOf(text("path").trim().removePrefix("/"))
                action == "stage_patch" -> listOf(text("target_file"))
                else -> emptyList()
            }
            ).filter(String::isNotBlank).distinct()
        val deferredStage = deferRetainedTargets && paths.isEmpty() && (action == "commit_staged_patch" || action == "stage_patch" && text("restore_stage_id").isNotBlank())
        for (operation in operations) {
            if (operation == "SOURCE_CHANGE" && paths.isNotEmpty()) {
                for (path in paths) GitHubTaskIntent.rejection(contract, operation, GitHubTaskIntent.target("PATH", listOf(path)))?.let { return it }
            } else {
                // Native merge independently requires a complete successful CI
                // inventory at its exact head/base immediately before dispatch.
                val guarded = if (nativeMergeGuarded && action == "merge_pull_request") setOf("CI_PASSED") else emptySet()
                val checked = if (deferredStage && operation == "SOURCE_CHANGE") GitHubTaskIntent.withoutPathRestrictions(contract) else contract
                GitHubTaskIntent.rejection(checked, operation, selected, guarded)?.let { return it }
            }
        }
        for (file in files.orEmpty().filterIsInstance<JsonObject>()) {
            if (file["delete"] == JsonPrimitive(true)) {
                val path = (file["path"] as? JsonPrimitive)?.contentOrNull ?: continue
                GitHubTaskIntent.rejection(contract, "DELETE", GitHubTaskIntent.target("PATH", listOf(path)))?.let { return it }
            }
        }
        return null
    }
}
