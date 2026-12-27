package dev.chungjungsoo.gptmobile.data.permissions

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

enum class ToolPolicy { READ_ONLY, ASK_WRITES, TRUSTED }

@Entity(tableName = "tool_approvals", indices = [Index("runId"), Index("state")])
data class ToolApproval(
    @PrimaryKey val id: String,
    val runId: String,
    val connection: String,
    val tool: String,
    val argumentHash: String,
    val argumentPreview: String = "",
    val state: String = "PENDING",
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface ToolApprovalDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(value: ToolApproval): Long

    @Query("SELECT * FROM tool_approvals WHERE state = 'PENDING' ORDER BY createdAt")
    fun pending(): Flow<List<ToolApproval>>

    @Query("SELECT * FROM tool_approvals WHERE state IN ('PENDING', 'OUTCOME_UNKNOWN', 'INTERRUPTED') ORDER BY createdAt DESC LIMIT 100")
    fun attention(): Flow<List<ToolApproval>>

    @Query("SELECT * FROM tool_approvals WHERE id = :id")
    fun observe(id: String): Flow<ToolApproval?>

    @Query("UPDATE tool_approvals SET state = :state WHERE id = :id AND state = 'PENDING'")
    suspend fun decide(id: String, state: String): Int

    @Query("UPDATE tool_approvals SET state = 'EXECUTING' WHERE id = :id AND state = 'APPROVED'")
    suspend fun claim(id: String): Int

    @Query("UPDATE tool_approvals SET state = 'DENIED' WHERE id = :id AND state IN ('PENDING', 'APPROVED')")
    suspend fun denyUndispatched(id: String)

    @Query("SELECT a.state FROM tool_approvals a JOIN agent_runs previous ON previous.run_id = a.runId JOIN agent_runs target_run ON target_run.run_id = :runId WHERE previous.chat_id = target_run.chat_id AND previous.user_message_id = target_run.user_message_id AND a.connection = :connection AND a.tool = :tool AND a.argumentHash = :hash AND a.id != :excludeId AND a.state IN ('PENDING', 'APPROVED', 'EXECUTING', 'COMPLETED', 'OUTCOME_UNKNOWN', 'INTERRUPTED') LIMIT 1")
    suspend fun previousMatchingAction(runId: String, connection: String, tool: String, hash: String, excludeId: String = ""): String?

    @Query("UPDATE tool_approvals SET state = :state WHERE id = :id AND state = 'EXECUTING'")
    suspend fun finish(id: String, state: String)

    @Query("UPDATE tool_approvals SET state = 'INTERRUPTED' WHERE state IN ('PENDING', 'APPROVED', 'EXECUTING')")
    suspend fun interrupt()

    @Query("DELETE FROM tool_approvals WHERE state NOT IN ('PENDING', 'APPROVED', 'EXECUTING') AND createdAt < :cutoff AND runId NOT IN (SELECT run_id FROM agent_runs)")
    suspend fun prune(cutoff: Long)
}

/** User-owned permissions. Server readOnly annotations never grant authority. */
@Singleton
class ToolApprovalManager @Inject constructor(private val database: ChatDatabaseV2, private val connections: ToolConnectionRepository, private val trust: ToolTrustStore? = null, private val nativeMarketplace: dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry? = null, private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository? = null) {
    private val dao = database.toolApprovalDao()
    private val submissionMutex = Mutex()
    private val requestConnections = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val requestScopes = java.util.concurrent.ConcurrentHashMap<String, ScopedToolGrant>()
    private val requestAuthorities = java.util.concurrent.ConcurrentHashMap<String, ToolTrustStore.Approval>()
    val pending = dao.pending()
    internal data class Answer(val approval: ToolApproval, val choice: String)
    private val answered = kotlinx.coroutines.flow.MutableSharedFlow<Answer>(extraBufferCapacity = 32)
    internal val answers: kotlinx.coroutines.flow.SharedFlow<Answer> = answered

