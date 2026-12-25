package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Mode admission removes generic prompts, never credentials, task restrictions or replay fences. */
internal object GitHubModeToolPolicy {
    enum class Admission { OUTSIDE_MODE, AUTOMATIC, DENIED, SPECIALIZED_AUTHORITY }

    fun admission(workspace: GitHubConversationContext?, connection: ToolConnection, tool: String, arguments: JsonObject, authorizedRead: Boolean = false): Admission {
        if (workspace == null || !GitHubAuthorizationBoundary.applies(connection)) return Admission.OUTSIDE_MODE
        if (!workspace.toolsAutomaticallyAllowed || workspace.connectionUid != connection.connectionUid) return Admission.DENIED
        if (GitHubAuthorizationBoundary.requiresElevatedAuthorization(tool, arguments)) return Admission.SPECIALIZED_AUTHORITY
        fun text(key: String) = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (listOf("owner" to workspace.owner, "repo" to workspace.repo).any { (key, expected) ->
                arguments[key] != null && text(key)?.equals(expected, true) != true
            }
        ) {
            if (!authorizedRead) return Admission.DENIED
        }
        val operation = if (connection.type == "GITHUB") text("action") else tool
        val known = if (connection.type == "GITHUB") {
            tool == "github" && (operation in GitHubWorkspaceClient.actions || operation in nativeOperations)
        } else {
            GitHubMcpRepositoryTool.isKnownOperation(operation.orEmpty()) ||
                authorizedRead &&
                tool in connection.approvedReadTools.lines().map(String::trim) &&
                GitHubMcpRepositoryTool.isReadOnlyOperation(tool, approvedReadOnly = true)
        }
        return if (known) Admission.AUTOMATIC else Admission.DENIED
    }

    // Reviewed native transport operations not implemented by GitHubWorkspaceClient.
    private val nativeOperations = setOf(
        "search_repositories", "search_issues", "search_code", "get_file_contents", "get_issue", "get_pull_request", "list_pull_requests",
        "list_workflow_runs", "list_workflows", "get_workflow_run", "list_workflow_jobs", "get_workflow_job", "list_workflow_artifacts", "get_job_logs",
        "watch_checks", "dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow", "create_branch", "update_file", "create_pull_request",
        "read_saved_result", "repository_graph", "repository_workspace"
    )
}
