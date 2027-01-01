package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.github.GitHubBoundedResponse
import dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting
import dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestCircuit
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import dev.chungjungsoo.gptmobile.data.github.githubRequest
import dev.chungjungsoo.gptmobile.data.github.normalizeGitHubWorkflowSelector
import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import dev.chungjungsoo.gptmobile.data.network.userMessage
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Built-in agent tool for querying the GitHub REST API.
 * Supports searching repositories, searching issues/pull requests, fetching file contents,
 * and reading issue/PR details.
 */
class GitHubTool(
    private var apiToken: String = "",
    private val httpClient: HttpClient = defaultHttpClient,
    private val modelToolName: String = BuiltInAgentTool.GITHUB,
    private val accountName: String? = null,
    private val repositoryContext: GitHubRepositoryContext? = null,
    private val featureSettings: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(),
    private val connectionUid: String = "",
    private val conversationId: String = "",
    private val taskId: String = "",
    private val persistentState: Boolean = true,
    private val stateStore: dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore? = null,
    private val engineeringPrepare: (suspend (String, JsonObject) -> JsonObject)? = null,
    private val repositoryScope: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext? = null,
    private val credentialAdmissionFailed: Boolean = false,
    private val watchChecks: (suspend (JsonObject) -> JsonObject)? = null,
    private val durableIdentity: String = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(apiToken),
    private val legacyCredentialIdentities: List<String> = emptyList(),
    private val credentialProvider: (suspend () -> String)? = null,
    private val graphQuery: (suspend (dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext, JsonObject) -> JsonObject)? = null,
    private val graphDefaultSource: (suspend (dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) -> String)? = null,
    private val apiOrigins: dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.GITHUB_COM,
    private val taskRequest: String? = null,
    private val engineeringStatus: (suspend (String, String) -> JsonObject?)? = null,
    private val repositoryGateway: (suspend (JsonObject) -> JsonObject)? = null,
    /** Re-read consent at dispatch: a saved model call cannot bypass a revoked toggle. */
    private val copilotSettings: (suspend () -> dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings)? = null,
    private val copilotBackend: (suspend (String, JsonObject) -> JsonObject)? = null,
    private val copilotOrchestrationOwner: String = "ANDROID_DIRECT",
    private val copilotRouteIdentity: String = "",
    private val copilotRoutingValid: suspend () -> Boolean = { true },
    private val gatewayPublicationStore: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringStore>? = null,
    private val publicationAdmission: (suspend (String, String) -> (suspend (Int) -> Unit))? = null,
    private val workspaceQuery: (suspend (JsonObject) -> JsonObject)? = null
) : AgentTool {

    private val BASE_URL get() = apiOrigins.rest
    private var authenticationRejected = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.authenticationForCredential(apiToken, apiOrigins.hostIdentity) else java.util.concurrent.atomic.AtomicBoolean()
    private val rateLimits = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.rateLimitsForCredential(apiToken, apiOrigins.hostIdentity) else dev.chungjungsoo.gptmobile.data.github.GitHubRateLimitManager()
    private var refAvailability = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.refsForCredential(apiToken, apiOrigins.hostIdentity) else dev.chungjungsoo.gptmobile.data.github.GitHubRefAvailability()
    private val credentialLock = Any()
    private fun requestCredential() = synchronized(credentialLock) { dev.chungjungsoo.gptmobile.data.github.GitHubRequestCredential(apiToken, authenticationRejected, refAvailability) }
    private val targetPolicy = dev.chungjungsoo.gptmobile.data.github.GitHubTargetPolicy(taskRequest)
    private val workflowPages = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPageCapture()
    private val operationBlocks by lazy { if (persistentState && stateStore != null) stateStore else dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore() }
    private val operationBlockScope by lazy { "github-operation-blocks:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("$durableIdentity|$connectionUid|$conversationId") }

    // Routing fences carry no task contents or account receipts. Their workspace
    // identity survives phone-token expiry while the Gateway retains its own actor.
    private val copilotRouteScope by lazy {
        val chatIdentity = conversationId.toIntOrNull()?.let { featureSettings.conversationIdentities[it] }.orEmpty()
        "github-copilot-routes:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("$connectionUid|$conversationId|$chatIdentity")
    }
    internal val hasCredential get() = apiToken.isNotBlank()
    internal val hasRepositoryContext get() = planningTarget != null
    private var planningTarget = repositoryScope?.repository ?: repositoryContext
    internal val planningRepository get() = planningTarget
    internal suspend fun planningContext(): dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext {
        planningTarget = selectedRepository()
        val snapshot = workspaceClient.taskSnapshot()?.takeIf { it.owner.equals(planningTarget?.owner, true) && it.repo.equals(planningTarget?.repo, true) && it.ref == planningTarget?.ref }
        return dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext(
            connectionUid,
            modelToolName.removePrefix("github").takeIf { it.startsWith("__") }.orEmpty(),
            planningTarget,
            snapshot?.commitSha ?: repositoryScope?.commitSha,
            snapshot?.updatedAt ?: repositoryScope?.observedAtMillis,
            webOrigin = apiOrigins.authorization
        )
    }
    internal fun planningDescription() = dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext(
        connectionUid,
        modelToolName.removePrefix("github").takeIf { it.startsWith("__") }.orEmpty(),
        planningTarget
    ).toolDescription()
    private suspend fun selectedRepository(): GitHubRepositoryContext? {
        val observed = workspaceClient.taskContext()
        val bound = repositoryScope?.repository ?: return observed ?: repositoryContext
        // A verified branch transition stays inside the bound repository. Retained
        // state from another repository cannot replace the conversation's target.
        return observed?.takeIf { it.owner.equals(bound.owner, true) && it.repo.equals(bound.repo, true) } ?: bound
    }
    private val scheduler = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.schedulerForCredential(apiToken, apiOrigins.hostIdentity) else dev.chungjungsoo.gptmobile.data.github.GitHubRequestScheduler()
    private val responseCache = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.forCredential(apiToken, apiOrigins.hostIdentity) else dev.chungjungsoo.gptmobile.data.github.GitHubResponseCache()
    private val workspaceClient by lazy { createWorkspaceClient() }
    private val sourceWorkspaceClients = java.util.concurrent.ConcurrentHashMap<String, GitHubWorkspaceClient>()
    private fun createWorkspaceClient(source: String? = null): GitHubWorkspaceClient {
        val credential = requestCredential()
        return GitHubWorkspaceClient(
            credential.token, httpClient, rateLimits = rateLimits, authenticationRejected = credential.authenticationRejected,
            responseCache = responseCache,
            conditionalReads = featureSettings.githubConditionalReads, blobCache = featureSettings.githubBlobCache,
            freshnessSeconds = featureSettings.pluginExecution[dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB]?.githubCacheSeconds ?: 15,
            connectionUid = connectionUid, conversationId = if (source == null) conversationId else "$conversationId:read-source:$source", taskId = if (source == null) taskId else "$taskId:read-source:$source", persistentState = persistentState, stateStore = stateStore, scheduler = scheduler, engineeringPrepare = engineeringPrepare, engineeringStatus = engineeringStatus,
            durableIdentity = durableIdentity, legacyCredentialIdentities = legacyCredentialIdentities, credentialProvider = credentialProvider, apiOrigins = apiOrigins, refAvailability = credential.refAvailability,
            repositoryGateway = repositoryGateway, sharedCredentialAdmission = httpClient === defaultHttpClient,
            copilotWriteAdmission = { requireCopilotWriteAdmission() },
            copilotConsentAdmission = { requireCopilotConsent() },
            initialRepositoryContext = repositoryScope.takeIf { source == null }
        )
    }
    internal suspend fun normalizeOperationRepository(arguments: JsonObject): JsonObject {
        listOf("owner", "repo").forEach { key ->
            arguments[key]?.takeUnless { it == kotlinx.serialization.json.JsonNull }?.let { value ->
                require(value is JsonPrimitive && value.isString) { "$key must be a repository name string." }
            }
        }
        val (owner, repo) = dev.chungjungsoo.gptmobile.data.github.normalizeGitHubRepository((arguments["owner"] as? JsonPrimitive)?.takeIf { it.isString }?.content, (arguments["repo"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        val selected = selectedRepository()
        if (owner != null && repo == null) require(selected != null && owner.equals(selected.owner, true)) { "A partial owner must match the selected repository; supply both owner and repo to select another repository." }
        if (repo != null && owner == null) require(selected != null && repo.equals(selected.repo, true)) { "A partial repo must match the selected repository; supply both owner and repo to select another repository." }
        return buildJsonObject {
            arguments.filterKeys { it !in setOf("owner", "repo") }.forEach { (key, value) -> put(key, value) }
            listOf("branch", "from_branch").forEach { key ->
                (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.let { put(key, dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(it.content)) }
            }
            (owner ?: selected?.owner)?.let { put("owner", it) }
            (repo ?: selected?.repo)?.let { put("repo", it) }
        }
    }

    private val savedViewScope by lazy {
        GitHubResultViews.scope(durableIdentity, connectionUid, conversationId, taskId, (repositoryScope?.repository ?: repositoryContext)?.fullName.orEmpty())
    }
    private val savedViews by lazy {
        val store = stateStore?.takeIf { persistentState }
            ?: dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.stateForCredential(requestCredential().token, apiOrigins.hostIdentity)
        dev.chungjungsoo.gptmobile.data.github.GitHubSavedViewStore(store, "$operationBlockScope:saved:$savedViewScope")
    }

    private val paginationJournal by lazy {
        val store = stateStore?.takeIf { persistentState }
            ?: if (persistentState) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.stateForCredential(requestCredential().token, apiOrigins.hostIdentity) else operationBlocks
        val taskScope = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("${apiOrigins.hostIdentity}|$taskId")
        dev.chungjungsoo.gptmobile.data.github.GitHubPaginationJournal(store, "$operationBlockScope:pagination:$savedViewScope:$taskScope")
    }

    private suspend fun validateSavedViewAccess() {
        check(!credentialAdmissionFailed) { "GitHub authorization could not be verified." }
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
        // Local restoration must use the same live-account check as a new request.
        // A verified refresh may keep the account identity; replacing the account may not.
        refreshCredential()
    }

    internal suspend fun validateSavedResultSource(sourceIdentity: JsonObject) {
        if (dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery.isSavedSource(sourceIdentity)) {
            workspaceClient.validateSavedOrganizationDiscovery(sourceIdentity)
        }
    }

    internal fun operations(): List<GitHubOperationTool> {
        val suffix = modelToolName.removePrefix("github").takeIf { it.startsWith("__") }.orEmpty()
        return GitHubOperationTool.names.map {
            GitHubOperationTool(requireNotNull(GitHubOperationTool.operationName(it)), this, savedViewScope, it + suffix, loadSavedView = savedViews::loadWithDiagnostics, saveSavedView = savedViews::save, restorePinnedSource = savedViews::restorePinnedSource, validateSavedViewAccess = ::validateSavedViewAccess, loadPaginationCheckpoint = paginationJournal::load, savePaginationCheckpoint = paginationJournal::save)
        }
    }

    internal fun workspaceTool(): AgentTool? = workspaceQuery?.let { query ->
        val suffix = modelToolName.removePrefix("github").takeIf { it.startsWith("__") }.orEmpty()
        RepositoryWorkspaceTool("repository_workspace$suffix", query)
    }

    internal fun graphTool(nativeStatus: (suspend (String) -> AgentToolResult)? = null): AgentTool? = graphQuery?.let { query ->
        val bound = repositoryScope ?: return@let null
        val suffix = modelToolName.removePrefix("github").takeIf { it.startsWith("__") }.orEmpty()
        suspend fun currentScope(): dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext {
            val snapshot = workspaceClient.taskSnapshot()?.takeIf {
                it.owner.equals(bound.owner, true) && it.repo.equals(bound.repo, true)
            } ?: return bound
            return bound.copy(ref = snapshot.ref, commitSha = snapshot.commitSha, observedAtMillis = snapshot.updatedAt)
        }
        val mapSelection = kotlinx.coroutines.sync.Mutex()
        suspend fun scopeForRead(arguments: JsonObject): dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext {
            val options = arguments["options"] as? JsonObject
            val action = (arguments["action"] as? JsonPrimitive)?.content
            val gatewayWrite = arguments["map_source"] == JsonPrimitive("gateway") && action == "index"
            if (!bound.requestsCurrentMap(taskRequest.orEmpty()) ||
                action == "note" ||
                gatewayWrite ||
                options?.keys?.any { it in setOf("commit_sha", "ref", "branch", "repository", "owner", "repo", "index_cursor", "cursor", "action", "map_source") } == true
            ) {
                return currentScope()
            }
            return mapSelection.withLock {
                if (workspaceClient.taskSnapshot() == null) {
                    validateSavedViewAccess()
                    workspaceClient.refreshGraphRevision(bound)
                }
                currentScope()
            }
        }
        fun forScope(scope: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) = RepositoryGraphTool(
            "repository_graph$suffix",
            nativeStatus = nativeStatus,
            repositoryScope = scope,
            accountIdentity = if (apiToken.isNotBlank()) durableIdentity else "anonymous:$connectionUid:${apiOrigins.hostIdentity}",
            defaultSource = { graphDefaultSource?.invoke(scope) ?: "phone" },
            query = { arguments ->
                val observed = query(scope, arguments)
                val latest = currentScope()
                if (latest.ref != scope.ref || !latest.commitSha.equals(scope.commitSha, true)) {
                    if (arguments["action"] in setOf(JsonPrimitive("index"), JsonPrimitive("note"))) {
                        // The operation already ran. Keep its acknowledgement and
                        // saved checkpoint; stale revision evidence cannot turn a
                        // dispatched index/note into a replayable local precheck.
                        JsonObject(
                            observed + buildJsonObject {
                                put("source_current", false)
                                (observed["task_context"] as? JsonObject)?.let { context ->
                                    put("task_context", JsonObject(context + ("source_current" to JsonPrimitive(false))))
                                }
                                put("selected_task_changed_during_operation", true)
                                put("requested_head_sha", scope.commitSha)
                                put("current_task_head_sha", latest.commitSha)
                                put("revision_recovery", "Retain the original operation receipt and reconcile its saved checkpoint at the requested revision. This result does not describe the current task revision and does not authorize replay.")
                            }
                        )
                    } else {
                        throw dev.chungjungsoo.gptmobile.data.github.GatewayGraphResultException(
                            "GRAPH_REVISION_MISMATCH",
                            "The selected task revision changed during the map read. Read the map again at the current task revision.",
                            "READ_CURRENT_TASK_REVISION"
                        )
                    }
                } else {
                    observed
                }
            }
        )
        // Capture the same authority for dispatch, checkpoint recovery and result
        // validation. A chat's original binding is only the initial snapshot;
        // successful native resolve/branch transitions supersede it for map reads.
        object : AgentTool {
            override val definition = forScope(bound).definition
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                RepositoryGraphTool.invalidArguments(callId, arguments)?.let { return it }
                return forScope(scopeForRead(arguments)).execute(callId, arguments)
            }
        }
    }

    companion object {
        private const val MAX_OUTPUT_CHARS = 32_000
        private val MUTATING_ACTIONS = GitHubWorkspaceClient.writeActions + setOf(
            "create_branch",
            "update_file",
            "create_pull_request",
            "create_issue_comment",
            "dispatch_workflow",
            "rerun_workflow",
            "rerun_failed_jobs",
            "cancel_workflow"
        )

        private val jsonParser = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private val defaultHttpClient: HttpClient by lazy {
            HttpClient(OkHttp) {
                install(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsHttpPlugin)
                install(dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate)
                followRedirects = false
                install(io.ktor.client.plugins.HttpTimeout) {
                    requestTimeoutMillis = 60_000
                    connectTimeoutMillis = 15_000
                    socketTimeoutMillis = 30_000
                }
                engine {
                    config {
                        retryOnConnectionFailure(false)
                    }
                }
            }
        }
    }

    override val definition: AgentToolDefinition = AgentToolDefinition(
        name = modelToolName,
        description = "Work with GitHub repositories through one native integration. Prefer compact high-level actions: repo_status for an overview, repo_docs to discover llms.txt, README and docs at a pinned commit, repo_map before code reads, find_symbol/find_references/find_tests for discovery, pr_context with include_health=true for current merge rules and required-check inspection, changed_since for compact diffs, release_status before releases, publish_release for end-to-end publication, and plan_change before multi-step writes. publish_release prefers an active repository release workflow and falls back to the GitHub Releases API when appropriate. Use write_capabilities to inspect repository write access when a write is denied. HTTP 403 alone does not prove a read-only token. Do not tell the user to use local gh or the GitHub Web UI while this action is available. Never fall back to shell, terminal, git CLI, gh CLI, or POSIX execution for a GitHub task while this integration is available. Use read_code line ranges instead of full files. Optional GitMCP tools provide public documentation/code search only; their results are not evidence of the selected branch. Verify relevant paths with repo_docs and read_code at its commit_sha. Private repositories, issues, PRs and writes stay in this native integration." + (accountName?.let { " Authenticated connection: $it. Use this tool for repositories available to this account." } ?: " Public read access; configure a GitHub API connection for private repositories and writes.") + (repositoryContext?.let { " Selected repository: ${it.fullName}, branch: ${it.ref}. Omitted owner/repo/ref use this selection. Read code in line ranges and include source paths. Read get_branch_head before commit_files; supply expected_head_sha. Commit only to a working branch and create a draft PR for review." } ?: ""),
        modelVisible = false,
        inputSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "description",
                                "GitHub action. Use browse_files for directory navigation, read_code for line ranges with metadata, get_branch_head then commit_files for atomic changes on a working branch. Additional actions: " + GitHubWorkspaceClient.actions.sorted().joinToString(", ")
                            )
                            put(
                                "enum",
                                buildJsonArray {
                                    add(JsonPrimitive("search_repositories"))
                                    add(JsonPrimitive("search_issues"))
                                    add(JsonPrimitive("get_file_contents"))
                                    add(JsonPrimitive("get_issue"))
                                    add(JsonPrimitive("search_code"))
                                    add(JsonPrimitive("get_pull_request"))
                                    add(JsonPrimitive("list_pull_requests"))
                                    add(JsonPrimitive("list_workflow_runs"))
                                    add(JsonPrimitive("list_workflows"))
                                    add(JsonPrimitive("get_workflow_run"))
                                    add(JsonPrimitive("list_workflow_jobs"))
                                    add(JsonPrimitive("get_workflow_job"))
                                    add(JsonPrimitive("list_workflow_artifacts"))
                                    add(JsonPrimitive("get_job_logs"))
                                    add(JsonPrimitive("watch_checks"))
                                    add(JsonPrimitive("dispatch_workflow"))
                                    add(JsonPrimitive("rerun_workflow"))
                                    add(JsonPrimitive("rerun_failed_jobs"))
                                    add(JsonPrimitive("cancel_workflow"))

                                    add(JsonPrimitive("create_branch"))
                                    add(JsonPrimitive("update_file"))
                                    add(JsonPrimitive("create_pull_request"))
                                    GitHubWorkspaceClient.actions.sorted().forEach { add(JsonPrimitive(it)) }
                                }
                            )
                        }
                    )
                    listOf("run_id", "job_id", "run_attempt", "release_id", "page", "pr_number").forEach { name ->
                        put(
                            name,
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 1)
                            }
                        )
                    }
                    put(
                        "workflow_id",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Discovered workflow ID, filename or .github/workflows/release-build.yml path. Used by dispatch_workflow and optionally publish_release/release_status.")
                        }
                    )
                    put(
                        "inputs",
                        buildJsonObject {
                            put("type", "object")
                            put("description", "Input values declared by workflow_dispatch in the workflow file.")
                        }
                    )
                    put(
                        "tag_name",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Git tag for release actions, for example v0.9.30.0.")
                        }
                    )
                    put(
                        "target_commitish",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Branch, tag, or commit to target when creating a tag/release or dispatching a release workflow.")
                        }
                    )
                    put(
                        "release_name",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Display name for a GitHub release. Defaults to tag_name.")
                        }
                    )
                    put(
                        "prerelease",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "Whether the GitHub release is a prerelease.")
                        }
                    )
                    put(
                        "generate_release_notes",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "Ask GitHub to generate release notes when creating a direct release.")
                        }
                    )
                    put(
                        "release_strategy",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "enum",
                                buildJsonArray {
                                    add(JsonPrimitive("auto"))
                                    add(JsonPrimitive("workflow"))
                                    add(JsonPrimitive("direct"))
                                }
                            )
                            put("description", "publish_release strategy. auto prefers an active release workflow, workflow requires one, direct uses the Releases API.")
                        }
                    )
                    put(
                        "make_latest",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "enum",
                                buildJsonArray {
                                    add(JsonPrimitive("true"))
                                    add(JsonPrimitive("false"))
                                    add(JsonPrimitive("legacy"))
                                }
                            )
                            put("description", "GitHub make_latest value for create_release/update_release.")
                        }
                    )
                    put(
                        "query",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Search query when action is 'search_repositories' or 'search_issues'.")
                        }
                    )
                    put(
                        "owner",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Repository owner (user or organization). Required for get_file_contents and get_issue.")
                        }
                    )
                    put(
                        "repo",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Repository name. Required for get_file_contents and get_issue.")
                        }
                    )
                    put(
                        "path",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "File path within repository. Required for get_file_contents.")
                        }
                    )
                    put(
                        "ref",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Branch name, commit SHA, or tag. Used by code reads, workflow dispatch, release status, and release publication.")
                        }
                    )
                    put(
                        "issue_number",
                        buildJsonObject {
                            put("type", "integer")
                            put("description", "Issue or pull request number. Required for get_issue.")
                        }
                    )
                    put(
                        "content",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "UTF-8 file content for update_file.")
                        }
                    )
                    put(
                        "message",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Commit message for update_file.")
                        }
                    )
                    put(
                        "branch",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Branch name for create_branch or update_file.")
                        }
                    )
                    put("select_created_branch", buildJsonObject { put("type", "boolean") })
                    put(
                        "fixture_resources",
                        buildJsonObject {
                            put("type", "array")
                            put("items", buildJsonObject { put("enum", JsonArray(listOf("pull_request", "issue", "workflow").map(::JsonPrimitive))) })
                            put("uniqueItems", true)
                            put("maxItems", 3)
                        }
                    )
                    put("fixture_workflow", dev.chungjungsoo.gptmobile.data.github.GitHubCiFixture.planSchema())
                    put(
                        "fixture_plan",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf(JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN))))
                        }
                    )
                    put(
                        "base",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Base branch for create_branch or create_pull_request.")
                        }
                    )
                    put(
                        "head",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Head branch for create_pull_request or compare_refs.")
                        }
                    )
                    put(
                        "title",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Pull request title.")
                        }
                    )
                    put(
                        "body",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Pull request body.")
                        }
                    )
                    put(
                        "file_sha",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Existing blob SHA when replacing a file.")
                        }
                    )
                    listOf("start_line", "end_line").forEach { key ->
                        put(
                            key,
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 1)
                            }
                        )
                    }
                    put(
                        "draft",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "Draft state. For create_pull_request it defaults to true; for release creation/publication it defaults to false.")
                        }
                    )
                    put(
                        "event",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Review event: APPROVE, REQUEST_CHANGES, or COMMENT.")
                        }
                    )
                    put(
                        "merge_method",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Merge method: squash, merge, or rebase.")
                        }
                    )
                    put(
                        "workflow_run_id",
                        buildJsonObject {
                            put("type", "integer")
                            put("description", "Exact run ID from the workflow dispatch receipt; not an unrelated recent run.")
                        }
                    )
                    put(
                        "expected_head_sha",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Exact branch commit SHA read before preparing these changes; required for commit_files.")
                        }
                    )
                    put(
                        "files",
                        buildJsonObject {
                            put("type", "array")
                            put("minItems", 1)
                            put("maxItems", 20)
                            put("description", "UTF-8 file replacements committed together on an explicit working branch.")
                            put(
                                "items",
                                buildJsonObject {
                                    put("type", "object")
                                    put(
                                        "properties",
                                        buildJsonObject {
                                            put("path", buildJsonObject { put("type", "string") })
                                            put("content", buildJsonObject { put("type", "string") })
                                        }
                                    )
                                    put(
                                        "required",
                                        buildJsonArray {
                                            add(JsonPrimitive("path"))
                                            add(JsonPrimitive("content"))
                                        }
                                    )
                                }
                            )
                        }
                    )
                    put(
                        "pull_number",
                        buildJsonObject {
                            put("type", "integer")
                            put("description", "Pull request number.")
                        }
                    )
                    // The broad compatibility tool advertises the same explicit
                    // lifecycle fields as the compact repository facade.
                    (GitHubOperationTool.definition("github_repository").inputSchema["properties"] as JsonObject)
                        .filterKeys { it !in setOf("action", "view_cursor", "expected_head_sha") }
                        .forEach { (name, schema) -> put(name, schema) }
                }
            )
            put(
                "required",
                buildJsonArray {
                    add(JsonPrimitive("action"))
                }
            )
        }
    )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        if (!usesGatewayCopilot(arguments)) refreshCredential()
        val accounting = GitHubDispatchAccounting(forceLiveReads = arguments["verify_live"] == JsonPrimitive(true))
        return kotlinx.coroutines.withContext(accounting) {
            try {
                val action = (arguments["action"] as? JsonPrimitive)?.content.orEmpty()
                val selected = selectedRepository()
                val blockable = action in setOf("dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow")
                val repository = runCatching { dev.chungjungsoo.gptmobile.data.github.normalizeGitHubRepository((arguments["owner"] as? JsonPrimitive)?.content, (arguments["repo"] as? JsonPrimitive)?.content) }.getOrNull()
                val identity = buildJsonObject {
                    listOf("action", "workflow_id", "run_id", "expected_head_sha", "inputs").forEach { key -> arguments[key]?.let { put(key, it) } }
                    (arguments["workflow_id"] as? JsonPrimitive)?.content?.let { selector ->
                        put("workflow_id", runCatching { normalizeGitHubWorkflowSelector(selector) }.getOrDefault(selector))
                    }
                    put("owner", (repository?.first ?: selected?.owner).orEmpty().lowercase(java.util.Locale.ROOT))
                    put("repo", (repository?.second ?: selected?.repo).orEmpty().lowercase(java.util.Locale.ROOT))
                    put("ref", arguments["ref"] ?: JsonPrimitive(selected?.ref.orEmpty()))
                }
                val key = "blocked:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionJournal.canonical(identity).toString())
                val discoveryKey = "workflow-discovery:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("${identity["owner"]}|${identity["repo"]}")
                val discovery = operationBlocks.read(operationBlockScope, discoveryKey)?.get("revision") ?: JsonNull
                val blocked = if (blockable) operationBlocks.read(operationBlockScope, key)?.takeIf { it["discovery_revision"] == discovery } else null
                if (blocked != null) return@withContext accounting.finish(AgentToolResult(callId, ToolResultContent.Json(blocked), true, errorCode = "GITHUB_OPERATION_BLOCKED", dispatched = false), true)
                publicationAdmission?.let { acquire ->
                    val owner = (identity["owner"] as? JsonPrimitive)?.content.orEmpty()
                    val repo = (identity["repo"] as? JsonPrimitive)?.content.orEmpty()
                    val target = if (owner.isNotBlank() && repo.isNotBlank()) "$owner/$repo" else null
                    accounting.publicationFence = dev.chungjungsoo.gptmobile.data.github.GitHubPublicationFence(apiOrigins.hostIdentity, target, acquire)
                }
                val outcome = if (gatewayPublicationStore == null) {
                    executeTracked(callId, arguments)
                } else {
                    val branchKey = if (action == "create_pull_request") "head" else "branch"
                    dev.chungjungsoo.gptmobile.data.github.GitHubPublicationGate.execute(
                        apiOrigins.hostIdentity,
                        "${identity.getValue("owner").jsonPrimitive.content}/${identity.getValue("repo").jsonPrimitive.content}",
                        action.trim(),
                        (arguments[branchKey] as? JsonPrimitive)?.content,
                        (arguments["pull_number"] as? JsonPrimitive)?.content?.toIntOrNull(),
                        claims = {
                            val store = gatewayPublicationStore.get()
                            store.bindings(includeUpdates = false).map { binding ->
                                val request = binding.request
                                dev.chungjungsoo.gptmobile.data.github.GitHubPublicationGate.Claim(
                                    dev.chungjungsoo.gptmobile.data.github.GatewayGitHubHostPolicy.identity(request.githubHost),
                                    request.repository,
                                    request.taskScope,
                                    binding.job?.workingBranch ?: dev.chungjungsoo.gptmobile.data.github.gatewayDerivedWorkingBranch(request) ?: request.branch,
                                    request.base,
                                    binding.job?.pr,
                                    dev.chungjungsoo.gptmobile.data.github.GitHubPublicationGate.ownershipReleased(
                                        binding.job?.terminal,
                                        if (binding.job == null) store.admissionState(request.requestId) else null
                                    )
                                )
                            }
                        },
                        blocked = {
                            AgentToolResult(
                                callId,
                                ToolResultContent.Text("A saved Gateway job may still own this target. Check its status and reconcile the original work before publishing from this device."),
                                true,
                                errorCode = "GITHUB_PUBLICATION_PENDING",
                                dispatched = false
                            )
                        }
                    ) { executeTracked(callId, arguments) }
                }
                val observed = accounting.finish(outcome, action in MUTATING_ACTIONS)
                val resource = buildJsonObject {
                    if (action in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.actions) {
                        listOf("destination_owner", "destination_repo", "source_owner", "source_repo", "source_ref", "source_commit_sha", "operation_id", "expected_repository_id", "copy_mode", "visibility").forEach { field -> arguments[field]?.let { put(field, it) } }
                    } else {
                        listOf("owner", "repo", "ref", "branch", "commit_sha", "head_sha", "expected_head_sha", "expected_base_sha", "base_sha", "workflow_id", "run_id", "job_id", "run_attempt", "pull_number", "issue_number", "milestone_number", "release_id", "page", "per_page", "index_cursor").forEach { field ->
                            (if (field in setOf("owner", "repo")) identity[field] else arguments[field])?.let { put(field, it) }
                        }
                        selected?.ref?.takeIf { it.isNotBlank() }?.let { put("selected_ref", it) }
                    }
                }
                val result = observed.copy(executionReceipt = JsonObject(observed.executionReceipt.orEmpty() + mapOf("incident_id" to JsonPrimitive(incidentId(callId)), "resource_context" to resource)))
                if (!result.isError) targetPolicy.observeDiscovery(action, dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(result.content))
                if (action == "list_workflows" && !result.isError && (arguments["page"]?.jsonPrimitive?.intOrNull ?: 1) == 1) {
                    val payload = dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(result.content) as? JsonObject
                    payload?.get("workflows")?.let { inventory ->
                        operationBlocks.write(
                            operationBlockScope,
                            discoveryKey,
                            buildJsonObject {
                                put("revision", dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(inventory.toString()))
                            }
                        )
                    }
                }
                if (blockable &&
                    result.isError &&
                    result.executionReceipt?.get("requires_reconciliation") == JsonPrimitive(false) &&
                    (result.errorCode in setOf("INVALID_ARGUMENTS", "GITHUB_NOT_FOUND_OR_HIDDEN", "GITHUB_NOT_FOUND_OR_INACCESSIBLE", "GITHUB_ENDPOINT_PERMISSION_REQUIRED", "AUTH_REQUIRED") || result.errorCode?.startsWith("WORKFLOW_") == true)
                ) {
                    operationBlocks.write(
                        operationBlockScope,
                        key,
                        buildJsonObject {
                            put("code", "GITHUB_OPERATION_BLOCKED")
                            put("original_error_code", result.errorCode.orEmpty())
                            put("discovery_revision", discovery)
                            put("reason", dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(result.content))
                            put("request_fingerprint", key.removePrefix("blocked:"))
                            put("observed_at_ms", System.currentTimeMillis())
                            put("next_action", "This unchanged workflow request is blocked. Inspect github_ci action=workflows/definitions and the selected ref using the same account. Correct the workflow/input/ref/expected-head or credential state, or observe a changed workflow inventory before retrying; a new call ID does not resolve the blocker.")
                        }
                    )
                }
                result
            } catch (cancelled: CancellationException) {
                accounting.cancelled()
                throw cancelled
            } catch (_: Exception) {
                accounting.finish(AgentToolResult(callId, ToolResultContent.Text("GitHub execution state is unavailable. Retain this task and inspect saved receipts before retrying an operation."), true, dispatched = false, errorCode = "GITHUB_STATE_UNAVAILABLE"), (arguments["action"] as? JsonPrimitive)?.content in MUTATING_ACTIONS)
            }
        }
    }

    private suspend fun executeTracked(callId: String, arguments: JsonObject): AgentToolResult {
        if (credentialAdmissionFailed && !usesGatewayCopilot(arguments)) return AgentToolResult(callId, ToolResultContent.Text("GitHub authorization could not be verified. Check the internet connection and reconnect GitHub if authorization expired. No remote request was dispatched; reconcile any previous uncertain write before retrying."), true, errorCode = "GITHUB_AUTHORIZATION_UNVERIFIED", dispatched = false)
        if ((arguments["action"] as? JsonPrimitive)?.content in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.actions) {
            if (listOf("owner", "repo", "ref").any { it in arguments }) return AgentToolResult(callId, ToolResultContent.Text("Repository creation and transfer use explicit destination_owner/destination_repo and source_owner/source_repo/source_ref. Remove workspace owner/repo/ref fields; no operation was dispatched."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
            return executeEffective(callId, arguments)
        }

        val repository = try {
            dev.chungjungsoo.gptmobile.data.github.normalizeGitHubRepository(
                (arguments["owner"] as? JsonPrimitive)?.content,
                (arguments["repo"] as? JsonPrimitive)?.content
            )
        } catch (invalid: IllegalArgumentException) {
            return errorResult(callId, invalid.message ?: "Invalid repository reference.")
        }
        repositoryScope?.let { selected ->
            val action = (arguments["action"] as? JsonPrimitive)?.content.orEmpty()
            if (action in setOf("search_repositories", "search_code", "list_repositories", "list_organization_repositories") || (action == "build_index" && !selected.prepareIndex)) {
                return AgentToolResult(callId, ToolResultContent.Text("This programmer conversation uses the selected repository only. Use pinned repository search; index preparation requires its workspace option."), true, errorCode = "REPOSITORY_SCOPE_MISMATCH", dispatched = false)
            }
            val sourceRead = repository.first != null && repository.second != null && targetPolicy.suppliedRead(action, "${repository.first}/${repository.second}")
            if (!sourceRead && ((repository.first != null && !repository.first.equals(selected.owner, true)) || (repository.second != null && !repository.second.equals(selected.repo, true)))) {
                return AgentToolResult(callId, ToolResultContent.Text("This programmer conversation is bound to ${selected.owner}/${selected.repo}. Open a separate workspace to use another repository."), true, errorCode = "REPOSITORY_SCOPE_MISMATCH", dispatched = false)
            }
        }
        val normalizedArguments = buildJsonObject {
            arguments.forEach { (key, value) -> put(key, value) }
            repository.first?.let { put("owner", it) }
            repository.second?.let { put("repo", it) }
        }
        val selectedContext = selectedRepository()
        val effectiveArguments = buildJsonObject {
            normalizedArguments.forEach { (key, value) -> put(key, value) }
            selectedContext?.let { selected ->
                // Fill repository context field-by-field. A model may provide only owner or only repo;
                // requiring both to be absent left the complementary field missing and caused fast
                // validation failures even though a selected repository was available.
                if (normalizedArguments["owner"] == null) put("owner", selected.owner)
                if (normalizedArguments["repo"] == null) put("repo", selected.repo)
                val effectiveOwner = normalizedArguments["owner"]?.jsonPrimitive?.content ?: selected.owner
                val effectiveRepo = normalizedArguments["repo"]?.jsonPrimitive?.content ?: selected.repo
                val sameRepo = effectiveOwner.equals(selected.owner, true) && effectiveRepo.equals(selected.repo, true)
                if (sameRepo && normalizedArguments["ref"] == null) put("ref", selected.ref)
            }
        }
        targetPolicy.rejection((effectiveArguments["action"] as? JsonPrimitive)?.content.orEmpty(), effectiveArguments, selectedContext)?.let { rejection ->
            return AgentToolResult(callId, ToolResultContent.Json(rejection), true, errorCode = (rejection["error_code"] as JsonPrimitive).content, dispatched = false)
        }
        if (effectiveArguments["action"] == JsonPrimitive("resolve_context") && effectiveArguments["refresh"] == JsonPrimitive(true)) workflowPages.clear()
        return executeEffective(callId, effectiveArguments)
    }

    private suspend fun executeEffective(callId: String, arguments: JsonObject): AgentToolResult {
        val action = arguments["action"]?.jsonPrimitive?.content?.trim()
            ?: return errorResult(callId, "Missing required parameter: 'action'.")

        return try {
            val copilotMutation = action == "agent_merge_disable" || dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.requiresConsent(action, arguments)
            val dispatchedArguments = if (copilotMutation) {
                val live = copilotSettings?.invoke() ?: featureSettings
                val context = repositoryScope
                // Allow an explicitly approved disable as emergency cleanup even
                // when the opt-in was revoked after the PR was enrolled.
                val consentRequired = action != "agent_merge_disable"
                if (consentRequired &&
                    !dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.enabled(
                        live,
                        conversationId.toIntOrNull(),
                        context
                    )
                ) {
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Text("GitHub Copilot is off for this conversation. Enable it in the GitHub plugin and this chat's settings before requesting any Copilot mutation. Nothing was sent."),
                        true,
                        errorCode = "GITHUB_COPILOT_DISABLED",
                        dispatched = false
                    )
                }
                val configured = dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.allowedActions(live)
                if (action in setOf("agent_merge_enable", "agent_merge_update")) {
                    val requested = (arguments["allowed_actions"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                        ?: configured
                    val invalidSelection = requested.isEmpty() || requested.distinct().size != requested.size
                    val unauthorizedAction = requested.any { it !in configured }
                    if (invalidSelection || unauthorizedAction) {
                        return AgentToolResult(
                            callId,
                            ToolResultContent.Text("The requested Copilot repair permissions exceed the GitHub plugin's configured allowances. Nothing was dispatched."),
                            true,
                            errorCode = "GITHUB_COPILOT_DISABLED",
                            dispatched = false
                        )
                    }
                    JsonObject(arguments + ("allowed_actions" to JsonArray(requested.map(::JsonPrimitive))))
                } else {
                    arguments
                }
            } else {
                arguments
            }
            if (action in dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.actions) {
                copilotRouteRejection(action, dispatchedArguments)?.let { message ->
                    return AgentToolResult(callId, ToolResultContent.Text(message), true, errorCode = "GITHUB_COPILOT_ROUTE_MISMATCH", dispatched = false)
                }
                copilotBackend?.let { backend ->
                    if (action == "copilot_create_task") requireCopilotWriteAdmission()
                    val result = backend(action, dispatchedArguments)
                    if (result["status"] in setOf(JsonPrimitive("RECONCILE_REQUIRED"), JsonPrimitive("EXECUTION_IN_PROGRESS"))) return executionResult(callId, result)
                    if (result["status"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("FAILED"))) {
                        return AgentToolResult(callId, ToolResultContent.Json(result), true, errorCode = (result["code"] as? JsonPrimitive)?.content ?: "GITHUB_COPILOT_BLOCKED", dispatched = result["dispatched"] == JsonPrimitive(true))
                    }
                    require(result["execution_owner"] == JsonPrimitive("GITHUB_CLOUD") && result["orchestration_owner"] == JsonPrimitive(copilotOrchestrationOwner)) {
                        "The Copilot backend did not confirm the selected execution owner. Preserve its receipt and reconcile; never switch backends to retry."
                    }
                    return successResult(callId, result.toString())
                }
            }
            if (action in GitHubWorkspaceClient.actions) {
                if (action in setOf("delete_branch", "delete_fixture_branch")) {
                    (selectedRepository())?.let { selected ->
                        val sameRepo = arguments["owner"]?.jsonPrimitive?.content.orEmpty().equals(selected.owner, true) &&
                            arguments["repo"]?.jsonPrimitive?.content.orEmpty().equals(selected.repo, true)
                        require(!sameRepo || arguments["branch"]?.jsonPrimitive?.content != selected.ref) { "Cannot delete the selected workspace branch. Select another branch first." }
                    }
                }
                val selected = selectedRepository()
                val requested = "${arguments["owner"]?.jsonPrimitive?.content}/${arguments["repo"]?.jsonPrimitive?.content}"
                val sourceRead = selected != null && !requested.equals(selected.fullName, true) && targetPolicy.suppliedRead(action, requested)
                // Source snapshots have their own selected-context key; an upstream read
                // cannot move the destination branch or replace its staged patch.
                val client = if (sourceRead) sourceWorkspaceClients.getOrPut(requested.lowercase(java.util.Locale.ROOT)) { createWorkspaceClient(requested.lowercase(java.util.Locale.ROOT)) } else workspaceClient
                val result = client.execute(action, dispatchedArguments)
                val checkpoint = result as? JsonObject
                if (action in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.actions && checkpoint != null && checkpoint["status"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("FAILED"))) {
                    return AgentToolResult(callId, ToolResultContent.Json(checkpoint), true, errorCode = (checkpoint["error_code"] as? JsonPrimitive)?.content, dispatched = checkpoint["dispatched"] == JsonPrimitive(true))
                }
                if (checkpoint != null && (checkpoint["status"] as? JsonPrimitive)?.content in setOf("RECONCILE_REQUIRED", "EXECUTION_IN_PROGRESS")) return executionResult(callId, checkpoint)
                val destination = (checkpoint?.get("destination_repository") as? JsonPrimitive)?.content
                val requiresSelection = action in dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.actions &&
                    checkpoint?.get("status") == JsonPrimitive("VERIFIED") &&
                    checkpoint["remote_state_verified"] == JsonPrimitive(true) &&
                    !destination.isNullOrBlank() &&
                    !destination.equals(selected?.fullName, true) &&
                    dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryAcceptance.requiresAdditionalEvidence(taskRequest.orEmpty())
                val presented = if (requiresSelection) {
                    JsonObject(
                        requireNotNull(checkpoint) + buildJsonObject {
                            put("user_input_required", true)
                            put("task_complete", false)
                            put(
                                "next_action",
                                buildJsonObject {
                                    put("user_action", "CHANGE_REPOSITORY")
                                    put("destination_repository", destination)
                                    put("resume_saved_request", true)
                                }
                            )
                            put("agent_instruction", "The repository operation is verified, but the requested implementation has not run. Ask the user to use Change repository to select $destination, then resume the saved request. Keep this receipt; do not repeat creation or attempt dependent writes through the previous workspace.")
                        }
                    )
                } else {
                    result
                }
                return successResult(callId, presented.toString())
            }
            when (action) {
                "watch_checks" -> {
                    val watch = watchChecks ?: return AgentToolResult(callId, ToolResultContent.Text("Check monitoring needs a connected GitHub account and an existing chat. Use the PR or CI read tools to inspect the current state."), true, errorCode = "TOOL_UNAVAILABLE", dispatched = false)
                    successResult(callId, watch(arguments).toString())
                }
                "search_repositories" -> handleSearchRepositories(callId, arguments)
                "search_issues" -> handleSearchIssues(callId, arguments)
                "get_file_contents" -> handleGetFileContents(callId, arguments)
                "get_issue" -> handleGetIssue(callId, arguments)
                "search_code" -> handleSearchCode(callId, arguments)
                "get_pull_request" -> handleGetPullRequest(callId, arguments)
                "list_pull_requests" -> handleListPullRequests(callId, arguments)
                "list_workflow_runs" -> handleListWorkflowRuns(callId, arguments)
                "list_workflows", "get_workflow_run", "list_workflow_jobs", "get_workflow_job", "list_workflow_artifacts", "get_job_logs", "dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow" -> handleWorkflowAction(callId, action, arguments)
                "create_branch" -> executeNativeMutation(callId, action, arguments) { handleCreateBranch(callId, arguments) }
                "create_issue_comment" -> executeNativeMutation(callId, action, arguments) { handleIssueComment(callId, arguments) }
                "update_file" -> {
                    require(engineeringPrepare == null) { "Use stage_patch and commit_staged_patch to submit the exact patch for persisted user approval in GitHub review." }
                    handleUpdateFile(callId, arguments)
                }
                "create_pull_request" -> executeNativeMutation(callId, action, arguments) { handleCreatePullRequest(callId, arguments) }
                else -> errorResult(callId, "Unknown GitHub action: '$action'.")
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            val result = classifyGitHubFailure(callId, action, arguments, throwable)
            val stage = throwable.suppressed.filterIsInstance<dev.chungjungsoo.gptmobile.data.github.GitHubPrReadStage>().singleOrNull()
            if (stage == null) result else result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + stage.observation))
        }
    }

    /** A persisted payload cannot move between Android and a different Gateway during recovery. */
    private fun usesGatewayCopilot(arguments: JsonObject) = copilotOrchestrationOwner == "GATEWAY" &&
        copilotBackend != null &&
        (arguments["action"] as? JsonPrimitive)?.content in dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.actions

    private suspend fun copilotRouteRejection(action: String, arguments: JsonObject): String? {
        if (!copilotRoutingValid()) return "The selected Copilot execution owner changed after this call was prepared. Restore the original route to resume its receipt or start a newly reviewed request; no request was dispatched."
        if (copilotOrchestrationOwner !in setOf("ANDROID_DIRECT", "GATEWAY") ||
            (copilotOrchestrationOwner == "GATEWAY") != (copilotBackend != null) ||
            copilotOrchestrationOwner == "GATEWAY" &&
            copilotRouteIdentity.isBlank()
        ) {
            return "The selected Copilot execution owner is unavailable. Restore that route before continuing; no automatic backend fallback is allowed."
        }
        val route = if (copilotOrchestrationOwner == "ANDROID_DIRECT") apiOrigins.hostIdentity else copilotRouteIdentity
        val requestId = (arguments["request_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val requestKey = "execution:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("copilot-route.request|$requestId")
        fun matches(row: JsonObject) = row["orchestration_owner"] == JsonPrimitive(copilotOrchestrationOwner) && row["route_identity"] == JsonPrimitive(route)
        val mismatch = "This Copilot request is retained under another execution owner or Gateway route. Resume it through the original route and reconcile its remote receipt; changing a request ID does not authorize another cloud creation."
        if (action != "copilot_create_task") {
            if (requestId.isNotBlank()) operationBlocks.read(copilotRouteScope, requestKey)?.let { if (!matches(it)) return mismatch }
            return null
        }
        require(connectionUid.isNotBlank() && conversationId.isNotBlank() && durableIdentity.isNotBlank()) { "Copilot creation requires a selected GitHub connection and saved conversation." }
        require(requestId.matches(Regex("[A-Za-z0-9_.:-]{1,80}"))) { "Supply a stable request_id for Copilot creation and recovery." }
        val payload = dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.creationIdentity(arguments)
        val payloadHash = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionJournal.canonical(payload).toString())
        val claim = buildJsonObject {
            put("status", "PROTECTED_GUARD")
            put("orchestration_owner", copilotOrchestrationOwner)
            put("route_identity", route)
            put("payload_hash", payloadHash)
        }
        val request = operationBlocks.update(copilotRouteScope, requestKey) { it ?: claim }
        if (!matches(request) || request["payload_hash"] != JsonPrimitive(payloadHash)) return mismatch
        val payloadKey = "execution:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("copilot-route.payload|$payloadHash")
        val retained = operationBlocks.update(copilotRouteScope, payloadKey) { it ?: claim }
        return mismatch.takeUnless { matches(retained) }
    }

    /** Recheck after ref reads and queue admission, immediately before native POST dispatch. */
    private suspend fun requireCopilotWriteAdmission() {
        if (!copilotRoutingValid()) throw dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.AdmissionRejected("GITHUB_COPILOT_ROUTE_MISMATCH", "The selected Copilot execution owner changed. No cloud creation was dispatched; restore the original route before resuming.")
        requireCopilotConsent()
    }

    private suspend fun requireCopilotConsent() {
        val live = copilotSettings?.invoke() ?: featureSettings
        if (!dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.enabled(live, conversationId.toIntOrNull(), repositoryScope)) {
            throw dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.AdmissionRejected("GITHUB_COPILOT_DISABLED", "Copilot consent was revoked while this request was being prepared. No Copilot mutation was dispatched.")
        }
    }

    /** Legacy native writes share the same task-scoped publication fence as workspace writes. */
    private suspend fun executeNativeMutation(callId: String, action: String, arguments: JsonObject, block: suspend () -> AgentToolResult): AgentToolResult {
        fun text(key: String) = (arguments[key] as? JsonPrimitive)?.content.orEmpty()
        // Context defaults, display selectors and call IDs do not change the HTTP
        // mutation. They must not release its publication fence after a lost reply.
        val identity = buildJsonObject {
            put("owner", text("owner").trim().lowercase())
            put("repo", text("repo").trim().lowercase())
            when (action) {
                "create_branch" -> {
                    put("branch", dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(text("branch")))
                    put("base", dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(text("base").ifBlank { "main" }))
                    put("expected_head_sha", text("expected_head_sha").lowercase())
                }
                "create_issue_comment" -> {
                    put("pull_number", text("pull_number").toLongOrNull()?.toString().orEmpty())
                    put("body", text("body"))
                    // The head guard is checked before the first POST, but does not
                    // change its target or body and cannot release an uncertain POST.
                }
                "create_pull_request" -> {
                    put("title", text("title").trim())
                    put("head", text("head").trim())
                    put("base", text("base").trim().ifBlank { "main" })
                    put("body", text("body"))
                    put("draft", arguments["draft"] ?: JsonPrimitive(true))
                }
                else -> error("Unsupported native mutation fence")
            }
        }
        var original: AgentToolResult? = null
        var reconciledNow = false
        var preDispatchFailure: Exception? = null
        val checkpoint = try {
            workspaceClient.trackExecution(
                "native.$action",
                identity,
                reconcile = if (action == "create_branch") {
                    {
                        reconcileBranch(arguments)?.also { reconciledNow = true }
                    }
                } else {
                    null
                }
            ) {
                val result = try {
                    block().also { original = it }
                } catch (failure: Exception) {
                    if (failure is CancellationException ||
                        failure is dev.chungjungsoo.gptmobile.data.github.GitHubExecutionBlocked ||
                        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.github.GitHubMutationAttempts]?.uncertainOrAccepted == true
                    ) {
                        throw failure
                    }
                    // Every native write is accounted before transmission. A failed
                    // read preflight cannot create an uncertain publication fence.
                    preDispatchFailure = failure
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected(0, "Native action stopped before a mutation was dispatched")
                }
                if (result.isError) throw dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected(0, result.errorCode ?: "Native action did not complete")
                dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(result.content)
            }
        } catch (rejected: dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected) {
            return original?.takeIf { it.isError } ?: throw (preDispatchFailure ?: rejected)
        }
        val result = executionResult(callId, checkpoint)
        if (reconciledNow) return result.copy(content = ToolResultContent.Json(checkpoint), sharedResult = false, dispatched = true)
        return if (original?.content is ToolResultContent.Json && !result.isError) result.copy(content = ToolResultContent.Json(checkpoint)) else result
    }

    /** A matching exact ref settles the requested final state; absence/hidden refs never release a write fence. */
    private suspend fun reconcileBranch(arguments: JsonObject): JsonObject? {
        val expected = (arguments["expected_head_sha"] as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return null
        val owner = (arguments["owner"] as? JsonPrimitive)?.content ?: return null
        val repo = (arguments["repo"] as? JsonPrimitive)?.content ?: return null
        val branch = dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch((arguments["branch"] as? JsonPrimitive)?.content.orEmpty())
        val response = getGitHubApi("$BASE_URL/repos/$owner/$repo/git/ref/heads/${GitHubWorkspaceClient.segment(branch)}")
        if (!response.status.isSuccess()) return null
        val ref = runSuspendCatching { jsonParser.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull() ?: return null
        if (ref["ref"] != JsonPrimitive("refs/heads/$branch") || (ref["object"] as? JsonObject)?.get("sha") != JsonPrimitive(expected)) return null
        return buildJsonObject {
            put("branch", branch)
            put("head_sha", expected)
            put("expected_head_sha", expected)
            put("base_sha", expected)
            put("reconciled", true)
            put("already_exists", true)
            put("created", false)
            put("matches_requested_base", true)
            put("remote_state_verified", true)
            put("verification", "REMOTE_REF_AND_EXPECTED_HEAD")
            put("receipt", ref)
            put("message", "The exact requested branch and head were observed. The uncertain creation was not repeated; this proves final state, not who created it.")
        }
    }

    private suspend fun handleSearchRepositories(callId: String, arguments: JsonObject): AgentToolResult {
        val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (query.isNullOrEmpty()) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text("Parameter 'query' must be a non-blank string for action 'search_repositories'. Use the user's search criteria; no repository was guessed and no request was sent."),
                true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false
            )
        }
        val encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val page = (arguments["page"]?.jsonPrimitive?.intOrNull ?: 1).also { require(it in 1..34) }
        val url = "$BASE_URL/search/repositories?q=$encodedQuery&per_page=30&page=$page"
        val response = getGitHubApi(url)
        val text = response.bodyAsText()

        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }

        val json = jsonParser.parseToJsonElement(text).jsonObject
        val items = json["items"]?.jsonArray ?: JsonArray(emptyList())
        val summary = buildJsonObject {
            put("total_count", json["total_count"] ?: JsonNull)
            put("incomplete_results", json["incomplete_results"] ?: JsonNull)
            put("page", page)
            val more = page * 30 < minOf(json["total_count"]?.jsonPrimitive?.intOrNull ?: 0, 1000)
            put("has_more", more)
            put("search_limit", 1000)
            if (more) {
                put(
                    "continuation",
                    buildJsonObject {
                        put("action", "search_repositories")
                        put("query", query)
                        put("page", page + 1)
                    }
                )
            }
            put(
                "items",
                buildJsonArray {
                    items.forEach { item ->
                        val obj = item.jsonObject
                        add(
                            buildJsonObject {
                                listOf("id", "node_id", "owner", "fork", "forks_count", "default_branch", "languages_url", "updated_at", "pushed_at", "visibility", "archived").forEach { key -> obj[key]?.let { put(key, it) } }
                                put("full_name", obj["full_name"] ?: JsonPrimitive(""))
                                put("description", obj["description"] ?: JsonPrimitive(""))
                                put("stargazers_count", obj["stargazers_count"] ?: JsonPrimitive(0))
                                put("language", obj["language"] ?: JsonPrimitive(""))
                                put("html_url", obj["html_url"] ?: JsonPrimitive(""))
                            }
                        )
                    }
                }
            )
        }
        return successResult(callId, summary.toString())
    }

    private suspend fun handleSearchIssues(callId: String, arguments: JsonObject): AgentToolResult {
        val query = arguments["query"]?.jsonPrimitive?.content?.trim()
        if (query.isNullOrEmpty()) {
            return errorResult(callId, "Parameter 'query' is required for action 'search_issues'.")
        }
        val encodedQuery = URLEncoder.encode(dev.chungjungsoo.gptmobile.data.github.normalizeGitHubIssueQuery(query), StandardCharsets.UTF_8.name())
        val url = "$BASE_URL/search/issues?q=$encodedQuery&per_page=10"
        val response = getGitHubApi(url)
        val text = response.bodyAsText()

        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }

        val json = jsonParser.parseToJsonElement(text).jsonObject
        val items = json["items"]?.jsonArray ?: JsonArray(emptyList())
        val summary = buildJsonObject {
            put("total_count", json["total_count"] ?: JsonPrimitive(0))
            put(
                "items",
                buildJsonArray {
                    items.take(10).forEach { item ->
                        val obj = item.jsonObject
                        add(
                            buildJsonObject {
                                put("number", obj["number"] ?: JsonPrimitive(0))
                                put("title", obj["title"] ?: JsonPrimitive(""))
                                put("state", obj["state"] ?: JsonPrimitive(""))
                                put("html_url", obj["html_url"] ?: JsonPrimitive(""))
                                put("created_at", obj["created_at"] ?: JsonPrimitive(""))
                            }
                        )
                    }
                }
            )
        }
        return successResult(callId, summary.toString())
    }

    private suspend fun handleGetFileContents(callId: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim()
        val path = arguments["path"]?.jsonPrimitive?.content?.trim()
        val ref = arguments["ref"]?.jsonPrimitive?.content?.trim()

        if (owner.isNullOrEmpty() || repo.isNullOrEmpty() || path.isNullOrEmpty()) {
            return errorResult(callId, "Parameters 'owner', 'repo', and 'path' are required for action 'get_file_contents'.")
        }

        val cleanPath = path.removePrefix("/")
        val refQuery = if (!ref.isNullOrEmpty()) "?ref=${URLEncoder.encode(ref, StandardCharsets.UTF_8.name())}" else ""
        val url = "$BASE_URL/repos/$owner/$repo/contents/$cleanPath$refQuery"
        val response = getGitHubApi(url)
        val text = response.bodyAsText()

        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }

        val json = jsonParser.parseToJsonElement(text).jsonObject
        val encoding = json["encoding"]?.jsonPrimitive?.content
        val contentBase64 = json["content"]?.jsonPrimitive?.content?.replace("\n", "") ?: ""

        val decodedContent = if (encoding == "base64" && contentBase64.isNotEmpty()) {
            try {
                String(Base64.getDecoder().decode(contentBase64), StandardCharsets.UTF_8)
            } catch (e: Exception) {
                "[Failed to decode base64 content: ${e.message}]"
            }
        } else {
            text
        }

        val truncated = truncate(decodedContent, MAX_OUTPUT_CHARS)
        return successResult(callId, truncated)
    }

    private suspend fun handleGetIssue(callId: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim()
        val issueNumber = arguments["issue_number"]?.jsonPrimitive?.intOrNull

        if (owner.isNullOrEmpty() || repo.isNullOrEmpty() || issueNumber == null) {
            return errorResult(callId, "Parameters 'owner', 'repo', and 'issue_number' are required for action 'get_issue'.")
        }

        val url = "$BASE_URL/repos/$owner/$repo/issues/$issueNumber"
        val response = getGitHubApi(url)
        val text = response.bodyAsText()

        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }

        val json = jsonParser.parseToJsonElement(text).jsonObject
        val summary = buildJsonObject {
            put("number", json["number"] ?: JsonPrimitive(issueNumber))
            put("title", json["title"] ?: JsonPrimitive(""))
            put("state", json["state"] ?: JsonPrimitive(""))
            put("user", json["user"]?.jsonObject?.get("login") ?: JsonPrimitive(""))
            put("created_at", json["created_at"] ?: JsonPrimitive(""))
            put("body", JsonPrimitive(truncate(json["body"]?.jsonPrimitive?.content ?: "", 4000)))
            put("html_url", json["html_url"] ?: JsonPrimitive(""))
        }
        return successResult(callId, summary.toString())
    }

    private suspend fun handleSearchCode(callId: String, arguments: JsonObject): AgentToolResult {
        val query = arguments["query"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (query.isEmpty()) {
            return errorResult(callId, "Parameter 'query' is required.")
        }
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim()
        val scoped =
            if (!owner.isNullOrBlank() && !repo.isNullOrBlank()) {
                "$query repo:$owner/$repo"
            } else {
                query
            }
        val response = getGitHubApi(
            "$BASE_URL/search/code?q=${URLEncoder.encode(scoped, StandardCharsets.UTF_8.name())}&per_page=20"
        )
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }
        val json = jsonParser.parseToJsonElement(text).jsonObject
        val summary = buildJsonObject {
            put("total_count", json["total_count"] ?: JsonPrimitive(0))
            put(
                "items",
                buildJsonArray {
                    (json["items"]?.jsonArray ?: JsonArray(emptyList())).take(20).forEach { item ->
                        val obj = item.jsonObject
                        add(
                            buildJsonObject {
                                put("name", obj["name"] ?: JsonPrimitive(""))
                                put("path", obj["path"] ?: JsonPrimitive(""))
                                put("html_url", obj["html_url"] ?: JsonPrimitive(""))
                                put("repository", obj["repository"]?.jsonObject?.get("full_name") ?: JsonPrimitive(""))
                            }
                        )
                    }
                }
            )
        }
        return successResult(callId, summary.toString())
    }

    private suspend fun handleListPullRequests(callId: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (owner.isEmpty() || repo.isEmpty()) {
            return errorResult(callId, "Parameters 'owner' and 'repo' are required.")
        }
        val parameters = dev.chungjungsoo.gptmobile.data.github.GitHubPullRequestQuery.parameters(arguments)
        val page = parameters.getValue("page").jsonPrimitive.intOrNull!!
        val perPage = parameters.getValue("per_page").jsonPrimitive.intOrNull!!
        val response = getGitHubApi("$BASE_URL/repos/$owner/$repo/pulls?${dev.chungjungsoo.gptmobile.data.github.GitHubPullRequestQuery.encode(parameters)}")
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }
        val items = jsonParser.parseToJsonElement(text).jsonArray
        val summary = buildJsonArray {
            items.forEach { item ->
                add(
                    buildJsonObject {
                        listOf("number", "title", "state", "draft", "html_url", "created_at", "updated_at").forEach { key -> item.jsonObject[key]?.let { put(key, it) } }
                        listOf("head", "base").forEach { key -> item.jsonObject[key]?.let { put(key, compactGitRef(it.jsonObject)) } }
                    }
                )
            }
        }
        return successResult(
            callId,
            buildJsonObject {
                put("pull_requests", summary)
                put("page", page)
                put("per_page", perPage)
                put("has_more", items.size == perPage && page < 1000)
                if (items.size == perPage && page < 1000) {
                    put(
                        "continuation",
                        JsonObject(
                            parameters + buildJsonObject {
                                put("action", "list_pull_requests")
                                put("owner", owner)
                                put("repo", repo)
                                put("page", page + 1)
                            }
                        )
                    )
                }
            }.toString()
        )
    }

    private suspend fun handleGetPullRequest(callId: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        val number = arguments["pull_number"]?.jsonPrimitive?.intOrNull ?: arguments["issue_number"]?.jsonPrimitive?.intOrNull
        if (owner.isEmpty() || repo.isEmpty() || number == null) {
            return errorResult(callId, "Parameters 'owner', 'repo', and 'pull_number' are required.")
        }
        val response = getGitHubApi("$BASE_URL/repos/$owner/$repo/pulls/$number")
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, arguments["action"]?.jsonPrimitive?.content.orEmpty(), arguments, response, text)
        }
        val result = jsonParser.parseToJsonElement(text).jsonObject
        val summary = buildJsonObject {
            listOf("number", "title", "state", "draft", "html_url", "mergeable", "mergeable_state", "merged", "changed_files").forEach { key -> result[key]?.let { put(key, it) } }
            listOf("head", "base").forEach { key -> result[key]?.let { put(key, compactGitRef(it.jsonObject)) } }
            put("body", truncate(result["body"]?.jsonPrimitive?.content.orEmpty(), 8000))
        }
        return successResult(callId, summary.toString())
    }

    private suspend fun handleListWorkflowRuns(callId: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (owner.isEmpty() || repo.isEmpty()) {
            return errorResult(callId, "Parameters 'owner' and 'repo' are required.")
        }
        val page = arguments["page"]?.jsonPrimitive?.intOrNull ?: 1
        val perPage = arguments["per_page"]?.jsonPrimitive?.intOrNull ?: 100
        require(page in 1..1000 && perPage in 1..100) { "page must be 1–1000 and per_page 1–100." }
        val filters = listOf("branch", "status", "actor", "event", "created", "head_sha").mapNotNull { key ->
            arguments[key]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { key to it }
        }.toMap().toMutableMap()
        arguments["commit_sha"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { filters["head_sha"] = it }
        val workflow = arguments["workflow_id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val route = if (workflow == null) "runs" else "workflows/${normalizeGitHubWorkflowSelector(workflow)}/runs"
        val query = buildList {
            add("per_page=$perPage")
            add("page=$page")
            filters.forEach { (key, value) -> add("$key=${GitHubWorkspaceClient.segment(value)}") }
        }.joinToString("&")
        val url = "$BASE_URL/repos/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}/actions/$route?$query"
        var response = getGitHubApi(url)
        if (!response.status.isSuccess()) return classifyGitHubHttpFailure(callId, "list_workflow_runs", arguments, response, response.bodyAsText())
        var json = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(response.bodyAsText())
        // GitHub's changing run index can report a count before its matching rows are visible.
        // Re-read the identical filtered page once. The second observation stands on its own.
        if (filters.isNotEmpty() &&
            json["workflow_runs"] == JsonArray(emptyList()) &&
            (json["total_count"]?.jsonPrimitive?.intOrNull ?: 0) > (page - 1) * perPage
        ) {
            response = getGitHubApi(url)
            if (!response.status.isSuccess()) return classifyGitHubHttpFailure(callId, "list_workflow_runs", arguments, response, response.bodyAsText())
            json = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(response.bodyAsText())
        }
        val runs = json["workflow_runs"] as? JsonArray
            ?: return errorResult(callId, "GITHUB_UNEXPECTED_RESPONSE · GitHub returned a workflow run page without its rows.")
        val total = json["total_count"]?.jsonPrimitive?.intOrNull
        val searchLimit = if (filters.isNotEmpty()) 1000 else Int.MAX_VALUE
        val more = if (total != null) page * perPage < minOf(total, searchLimit) else runs.size == perPage && page * perPage < searchLimit
        val compact = buildJsonObject {
            put("total_count", json["total_count"] ?: JsonNull)
            put("page", page)
            put("per_page", perPage)
            put("returned", runs.size)
            put("has_more", more)
            put("history_truncated", total == null || total > searchLimit)
            put("traversal_complete", !more)
            put("history_complete", page == 1 && !more && total != null && runs.size == total && total <= searchLimit)
            put("completion_note", "This response contains one page. Consuming the final page alone does not prove earlier pages were read; use the resumable history collector for an audited total.")
            if (filters.isNotEmpty()) {
                put("search_limit", 1000)
                put("limit_note", "GitHub caps filtered run searches at 1,000 results. Narrow created to smaller date ranges for complete history.")
            }
            if (more) put("continuation", JsonObject(arguments + mapOf("action" to JsonPrimitive("list_workflow_runs"), "page" to JsonPrimitive(page + 1), "per_page" to JsonPrimitive(perPage))))
            put(
                "workflow_runs",
                buildJsonArray {
                    runs.forEach { item ->
                        add(
                            buildJsonObject {
                                // Avoid retaining nested actor/commit objects which make a
                                // valid workflow page exceed the model-visible byte allowance.
                                listOf("id", "workflow_id", "name", "path", "display_title", "event", "status", "conclusion", "head_branch", "head_sha", "run_number", "run_attempt", "run_started_at", "created_at", "updated_at", "html_url", "jobs_url", "logs_url", "artifacts_url").forEach { key ->
                                    item.jsonObject[key]?.let { put(key, it) }
                                }
                                for (key in listOf("actor", "triggering_actor")) {
                                    (item.jsonObject[key] as? JsonObject)?.let { actor ->
                                        put(key, JsonObject(actor.filterKeys { it in setOf("login", "id") }))
                                    }
                                }
                                (item.jsonObject["head_commit"] as? JsonObject)?.let { commit ->
                                    put("head_commit", JsonObject(commit.filterKeys { it == "id" }))
                                }
                            }
                        )
                    }
                }
            )
        }
        return successResult(callId, compact.toString())
    }

    private suspend fun handleWorkflowAction(callId: String, action: String, arguments: JsonObject): AgentToolResult {
        val owner = arguments["owner"]?.jsonPrimitive?.content.orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content.orEmpty()
        require(Regex("[A-Za-z0-9_.-]+").matches(owner) && Regex("[A-Za-z0-9_.-]+").matches(repo)) { "Valid owner and repo are required." }
        fun positiveId(name: String): Long = requireNotNull(arguments[name]?.jsonPrimitive?.content?.toLongOrNull()?.takeIf { it > 0 }) { "A positive $name is required." }
        val base = "$BASE_URL/repos/$owner/$repo/actions"
        val page = arguments["page"]?.jsonPrimitive?.intOrNull ?: 1
        require(page in 1..1000) { "Page must be between 1 and 1000." }
        val perPage = arguments["per_page"]?.jsonPrimitive?.intOrNull ?: 30
        require(perPage in 1..100) { "per_page must be between 1 and 100." }
        val pagination = "?per_page=$perPage&page=$page"
        val write = action in setOf("dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow")
        if (write) requireToken()
        if ("expected_source_sha256" in arguments) {
            require(action == "get_job_logs" && (arguments["expected_source_sha256"] as? JsonPrimitive)?.content?.matches(Regex("[a-f0-9]{64}")) == true) { "expected_source_sha256 requires logs and an exact lowercase SHA-256 digest." }
        }
        if (action == "get_job_logs") {
            val jobId = positiveId("job_id")
            val credential = requestCredential()
            check(!credential.authenticationRejected.get()) { "GitHub authentication was rejected before CI source delivery." }
            val metadataGeneration = responseCache.ciLogGeneration()
            val metadataKey = dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIdentity.metadataKey(
                apiOrigins.rest,
                credential.token,
                "$durableIdentity|$connectionUid|$conversationId|$taskId",
                arguments
            )
            val cachedJob = metadataKey?.takeIf { featureSettings.githubConditionalReads && arguments["verify_live"] != JsonPrimitive(true) }?.let {
                responseCache.getCiLogJob(it, arguments, (featureSettings.pluginExecution[dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB]?.githubCacheSeconds ?: 15).toLong() * 1000)
            }
            val job = if (cachedJob != null) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                GitHubDispatchAccounting.cached(cachedJob.storedAtMillis)
                scheduler.recordCacheHit()
                cachedJob.value.jsonObject
            } else {
                val response = getGitHubApi("$base/jobs/$jobId")
                val text = response.bodyAsText()
                if (!response.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, arguments, response, text)
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(text)
            }
            val jobObservedAtMillis = cachedJob?.storedAtMillis ?: System.currentTimeMillis()
            dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateJob(job, arguments)
            if (job["status"] != JsonPrimitive("completed")) {
                return successResult(
                    callId,
                    buildJsonObject {
                        put("status", "PENDING_LOG_AVAILABILITY")
                        put("job_id", jobId)
                        listOf("run_id", "head_sha", "head_branch").forEach { key -> job[key]?.let { put(key, it) } }
                        put("job_status", job["status"] ?: JsonPrimitive("unknown"))
                        put("logs_available", false)
                        put("complete", false)
                        put("retry_when", "The observed job status changes to completed. Use a background check watch; do not repeat unchanged log downloads.")
                    }.toString()
                )
            }
            val sourceBinding = dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIdentity.source(owner, repo, job)
            val log = dev.chungjungsoo.gptmobile.data.github.GitHubCiLogReader(
                httpClient,
                credential.token,
                scheduler,
                responseCache,
                authenticationRejected = credential.authenticationRejected,
                apiOrigins = apiOrigins,
                authorizeRead = {
                    refreshCredential()
                    val current = requestCredential()
                    check(current.token == credential.token && !current.authenticationRejected.get()) { "CI_LOG_AUTHORITY_CHANGED: Reacquire the log with current repository authorization." }
                }
            ).read(
                "/repos/$owner/$repo/actions/jobs/$jobId/logs",
                immutable = sourceBinding != null,
                sourceBinding = sourceBinding.orEmpty()
            )
            if (cachedJob != null && metadataGeneration != responseCache.ciLogGeneration()) {
                throw dev.chungjungsoo.gptmobile.data.github.GitHubReadValidation(
                    "GITHUB_CI_METADATA_CHANGED",
                    buildJsonObject {
                        put("code", "GITHUB_CI_METADATA_CHANGED")
                        put("message", "The retained job observation was invalidated during this read. Refresh this exact job before continuing its captured log.")
                    }
                )
            }
            (arguments["expected_source_sha256"] as? JsonPrimitive)?.content?.let { expected ->
                if (log.sourceSha256 != expected) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubReadValidation(
                        "GITHUB_CI_SOURCE_CHANGED",
                        buildJsonObject {
                            put("code", "GITHUB_CI_SOURCE_CHANGED")
                            put("message", "The captured job log changed. Keep earlier slices separate and acquire a new complete source before continuing.")
                            put("expected_source_sha256", expected)
                            put("observed_source_sha256", log.sourceSha256)
                        }
                    )
                }
            }
            if (cachedJob == null && metadataKey != null && log.complete) responseCache.putCiLogJob(metadataKey, job, arguments, metadataGeneration, jobObservedAtMillis)
            val safe = dev.chungjungsoo.gptmobile.data.github.GitHubCiLogSanitizer.sanitize(log, listOf(credential.token))
            val page = dev.chungjungsoo.gptmobile.data.github.GitHubCiLogPage.render(safe, arguments, job = job)
            return successResult(callId, JsonObject(page + job.filterKeys { it in setOf("run_id", "head_sha", "head_branch", "run_attempt") } + ("job_status" to JsonPrimitive("completed"))).toString())
        }
        if (action == "dispatch_workflow" && arguments["workflow_id"]?.jsonPrimitive?.content.isNullOrBlank()) {
            val discovery = handleWorkflowAction(callId, "list_workflows", arguments)
            if (discovery.isError) return discovery
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("message", "Select an explicit workflow_id and ref from discovery before dispatching. No workflow was started.")
                        put(
                            "discovery",
                            when (val content = discovery.content) {
                                is ToolResultContent.Json -> content.value
                                is ToolResultContent.Text -> jsonParser.parseToJsonElement(content.text)
                                else -> JsonPrimitive("Use github_ci action=workflows.")
                            }
                        )
                    }
                ),
                true,
                errorCode = "WORKFLOW_SELECTION_REQUIRED",
                dispatched = false
            )
        }
        var observedAttempt: JsonElement? = null
        if (write) workflowWritePrecondition(callId, action, arguments, base) { observedAttempt = it["run_attempt"] }?.let { return it }
        var runObservation: JsonObject? = null
        if (action in setOf("list_workflow_jobs", "list_workflow_artifacts")) {
            val runId = positiveId("run_id")
            val runResponse = getGitHubApi("$base/runs/$runId")
            val runText = runResponse.bodyAsText()
            if (!runResponse.status.isSuccess()) {
                val failure = classifyGitHubHttpFailure(callId, action, arguments, runResponse, runText)
                return failure.copy(
                    content = ToolResultContent.Json(
                        buildJsonObject {
                            put("error_code", failure.errorCode ?: "GITHUB_RUN_UNAVAILABLE")
                            put("http_status", runResponse.status.value)
                            put("run_id", runId)
                            put("message", "The requested run could not be verified. Discover runs for this repository; never replace the ID with an estimate. Jobs were not requested.")
                            put("recovery_required", true)
                            put(
                                "recovery_call",
                                buildJsonObject {
                                    put("tool", "github_ci" + modelToolName.removePrefix("github"))
                                    put(
                                        "arguments",
                                        buildJsonObject {
                                            put("action", "runs")
                                            put("owner", owner)
                                            put("repo", repo)
                                        }
                                    )
                                }
                            )
                        }
                    )
                )
            }
            runObservation = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(runText)
            dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateRun(runObservation, arguments)
        }
        val path = when (action) {
            "list_workflows" -> "/workflows$pagination"
            "get_workflow_run" -> "/runs/${positiveId("run_id")}"
            "list_workflow_jobs" -> {
                val attempt = arguments["run_attempt"]?.jsonPrimitive?.intOrNull ?: runObservation?.get("run_attempt")?.jsonPrimitive?.intOrNull
                require(attempt == null || attempt > 0) { "Workflow attempt must be positive" }
                "/runs/${positiveId("run_id")}" + (attempt?.let { "/attempts/$it" } ?: "") + "/jobs$pagination"
            }
            "get_workflow_job" -> "/jobs/${positiveId("job_id")}"
            "list_workflow_artifacts" -> "/runs/${positiveId("run_id")}/artifacts$pagination"
            "dispatch_workflow" -> {
                val workflow = normalizeGitHubWorkflowSelector(arguments["workflow_id"]?.jsonPrimitive?.content.orEmpty())
                "/workflows/$workflow/dispatches"
            }
            "rerun_workflow" -> "/runs/${positiveId("run_id")}/rerun"
            "rerun_failed_jobs" -> dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.failedJobPath(
                positiveId("run_id"),
                if ("job_id" in arguments) positiveId("job_id") else null
            )
            "cancel_workflow" -> "/runs/${positiveId("run_id")}/cancel"
            else -> error("Unsupported workflow action.")
        }
        if (write) {
            val body = if (action == "dispatch_workflow") {
                buildJsonObject {
                    val ref = arguments["ref"]?.jsonPrimitive?.content.orEmpty()
                    require(ref.isNotBlank()) { "A branch or tag ref is required for dispatch_workflow." }
                    put("ref", ref)
                    put("return_run_details", true)
                    arguments["inputs"]?.let {
                        require(it is JsonObject) { "Inputs must be an object." }
                        put("inputs", it)
                    }
                }
            } else {
                buildJsonObject {}
            }
            val identity = JsonObject(arguments + mapOf("observed_run_attempt" to (observedAttempt ?: JsonNull)))
            var rejected: AgentToolResult? = null
            val result = try {
                workspaceClient.trackExecution("ci.$action", identity) {
                    if (action == "dispatch_workflow") workspaceClient.prepareFixtureWorkflow(arguments)
                    try {
                        val response = writeGitHubApi(base + path, HttpMethod.Post, body)
                        val text = response.bodyAsText()
                        if (!response.status.isSuccess()) {
                            rejected = classifyGitHubHttpFailure(callId, action, arguments, response, text)
                            if (response.status.value in 400..499) throw dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected(response.status.value, "GitHub rejected the CI request")
                            throw java.io.IOException("CI response was not accepted; reconcile the saved execution before retrying")
                        }
                        workflowReceipt(action, arguments, text, observedAttempt).also { if (action == "dispatch_workflow") workspaceClient.retainFixtureWorkflow(arguments, it) }
                    } catch (failure: Throwable) {
                        if (action == "dispatch_workflow") workspaceClient.releaseUnsentFixtureWorkflow(arguments, failure)
                        throw failure
                    }
                }
            } catch (failure: dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected) {
                return rejected ?: throw failure
            }
            return executionResult(callId, result)
        }
        if (action == "list_workflows" && taskRequest != null) {
            // The native and compact/default action aliases share this executor and capture.
            // Repeating page 1 cannot silently substitute another page membership or ordering.
            check(!authenticationRejected.get()) { "GitHub authentication was rejected (HTTP 401). Reconnect the GitHub account before retrying any operation." }
            val cached = workflowPages.read(owner, repo, page, perPage, arguments["verify_live"] == JsonPrimitive(true))
            if (cached != null) {
                dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.cached(cached.observedAtMillis)
                return successResult(callId, cached.payload).copy(dispatched = false, sharedResult = true)
            }
        }
        val response = getGitHubApi(base + path)
        val text = response.bodyAsText()
        return if (response.status.isSuccess()) {
            if (action == "get_workflow_run") {
                val run = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(text)
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateRun(run, arguments)
            }
            if (action == "get_workflow_job") {
                val job = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(text)
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateJob(job, arguments)
            }
            val payload = compactWorkflowPayload(action, text, page, perPage, arguments)
            val scoped = if (action == "list_workflow_jobs" && runObservation != null) {
                val jobs = jsonParser.parseToJsonElement(payload).jsonObject
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.scopedJobs(jobs, runObservation, arguments).toString()
            } else {
                payload
            }
            if (action == "list_workflows" && taskRequest != null) workflowPages.remember(owner, repo, page, perPage, scoped)
            successResult(callId, scoped)
        } else {
            val failure = classifyGitHubHttpFailure(callId, action, arguments, response, text)
            if (action == "list_workflow_jobs" && runObservation != null) {
                failure.copy(
                    content = ToolResultContent.Json(
                        buildJsonObject {
                            put("error_code", failure.errorCode ?: "GITHUB_JOBS_UNAVAILABLE")
                            put("http_status", response.status.value)
                            put("message", "Job inspection failed. The verified run metadata is retained; it does not prove that jobs passed.")
                            put("run", JsonObject(runObservation.filterKeys { it in setOf("id", "head_sha", "status", "conclusion", "html_url", "run_attempt") }))
                            put("recovery_required", true)
                            put(
                                "recovery_call",
                                buildJsonObject {
                                    put("tool", "github_ci" + modelToolName.removePrefix("github"))
                                    put(
                                        "arguments",
                                        buildJsonObject {
                                            put("action", "run")
                                            put("owner", owner)
                                            put("repo", repo)
                                            put("run_id", arguments.getValue("run_id"))
                                            arguments["expected_head_sha"]?.let { put("expected_head_sha", it) }
                                        }
                                    )
                                }
                            )
                        }
                    )
                )
            } else {
                failure
            }
        }
    }

    private fun workflowReceipt(action: String, arguments: JsonObject, text: String, previousAttempt: JsonElement? = null): JsonObject = buildJsonObject {
        val receipt = text.takeIf { it.isNotBlank() }?.let { jsonParser.parseToJsonElement(it) as? JsonObject }
        if (action == "rerun_failed_jobs" && "job_id" in arguments) {
            put("job_id", arguments.getValue("job_id"))
            put("head_sha", arguments.getValue("expected_head_sha"))
            put("rerun_scope", "SELECTED_JOB_AND_DEPENDENTS")
        }
        put("status", "accepted")
        if (action in setOf("rerun_workflow", "rerun_failed_jobs")) {
            val previous = (previousAttempt as? JsonPrimitive)?.intOrNull
            previous?.let {
                put("previous_run_attempt", it)
                put("expected_run_attempt", it + 1)
            }
        }
        put("action", action)
        put("upstream_completed", true)
        put("message", "GitHub accepted $action. Acceptance does not mean that the workflow completed. Reconcile this receipt before retrying a mutation.")
        listOf("run_id", "workflow_id", "ref").forEach { key -> arguments[key]?.let { put(key, it) } }
        receipt?.let { put("receipt", it) }
        val runId = receipt?.get("workflow_run_id") ?: receipt?.get("id") ?: arguments["run_id"]
        if (runId != null) {
            put(
                "continuation",
                buildJsonObject {
                    put("action", "get_workflow_run")
                    put("run_id", runId)
                }
            )
        } else {
            put("association", "unknown; no run ID returned by GitHub. Inspect action=runs for the selected workflow/ref; do not infer a run ID from recency alone.")
        }
    }

    private fun executionResult(callId: String, checkpoint: JsonObject): AgentToolResult {
        val metadata = checkpoint["execution"]?.jsonObject
        val completed = metadata?.get("status")?.jsonPrimitive?.content == "COMPLETED"
        val replayed = metadata?.get("replayed_receipt")?.jsonPrimitive?.booleanOrNull == true
        return AgentToolResult(
            callId,
            if (completed) successResult(callId, checkpoint.toString()).content else ToolResultContent.Json(checkpoint),
            !completed,
            errorCode = if (completed) {
                null
            } else {
                when (val status = checkpoint["status"]?.jsonPrimitive?.content) {
                    "EXECUTION_IN_PROGRESS", "RECONCILE_REQUIRED" -> "RECONCILIATION_REQUIRED"
                    else -> status
                }
            },
            dispatched = checkpoint["dispatched"]?.jsonPrimitive?.booleanOrNull ?: (completed && !replayed),
            sharedResult = replayed
        )
    }

    private fun compactWorkflowPayload(action: String, text: String, page: Int, perPage: Int, arguments: JsonObject): String {
        val parsed = runCatching { jsonParser.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: error("GITHUB_UNEXPECTED_RESPONSE · Expected a GitHub CI JSON object; no empty collection was inferred.")
        if (action == "get_workflow_run") {
            val selector = arguments["workflow_id"]?.jsonPrimitive?.content
            if (!selector.isNullOrBlank()) {
                val matches = if (selector.toLongOrNull() != null) parsed["workflow_id"]?.jsonPrimitive?.content == selector else parsed["path"]?.jsonPrimitive?.content?.substringAfterLast('/') == normalizeGitHubWorkflowSelector(selector)
                require(matches) { "WORKFLOW_RUN_MISMATCH: The run belongs to a different workflow. Use its observed workflow_id." }
            }
            val expected = arguments["expected_head_sha"] ?: arguments["commit_sha"] ?: arguments["head_sha"]
            require(expected == null || parsed["head_sha"] == expected) { "WORKFLOW_REVISION_MISMATCH: The run belongs to a different commit." }
        }

        fun projectedArray(key: String, fields: List<String>): JsonObject {
            val original = checkNotNull(parsed[key] as? JsonArray) { "GITHUB_UNEXPECTED_RESPONSE · GitHub response is missing the $key collection; this is not an empty result." }
            val values = if (key == "workflows") JsonArray(original.sortedWith(compareBy({ (it as? JsonObject)?.get("id")?.jsonPrimitive?.content?.toLongOrNull() ?: Long.MAX_VALUE }, { (it as? JsonObject)?.get("path")?.jsonPrimitive?.content.orEmpty() }))) else original
            return buildJsonObject {
                put("total_count", parsed["total_count"] ?: JsonNull)
                put("page", page)
                put("per_page", perPage)
                put("returned", values.size)
                if (key == "workflows") {
                    put("page_ordering", "WORKFLOW_ID_ASCENDING_WITHIN_CAPTURED_PAGE")
                    dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.definitionPageEvidence(
                        values,
                        parsed["total_count"]?.jsonPrimitive?.intOrNull,
                        page,
                        perPage
                    ).forEach { (field, value) -> put(field, value) }
                }
                put("empty", values.isEmpty())
                val total = parsed["total_count"]?.jsonPrimitive?.intOrNull
                val hasMore = if (total != null) page * perPage < total else values.size == perPage
                put("pagination_inconsistent", values.isEmpty() && total != null && total > (page - 1) * perPage)
                put("has_more", hasMore)
                if (hasMore) put("continuation", JsonObject(arguments + mapOf("action" to JsonPrimitive(action), "page" to JsonPrimitive(page + 1), "per_page" to JsonPrimitive(perPage))))
                put(
                    key,
                    buildJsonArray {
                        values.forEach { value ->
                            val projected = buildJsonObject {
                                fields.forEach { field -> value.jsonObject[field]?.let { put(field, it) } }
                            }
                            add(if (key == "jobs") dev.chungjungsoo.gptmobile.data.github.githubWorkflowTiming(projected) else projected)
                        }
                    }
                )
            }
        }

        return when (action) {
            "list_workflows" -> projectedArray(
                "workflows",
                listOf("id", "name", "path", "state", "html_url", "created_at", "updated_at")
            ).toString()
            "get_workflow_run" -> buildJsonObject {
                listOf(
                    "id", "name", "event", "status", "conclusion", "head_branch", "head_sha",
                    "workflow_id", "path", "run_number", "run_attempt", "run_started_at", "created_at", "updated_at", "html_url", "jobs_url", "logs_url", "artifacts_url"
                ).forEach { field -> parsed[field]?.let { put(field, it) } }
            }.toString()
            "get_workflow_job" -> dev.chungjungsoo.gptmobile.data.github.githubWorkflowTiming(parsed).toString()
            "list_workflow_jobs" -> projectedArray(
                "jobs",
                listOf("id", "run_id", "run_attempt", "head_sha", "name", "status", "conclusion", "started_at", "completed_at", "steps", "runner_name", "runner_group_name", "labels", "html_url")
            ).toString()
            "list_workflow_artifacts" -> projectedArray(
                "artifacts",
                listOf("id", "name", "size_in_bytes", "expired", "created_at", "expires_at", "digest", "workflow_run", "archive_download_url")
            ).toString()
            else -> truncate(text, MAX_OUTPUT_CHARS)
        }
    }

    /** Observe state before a CI mutation; never cancel or replay another run to force progress. */
    private suspend fun workflowWritePrecondition(callId: String, action: String, args: JsonObject, base: String, observed: (JsonObject) -> Unit = {}): AgentToolResult? {
        fun stopped(code: String, message: String, observation: JsonObject? = null) = AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                    observation?.let { put("observation", it) }
                }
            ),
            true,
            errorCode = code,
            dispatched = false
        )
        if (action == "dispatch_workflow") {
            val fixture = workspaceClient.fixtureWorkflowPlan(args, cancelling = false)
            val workflow = normalizeGitHubWorkflowSelector(args["workflow_id"]?.jsonPrimitive?.content.orEmpty())
            require(!args["ref"]?.jsonPrimitive?.content.isNullOrBlank()) { "An explicit ref is required for workflow dispatch." }
            val expected = args["expected_head_sha"]?.jsonPrimitive?.content.orEmpty()
            require(expected.matches(Regex("[a-fA-F0-9]{40}"))) { "Workflow dispatch requires the current expected_head_sha." }
            val headResponse = getGitHubApi(base.removeSuffix("/actions") + "/commits/" + GitHubWorkspaceClient.segment(args.getValue("ref").jsonPrimitive.content))
            val headText = headResponse.bodyAsText()
            if (!headResponse.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, headResponse, headText)
            require(jsonParser.parseToJsonElement(headText).jsonObject["sha"]?.jsonPrimitive?.content == expected) { "Workflow ref moved. Refresh the head before dispatching." }
            val response = getGitHubApi("$base/workflows/$workflow")
            val text = response.bodyAsText()
            if (response.status.value == 404 && workflow.toLongOrNull()?.let { it > 0 } == true) {
                val runResponse = getGitHubApi("$base/runs/$workflow")
                val runText = runResponse.bodyAsText()
                if (runResponse.status.isSuccess()) {
                    val run = jsonParser.parseToJsonElement(runText).jsonObject
                    return stopped(
                        "WORKFLOW_ID_IS_RUN_ID",
                        "workflow_id is a run ID. Discover workflows and use the observed workflow_id or YAML filename with the explicit ref. No workflow was dispatched.",
                        buildJsonObject {
                            put("run_id", args.getValue("workflow_id"))
                            put("workflow_id", run["workflow_id"] ?: JsonNull)
                            put("path", run["path"] ?: JsonNull)
                        }
                    )
                }
            }
            if (!response.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, response, text)
            val workflowState = jsonParser.parseToJsonElement(text).jsonObject
            if (workflowState["state"]?.jsonPrimitive?.content != "active") {
                return stopped("WORKFLOW_NOT_ACTIVE", "This workflow is disabled or its state is unavailable. Inspect action=workflows before dispatching; no workflow was started.", workflowState)
            }
            val path = workflowState["path"]?.jsonPrimitive?.content.orEmpty()
            require(path.startsWith(".github/workflows/") && path.removePrefix(".github/workflows/").matches(Regex("[A-Za-z0-9_.-]+[.]ya?ml"))) { "Workflow definition path is unavailable; inspect action=workflows." }
            if (fixture != null) require(path == dev.chungjungsoo.gptmobile.data.github.GitHubCiFixture.PATH && workflowState["id"] == fixture["workflow_id"]) { "The registered workflow no longer matches the approved dedicated fixture." }
            val inputs = args["inputs"]?.let { it as? JsonObject ?: throw IllegalArgumentException("Workflow inputs must be an object") } ?: JsonObject(emptyMap())
            val repositoryResponse = getGitHubApi(base.removeSuffix("/actions"))
            val repositoryText = repositoryResponse.bodyAsText()
            if (!repositoryResponse.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, repositoryResponse, repositoryText)
            val defaultBranch = jsonParser.parseToJsonElement(repositoryText).jsonObject["default_branch"]?.jsonPrimitive?.content
            require(!defaultBranch.isNullOrBlank()) { "Default branch registration could not be verified." }
            for (ref in listOf(defaultBranch, expected).distinct()) {
                val definitionResponse = getGitHubApi(base.removeSuffix("/actions") + "/contents/" + GitHubWorkspaceClient.filePath(path) + "?ref=" + GitHubWorkspaceClient.segment(ref))
                val definitionText = definitionResponse.bodyAsText()
                if (!definitionResponse.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, definitionResponse, definitionText)
                val definition = jsonParser.parseToJsonElement(definitionText).jsonObject
                require(definition["encoding"]?.jsonPrimitive?.content == "base64" && (definition["size"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE) <= 256 * 1024) { "Workflow source is unavailable or exceeds the validation budget." }
                val encoded = definition["content"]?.jsonPrimitive?.content.orEmpty()
                require(encoded.length <= 360 * 1024) { "Workflow source exceeds the validation budget." }
                val source = java.util.Base64.getMimeDecoder().decode(encoded).toString(Charsets.UTF_8)
                if (fixture != null) dev.chungjungsoo.gptmobile.data.github.GitHubCiFixture.validateDefinition(source)
                // Registration is checked on the default branch, inputs against the exact dispatched head.
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowDispatch.validate(source, inputs, validateInputs = ref == expected)
            }
            return null
        }
        val runId = requireNotNull(args["run_id"]?.jsonPrimitive?.content?.toLongOrNull()?.takeIf { it > 0 }) { "A positive run_id is required." }
        val expectedHead = requireNotNull(args["expected_head_sha"]?.jsonPrimitive?.content?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }) { "The exact expected_head_sha is required for a workflow mutation." }
        val expectedAttempt = requireNotNull(args["run_attempt"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }) { "The exact positive run_attempt is required for a workflow mutation." }
        if ("job_id" in args) {
            require(action == "rerun_failed_jobs") { "A selected job cannot authorize a workflow-wide mutation." }
            val jobId = requireNotNull(args["job_id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }) { "A positive job_id is required." }
            val jobResponse = getGitHubApi("$base/jobs/$jobId")
            val jobText = jobResponse.bodyAsText()
            if (!jobResponse.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, jobResponse, jobText)
            val job = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.objectPayload(jobText)
            dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateJob(job, args)
            val observedJob = dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Job(
                job["id"]?.jsonPrimitive?.longOrNull,
                job["run_id"]?.jsonPrimitive?.longOrNull,
                job["head_sha"]?.jsonPrimitive?.content,
                job["run_attempt"]?.jsonPrimitive?.intOrNull,
                job["status"]?.jsonPrimitive?.content,
                job["conclusion"]?.jsonPrimitive?.content
            )
            if (!dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.eligibleJob(observedJob, jobId, runId, expectedHead, expectedAttempt)) {
                return stopped("CI_JOB_INELIGIBLE", "Select a completed failed or timed-out job from this exact run attempt. No rerun was sent.", null)
            }
        }
        // The run may have advanced since the job lookup. Read it last before admitting a write.
        val response = getGitHubApi("$base/runs/$runId")
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) return classifyGitHubHttpFailure(callId, action, args, response, text)
        val run = jsonParser.parseToJsonElement(text).jsonObject
        dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowEvidence.validateRun(run, args)
        require(
            expectedHead.equals(run["head_sha"]?.jsonPrimitive?.content, ignoreCase = true) &&
                run["run_attempt"]?.jsonPrimitive?.intOrNull == expectedAttempt
        ) { "The workflow mutation no longer matches the exact admitted revision and attempt." }
        if (action == "cancel_workflow") {
            workspaceClient.fixtureWorkflowPlan(args, cancelling = true)?.let { fixture ->
                require(dev.chungjungsoo.gptmobile.data.github.GitHubCiFixture.runMatches(run, fixture, args.getValue("ref").jsonPrimitive.content, args.getValue("expected_head_sha").jsonPrimitive.content, runId)) { "The current run no longer matches the owned workflow, ref, commit and attempt; cancellation was not dispatched." }
            }
        }
        observed(run)
        val status = run["status"]?.jsonPrimitive?.content.orEmpty()
        if (action == "rerun_failed_jobs") {
            when (
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.admit(
                    expectedHead,
                    expectedAttempt,
                    run["head_sha"]?.jsonPrimitive?.content,
                    run["run_attempt"]?.jsonPrimitive?.intOrNull,
                    status,
                    run["conclusion"]?.jsonPrimitive?.content
                )
            ) {
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Decision.EXACT_SCOPE_CHANGED -> error("The workflow mutation no longer matches the exact admitted revision and attempt.")
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Decision.RUN_ACTIVE -> return stopped("CI_RUN_ACTIVE", "The run is $status. Wait for completion before rerunning; no retry or cancellation was sent.", run)
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Decision.STATE_UNAVAILABLE -> return stopped("CI_STATE_UNAVAILABLE", "The run state is unavailable or unrecognized. Inspect action=run before retrying; no mutation was sent.", run)
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Decision.NO_ELIGIBLE_FAILURES -> {
                    return successResult(
                        callId,
                        buildJsonObject {
                            put("status", "no_failed_jobs")
                            put("run_id", runId)
                            put("run_attempt", expectedAttempt)
                            put("head_sha", expectedHead)
                            put("message", "This exact completed attempt has no eligible failed-job conclusion. No rerun was sent; use rerun_all only when a complete rerun is intended.")
                        }.toString()
                    ).copy(dispatched = false)
                }
                dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicy.Decision.DISPATCH_FAILED_JOBS -> Unit
            }
        }
        if (status == "completed" && action == "cancel_workflow") {
            return successResult(
                callId,
                buildJsonObject {
                    put("status", "already_completed")
                    put("run_id", runId)
                    put("message", "The run has completed; no cancellation was sent.")
                    put(
                        "continuation",
                        buildJsonObject {
                            put("action", "get_workflow_run")
                            put("run_id", runId)
                        }
                    )
                }.toString()
            ).copy(dispatched = false)
        }
        if (status.isBlank()) return stopped("CI_STATE_UNAVAILABLE", "The run state is unavailable. Inspect action=run before retrying; no mutation was sent.")
        if (status !in setOf("completed", "queued", "in_progress", "pending", "requested", "waiting")) {
            return stopped("CI_STATE_UNAVAILABLE", "The run returned an unrecognized state. Inspect action=run before retrying; no mutation was sent.")
        }
        if (action != "cancel_workflow" && status != "completed") {
            return stopped("CI_RUN_ACTIVE", "The run is $status. Wait for completion before rerunning; no retry or cancellation was sent.", run)
        }
        return null
    }

    private fun existingBranchResult(callId: String, branch: String, sha: String, existing: JsonObject, arguments: JsonObject): AgentToolResult {
        val existingSha = existing["object"]?.jsonObject?.get("sha")?.jsonPrimitive?.content.orEmpty()
        require(existing["ref"]?.jsonPrimitive?.content == "refs/heads/$branch" && existingSha.matches(Regex("[a-fA-F0-9]{40}"))) { "Existing branch could not be verified." }
        return AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("branch", branch)
                    put("already_exists", true)
                    put("created", false)
                    put("head_sha", existingSha)
                    put("expected_head_sha", existingSha)
                    put("matches_requested_base", existingSha == sha)
                    put("reconciled", existingSha == sha)
                    put("base_sha", sha)
                    put("remote_state_verified", existingSha == sha)
                    put("receipt", existing)
                    if (existingSha == sha) put("verification", "REMOTE_REF_AND_EXPECTED_HEAD")
                    put(
                        "recovery_call",
                        buildJsonObject {
                            put("tool", "github_context" + modelToolName.removePrefix("github"))
                            put(
                                "arguments",
                                buildJsonObject {
                                    put("action", "resolve")
                                    listOf("owner", "repo").forEach { key -> arguments[key]?.let { put(key, it) } }
                                    put("ref", branch)
                                    put("refresh", true)
                                }
                            )
                        }
                    )
                    put("message", "The remote ref was verified without changing it. Select this branch explicitly to continue; a different head is not proof that this request created it.")
                }
            ),
            isError = false
        )
    }

    private suspend fun handleCreateBranch(callId: String, arguments: JsonObject): AgentToolResult {
        requireToken()
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        val branch = dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(arguments["branch"]?.jsonPrimitive?.content.orEmpty())
        val base = dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(arguments["base"]?.jsonPrimitive?.content.orEmpty().ifBlank { "main" })
        require(arguments["fixture_resources"] == null && arguments["fixture_workflow"] == null || arguments["fixture_plan"] == JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN)) { "Fixture resources require the explicit owned content fixture plan." }
        if (arguments["fixture_plan"] != null) {
            require(arguments["fixture_plan"] == JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN) && branch.matches(Regex("codex-self-test/[a-f0-9]{20}")) && arguments["select_created_branch"] == JsonPrimitive(false) && arguments["expected_head_sha"]?.jsonPrimitive?.content?.matches(Regex("[a-f0-9]{40}")) == true) {
                "Content fixtures require their dedicated branch, explicit source head and preserved workspace selection."
            }
        }
        if (owner.isEmpty() || repo.isEmpty() || branch.isEmpty()) {
            return errorResult(callId, "Parameters 'owner', 'repo', and 'branch' are required.")
        }
        val baseResponse = getGitHubApi(
            "$BASE_URL/repos/$owner/$repo/git/ref/heads/${URLEncoder.encode(base, StandardCharsets.UTF_8.name())}"
        )
        val baseText = baseResponse.bodyAsText()
        if (!baseResponse.status.isSuccess()) {
            return classifyGitHubHttpFailure(callId, "create_branch", arguments, baseResponse, baseText)
        }
        val sha = jsonParser.parseToJsonElement(baseText).jsonObject["object"]?.jsonObject?.get("sha")?.jsonPrimitive?.content
            ?: return errorResult(callId, "Base branch did not return a commit SHA.")
        require(arguments["expected_head_sha"]?.jsonPrimitive?.content.let { it.isNullOrBlank() || it == sha }) { "The base branch changed; resolve its current head before creating a branch." }
        // A previous acknowledgement may have been lost. Resolve the target before
        // another POST; a branch collision is a state observation, not a retry signal.
        // Creating this exact branch is a new intent that must recheck its absence.
        // Keep every other ref rejection and the publication fence intact.
        refAvailability.revalidateBranch("/repos/$owner/$repo", branch)
        val existingResponse = getGitHubApi("$BASE_URL/repos/$owner/$repo/git/ref/heads/${GitHubWorkspaceClient.segment(branch)}")
        val existingText = existingResponse.bodyAsText()
        if (existingResponse.status.isSuccess()) return existingBranchResult(callId, branch, sha, jsonParser.parseToJsonElement(existingText).jsonObject, arguments)
        if (existingResponse.status.value != 404) return classifyGitHubHttpFailure(callId, "create_branch", arguments, existingResponse, existingText)
        workspaceClient.prepareFixtureCreation(JsonObject(arguments + mapOf("branch" to JsonPrimitive(branch), "base" to JsonPrimitive(base))))
        val response = writeGitHubApi(
            "$BASE_URL/repos/$owner/$repo/git/refs",
            HttpMethod.Post,
            buildJsonObject {
                put("ref", "refs/heads/$branch")
                put("sha", sha)
            }
        )
        val text = response.bodyAsText()
        if (response.status.value == 422 && runCatching { jsonParser.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull().equals("Reference already exists", true)) {
            val existingResponse = getGitHubApi("$BASE_URL/repos/$owner/$repo/git/ref/heads/${GitHubWorkspaceClient.segment(branch)}")
            val existingText = existingResponse.bodyAsText()
            if (!existingResponse.status.isSuccess()) return classifyGitHubHttpFailure(callId, "create_branch", arguments, existingResponse, existingText)
            return existingBranchResult(callId, branch, sha, jsonParser.parseToJsonElement(existingText).jsonObject, arguments)
        }
        return if (response.status.isSuccess()) {
            val receipt = jsonParser.parseToJsonElement(text).jsonObject
            val selectCreated = arguments["select_created_branch"] != JsonPrimitive(false)
            val selection = try {
                workspaceClient.execute(
                    if (selectCreated) "resolve_context" else "get_branch_head",
                    buildJsonObject {
                        put("owner", owner)
                        put("repo", repo)
                        put("ref", branch)
                        put("branch", branch)
                        put("refresh", true)
                    }
                ).jsonObject
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val created = buildJsonObject {
                put("branch", branch)
                put("receipt", receipt)
                put("head_sha", receipt["object"]?.jsonObject?.get("sha") ?: JsonNull)
                put("expected_head_sha", receipt["object"]?.jsonObject?.get("sha") ?: JsonNull)
                put("base_sha", sha)
                put("receipt_verified", receipt["object"]?.jsonObject?.get("sha")?.jsonPrimitive?.content == sha && receipt["ref"]?.jsonPrimitive?.content == "refs/heads/$branch")
                put("created", true)
                val selected = selectCreated && selection?.get("commit_sha") == JsonPrimitive(sha) && selection?.get("ref") == JsonPrimitive(branch)
                val fixtureVerified = !selectCreated &&
                    selection?.get("ref") == JsonPrimitive("refs/heads/$branch") &&
                    (selection?.get("object") as? JsonObject)?.get("sha") == JsonPrimitive(sha)
                put("remote_state_verified", selected || fixtureVerified)
                put("context_selected", selected)
                put("upstream_completed", true)
                if (selectCreated) {
                    selection?.let { put("context", it) } ?: put("context_refresh_required", true)
                } else {
                    put("selection_preserved", true)
                    selection?.let { put("ref_observation", it) }
                }
            }
            val retained = workspaceClient.retainFixtureCreation(JsonObject(arguments + mapOf("branch" to JsonPrimitive(branch), "base" to JsonPrimitive(base))), created)
            successResult(callId, retained.toString())
        } else {
            classifyGitHubHttpFailure(callId, "create_branch", arguments, response, text)
        }
    }

    private suspend fun handleIssueComment(callId: String, arguments: JsonObject): AgentToolResult {
        requireToken()
        val owner = arguments["owner"]?.jsonPrimitive?.content.orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content.orEmpty()
        val number = arguments["pull_number"]?.jsonPrimitive?.intOrNull ?: return errorResult(callId, "pull_number is required.")
        val body = arguments["body"]?.jsonPrimitive?.content.orEmpty()
        require(owner.isNotBlank() && repo.isNotBlank() && number > 0 && body.isNotBlank()) { "Repository, pull request and comment are required." }
        arguments["expected_head_sha"]?.let { expected ->
            val current = getGitHubApi("$BASE_URL/repos/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}/pulls/$number")
            if (!current.status.isSuccess()) return classifyGitHubHttpFailure(callId, "create_issue_comment", arguments, current, current.bodyAsText())
            val pr = jsonParser.parseToJsonElement(current.bodyAsText()).jsonObject
            check((pr["head"] as? JsonObject)?.get("sha") == expected) { "Pull request head changed. Refresh before continuing." }
        }
        val response = writeGitHubApi("$BASE_URL/repos/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}/issues/$number/comments", HttpMethod.Post, buildJsonObject { put("body", body) })
        val text = response.bodyAsText()
        return if (response.status.isSuccess()) successResult(callId, text) else classifyGitHubHttpFailure(callId, "create_issue_comment", arguments, response, text)
    }

    private suspend fun handleUpdateFile(callId: String, arguments: JsonObject): AgentToolResult {
        requireToken()
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        val path = arguments["path"]?.jsonPrimitive?.content?.trim().orEmpty().removePrefix("/")
        val content = arguments["content"]?.jsonPrimitive?.content
            ?: return errorResult(callId, "Parameter 'content' is required.")
        val message = arguments["message"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { "Update $path" }
        val branch = arguments["branch"]?.jsonPrimitive?.content?.trim()
            ?.takeIf(String::isNotBlank)
            ?: return errorResult(callId, "An explicit working branch and expected_head_sha are required for update_file.")
        if (owner.isEmpty() || repo.isEmpty() || path.isEmpty()) {
            return errorResult(callId, "Parameters 'owner', 'repo', and 'path' are required.")
        }
        val guarded = buildJsonObject {
            arguments.forEach { (key, value) -> put(key, value) }
            put("branch", branch)
            put("message", message)
            put(
                "files",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("path", path)
                            put("content", content)
                        }
                    )
                }
            )
        }
        return successResult(callId, workspaceClient.execute("commit_files", guarded).toString())
    }

    private suspend fun handleCreatePullRequest(callId: String, arguments: JsonObject): AgentToolResult {
        requireToken()
        val owner = arguments["owner"]?.jsonPrimitive?.content?.trim().orEmpty()
        val repo = arguments["repo"]?.jsonPrimitive?.content?.trim().orEmpty()
        val title = arguments["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        val head = arguments["head"]?.jsonPrimitive?.content?.trim().orEmpty()
        val base = arguments["base"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { "main" }
        val bodyText = arguments["body"]?.jsonPrimitive?.content.orEmpty()
        if (owner.isEmpty() || repo.isEmpty() || title.isEmpty() || head.isEmpty()) {
            return errorResult(callId, "Parameters 'owner', 'repo', 'title', and 'head' are required.")
        }
        if (head.matches(Regex("codex-self-test/[a-f0-9]{20}"))) {
            for ((branch, field) in listOf(head to "expected_head_sha", base to "expected_base_sha")) {
                val expected = (arguments[field] as? JsonPrimitive)?.content.orEmpty()
                require(expected.matches(Regex("[a-fA-F0-9]{40}"))) { "An owned fixture PR requires the exact current $field." }
                val observed = getGitHubApi("$BASE_URL/repos/$owner/$repo/git/ref/heads/${GitHubWorkspaceClient.segment(branch)}")
                val text = observed.bodyAsText()
                if (!observed.status.isSuccess()) return classifyGitHubHttpFailure(callId, "create_pull_request", arguments, observed, text)
                val ref = jsonParser.parseToJsonElement(text).jsonObject
                require(ref["ref"] == JsonPrimitive("refs/heads/$branch") && (ref["object"] as? JsonObject)?.get("sha") == JsonPrimitive(expected)) { "The owned fixture PR branch moved; refresh before creation." }
            }
        }
        val response = writeGitHubApi(
            "$BASE_URL/repos/$owner/$repo/pulls",
            HttpMethod.Post,
            buildJsonObject {
                put("title", title)
                put("head", head)
                put("base", base)
                put("body", bodyText)
                put("draft", arguments["draft"] ?: JsonPrimitive(true))
            }
        )
        val text = response.bodyAsText()
        return if (response.status.isSuccess()) {
            val pr = jsonParser.parseToJsonElement(text).jsonObject
            // A successful write remains successful even if monitoring cannot be attached.
            val monitoring = if (watchChecks != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withTimeoutOrNull(5000) {
                        runCatching {
                            watchChecks.invoke(
                                buildJsonObject {
                                    put("owner", owner)
                                    put("repo", repo)
                                    put("pr_number", requireNotNull(pr["number"]))
                                    pr["head"]?.jsonObject?.get("sha")?.let { put("commit_sha", it) }
                                }
                            )
                        }.getOrNull()
                    }
                }
            } else {
                null
            }
            successResult(
                callId,
                buildJsonObject {
                    put("pull_request", pr)
                    put("background_monitoring", monitoring ?: JsonNull)
                    put("upstream_completed", true)
                    put("readiness", "not_observed")
                    put(
                        "continuation",
                        buildJsonObject {
                            put("action", "pr_context")
                            put("pull_number", pr["number"] ?: JsonNull)
                            put("expected_head_sha", pr["head"]?.jsonObject?.get("sha") ?: JsonNull)
                            put("include_checks", true)
                            put("include_health", true)
                        }
                    )
                }.toString()
            )
        } else {
            classifyGitHubHttpFailure(callId, "create_pull_request", arguments, response, text)
        }
    }

    private suspend fun classifyGitHubFailure(
        callId: String,
        action: String,
        arguments: JsonObject,
        throwable: Throwable
    ): AgentToolResult {
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubExecutionBlocked) return executionResult(callId, throwable.checkpoint)
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.AdmissionRejected) return AgentToolResult(callId, ToolResultContent.Text(throwable.message.orEmpty()), true, errorCode = throwable.code, dispatched = false)
        val cooldown = when (throwable) {
            is dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive -> throwable
            is dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected -> if (throwable.status == 0) throwable.cause as? dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive else null
            else -> null
        }
        if (cooldown != null) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text(cooldown.message.orEmpty()),
                true,
                errorCode = cooldown.errorCode,
                dispatched = false,
                executionReceipt = JsonObject(
                    cooldown.failureFields() + dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence.fields(throwable) + buildJsonObject {
                        cooldown.delayMillis.takeIf { it in 0..86_400_000 }?.let { put("retry_after_ms", it) }
                    }
                )
            )
        }
        val detail = throwable.localizedMessage ?: throwable.message ?: "Unknown error"
        if (detail.startsWith("GITHUB_RECEIPT_CAPACITY") || detail.startsWith("GITHUB_PUBLICATION_CLAIM_CAPACITY")) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = detail.substringBefore(':').substringBefore(' '), dispatched = false)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubRequestScheduler.AdmissionRejected) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = "GITHUB_WAITING_CAPACITY", dispatched = false)
        }
        if (throwable is GitHubRequestCircuit.Open) {
            return transportFailure(callId, "GITHUB_CIRCUIT_OPEN", detail, throwable.retryAfterMs, "CIRCUIT_OPEN")
        }
        if (detail.startsWith("EVIDENCE_UNAVAILABLE:")) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = "EVIDENCE_UNAVAILABLE", dispatched = false)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubPrReadFailure) {
            return AgentToolResult(callId, ToolResultContent.Text(throwable.reason.explanation), true, errorCode = throwable.reason.code)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubReadValidation) {
            val receipt = buildJsonObject {
                put("failed_stage", "tool_precheck")
                put("reason_code", throwable.code)
                put("recovery_status", if (throwable.code == "EVIDENCE_REVISION_MISMATCH") "CHOICE_REQUIRED" else "PRECHECK_REJECTED")
                put("repair_dispatched", false)
                throwable.details.filterKeys { it in dev.chungjungsoo.gptmobile.data.github.GitHubSearchCursorDiagnostics.fields }
                    .forEach { (key, value) -> put(key, value) }
            }
            return AgentToolResult(callId, ToolResultContent.Json(throwable.details), true, errorCode = throwable.code, dispatched = false, executionReceipt = receipt)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubHeaderLookupFailure) {
            return AgentToolResult(callId, ToolResultContent.Json(throwable.details), true, errorCode = throwable.code, dispatched = true)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubResponseTooLarge) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = "GITHUB_RESPONSE_TOO_LARGE")
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubApiContractFailure) {
            return AgentToolResult(callId, ToolResultContent.Json(throwable.evidence), true, errorCode = "GITHUB_API_CONTRACT_VIOLATION", dispatched = true)
        }
        if (throwable is kotlinx.serialization.SerializationException) {
            return AgentToolResult(callId, ToolResultContent.Text("GitHub returned a response that could not be decoded. Retain the resource and HTTP receipt; an accepted write must be reconciled before another mutation."), true, errorCode = "GITHUB_UNEXPECTED_RESPONSE")
        }
        if (networkFailureKind(throwable) == NetworkFailureKind.TLS) {
            return AgentToolResult(callId, ToolResultContent.Text(NetworkFailureKind.TLS.userMessage(partialOutput = false, failure = throwable)), true, errorCode = "GITHUB_TLS_FAILURE")
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected) {
            val recordedCode = detail.substringBefore(" · ")
            val code = recordedCode.takeIf { it in dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.codes }
                ?: dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.classify(throwable.status)
            if (throwable.status == 404) {
                val evidence = JsonObject(
                    dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.notFoundEvidence(action, arguments) +
                        throwable.evidence.orEmpty().filterKeys { it !in setOf("action", "requested_target") }
                )
                return AgentToolResult(callId, ToolResultContent.Json(evidence), true, errorCode = code, retainedContent = ToolResultContent.Text(detail))
            }
            val evidence = if (code == "GITHUB_VALIDATION_FAILED" && throwable.status == 422) {
                throwable.evidence?.let { JsonObject(it.filterKeys(GitHubToolErrorDiagnostics.validationKeys::contains)) }
            } else {
                rateLimitResponseEvidence(throwable, code)
            }
            return AgentToolResult(callId, ToolResultContent.Text(detail + signInHint(code)), true, errorCode = code, executionReceipt = evidence)
        }
        if (throwable is java.io.IOException) {
            val uncertain = currentCoroutineContext()[GitHubDispatchAccounting]?.mutationMayHaveTakenEffect() ?: (action in MUTATING_ACTIONS)
            val httpFailure = throwable as? GitHubReadRetry.HttpFailure
            val cooldown = maxOf(workspaceClient.transportRetryAfterMillis(action), GitHubReadRetry.retryAfterMillis(httpFailure?.retryAfter) ?: 0L)
            val message = when {
                uncertain -> "GitHub connection interrupted after a write may have reached GitHub. Reconcile the saved remote state before making another change."
                action in MUTATING_ACTIONS -> "GitHub connection interrupted during the checks before this change. No write was sent."
                else -> "GitHub connection interrupted after bounded read retries. Resume this read when the connection recovers."
            }
            val observedFailure = httpFailure?.let { failure ->
                "GitHub HTTP ${failure.status}" + failure.endpoint?.let { " · endpoint=$it" }.orEmpty() + ". "
            }.orEmpty()
            return transportFailure(callId, if (httpFailure != null) "GITHUB_TRANSIENT_SERVER" else "GITHUB_TRANSIENT_NETWORK", observedFailure + message, cooldown, if (httpFailure != null) "HTTP" else networkFailureKind(throwable).name)
        }
        val normalized = detail.substringBefore(" · ").substringBefore(": ")
        if (normalized in dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.codes || normalized in setOf("GITHUB_AUTHENTICATION_REQUIRED", "GITHUB_NOT_FOUND")) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = normalized)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubRequestScheduler.Capacity) {
            // A compound tool may already have completed earlier HTTP operations. Keep
            // their receipts authoritative instead of marking the entire tool undispatched.
            return AgentToolResult(callId, ToolResultContent.Text("$detail This HTTP request was not dispatched. Reconcile any earlier mutation receipts before continuing the operation."), true, errorCode = "GITHUB_WAITING_CAPACITY")
        }
        if (detail.startsWith("GITHUB_UNEXPECTED_RESPONSE")) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = "GITHUB_UNEXPECTED_RESPONSE")
        }
        if (Regex("(?i)create a working branch before committing|use a working branch; direct default-branch writes").containsMatchIn(detail)) {
            return AgentToolResult(callId, ToolResultContent.Text("WORKING_BRANCH_REQUIRED · Create/select a permitted branch with github_commit action=branch, resolve that branch, then stage against its current head. The preview is retained; no commit was sent. Repository write access does not authorize direct default-branch writes."), true, errorCode = "WORKING_BRANCH_REQUIRED", dispatched = false)
        }
        if (detail.contains("Pull request head changed", ignoreCase = true)) {
            return AgentToolResult(callId, ToolResultContent.Text("GITHUB_PR_HEAD_CHANGED · Refresh github_pr action=context and review the current diff before supplying a new expected_head_sha. No PR mutation was sent."), true, errorCode = "GITHUB_PR_HEAD_CHANGED", dispatched = false)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowDispatch.Invalid) {
            return AgentToolResult(callId, ToolResultContent.Text(detail), true, errorCode = throwable.code, dispatched = false)
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubInspection.InvalidIssueContinuation) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text(detail),
                true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false,
                executionReceipt = buildJsonObject {
                    put("issue_continuation_rejected", true)
                    put("issue_continuation_state", throwable.state.name)
                    put("reason_code", "TOOL_ARGUMENT_CONSTRAINT_REJECTED")
                    put("missing_field_count", if (throwable.missing) 1 else 0)
                    put("invalid_field_count", if (throwable.missing) 0 else 1)
                    put(if (throwable.missing) "missing_fields" else "invalid_fields", JsonArray(listOf(JsonPrimitive("after"))))
                    put("invalid_field_classes", JsonArray(listOf(JsonPrimitive(if (throwable.missing) "MISSING_REQUIRED" else "COMPOSITE_CONSTRAINT"))))
                    put("validation_field_names", JsonArray(throwable.fields.map(::JsonPrimitive)))
                }
            )
        }
        if (throwable is dev.chungjungsoo.gptmobile.data.github.GitHubSearchArgumentFailure) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text(requireNotNull(throwable.message)),
                true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false,
                executionReceipt = buildJsonObject {
                    put("reason_code", "TOOL_ARGUMENT_CONSTRAINT_REJECTED")
                    put("native_action", "search_repository")
                    put("validation_rule", throwable.rule.name)
                    put("validation_expected", throwable.expected.name)
                    put("invalid_field_count", 1)
                    put("invalid_fields", JsonArray(listOf(JsonPrimitive(throwable.field))))
                    put("validation_field_names", JsonArray(listOf(JsonPrimitive(throwable.field))))
                }
            )
        }
        if (throwable is IllegalArgumentException) {
            val explanation = detail.takeUnless { it.isBlank() || it == "Failed requirement." }
                ?: "Invalid or missing arguments for this GitHub operation."
            return errorResult(
                callId,
                "GITHUB_INVALID_ARGUMENT · action=$action · $explanation " +
                    "Check the action's required fields and types, then retry with corrected arguments."
            )
        }
        if (detail.contains("HTTP 401", ignoreCase = true)) {
            return errorResult(callId, "GITHUB_AUTHENTICATION_REQUIRED · $detail")
        }
        if (detail.contains("HTTP 429", ignoreCase = true) ||
            detail.contains("HTTP 403", ignoreCase = true) &&
            (detail.contains("rateLimitRemaining=0") || detail.contains("secondary rate", ignoreCase = true))
        ) {
            return errorResult(callId, "GITHUB_RATE_LIMITED · $detail")
        }
        if (detail.contains("HTTP 403", ignoreCase = true) &&
            (detail.contains("sso=", ignoreCase = true) || detail.contains("SAML", ignoreCase = true))
        ) {
            return errorResult(callId, "GITHUB_SSO_REQUIRED · $detail")
        }
        if (action in MUTATING_ACTIONS && Regex("(?i)protected branch|branch protection|repository rule|GH006|GH013").containsMatchIn(detail)) {
            return errorResult(callId, "GITHUB_BRANCH_RULES_BLOCKED · $detail. Use a permitted working branch and PR; changing token scope does not override repository rules.")
        }
        if (action in MUTATING_ACTIONS && detail.contains("HTTP 403", ignoreCase = true)) {
            return errorResult(callId, writeDeniedMessage(action, arguments, detail))
        }
        if (detail.contains("HTTP 404", ignoreCase = true) || detail.contains("Not Found", ignoreCase = true)) {
            return AgentToolResult(callId, ToolResultContent.Json(dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.notFoundEvidence(action, arguments)), true, errorCode = "GITHUB_NOT_FOUND_OR_INACCESSIBLE", retainedContent = ToolResultContent.Text(detail))
        }
        return AgentToolResult(
            callId,
            ToolResultContent.Text("GitHub operation $action failed: $detail. Inspect the retained resource and request receipt before retrying."),
            true,
            errorCode = "GITHUB_OPERATION_FAILED",
            executionReceipt = dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence.fields(throwable)
        )
    }

    /** Only this rejected response supplies rate observations; manager snapshots and prose do not. */
    /** The chat shows the sign-in itself. The model only has to know that waiting is not the only way on. */
    private fun signInHint(code: String): String = if (hasCredential || code != "GITHUB_PRIMARY_RATE_LIMITED") {
        ""
    } else {
        " No GitHub account is connected, so GitHub applies its small hourly limit. Tell the user that this chat offers a GitHub sign-in."
    }

    private fun rateLimitResponseEvidence(failure: dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected, code: String): JsonObject? {
        val evidence = failure.evidence ?: return null
        if (failure.status !in setOf(403, 429) || code !in setOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED") || evidence["code"] != JsonPrimitive(code) || evidence["http_status"] != JsonPrimitive(failure.status)) return null
        return buildJsonObject {
            for ((key, allowed) in listOf(
                "github_cooldown_resource" to dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive.Resource.entries.map { it.name },
                "github_cooldown_basis" to dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive.Basis.entries.map { it.name }
            )) {
                (evidence[key] as? JsonPrimitive)?.takeIf { it.isString && it.content in allowed }?.let { put(key, it) }
            }
            for (key in listOf("github_cooldown_delay_ms", "github_cooldown_deadline_ms", "github_cooldown_observed_at_ms", "github_cooldown_remaining_requests", "retry_after_ms")) {
                val limit = when (key) {
                    "github_cooldown_remaining_requests" -> 16_000_000L
                    "retry_after_ms" -> 86_400_000L
                    else -> Long.MAX_VALUE
                }
                (evidence[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..limit }?.let { put(key, it) }
            }
        }
    }

    private fun transportFailure(callId: String, code: String, message: String, retryAfterMillis: Long, kind: String): AgentToolResult {
        val now = System.currentTimeMillis()
        return AgentToolResult(
            callId,
            ToolResultContent.Text(message),
            true,
            errorCode = code,
            dispatched = false,
            executionReceipt = buildJsonObject {
                put("github_transport_kind", kind)
                put("github_transport_wait_ms", retryAfterMillis.coerceIn(0, 86_400_000L))
                // An open circuit rejects before any GitHub request is dispatched,
                // so the exact call is safe to replay after its durable cooldown.
                if (code == "GITHUB_CIRCUIT_OPEN") put("replay_safe", true)
                if (retryAfterMillis > 0) put("retry_not_before_ms", now + retryAfterMillis.coerceAtMost(Long.MAX_VALUE - now))
            }
        )
    }

    private suspend fun classifyGitHubHttpFailure(
        callId: String,
        action: String,
        arguments: JsonObject,
        response: GitHubBoundedResponse,
        body: String
    ): AgentToolResult {
        val githubMessage = runCatching {
            jsonParser.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val category = dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.classify(response.status.value, githubMessage.orEmpty(), response.headers["X-RateLimit-Remaining"], response.headers["Retry-After"], response.headers["X-GitHub-SSO"])
        if (dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.isRateLimited(category)) {
            if (category == "GITHUB_SECONDARY_RATE_LIMITED") rateLimits.cooldown(dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry.retryAfterMillis(response.headers["Retry-After"])?.let { it / 1000 + if (it % 1000 == 0L) 0 else 1 } ?: 60)
            val endpoint = response.requestEndpoint?.let { " · endpoint=$it" }.orEmpty()
            return AgentToolResult(callId, ToolResultContent.Text("$category · GitHub HTTP ${response.status.value}$endpoint. Respect Retry-After or quota reset; use the retained receipts. This is not evidence of a permission deficit.${signInHint(category)}"), true, errorCode = category)
        }
        val detail = buildString {
            append("GitHub API returned HTTP ")
            append(response.status.value)
            response.requestEndpoint?.let { append(" · endpoint=").append(it) }
            githubMessage?.let {
                append(" · message=")
                append(it)
            }
            dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.validationDetails(body).takeIf { it.isNotEmpty() }?.let {
                append(" · validation=")
                append(it)
            }
            response.headers["X-RateLimit-Remaining"]?.let {
                append(" · rateLimitRemaining=")
                append(it)
            }
            response.headers["X-Accepted-GitHub-Permissions"]?.takeIf { it.isNotBlank() }?.let {
                append(" · acceptedGitHubPermissions=")
                append(it)
            }
            response.headers["X-OAuth-Scopes"]?.takeIf { it.isNotBlank() }?.let {
                append(" · oauthScopes=")
                append(it)
            }
        }
        val result = when {
            action in setOf("rerun_workflow", "rerun_failed_jobs", "cancel_workflow") &&
                response.status.value in setOf(403, 409, 422) &&
                Regex("(?i)already running|currently running|in progress|not completed|not running|already completed|unable to cancel").containsMatchIn(githubMessage.orEmpty()) ->
                AgentToolResult(callId, ToolResultContent.Text("CI_STATE_CHANGED · $detail. Refresh github_ci action=run with the same run_id. Do not cancel another run or blindly retry this mutation."), true, errorCode = "CI_STATE_CHANGED")
            action == "create_pull_request" && category == "GITHUB_VALIDATION_FAILED" ->
                AgentToolResult(callId, ToolResultContent.Text("GITHUB_PR_VALIDATION_FAILED · $detail. Inspect github_context action=branches and github_pr action=list; head/base must exist, differ and contain changes. A PR may already exist. No PR creation was confirmed. Correct the request before retrying."), true, errorCode = "GITHUB_PR_VALIDATION_FAILED")
            category in setOf("AUTH_REQUIRED", "GITHUB_VALIDATION_FAILED") ->
                AgentToolResult(callId, ToolResultContent.Text("$detail. " + dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.recoveryHint(category)), true, errorCode = category)
            response.status.value == 429 ||
                response.status.value == 403 &&
                (response.headers["X-RateLimit-Remaining"] == "0" || githubMessage?.contains("secondary rate", ignoreCase = true) == true) ->
                errorResult(callId, "GITHUB_RATE_LIMITED · $detail. Wait for the rate-limit reset before retrying; repository write permission has not been revoked.")
            response.status.value == 403 &&
                (response.headers["X-GitHub-SSO"] != null || githubMessage?.contains("SAML", ignoreCase = true) == true) ->
                errorResult(callId, "GITHUB_SSO_REQUIRED · $detail. Authorize this GitHub App or token with the organization before retrying.")
            action in MUTATING_ACTIONS &&
                response.status.value in setOf(403, 409, 422) &&
                Regex("(?i)protected branch|branch protection|repository rule|GH006|GH013").containsMatchIn(githubMessage.orEmpty()) ->
                errorResult(callId, "GITHUB_BRANCH_RULES_BLOCKED · $detail. Use a permitted working branch and PR; changing token scope does not override repository rules.")
            category == "GITHUB_FORBIDDEN_UNKNOWN" ->
                AgentToolResult(callId, ToolResultContent.Text("$detail. GitHub did not identify whether this is a token, installation, organization or repository policy denial. No automatic retry or permission change was requested."), true, errorCode = category)
            action in MUTATING_ACTIONS && response.status.value == 403 ->
                errorResult(callId, writeDeniedMessage(action, arguments, detail))
            response.status.value == 404 ->
                AgentToolResult(
                    callId,
                    ToolResultContent.Json(dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.notFoundEvidence(action, arguments, endpoint = response.requestEndpoint, reportedOAuthScopes = response.headers["X-OAuth-Scopes"], acceptedOAuthScopes = response.headers["X-Accepted-OAuth-Scopes"])),
                    true,
                    errorCode = category,
                    retainedContent = ToolResultContent.Text(detail)
                )
            else ->
                AgentToolResult(callId, ToolResultContent.Text("$detail: ${truncate(body, 500)}"), true, errorCode = category)
        }
        return result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + GitHubToolErrorDiagnostics.response(body, response.headers["X-GitHub-Request-Id"])))
    }

    private suspend fun writeDeniedMessage(
        action: String,
        arguments: JsonObject,
        githubDetail: String
    ): String {
        val capabilities = runCatching {
            workspaceClient.execute("write_capabilities", arguments).jsonObject
        }.getOrNull()
        val capability = capabilities?.get("write_capability")?.jsonPrimitive?.content ?: "unknown"
        val canPush = capabilities?.get("can_push")?.jsonPrimitive?.content ?: "unknown"
        val requiredPermission = if (action == "publish_release" && githubDetail.contains("Actions endpoint denied access")) "Actions: write" else requiredGitHubPermission(action)
        val diagnosis = when (capability) {
            "denied" ->
                "Repository-level permission check reports can_push=false. The authenticated GitHub actor does not have repository write authority."
            "allowed" ->
                "Repository-level permission check reports can_push=$canPush. The actor can write to the repository, but the current PAT/GitHub App can still lack the endpoint permission required for this operation, or repository/branch/SSO rules may block it."
            else ->
                "Repository-level write authority could not be determined. HTTP 403 alone does not prove the token is globally read-only."
        }
        return "GITHUB_WRITE_BLOCKED · action=$action · write_capability=$capability · can_push=$canPush · required_permission=$requiredPermission. " +
            "$diagnosis GitHub detail: $githubDetail. " +
            "Do not retry this write repeatedly and do not fall back to shell/terminal/git commands. " +
            "Use write_capabilities or the GitHub plugin settings to resolve the required permission before another write attempt."
    }

    private fun requiredGitHubPermission(action: String): String = when (action) {
        "create_milestone", "update_milestone" -> "Issues: write or Pull requests: write"
        "add_issue_dependency", "remove_issue_dependency" -> "Issues: write"
        in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.writes -> if (action.startsWith("issue_")) "Issues: write" else "Pull requests: write (auto-merge also requires Contents: write)"
        "create_issue", "update_issue" -> "Issues: write"
        "create_pull_request", "update_pull_request", "mark_ready_for_review", "convert_pull_request_to_draft", "submit_pull_request_review", "create_pull_request_review", "reply_pull_request_comment" -> "Pull requests: write"
        "create_issue_comment" -> "Issues: write or Pull requests: write"
        "dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow" -> "Actions: write"
        else -> "Contents: write"
    }

    private fun compactGitRef(value: JsonObject): JsonObject = buildJsonObject {
        listOf("ref", "sha", "label").forEach { key -> value[key]?.let { put(key, it) } }
    }

    private fun requireToken() {
        require(apiToken.isNotBlank()) { "A GitHub token is required for repository write actions." }
    }

    private suspend fun refreshCredential() {
        val refreshed = credentialProvider?.invoke() ?: return
        synchronized(credentialLock) {
            if (refreshed != apiToken) {
                apiToken = refreshed
                responseCache.clear()
                refAvailability = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.refsForCredential(refreshed, apiOrigins.hostIdentity) else dev.chungjungsoo.gptmobile.data.github.GitHubRefAvailability()
                workflowPages.clear()
                authenticationRejected = if (httpClient === defaultHttpClient) dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.authenticationForCredential(refreshed, apiOrigins.hostIdentity) else java.util.concurrent.atomic.AtomicBoolean()
            }
        }
    }

    private suspend fun writeGitHubApi(url: String, method: HttpMethod, body: JsonObject): GitHubBoundedResponse {
        require(apiOrigins.acceptsApiUrl(url)) { "GitHub API origin changed." }
        refreshCredential()
        val credential = requestCredential()
        val resourcePath = url.removePrefix(BASE_URL)
        return scheduler.executeForPath(resourcePath, readOnly = false) {
            try {
                check(!credential.authenticationRejected.get()) { "GitHub authentication was rejected (HTTP 401). Reconnect the GitHub account before retrying any operation." }
                dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.requireWritable(apiOrigins.hostIdentity, credential.token)
                rateLimits.requireAvailable("core")
            } catch (rejected: IllegalStateException) {
                throw dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected(0, rejected.message ?: "Request admission failed before dispatch").also {
                    if (rejected is dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive) it.initCause(rejected)
                }
            }
            scheduler.recordRequest()
            // Retire captured job metadata before a workflow mutation can race a slice.
            if ("/actions/" in resourcePath) responseCache.invalidateMutable(resourcePath.substringBefore("/actions/"))
            val observationId = dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.started(true, url.removePrefix(BASE_URL))
            dev.chungjungsoo.gptmobile.data.github.GitHubMutationAttempts.dispatched()
            httpClient.githubRequest(url) {
                this.method = method
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/vnd.github+json")
                header(HttpHeaders.UserAgent, "GPT-Mobile-App")
                header("X-GitHub-Api-Version", GitHubWorkspaceClient.API_VERSION)
                header(HttpHeaders.Authorization, "Bearer ${credential.token}")
                setBody(body.toString())
            }.also {
                if (it.status.value in 400..499 && it.status.value != 408) dev.chungjungsoo.gptmobile.data.github.GitHubMutationAttempts.rejected()
                dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.observe(apiOrigins.hostIdentity, credential.token, it.headers["X-OAuth-Scopes"])
                dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.responded(true, it.status.value, observationId, it.headers["X-GitHub-Request-Id"], apiObservation = dev.chungjungsoo.gptmobile.data.github.GitHubApiContract.headers(GitHubWorkspaceClient.API_VERSION, "REST", it.headers::get))
                rateLimits.record(it.headers, it.status.value)
                if (it.status.value == 401) credential.authenticationRejected.set(true)
                if (it.status.value in setOf(401, 403)) responseCache.clear()
            }
        }
    }

    private suspend fun getGitHubApi(url: String): GitHubBoundedResponse = dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry.run {
        require(apiOrigins.acceptsApiUrl(url)) { "GitHub API origin changed." }
        refreshCredential()
        val credential = requestCredential()
        val resourcePath = url.removePrefix(BASE_URL)
        credential.refAvailability.requireAvailable(resourcePath)
        val forceLive = kotlinx.coroutines.currentCoroutineContext()[GitHubDispatchAccounting]?.forceLiveReads == true
        val sharedKey = if (forceLive) null else "$url:$durableIdentity:${dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(credential.token)}"
        scheduler.executeForPath(resourcePath, key = sharedKey) {
            check(!credential.authenticationRejected.get()) { "GitHub authentication was rejected (HTTP 401). Reconnect the GitHub account before retrying any operation." }
            credential.refAvailability.requireAvailable(resourcePath)
            rateLimits.requireAvailable(if (resourcePath.startsWith("/search/")) "search" else "core")
            scheduler.recordRequest()
            val observationId = dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.started(false, resourcePath)
            httpClient.githubRequest(url) {
                header(HttpHeaders.Accept, "application/vnd.github+json")
                header(HttpHeaders.UserAgent, "GPT-Mobile-App")
                header("X-GitHub-Api-Version", GitHubWorkspaceClient.API_VERSION)
                if (credential.token.isNotBlank()) header(HttpHeaders.Authorization, "Bearer ${credential.token}")
            }.also {
                dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.observe(apiOrigins.hostIdentity, credential.token, it.headers["X-OAuth-Scopes"])
                dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.responded(false, it.status.value, observationId, it.headers["X-GitHub-Request-Id"], apiObservation = dev.chungjungsoo.gptmobile.data.github.GitHubApiContract.headers(GitHubWorkspaceClient.API_VERSION, "REST", it.headers::get))
                rateLimits.record(it.headers, it.status.value)
                if (it.status.value == 401) credential.authenticationRejected.set(true)
                if (it.status.value in setOf(401, 403)) responseCache.clear()
                // Read the body within the retry boundary, including an interrupted HTTP/2 body.
                val body = it.bodyAsText()
                if (it.status.isSuccess()) {
                    credential.refAvailability.succeeded(resourcePath)
                } else {
                    val message = runCatching { jsonParser.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
                    credential.refAvailability.failed(resourcePath, it.status.value, message)
                }
                if (dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry.transientStatus(it.status.value)) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry.HttpFailure(it.status.value, it.headers["Retry-After"], resourcePath)
                }
            }
        }
    }

    private fun truncate(text: String, maxLength: Int): String = if (text.length <= maxLength) text else text.take(maxLength) + "\n...[truncated]"

    private fun successResult(callId: String, text: String): AgentToolResult =
        AgentToolResult(
            callId = callId,
            content = ToolResultContent.Text(text),
            isError = false
        )

    private fun incidentId(callId: String) = "github:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("$connectionUid|$conversationId|$taskId|$callId").take(24)

    private fun errorResult(callId: String, errorMessage: String): AgentToolResult {
        val diagnosticCode = errorMessage.substringBefore(" · ").takeIf { it.matches(Regex("GITHUB_[A-Z0-9_]{2,80}")) } ?: "GITHUB_TOOL_FAILED"
        val failedStage = if (diagnosticCode == "GITHUB_INVALID_ARGUMENT") "argument_validation" else "github_tool"
        val preview = errorMessage.replace('\n', ' ').replace('\r', ' ').let { if (it.length <= 600) it else it.take(600) + " [truncated]" }
        AppLogRecorder.record(
            "GitHubTool",
            "Request failed · callId=$callId · causalIncidentId=${incidentId(callId)} · truncatedAtSource=${errorMessage.length > 600} · errorCode=$diagnosticCode · failedStage=$failedStage · failurePreview=$preview",
            "E"
        )
        return AgentToolResult(
            callId = callId,
            content = ToolResultContent.Text(errorMessage),
            isError = true,
            errorCode = when {
                errorMessage.startsWith("GITHUB_AUTHENTICATION_REQUIRED") -> "AUTH_REQUIRED"
                errorMessage.startsWith("GITHUB_INVALID_ARGUMENT") -> "INVALID_ARGUMENTS"
                errorMessage.startsWith("GITHUB_RATE_LIMITED") -> "RATE_LIMITED"
                errorMessage.startsWith("GITHUB_SSO_REQUIRED") -> "GITHUB_SSO_REQUIRED"
                errorMessage.startsWith("GITHUB_BRANCH_RULES_BLOCKED") -> "GITHUB_BRANCH_RULES_BLOCKED"
                errorMessage.startsWith("GITHUB_WRITE_BLOCKED") -> "GITHUB_ENDPOINT_PERMISSION_REQUIRED"
                errorMessage.startsWith("GITHUB_NOT_FOUND_OR_HIDDEN") -> "GITHUB_NOT_FOUND_OR_HIDDEN"
                else -> null
            }
        )
    }
}
