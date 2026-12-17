package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringApiException
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApi
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApiFactory
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatchRepository
import dev.chungjungsoo.gptmobile.data.github.GitHubDraftRepair
import dev.chungjungsoo.gptmobile.data.github.GitHubLiveProcess
import dev.chungjungsoo.gptmobile.data.github.GitHubLiveStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import dev.chungjungsoo.gptmobile.data.github.liveProcess
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Immutable read identity; even switching away and back invalidates the original request. */
internal data class GitHubStatusReadIdentity(
    val scope: String,
    val observer: Long,
    val request: Long,
    val filter: String
)

private class SupersededStatusRead : Exception()

@HiltViewModel
internal class GitHubLiveStatusViewModel @Inject constructor(
    private val auth: GitHubPublicAuthCoordinator,
    private val factory: GitHubEngineeringApiFactory,
    private val connections: ToolConnectionRepository,
    private val repositoryState: GitHubRepositoryStateStore,
    private val watches: GitHubCheckWatchRepository
) : ViewModel() {
    private val mutable = MutableStateFlow(GitHubLiveStatus())
    val state = mutable.asStateFlow()
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    private var pages = 1
    private val jobPages = mutableMapOf<String, Int>()
    private val attempts = mutableMapOf<String, Int>()
    private var scope = ""
    private var scopeRevision = 0L
    private var observerGeneration = 0L
    private var requestGeneration = 0L
    private val comparisons = mutableSetOf<String>()
    fun compare(id: String) {
        comparisons.add(id)
        refresh()
    }
    fun refresh() {
        requestGeneration++
        refresh.trySend(Unit)
    }

    fun observeWatches(chatId: Int?) = if (chatId == null) flowOf(emptyList()) else watches.observe(chatId)

    fun setTracking(connection: ToolConnection, selection: GitHubRepositoryContext, profileUid: String, chatId: Int, target: GitHubStatusActionTarget, enabled: Boolean) =
        statusAction(connection, selection, "Could not update tracking. Refresh the check or review your GitHub connection.") {
            val args = target.watchArguments(selection.owner, selection.repo)
            if (enabled) {
                watches.subscribe(connection.connectionUid, profileUid, chatId, args)
                "Tracking this check in GitHub Chat."
            } else {
                watches.disable(connection.connectionUid, profileUid, chatId, args)
                "Tracking disabled for this tile. Use Track to turn it back on."
            }
        }

    fun repairDraft(connection: ToolConnection, selection: GitHubRepositoryContext, target: GitHubStatusActionTarget, queue: (GitHubDraftRepair) -> Unit) =
        statusAction(connection, selection, "The failed draft could not be verified. Refresh the tile before starting a repair.") {
            val revision = scopeRevision
            require(target.canFix)
            val number = requireNotNull(target.pullNumber)
            val repair = withContext(Dispatchers.IO) {
                val current = requireNotNull(connections.getConnection(connection.connectionUid))
                require(current.type == "GITHUB" && current.endpointUrl == connection.endpointUrl)
                val api = factory.createForEndpoint(current.endpointUrl) { auth.accessToken(current) }
                val root = GitHubEngineeringApi.root(selection.owner, selection.repo)
                val pr = Json.parseToJsonElement(api.request("$root/pulls/$number")) as JsonObject
                val head = pr["head"] as? JsonObject ?: error("Missing head")
                val base = pr["base"] as? JsonObject ?: error("Missing base")
                require(
                    pr.text("number").toLongOrNull() == number &&
                        pr.flag("draft") &&
                        pr.text("state") == "open" &&
                        head.text("sha").equals(target.headSha, true) &&
                        (head["repo"] as? JsonObject)?.text("full_name")?.equals(selection.fullName, true) == true &&
                        (base["repo"] as? JsonObject)?.text("full_name")?.equals(selection.fullName, true) == true &&
                        head.text("ref").isNotBlank() &&
                        base.text("ref").isNotBlank()
                )
                if (target.runId != null) {
                    val run = Json.parseToJsonElement(api.request("$root/actions/runs/${target.runId}")) as JsonObject
                    require(
                        run.text("id").toLongOrNull() == target.runId &&
                            run.text("run_attempt").toIntOrNull() == target.attempt &&
                            run.text("head_sha").equals(target.headSha, true) &&
                            githubCheckState(run.text("conclusion")) == "Failed"
                    )
                } else {
                    val summary = GitHubWorkspaceClient(auth.accessToken(current), freshnessSeconds = 0, apiOrigins = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(current.endpointUrl)).execute(
                        "get_commit_status_summary",
                        buildJsonObject {
                            put("owner", selection.owner)
                            put("repo", selection.repo)
                            put("ref", target.headSha)
                        }
                    ) as JsonObject
                    require(summary.text("state") == "FAILED")
                }
                GitHubDraftRepair(selection.fullName, number, target.headSha, head.text("ref"), base.text("ref"), target.runId, target.attempt)
            }
            if (scope == scopeKey(connection, selection) && scopeRevision == revision) queue(repair)
            null
        }

    private fun scopeKey(connection: ToolConnection, selection: GitHubRepositoryContext) = "${connection.connectionUid}:${connection.endpointUrl}:${selection.fullName}:${selection.ref}"

    /** A collected snapshot may still belong to the preceding workspace. Fail closed until the current state arrives. */
    fun statusFor(connection: ToolConnection, selection: GitHubRepositoryContext, observed: GitHubLiveStatus): GitHubLiveStatus =
        if (scope == scopeKey(connection, selection) && observed == mutable.value) observed else GitHubLiveStatus()

    private fun statusAction(connection: ToolConnection, selection: GitHubRepositoryContext, failureText: String, action: suspend () -> String?) = viewModelScope.launch {
        val requestedScope = scopeKey(connection, selection)
        val revision = scopeRevision
        if (scope != requestedScope) return@launch
        fun currentScope() = scope == requestedScope && scopeRevision == revision
        try {
            val result = action()
            if (currentScope()) mutable.value = mutable.value.copy(notice = result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (currentScope()) mutable.value = mutable.value.copy(notice = failureText)
        }
    }
    fun filter(value: String) {
        require(value in setOf("ACTIVE", "CURRENT", "HISTORY"))
        pages = 1
        mutable.value = mutable.value.copy(
            filter = value,
            rows = emptyList(),
            phase = "LOADING",
            total = null,
            checkedAt = null,
            error = null,
            hasMore = false,
            moreJobs = emptySet()
        )
        refresh()
    }
    fun more() {
        if (pages < 50) pages++
        refresh()
    }
    fun expand(id: String) {
        val expanded = mutable.value.expanded
        mutable.value = mutable.value.copy(expanded = if (id in expanded) expanded - id else expanded + id)
        refresh()
    }
    fun moreJobs(id: String) {
        jobPages[id] = ((jobPages[id] ?: 1) + 1).coerceAtMost(20)
        refresh()
    }
    fun attempt(id: String, value: Int) {
        require(value > 0)
        attempts[id] = value
        jobPages[id] = 1
        refresh()
    }

    suspend fun observe(connection: ToolConnection, selection: GitHubRepositoryContext, refreshPulls: () -> Unit, pullHeads: () -> Set<String> = { emptySet() }) {
        val selectedScope = scopeKey(connection, selection)
        val observer = ++observerGeneration
        if (scope != selectedScope) {
            scopeRevision++
            scope = selectedScope
            pages = 1
            attempts.clear()
            comparisons.clear()
            jobPages.clear()
            mutable.value = GitHubLiveStatus()
        }
        var failures = 0
        var cycle = 0
        val pullChecks = mutableMapOf<String, Pair<Long, List<JsonObject>>>()
        while (observer == observerGeneration && scope == selectedScope) {
            var nextDelay = 15_000L
            val filter = mutable.value.filter
            val identity = GitHubStatusReadIdentity(selectedScope, observer, requestGeneration, filter)
            fun currentRequest() = identity == GitHubStatusReadIdentity(scope, observerGeneration, requestGeneration, mutable.value.filter)
            try {
                val current = requireNotNull(connections.getConnection(connection.connectionUid))
                require(current.type == "GITHUB" && current.endpointUrl == connection.endpointUrl)
                val token = auth.accessToken(current)
                val api = factory.createForEndpoint(current.endpointUrl) { auth.accessToken(current) }
                val root = GitHubEngineeringApi.root(selection.owner, selection.repo)
                suspend fun read(path: String): JsonObject {
                    if (!currentRequest()) throw SupersededStatusRead()
                    val response = withContext(Dispatchers.Default) { Json.parseToJsonElement(api.request(path)) as JsonObject }
                    if (!currentRequest()) throw SupersededStatusRead()
                    return response
                }
                val sha = if (filter == "CURRENT") read("$root/commits/${GitHubWorkspaceClient.segment(selection.ref)}").text("sha") else ""
                val queries = if (filter == "ACTIVE") listOf("in_progress", "queued", "waiting", "pending", "requested").map { "&status=$it" } else listOf(if (sha.isBlank()) "" else "&head_sha=$sha")
                val runs = linkedMapOf<String, JsonObject>()
                var total = 0
                var knownTotal = true
                var more = false
                for (query in queries) {
                    for (page in 1..pages) {
                        val payload = read("$root/actions/runs?branch=${GitHubWorkspaceClient.segment(selection.ref)}&per_page=20&page=$page$query")
                        val count = (payload["total_count"] as? JsonPrimitive)?.intOrNull
                        if (page == 1) {
                            if (count == null) knownTotal = false else total += count
                        }
                        val batch = (payload["workflow_runs"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        batch.filter { it.text("head_branch") == selection.ref && (it["head_repository"] as? JsonObject)?.text("full_name")?.equals(selection.fullName, true) == true }.forEach { runs[it.text("id")] = it }
                        if (batch.size < 20) break
                        if (page == pages && (count == null || page * 20 < count)) more = true
                    }
                }
                val heads = pullHeads().take(20).toSet()
                pullChecks.keys.retainAll(heads)
                for (head in heads) {
                    val cached = pullChecks[head]
                    val checks = if (cached != null && System.nanoTime() / 1_000_000 - cached.first < 60_000) {
                        cached.second
                    } else {
                        val payload = read("$root/actions/runs?head_sha=$head&per_page=100&page=1")
                        val observed = (payload["workflow_runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it.text("head_sha") == head }
                        pullChecks[head] = System.nanoTime() / 1_000_000 to observed
                        observed
                    }
                    // A cached PR observation must not replace a fresher branch response for the same run.
                    checks.forEach { runs.putIfAbsent(it.text("id"), it) }
                }
                if (heads.isNotEmpty()) knownTotal = false
                val rows = mutableListOf<GitHubLiveProcess>()
                val moreJobs = mutableSetOf<String>()
                for ((id, run) in runs) {
                    val item = liveProcess(run)
                    val attempt = attempts[id]?.coerceAtMost(item.attempt) ?: item.attempt
                    val displayed = if (attempt != item.attempt) liveProcess(read("$root/actions/runs/$id/attempts/$attempt")) else item
                    rows += displayed.copy(id = id, attempt = attempt)
                    if (id !in mutable.value.expanded) continue
                    for (page in 1..(jobPages[id] ?: 1)) {
                        val payload = read("$root/actions/runs/$id/attempts/$attempt/jobs?per_page=100&page=$page")
                        val jobs = (payload["jobs"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        rows += jobs.map { liveProcess(it, "job:$id:$attempt:").copy(parentId = id, runId = item.runId, attempt = attempt, headSha = item.headSha) }
                        val count = (payload["total_count"] as? JsonPrimitive)?.intOrNull
                        if (jobs.size < 100) break
                        if (page == (jobPages[id] ?: 1) && (count == null || page * 100 < count)) moreJobs += id
                    }
                    if (id in comparisons && attempt > 1) {
                        val prior = read("$root/actions/runs/$id/attempts/${attempt - 1}/jobs?per_page=100&page=1")
                        val previousJobs = (prior["jobs"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { liveProcess(it) }
                        val previousTotal = (prior["total_count"] as? JsonPrimitive)?.intOrNull
                        val comparison = dev.chungjungsoo.gptmobile.data.github.compareGitHubAttempts(rows.filter { it.parentId == id }, previousJobs, id !in moreJobs && previousTotal != null && previousJobs.size >= previousTotal)
                        val index = rows.indexOfFirst { it.id == id }
                        rows[index] = rows[index].copy(comparison = comparison)
                    }
                }
                if (!currentRequest()) continue
                val account = auth.connectedAccount(connection.connectionUid)
                val expires = auth.session(connection.connectionUid)?.expiresAt
                val repo = read(root)
                if (!currentRequest()) continue
                val permissions = repo["permissions"] as? JsonObject
                val health = listOf(
                    "Account: ${account?.login ?: "unavailable"}",
                    "Repository: ${selection.fullName}",
                    "Running app revision: ${dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT}",
                    "Inspected revision: ${sha.ifBlank { "multiple revisions; shown per run" }}",
                    "Route: native GitHub",
                    "Credential expiry: ${expires?.let { java.time.Instant.ofEpochMilli(it).toString() } ?: "not returned"}",
                    "Repository push access: ${permissions?.get("push") ?: "not returned"}; connection policy: ${current.toolPolicy}",
                    "Actions write and installation permissions: verified separately by each operation",
                    "Model readiness: use Test connection in Settings"
                )
                failures = 0
                mutable.value = mutable.value.copy(rows = rows, error = null, phase = if (rows.isEmpty()) "EMPTY" else "READY", total = if (knownTotal) total else null, hasMore = more, moreJobs = moreJobs, checkedAt = System.currentTimeMillis(), health = health, metrics = GitHubSessionCaches.schedulerForCredential(token).metrics())
                if (cycle++ % 3 == 0) refreshPulls()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SupersededStatusRead) {
                continue
            } catch (failure: Exception) {
                if (!currentRequest()) continue
                failures++
                val apiError = failure as? EngineeringApiException
                val authError = apiError?.status in setOf(401, 403, 404) && apiError?.retryAtEpochMs == null
                nextDelay = maxOf((15_000L shl failures.coerceAtMost(5)).coerceAtMost(300_000), (apiError?.retryAtEpochMs ?: 0) - System.currentTimeMillis())
                mutable.value = mutable.value.copy(
                    phase = if (authError) {
                        "AUTHORIZATION"
                    } else if (mutable.value.checkedAt != null) {
                        "STALE"
                    } else {
                        "OFFLINE"
                    },
                    error = if (authError) "Repository access could not be verified. Reconnect GitHub or review installation access." else "Refresh unavailable. Retained results are stale; Retry refresh or open GitHub."
                )
            }
            if (!currentRequest()) continue
            mutable.value = mutable.value.copy(nextCheckAt = System.currentTimeMillis() + nextDelay)
            withTimeoutOrNull(nextDelay) { refresh.receive() }
        }
    }

    fun mutate(connection: ToolConnection, selection: GitHubRepositoryContext, row: GitHubLiveProcess, action: String) = viewModelScope.launch {
        val requestedScope = scopeKey(connection, selection)
        val revision = scopeRevision
        fun currentScope() = scope == requestedScope && scopeRevision == revision
        if (!currentScope()) return@launch
        try {
            require(action in setOf("rerun_workflow", "rerun_failed_jobs", "cancel_workflow"))
            val current = requireNotNull(connections.getConnection(connection.connectionUid))
            require(current.endpointUrl == connection.endpointUrl && current.type == "GITHUB") { "GitHub connection changed." }
            require(current.toolPolicy != "READ_ONLY") { "This connection is read only." }
            val token = auth.accessToken(current)
            val api = factory.createForEndpoint(current.endpointUrl) { auth.accessToken(current) }
            val run = Json.parseToJsonElement(api.request("${GitHubEngineeringApi.root(selection.owner, selection.repo)}/actions/runs/${row.runId}")) as JsonObject
            require(run.text("head_sha") == row.headSha && run.text("run_attempt").toIntOrNull() == row.attempt) { "The run changed. Refresh and review the current attempt." }
            val identity = auth.durableIdentity(current.connectionUid)
            if (!currentScope()) return@launch
            val result = GitHubTool(token, apiOrigins = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(current.endpointUrl), connectionUid = current.connectionUid, conversationId = "status", taskId = "run:${row.runId}:${row.attempt}", stateStore = repositoryState, durableIdentity = identity, legacyCredentialIdentities = auth.legacyCredentialIdentities(current.connectionUid), credentialProvider = {
                val live = requireNotNull(connections.getConnection(current.connectionUid))
                require(live.endpointUrl == current.endpointUrl && live.authType == current.authType && live.toolPolicy == current.toolPolicy) { "GitHub authorization changed" }
                auth.accessToken(live).also { require(auth.durableIdentity(live.connectionUid) == identity) }
            }).execute(
                "status:$action:${row.runId}:${row.attempt}",
                buildJsonObject {
                    put("action", action)
                    put("owner", selection.owner)
                    put("repo", selection.repo)
                    put("run_id", requireNotNull(row.runId))
                    put("run_attempt", row.attempt)
                    put("expected_head_sha", row.headSha)
                }
            )
            if (currentScope()) {
                mutable.value = mutable.value.copy(notice = if (result.isError) "The action was not confirmed. Inspect its receipt before retrying: ${(result.content as? ToolResultContent.Text)?.text ?: result.errorCode}" else "GitHub accepted the action. Waiting for the new observation; completion is not yet verified.")
                refresh()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (currentScope()) mutable.value = mutable.value.copy(notice = failure.message ?: "Action unavailable; refresh the run.")
        }
    }
}
