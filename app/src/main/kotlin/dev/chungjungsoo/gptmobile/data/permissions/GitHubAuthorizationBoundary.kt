package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import java.net.URI
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Ordinary tool trust is never an administrative GitHub authorization. */
internal object GitHubAuthorizationBoundary {
    const val READ_APPROVAL_PREFIX = "GitHub read · safe to retry\n"
    const val EXACT_APPROVAL_PREFIX = "GitHub action · exact approval required\n"
    const val LIFECYCLE_APPROVAL_PREFIX = EXACT_APPROVAL_PREFIX + "High-risk repository operation\n"

    fun applies(connection: ToolConnection): Boolean = connection.type == "GITHUB" ||
        (
            connection.type == "MCP" &&
                runCatching {
                    val uri = URI(connection.endpointUrl.orEmpty())
                    uri.scheme.equals("https", true) && (uri.host.equals("api.githubcopilot.com", true) || uri.host.equals("api.github.com", true) && uri.path.orEmpty().startsWith("/mcp"))
                }.getOrDefault(false)
            )

    /** Native reviewed reads may be repeated with a fresh invocation after a timeout.
     * This is replay classification, never a grant of permission. */
    fun isReplayableRead(tool: String, arguments: JsonObject): Boolean {
        if (tool.substringBefore("__") == "repository_workspace" || tool == "github" && arguments["action"] == JsonPrimitive("repository_workspace")) {
            val action = arguments[if (tool == "github") "workspace_action" else "action"] as? JsonPrimitive
            return action?.content in setOf("catalog", "status")
        }
        val graphAction = graphAction(tool, arguments)
        if (graphAction != null) {
            return (graphAction as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.let(dev.chungjungsoo.gptmobile.data.github.RepositoryGraphOperationCatalog::find)?.replayableRead == true
        }
        val native = if (tool == "github") {
            arguments
        } else {
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return false
        }
        val action = (native["action"] as? JsonPrimitive)?.content ?: return false
        if (action == "watch_checks") {
            val timeout = native["wait_timeout_seconds"] as? JsonPrimitive
            return timeout != null && !timeout.isString && timeout.content.toIntOrNull() in 1..dev.chungjungsoo.gptmobile.data.github.GitHubBoundedCheckWait.MAX_SECONDS
        }
        return action in dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient.readActions ||
            action in setOf(
                "read_saved_result", "search_repositories", "search_issues", "search_code", "get_file_contents",
                "get_issue", "get_pull_request", "list_pull_requests", "list_workflow_runs", "list_workflows",
                "get_workflow_run", "list_workflow_jobs", "get_workflow_job", "list_workflow_artifacts", "get_job_logs"
            )
    }

    /** Local graph preparation may use a read grant; its saved state never authorizes a replay. */
    fun isLocalGraphIndexing(tool: String, arguments: JsonObject): Boolean =
        (graphAction(tool, arguments) as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.let(dev.chungjungsoo.gptmobile.data.github.RepositoryGraphOperationCatalog::find)?.effect ==
            dev.chungjungsoo.gptmobile.data.github.RepositoryGraphOperationCatalog.Effect.INDEX_PREPARATION

    private fun graphAction(tool: String, arguments: JsonObject): JsonElement? = if (tool.substringBefore("__") == "repository_graph") {
        arguments["action"]
    } else {
        arguments["graph_action"].takeIf { tool == "github" && arguments["action"] == JsonPrimitive("repository_graph") }
    }

    /** Selecting a mutable branch changes subsequent engineering destinations. */
    fun isBranchSelection(tool: String, arguments: JsonObject): Boolean {
        val native = if (tool == "github") arguments else dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return false
        val action = (native["action"] as? JsonPrimitive)?.content
        val ref = (native["ref"] as? JsonPrimitive)?.content.orEmpty()
        return action in setOf("resolve_context", "task_context") && ref.isNotBlank() && !ref.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}"))
    }

    /** A staged draft can use a read grant only while it cannot publish a commit. */
    fun isLocalPatchStaging(tool: String, arguments: JsonObject): Boolean {
        val native = if (tool == "github") arguments else dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return false
        return native["action"] == JsonPrimitive("stage_patch") &&
            (native["commit_immediately"] == null || native["commit_immediately"] == JsonPrimitive(false))
    }

    /** Only the resolver's native descriptor can opt in; an MCP name or annotation cannot. */
    fun isNativeRepositoryLifecycle(connection: ToolConnection, tool: String, arguments: JsonObject, nativeGitHub: Boolean): Boolean =
        nativeGitHub &&
            connection.type == "GITHUB" &&
            tool == "github" &&
            (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.writes

    /** Critical identities precede the bounded generic preview and are never silently truncated. */
    fun repositoryLifecyclePreview(arguments: JsonObject): String = buildString {
        val fields = listOf(
            "Operation" to "action",
            "Destination owner" to "destination_owner",
            "Destination repository" to "destination_repo",
            "Owner type" to "owner_type",
            "Visibility" to "visibility",
            "Source owner" to "source_owner",
            "Source repository" to "source_repo",
            "Source ref" to "source_ref",
            "Pinned source commit" to "source_commit_sha",
            "Copy mode" to "copy_mode",
            "Initialize repository" to "auto_init",
            "Default branch only" to "default_branch_only",
            "Include LFS" to "include_lfs",
            "Reviewed destination head" to "expected_head_sha"
        )
        fields.forEach { (label, name) ->
            val value = arguments[name] ?: return@forEach
            if (value !is JsonPrimitive || value.toString().length > 1024) {
                throw ToolAuthorizationRejected("INVALID_ARGUMENTS", "$label cannot be reviewed exactly. Supply a bounded scalar value before requesting repository approval. No request was sent.")
            }
            append(label).append(": ").append(value.toString()).append('\n')
        }
    }

    fun requiresElevatedAuthorization(tool: String, arguments: JsonObject): Boolean {
        val operation = if (tool == "github") (arguments["action"] as? JsonPrimitive)?.content.orEmpty() else tool.substringAfterLast("__")
        val method = (arguments["method"] as? JsonPrimitive)?.content.orEmpty()
        val action = (arguments["action"] as? JsonPrimitive)?.content.orEmpty()
        val names = listOf(operation, method, action).map { it.lowercase() }
        return names.any { name ->
            if (name.contains("secret")) return@any true
            if (listOf("get_", "list_", "inspect_").any(name::startsWith)) return@any false
            name.contains("collaborator") ||
                name.contains("permission") ||
                name.contains("branch_protection") ||
                name.contains("ruleset") ||
                name in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.writes ||
                name in setOf("create", "fork", "import", "clone") &&
                tool.substringBefore("__") == "github_repository" ||
                name in setOf("update_repository", "delete_repository", "transfer_repository", "archive_repository", "edit_repository", "set_repository_settings", "create_repository_variable", "update_repository_variable", "delete_repository_variable", "create_org", "update_org", "delete_org")
        }
    }
}

internal val ToolApproval.requiresExactConfirmation: Boolean
    get() = argumentPreview.startsWith(GitHubAuthorizationBoundary.EXACT_APPROVAL_PREFIX)

internal val ToolApproval.isRepositoryLifecycleApproval: Boolean
    get() = argumentPreview.startsWith(GitHubAuthorizationBoundary.LIFECYCLE_APPROVAL_PREFIX)

internal val ToolApproval.isReplayableGitHubRead: Boolean
    get() = argumentPreview.startsWith(GitHubAuthorizationBoundary.READ_APPROVAL_PREFIX)
