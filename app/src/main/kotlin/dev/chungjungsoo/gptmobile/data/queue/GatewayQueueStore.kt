package dev.chungjungsoo.gptmobile.data.queue

import androidx.room.withTransaction
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.GatewayJobRecord
import dev.chungjungsoo.gptmobile.data.database.entity.GatewaySubmissionRecord
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayCommandReceipt
import dev.chungjungsoo.gptmobile.data.github.GatewayCommandRejected
import dev.chungjungsoo.gptmobile.data.github.GatewayCommandRejection
import dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayConversationSnapshot
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringClient
import dev.chungjungsoo.gptmobile.data.github.GatewayJobClient
import dev.chungjungsoo.gptmobile.data.github.GatewayJobGroup
import dev.chungjungsoo.gptmobile.data.github.GatewayJobRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayJobSummary
import dev.chungjungsoo.gptmobile.data.github.GatewayOrdinaryReservation
import dev.chungjungsoo.gptmobile.data.github.originalRoute
import dev.chungjungsoo.gptmobile.data.github.retainGatewayCommandRejection
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult
import dev.chungjungsoo.gptmobile.data.network.gateway.matchesRequestedModel
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.researchHash
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class GatewayQueuedTurn(
    val promptId: String,
    val accepted: PendingPromptPayload,
    /** Exact accepted history, including receipts; later chat edits cannot change a restart. */
    val history: List<MessageV2>
)

/**
 * The row is a global lease, independent of a screen, process or coroutine mutex. Its
 * creation and transfer of queued input into a run share one Room transaction. Remote
 * admission rows remain separate: a locally cancelled run cannot erase an unknown job.
 */
