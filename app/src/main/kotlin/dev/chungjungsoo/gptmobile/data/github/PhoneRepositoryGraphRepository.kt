package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Revision-bound graph reads use the phone's existing GitHub authorization and source cache. */
@Singleton
class PhoneRepositoryGraphRepository internal constructor(
    private val settings: SettingRepository,
    private val connections: ToolConnectionRepository,
    private val authentication: GitHubPublicAuthCoordinator,
    private val state: GitHubRepositoryStateStore,
    private val indexOperationTimeoutMs: Long = 20_000,
    private val warmupService: Provider<PhoneRepositoryWarmupService>? = null,
    private val taskRankers: GitHubTaskContextRankerFactory? = null,
    private val clientFactory: (PhoneGraphClientConfiguration) -> GitHubWorkspaceClient
) {
    @Inject constructor(
        settings: SettingRepository,
        connections: ToolConnectionRepository,
        authentication: GitHubPublicAuthCoordinator,
        state: GitHubRepositoryStateStore,
        warmupService: Provider<PhoneRepositoryWarmupService>,
        taskRankers: GitHubTaskContextRankerFactory
    ) : this(settings, connections, authentication, state, warmupService = warmupService, taskRankers = taskRankers, clientFactory = { config -> config.createClient() })

    private data class IndexBatch(val identity: String, val connection: String, val repository: String, val arguments: JsonObject, val cache: Boolean)
    private val activeBatches = ConcurrentHashMap<IndexBatch, CompletableDeferred<Unit>>()
    private val foregroundReaders = AtomicInteger()
    internal val hasForegroundReads: Boolean get() = foregroundReaders.get() > 0

    /** Internal maintenance returns counts only and has no HTTP or model-source route. */
    internal suspend fun prepareCached(context: GitHubConversationContext): JsonObject? {
        val warmup = currentCoroutineContext()[PhoneRepositoryWarmupBudget] ?: return null
        require(warmup.cachedOnly)
        warmup.check()
        val admitted = admission(context)
        if (!PhoneRepositoryWarmupAdmission.configured(context, admitted.profile, admitted.features)) return null
        val retainedToken = authentication.cachedPreparationToken(admitted.connection) ?: return null
        val identity = identity(admitted.connection)
        verifyAdmission(context, admitted, identity)
        val authority = "${GitHubApiOrigins.fromEndpoint(admitted.connection.endpointUrl).rest}:$identity:${GitHubRepositoryStateStore.digest(retainedToken)}"
        val access = PhoneRepositoryCachedAccess(state, context.connectionUid, authority, context)
        if (!access.current()) return null
        val guarded = PhoneRepositoryWarmupBudget(cachedOnly = true) {
            warmup.check()
            verifyAdmission(context, admitted, identity)
            authentication.cachedPreparationToken(admitted.connection) == retainedToken && access.current()
        }
        return try {
            kotlinx.coroutines.withContext(guarded) {
                GitHubRepositorySession(
                    identity,
                    context.connectionUid,
                    "phone-map:${context.mainProfileUid}",
                    "phone-map:${GitHubRepositoryStateStore.digest("${context.owner.lowercase()}/${context.repo.lowercase()}|${context.ref}|${context.commitSha}")}",
                    state,
                    { throw PhoneRepositoryCachedSourceUnavailable() },
                    { _, _ -> error("Cached preparation cannot mutate GitHub") }
                ).repositoryMap(
                    context.owner,
                    context.repo,
                    buildJsonObject {
                        put("action", "index")
                        put("ref", context.ref)
                        put("commit_sha", context.commitSha)
                    }
                ).also { guarded.check() }
            }
        } catch (_: PhoneRepositoryCachedSourceUnavailable) {
            null
        }
    }

    private class IndexTiming {
        private var started = System.nanoTime()
        private val durations = mutableMapOf<String, Long>()
        var phase = "access"
            private set

        fun enter(next: String) {
            val now = System.nanoTime()
            durations[phase] = (durations[phase] ?: 0L) + (now - started) / 1_000_000
            phase = next
            started = now
        }

        fun snapshot() = buildJsonObject {
            for (key in listOf("access", "queue", "index", "status")) put(key + "_ms", durations[key] ?: 0L)
        }
    }

    internal suspend fun executeForMap(
        context: GitHubConversationContext,
        arguments: JsonObject,
        forModel: Boolean = false
    ): GatewayGraphResponse {
        val foreground = currentCoroutineContext()[PhoneRepositoryWarmupBudget] == null
        if (foreground) foregroundReaders.incrementAndGet()
        try {
            if (arguments["action"] != JsonPrimitive("index")) return executeAdmittedForMap(context, arguments, forModel)
            val timing = IndexTiming()
            return GitHubReadWorkBudget(indexOperationTimeoutMs).run { executeAdmittedForMap(context, arguments, forModel, timing) }
                ?: throw GatewayGraphOperationException(
                    GatewayGraphResultException("READ_DEADLINE", "The phone index reached its deadline during ${timing.phase}. Completed immutable source is retained. Read current phone status before continuing.", "READ_PHONE_INDEX_STATUS"),
                    "",
                    "On this phone",
                    "READ_PHONE_INDEX_STATUS",
                    false,
                    targetRevision = context.commitSha
                )
        } finally {
            if (foreground) {
                foregroundReaders.decrementAndGet()
                dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()
            }
        }
    }

    private suspend fun executeAdmittedForMap(
        context: GitHubConversationContext,
        arguments: JsonObject,
        forModel: Boolean,
        timing: IndexTiming? = null
    ): GatewayGraphResponse = try {
        require(context.commitSha.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}"))) { "Resolve the repository revision before opening its map." }
        require(arguments.keys.none { it in setOf("repository", "owner", "repo", "branch", "commit_sha", "ref") }) {
            "Repository map arguments cannot replace the selected repository or revision."
        }
        val warmup = currentCoroutineContext()[PhoneRepositoryWarmupBudget]
        warmup?.check()
        val admitted = admission(context)
        val initialToken = token(admitted.connection)
        val identity = identity(admitted.connection)
        verifyAdmission(context, admitted, identity)
        currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.PhoneIndexInterruption.AttemptKey]?.admit(context, identity, arguments)
        val credentials: suspend () -> String = {
            warmup?.check()
            verifyAdmission(context, admitted, identity)
            token(requireNotNull(connections.getConnection(context.connectionUid)))
                .also { verifyAdmission(context, admitted, identity) }
        }
        val config = PhoneGraphClientConfiguration(initialToken, identity, admitted.connection, admitted.features, context, state, credentials, background = warmup != null)
        val client = clientFactory(config)
        val maintenanceAccess = if (admitted.features.githubBlobCache) {
            PhoneRepositoryCachedAccess(
                state,
                context.connectionUid,
                "${GitHubApiOrigins.fromEndpoint(admitted.connection.endpointUrl).rest}:$identity:${GitHubRepositoryStateStore.digest(initialToken)}",
                context
            )
        } else {
            null
        }
        val maintenanceGeneration = maintenanceAccess?.capture()
        // Credential and repository authorization precede cached source reads too.
        // The immutable tree and blobs remain reusable after this current access check.
        val repository = client.execute(
            "get_repository",
            buildJsonObject {
                put("owner", context.owner)
                put("repo", context.repo)
            }
        ).jsonObject
        val observedName = (repository["full_name"] as? JsonPrimitive)?.contentOrNull
        if (observedName == null || !observedName.equals(context.repository.fullName, true)) {
            throw GatewayGraphIntegrityException("PHONE_GRAPH_REPOSITORY_CHANGED", "GitHub did not confirm the selected repository identity.")
        }
        verifyAdmission(context, admitted, identity)
        val sameCredential = try {
            maintenanceAccess != null && authentication.cachedPreparationToken(admitted.connection) == initialToken
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (sameCredential) maintenanceAccess?.retain(maintenanceGeneration)
        val pinned = JsonObject(
            arguments + buildJsonObject {
                put("ref", context.ref)
                put("commit_sha", context.commitSha)
                if (arguments["action"] == JsonPrimitive("cached_path_hints")) put("allow_cached_source", admitted.features.githubBlobCache && DiagnosticExportGate.preparationAllowed)
            }
        )
        suspend fun readMap(request: JsonObject): JsonObject {
            if (request["action"] !in setOf(JsonPrimitive("index"), JsonPrimitive("task_context_bundle"))) return client.repositoryMap(context.owner, context.repo, request)
            return DiagnosticExportGate.prepareSource { client.repositoryMap(context.owner, context.repo, request) }
                ?: throw GatewayGraphResultException("READ_DEADLINE", "Phone source preparation yielded to diagnostic capture or limited heap capacity. Retained source and checkpoints remain available through status.", "READ_PHONE_INDEX_STATUS")
        }
        var result = if (timing == null) {
            if (arguments["action"] == JsonPrimitive("task_context_bundle") && (arguments["variant"] as? JsonPrimitive)?.contentOrNull.equals("SEMANTIC", true)) {
                val admittedMode = GitHubChatPolicy.settings(admitted.features, admitted.profile.uid, context)?.engineeringMemory
                val restriction = currentCoroutineContext()[GitHubTaskContextRanking]?.memoryRestriction
                val mode = when (restriction) {
                    GitHubTaskContextMemoryRestriction.SESSION_ONLY -> GitHubEngineeringMemoryMode.SESSION_ONLY
                    GitHubTaskContextMemoryRestriction.POLICY_UNAVAILABLE -> null
                    null -> admittedMode
                }
                // Replace an inherited ranker with this operation's freshly admitted
                // account/profile policy, including an explicit fail-closed fallback.
                val ranker = taskRankers?.create(context, admitted.connection, mode, identity) {
                    verifyAdmission(context, admitted, identity)
                    val current = admission(context)
                    GitHubChatPolicy.settings(current.features, current.profile.uid, context)?.engineeringMemory == admittedMode
                } ?: GitHubTaskContextRanking("LOCAL_RANKER_UNAVAILABLE") { _, _, _ -> null }
                withContext(ranker) { readMap(pinned) }
            } else {
                readMap(pinned)
            }
        } else {
            val batch = IndexBatch(identity, context.connectionUid, context.repository.fullName.lowercase(), pinned, admitted.features.githubBlobCache)
            val done = CompletableDeferred<Unit>()
            val existing = activeBatches.putIfAbsent(batch, done)
            if (existing == null) {
                timing.enter("index")
                try {
                    readMap(pinned)
                } finally {
                    activeBatches.remove(batch, done)
                    done.complete(Unit)
                }
            } else {
                timing.enter("queue")
                existing.await()
                timing.enter("status")
                verifyAdmission(context, admitted, identity)
                // A stopped owner may have saved only one shard. Read the
                // actual checkpoint with this caller's own credentials.
                val status = buildJsonObject {
                    put("action", "status")
                    put("ref", context.ref)
                    put("commit_sha", context.commitSha)
                    // Concurrent callers observe the same bounded preparation,
                    // never a different whole-repository checkpoint.
                    if (arguments["qualification_scope"] == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)) {
                        put("qualification_scope", RepositorySourcePriority.BOUNDED_SAMPLE)
                        arguments["paths"]?.let { put("paths", it) }
                    }
                }
                client.repositoryMap(context.owner, context.repo, status)
            }
        }
        currentCoroutineContext().ensureActive()
        verifyAdmission(context, admitted, identity)
        val graph = result["graph"] as? JsonObject ?: result
        if (!(graph["repository"] as? JsonPrimitive)?.contentOrNull.equals(context.repository.fullName, true) ||
            !(graph["commit_sha"] as? JsonPrimitive)?.contentOrNull.equals(context.commitSha, true) ||
            (graph["branch"] as? JsonPrimitive)?.contentOrNull?.let { it != context.ref } == true
        ) {
            throw GatewayGraphIntegrityException("GRAPH_REVISION_MISMATCH", "The phone map does not match the selected repository revision.")
        }
        val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull ?: "status"
        if (action == "task_context_bundle" && result["source_sha"] == JsonPrimitive(context.commitSha) && result["hydration_resumable"] == JsonPrimitive(true)) {
            val paths = (result["source_read_candidates"] as? JsonArray).orEmpty().mapNotNull { candidate ->
                val row = candidate as? JsonObject ?: return@mapNotNull null
                val reason = (row["deferred_reason"] as? JsonPrimitive)?.contentOrNull
                (row["path"] as? JsonPrimitive)?.contentOrNull?.takeIf { reason in setOf("BACKGROUND_HYDRATION_REQUIRED", "PREPARATION_DEADLINE", "BLOB_READ_DEADLINE", "SOURCE_READ_LIMIT") }
            }
            val scheduled = try {
                paths.isNotEmpty() && warmupService?.get()?.prioritize(context, paths) == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (scheduled) {
                val allowance = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance]
                val packetLimit = minOf((arguments["budget_bytes"] as? JsonPrimitive)?.intOrNull ?: 64_000, allowance?.bytes ?: 64_000, allowance?.remainingToolBytes ?: 64_000, 64_000)
                val verbose = arguments["verbose"] == JsonPrimitive(true) || arguments["response_detail"] == JsonPrimitive("full")
                result = GitHubTaskContextPacket.fit(
                    JsonObject(
                        result + buildJsonObject {
                            put("background_hydration_scheduled", true)
                            put("automatic_retry", true)
                            put("hydration_state", "AUTHORIZED_BACKGROUND_PREPARATION_QUEUED")
                        }
                    ),
                    packetLimit,
                    verbose
                )
            }
        }
        timing?.enter("complete")
        GatewayGraphResponse(
            JsonObject(
                result + buildJsonObject {
                    put("map_source", "phone")
                    timing?.let { put("phone_index_timing", it.snapshot()) }
                }
            ),
            action,
            "",
            "On this phone",
            durableIndexJobs = false,
            modelAccess = if (forModel) "NATIVE_GITHUB_AUTHORIZED" else "LOCAL_GITHUB_MAP"
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw GatewayGraphOperationException(
            failure,
            "",
            "On this phone",
            when {
                failure.isLocalPrivacyPolicyRejection() -> "REVIEW_PRIVACY_MODE"
                failure is GatewayGraphAdmissionException -> failure.repairAction
                failure is GatewayGraphResultException -> failure.repairAction
                else -> null
            },
            false,
            targetRevision = context.commitSha
        )
    }

    private data class Admission(val connection: ToolConnection, val profile: PlatformV2, val features: AppFeatureSettings)

    private suspend fun admission(context: GitHubConversationContext): Admission {
        val connection = connections.getConnection(context.connectionUid)
            ?: throw GatewayGraphAdmissionException("PERMISSION_REVOKED", "The selected GitHub connection was removed.", "RESTORE_SELECTED_GITHUB_CONNECTION")
        if (connection.type != "GITHUB") throw GatewayGraphAdmissionException("GRAPH_CONFIGURATION_REQUIRED", "Select a GitHub connection.")
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == context.mainProfileUid && it.enabled }
            ?: throw GatewayGraphAdmissionException("GRAPH_CONFIGURATION_REQUIRED", "The selected AI profile is unavailable.", "RESTORE_SELECTED_AI_PROFILE")
        val original = settings.getFeatureSettings()
        val effective = GitHubChatPolicy.platform(profile, original, context)
        val features = GitHubChatPolicy.features(original, profile.uid, context)
        if (effective.disableAllTools ||
            effective.disableRemoteTools ||
            !features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.GITHUB) ||
            !features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.connection(context.connectionUid)) ||
            GitHubChatPolicy.settings(original, profile.uid, context)?.githubTools == false
        ) {
            throw GatewayGraphAdmissionException("PERMISSION_DENIED", "GitHub reads are disabled for the selected profile.")
        }
        // This is the same direct source route as native GitHub reads. It neither
        // changes privacy transport policy nor requires a private inference host.
        return Admission(connection, profile, features)
    }

    private suspend fun token(connection: ToolConnection): String =
        if (connection.secretRef != null) authentication.accessToken(connection) else ""

    private suspend fun identity(connection: ToolConnection): String =
        if (connection.secretRef == null) {
            "anonymous:${connection.connectionUid}:${GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity}"
        } else {
            authentication.durableIdentity(connection.connectionUid)
        }

    private suspend fun verifyAdmission(context: GitHubConversationContext, admitted: Admission, identity: String) {
        val current = admission(context)
        // Same-account token refresh can update metadata; account or policy changes cannot.
        val currentConnection = current.connection.copy(createdAt = admitted.connection.createdAt, updatedAt = admitted.connection.updatedAt)
        if (currentConnection != admitted.connection ||
            current.profile != admitted.profile ||
            current.features.githubBlobCache != admitted.features.githubBlobCache ||
            identity(current.connection) != identity
        ) {
            throw GatewayGraphAdmissionException("GRAPH_SELECTION_CHANGED", "The GitHub account, profile or permissions changed. Reopen the repository map.", "RECHECK_SELECTED_GITHUB_CONNECTION")
        }
    }
}

