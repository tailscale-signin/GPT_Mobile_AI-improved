package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Current native admission owns every invocation; source ranking never grants access or memory policy. */
@Singleton
class GitHubTaskContextRankerFactory internal constructor(
    private val rank: suspend (String, String, Map<String, String>) -> Map<String, Double>?
) {
    @Inject constructor(semantic: LocalSemanticMemory) : this(semantic::rankEngineering)

    internal fun create(
        context: GitHubConversationContext,
        connection: ToolConnection,
        memoryMode: GitHubEngineeringMemoryMode?,
        accountIdentity: String? = null,
        admitted: suspend () -> Boolean
    ): GitHubTaskContextRanking {
        val fallback = when (memoryMode) {
            null -> "ENGINEERING_MEMORY_POLICY_UNAVAILABLE"
            GitHubEngineeringMemoryMode.SESSION_ONLY -> "SESSION_ONLY_MEMORY_POLICY"
            else -> null
        }
        val restriction = when (memoryMode) {
            null -> GitHubTaskContextMemoryRestriction.POLICY_UNAVAILABLE
            GitHubEngineeringMemoryMode.SESSION_ONLY -> GitHubTaskContextMemoryRestriction.SESSION_ONLY
            else -> null
        }
        return GitHubTaskContextRanking(fallbackReason = fallback, memoryRestriction = restriction) { query, records, account ->
            if (fallback != null || account.isBlank() || accountIdentity != null && account != accountIdentity || connection.connectionUid != context.connectionUid || !admitted()) {
                null
            } else {
                val result = withTimeoutOrNull(750) { rank(query, semanticScope(context, connection, account), records) }
                result.takeIf { admitted() }
            }
        }
    }

    companion object {
        internal fun semanticScope(context: GitHubConversationContext, connection: ToolConnection, accountIdentity: String): String {
            require(accountIdentity.isNotBlank() && connection.connectionUid == context.connectionUid)
            val scope = buildJsonObject {
                put("account", accountIdentity)
                put("connection", connection.connectionUid)
                put("connection_revision", connection.updatedAt)
                put("permission", GitHubAuthorizationIdentity.permission(connection.authType, connection.toolPolicy, connection.approvedReadTools, connection.endpointUrl))
                put("repository", context.repository.fullName.lowercase())
                put("parser", PhoneRepositoryGraph.PARSER_VERSION)
                put("bundle", GitHubTaskContextBundle.VERSION)
            }
            return "github:source-ranges:" + GitHubRepositoryStateStore.digest(scope.toString())
        }
    }
}