@Singleton
class GatewayQueueStore @Inject constructor(
    private val database: ChatDatabaseV2,
    private val settings: SettingRepository,
    private val conversations: GatewayConversationRepository,
    private val jobs: GatewayJobRepository,
    private val client: GatewayJobClient,
    private val gateway: GatewayAPI,
    private val engineering: GatewayEngineeringClient
) {
    private val dao get() = database.gatewayJobDao()
    private val json = Json { ignoreUnknownKeys = true }
    internal val active = dao.observeQueuedDispatches()

    internal fun turn(lease: GatewaySubmissionRecord): GatewayQueuedTurn = json.decodeFromString(lease.payload)

    /** Verify the authenticated owner before model preparation or request dispatch. */
    internal suspend fun verifyDestination(selection: GatewayQueuedSelection) {
        // Older saved selections have no pinned identity. Their normal admission
        // still authenticates the destination and binds its scope to the receipt.
        if (selection.gatewayId == null && selection.principalId == null && selection.instanceId == null) return
        val route = jobs.originalRoute(selection.profileUid, selection.endpoint, selection.gatewayId, selection.principalId)
        val identity = client.identity(route.config)
        check(
            (selection.gatewayId == null || selection.gatewayId == identity.gatewayId) &&
                (selection.principalId == null || selection.principalId == identity.principalId) &&
                (selection.gatewayId != null || selection.instanceId == null || selection.instanceId == identity.instanceId)
        ) {
            "The original Gateway installation or account changed. Your message remains saved."
        }
    }

    internal suspend fun pendingClientHandoff(chatId: Int, profileUid: String, endpoint: String, model: String) = conversations.pendingClientHandoff(chatId, profileUid, endpoint, model)

    internal suspend fun handoffSettled(binding: dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding): Boolean = conversations.handoffSettled(binding)

    private var lastCaptureNanos: Long? = null
    private var lastCaptureBlocker: String? = null
    private val catalogRefreshAt = mutableMapOf<String, Long>()

    /** Share a catalog projection with Jobs; a failed read cannot qualify or release a command. */
    internal suspend fun refreshQueueObservation(lease: GatewaySubmissionRecord) {
        if (lease.runId?.let { database.agentRunDao().getById(it)?.gatewayJobId } == null || problem(lease) != null) return
        val key = "${lease.connectionProfileUid}|${lease.endpoint}"
        val now = android.os.SystemClock.elapsedRealtime()
        if (catalogRefreshAt[key]?.let { now - it in 0 until 10_000 } == true) return
        if (catalogRefreshAt.size > 128) catalogRefreshAt.clear()
        catalogRefreshAt[key] = now
        try {
            jobs.refresh(lease.connectionProfileUid, useEngineeringGateway = false)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Cached rank expires independently. A lost read is never proof
            // that the original mutation failed or may be replayed.
        }
    }

    internal suspend fun captureBlocker(blocker: String) {
        if (!dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.enabled) return
        val now = System.nanoTime()
        if (lastCaptureBlocker == blocker && lastCaptureNanos?.let { now - it in 0 until 10_000_000_000L } == true) return
        lastCaptureNanos = now
        lastCaptureBlocker = blocker
        try {
            dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.queue(
                blocker,
                dao.queuedDispatches().size,
                dao.queuedDeliveries().size,
                dao.unsettledSubmissions().size,
                dao.legacyUnsettledRuns().size,
                dao.cachedJobs().count { json.decodeFromString<GatewayJobSummary>(it.snapshot).group != GatewayJobGroup.RECENT }
            )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional diagnostic capture cannot pause or otherwise change a saved turn.
        }
    }

    internal suspend fun persist(
        prompt: PendingPrompt,
        history: List<MessageV2>,
        request: PersistAgentTurnRequest
    ): PersistAgentTurnResult? {
        val accepted = prompt.details()
        val selected = requireNotNull(accepted.gateway)
        require(request.chatRoom.conversationMode == ConversationMode.GATEWAY && !request.chatRoom.isTemporary)
        require(request.runs.size == 1 && request.runs.single().let { it.profileUid == selected.profileUid && it.modelSnapshot == selected.model })
        require(accepted.profileUids == listOf(selected.profileUid) && accepted.models[selected.profileUid] == selected.model && accepted.tools.combined == null)
        val encoded = json.encodeToString(GatewayQueuedTurn(prompt.id, accepted, history))
        return database.withTransaction {
            if (dao.queuedDispatches().isNotEmpty() || dao.queuedDeliveries(prompt.chatId).isNotEmpty() || hasPendingWork(prompt.chatId)) return@withTransaction null
            val result = database.agentPersistenceDao().persistAgentTurn(request)
            val run = result.runs.single()
            val lease = GatewaySubmissionRecord(
                commandId = "local-queue:${prompt.id}",
                chatId = result.chatRoom.id,
                userMessageId = result.userMessage.id,
                assistantMessageId = run.assistantMessageId,
                runId = run.runId,
                connectionProfileUid = selected.profileUid,
                endpoint = selected.endpoint,
                executionProfileUid = selected.profileUid,
                fingerprint = researchHash(encoded),
                payload = encoded,
                state = "LOCAL_QUEUE_ACTIVE",
                createdAtMillis = System.currentTimeMillis()
            )
            check(dao.insertSubmission(lease) != -1L) { "This Gateway prompt already owns a saved dispatch." }
            result
        }
    }

    /** Every physical attempt inherits this check, including retries initiated outside the queue. */
    internal suspend fun guard(request: AgentRunRequest, inherited: RequestAuthorizationGuard?): RequestAuthorizationGuard? {
        if (dao.localChat(request.chatId)?.conversationMode != ConversationMode.GATEWAY) return inherited
        return RequestAuthorizationGuard("gateway-queue:${request.runId}") {
            inherited?.validate?.invoke()
            val lease = dao.queuedDispatches().singleOrNull { it.runId == request.runId && it.chatId == request.chatId }
            check(lease != null) { "GATEWAY_QUEUE_REQUIRED: Send this message through its saved Gateway queue; another job may still own the gateway." }
            val selected = requireNotNull(turn(lease).accepted.gateway)
            val problem = problem(lease)
            check(problem == null) { "GATEWAY_QUEUE_CONFIGURATION_CHANGED: $problem" }
            check(request.platform.uid == selected.profileUid && request.platform.model == selected.model && request.platform.apiUrl.trimEnd('/') == selected.endpoint && request.platform.compatibleType.name == selected.providerType) {
                "GATEWAY_QUEUE_CONFIGURATION_CHANGED: The queued execution destination changed."
            }
        }
    }

    internal suspend fun problem(lease: GatewaySubmissionRecord): String? {
        if (lease.receipt == "BACKUP_RESTORED" || lease.runId?.let { database.agentRunDao().getById(it)?.terminalError } == "BACKUP_RESTORED") return "A restored Gateway job needs review of its original remote outcome."
        val selected = turn(lease).accepted.gateway ?: return "The saved Gateway selection is unavailable."
        val room = dao.localChat(lease.chatId) ?: return "The original Gateway chat was removed. Its remote outcome still needs reconciliation."
        if (room.conversationMode != ConversationMode.GATEWAY || room.isTemporary || room.activePlatform != listOf(selected.profileUid)) return "Restore the original Gateway chat participant before resuming."
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == selected.profileUid } ?: return "The original Gateway profile is unavailable."
        selected.validate(profile)?.let { return it }
        val live = settings.getFeatureSettings()
        selected.exclusiveRouteBlocker(live.gatewayExclusiveChats[lease.chatId])?.let { return it }
        if (live.conversationGateway[lease.chatId] != selected || dao.selectedModel(lease.chatId, selected.profileUid) != selected.model) return "The Gateway chat selection changed. Restore the original model and profile to resume its saved queue."
        return null
    }

    internal suspend fun resumedRequest(lease: GatewaySubmissionRecord, profile: PlatformV2): AgentRunRequest? = database.withTransaction {
        val runId = requireNotNull(lease.runId)
        val run = database.agentRunDao().getById(runId) ?: return@withTransaction null
        if (run.status !in setOf("QUEUED", "INTERRUPTED") || run.gatewayJobId != null || dao.submissionsForRun(runId).isNotEmpty()) return@withTransaction null
        // A crashed active round may contain client tools. Preserve that checkpoint for
        // explicit logical recovery; only an undispatched saved turn restarts here.
        if (run.status == "INTERRUPTED" && run.startedAt != null) return@withTransaction null
        if (run.status == "INTERRUPTED" && dao.restoreQueuedDispatch(runId, run.ownershipFence) != 1) return@withTransaction null
        val original = turn(lease)
        val user = dao.localMessage(run.userMessageId) ?: return@withTransaction null
        val assistant = dao.localMessage(run.assistantMessageId) ?: return@withTransaction null
        if (assistant.currentRunId != runId || assistant.ownershipFence != run.ownershipFence) return@withTransaction null
        val users = original.history.filter { it.platformType == null } + user
        val rows = users.map { parent -> (original.history + assistant).filter { it.platformType != null && it.linkedMessageId == parent.id } }
        AgentRunRequest(runId, run.chatId, assistant, profile.copy(model = run.modelSnapshot, reasoning = original.accepted.tools.reasoning ?: profile.reasoning), users, rows, original.accepted.tools)
    }

    /** Read-only reconciliation; absence of a command receipt is never permission to resubmit. */
    internal suspend fun remoteSettled(lease: GatewaySubmissionRecord): Boolean = settleRemoteWork(lease, forceRefresh = false) != null

    private data class RemoteSettlement(val commands: List<GatewaySubmissionRecord>, val lastAccepted: GatewayCommandReceipt?)

    private suspend fun settleRemoteWork(lease: GatewaySubmissionRecord, forceRefresh: Boolean): RemoteSettlement? {
        val runId = requireNotNull(lease.runId)
        val run = database.agentRunDao().getById(runId)
        if (!forceRefresh && (lease.receipt == "BACKUP_RESTORED" || run?.terminalError == "BACKUP_RESTORED")) return null
        if (dao.submissionsForRun(runId).any { it.state in setOf("PENDING_ORDINARY", "DISPATCHING_ORDINARY") }) {
            // Preserve the recovered acknowledgement on the original run before
            // terminal proof removes that command from the pending-admission set.
            conversations.reconcileOrdinaryAdmissions(lease.chatId, forceRefresh = forceRefresh)
        }
        val reservations = dao.submissionsForRun(runId)
        val commands = mutableListOf<GatewaySubmissionRecord>()
        val accepted = mutableListOf<GatewayCommandReceipt>()
        for (reservation in reservations) {
            if (!forceRefresh && reservation.state in setOf("RESERVED_ORDINARY", "REJECTED_NOT_DISPATCHED")) {
                if (reservation.state == "RESERVED_ORDINARY" && dao.markOrdinaryNotDispatched(reservation.commandId, runId) != 1) return null
                commands += reservation.copy(state = "REJECTED_NOT_DISPATCHED")
                continue
            }
            if (!forceRefresh && reservation.state == "SETTLED" && run?.gatewayJobId == null) {
                commands += reservation
                continue
            }
            val original = queuedAuthority(lease, reservation)
            if (!forceRefresh && verifiedRejection(reservation, original.gatewayId, original.principalId, "generation")) {
                commands += reservation
                continue
            }
            if (!forceRefresh && reservation.state == "SETTLED") {
                val retained = reservation.receipt?.let { runCatching { json.decodeFromString<GatewayCommandReceipt>(it) }.getOrNull() }
                    ?.takeIf { matchesOrdinaryReceipt(reservation, original, it) }
                if (retained != null) {
                    accepted += retained
                    commands += reservation
                    continue
                }
            }
            val route = jobs.originalRoute(reservation.connectionProfileUid, reservation.endpoint, original.gatewayId, original.principalId)
            val receipt = try {
                (if (forceRefresh) client.command(route.config, reservation.commandId) else client.observeCommand(route.config, reservation.commandId)) ?: return null
            } catch (rejected: GatewayCommandRejected) {
                commands += retainRejection(reservation, rejected.outcome, original.gatewayId, original.principalId, "generation") ?: return null
                continue
            }
            check(matchesOrdinaryReceipt(reservation, original, receipt)) { "The saved Gateway command identity changed." }
            val result = gateway.getJobResult(receipt.jobId, route.config) ?: return null
            if (!result.provesTerminal(receipt.jobId, original.model)) return null
            val acknowledged = if (forceRefresh) reservation else acknowledgeOrdinary(reservation, receipt) ?: return null
            val settled = acknowledged.copy(state = "SETTLED", receipt = json.encodeToString(receipt))
            val retained = database.withTransaction {
                if (dao.submission(reservation.commandId) != acknowledged) return@withTransaction false
                dao.saveSubmission(settled)
                true
            }
            if (!retained) return null
            commands += settled
            accepted += receipt
            markCachedTerminal(receipt, reservation, result.status)
        }
        return database.withTransaction {
            if (dao.submissionsForRun(runId) != commands) return@withTransaction null
            val jobId = database.agentRunDao().getById(runId)?.gatewayJobId
            if (jobId != null && accepted.none { it.jobId == jobId }) return@withTransaction null
            RemoteSettlement(commands, accepted.lastOrNull())
        }
    }

    // The admission observer may be backing off after a lost response. Both queue
    // and external checks must bind the original job before ending admission recovery.
    private suspend fun acknowledgeOrdinary(record: GatewaySubmissionRecord, receipt: GatewayCommandReceipt): GatewaySubmissionRecord? =
        if (record.state in setOf("PENDING_ORDINARY", "DISPATCHING_ORDINARY")) conversations.acceptOrdinaryReceipt(record, receipt) else record

    private fun matchesOrdinaryReceipt(record: GatewaySubmissionRecord, original: GatewayOrdinaryReservation, receipt: GatewayCommandReceipt): Boolean =
        receipt.schemaVersion == 1 &&
            receipt.commandId == record.commandId &&
            receipt.jobKind == "generation" &&
            receipt.gatewayId == original.gatewayId &&
            receipt.principalId == original.principalId &&
            (receipt.profileId == null || receipt.profileId == record.executionProfileUid) &&
            (receipt.model == null || receipt.model == original.model)

    internal suspend fun blocker(lease: GatewaySubmissionRecord, kind: GatewayQueueBlockerKind = GatewayQueueBlockerKind.ACTIVE_TASK): GatewayQueueBlocker {
        val run = lease.runId?.let { database.agentRunDao().getById(it) }
        return GatewayQueueBlocker(kind, lease.chatId, lease.runId, run?.gatewayJobId, lease.connectionProfileUid, dao.localChat(lease.chatId)?.title)
    }

    /** Attribute a retained fence after reconciliation; an unknown write always keeps its original owner. */
    internal suspend fun sharedBlockerIdentity(): GatewayQueueBlocker? {
        dao.unsettledSubmissions().firstOrNull()?.let { command ->
            val run = command.runId?.let { database.agentRunDao().getById(it) }
            val engineeringJob = dao.binding(command.commandId)?.let { json.decodeFromString<GatewayEngineeringBinding>(it.binding).job }
            val kind = when {
                engineeringJob?.state in setOf("NEEDS_INPUT", "MERGE_READY", "AWAITING_APPROVAL") || run?.status == "WAITING_FOR_APPROVAL" -> GatewayQueueBlockerKind.DECISION
                run?.status in setOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY") -> GatewayQueueBlockerKind.CAPACITY
                run?.status == "RUNNING" -> GatewayQueueBlockerKind.ACTIVE_TASK
                else -> GatewayQueueBlockerKind.RECONCILIATION
            }
            return blocker(command, kind).copy(jobId = run?.gatewayJobId ?: engineeringJob?.id)
        }
        dao.legacyUnsettledRuns().firstOrNull()?.let { run ->
            return GatewayQueueBlocker(GatewayQueueBlockerKind.RECONCILIATION, run.chatId, run.runId, run.gatewayJobId, run.profileUid, dao.localChat(run.chatId)?.title)
        }
        return null
    }

    /** Reuse the same qualified catalog observation that Jobs displays. No rank comes from chat counts. */
    internal suspend fun remotePresentation(lease: GatewaySubmissionRecord, connected: Boolean): GatewayQueuedChatState? {
        val run = lease.runId?.let { database.agentRunDao().getById(it) } ?: return null
        val jobId = run.gatewayJobId ?: return null
        val command = dao.submissionsForRun(run.runId).lastOrNull() ?: return null
        val authority = try {
            ordinaryAuthority(command)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        val record = dao.cachedJobs().firstOrNull {
            it.remoteJobId == jobId &&
                it.kind in setOf("generation", "ordinary") &&
                it.endpoint == lease.endpoint &&
                it.connectionProfileUid == lease.connectionProfileUid &&
                it.gatewayId == authority.gatewayId &&
                it.principalId == authority.principalId
        } ?: return null
        val summary = json.decodeFromString<GatewayJobSummary>(record.snapshot)
        if (summary.group == GatewayJobGroup.RECENT) return null
        if (connected && summary.group == GatewayJobGroup.NEEDS_ATTENTION) {
            val status = when {
                summary.cancellationRequested -> "CANCELLING"
                summary.state.equals("needs_attention", ignoreCase = true) -> summary.phase
                else -> summary.state
            }
            val owner = blocker(lease, GatewayQueueBlockerKind.RECONCILIATION)
            return waitingForSavedJob(owner, status).copy(runId = run.runId)
        }
        val state = if (summary.group == GatewayJobGroup.QUEUED) GatewayQueuedState.QUEUED else GatewayQueuedState.RUNNING
        val identity = blocker(lease, if (state == GatewayQueuedState.QUEUED) GatewayQueueBlockerKind.CAPACITY else GatewayQueueBlockerKind.ACTIVE_TASK)
        return GatewayQueuedChatState(
            if (connected) state else GatewayQueuedState.RECONCILING,
            message = if (!connected) "Connection unavailable. The original saved job will be checked without resubmitting it." else dev.chungjungsoo.gptmobile.data.github.gatewayQueueReasonLabel(summary.queueReason),
            runId = run.runId,
            position = summary.queueObservation?.takeIf { connected && state == GatewayQueuedState.QUEUED }?.position(summary.serverNow, record.observedAtMillis),
            blocker = identity
        )
    }

    private suspend fun settleExternal(record: GatewaySubmissionRecord): Boolean = database.withTransaction {
        dao.submission(record.commandId) == record && dao.markSubmissionSettled(record.commandId, record.state) == 1
    }

    // Device-owned commands retain a single lease, even across aliases and restarts.
    // Catalog rows are observations. Only a job attached to this chat can hold its next turn.
    internal suspend fun hasPendingWork(chatId: Int): Boolean =
        dao.unsettledSubmissions().isNotEmpty() ||
            dao.legacyUnsettledRuns().isNotEmpty() ||
            dao.cachedJobsForChat(chatId).any { json.decodeFromString<GatewayJobSummary>(it.snapshot).group != GatewayJobGroup.RECENT }

    internal suspend fun externalWorkBlocker(chatId: Int? = null): String? =
        sharedWorkBlocker() ?: savedJobBlocker(chatId)?.message

    internal suspend fun sharedWorkBlocker(): String? {
        val changed = "An earlier Gateway admission changed while its status was being checked."
        for (pending in dao.unsettledSubmissions()) {
            val run = pending.runId?.let { database.agentRunDao().getById(it) }
            if (run?.status in setOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY")) return "Waiting for an existing Gateway request to finish."
            if (pending.state == "RESERVED_ORDINARY") {
                if (pending.runId?.let { dao.markOrdinaryNotDispatched(pending.commandId, it) } != 1) return changed
                continue
            }
            val binding = dao.binding(pending.commandId)?.let { json.decodeFromString<GatewayEngineeringBinding>(it.binding) }
            if (binding?.job?.terminal == true) {
                if (!settleExternal(pending)) return changed
                continue
            }
            val savedOwner = if (binding == null) ordinaryAuthority(pending) else null
            val route = jobs.originalRoute(pending.connectionProfileUid, pending.endpoint, binding?.gatewayId ?: savedOwner?.gatewayId, binding?.principalId ?: savedOwner?.principalId)
            val receipt = try {
                client.observeCommand(route.config, pending.commandId)
                    ?: return "An earlier Gateway submission has no confirmed outcome. Open its saved job to reconcile it before new work starts."
            } catch (rejected: GatewayCommandRejected) {
                val original = if (binding == null) ordinaryAuthority(pending) else null
                if (retainRejection(pending, rejected.outcome, binding?.gatewayId ?: original?.gatewayId, binding?.principalId ?: original?.principalId, if (binding == null) "generation" else "engineering") == null) {
                    return changed
                }
                continue
            }
            val terminalState = if (binding != null) {
                check(receipt.commandId == pending.commandId && receipt.jobKind == "engineering" && receipt.gatewayId == binding.gatewayId && receipt.principalId == binding.principalId && receipt.profileId == binding.request.profileId && receipt.model == binding.request.model && receipt.repository == binding.request.repository && receipt.base == binding.request.base && dev.chungjungsoo.gptmobile.data.github.gatewayWorkingBranchMatches(binding.request, receipt.branch, receipt.sourceBranch, receipt.sourceSha, receipt.workingBranch)) {
                    "The original engineering job destination changed."
                }
                val job = engineering.get(route.config, receipt.jobId, 0)
                check(
                    job.id == receipt.jobId &&
                        job.gatewayId == receipt.gatewayId &&
                        (job.principalId == null || job.principalId == receipt.principalId) &&
                        (job.conversationId == null || job.conversationId == receipt.conversationId)
                ) { "The Gateway returned a different saved task. Check the original connection." }
                job.state.takeIf { job.terminal }
            } else {
                val original = ordinaryAuthority(pending)
                check(matchesOrdinaryReceipt(pending, original, receipt)) { "The original Gateway command identity changed." }
                gateway.getJobResult(receipt.jobId, route.config)?.takeIf { it.provesTerminal(receipt.jobId, original.model) }?.status
            }
            if (terminalState == null) return "Your message is queued while the Gateway checks the previous task."
            val acknowledged = if (binding != null) pending else acknowledgeOrdinary(pending, receipt) ?: return changed
            if (!settleExternal(acknowledged)) return changed
            markCachedTerminal(receipt, pending, terminalState)
        }
        // Legacy runs have no principal. Let scoped history verify its own cached rows.
        for (run in dao.legacyUnsettledRuns()) {
            if (run.status in setOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY")) return "Waiting for the original Gateway generation to finish."
            val endpoint = run.gatewayBaseUrl ?: return "The original Gateway destination is unavailable. Restore that job's profile before starting new work."
            val route = jobs.originalRoute(run.profileUid, endpoint)
            val jobId = requireNotNull(run.gatewayJobId)
            val result = gateway.getJobResult(jobId, route.config)
            if (result == null || !result.provesTerminal(jobId, run.modelSnapshot)) return "Checking the original saved Gateway generation before new work starts."
            dao.insertSubmission(
                GatewaySubmissionRecord(
                    "local-terminal:${researchHash("${run.runId}|${run.gatewayJobId}")}", run.chatId, run.userMessageId, run.assistantMessageId, run.runId,
                    run.profileUid, endpoint.trimEnd('/'), run.profileUid, researchHash("${run.gatewayJobId}|${run.modelSnapshot}|${result.status}"), requireNotNull(run.gatewayJobId),
                    "LOCAL_REMOTE_TERMINAL", receipt = "VERIFIED_REMOTE_TERMINAL", createdAtMillis = System.currentTimeMillis()
                )
            )
        }
        return null
    }

    /** A null chat is a full catalog review. Dispatch always checks the specific chat. */
    internal suspend fun savedJobBlocker(chatId: Int?): GatewayQueuedChatState? {
        val records = if (chatId == null) dao.cachedJobs() else dao.cachedJobsForChat(chatId)
        for (record in records) {
            val saved = json.decodeFromString<GatewayJobSummary>(record.snapshot)
            if (saved.group == GatewayJobGroup.RECENT) continue
            val owner = GatewayQueueBlocker(
                GatewayQueueBlockerKind.RECONCILIATION,
                chatId,
                jobId = record.remoteJobId,
                connectionProfileUid = record.connectionProfileUid
            )
            if (saved.jobId != record.remoteJobId || saved.jobKind != record.kind) return waitingForSavedJob(owner, null)
            val route = jobs.originalRoute(record.connectionProfileUid, record.endpoint, record.gatewayId, record.principalId)
            val identity = client.identity(route.config)
            check(identity.gatewayId == record.gatewayId && identity.principalId == record.principalId) { "The original Gateway account changed. Check its saved jobs before starting new work." }
            val terminalState = when (record.kind) {
                "engineering" -> {
                    val job = engineering.get(route.config, record.remoteJobId, 0)
                    if (job.id != record.remoteJobId ||
                        job.gatewayId != record.gatewayId ||
                        job.principalId != null &&
                        job.principalId != record.principalId ||
                        job.conversationId != null &&
                        saved.conversationId != null &&
                        job.conversationId != saved.conversationId
                    ) {
                        return waitingForSavedJob(owner, null)
                    }
                    if (!job.terminal) return waitingForSavedJob(owner, job.state)
                    job.state
                }
                "generation", "ordinary" -> {
                    val result = gateway.getJobResult(record.remoteJobId, route.config)
                    val model = saved.model.takeIf { it.isNotBlank() }
                    if (result == null || !result.matchesJob(record.remoteJobId, model)) return waitingForSavedJob(owner, null)
                    if (!result.provesTerminal(record.remoteJobId, model)) return waitingForSavedJob(owner, result.status)
                    result.status
                }
                else -> return waitingForSavedJob(owner, null)
            }
            // A newer catalog refresh may have arrived while reading the job. Never overwrite it.
            val retained = database.withTransaction {
                if (dao.job(record.key) != record) return@withTransaction false
                dao.saveJobs(listOf(record.withTerminalState(terminalState)))
                true
            }
            if (!retained) return waitingForSavedJob(owner, null)
        }
        return null
    }

    private fun waitingForSavedJob(owner: GatewayQueueBlocker, status: String?): GatewayQueuedChatState {
        fun waiting(state: GatewayQueuedState, kind: GatewayQueueBlockerKind, message: String) =
            GatewayQueuedChatState(state, message = message, blocker = owner.copy(kind = kind))

        return when (status?.uppercase()) {
            "MERGE_READY", "AWAITING_APPROVAL", "WAITING_APPROVAL", "WAITING_FOR_APPROVAL" ->
                waiting(GatewayQueuedState.BLOCKED, GatewayQueueBlockerKind.DECISION, "Review the approval request for the previous task.")
            "NEEDS_INPUT" ->
                waiting(GatewayQueuedState.BLOCKED, GatewayQueueBlockerKind.DECISION, "Reply to the previous task to continue.")
            "WAITING_FOR_CLIENT_TOOL", "WAITING_DEVICE", "WAITING_FOR_DEVICE" ->
                waiting(GatewayQueuedState.RECONCILING, GatewayQueueBlockerKind.RECONCILIATION, "Waiting for a tool on this device to finish the previous task.")
            "CANCELLING", "CANCEL_REQUESTED" ->
                waiting(GatewayQueuedState.RECONCILING, GatewayQueueBlockerKind.RECONCILIATION, "The Gateway is stopping the previous task.")
            "QUEUED", "PENDING", "ACCEPTED", "WAITING_CAPACITY" ->
                waiting(GatewayQueuedState.QUEUED, GatewayQueueBlockerKind.CAPACITY, "Your message will send after the previous task.")
            "RUNNING", "RESUMING", "GENERATING", "STREAMING" ->
                waiting(GatewayQueuedState.QUEUED, GatewayQueueBlockerKind.ACTIVE_TASK, "Your message will send when this task finishes.")
            else ->
                waiting(GatewayQueuedState.RECONCILING, GatewayQueueBlockerKind.RECONCILIATION, "Your message is saved. Checking the previous task before sending.")
        }
    }

    private suspend fun ordinaryAuthority(record: GatewaySubmissionRecord): GatewayOrdinaryReservation =
        runCatching { json.decodeFromString<GatewayOrdinaryReservation>(record.payload) }.getOrNull()
            ?: record.conversationKey?.let { key -> dao.conversation(key) }?.let { conversation ->
                val snapshot = json.decodeFromString<GatewayConversationSnapshot>(conversation.snapshot)
                val model = record.runId?.let { database.agentRunDao().getById(it)?.modelSnapshot } ?: snapshot.model
                require(model.isNotBlank()) { "The original Gateway model is unavailable." }
                GatewayOrdinaryReservation("ordinary", model, conversation.gatewayId, conversation.principalId)
            } ?: error("The original Gateway command authority is unavailable. Open the saved job before starting new work.")

    private suspend fun queuedAuthority(lease: GatewaySubmissionRecord, record: GatewaySubmissionRecord): GatewayOrdinaryReservation {
        val selected = requireNotNull(turn(lease).accepted.gateway)
        val original = ordinaryAuthority(record)
        check(original.reservationKind == "ordinary" && original.model == selected.model && record.connectionProfileUid == selected.profileUid && record.executionProfileUid == selected.profileUid && record.endpoint == selected.endpoint) {
            "The saved Gateway command destination changed."
        }
        return original
    }

    private fun requireRejectionAuthority(record: GatewaySubmissionRecord, outcome: GatewayCommandRejection, gatewayId: String?, principalId: String?, kind: String) {
        outcome.verify(record.commandId)
        check(outcome.gatewayId == gatewayId && outcome.principalId == principalId && outcome.jobKind == kind) { "The saved Gateway command rejection belongs to another account or execution destination." }
    }

    private fun verifiedRejection(record: GatewaySubmissionRecord, gatewayId: String?, principalId: String?, kind: String): Boolean = runCatching {
        val outcome = json.decodeFromString<GatewayCommandRejection>(requireNotNull(record.receipt))
        require(record.state == "REJECTED:${outcome.httpStatus}")
        requireRejectionAuthority(record, outcome, gatewayId, principalId, kind)
    }.isSuccess

    private suspend fun retainRejection(record: GatewaySubmissionRecord, outcome: GatewayCommandRejection, gatewayId: String?, principalId: String?, kind: String): GatewaySubmissionRecord? = database.withTransaction {
        requireRejectionAuthority(record, outcome, gatewayId, principalId, kind)
        val current = dao.submission(record.commandId) ?: return@withTransaction null
        if (current.copy(state = record.state, receipt = record.receipt) != record) return@withTransaction null
        if (current.state == "REJECTED_NOT_DISPATCHED") {
            // A restored local marker may predate a dispatch on the original device.
            // Only this fresh, verified remote rejection can replace it with proof.
            dao.saveSubmission(current.copy(state = "REJECTED:${outcome.httpStatus}", receipt = json.encodeToString(outcome)))
        } else {
            retainGatewayCommandRejection(database, current, outcome)
        }
        dao.submission(record.commandId)?.takeIf { verifiedRejection(it, gatewayId, principalId, kind) }
    }

    private suspend fun notDispatched(lease: GatewaySubmissionRecord, record: GatewaySubmissionRecord): Boolean {
        if (record.state in setOf("RESERVED_ORDINARY", "REJECTED_NOT_DISPATCHED")) return true
        if (!record.state.startsWith("REJECTED:")) return false
        val original = queuedAuthority(lease, record)
        return verifiedRejection(record, original.gatewayId, original.principalId, "generation")
    }

    /** Reconciliation may replace an unknown command with a rejection; read its current proof. */
    internal suspend fun needsDelivery(lease: GatewaySubmissionRecord): Boolean = dao.submissionsForRun(requireNotNull(lease.runId)).any { !notDispatched(lease, it) }

    private fun GatewayJobResult.matchesJob(expectedId: String, model: String?): Boolean =
        jobId == expectedId && (job?.jobId ?: expectedId) == expectedId && (model == null || matchesRequestedModel(model))

    private fun GatewayJobResult.provesTerminal(expectedId: String, model: String?): Boolean =
        matchesJob(expectedId, model) && terminal != false && continuationAllowed != true && status.lowercase() in TERMINAL_REMOTE_STATES

    private fun GatewayJobRecord.withTerminalState(state: String): GatewayJobRecord {
        val saved = json.decodeFromString<GatewayJobSummary>(snapshot)
        // Keep the exact result visible. A verified interruption ended execution even
        // though an unverified INTERRUPTED catalog entry still needs reconciliation.
        val settled = saved.copy(
            state = state,
            schedulingState = if (state.equals("interrupted", ignoreCase = true)) "failed" else null,
            queueObservation = null,
            queuePosition = null,
            queueReason = null,
            cancellationRequested = false,
            allowedActions = saved.allowedActions.filter { it == "open" }
        )
        return copy(snapshot = json.encodeToString(settled))
    }

    private suspend fun markCachedTerminal(receipt: GatewayCommandReceipt, command: GatewaySubmissionRecord, state: String) {
        database.withTransaction {
            val matching = dao.cachedJobs().filter {
                it.remoteJobId == receipt.jobId &&
                    it.gatewayId == receipt.gatewayId &&
                    it.principalId == receipt.principalId &&
                    it.connectionProfileUid == command.connectionProfileUid &&
                    it.endpoint == command.endpoint &&
                    (it.kind == receipt.jobKind || it.kind == "ordinary" && receipt.jobKind == "generation")
            }
            val updates = matching.mapNotNull { record -> record.withTerminalState(state).takeUnless { it == record } }
            if (updates.isNotEmpty()) dao.saveJobs(updates)
        }
    }

    /** Explicit read-only review can release imported work only with an original remote identity. */
    internal suspend fun reviewRestored(lease: GatewaySubmissionRecord): Boolean {
        val runId = requireNotNull(lease.runId)
        val settlement = settleRemoteWork(lease, forceRefresh = true) ?: return false
        val (commands, receipt) = settlement
        if (receipt == null) {
            if (commands.none { it.state.startsWith("REJECTED:") }) return false
            // Restored no-dispatch markers alone cannot unlock a queue. Every retained
            // remote rejection above was checked again with an explicit, live GET.
            return database.withTransaction {
                if (dao.submission(lease.commandId) != lease || dao.submissionsForRun(runId) != commands || database.agentRunDao().getById(runId)?.gatewayJobId != null) return@withTransaction false
                if (lease.state == "LOCAL_QUEUE_DELIVERY_PENDING") {
                    dao.reviewQueuedDelivery(lease.commandId) == 1 && dao.finishQueuedDelivery(lease.commandId) == 1
                } else {
                    release(lease, "RESTORED_REMOTE_TERMINAL_VERIFIED")
                }
            }
        }
        val last = commands.last { it.commandId == receipt.commandId }
        return database.withTransaction {
            if (dao.submission(lease.commandId) != lease || dao.submissionsForRun(runId) != commands) return@withTransaction false
            val run = database.agentRunDao().getById(runId)
            if (run != null && !deliveryReady(lease.copy(receipt = "RESTORED_REMOTE_TERMINAL_VERIFIED"))) {
                if (dao.restoreReviewedQueuedDelivery(runId, run.ownershipFence, receipt.jobId, last.endpoint) != 1) return@withTransaction false
            }
            if (lease.state == "LOCAL_QUEUE_DELIVERY_PENDING") {
                dao.reviewQueuedDelivery(lease.commandId) == 1
            } else {
                release(lease, "RESTORED_REMOTE_TERMINAL_VERIFIED", pendingDelivery = run != null)
            }
        }
    }

    internal suspend fun cancelUnsubmitted(chatId: Int): Boolean = database.withTransaction {
        val lease = dao.queuedDispatches().singleOrNull { it.chatId == chatId } ?: return@withTransaction false
        val run = lease.runId?.let { database.agentRunDao().getById(it) } ?: return@withTransaction false
        if (lease.receipt == "BACKUP_RESTORED" || run.terminalError == "BACKUP_RESTORED" || run.gatewayJobId != null || run.status !in setOf("QUEUED", "INTERRUPTED")) return@withTransaction false
        val commands = dao.submissionsForRun(run.runId)
        if (commands.any { !notDispatched(lease, it) }) return@withTransaction false
        val message = dao.localMessage(run.assistantMessageId) ?: return@withTransaction false
        if (message.currentRunId != run.runId || message.ownershipFence != run.ownershipFence) return@withTransaction false
        commands.filter { it.state == "RESERVED_ORDINARY" }.forEach { dao.markOrdinaryNotDispatched(it.commandId, run.runId) }
        database.agentPersistenceDao().updateRunStatus(run.runId, "CANCELED", run.startedAt, System.currentTimeMillis() / 1000, "GATEWAY_QUEUED_TURN_CANCELLED_BEFORE_DISPATCH")
        dao.releaseQueuedDispatch(lease.commandId, "USER_CANCELLED_BEFORE_DISPATCH") == 1
    }

    internal suspend fun blockModelPreparation(lease: GatewaySubmissionRecord): Boolean = database.withTransaction {
        if (dao.submission(lease.commandId) != lease || !canPrepareModel(lease)) return@withTransaction false
        dao.saveSubmission(lease.copy(receipt = MODEL_PREPARATION_BLOCKED))
        true
    }

    /** Explicit user retry only; this marker never grants authority over a started or unknown generation. */
    internal suspend fun resumeModelPreparation(lease: GatewaySubmissionRecord): Boolean = database.withTransaction {
        if (lease.receipt != MODEL_PREPARATION_BLOCKED || dao.submission(lease.commandId) != lease || !canPrepareModel(lease)) return@withTransaction false
        dao.saveSubmission(lease.copy(receipt = null))
        true
    }

    internal suspend fun ownsUnstartedTurn(lease: GatewaySubmissionRecord): Boolean = database.withTransaction {
        lease.receipt == null && canPrepareModel(lease)
    }

    private suspend fun canPrepareModel(lease: GatewaySubmissionRecord): Boolean {
        val run = lease.runId?.let { database.agentRunDao().getById(it) } ?: return false
        val assistant = dao.localMessage(run.assistantMessageId) ?: return false
        return lease.receipt != "BACKUP_RESTORED" &&
            dao.queuedDispatches().singleOrNull() == lease &&
            run.chatId == lease.chatId &&
            run.userMessageId == lease.userMessageId &&
            run.assistantMessageId == lease.assistantMessageId &&
            assistant.currentRunId == run.runId &&
            assistant.ownershipFence == run.ownershipFence &&
            run.status in setOf("QUEUED", "INTERRUPTED") &&
            run.startedAt == null &&
            run.gatewayJobId == null &&
            run.terminalError != "BACKUP_RESTORED" &&
            dao.submissionsForRun(run.runId).isEmpty()
    }

    internal suspend fun refresh(lease: GatewaySubmissionRecord) {
        if (dao.localChat(lease.chatId) != null) conversations.refreshChat(lease.chatId)
    }

    internal suspend fun release(lease: GatewaySubmissionRecord, proof: String, pendingDelivery: Boolean = false): Boolean = database.withTransaction {
        val current = dao.submission(lease.commandId)
        if (current != lease) return@withTransaction false
        dao.releaseQueuedDispatch(lease.commandId, proof, if (pendingDelivery) "LOCAL_QUEUE_DELIVERY_PENDING" else "LOCAL_QUEUE_RELEASED") == 1
    }

    internal suspend fun deliveryReady(lease: GatewaySubmissionRecord): Boolean {
        if (lease.receipt == "BACKUP_RESTORED") return false
        if (dao.localChat(lease.chatId) == null) return true
        val run = lease.runId?.let { database.agentRunDao().getById(it) } ?: return false
        if (run.terminalError == "BACKUP_RESTORED") return false
        val commands = dao.submissionsForRun(run.runId)
        if (run.gatewayJobId == null && commands.any { it.state.startsWith("REJECTED:") } && commands.all { notDispatched(lease, it) }) return true
        if (run.status in setOf("QUEUED", "RUNNING", "WAITING_REMOTE_JOB", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "INTERRUPTED", "BLOCKED")) return false
        if (run.status == "CANCELED") return true
        val error = run.terminalError.orEmpty()
        val reconciled = error.contains("GATEWAY_SAVED_RESULT_") || error.contains("GATEWAY_RECOVERED_RESULT_UNVERIFIED")
        if (!reconciled && dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.requiresReconciliation(error)) return false
        return run.status == "FAILED" && reconciled || dao.localMessage(run.assistantMessageId)?.content?.isNotBlank() == true
    }

    internal suspend fun finishDelivery(lease: GatewaySubmissionRecord): Boolean = dao.finishQueuedDelivery(lease.commandId) == 1

    internal companion object {
        const val MODEL_PREPARATION_BLOCKED = "MODEL_PREPARATION_REQUIRES_USER_RETRY"
        val TERMINAL_REMOTE_STATES = setOf("completed", "failed", "cancelled", "canceled", "interrupted", "expired")
    }
}