/** Kept separate so transport tests can use the real client with an isolated mock engine. */
internal class PhoneGraphClientConfiguration(
    private val token: String,
    private val identity: String,
    private val connection: ToolConnection,
    private val features: AppFeatureSettings,
    private val context: GitHubConversationContext,
    private val state: GitHubRepositoryStateStore,
    private val credentialProvider: suspend () -> String,
    private val background: Boolean = false
) {
    fun createClient(http: io.ktor.client.HttpClient? = null): GitHubWorkspaceClient {
        val conversation = "phone-map:${context.mainProfileUid}"
        val task = "phone-map:${GitHubRepositoryStateStore.digest("${context.owner.lowercase()}/${context.repo.lowercase()}|${context.ref}|${context.commitSha}")}"
        return if (http == null) {
            GitHubWorkspaceClient(token, conditionalReads = false, blobCache = features.githubBlobCache, connectionUid = connection.connectionUid, conversationId = conversation, taskId = task, stateStore = state, durableIdentity = identity, credentialProvider = credentialProvider, apiOrigins = GitHubApiOrigins.fromEndpoint(connection.endpointUrl), requestPriority = if (background) -10 else 0)
        } else {
            GitHubWorkspaceClient(token, client = http, conditionalReads = false, blobCache = features.githubBlobCache, connectionUid = connection.connectionUid, conversationId = conversation, taskId = task, stateStore = state, durableIdentity = identity, credentialProvider = credentialProvider, apiOrigins = GitHubApiOrigins.fromEndpoint(connection.endpointUrl), requestPriority = if (background) -10 else 0)
        }
    }

    override fun toString(): String = "Phone repository map transport (credentials redacted)"
}
