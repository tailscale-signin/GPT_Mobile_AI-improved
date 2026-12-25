package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringApiException
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApiFactory
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressHistory
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressLoader
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressRevisionMoved
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressSource
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressSourceFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal data class GitHubProgressUiState(
    val scopeKey: String = "",
    val history: GitHubProgressHistory? = null,
    val refreshing: Boolean = false,
    val error: String? = null
)

/** Foreground-only read observation. Its history never authorizes a GitHub action. */
@HiltViewModel
internal class GitHubProgressViewModel @Inject constructor(
    private val auth: GitHubPublicAuthCoordinator,
    private val factory: GitHubEngineeringApiFactory,
    private val connections: ToolConnectionRepository,
    private val repositoryState: GitHubRepositoryStateStore
) : ViewModel() {
    private val mutable = MutableStateFlow(GitHubProgressUiState())
    val state = mutable.asStateFlow()
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
    private val json = Json { ignoreUnknownKeys = true }
    private var historyIdentity = ""
    private var authorizedIdentity = ""

    fun refresh() {
        refreshRequests.trySend(Unit)
    }

    suspend fun observe(connection: ToolConnection, selection: GitHubRepositoryContext) {
        val selectedScope = scopeKey(connection, selection)
        if (mutable.value.scopeKey != selectedScope) {
            historyIdentity = ""
            authorizedIdentity = ""
            mutable.value = GitHubProgressUiState(scopeKey = selectedScope)
        }
        var failures = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (mutable.value.scopeKey != selectedScope) return
                mutable.value = mutable.value.copy(refreshing = true)
                var credentialVerified = false
                var nextDelay = 60_000L
                try {
                    val current = requireCurrentConnection(connection)
                    auth.accessToken(current)
                    val identity = auth.durableIdentity(current.connectionUid)
                    credentialVerified = true
                    if (mutable.value.scopeKey != selectedScope) return
                    if (authorizedIdentity.isNotBlank() && authorizedIdentity != identity) {
                        historyIdentity = ""
                        mutable.value = GitHubProgressUiState(selectedScope, refreshing = true)
                    }
                    authorizedIdentity = identity
                    suspend fun token(): String {
                        val live = requireCurrentConnection(current)
                        val value = try {
                            auth.accessToken(live)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            throw GitHubProgressSourceFailure(401)
                        }
                        if (auth.durableIdentity(live.connectionUid) != identity) throw GitHubProgressSourceFailure(401)
                        return value
                    }
                    val api = factory.createForEndpoint(current.endpointUrl) { token() }
                    val source = object : GitHubProgressSource {
                        override suspend fun request(path: String): String = translate { api.request(path) }
                        override suspend fun file(owner: String, repo: String, path: String, revision: String): String = translate { api.readRepositoryText(owner, repo, path, revision) }
                    }
                    val loader = GitHubProgressLoader(source)
                    val target = withContext(Dispatchers.Default) { loader.resolve(selection.owner, selection.repo, selection.ref) }
                    val key = "${selection.fullName}:${selection.ref}:${target.historyKey}"
                    val retainedIdentity = "$identity:$key"
                    val retained = if (historyIdentity == retainedIdentity) {
                        mutable.value.history
                    } else {
                        // Restore only after current credentials and target access were verified.
                        repositoryState.read(identity, key)?.let { saved ->
                            withContext(Dispatchers.Default) {
                                runCatching { json.decodeFromString(GitHubProgressHistory.serializer(), saved.toString()) }.getOrNull()
                            }
                        }
                    }
                    val snapshot = withContext(Dispatchers.Default) { loader.load(target, retained?.latest) }
                    token() // A changed account or removed connection cannot publish a retained report.
                    currentCoroutineContext().ensureActive()
                    if (mutable.value.scopeKey != selectedScope) return
                    val history = (retained ?: GitHubProgressHistory()).record(snapshot)
                    val persistenceError = try {
                        val payload = withContext(Dispatchers.Default) {
                            json.parseToJsonElement(json.encodeToString(GitHubProgressHistory.serializer(), history)) as JsonObject
                        }
                        repositoryState.write(identity, key, payload)
                        null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "The current report is available, but its comparison history could not be saved."
                    }
                    token()
                    currentCoroutineContext().ensureActive()
                    if (mutable.value.scopeKey != selectedScope) return
                    historyIdentity = retainedIdentity
                    mutable.value = GitHubProgressUiState(selectedScope, history, error = persistenceError)
                    failures = 0
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: GitHubProgressRevisionMoved) {
                    if (mutable.value.scopeKey != selectedScope) return
                    nextDelay = 1_000L
                    mutable.value = mutable.value.copy(refreshing = false, error = "The branch changed while the report was loading. Checking its new revision.")
                } catch (failure: Exception) {
                    if (mutable.value.scopeKey != selectedScope) return
                    failures++
                    val sourceFailure = failure as? GitHubProgressSourceFailure
                    val denied = !credentialVerified || sourceFailure?.status in setOf(401, 403, 404) && sourceFailure?.retryAtEpochMs == null
                    nextDelay = maxOf((30_000L shl failures.coerceAtMost(4)).coerceAtMost(300_000), (sourceFailure?.retryAtEpochMs ?: 0) - System.currentTimeMillis())
                    if (denied) {
                        historyIdentity = ""
                        authorizedIdentity = ""
                    }
                    mutable.value = mutable.value.copy(
                        history = if (denied) null else mutable.value.history,
                        refreshing = false,
                        error = when {
                            denied -> "Repository access could not be verified. Check the selected GitHub connection."
                            sourceFailure?.status == 429 || sourceFailure?.retryAtEpochMs != null -> "GitHub has limited requests. The report will retry after the reported waiting period; retained values keep their original observation time."
                            else -> "The progress report could not be refreshed. Any retained values are from the last successful observation."
                        }
                    )
                }
                withTimeoutOrNull(nextDelay) { refreshRequests.receive() }
            }
        } finally {
            if (mutable.value.scopeKey == selectedScope) mutable.value = mutable.value.copy(refreshing = false)
        }
    }

    private suspend fun requireCurrentConnection(expected: ToolConnection): ToolConnection {
        val current = connections.getConnection(expected.connectionUid) ?: throw GitHubProgressSourceFailure(401)
        if (current.type != "GITHUB" ||
            current.endpointUrl != expected.endpointUrl ||
            current.authType != expected.authType ||
            current.secretRef != expected.secretRef ||
            current.oauthClientId != expected.oauthClientId ||
            current.toolPolicy != expected.toolPolicy ||
            current.approvedReadTools != expected.approvedReadTools
        ) {
            throw GitHubProgressSourceFailure(401)
        }
        return current
    }

    private suspend fun translate(read: suspend () -> String): String = try {
        read()
    } catch (failure: EngineeringApiException) {
        throw GitHubProgressSourceFailure(failure.status, failure.retryAtEpochMs)
    }

    companion object {
        fun scopeKey(connection: ToolConnection, selection: GitHubRepositoryContext): String =
            listOf(connection.connectionUid, connection.endpointUrl, connection.authType, connection.secretRef, connection.oauthClientId, connection.toolPolicy, connection.approvedReadTools, selection.fullName, selection.ref).joinToString("\u0000")
    }
}
