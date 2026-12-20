package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Only the app supplies the selected repository, its visibility and the read transport. */
internal class TemporaryGitHubTool(
    val operation: String,
    alias: String,
    private val repository: GitHubRepositoryContext,
    private val privateAccess: Boolean = false,
    private val read: suspend (Map<String, String>) -> JsonObject
) : AgentTool {
    init {
        require(operation in operations)
    }

    private val numberField = if (operation == "github_issue") "issue_number" else "pull_number"

    override val definition = AgentToolDefinition(
        name = "${operation}__$alias",
        description = when (operation) {
            "github_context" -> "Read repository status or list commits on the selected revision. Page applies only to commits."
            "github_read" -> "Read a file or directory at the selected revision. Use an empty path for the root. Request up to 200 lines starting at line 1 or later."
            else -> "List ${if (operation == "github_issue") "issues" else "pull requests"} by page. For headers or context, supply $numberField instead of page."
        },
        capabilities = setOf(AgentToolCapability.GITHUB),
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("required", JsonArray(listOf(JsonPrimitive(if (operation == "github_read") "path" else "action"))))
            put(
                "properties",
                buildJsonObject {
                    put("page", positiveInteger(MAX_PAGE))
                    if (operation == "github_read") {
                        put(
                            "path",
                            buildJsonObject {
                                put("type", "string")
                                put("maxLength", MAX_PATH)
                            }
                        )
                        put("start_line", positiveInteger(MAX_LINE))
                        put("end_line", positiveInteger(MAX_LINE))
                    } else {
                        val actions = if (operation == "github_context") listOf("status", "commits") else listOf("list", "headers", "context")
                        put(
                            "action",
                            buildJsonObject {
                                put("type", "string")
                                put("enum", JsonArray(actions.map(::JsonPrimitive)))
                            }
                        )
                        if (operation != "github_context") put(numberField, positiveInteger(Int.MAX_VALUE))
                    }
                }
            )
        }
    )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val request = try {
            request(arguments)
        } catch (_: IllegalArgumentException) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text("Use a supported read on the selected repository. Check the action and its required fields."),
                isError = true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false
            )
        }
        return try {
            AgentToolResult(callId, ToolResultContent.Json(read(request)), isError = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AgentToolResult(
                callId,
                ToolResultContent.Text("Temporary GitHub access is unavailable. Check GitHub App sign-in, installation on the selected repository, sharing permissions and the authorization service."),
                isError = true,
                errorCode = "GITHUB_TEMPORARY_ACCESS_UNAVAILABLE"
            )
        }
    }

    private fun request(arguments: JsonObject): Map<String, String> = buildMap {
        val fields = arguments.toMutableMap()
        fun text(key: String) = requireNotNull((fields.remove(key) as? JsonPrimitive)?.takeIf { it.isString }?.content)
        fun number(key: String, maximum: Int = Int.MAX_VALUE) = requireNotNull((fields.remove(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..maximum })
        fun selectedRef() {
            if ("ref" in fields) require(text("ref") == repository.ref)
            if (repository.ref.isNotBlank()) {
                require(safePath(repository.ref))
                put("ref", repository.ref)
            }
        }
        fun page() {
            if ("page" in fields) put("page", number("page", MAX_PAGE).toString())
        }

        // GitHubBoundRepositoryTool may add these after validating the model-facing schema.
        if ("owner" in fields || "repo" in fields) {
            require(text("owner").equals(repository.owner, true) && text("repo").equals(repository.repo, true))
        }
        require(repository.owner.matches(ownerName))
        require(repository.repo.matches(repositoryName) && repository.repo !in setOf(".", ".."))
        put("owner", repository.owner)
        put("repo", repository.repo)
        put("visibility", if (privateAccess) "private" else "public")
        when (operation) {
            "github_context" -> when (text("action")) {
                "status" -> put("action", "get_repository")
                "commits" -> {
                    put("action", "list_commits")
                    selectedRef()
                    page()
                }
                else -> throw IllegalArgumentException()
            }
            "github_issue", "github_pr" -> when (text("action")) {
                "list" -> {
                    put("action", if (operation == "github_issue") "list_issues" else "list_pull_requests")
                    page()
                }
                "headers", "context" -> {
                    put("action", if (operation == "github_issue") "get_issue" else "get_pull_request")
                    put("number", number(numberField).toString())
                }
                else -> throw IllegalArgumentException()
            }
            "github_read" -> {
                val path = text("path")
                require(path.isEmpty() || safePath(path))
                put("action", "get_file_contents")
                put("path", path)
                selectedRef()
                page()
                val start = if ("start_line" in fields) number("start_line", MAX_LINE) else null
                val end = if ("end_line" in fields) number("end_line", MAX_LINE) else null
                if (start != null || end != null) require(path.isNotEmpty() && (get("page") ?: "1") == "1")
                require(end == null || end - (start ?: 1) in 0..199)
                start?.let { put("start_line", it.toString()) }
                end?.let { put("end_line", it.toString()) }
            }
        }
        // Never forward unknown fields, including valid fields from another action.
        require(fields.isEmpty())
    }

    companion object {
        val operations = listOf("github_context", "github_issue", "github_pr", "github_read")
        private const val MAX_PAGE = 1000
        private const val MAX_LINE = 1_000_000
        private const val MAX_PATH = 1024
        private fun positiveInteger(maximum: Int) = buildJsonObject {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", maximum)
        }
        private val ownerName = Regex("[A-Za-z0-9-]{1,39}")
        private val repositoryName = Regex("[A-Za-z0-9_.-]{1,100}")
        private fun safePath(path: String) = path.length <= MAX_PATH &&
            path.none { it.isISOControl() || it in "\\:%?#" } &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }
    }
}
