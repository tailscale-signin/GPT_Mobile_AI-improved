package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationPhase
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.database.entity.GatewayConversationRecord
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.util.LenientJson
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

@Singleton
class GatewayEngineeringRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val client: GatewayEngineeringClient,
    private val notifications: GitHubDecisionNotifications,
    private val store: GatewayEngineeringStore,
    private val conversations: GatewayConversationRepository,
    private val history: GatewayJobClient,
    private val modelPreparation: GatewayModelPreparationRepository,
    private val workspaceCommands: GatewayWorkspaceCommandStore? = null,
    private val outputDownloads: GatewayOutputDownloadStore? = null,
    private val observationConditions: GatewayEngineeringObservationConditions = GatewayEngineeringObservationConditions(context),
    private val workspaceObservations: GatewayWorkspaceObservationStore? = null,
    private val githubConnections: ToolConnectionRepository? = null
) {
    private val access = GatewayEngineeringAccessCoordinator()
    private val polling = Mutex()
    private val scheduling = Mutex()
    private val submissionLock = Mutex()
    private val lastPoll = mutableMapOf<String, Long>()
    private val controlObservations = GatewayEngineeringControlObservations()
    private val mutableObservationRequests = MutableStateFlow(0L)
    internal val observationRequests = mutableObservationRequests.asStateFlow()
    private val visibleCadence = GatewayVisibleObservationCadence({ observationDecision() })
    private val passiveObserver = GatewayEngineeringObserver(
        conditions = { observationDecision() },
        pendingRequests = { observationCandidates().map { it.request.requestId } },
        select = { requests, limit ->
            val requested = requests.toSet()
            val instances = store.bindings(includeUpdates = false).filter { it.request.requestId in requested }.associate {
                it.request.requestId to gatewayIdentityKey(it.gatewayId ?: it.endpoint, it.principalId ?: it.profileUid)
            }
            polling.withLock { GatewayObserverPolling.select(requests, lastPoll, limit, instances) }
        },
        observe = { requestId, pages -> poll(requestId, allowCreate = false, maxPages = pages, automatic = true) },
        attempted = { requestId ->
            polling.withLock { GatewayObserverPolling.record(lastPoll, requestId, System.nanoTime() / 1_000_000) }
        }
    )

    suspend fun bindings(chatId: Int? = null): List<GatewayEngineeringBinding> = store.bindings(chatId, includeUpdates = chatId != null).map(::withControlObservation)

    suspend fun activityPage(requestId: String, beforeRevision: Int?): GatewayEngineeringActivityPage = store.activityPage(requestId, beforeRevision)

    internal suspend fun bindingHeaders(chatId: Int): List<GatewayEngineeringBinding> = store.bindings(chatId, includeUpdates = false).map(::withControlObservation)

    suspend fun ownsConversation(chatId: Int): Boolean {
        store.migrateLegacy()
        return conversations.ownsConversation(chatId)
    }

    suspend fun conversationWriteBlocker(chatId: Int): String? {
        store.migrateLegacy()
        return conversations.conversationWriteBlocker(chatId)
    }

    suspend fun options(): GatewayEngineeringSettings = settings.getFeatureSettings().githubEngineeringSettings

    suspend fun setContinuousEngineering(enabled: Boolean) {
        settings.mutateFeatureSettings { current ->
            val options = current.githubEngineeringSettings
            val duration = if (enabled) {
                0
            } else if (options.durationHours == 0) {
                GatewayEngineeringSettings().durationHours
            } else {
                options.durationHours
            }
            current.copy(githubEngineeringSettings = options.copy(durationHours = duration))
        }
    }

    /** Composer guard: checking uncertainty never creates or resumes gateway execution. */
    suspend fun hasUnconfirmedAdmission(chatId: Int, profileUid: String): Boolean = store.hasMigratedAdmission(chatId, profileUid) || store.bindings(chatId, includeUpdates = false).any { it.request.profileId == profileUid && it.job == null && store.admissionState(it.request.requestId)?.startsWith("REJECTED:") != true }

    suspend fun requireNoUnconfirmedAdmission(chatId: Int, profileUid: String, excludingCommandId: String? = null) {
        for (pending in store.bindings(chatId, includeUpdates = false).filter { it.request.profileId == profileUid && it.request.requestId != excludingCommandId && it.job == null }) {
            if (store.admissionState(pending.request.requestId)?.startsWith("REJECTED:") == true) continue
            val retained = observe(pending.request.requestId)
            check(retained.job != null && !retained.job.conversationId.isNullOrBlank()) { "The previous saved gateway submission is still unconfirmed. Reconnect to its original command before sending another turn." }
        }
        check(!store.hasMigratedAdmission(chatId, profileUid)) { "A saved gateway submission from the earlier app still needs receipt reconciliation. Reconnect to its original job before sending another turn." }
    }

    suspend fun queuePlanEdit(binding: GatewayEngineeringBinding, text: String, commandId: String) {
        val current = requireNotNull(store.bindingHeader(binding.request.requestId)) { "The saved engineering task is unavailable." }
        check(current.job?.id == binding.job?.id && current.principalId == binding.principalId && current.gatewayId == binding.gatewayId && current.endpoint == binding.endpoint)
        conversations.queuePlanEdit(current, text, commandId)
    }

    suspend fun checkpoints(requestId: String): GatewayEngineeringCheckpoints {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val config = config(binding)
        check(binding.principalId == client.principal(config, requireReady = false)) { "The gateway account changed." }
        val job = requireNotNull(binding.job)
        return client.checkpoints(config, job.id).also { check(it.jobId == job.id) }
    }

    suspend fun workspace(requestId: String): GatewayAgentWorkspace = access.control(requestId) { workspaceBound(requestId) }

    internal suspend fun observeWorkspace(requestId: String): GatewayAgentWorkspace? = access.observe(requestId) {
        if (observationDecision(requestId).allowed) workspaceBound(requestId) else null
    }

    private suspend fun workspaceBound(requestId: String): GatewayAgentWorkspace {
        try {
            val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
            val observationOwner = workspaceObservations?.prepare(binding)
            val route = workspaceRoute(binding)
            val board = client.workspace(route, requireNotNull(binding.job).id).also { it.requireBinding(binding) }
            check(config(binding) == route) { "The Gateway connection changed while its workspace was read." }
            val retained = workspaceObservations?.retain(binding, observationOwner, board) ?: false
            return board.copy(observationRetained = retained)
        } catch (failure: Exception) {
            controlObservations.invalidate(requestId)
            throw failure
        }
    }

    /** Explicit opening can display protected history during an outage; it never creates or controls work. */
    suspend fun openWorkspace(requestId: String): GatewayAgentWorkspace = GatewayWorkspaceTransportFallback.read(
        live = {
            observe(requestId)
            workspace(requestId)
        },
        saved = { savedWorkspace(requestId) }
    )

    /** No network or artifact hydration occurs until this specific historical view is requested. */
    suspend fun savedWorkspace(requestId: String): GatewayAgentWorkspace? = access.observe(requestId) {
        controlObservations.invalidate(requestId)
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        conversations.requireUnprotectedConversation(binding.chatId)
        workspaceObservations?.read(binding)
    }

    suspend fun workspaceTree(requestId: String, headSha: String, query: String, offset: Int): GatewayWorkspaceTree = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val job = requireNotNull(binding.job)
        check(job.headSha == headSha) { "The source changed. Refresh the workspace before browsing files." }
        client.workspaceTree(workspaceRoute(binding), job.id, headSha, query, offset)
    }

    suspend fun workspaceSource(requestId: String, tree: GatewayWorkspaceTree, file: GatewayWorkspaceSourcePath, startLine: Int): GatewayWorkspaceSource = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val job = requireNotNull(binding.job)
        check(job.id == tree.jobId && job.headSha == tree.headSha && file in tree.paths) { "Select a file from the current saved source tree." }
        client.workspaceSource(workspaceRoute(binding), job.id, tree.headSha, file, startLine)
    }

    /** Save dispatch identity before POST. A lost response is never a second command. */
    suspend fun workspaceCommand(requestId: String, expected: GatewayAgentWorkspace, action: String, arguments: JsonObject): GatewayWorkspaceCommandReceipt = access.control(requestId) {
        requireWorkspaceArguments(arguments)
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        expected.requireBinding(binding)
        check(binding.workspaceCommand?.settled != false) { "Check the previous workspace command before starting another operation." }
        check(expected.canRunWithUnresolvedCommands(binding, action)) { "This action is unavailable while an earlier command remains unresolved." }
        val route = workspaceRoute(binding, includeReadRoute = false)
        val current = client.workspace(route, requireNotNull(binding.job).id).also { it.requireBinding(binding) }
        check(current.revision == expected.revision && current.headSha == expected.headSha && current.canRunWithUnresolvedCommands(binding, action)) { "The workspace changed. Refresh it before applying this action." }
        check(config(binding, includeReadRoute = false) == route) { "The selected Gateway credentials changed before dispatch." }
        val proposed = GatewayWorkspacePendingCommand(UUID.randomUUID().toString(), current.jobId, current.headSha, current.revision, action)
        val reference = requireNotNull(workspaceCommands).retain(binding, proposed, arguments)
        val command = proposed.copy(argumentsReference = reference)
        val pending = binding.copy(workspaceCommand = command)
        save(pending)
        check(config(binding, includeReadRoute = false) == route) { "The Gateway connection changed while the command was saved. Nothing was dispatched." }
        val receipt = client.workspaceCommand(route, command, arguments)
        save(pending.copy(workspaceCommand = command.copy(receipt = receipt.metadataOnly())))
        receipt
    }

    /** Explicit user retry uses the original id, envelope and encrypted arguments after absence readback. */
    suspend fun retryWorkspaceCommand(requestId: String): GatewayWorkspaceCommandReceipt = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val command = requireNotNull(binding.workspaceCommand)
        check(!command.dismissedAbsent && command.receipt?.status == "NOT_FOUND" && command.receipt.confirmedAbsent) { "Check the saved command before retrying it." }
        val route = workspaceRoute(binding, includeReadRoute = false)
        val board = client.workspace(route, requireNotNull(binding.job).id).also { it.requireBinding(binding) }
        check(board.jobId == command.jobId && board.headSha == command.headSha && board.revision == command.revision && board.canRunWithUnresolvedCommands(binding, command.action)) { "The original workspace changed. This saved command cannot be resent." }
        val arguments = requireNotNull(workspaceCommands).recover(binding, command)
        // Clear confirmed absence before the network write so a second tap cannot retry it.
        val pending = command.copy(receipt = null)
        save(binding.copy(workspaceCommand = pending))
        check(config(binding, includeReadRoute = false) == route) { "The Gateway connection changed before the original command could be retried." }
        val receipt = client.workspaceCommand(route, pending, arguments)
        save(binding.copy(workspaceCommand = pending.copy(receipt = receipt.metadataOnly())))
        receipt
    }

    suspend fun reconcileWorkspaceCommand(requestId: String, commandId: String? = null): GatewayWorkspaceCommandReceipt? = access.control(requestId) { reconcileWorkspaceCommandBound(requestId, commandId) }

    internal suspend fun observeWorkspaceCommand(requestId: String): GatewayWorkspaceCommandReceipt? = access.observe(requestId) {
        if (observationDecision(requestId).allowed) reconcileWorkspaceCommandBound(requestId, null) else null
    }

    private suspend fun reconcileWorkspaceCommandBound(requestId: String, commandId: String?): GatewayWorkspaceCommandReceipt? {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val command = if (commandId == null) {
            binding.workspaceCommand
        } else {
            (listOfNotNull(binding.workspaceCommand) + binding.workspaceUnresolvedCommands).singleOrNull { it.commandId == commandId }
        }
        if (command == null) return null
        check(command.jobId == binding.job?.id) { "The saved workspace command belongs to a different job." }
        val receipt = client.workspaceCommandStatus(workspaceRoute(binding), command)
        val observed = command.copy(receipt = receipt.metadataOnly())
        save(
            if (binding.workspaceCommand?.commandId == command.commandId) {
                binding.copy(workspaceCommand = observed)
            } else {
                binding.copy(workspaceUnresolvedCommands = binding.workspaceUnresolvedCommands.map { if (it.commandId == command.commandId) observed else it })
            }
        )
        return receipt
    }

    /** Retain an unknown outcome separately so safe maintenance can proceed without replay. */
    suspend fun acknowledgeUnknownWorkspaceCommand(requestId: String) = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val command = requireNotNull(binding.workspaceCommand)
        check(command.receipt?.status == "UNKNOWN" && !command.settled) { "Check the original command outcome before acknowledging it." }
        val route = workspaceRoute(binding)
        val receipt = client.workspaceCommandStatus(route, command)
        check(receipt.status == "UNKNOWN") { "The saved command outcome changed. Check its exact receipt again." }
        val board = client.workspace(route, requireNotNull(binding.job).id).also { it.requireBinding(binding) }
        check(board.state == "NEEDS_INPUT") { "The job must be paused for review before retaining an unresolved command separately." }
        val retained = binding.workspaceUnresolvedCommands.filterNot { it.settled }
        check(retained.size < 32 && retained.none { it.commandId == command.commandId }) { "Check retained unresolved commands before acknowledging more work." }
        save(binding.copy(workspaceCommand = null, workspaceUnresolvedCommands = retained + command.copy(receipt = receipt.metadataOnly())))
    }

    /** Closing a stale, proven-absent request is local bookkeeping, never a successful outcome. */
    suspend fun dismissAbsentWorkspaceCommand(requestId: String) = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val command = requireNotNull(binding.workspaceCommand)
        check(!command.settled && command.receipt?.status == "NOT_FOUND" && command.receipt.confirmedAbsent)
        val route = workspaceRoute(binding)
        val receipt = client.workspaceCommandStatus(route, command)
        check(receipt.status == "NOT_FOUND" && receipt.confirmedAbsent) { "The command now exists. Check its saved outcome before proceeding." }
        val board = client.workspace(route, requireNotNull(binding.job).id).also { it.requireBinding(binding) }
        check(board.jobId == command.jobId && (board.headSha != command.headSha || board.revision != command.revision)) { "The original command is still valid. Keep it pending or explicitly retry it." }
        save(binding.copy(workspaceCommand = command.copy(receipt = receipt.metadataOnly(), dismissedAbsent = true)))
    }

    private suspend fun workspaceRoute(binding: GatewayEngineeringBinding, includeReadRoute: Boolean = true): ProviderRequestConfig {
        val route = config(binding, includeReadRoute)
        check(!binding.gatewayId.isNullOrBlank() && !binding.principalId.isNullOrBlank()) { "Reconnect to the original Gateway before opening its workspace." }
        check(binding.principalId == client.principal(route, requireReady = false)) { "The Gateway account changed." }
        val identity = history.identity(route)
        check(identity.gatewayId == binding.gatewayId && identity.principalId == binding.principalId) { "The original Gateway or account changed." }
        check(config(binding, includeReadRoute) == route) { "The Gateway connection changed." }
        return route
    }

    suspend fun exportOutput(requestId: String, selected: JsonObject, openDestination: suspend () -> java.io.OutputStream, progress: suspend (GatewayOutputDownloadStatus?) -> Unit = {}) {
        val downloads = requireNotNull(outputDownloads)
        downloads.reconcileOwners(store::permitsOutputRetention)
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The original Gateway output owner is unavailable." }
        val job = requireNotNull(binding.job)
        require(job.workspaceOutputs.contains(selected) && selected["state"]?.jsonPrimitive?.content == "RETAINED")
        if (!store.permitsOutputRetention(binding.chatId)) {
            downloads.deleteChat(binding.chatId)
            error("Temporary, private or deleted conversations do not retain Gateway downloads.")
        }
        val download = outputDownload(binding, selected)
        val frozen = workspaceRoute(binding)
        suspend fun authorize() {
            check(store.permitsOutputRetention(binding.chatId)) { "The original conversation no longer permits a retained download." }
            val current = store.bindingHeader(requestId)
            check(current != null && current.job?.id == job.id && current.job.workspaceOutputs.contains(selected) && outputDownload(current, selected).key == download.key) { "The original output or its Gateway binding changed. Choose the current output before retrying." }
            check(config(current) == frozen) { "The Gateway connection changed. Restore the original account before retrying this download." }
            check(store.permitsOutputRetention(binding.chatId)) { "The original conversation no longer permits a retained download." }
        }
        try {
            downloads.export(
                download,
                authorize = ::authorize,
                fetch = { part, offset -> client.artifactPage(frozen, job.id, part.getValue("result_ref").jsonPrimitive.content, offset, part.getValue("sha256").jsonPrimitive.content) },
                openDestination = {
                    authorize()
                    check(workspaceRoute(binding) == frozen) { "The original Gateway or account changed." }
                    authorize()
                    openDestination()
                },
                progress = progress
            )
        } finally {
            withContext(NonCancellable) {
                if (!store.permitsOutputRetention(binding.chatId)) downloads.deleteChat(binding.chatId)
            }
        }
    }

    suspend fun retainedOutputDownloads(chatId: Int): Map<String, GatewayOutputDownloadStatus> {
        val downloads = outputDownloads ?: return emptyMap()
        downloads.reconcileOwners(store::permitsOutputRetention)
        if (!store.permitsOutputRetention(chatId)) {
            downloads.deleteChat(chatId)
            return emptyMap()
        }
        val states = linkedMapOf<String, GatewayOutputDownloadStatus>()
        for (binding in bindingHeaders(chatId)) {
            for (output in binding.job?.workspaceOutputs.orEmpty()) {
                val download = runCatching { outputDownload(binding, output) }.getOrNull() ?: continue
                downloads.status(download)?.let { states[download.key] = it }
            }
        }
        return states
    }

    suspend fun discardOutputDownload(requestId: String, selected: JsonObject) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        require(binding.job?.workspaceOutputs?.contains(selected) == true)
        outputDownloads?.discard(outputDownload(binding, selected))
    }

    suspend fun discardOutputDownloadsForChat(chatId: Int) = outputDownloads?.deleteChat(chatId)

    internal fun outputDownload(binding: GatewayEngineeringBinding, selected: JsonObject) = GatewayOutputDownload(binding.chatId, binding.request.requestId, binding.profileUid, binding.endpoint, requireNotNull(binding.gatewayId), requireNotNull(binding.principalId), requireNotNull(binding.job).id, selected)

    suspend fun candidateDetails(requestId: String, checkId: String): String = candidatePage(requestId, checkId, 0).first

    suspend fun candidatePage(requestId: String, checkId: String, offset: Int, left: String? = null): Pair<String, Int?> {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val config = config(binding)
        check(binding.principalId == client.principal(config, requireReady = false)) { "The gateway account changed." }
        return client.candidatePage(config, requireNotNull(binding.job).id, checkId, offset, left)
    }

    suspend fun restoreCandidate(requestId: String, expected: GatewayEngineeringJob, checkId: String) = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        check(binding.job?.id == expected.id && binding.job?.revision == expected.revision) { "Refresh the job before restoring." }
        val config = config(binding, includeReadRoute = false)
        check(binding.principalId == client.principal(config, requireReady = false)) { "The gateway account changed." }
        val identity = history.identity(config)
        check(identity.principalId == binding.principalId && identity.gatewayId == binding.gatewayId) { "The original gateway changed." }
        check(config(binding, includeReadRoute = false) == config) { "The gateway credentials changed." }
        val result = client.restoreCandidate(config.withGatewayIdentity(identity), expected, checkId)
        check(result.id == expected.id && result.revision > expected.revision)
        save(binding.copy(job = result))
        polling.withLock { lastPoll.remove(requestId) }
    }

    suspend fun evidence(requestId: String, receiptId: String): String {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        val config = config(binding)
        check(binding.principalId == client.principal(config, requireReady = false)) { "The gateway account changed; evidence is unavailable." }
        return client.evidence(config, requireNotNull(binding.job).id, receiptId)
    }

    private suspend fun config(binding: GatewayEngineeringBinding, includeReadRoute: Boolean = true): ProviderRequestConfig {
        conversations.requireUnprotectedConversation(binding.chatId)
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == binding.profileUid && it.enabled }
            ?: error("The saved engineering AI profile is unavailable. The gateway job is retained.")
        check(GitHubAutonomousEngineeringPolicy.supportsSavedJobs(profile) && profile.apiUrl.trimEnd('/') == binding.endpoint) { "The saved job requires its original local Llama or Ollama engineering connection. Restore that profile to reconnect." }
        val config = ProviderRequestConfig(
            profile.apiUrl,
            profile.token,
            profileUid = profile.uid,
            gatewayReadRoute = if (includeReadRoute) binding.readRouteSelection() else null
        )
        val selected = if (binding.gatewayId != null && binding.principalId != null) config.withGatewayIdentity(GatewayScopeIdentity(gatewayId = binding.gatewayId, principalId = binding.principalId)) else config
        client.requireReadHandoff(selected)
        return selected
    }

    suspend fun qualifiedReadRoutes(requestId: String): List<dev.chungjungsoo.gptmobile.data.network.gateway.GatewayQualifiedReadRoute> = access.control(requestId) {
        val retained = requireNotNull(store.bindingHeader(requestId)) { "The saved task is unavailable." }
        conversations.requireUnprotectedConversation(retained.chatId)
        retained.readRouteScope()
        client.qualifiedReadRoutes(config(retained, includeReadRoute = false))
    }

    /** Only observation moves. The accepted server execution and all write routes keep their owners. */
    suspend fun handoffReadOnly(requestId: String, expected: GatewayEngineeringJob, routeId: String): GatewayEngineeringBinding = access.control(requestId) {
        val retained = requireNotNull(store.bindingHeader(requestId)) { "The saved task is unavailable." }
        conversations.requireUnprotectedConversation(retained.chatId)
        check(retained.job?.id == expected.id && retained.job?.revision == expected.revision && retained.job?.executionBinding == expected.executionBinding) {
            "The saved task changed. Refresh it before choosing another read address."
        }
        check(retained.readRouteHandoffs.size < dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoff.MAX_RETAINED) {
            "This task's read-route history is full. Its original receipts remain retained."
        }
        val original = config(retained, includeReadRoute = false)
        val handoff = client.prepareReadHandoff(
            original.copy(gatewayReadRoute = retained.readRouteSelection()),
            retained.readRouteScope(),
            routeId,
            expected.revision,
            retained.syncedRevision
        )
        conversations.requireUnprotectedConversation(retained.chatId)
        check(config(retained, includeReadRoute = false) == original) { "The saved connection changed before the read handoff was retained." }
        val prepared = retained.copy(readRouteHandoffs = retained.readRouteHandoffs + handoff)
        requireGatewayReadHandoffHistory(retained, prepared)
        // This checkpoint precedes every task GET on the alternate route. A
        // crash leaves the same read selection and original cursor resumable.
        save(prepared)
        pollBound(requestId, allowCreate = false, maxPages = 2, admissionAllowed = { true }, automatic = false)
    }

    /** False means an explicitly unsupported protocol, never temporary capacity or transport failure. */
    suspend fun supportsDurableChat(profileUid: String): Boolean {
        val gateway = settings.engineeringGateway(profileUid)
        val capability = try {
            client.capabilities(gateway.engineeringConfig())
        } catch (_: UnsupportedEngineeringGateway) {
            return false
        }
        return capability.supportsDurableChat
    }

    suspend fun start(chatId: Int, context: GitHubConversationContext, base: String, branch: String, objective: String, options: GatewayEngineeringSettings) {
        submit(chatId, requireNotNull(context.mainProfileUid), "${context.owner}/${context.repo}", base, branch, objective, UUID.randomUUID().toString(), null, null, null, "implement", null, options, sourceBranch = context.ref, sourceSha = context.commitSha, originalContext = context)
    }

    /** Adopts an already persisted Chat turn; reconnect always retains these exact message IDs. */
    suspend fun submitTurn(
        chatId: Int,
        context: GitHubConversationContext,
        base: String,
        branch: String,
        objective: String,
        commandId: String,
        userMessageId: Int,
        assistantMessageId: Int,
        runId: String,
        taskScope: String,
        selectedModel: String? = null,
        options: GatewayEngineeringSettings? = null,
        draftRepair: GitHubDraftRepair? = null,
        ultraTeam: Boolean = false,
        admissionAllowed: () -> Boolean = { true }
    ): GatewayEngineeringBinding {
        val profileUid = requireNotNull(context.mainProfileUid)
        val model = selectedModel ?: settings.fetchPlatformV2s().single { it.uid == profileUid }.model
        // Ordinary generation and engineering have separate server conversation
        // identities. Retain the ordinary transcript in this room, but never use
        // it as the repository binding of a newly authorized engineering task.
        val bound = conversations.boundSnapshot(chatId, profileUid, model)?.takeIf { it.second.repository != null }
        if (draftRepair != null) {
            draftRepair.requireSource(context)
            check(bound == null && base == draftRepair.baseBranch && branch == draftRepair.branch && taskScope == "implement") { "A draft repair needs a separate saved conversation and its verified branches." }
        } else if (bound != null) {
            val snapshot = bound.second
            check(snapshot.repository == "${context.owner}/${context.repo}" && (snapshot.sourceBranch ?: snapshot.branch) == branch && snapshot.base == base) { "This saved conversation retains its original repository and branches. Start a separate conversation to change them." }
        }
        return submit(chatId, profileUid, "${context.owner}/${context.repo}", base, bound?.second?.workingBranch ?: bound?.second?.branch ?: branch, objective, commandId, userMessageId, assistantMessageId, runId, taskScope, model, options ?: this.options(), bound?.let { it.first.copy(revision = it.second.revision) }, bound?.second?.sourceBranch ?: context.ref, bound?.second?.sourceSha ?: context.commitSha, admissionAllowed, context, draftRepair, ultraTeam)
    }

    /** Continue a server conversation on a new device without inventing a phone GitHub workspace. */
    suspend fun submitBoundTurn(
        chatId: Int,
        profileUid: String,
        selectedModel: String,
        objective: String,
        commandId: String,
        userMessageId: Int,
        assistantMessageId: Int,
        runId: String,
        taskScope: String,
        ultraTeam: Boolean = false,
        admissionAllowed: () -> Boolean = { true }
    ): GatewayEngineeringBinding? {
        val (local, snapshot) = conversations.boundSnapshot(chatId, profileUid, selectedModel) ?: return null
        val repository = snapshot.repository ?: return null
        val base = requireNotNull(snapshot.base) { "This saved repository conversation has no base branch. Its transcript remains available." }
        val branch = requireNotNull(snapshot.workingBranch ?: snapshot.branch) { "This saved repository conversation has no working branch. Its transcript remains available." }
        return submit(chatId, profileUid, repository, base, branch, objective, commandId, userMessageId, assistantMessageId, runId, taskScope, selectedModel, options(), local.copy(revision = snapshot.revision), snapshot.sourceBranch, snapshot.sourceSha, admissionAllowed, store.bindings(chatId, includeUpdates = false).lastOrNull { it.request.profileId == profileUid }?.originalContext, ultraTeam = ultraTeam)
    }

    private suspend fun submit(
        chatId: Int,
        profileUid: String,
        repository: String,
        base: String,
        branch: String,
        objective: String,
        commandId: String,
        userMessageId: Int?,
        assistantMessageId: Int?,
        runId: String?,
        taskScope: String,
        selectedModel: String?,
        options: GatewayEngineeringSettings,
        savedBinding: GatewayConversationRecord? = null,
        sourceBranch: String? = null,
        sourceSha: String? = null,
        admissionAllowed: () -> Boolean = { true },
        originalContext: GitHubConversationContext? = null,
        draftRepair: GitHubDraftRepair? = null,
        ultraTeam: Boolean = false
    ): GatewayEngineeringBinding = submissionLock.withLock {
        conversations.requireUnprotectedConversation(chatId)
        require(objective.isNotBlank() && objective.length <= 16000 && taskScope in setOf("read", "plan", "implement"))
        // Only an explicit verification contract can permit a no-commit request;
        // untyped implementation still stops before capability or binding reads.
        requireGatewayCommitPermission(objective, taskScope, options.acceptance)
        require(taskScope != "implement" || branch != base || sourceBranch == branch && sourceSha?.matches(Regex("(?:[a-fA-F0-9]{40}|[a-fA-F0-9]{64})")) == true) { "Implementing from the base branch requires its pinned source commit so the gateway can create a separate owned working branch." }
        require(commandId.isNotBlank() && commandId.length <= 128)
        val retainedSnapshot = savedBinding?.snapshot?.let { LenientJson.decodeFromString<GatewayConversationSnapshot>(it) }
        val selectedHost = originalContext?.let { source ->
            githubConnections?.let { repository ->
                val connection = requireNotNull(repository.getConnection(source.connectionUid)) { "Restore the selected GitHub connection before submitting work." }
                check(connection.type == "GITHUB") { "The selected repository connection changed." }
                GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity
            }
        } ?: GatewayGitHubHostPolicy.identity(retainedSnapshot?.githubHost)
        check(retainedSnapshot == null || GatewayGitHubHostPolicy.identity(retainedSnapshot.githubHost) == selectedHost) {
            "This saved conversation retains its original GitHub host. Start a separate conversation to change it."
        }
        val retainedCommands = store.bindings(includeUpdates = false).filter { it.request.requestId == commandId }
        check(retainedCommands.size <= 1) { "GATEWAY_COMMAND_OWNERSHIP_AMBIGUOUS: Reconcile the saved command before submitting another turn." }
        retainedCommands.singleOrNull()?.let { existing ->
            // The Gateway transport profile is not the selected inference profile.
            // A duplicate command cannot adopt a different model/profile authority.
            val retainedProfile = existing.request.profileId ?: existing.executionSelection?.profileUid
            check(retainedProfile == profileUid && (existing.executionSelection == null || existing.executionSelection.profileUid == profileUid)) {
                "GATEWAY_COMMAND_PROFILE_MISMATCH: Reconnect to the original saved execution profile."
            }
            check(GatewayGitHubHostPolicy.identity(existing.request.githubHost) == selectedHost) { "This command retains its original GitHub host." }
            check(existing.request.draftRepair == draftRepair) { "This command belongs to a different repair target." }
            check(existing.chatId == chatId && existing.request.objective == objective && existing.request.taskScope == taskScope && existing.request.repository == repository && existing.request.base == base && existing.request.branch == branch && existing.localUserMessageId == userMessageId && existing.localAssistantMessageId == assistantMessageId && existing.localRunId == runId && (selectedModel == null || existing.request.model == selectedModel)) { "This command already belongs to a different saved turn." }
            return@withLock reconnect(commandId, admissionAllowed)
        }
        requireNoUnconfirmedAdmission(chatId, profileUid, commandId)
        if (!admissionAllowed()) throw GatewayEngineeringRequestRejected(403, "Remote tool permission changed before gateway admission. The draft was not submitted.")
        val storedProfile = settings.fetchPlatformV2s().single { it.uid == profileUid && it.enabled }
        val featuresAtAdmission = settings.getFeatureSettings()
        val profile = storedProfile.copy(model = selectedModel ?: storedProfile.model, reasoning = featuresAtAdmission.conversationReasoning[chatId] ?: storedProfile.reasoning)
        require(profile.model.isNotBlank())
        require(GitHubAutonomousEngineeringPolicy.supportsSavedJobs(profile)) { "Autonomous jobs require a local Llama or Ollama engineering profile. Remote profiles cannot start them." }
        val gateway = if (savedBinding == null) {
            settings.engineeringGateway(profile.uid)
        } else {
            settings.fetchPlatformV2s().singleOrNull { it.uid == savedBinding.connectionProfileUid && it.enabled && it.apiUrl.trimEnd('/') == savedBinding.endpoint }
                ?: error("Restore the original gateway connection before replying to this saved conversation.")
        }
        val frozenConfig = gateway.engineeringConfig()
        val retainedConfig = savedBinding?.let { frozenConfig.withGatewayIdentity(GatewayScopeIdentity(gatewayId = it.gatewayId, principalId = it.principalId)) } ?: frozenConfig
        val capability = client.capabilities(retainedConfig, forceRefresh = true)
        if (runId != null) check(capability.supportsDurableChat) { "This gateway does not support durable chat admission. Update it before sending this saved turn." }
        capability.requireJobReadiness()
        val githubHost = capability.requireGitHubHost(selectedHost)
        capability.requireAcceptanceProtocol(options.acceptance)
        val principal = requireNotNull(capability.principalId)
        val identity = if (capability.conversationSync) history.identity(retainedConfig) else null
        check(identity == null || identity.principalId == principal) { "The authenticated gateway account changed before binding admission." }
        if (savedBinding != null) check(savedBinding.principalId == principal && savedBinding.gatewayId == identity?.gatewayId) { "The original gateway or account changed. The saved conversation was retained." }
        val admissionConfig = identity?.let { retainedConfig.withGatewayIdentity(it) } ?: retainedConfig
        val savedSnapshot = retainedSnapshot
        val connection = profile.providerConnectionUid?.let { settings.getProviderConnection(it) }
        val originalExecution = savedSnapshot?.executionBinding
        val privacyScope = originalExecution?.get("privacy_scope")?.jsonPrimitive?.content ?: "$principal/chat/$chatId/repository/$repository"
        val llamaPolicy = featuresAtAdmission.gatewayLlamaPolicy(profile, chatId)
        val selection = featuresAtAdmission.engineeringSelection(profile, connection, privacyScope, llamaPolicy, originalExecution)
        capability.requireExecutionSupport(selection)
        val originalAdmission = originalExecution?.let { GatewayExecutionAdmission(it, JsonObject(emptyMap())) }
        prepareSubmissionModel(
            chatId, storedProfile, profile, gateway, featuresAtAdmission, frozenConfig,
            admissionConfig, capability, selection, originalAdmission, admissionAllowed
        )
        val policy = validateSubmissionPolicy(
            chatId, profileUid, storedProfile, profile, gateway, featuresAtAdmission,
            savedBinding, savedSnapshot, capability
        )
        val (preferences, batchMode, contextVariant, selectedPolicy) = policy
        val budgetSelection = options.resolveBudget(capability, preferences.engineeringMode, objective, featuresAtAdmission.tokenBudget.totalRunTokens)
        val admission = completeSubmissionAdmission(
            chatId,
            llamaPolicy,
            profile,
            gateway,
            frozenConfig,
            admissionConfig,
            selection,
            originalAdmission,
            savedBinding
        )
        val remote = savedBinding ?: if (capability.supportsDurableChat) conversations.savedConversation(chatId, gateway.uid, gateway.apiUrl.trimEnd('/'), principal, profile.uid) else null
        val binding = GatewayEngineeringBinding(
            gateway.uid,
            gateway.apiUrl.trimEnd('/'),
            GatewayEngineeringRequest(
                repository = repository, branch = branch, base = base, objective = objective, githubHost = githubHost,
                model = profile.model, durationHours = budgetSelection.effectiveDurationHours, repairAttempts = options.repairAttempts,
                chatId = chatId, requestId = commandId, acceptance = options.acceptance, profileId = profile.uid,
                memoryMode = preferences.engineeringMemory, executionBindingId = admission.bindingId, taskScope = taskScope,
                clientConversationId = if (capability.supportsDurableChat) conversations.clientConversationId(chatId) else null, conversationId = remote?.conversationId,
                expectedRevision = remote?.revision?.takeIf { it >= 0 }, sourceBranch = sourceBranch, sourceSha = sourceSha,
                executionBudget = budgetSelection.effectiveBudget, draftRepair = draftRepair, samplingPolicy = preferences.sampling,
                engineeringTeamProtocol = GitHubTeamProtocol.negotiate(ultraTeam, featuresAtAdmission.ultraIntelligenceEnabled, capability.engineeringTeamProtocol),
                executionMode = batchMode.takeUnless { it == "standard" },
                batchPolicyVersion = 1.takeIf { batchMode == "full" },
                contextVariant = contextVariant,
                nextActionPolicy = selectedPolicy.takeIf { capability.nextActionPolicyProtocol == 1 }
            ).let { request ->
                if (capability.admissionPreflightProtocol == 1) {
                    val preflight = client.preflight(identity?.let { frozenConfig.withGatewayIdentity(it) } ?: frozenConfig, request)
                    request.withPreflight(preflight)
                } else {
                    check(taskScope != "implement" || request.acceptance.isNotEmpty()) { "Update the gateway to version 16 or configure explicit acceptance requirements before implementation. No job was submitted." }
                    request
                }
            }.also { request ->
                capability.requireAcceptanceProtocol(request.acceptance)
                requireGatewayCommitPermission(objective, taskScope, request.acceptance)
            },
            principalId = principal,
            executionSelection = selection,
            executionAdmission = admission,
            localUserMessageId = userMessageId,
            localAssistantMessageId = assistantMessageId,
            localRunId = runId,
            gatewayId = identity?.gatewayId,
            originalContext = originalContext,
            budgetSelection = budgetSelection
        )
        if (originalContext != null && githubConnections != null) {
            val currentConnection = githubConnections.getConnection(originalContext.connectionUid)
            check(currentConnection?.type == "GITHUB" && GitHubApiOrigins.fromEndpoint(currentConnection.endpointUrl).hostIdentity == selectedHost) {
                "The selected GitHub host changed during admission. Restore the original connection before submitting work."
            }
        }
        GitHubPublicationGate.register(selectedHost, binding.request.repository) {
            store.add(binding)
        }
        settings.mutateFeatureSettings { it.copy(githubEngineeringSettings = options.copy(acceptance = emptyList())) }
        schedule()
        reconnect(commandId, admissionAllowed)
    }

    // These phases run under the caller's submissionLock. They deliberately
    // preserve the original observation order and do not re-read saved authority.
    private suspend fun prepareSubmissionModel(
        chatId: Int,
        storedProfile: PlatformV2,
        profile: PlatformV2,
        gateway: PlatformV2,
        featuresAtAdmission: AppFeatureSettings,
        frozenConfig: ProviderRequestConfig,
        admissionConfig: ProviderRequestConfig,
        capability: GatewayEngineeringCapabilities,
        selection: GatewayExecutionSelection,
        originalAdmission: GatewayExecutionAdmission?,
        admissionAllowed: () -> Boolean
    ) {
        if (originalAdmission != null) {
            try {
                validateOriginalBinding(admissionConfig, selection, originalAdmission)
            } catch (rejected: GatewayExecutionRejected) {
                // The host checks the retained backend before observing readiness.
                // Only these typed observations permit waking that exact binding.
                if (rejected.code !in setOf("EXECUTION_MODEL_NOT_LOADED", "EXECUTION_MODEL_LOADING") ||
                    rejected.retryable != true ||
                    rejected.httpStatus !in setOf(409, 503) ||
                    rejected.inferenceAttempted == true
                ) {
                    throw rejected
                }
            }
        }
        check(settings.fetchPlatformV2s().singleOrNull { it.uid == gateway.uid && it.enabled }?.engineeringConfig() == frozenConfig) { "The gateway configuration changed before model preparation." }
        if (!admissionAllowed()) throw GatewayEngineeringRequestRejected(403, "Remote tool permission changed before model preparation. The draft was not submitted.")
        val reasoningMode = featuresAtAdmission.gatewayLlamaPolicy(profile, chatId)?.mode
            ?: ReasoningPolicy.preference(storedProfile.reasoning, featuresAtAdmission.llamaReasoningModes[profile.uid], featuresAtAdmission.conversationReasoning[chatId])
        // The inference profile supplies the model; the verified engineering Gateway owns the load.
        val preparationProfile = gateway.copy(model = profile.model, compatibleType = profile.compatibleType)
        val prepared = modelPreparation.prepareSelected(preparationProfile, reasoningMode, forceRefresh = true)
        prepared?.let {
            dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.admission(
                profileUid = preparationProfile.uid,
                modelId = preparationProfile.model,
                serverBuild = capability.serverBuild,
                gatewayVersion = capability.gatewayVersion,
                protocolVersion = capability.protocolVersion,
                stage = "model_preparation",
                ready = it.phase == GatewayModelPreparationPhase.READY && it.observation?.permitsRequest == true,
                failureCode = it.failureCode,
                reasonCode = it.observation?.safeReasonCode,
                operationId = it.operationId
            )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
            if (it.phase != GatewayModelPreparationPhase.READY || it.observation?.permitsRequest != true) {
                throw dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationException(it)
            }
        }
        if (!admissionAllowed()) throw GatewayEngineeringRequestRejected(403, "Remote tool permission changed during model preparation. The draft was not submitted.")
    }

    private data class SubmissionPolicy(
        val preferences: GitHubChatProfileOverride,
        val batchMode: String,
        val contextVariant: GitHubContextVariant,
        val selectedPolicy: GitHubNextActionMode
    )

    private suspend fun validateSubmissionPolicy(
        chatId: Int,
        profileUid: String,
        storedProfile: PlatformV2,
        profile: PlatformV2,
        gateway: PlatformV2,
        featuresAtAdmission: AppFeatureSettings,
        savedBinding: GatewayConversationRecord?,
        savedSnapshot: GatewayConversationSnapshot?,
        capability: GatewayEngineeringCapabilities
    ): SubmissionPolicy {
        val afterPreparation = settings.fetchPlatformV2s().singleOrNull { it.uid == profileUid && it.enabled }
        val currentFeatures = settings.getFeatureSettings()
        check(afterPreparation != null && ConfiguredDispatchAuthority.profileRevision(afterPreparation) == ConfiguredDispatchAuthority.profileRevision(storedProfile) && currentFeatures.llamaReasoningModes[profile.uid] == featuresAtAdmission.llamaReasoningModes[profile.uid] && currentFeatures.conversationReasoning[chatId] == featuresAtAdmission.conversationReasoning[chatId]) { "The selected model or reasoning setting changed during preparation. Review the retained draft before sending it." }
        check(currentFeatures.localOnlyGatewayProfiles[profileUid] == featuresAtAdmission.localOnlyGatewayProfiles[profileUid]) { "The local-only setting changed during preparation. Review the draft before sending." }
        check(currentFeatures.gatewayLlamaPolicy(profile, chatId) == featuresAtAdmission.gatewayLlamaPolicy(profile, chatId)) { "The llama.cpp reasoning controls changed during preparation. Review the draft before sending." }
        check(savedBinding != null || currentFeatures.githubProfileOverrides[profile.uid]?.engineeringGatewayProfileUid == gateway.uid) { "The engineering gateway changed during model preparation." }
        val preferences = currentFeatures.githubProfileOverrides[profile.uid] ?: GitHubChatProfileOverride.newProfile
        if (savedBinding == null) {
            val accepted = featuresAtAdmission.githubProfileOverrides[profile.uid] ?: GitHubChatProfileOverride.newProfile
            check(
                GitHubIntelligencePlan.sameGatewayInputs(accepted, preferences) &&
                    featuresAtAdmission.tokenBudget.totalRunTokens == currentFeatures.tokenBudget.totalRunTokens
            ) { "The engineering settings changed during model preparation. Review the retained draft before sending it." }
        }
        val batchMode = if (savedSnapshot != null) savedSnapshot.executionMode ?: "standard" else preferences.executionBatchMode
        val contextVariant = if (savedSnapshot != null) savedSnapshot.contextVariant ?: GitHubContextVariant.TASK else preferences.contextVariant
        val selectedPolicy = if (savedSnapshot != null) savedSnapshot.nextActionPolicy ?: GitHubNextActionMode.LEGACY else preferences.nextActionPolicy
        check(batchMode in setOf("standard", "smart", "full")) { "Choose a supported Gateway execution mode." }
        check(
            batchMode == "standard" ||
                capability.executionBatch?.let {
                    it.protocolVersion == 1 && batchMode in it.modes && (batchMode != "full" || it.fullEnabled)
                } == true
        ) { "This Windows Gateway has not enabled $batchMode batching. Choose Standard or configure the execution mode on the host." }
        check(capability.samplingPolicyProtocol == 1) { "Update the desktop Gateway to support per-stage creativity before starting a new saved job. Existing saved jobs remain resumable." }
        return SubmissionPolicy(preferences, batchMode, contextVariant, selectedPolicy)
    }

    private suspend fun completeSubmissionAdmission(
        chatId: Int,
        llamaPolicy: GatewayLlamaPolicy?,
        profile: PlatformV2,
        gateway: PlatformV2,
        frozenConfig: ProviderRequestConfig,
        admissionConfig: ProviderRequestConfig,
        selection: GatewayExecutionSelection,
        originalAdmission: GatewayExecutionAdmission?,
        savedBinding: GatewayConversationRecord?
    ): GatewayExecutionAdmission {
        check(settings.fetchPlatformV2s().singleOrNull { it.uid == gateway.uid && it.enabled }?.engineeringConfig() == frozenConfig) { "The gateway configuration changed before binding admission." }
        val admission = if (originalAdmission == null) {
            client.prepareBinding(admissionConfig, selection, llamaPolicy?.controls?.budgetMessage)
        } else {
            validateOriginalBinding(admissionConfig, selection, originalAdmission)
        }
        val current = settings.fetchPlatformV2s().singleOrNull { it.uid == profile.uid && it.enabled }
            ?: error("The selected profile was disabled during admission.")
        val features = settings.getFeatureSettings()
        val currentSelection = features.engineeringSelection(
            current.copy(model = profile.model, reasoning = profile.reasoning),
            current.providerConnectionUid?.let { settings.getProviderConnection(it) },
            selection.privacyScope,
            features.gatewayLlamaPolicy(current, chatId),
            originalAdmission?.binding
        )
        check(currentSelection == selection) { "The selected profile changed during admission. Review it before starting." }
        val currentGateway = if (savedBinding == null) settings.engineeringGateway(profile.uid) else settings.fetchPlatformV2s().singleOrNull { it.uid == gateway.uid && it.enabled }
        check(currentGateway?.engineeringConfig() == frozenConfig) { "The engineering gateway changed during admission." }
        return admission
    }

    private suspend fun validateOriginalBinding(config: ProviderRequestConfig, selection: GatewayExecutionSelection, original: GatewayExecutionAdmission): GatewayExecutionAdmission {
        original.verifySelection(selection)
        return client.bindingCapabilities(config, selection, original.bindingId).also {
            check(it.binding == original.binding) { "The original saved execution binding changed. Restore its configured backend before continuing." }
        }
    }

    suspend fun schedule() {
        try {
            restoreObserver()
        } finally {
            // A newly accepted job can appear without a network or process change.
            // This only wakes GET-based observation of its retained identity.
            mutableObservationRequests.update { it + 1 }
        }
    }

    internal suspend fun restoreObserver() = scheduling.withLock {
        // A missing/cancelled observer is not evidence that server execution
        // ended. Conversely, cancelled jobs do not justify recreating it.
        if (observationCandidates().isEmpty()) return@withLock
        val manager = WorkManager.getInstance(context)
        val current = manager.getWorkInfosForUniqueWorkFlow(OBSERVER_WORK_NAME).first()
        if (current.any { !it.state.isFinished }) return@withLock
        manager.enqueueUniquePeriodicWork(
            OBSERVER_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<GatewayEngineeringSyncWorker>(15, TimeUnit.MINUTES)
                .setInputData(workDataOf(OBSERVER_GENERATION_KEY to UUID.randomUUID().toString()))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        )
    }

    suspend fun reconnect(requestId: String, admissionAllowed: () -> Boolean = { true }): GatewayEngineeringBinding = poll(requestId, allowCreate = true, maxPages = 4, admissionAllowed = admissionAllowed).also { schedule() }

    /** Explicit readback stays immediate; it never submits or resumes inference. */
    suspend fun observe(requestId: String): GatewayEngineeringBinding =
        try {
            withControlObservation(
                access.control(requestId) {
                    pollBound(requestId, allowCreate = false, maxPages = 2, admissionAllowed = { true }, automatic = false)
                }
            )
        } catch (failure: Exception) {
            controlObservations.invalidate(requestId)
            throw failure
        }

    private suspend fun poll(requestId: String, allowCreate: Boolean, maxPages: Int, admissionAllowed: () -> Boolean = { true }, automatic: Boolean = false): GatewayEngineeringBinding =
        try {
            val observed = if (allowCreate) {
                access.control(requestId) { pollBound(requestId, true, maxPages, admissionAllowed, false) }
            } else {
                access.observe(requestId) { pollBound(requestId, false, maxPages, admissionAllowed, automatic) }
                    ?: requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
                        .also { conversations.requireUnprotectedConversation(it.chatId) }
            }
            withControlObservation(observed)
        } catch (failure: Exception) {
            controlObservations.invalidate(requestId)
            throw failure
        }

    private suspend fun pollBound(requestId: String, allowCreate: Boolean, maxPages: Int, admissionAllowed: () -> Boolean, automatic: Boolean): GatewayEngineeringBinding {
        var binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        conversations.requireUnprotectedConversation(binding.chatId)
        if (automatic && !observationDecision(requestId).allowed) return binding
        val admissionState = store.admissionState(requestId)
        if (binding.job == null && admissionState?.startsWith("REJECTED:") == true) {
            if (allowCreate) throw GatewayEngineeringRequestRejected(admissionState.substringAfter(':').toIntOrNull() ?: 400, "The gateway rejected this saved command. Refresh the conversation and review a new command before submitting.")
            return binding
        }
        if (binding.job?.terminal == true && binding.syncedRevision >= requireNotNull(binding.job).revision && binding.readRouteHandoffs.lastOrNull()?.state != "PREPARED") {
            mirror(binding)
            return binding
        }
        if (!allowCreate && binding.job == null && admissionState != "PENDING" && !store.commandLookupDue(requestId)) return binding
        val config = config(binding)
        val previousPoll = polling.withLock { lastPoll[requestId] ?: Long.MIN_VALUE / 2 }
        if (System.nanoTime() / 1_000_000 - previousPoll < 2000 && automatic) return binding
        check(binding.principalId == client.principal(config, requireReady = false, forceRefresh = allowCreate)) { "The gateway account changed. Restore the original connection before reconnecting to this job." }
        if (binding.job == null) {
            val capability = client.capabilities(config)
            val identity = if (capability.conversationSync) {
                if (allowCreate) history.identity(config) else history.observeIdentity(config)
            } else {
                null
            }
            check(identity == null || identity.principalId == binding.principalId && (binding.gatewayId == null || identity.gatewayId == binding.gatewayId)) { "The original gateway installation or account changed." }
            val receipt = try {
                if (capability.conversationSync) {
                    if (allowCreate) history.command(config, requestId) else history.observeCommand(config, requestId)
                } else {
                    null
                }
            } catch (rejected: GatewayCommandRejected) {
                check(rejected.outcome.gatewayId == binding.gatewayId && rejected.outcome.principalId == binding.principalId && rejected.outcome.commandId == requestId && rejected.outcome.jobKind == "engineering") { "The command rejection belongs to a different gateway or account." }
                store.rejectAdmission(requestId, rejected.outcome)
                if (allowCreate) throw rejected
                return binding
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                store.deferCommandLookup(requestId)
                throw failure
            }
            if (receipt != null) {
                check(receipt.commandId == requestId && receipt.jobKind == "engineering" && receipt.principalId == binding.principalId && receipt.gatewayId == identity?.gatewayId && (binding.gatewayId == null || receipt.gatewayId == binding.gatewayId)) { "The saved command receipt belongs to a different gateway or account." }
                val observedSince = System.nanoTime() / 1_000_000
                val observedNetworkEpoch = LocalServiceHealth.networkEpoch
                val recovered = client.get(config, receipt.jobId, binding.syncedRevision)
                verifyReceipt(binding, recovered)
                check(recovered.conversationId == receipt.conversationId && recovered.commandId == requestId) { "The saved command conversation changed." }
                check(config(binding) == config) { "The Gateway credentials changed during the saved job observation." }
                binding = binding.copy(job = recovered.copy(updates = emptyList()))
                save(binding)
                recordControlObservation(binding, observedSince, observedNetworkEpoch)
            } else if (!allowCreate || admissionState != "PENDING") {
                // A 404 only means that this read did not find a receipt. Reconnect
                // cannot replay a command whose first POST may have been accepted.
                store.deferCommandLookup(requestId)
                polling.withLock { lastPoll[requestId] = System.nanoTime() / 1_000_000 }
                return binding
            } else {
                val selection = requireNotNull(binding.executionSelection) { "This saved request predates strict execution binding. Select a profile explicitly before starting new work." }
                val accepted = requireNotNull(binding.executionAdmission)
                accepted.verify(selection)
                capability.requireExecutionSupport(selection)
                check(binding.request.executionBindingId == accepted.bindingId)
                try {
                    client.bindingCapabilities(config, selection, accepted.bindingId)
                } catch (rejected: GatewayEngineeringRequestRejected) {
                    // A fresh readiness rejection cannot prove that a previously
                    // dispatched command was rejected. Preserve its receipt fence.
                    throw rejected.withCommandOutcomeUnknown(store.admissionState(requestId) != "PENDING")
                }
                val current = settings.fetchPlatformV2s().singleOrNull { it.uid == binding.request.profileId && it.enabled }
                val features = settings.getFeatureSettings()
                val teamAllowed = GitHubTeamProtocol.permits(binding.request.engineeringTeamProtocol, features.ultraIntelligenceEnabled, capability.engineeringTeamProtocol)
                if (!teamAllowed || !admissionAllowed() || current == null || current.disableAllTools || current.disableRemoteTools || features.githubProfileOverrides[current.uid]?.githubTools != true) {
                    val uncertain = store.admissionState(requestId) != "PENDING"
                    if (!uncertain) store.markAdmission(requestId, "REJECTED:403")
                    val reason = if (teamAllowed) {
                        "Remote GitHub tool permission changed before gateway dispatch. The saved command was not sent."
                    } else {
                        "Ultra or Gateway team support changed. Review the saved command before sending again."
                    }
                    throw GatewayEngineeringRequestRejected(403, reason, commandOutcomeUnknown = uncertain)
                }
                try {
                    conversations.requireSavedSelection(binding)
                    check(config(binding) == config) { "The gateway credentials changed before submission." }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val uncertain = store.admissionState(requestId) != "PENDING"
                    if (!uncertain) store.markAdmission(requestId, "REJECTED:403")
                    throw GatewayEngineeringRequestRejected(403, failure.message.orEmpty(), commandOutcomeUnknown = uncertain)
                }
                val verifiedConfig = identity?.let { config.withGatewayIdentity(it) } ?: config
                // Persist dispatch intent; a later rejected retry cannot erase an earlier uncertain attempt.
                val attemptedBefore = store.admissionState(requestId) != "PENDING"
                store.markAdmission(requestId, "DISPATCHING")
                val job = try {
                    if (!admissionAllowed()) throw GatewayEngineeringRequestRejected(403, "Remote tool permission changed before dispatch. The saved command was not sent.")
                    conversations.requireUnprotectedConversation(binding.chatId)
                    client.create(verifiedConfig, binding.request)
                } catch (rejected: GatewayEngineeringRequestRejected) {
                    store.markAdmission(requestId, if (attemptedBefore || rejected.commandOutcomeUnknown) "OUTCOME_UNKNOWN" else "REJECTED:${rejected.httpStatus}")
                    throw rejected.withCommandOutcomeUnknown(attemptedBefore)
                } catch (failure: Exception) {
                    withContext(NonCancellable) {
                        store.markAdmission(requestId, "OUTCOME_UNKNOWN")
                        store.deferCommandLookup(requestId)
                    }
                    throw failure
                }
                verifyReceipt(binding, job)
                binding = binding.copy(job = job)
                save(binding)
            }
        }
        GatewayObservationPages.read(maxPages, if (automatic) ({ observationDecision(requestId) }) else null) {
            val observedSince = System.nanoTime() / 1_000_000
            val observedNetworkEpoch = LocalServiceHealth.networkEpoch
            val snapshot = client.get(config, requireNotNull(binding.job).id, binding.syncedRevision)
            check(snapshot.id == binding.job?.id) { "Engineering job identity changed." }
            verifyReceipt(binding, snapshot)
            // Retain only an already-observed wait. This read never dispatches
            // inference or repeats a command, and the cache enforces privacy.
            dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.engineeringWait(
                snapshot,
                binding.request.profileId,
                binding.request.model
            )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
            if (binding.request.executionBindingId != null) {
                check(snapshot.executionBindingId == binding.request.executionBindingId && snapshot.executionBinding == binding.executionAdmission?.binding) { "The retained execution identity changed." }
            }
            check(snapshot.revision >= (binding.job?.revision ?: -1)) { "Gateway returned stale engineering state." }
            val cursor = snapshot.nextRevision ?: snapshot.revision
            check(cursor in binding.syncedRevision..snapshot.revision && (!snapshot.hasMoreUpdates || cursor > binding.syncedRevision)) { "Engineering update cursor did not advance." }
            // Events already committed to Room are not hydrated for a network
            // observation. Persist only this bounded page before advancing.
            val updates = snapshot.updates.distinctBy { it.revision }.sortedBy { it.revision }
            check(config(binding) == config) { "The Gateway credentials changed during the saved job observation." }
            binding = binding.copy(job = snapshot.copy(updates = emptyList()), updates = updates, syncedRevision = cursor).withObservedReadRoute()
            save(binding)
            recordControlObservation(binding, observedSince, observedNetworkEpoch)
            binding = binding.copy(updates = emptyList())
            snapshot.hasMoreUpdates
        }
        polling.withLock { lastPoll[requestId] = System.nanoTime() / 1_000_000 }
        val job = requireNotNull(binding.job)
        if (job.revision > binding.notifiedRevision && job.state in setOf("MERGE_READY", "NEEDS_INPUT", "COMPLETED")) {
            val title = when (job.state) {
                "MERGE_READY" -> "Review pull request merge"
                "NEEDS_INPUT" -> "Input needed to continue"
                else -> "GitHub job complete"
            }
            val action = if (job.state == "COMPLETED") "Open job" else "Review job"
            notifications.prompt(job.id, binding.chatId, 0, "${job.repository} · ${job.message}", title, action)
            binding = binding.copy(notifiedRevision = job.revision)
            save(binding)
        }
        mirror(binding)
        return binding
    }

    private fun verifyReceipt(binding: GatewayEngineeringBinding, job: GatewayEngineeringJob) {
        check(GatewayGitHubHostPolicy.identity(job.githubHost) == GatewayGitHubHostPolicy.identity(binding.request.githubHost)) { "The engineering receipt belongs to a different GitHub host." }
        check(job.id.matches(Regex("eng_[a-f0-9]{32}")) && job.repository == binding.request.repository && gatewayWorkingBranchMatches(binding.request, job.branch, job.sourceBranch, job.sourceSha, job.workingBranch) && job.chatId == binding.request.chatId && job.executionBindingId == binding.request.executionBindingId && job.executionBinding == binding.executionAdmission?.binding) { "Engineering receipt does not match the saved request. Its original identity was retained." }
        check((job.sourceBranch == null || binding.request.sourceBranch == null || job.sourceBranch == binding.request.sourceBranch) && (job.sourceSha == null || binding.request.sourceSha == null || job.sourceSha == binding.request.sourceSha) && (job.base == null || job.base == binding.request.base)) { "The gateway changed the original source or base of this conversation." }
        check((job.commandId == null || job.commandId == binding.request.requestId) && (job.taskScope == null || job.taskScope == binding.request.taskScope) && (job.principalId == null || job.principalId == binding.principalId) && (job.gatewayId == null || binding.gatewayId == null || job.gatewayId == binding.gatewayId)) { "The gateway changed the accepted task or account scope." }
    }

    private suspend fun mirror(binding: GatewayEngineeringBinding) {
        try {
            conversations.recordEngineering(binding)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The retained job and transcript cursor allow the next read-only observer to retry.
        }
    }

    private suspend fun observationCandidates(): List<GatewayEngineeringBinding> = store.bindings(includeUpdates = false).filter {
        store.admissionState(it.request.requestId)?.startsWith("REJECTED:") != true &&
            (it.job == null || it.job.terminal != true || it.syncedRevision < it.job.revision || conversations.needsEngineeringRefresh(it))
    }

    /** All automatic recovery shares this read-only slice; explicit controls keep their own admission. */
    internal suspend fun observePassive(): GatewayObservationPolicy.Observation =
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.whileForegroundIdle { passiveObserver.synchronize() }
            ?: GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.FOREGROUND_ACTIVE)

    /** Visible automatic polling shares resource budgets and ownership with background recovery. */
    internal suspend fun observeVisible(chatId: Int, conversation: Boolean = false, followUp: suspend () -> Unit): GatewayObservationPolicy.Observation = withContext(Dispatchers.IO) {
        val bindings = bindingHeaders(chatId)
        visibleCadence.observe(chatId, bindings.any { GatewayObservationPolicy.isActiveState(it.job?.state, it.job?.controlSnapshot()?.acceptedOwner == true, it.job?.controls?.status) }, conversation) {
            dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.whileForegroundIdle {
                passiveObserver.synchronize(pending = { bindings.map { it.request.requestId } }, followUp = followUp)
            } ?: GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.FOREGROUND_ACTIVE)
        }
    }

    suspend fun syncAll(): Boolean = observePassive().observed

    suspend fun refreshChat(chatId: Int, automatic: Boolean = false) {
        if (automatic) {
            val result = observeVisible(chatId, conversation = true) { conversations.observeChat(chatId) { observationDecision() } }
            result.failure?.let { throw it }
            return
        }
        val failure = GatewayObserverPolling.observeAll(bindingHeaders(chatId).map { it.request.requestId }) { observe(it) }
        conversations.refreshChat(chatId)
        // Refresh the available transcript before reporting a saved job's failure.
        // Observation never creates or resumes that job.
        failure?.let { throw it }
    }

    /** This method is invoked by explicit UI buttons; it is never registered as an AI tool. */
    suspend fun control(requestId: String, expected: GatewayEngineeringJob, action: String) = access.control(requestId) {
        try {
            var binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
            check(binding.job?.id == expected.id && binding.job?.revision == expected.revision) { "Refresh the job before confirming." }
            check(binding.job?.pause == expected.pause && binding.job?.headSha == expected.headSha) { "The task control or source changed; refresh before confirming." }
            val config = config(binding, includeReadRoute = false)
            check(binding.principalId == client.principal(config, requireReady = action == "approve", forceRefresh = true)) { "The gateway account changed; the control request was not sent." }
            val identity = if (binding.gatewayId != null || client.capabilities(config).conversationSync) history.identity(config) else null
            check(identity == null || identity.principalId == binding.principalId && (binding.gatewayId == null || binding.gatewayId == identity.gatewayId)) { "The original gateway or account changed; the control request was not sent." }
            check(config(binding, includeReadRoute = false) == config) { "The gateway credentials changed before control." }
            val verified = identity?.let { config.withGatewayIdentity(it) } ?: config
            val selected = if (action in setOf("pause", "resume")) {
                // An expired button tap may refresh this exact target, but never adopt
                // a new phase, pause cycle, source, scope or original deadline.
                val observedSince = System.nanoTime() / 1_000_000
                val observedNetworkEpoch = LocalServiceHealth.networkEpoch
                val observed = client.get(verified, expected.id, expected.revision)
                verifyReceipt(binding, observed)
                check(GatewayEngineeringControlPolicy.sameControlTarget(expected.controlSnapshot(), observed.controlSnapshot())) { "The task changed before control. Check its current saved state." }
                check(config(binding, includeReadRoute = false) == config) { "The gateway credentials changed during the control check." }
                binding = binding.copy(job = observed.copy(updates = emptyList()))
                save(binding)
                recordControlObservation(binding, observedSince, observedNetworkEpoch)
                requireNotNull(withControlObservation(binding).job)
            } else {
                expected
            }
            val observedSince = System.nanoTime() / 1_000_000
            val observedNetworkEpoch = LocalServiceHealth.networkEpoch
            val result = client.control(verified, selected, action)
            verifyReceipt(binding, result)
            check(result.id == expected.id && result.repository == expected.repository && result.branch == expected.branch && result.revision >= expected.revision)
            binding = binding.copy(job = result.copy(updates = emptyList()))
            save(binding)
            recordControlObservation(binding, observedSince, observedNetworkEpoch)
            polling.withLock { lastPoll.remove(requestId) }
            notifications.dismiss(expected.id)
        } catch (failure: Exception) {
            controlObservations.invalidate(requestId)
            throw failure
        }
    }

    suspend fun markSeen(requestId: String) = access.control(requestId) {
        val binding = requireNotNull(store.bindingHeader(requestId)) { "The saved engineering task is unavailable." }
        save(binding.copy(seenRevision = binding.syncedRevision))
    }

    private suspend fun save(binding: GatewayEngineeringBinding) {
        store.save(binding)
    }

    private fun controlObservationKey(binding: GatewayEngineeringBinding): GatewayEngineeringControlObservations.Key? =
        binding.job?.let { job ->
            GatewayEngineeringControlObservations.Key(
                binding.request.requestId,
                binding.principalId,
                binding.gatewayId,
                binding.endpoint,
                binding.profileUid,
                job.controlSnapshot()
            )
        }

    private fun recordControlObservation(binding: GatewayEngineeringBinding, sampledAt: Long, networkEpoch: Long) {
        controlObservationKey(binding)?.let { controlObservations.record(it, networkEpoch, sampledAt) }
    }

    private fun withControlObservation(binding: GatewayEngineeringBinding): GatewayEngineeringBinding {
        val key = controlObservationKey(binding) ?: return binding
        return binding.copy(job = requireNotNull(binding.job).copy(controlObservation = controlObservations.read(key)))
    }

    private fun observationDecision(requestId: String? = null): GatewayObservationPolicy.Decision {
        val decision = observationConditions.observe()
        if (decision.reason in setOf(GatewayObservationPolicy.Reason.NETWORK_UNKNOWN, GatewayObservationPolicy.Reason.NETWORK_UNAVAILABLE)) {
            if (requestId == null) controlObservations.invalidateAll() else controlObservations.invalidate(requestId)
        }
        return decision
    }

    companion object {
        const val OBSERVER_WORK_NAME = "gateway-engineering-sync"
        const val OBSERVER_GENERATION_KEY = "observer_generation"
    }
}
