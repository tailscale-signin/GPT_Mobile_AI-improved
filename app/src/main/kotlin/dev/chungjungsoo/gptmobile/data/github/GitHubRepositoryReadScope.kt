package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Trusted wrapper metadata from the accepted request; model arguments cannot create this scope. */
internal class GitHubRepositoryReadScope(
    private val repository: GitHubRepositoryContext,
    private val readSources: Set<String>,
    private val operation: String,
    private val schema: JsonObject,
    arguments: JsonObject,
    private val native: Boolean,
    private val connectionMatches: Boolean = true,
    private val approvedReadOnly: Boolean = false
) : AbstractCoroutineContextElement(Key) {
    private val nativeAction = (if (operation.substringBefore("__") == "github") arguments else GitHubOperationTool.nativeArguments(operation, arguments))?.get("action")

    fun permits(workspace: GitHubConversationContext, connection: ToolConnection, tool: String, arguments: JsonObject, suppliedSchema: JsonObject?): Boolean {
        if (!connectionMatches ||
            workspace.connectionUid != connection.connectionUid ||
            !repository.owner.equals(workspace.owner, true) ||
            !repository.repo.equals(workspace.repo, true)
        ) {
            return false
        }
        if (suppliedSchema == null || ScopedToolGrant.canonicalHash(schema) != ScopedToolGrant.canonicalHash(suppliedSchema)) return false
        fun text(key: String) = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val read = if (native) {
            if (connection.type != "GITHUB" || tool != "github") return false
            val action = text("action") ?: return false
            nativeAction == arguments["action"] && GitHubTargetPolicy.isReadAction(action)
        } else {
            if (connection.type != "MCP" || operation != tool) return false
            val savedRead = approvedReadOnly && tool in connection.approvedReadTools.lines().map(String::trim)
            GitHubMcpRepositoryTool.isReadOnlyOperation(operation, savedRead)
        }
        if (!read) return false
        val owner = text("owner") ?: return false
        val repo = text("repo") ?: return false
        return owner.equals(repository.owner, true) &&
            repo.equals(repository.repo, true) ||
            "$owner/$repo".lowercase(java.util.Locale.ROOT) in readSources
    }

    companion object Key : CoroutineContext.Key<GitHubRepositoryReadScope> {
        suspend fun current(): GitHubRepositoryReadScope? = currentCoroutineContext()[Key]
    }
}
