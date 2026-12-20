package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Encrypted, process-death-safe authorization. It never executes engineering writes. */
@Singleton
class GitHubPublicAuthCoordinator internal constructor(
    private val connections: ToolConnectionRepository,
    private val vault: SecretVault,
    private val configuration: GitHubPublicAuthConfiguration,
    private val clock: () -> Long = System::currentTimeMillis,
    private val clientFactory: () -> GitHubPublicAuthClient = { GitHubPublicAuthClient(http, configuration.brokerOrigin, configuration.callbackUri, configuration.clientId, clock) },
    private val accountIdentity: suspend (String) -> Account = { token ->
        val value = GitHubWorkspaceClient(token).execute("get_account", buildJsonObject {}).jsonObject
        Account(value.getValue("id").jsonPrimitive.content, value.getValue("login").jsonPrimitive.content, value["avatar_url"]?.jsonPrimitive?.content)
    },
    private val deviceRefresh: suspend (String, String) -> GitHubOAuthCredential = { clientId, refreshToken -> GitHubDeviceAuthClient(http).refresh(clientId, refreshToken) },
    private val activateWithRevokedGrants: suspend (String, suspend () -> Unit) -> Unit = { _, _ -> error("Tool permission revocation is unavailable; the replacement GitHub credential was not activated.") },
    private val temporaryReads: GitHubTemporaryReadClient = GitHubTemporaryReadClient(configuration.brokerOrigin)
) {
    @Inject constructor(connections: ToolConnectionRepository, vault: SecretVault, trust: dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore, consent: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore) : this(
        connections,
        vault,
        GitHubPublicAuthConfiguration.project(),
        activateWithRevokedGrants = { uid, activate -> dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareCredentialActivation(trust, consent, uid).activate(activate) }
    )

    @Serializable
    data class Account(val id: String, val login: String, val avatarUrl: String? = null)

    @Serializable
    private data class PendingRecord(val authorization: GitHubPublicAuthClient.Pending, val connection: ToolConnection, val ticket: String? = null) {
        override fun toString() = "Pending GitHub sign-in (redacted)"
    }

    @Serializable
    internal data class Session(
        val account: Account,
        val fingerprint: String,
        val clientId: String,
        val refreshToken: String? = null,
        val expiresAt: Long? = null,
        val refreshExpiresAt: Long? = null,
        val refreshState: String = "READY",
        val refreshOperationId: String? = null,
        val refreshMethod: String = "BROKER",
        val verifyAfterRestore: Boolean = false,
        val legacyFingerprint: String? = null,
        val legacyConnectionUpdatedAt: Long? = null,
        val legacyPermission: String? = null
    ) {
        override fun toString() = "Encrypted GitHub session (credentials redacted)"
    }

    private val pendingMutex = Mutex()
    private val credentialMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private fun credentialMutex(uid: String) = credentialMutexes.computeIfAbsent(uid) { Mutex() }
    private fun ToolConnection.matchesAuthorizationSnapshot(other: ToolConnection): Boolean =
        copy(createdAt = other.createdAt, updatedAt = other.updatedAt) == other

    fun canAuthorize(connection: ToolConnection): Boolean = connection.type == "GITHUB" && connection.authType == "OAUTH" && configuration.configured && runCatching { GitHubApiOrigins.fromEndpoint(connection.endpointUrl) == GitHubApiOrigins.GITHUB_COM }.getOrDefault(false) && (connection.oauthClientId.isNullOrBlank() || connection.oauthClientId == configuration.clientId)
    fun acceptsCallback(value: String) = configuration.acceptsCallback(value)

    suspend fun begin(connectionUid: String): String = pendingMutex.withLock {
        val existing = read(PENDING_REFERENCE, PendingRecord.serializer())
        check(existing == null || existing.authorization.expiresAt <= clock()) { "Complete or cancel the pending GitHub sign-in before starting another." }
        val connection = requireNotNull(connections.getConnection(connectionUid)) { "GitHub connection was removed." }
        check(canAuthorize(connection)) { "Public GitHub sign-in is not configured for this connection." }
        clientFactory().use { client ->
            val start = client.begin(connectionUid)
            check(connections.getConnection(connectionUid)?.matchesAuthorizationSnapshot(connection) == true) { "GitHub connection changed. Start sign-in again." }
            put(PENDING_REFERENCE, PendingRecord(start.pending, connection), PendingRecord.serializer())
            start.authorizationUri
        }
    }

    suspend fun pendingConnectionUid(): String? = pendingMutex.withLock {
        val pending = read(PENDING_REFERENCE, PendingRecord.serializer()) ?: return@withLock null
        if (pending.authorization.protocolVersion != 2 || pending.authorization.expiresAt <= clock() || pending.authorization.clientId != configuration.clientId || pending.authorization.brokerOrigin != configuration.brokerOrigin || pending.authorization.callbackUri != configuration.callbackUri || connections.getConnection(pending.connection.connectionUid)?.matchesAuthorizationSnapshot(pending.connection) != true) {
            vault.delete(PENDING_REFERENCE)
            return@withLock null
        }
        pending.connection.connectionUid
    }

    suspend fun cancel() = pendingMutex.withLock { vault.delete(PENDING_REFERENCE) }

    suspend fun disconnect(connectionUid: String) = pendingMutex.withLock {
        credentialMutex(connectionUid).withLock {
            dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock mutation@{
                val connection = connections.getConnection(connectionUid)?.takeIf { it.type == "GITHUB" } ?: return@mutation
                connections.upsertConnection(connection, clearCredential = true)
                vault.delete(sessionReference(connectionUid))
            }
            if (read(PENDING_REFERENCE, PendingRecord.serializer())?.connection?.connectionUid == connectionUid) vault.delete(PENDING_REFERENCE)
        }
    }

    suspend fun connectedAccount(connectionUid: String): Account? {
        val connection = connections.getConnection(connectionUid)?.takeIf { it.type == "GITHUB" } ?: return null
        val reference = connection.secretRef ?: return null
        val bytes = vault.read(reference) ?: return null
        return try {
            session(connectionUid)?.takeIf { it.fingerprint == fingerprint(bytes.decodeToString().trim()) }?.account
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun complete(callback: String): Account = pendingMutex.withLock {
        val pending = requireNotNull(read(PENDING_REFERENCE, PendingRecord.serializer())) { "No pending GitHub sign-in. Start again." }
        clientFactory().use { client ->
            val ticket = try {
                client.validateCallback(pending.authorization, callback)
            } catch (denied: GitHubPublicAuthClient.ConsentDenied) {
                vault.delete(PENDING_REFERENCE)
                throw denied
            }
            check(pending.ticket == null || pending.ticket == ticket) { "GitHub sign-in ticket changed. Reconnect." }
            val received = pending.copy(ticket = ticket)
            // Keep the opaque callback until credentials and account are saved.
            // A lost redemption response can be reconciled without replaying a code.
            put(PENDING_REFERENCE, received, PendingRecord.serializer())
            redeem(received, client)
        }
    }

    suspend fun canResumeAuthorization(): Boolean = pendingMutex.withLock {
        read(PENDING_REFERENCE, PendingRecord.serializer())?.let {
            it.ticket != null &&
                it.authorization.protocolVersion == 2 &&
                clock() < it.authorization.expiresAt &&
                it.authorization.clientId == configuration.clientId &&
                it.authorization.brokerOrigin == configuration.brokerOrigin &&
                it.authorization.callbackUri == configuration.callbackUri &&
                connections.getConnection(it.connection.connectionUid)?.matchesAuthorizationSnapshot(it.connection) == true
        } == true
    }

    suspend fun resumePendingAuthorization(): Account = pendingMutex.withLock {
        val pending = requireNotNull(read(PENDING_REFERENCE, PendingRecord.serializer())) { "No pending GitHub sign-in." }
        clientFactory().use { redeem(pending, it) }
    }

    private suspend fun redeem(pending: PendingRecord, client: GitHubPublicAuthClient): Account {
        val connection = pending.connection
        check(connections.getConnection(connection.connectionUid)?.matchesAuthorizationSnapshot(connection) == true) { "GitHub connection changed. Reconnect." }
        val credential = client.redeem(pending.authorization, requireNotNull(pending.ticket) { "Complete sign-in in the browser first." })
        return credentialMutex(connection.connectionUid).withLock {
            val account = verifyAccount(connection, credential.accessToken)
            save(connection, credential, account)
            vault.delete(PENDING_REFERENCE)
            account
        }
    }

    internal suspend fun completeDevice(connection: ToolConnection, clientId: String, credential: GitHubOAuthCredential): Account = credentialMutex(connection.connectionUid).withLock {
        check(connection.type == "GITHUB" && connection.authType == "OAUTH" && connections.getConnection(connection.connectionUid)?.matchesAuthorizationSnapshot(connection) == true && GitHubDeviceAuthClient.validClientId(clientId)) { "GitHub connection changed. Start sign-in again." }
        val account = verifyAccount(connection, credential.accessToken)
        save(connection, credential, account, clientId, "DEVICE")
        account
    }

    private suspend fun observedAccount(connection: ToolConnection, token: String): Account {
        val origins = GitHubApiOrigins.fromEndpoint(connection.endpointUrl)
        if (origins == GitHubApiOrigins.GITHUB_COM) return accountIdentity(token)
        val value = GitHubWorkspaceClient(token, apiOrigins = origins).execute("get_account", buildJsonObject {}).jsonObject
        return Account(value.getValue("id").jsonPrimitive.content, value.getValue("login").jsonPrimitive.content, value["avatar_url"]?.jsonPrimitive?.content)
    }

    private suspend fun verifyAccount(connection: ToolConnection, token: String): Account {
        val account = observedAccount(connection, token)
        require(account.id.matches(Regex("[1-9][0-9]{0,19}")) && account.login.matches(Regex("[A-Za-z0-9-]{1,39}"))) { "GitHub returned an invalid account identity." }
        val previous = session(connection.connectionUid)
        val binding = read(bindingReference(connection.connectionUid), Account.serializer()) ?: previous?.account
        check(binding == null || binding.id == account.id) { "This connection belongs to another GitHub account. Add a separate connection to keep repository access isolated." }
        if (connection.secretRef != null && binding == null) {
            val bytes = vault.read(connection.secretRef) ?: error("Create a new GitHub connection; the old account identity cannot be verified.")
            val previousAccount = try {
                observedAccount(connection, bytes.decodeToString().trim())
            } finally {
                bytes.fill(0)
            }
            check(previousAccount.id == account.id) { "This connection belongs to another GitHub account. Add a separate connection." }
        }
        return account
    }

    internal suspend fun session(connectionUid: String): Session? = read(sessionReference(connectionUid), Session.serializer())

    /** Bind a temporary read to the same verified account across OAuth rotation and network I/O. */
    internal suspend fun temporaryRead(connection: ToolConnection, expectedIdentity: String, arguments: Map<String, String>): JsonObject {
        val uid = connection.connectionUid
        val denied = "Reconnect this GitHub connection with the project GitHub App to use temporary reads."
        check(canAuthorize(connection) && connection.oauthClientId == configuration.clientId && connection.secretRef != null) { denied }
        suspend fun verifyBinding(): Session {
            val live = checkNotNull(connections.getConnection(uid)) { denied }
            check(live.matchesAuthorizationSnapshot(connection)) { denied }
            val verified = checkNotNull(session(uid)) { denied }
            check(verified.clientId == configuration.clientId && verified.refreshState == "READY") { denied }
            check(durableIdentity(uid) == expectedIdentity && connectedAccount(uid)?.id == verified.account.id) { denied }
            return verified
        }
        val accountId = verifyBinding().account.id
        val token = accessToken(connection)
        suspend fun verifyCredential() {
            val active = verifyBinding()
            check(active.account.id == accountId && !active.verifyAfterRestore && active.fingerprint == fingerprint(token)) { denied }
        }
        verifyCredential()
        val result = temporaryReads.read(token, accountId, arguments)
        verifyCredential()
        return result
    }

    /** A refresh interrupted after dispatch is never replayed automatically. */
    suspend fun accessToken(connection: ToolConnection): String = credentialMutex(connection.connectionUid).withLock {
        val liveConnection = requireNotNull(connections.getConnection(connection.connectionUid)) { "GitHub connection removed" }
        check(liveConnection.type == connection.type && liveConnection.authType == connection.authType && liveConnection.oauthClientId == connection.oauthClientId && liveConnection.endpointUrl == connection.endpointUrl && liveConnection.toolPolicy == connection.toolPolicy && liveConnection.approvedReadTools == connection.approvedReadTools) { "GitHub authorization configuration changed. Reload the current connection." }
        val reference = liveConnection.secretRef ?: error("Connect GitHub in Plugins/Tools before using private repositories or writes.")
        val bytes = vault.read(reference) ?: error("GitHub credential is missing. Reconnect GitHub.")
        val currentToken = try {
            bytes.decodeToString().trim()
        } finally {
            bytes.fill(0)
        }
        val session = session(liveConnection.connectionUid) ?: run {
            val binding = read(bindingReference(liveConnection.connectionUid), Account.serializer())
            if (binding != null) {
                val account = observedAccount(liveConnection, currentToken)
                check(account.id == binding.id) { "This GitHub connection belongs to another account. Add a separate liveConnection." }
                put(sessionReference(liveConnection.connectionUid), Session(account, fingerprint(currentToken), configuration.clientId), Session.serializer())
            }
            if (binding == null) {
                val account = observedAccount(liveConnection, currentToken)
                put(bindingReference(liveConnection.connectionUid), account, Account.serializer())
                put(sessionReference(liveConnection.connectionUid), Session(account, fingerprint(currentToken), configuration.clientId), Session.serializer())
            }
            GitHubSessionCaches.bind(currentToken, durableIdentity(liveConnection.connectionUid), GitHubApiOrigins.fromEndpoint(liveConnection.endpointUrl).hostIdentity)
            return@withLock currentToken
        }
        check(session.fingerprint == fingerprint(currentToken)) { "GitHub credentials changed. Reconnect to verify this account." }
        if (session.refreshToken != null || liveConnection.authType == "OAUTH") {
            check(liveConnection.authType == "OAUTH" && liveConnection.oauthClientId == session.clientId) { "GitHub App configuration changed. Reconnect to verify this client and account." }
        }
        val rejected = GitHubSessionCaches.authenticationForCredential(currentToken, GitHubApiOrigins.fromEndpoint(liveConnection.endpointUrl).hostIdentity).get()
        if (!rejected && (session.expiresAt == null || clock() + 60_000 < session.expiresAt)) {
            if (session.verifyAfterRestore) {
                val account = observedAccount(liveConnection, currentToken)
                check(account.id == session.account.id) { "Restored GitHub credentials belong to another account. Reconnect GitHub." }
                put(bindingReference(liveConnection.connectionUid), account, Account.serializer())
                put(sessionReference(liveConnection.connectionUid), session.copy(verifyAfterRestore = false), Session.serializer())
            }
            GitHubSessionCaches.bind(currentToken, durableIdentity(liveConnection.connectionUid), GitHubApiOrigins.fromEndpoint(liveConnection.endpointUrl).hostIdentity)
            return@withLock currentToken
        }
        val canRefresh = when (session.refreshMethod) {
            "DEVICE" -> GitHubDeviceAuthClient.validClientId(session.clientId)
            "BROKER" -> configuration.configured && session.clientId == configuration.clientId
            else -> false
        }
        check(canRefresh && session.refreshState == "READY" && session.refreshToken != null && (session.refreshExpiresAt == null || clock() < session.refreshExpiresAt)) { "GitHub authorization expired or refresh needs reconciliation. Reconnect GitHub." }
        val operationId = java.util.UUID.randomUUID().toString()
        val rotating = session.copy(refreshState = "REFRESHING", refreshOperationId = operationId)
        put(sessionReference(liveConnection.connectionUid), rotating, Session.serializer())
        try {
            val rotated = if (session.refreshMethod == "DEVICE") {
                deviceRefresh(session.clientId, session.refreshToken)
            } else {
                clientFactory().use { it.rotate(operationId, session.refreshToken) }
            }
            val account = observedAccount(liveConnection, rotated.accessToken)
            check(account.id == session.account.id) { "GitHub refresh changed account identity. Reconnect GitHub." }
            save(liveConnection, rotated, account, session.clientId, session.refreshMethod, newAuthorization = false)
            GitHubSessionCaches.bind(rotated.accessToken, durableIdentity(liveConnection.connectionUid), GitHubApiOrigins.fromEndpoint(liveConnection.endpointUrl).hostIdentity)
            rotated.accessToken
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                if (connections.getConnection(liveConnection.connectionUid)?.matchesAuthorizationSnapshot(liveConnection) == true && session(liveConnection.connectionUid)?.refreshOperationId == operationId) {
                    put(sessionReference(liveConnection.connectionUid), rotating.copy(refreshState = "REAUTH_REQUIRED"), Session.serializer())
                }
            }
            if (failure is CancellationException) throw failure
            error("GitHub credential refresh could not be verified. Reconnect GitHub; no engineering operation was repeated.")
        }
    }

    private suspend fun save(connection: ToolConnection, credential: GitHubOAuthCredential, account: Account, clientId: String = configuration.clientId, refreshMethod: String = "BROKER", newAuthorization: Boolean = true) = dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
        check(connections.getConnection(connection.connectionUid)?.matchesAuthorizationSnapshot(connection) == true) { "GitHub connection changed before credentials could be saved. Reconnect." }
        val activate: suspend () -> Unit = {
            check(connections.getConnection(connection.connectionUid)?.matchesAuthorizationSnapshot(connection) == true) { "GitHub connection changed while tool permissions were being revoked. Reconnect." }
            put(bindingReference(connection.connectionUid), account, Account.serializer())
            val bytes = credential.accessToken.encodeToByteArray()
            try {
                connections.upsertConnection(connection.copy(oauthClientId = clientId), credential = bytes)
            } finally {
                bytes.fill(0)
            }
            val previous = session(connection.connectionUid)
            val oldPermission = kotlinx.serialization.json.JsonArray(listOf(previous?.fingerprint.orEmpty(), connection.authType, connection.toolPolicy, connection.approvedReadTools, connection.endpointUrl.orEmpty()).map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
            put(sessionReference(connection.connectionUid), Session(account, fingerprint(credential.accessToken), clientId, credential.refreshToken, credential.expiresAt, credential.refreshExpiresAt, refreshMethod = refreshMethod, legacyFingerprint = previous?.legacyFingerprint ?: previous?.fingerprint, legacyConnectionUpdatedAt = previous?.legacyConnectionUpdatedAt ?: connection.updatedAt, legacyPermission = previous?.legacyPermission ?: oldPermission), Session.serializer())
        }
        // Browser, resumed and device-code sign-in share this complete activation fence.
        // The same-account automatic refresh above preserves existing grants.
        if (newAuthorization) activateWithRevokedGrants(connection.connectionUid, activate) else activate()
    }

    /** No refresh or network fallback: local indexing waits for a normal live admission. */
    internal suspend fun cachedPreparationToken(connection: ToolConnection): String? = credentialMutex(connection.connectionUid).withLock {
        val current = connections.getConnection(connection.connectionUid) ?: return@withLock null
        if (!current.matchesAuthorizationSnapshot(connection)) return@withLock null
        val reference = current.secretRef ?: return@withLock ""
        val verified = session(current.connectionUid) ?: return@withLock null
        if (verified.verifyAfterRestore || verified.refreshState != "READY" || verified.expiresAt?.let { clock() + 60_000 >= it } == true) return@withLock null
        if (current.authType == "OAUTH" && current.oauthClientId != verified.clientId) return@withLock null
        val bytes = vault.read(reference) ?: return@withLock null
        val retained = try {
            bytes.decodeToString().trim()
        } finally {
            bytes.fill(0)
        }
        if (verified.fingerprint != fingerprint(retained) || GitHubSessionCaches.authenticationForCredential(retained, GitHubApiOrigins.fromEndpoint(current.endpointUrl).hostIdentity).get()) return@withLock null
        retained
    }

    internal suspend fun durableIdentity(connectionUid: String): String {
        val account = requireNotNull(session(connectionUid)?.account) { "Verify the GitHub account before opening durable state." }
        val connection = requireNotNull(connections.getConnection(connectionUid)) { "GitHub connection removed" }
        return GitHubAuthorizationIdentity.scope(account.id, connectionUid, host = GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity)
    }

    internal suspend fun legacyCredentialIdentities(connectionUid: String): List<String> =
        session(connectionUid)?.let { listOfNotNull(it.legacyFingerprint, it.fingerprint).distinct() }.orEmpty()

    private suspend fun <T> read(reference: String, serializer: kotlinx.serialization.KSerializer<T>): T? {
        val bytes = vault.read(reference) ?: return null
        try {
            check(bytes.size <= 32_768) { "GitHub authorization record is invalid. Reconnect." }
            return runCatching { json.decodeFromString(serializer, bytes.decodeToString()) }.getOrElse { error("GitHub authorization record could not be read. Reconnect GitHub.") }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun <T> put(reference: String, value: T, serializer: kotlinx.serialization.KSerializer<T>) {
        val bytes = json.encodeToString(serializer, value).encodeToByteArray()
        try {
            vault.put(reference, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    companion object {
        private val http by lazy {
            HttpClient(OkHttp) {
                followRedirects = false
                expectSuccess = false
                engine { config { retryOnConnectionFailure(false) } }
            }
        }
        private val json = Json { ignoreUnknownKeys = false }
        internal const val PENDING_REFERENCE = "github-public-auth-pending"
        internal fun sessionReference(uid: String) = "github-oauth-session-" + fingerprint(uid)
        internal fun bindingReference(uid: String) = "github-account-binding-" + fingerprint(uid)
        internal fun fingerprint(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