    // Publish only the winner of the database compare-and-set. Automatic grants never go through this path.
    private suspend fun answer(id: String, allowed: Boolean, choice: String) {
        val request = dao.observe(id).first()?.takeIf { it.state == "PENDING" } ?: return
        if (dao.decide(id, if (allowed) "APPROVED" else "DENIED") == 1) {
            answered.emit(Answer(request.copy(argumentPreview = ""), if (allowed) choice else "Denied"))
        }
    }

    /** Observe a current grant for a compiled-in read or local patch. Never approve, claim or dispatch. */
    internal suspend fun inspectRoutineAuthority(
        connectionId: String,
        runId: String,
        chatId: Int,
        sourceMessageId: Int,
        profileUid: String,
        workspace: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext,
        originalRequest: String,
        tool: String,
        arguments: JsonObject,
        schema: JsonObject,
        nativeGitHub: Boolean,
        executionAllowed: suspend () -> Boolean
    ): dev.chungjungsoo.gptmobile.data.github.GitHubRoutineAuthority? {
        if (!nativeGitHub || workspace.connectionUid != connectionId || !executionAllowed()) return null
        val native = if (tool == "github") arguments else dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return null
        fun text(key: String) = (native[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        // Omitted native destination fields use the selected workspace at normal
        // dispatch. Preserve the original argument identity for its saved grant.
        if (text("owner")?.equals(workspace.owner, true) == false || text("repo")?.equals(workspace.repo, true) == false) return null
        if (native["owner"] != null && text("owner") == null || native["repo"] != null && text("repo") == null) return null
        if (listOf("ref", "branch").any { key -> native[key] != null && text(key) !in setOf(workspace.ref, workspace.commitSha) }) return null
        if (native["expected_head_sha"] != null && text("expected_head_sha") != workspace.commitSha) return null
        val read = GitHubAuthorizationBoundary.isReplayableRead("github", native) && !GitHubAuthorizationBoundary.isBranchSelection("github", native)
        val staging = GitHubAuthorizationBoundary.isLocalPatchStaging("github", native)
        if ((!read && !staging) || GitHubAuthorizationBoundary.requiresElevatedAuthorization("github", native)) return null
        if (staging &&
            (
                !dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPreset.implementation(originalRequest) ||
                    text("expected_head_sha") != workspace.commitSha ||
                    text("restore_stage_id") != null ||
                    (native["edits"] as? kotlinx.serialization.json.JsonArray).orEmpty().any { row ->
                        (row as? JsonObject)?.get("delete") == kotlinx.serialization.json.JsonPrimitive(true)
                    }
                )
        ) {
            return null
        }
        val intent = dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntent.compile(originalRequest)
        if (dev.chungjungsoo.gptmobile.data.github.GitHubIntentAdmission.rejection(intent, "github", native) != null) return null
        val connection = connections.getConnection(connectionId)?.takeIf { it.type == "GITHUB" } ?: return null
        val permissionStore = trust ?: return null
        val scope = ScopedToolGrant.from(chatId, schema, native)
        val captured = permissionStore.captureApproval(connection, "github", scope) ?: return null
        val argumentHash = ScopedToolGrant.canonicalHash(native)
        suspend fun connectionCurrent(): Boolean = connections.getConnection(connectionId)?.let { permissionStore.isApprovalCurrent(captured, it) } == true
        suspend fun existing(): String? {
            if (!executionAllowed() || !connectionCurrent()) return null
            val run = database.agentRunDao().getById(runId) ?: return null
            if (run.chatId != chatId ||
                run.userMessageId != sourceMessageId ||
                run.profileUid != profileUid ||
                run.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal
            ) {
                return null
            }
            val liveWorkspace = settings?.getFeatureSettings()?.conversationGitHub?.get(chatId) ?: return null
            if (!liveWorkspace.sameWorkspace(workspace) || liveWorkspace.commitSha != workspace.commitSha) return null
            if (!read && dao.previousMatchingAction(runId, connection.name, "github", argumentHash) != null) return null
            if (GitHubModeToolPolicy.admission(liveWorkspace, connection, "github", native) == GitHubModeToolPolicy.Admission.DENIED || permissionStore.explicitlyRevoked(connection, "github", scope)) return null
            val policy = runCatching { ToolPolicy.valueOf(connection.toolPolicy) }.getOrDefault(ToolPolicy.ASK_WRITES)
            val readGrant = "github" in connection.approvedReadTools.lines().map(String::trim)
            val reason = when {
                policy == ToolPolicy.READ_ONLY && !liveWorkspace.toolsAutomaticallyAllowed && !readGrant -> null
                readGrant -> "APPROVED_NATIVE_READ_SCOPE"
                liveWorkspace.toolsAutomaticallyAllowed -> "ACCEPTED_WORKSPACE_POLICY"
                policy == ToolPolicy.TRUSTED -> "TRUSTED_CONNECTION_POLICY"
                permissionStore.allows(connection, "github") -> "SAVED_TOOL_GRANT"
                permissionStore.allowsScoped(connection, "github", scope) -> "SAVED_SCOPED_GRANT"
                else -> null
            }
            return reason?.takeIf { executionAllowed() && connectionCurrent() }
        }
        val reason = existing() ?: return null
        val evidence = kotlinx.serialization.json.buildJsonObject {
            put("reason", kotlinx.serialization.json.JsonPrimitive(reason))
            put("tool", kotlinx.serialization.json.JsonPrimitive("github"))
            put("native_action", requireNotNull(native["action"]))
            put("schema_sha256", kotlinx.serialization.json.JsonPrimitive(ScopedToolGrant.canonicalHash(schema)))
            put("arguments_sha256", kotlinx.serialization.json.JsonPrimitive(argumentHash))
            put("scope_sha256", kotlinx.serialization.json.JsonPrimitive(scope.key()))
            put("head_sha", kotlinx.serialization.json.JsonPrimitive(workspace.commitSha))
            put("authority_generation_sha256", kotlinx.serialization.json.JsonPrimitive(ScopedToolGrant.canonicalHash(kotlinx.serialization.json.JsonObject(captured.snapshot.generations.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))))
        }
        return dev.chungjungsoo.gptmobile.data.github.GitHubRoutineAuthority(evidence) { existing() == reason }
    }

    suspend fun recover() {
        dao.interrupt()
        dao.prune(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
    }
    suspend fun decide(id: String, allow: Boolean) {
        val current = if (allow && trust != null) {
            val authority = requestAuthorities[id]
            val connection = requestConnections[id]?.let { connections.getConnection(it) }
            authority != null && connection != null && trust.isApprovalCurrent(authority, connection)
        } else {
            true
        }
        answer(id, allow && current, "Allow once")
    }
    suspend fun allowInConversation(id: String) {
        val request = dao.observe(id).first() ?: return
        if (request.state != "PENDING") return
        if (request.requiresExactConfirmation) return
        val connection = requestConnections[id]?.let { connections.getConnection(it) } ?: return
        val scope = requestScopes[id] ?: return
        requireNotNull(trust).allowScoped(connection, request.tool, scope, requestAuthorities[id] ?: return)
        answer(id, true, "Allow in this conversation")
    }
    suspend fun alwaysAllowProvider(id: String) {
        val request = dao.observe(id).first() ?: return
        if (request.state != "PENDING") return
        if (request.requiresExactConfirmation) return
        val connection = requestConnections[id]?.let { connections.getConnection(it) } ?: return
        requireNotNull(trust) { "Persistent tool permissions are unavailable." }.allowProvider(connection, requestAuthorities[id] ?: return)
        approveWaiting(connection, id)
    }
    suspend fun alwaysAllow(id: String) {
        val request = dao.observe(id).first() ?: return
        if (request.state != "PENDING") return
        if (request.requiresExactConfirmation) return
        val connection = requestConnections[id]?.let { connections.getConnection(it) } ?: return
        requireNotNull(trust) { "Persistent tool permissions are unavailable." }.allow(connection, request.tool, requestAuthorities[id] ?: return)
        approveWaiting(connection, id, request.tool)
    }
    private suspend fun approveWaiting(connection: dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection, approvedId: String, tool: String? = null) {
        val connectionUid = connection.connectionUid
        // All models share these grants. Release prompts already queued by parallel runs.
        submissionMutex.withLock {
            val choice = if (tool == null) "Always allow this provider" else "Always allow this tool"
            answer(approvedId, true, choice)
            dao.pending().first().filter { request ->
                !request.requiresExactConfirmation && requestConnections[request.id] == connectionUid && (tool == null || request.tool == tool)
            }.forEach { request ->
                val previous = if (request.isReplayableGitHubRead) null else dao.previousMatchingAction(request.runId, request.connection, request.tool, request.argumentHash, request.id)
                val current = requestAuthorities[request.id]?.let { trust?.isApprovalCurrent(it, connection) } == true
                answer(request.id, previous == null && current, choice)
            }
        }
    }
    suspend fun finish(runId: String, callId: String, success: Boolean) {
        val id = "$runId:$callId"
        val replayableRead = dao.observe(id).first()?.isReplayableGitHubRead == true
        dao.finish(
            id,
            if (success) {
                "COMPLETED"
            } else if (replayableRead) {
                "READ_FAILED"
            } else {
                "OUTCOME_UNKNOWN"
            }
        )
    }
    suspend fun authorizeOrThrow(connectionId: String, runId: String, callId: String, tool: String, arguments: JsonObject, schema: JsonObject? = null, nativeGitHub: Boolean = false, executionAllowed: (suspend () -> Boolean)? = null): Boolean {
        if (tool.substringBefore("__") in setOf("repository_graph", "repository_workspace") && connections.getConnection(connectionId)?.type == "GITHUB") {
            val family = tool.substringBefore("__")
            val actionKey = if (family == "repository_graph") "graph_action" else "workspace_action"
            val requested = arguments["action"] ?: return false
            val native = JsonObject(arguments + mapOf("action" to kotlinx.serialization.json.JsonPrimitive(family), actionKey to requested))
            return authorizeOrThrow(connectionId, runId, callId, "github", native, schema, nativeGitHub, executionAllowed)
        }
        if (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool) != null && connections.getConnection(connectionId)?.type == "GITHUB") {
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return false
            return authorizeOrThrow(connectionId, runId, callId, "github", native, schema, nativeGitHub, executionAllowed)
        }
        if (authorize(connectionId, runId, callId, tool, arguments, schema, nativeGitHub, executionAllowed)) return true
        val connection = connections.getConnection(connectionId)
        val current = dao.observe("$runId:$callId").first()
        val previousState = current?.state?.takeIf { it in setOf("EXECUTING", "COMPLETED", "OUTCOME_UNKNOWN", "INTERRUPTED") }
            ?: connection?.takeUnless { it.type == "GITHUB" && GitHubAuthorizationBoundary.isReplayableRead(tool, arguments) }
                ?.let { dao.previousMatchingAction(runId, it.name, tool, ScopedToolGrant.canonicalHash(arguments), "$runId:$callId") }
        if (previousState != null) throw DuplicateToolAction(previousState)
        if (connection == null && (tool == "github" || dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool) != null)) {
            throw ToolAuthorizationRejected("PERMISSION_REVOKED", "The selected GitHub connection is unavailable. Restore the original authorized connection before retrying; no GitHub request was sent.")
        }
        if (connection?.let(GitHubAuthorizationBoundary::applies) == true) {
            throw ToolAuthorizationRejected("PERMISSION_DENIED", "This GitHub tool's local source or destination permission was denied or is no longer available. Review the selected connection and conversation grants before retrying. No GitHub request was sent; this is not evidence of an expired GitHub credential.")
        }
        throw ToolAuthorizationRejected("AUTH_REQUIRED", "Tool permission was denied or is no longer available. Review this tool's source and destination grants before retrying.")
    }

    suspend fun authorize(connectionId: String, runId: String, callId: String, tool: String, arguments: JsonObject, schema: JsonObject? = null, nativeGitHub: Boolean = false, executionAllowed: (suspend () -> Boolean)? = null): Boolean {
        if (tool.substringBefore("__") in setOf("repository_graph", "repository_workspace") && connections.getConnection(connectionId)?.type == "GITHUB") {
            val family = tool.substringBefore("__")
            val actionKey = if (family == "repository_graph") "graph_action" else "workspace_action"
            val requested = arguments["action"] ?: return false
            val native = JsonObject(arguments + mapOf("action" to kotlinx.serialization.json.JsonPrimitive(family), actionKey to requested))
            return authorize(connectionId, runId, callId, "github", native, schema, nativeGitHub, executionAllowed)
        }
        if (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool) != null && connections.getConnection(connectionId)?.type == "GITHUB") {
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(tool, arguments) ?: return false
            return authorize(connectionId, runId, callId, "github", native, schema, nativeGitHub, executionAllowed)
        }
        val nativeEntry = dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.find(connectionId)
        if (nativeEntry != null && dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.supports(nativeEntry)) {
            // Explicitly enabled, compiled-in adapters expose only this reviewed read-only allowlist.
            if (tool !in dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.operations[nativeEntry.provider].orEmpty()) return false
            return try {
                nativeMarketplace?.configuration(nativeEntry) ?: return false
                dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.validate(nativeEntry.provider, tool, arguments)
                executionAllowed?.invoke() != false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        val connection = connections.getConnection(connectionId) ?: return false
        val github = GitHubAuthorizationBoundary.applies(connection)
        val lifecycle = GitHubAuthorizationBoundary.isNativeRepositoryLifecycle(connection, tool, arguments, nativeGitHub)
        val issueManagementWrite = connection.type == "GITHUB" &&
            tool == "github" &&
            (arguments["action"] as? kotlinx.serialization.json.JsonPrimitive)?.content in dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.writes
        val collaborationWrite = connection.type == "GITHUB" &&
            tool == "github" &&
            (arguments["action"] as? kotlinx.serialization.json.JsonPrimitive)?.content in
            (dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.writes + dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.writes)
        // This new path requires a captured generation and connection snapshot even
        // when a caller constructs a manager without the optional trust dependency.
        if ((lifecycle || issueManagementWrite) && trust == null) return false
        val lifecyclePreview = if (lifecycle) GitHubAuthorizationBoundary.repositoryLifecyclePreview(arguments) else ""
        val run = if (github && settings != null) database.agentRunDao().getById(runId) else null
        val features = if (run != null) settings?.getFeatureSettings() else null
        val workspace = run?.let { features?.conversationGitHub?.get(it.chatId) }
        if (workspace != null && (run.profileUid != workspace.mainProfileUid || run.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal)) return false
        if (workspace != null &&
            features != null &&
            (
                features.githubProfileOverrides[workspace.mainProfileUid]?.githubTools == false ||
                    !features.isToolPluginEnabledForProfile(workspace.mainProfileUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) ||
                    !features.isToolPluginEnabledForProfile(workspace.mainProfileUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connectionId))
                )
        ) {
            return false
        }
        val readScope = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryReadScope.current()
        val authorizedRead = workspace != null && readScope?.permits(workspace, connection, tool, arguments, schema) == true
        val modeAdmission = GitHubModeToolPolicy.admission(workspace, connection, tool, arguments, authorizedRead)
        if (modeAdmission == GitHubModeToolPolicy.Admission.DENIED) return false
        val workspaceApproved = !lifecycle && modeAdmission == GitHubModeToolPolicy.Admission.AUTOMATIC
        if (workspaceApproved && dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope.currentRejection(tool, arguments, officialMcp = connection.type == "MCP") != null) return false
        if (github && GitHubAuthorizationBoundary.requiresElevatedAuthorization(tool, arguments) && !lifecycle) {
            throw ToolAuthorizationRejected("ELEVATED_AUTH_REQUIRED", "This GitHub administrative operation requires a separate elevated authorization and explicit confirmation. Ordinary repository permissions and remembered tool grants cannot authorize it. No request was sent.")
        }
        if (connection.type !in setOf("MCP", "AMAZON_SERPAPI") && tool != "github") return connection.type != "GITHUB"
        val policy = runCatching { ToolPolicy.valueOf(connection.toolPolicy) }.getOrDefault(ToolPolicy.ASK_WRITES)
        val githubRead = tool != "github" ||
            GitHubAuthorizationBoundary.isReplayableRead(tool, arguments) ||
            GitHubAuthorizationBoundary.isLocalGraphIndexing(tool, arguments) ||
            GitHubAuthorizationBoundary.isLocalPatchStaging(tool, arguments)
        val replayableRead = if (connection.type == "GITHUB") GitHubAuthorizationBoundary.isReplayableRead(tool, arguments) else github && connection.type == "MCP" && dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool.isReadOnlyOperation(tool, authorizedRead)
        val branchSelection = github && GitHubAuthorizationBoundary.isBranchSelection(tool, arguments)
        // A stale or mistaken read grant must not silently authorize paid cloud work.
        val copilotWrite = github && connection.type == "MCP" && dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool.requiresCopilotConsent(tool, arguments)
        val readOnly = !lifecycle && !copilotWrite && githubRead && tool in connection.approvedReadTools.lines().map(String::trim)
        if (policy == ToolPolicy.READ_ONLY && !workspaceApproved && (issueManagementWrite || !readOnly)) return false
        if (workspaceApproved && trust?.explicitlyRevoked(connection, tool) == true) return false
        if (readOnly && !branchSelection && !workspaceApproved) return true
        val credentialRisk = if (connection.type == "GITHUB" && !githubRead) connections.gitHubWriteRisk(connection) else null
        if (credentialRisk == GitHubCredentialScope.Risk.EXCESSIVE) {
            throw ToolAuthorizationRejected("GITHUB_CREDENTIAL_OVERPRIVILEGED", GitHubCredentialScope.WARNING)
        }
        val classic = credentialRisk == GitHubCredentialScope.Risk.CLASSIC
        val exactApproval = classic || lifecycle || collaborationWrite && !workspaceApproved || github && !workspaceApproved && (branchSelection || !(if (tool == "github") githubRead else readOnly))
        val scope = schema?.let { definition -> database.agentRunDao().getById(runId)?.let { ScopedToolGrant.from(it.chatId, definition, arguments) } }
        if (workspaceApproved && trust?.explicitlyRevoked(connection, tool, scope) == true) return false
        val authority = trust?.captureApproval(connection, tool, scope)
        if (trust != null && authority == null) return false
        val id = "$runId:$callId"
        scope?.let { requestScopes[id] = it }
        requestConnections[id] = connectionId
        authority?.let { requestAuthorities[id] = it }
        val hash = ScopedToolGrant.canonicalHash(arguments)
        val inserted = submissionMutex.withLock {
            val previous = if (replayableRead) null else dao.previousMatchingAction(runId, connection.name, tool, hash)
            val trusted = !exactApproval && (workspaceApproved || policy == ToolPolicy.TRUSTED || trust?.allows(connection, tool) == true)
            // Permanent permission must never prompt again. Keep the duplicate-action
            // guard: already-dispatched writes in this turn are rejected, not repeated.
            if ((trusted || exactApproval) && previous != null) return@withLock -1L
            val request = ToolApproval(
                id,
                runId,
                connection.name,
                tool,
                hash,
                argumentPreview = (
                    if (lifecycle) {
                        GitHubAuthorizationBoundary.LIFECYCLE_APPROVAL_PREFIX + lifecyclePreview
                    } else if (exactApproval) {
                        GitHubAuthorizationBoundary.EXACT_APPROVAL_PREFIX + if (classic) GitHubCredentialScope.CLASSIC_WARNING + "\n" else ""
                    } else if (replayableRead) {
                        GitHubAuthorizationBoundary.READ_APPROVAL_PREFIX
                    } else {
                        ""
                    }
                    ) + (scope?.let { "Conversation #${it.chatId}" + it.resource.takeIf(String::isNotBlank)?.let { resource -> " · $resource" }.orEmpty() + "\n" }.orEmpty()) + (previous?.let { "A matching action in this turn has status $it. Check its effect before approving a repeat.\n" }.orEmpty()) +
                    dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.arguments(arguments),
                state = if (!exactApproval && (workspaceApproved || policy == ToolPolicy.TRUSTED || trust?.allows(connection, tool) == true || scope?.let { trust?.allowsScoped(connection, tool, it) } == true) && previous == null) "APPROVED" else "PENDING"
            )
            dao.insert(request)
        }
        if (inserted == -1L) {
            requestConnections.remove(id)
            requestScopes.remove(id)
            requestAuthorities.remove(id)
            return false
        }
        return try {
            val decision = dao.observe(id).first { it == null || it.state != "PENDING" }
            suspend fun authorityCurrent(): Boolean {
                if (executionAllowed?.invoke() == false) return false
                val live = connections.getConnection(connectionId) ?: return false
                if (workspaceApproved && trust?.explicitlyRevoked(live, tool, scope) == true) return false
                if (workspaceApproved) {
                    if (dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope.currentRejection(tool, arguments, officialMcp = live.type == "MCP") != null) return false
                    val currentRun = database.agentRunDao().getById(runId) ?: return false
                    val currentFeatures = settings?.getFeatureSettings() ?: return false
                    val currentWorkspace = currentFeatures.conversationGitHub[currentRun.chatId] ?: return false
                    if (currentRun.chatId != run?.chatId || currentRun.userMessageId != run.userMessageId || currentFeatures.conversationIdentities[currentRun.chatId] != features?.conversationIdentities[currentRun.chatId] || currentRun.profileUid != workspace?.mainProfileUid || currentRun.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal || !currentWorkspace.sameWorkspace(requireNotNull(workspace))) return false
                    if (GitHubModeToolPolicy.admission(currentWorkspace, live, tool, arguments, readScope?.permits(currentWorkspace, live, tool, arguments, schema) == true) != GitHubModeToolPolicy.Admission.AUTOMATIC ||
                        currentFeatures.githubProfileOverrides[currentWorkspace.mainProfileUid]?.githubTools == false ||
                        !currentFeatures.isToolPluginEnabledForProfile(currentWorkspace.mainProfileUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) ||
                        !currentFeatures.isToolPluginEnabledForProfile(currentWorkspace.mainProfileUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connectionId))
                    ) {
                        return false
                    }
                }
                return if (authority == null) live == connection else trust.isApprovalCurrent(authority, live)
            }
            if (decision?.state != "APPROVED") {
                false
            } else if (!authorityCurrent()) {
                dao.denyUndispatched(id)
                false
            } else if (dao.claim(id) != 1) {
                false
            } else if (!authorityCurrent()) {
                // The Room claim suspends. A replacement account or permission
                // generation during that suspension must not release the executor.
                dao.finish(id, "DENIED")
                false
            } else {
                true
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                dao.decide(id, "CANCELED")
                dao.denyUndispatched(id)
                dao.finish(id, "DENIED")
            }
            throw cancelled
        } catch (failure: Exception) {
            // No executor has been released while authorization is pending. Even
            // a failed eligibility probe after the local claim is proven unsent.
            withContext(NonCancellable) {
                dao.denyUndispatched(id)
                dao.finish(id, "DENIED")
            }
            throw failure
        } finally {
            requestConnections.remove(id)
            requestScopes.remove(id)
            requestAuthorities.remove(id)
        }
    }
}
