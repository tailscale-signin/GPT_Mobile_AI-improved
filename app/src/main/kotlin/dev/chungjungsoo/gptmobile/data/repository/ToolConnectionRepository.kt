package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.database.dao.AgentToolBindingWithConnection
import dev.chungjungsoo.gptmobile.data.database.dao.ToolConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope
import dev.chungjungsoo.gptmobile.data.security.EndpointSecrets
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.inject.Inject

data class ToolBindingSelection(
    val connectionUid: String,
    val toolName: String
)

class ToolConnectionRepository internal constructor(
    private val toolConnectionDao: ToolConnectionDao,
    private val secretVault: SecretVault,
    private val bindingUidGenerator: (String, String?, String) -> String
) {
    @Inject constructor(
        toolConnectionDao: ToolConnectionDao,
        secretVault: SecretVault
    ) : this(toolConnectionDao, secretVault, ::stableBindingUid)

    suspend fun listConnections(): List<ToolConnection> = toolConnectionDao.listConnections().map { connection ->
        val protected = EndpointSecrets.protect(connection, secretVault)
        if (protected != connection) toolConnectionDao.upsertConnection(protected)
        protected
    }

    suspend fun getAllConnections(): List<ToolConnection> = listConnections()

    suspend fun getConnection(connectionUid: String): ToolConnection? = listConnections().firstOrNull { it.connectionUid == connectionUid }

    internal suspend fun gitHubWriteRisk(connection: ToolConnection): GitHubCredentialScope.Risk =
        inspectGitHubCredential(connection, GitHubCredentialScope::risk) ?: GitHubCredentialScope.Risk.UNCONFIRMED

    internal suspend fun gitHubWriteBlock(connection: ToolConnection): GitHubCredentialScope.WriteBlock? {
        val reason = inspectGitHubCredential(connection, GitHubCredentialScope::blockReason) ?: return null
        return GitHubCredentialScope.WriteBlock(GitHubApiOrigins.fromEndpoint(connection.endpointUrl).authorization, reason)
    }

    /** Expose only a classification or a fixed permission description. Never return the vault copy. */
    private suspend fun <T> inspectGitHubCredential(connection: ToolConnection, inspect: (String, ByteArray) -> T): T? {
        val bytes = connection.secretRef?.let { secretVault.read(it) } ?: return null
        return try {
            inspect(GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun upsertConnection(
        connection: ToolConnection,
        credential: ByteArray? = null,
        clearCredential: Boolean = false
    ) {
        // Endpoint protection can write query values to the vault, so validate
        // GitHub credential replacements before either persistence boundary.
        val gitHubHost = if (credential != null && connection.type == ToolConnectionType.GITHUB) {
            try {
                dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity
            } catch (error: Exception) {
                credential.fill(0)
                throw error
            }
        } else {
            null
        }
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val protected = EndpointSecrets.protect(connection, secretVault)
        require(!(credential != null && clearCredential)) { "Credential replacement and clear are mutually exclusive." }
        val previous = toolConnectionDao.getConnection(connection.connectionUid)
        val previousSecretRef = previous?.secretRef
        when {
            clearCredential -> {
                toolConnectionDao.upsertConnection(protected.copy(secretRef = null))
                previousSecretRef?.let { secretVault.delete(it) }
                if (connection.type == ToolConnectionType.GITHUB) secretVault.delete(connectionSecretRef(connection.connectionUid))
                val sessionReference = dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.sessionReference(connection.connectionUid)
                if (connection.type == ToolConnectionType.GITHUB || previous?.type == ToolConnectionType.GITHUB || sessionReference in secretVault.references()) secretVault.delete(sessionReference)
            }

            credential == null -> {
                toolConnectionDao.upsertConnection(protected.copy(secretRef = previousSecretRef))
            }

            else -> replaceCredential(protected, credential, previousSecretRef, gitHubHost)
        }
        if (previous?.type == ToolConnectionType.GITHUB || protected.type == ToolConnectionType.GITHUB) {
            dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.connectionChanged()
        }
        if (previous?.type == ToolConnectionType.GITHUB && protected.type != ToolConnectionType.GITHUB) secretVault.delete(dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.sessionReference(connection.connectionUid))
        if (previous != null && dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.recognizes(previous) && (previous.endpointUrl != protected.endpointUrl || previous.alias != protected.alias)) secretVault.delete(dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.reference(previous))
    }

    suspend fun deleteConnection(connectionUid: String) {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val previous = toolConnectionDao.getConnection(connectionUid)
        val secretRef = previous?.secretRef
        toolConnectionDao.deleteConnectionByUid(connectionUid)
        if (previous?.type == ToolConnectionType.GITHUB) dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.connectionChanged()
        previous?.takeIf(dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant::recognizes)?.let { secretVault.delete(dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.reference(it)) }
        secretRef?.let { secretVault.delete(it) }
        val references = secretVault.references()
        val sessionReference = dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.sessionReference(connectionUid)
        val bindingReference = dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.bindingReference(connectionUid)
        if (previous?.type == ToolConnectionType.GITHUB || sessionReference in references) secretVault.delete(sessionReference)
        if (previous?.type == ToolConnectionType.GITHUB || bindingReference in references) secretVault.delete(bindingReference)
        if (previous?.type == ToolConnectionType.GITHUB && secretRef != connectionSecretRef(connectionUid)) secretVault.delete(connectionSecretRef(connectionUid))
        secretVault.delete(mcpOAuthPendingSecretRef(connectionUid))
        secretVault.delete(EndpointSecrets.reference(connectionUid))
    }

    suspend fun listBindingsByProfile(profileUid: String): List<AgentToolBinding> = toolConnectionDao.listBindingsByProfile(profileUid)

    suspend fun listBindingsWithConnections(profileUid: String): List<AgentToolBindingWithConnection> {
        listConnections()
        return toolConnectionDao.listBindingsWithConnections(profileUid)
    }

    suspend fun replaceWebSearchBinding(profileUid: String, connectionUid: String) {
        requireSearchConnection(connectionUid)
        toolConnectionDao.replaceWebSearchBinding(newBinding(profileUid, connectionUid, WEB_SEARCH_TOOL))
    }

    suspend fun replaceWebSearchBindings(profileUid: String, connectionUids: Set<String>) {
        connectionUids.forEach { requireSearchConnection(it) }
        toolConnectionDao.replaceWebSearchBindings(profileUid, connectionUids.sorted().map { newBinding(profileUid, it, WEB_SEARCH_TOOL) })
    }

    suspend fun removeWebSearchBinding(profileUid: String) {
        toolConnectionDao.removeWebSearchBinding(profileUid)
    }

    suspend fun setReadUrlBinding(profileUid: String, enabled: Boolean) {
        setBuiltInToolBinding(profileUid, BuiltInAgentTool.READ_URL, enabled)
    }

    suspend fun setBuiltInToolBinding(profileUid: String, toolName: String, enabled: Boolean) {
        require(
            toolName in setOf(
                BuiltInAgentTool.READ_URL,
                BuiltInAgentTool.READ_FILE_SLICE,
                BuiltInAgentTool.DEVICE_LOCATION,
                BuiltInAgentTool.CALCULATE_EXPRESSION,
                BuiltInAgentTool.GITHUB,
                BuiltInAgentTool.CURRENT_DATE
            )
        ) { "Unknown built-in tool: $toolName" }
        toolConnectionDao.setBuiltInBinding(profileUid, toolName, if (enabled) newBinding(profileUid, null, toolName) else null)
    }

    suspend fun replaceMcpToolBindings(profileUid: String, selections: List<ToolBindingSelection>) {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        requireMcpSelections(selections)
        toolConnectionDao.replaceMcpBindings(
            profileUid = profileUid,
            bindings = selections.map { newBinding(profileUid, it.connectionUid, it.toolName) }
        )
    }

    private suspend fun replaceCredential(
        connection: ToolConnection,
        credential: ByteArray,
        previousSecretRef: String?,
        gitHubHost: String?
    ) {
        val secretRef = connectionSecretRef(connection.connectionUid)
        var previousBytes: ByteArray? = null
        try {
            previousBytes = previousSecretRef?.let { secretVault.read(it) }
            try {
                storeVerified(secretRef, credential)
                toolConnectionDao.upsertConnection(connection.copy(secretRef = secretRef))
                if (previousSecretRef != null && previousSecretRef != secretRef) {
                    secretVault.delete(previousSecretRef)
                }
                if (gitHubHost != null) {
                    secretVault.delete(dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.sessionReference(connection.connectionUid))
                    dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.credentialReconnected(credential.toString(StandardCharsets.UTF_8), gitHubHost)
                }
            } catch (error: Exception) {
                restoreCredential(secretRef, previousSecretRef, previousBytes)
                throw error
            }
        } finally {
            credential.fill(0)
            previousBytes?.fill(0)
        }
    }

    private suspend fun restoreCredential(
        secretRef: String,
        previousSecretRef: String?,
        previousBytes: ByteArray?
    ) {
        if (previousSecretRef != null && previousBytes != null) {
            secretVault.put(previousSecretRef, previousBytes)
            if (previousSecretRef != secretRef) {
                secretVault.delete(secretRef)
            }
        } else {
            secretVault.delete(secretRef)
        }
    }

    private suspend fun storeVerified(secretRef: String, secret: ByteArray) {
        secretVault.put(secretRef, secret)
        val verified = secretVault.read(secretRef)
        try {
            check(verified != null && verified.contentEquals(secret)) { "Credential verification failed." }
        } finally {
            verified?.fill(0)
        }
    }

    private fun newBinding(
        profileUid: String,
        connectionUid: String?,
        toolName: String
    ) = AgentToolBinding(
        bindingUid = bindingUidGenerator(profileUid, connectionUid, toolName),
        profileUid = profileUid,
        connectionUid = connectionUid,
        toolName = toolName
    )

    private suspend fun requireSearchConnection(connectionUid: String) {
        val connection = toolConnectionDao.getConnection(connectionUid)
        require(connection?.type in WEB_SEARCH_TYPES) { "Web search binding requires an existing search connection." }
    }

    private suspend fun requireMcpSelections(selections: List<ToolBindingSelection>) {
        require(selections.all { it.toolName.isNotBlank() }) { "MCP tool names must be nonblank." }
        val connectionUids = selections.map { it.connectionUid }.distinct()
        if (connectionUids.isEmpty()) return
        val connections = toolConnectionDao.getConnectionsByUids(connectionUids).associateBy { it.connectionUid }
        require(connectionUids.all { connections[it]?.type == ToolConnectionType.MCP }) { "MCP bindings require existing MCP connections." }
    }

    private fun connectionSecretRef(connectionUid: String): String = "connection_$connectionUid"

    private companion object {
        const val WEB_SEARCH_TOOL = "web_search"
        val WEB_SEARCH_TYPES = ToolConnectionType.WEB_SEARCH_TYPES
    }
}

internal fun mcpOAuthPendingSecretRef(connectionUid: String): String = "mcp_oauth_pending_$connectionUid"

private fun stableBindingUid(
    profileUid: String,
    connectionUid: String?,
    toolName: String
): String {
    val key = "$profileUid|${connectionUid ?: "builtin"}|$toolName"
    return UUID.nameUUIDFromBytes(key.toByteArray(StandardCharsets.UTF_8)).toString()
}
