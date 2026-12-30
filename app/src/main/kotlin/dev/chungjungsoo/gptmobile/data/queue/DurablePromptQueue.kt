package dev.chungjungsoo.gptmobile.data.queue

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.agent.temperatureFor
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.GatewaySubmissionRecord
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.withPromptPresentation
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityTarget
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Room owns accepted input; this singleton dispatcher survives navigation between chat screens. */
@Singleton
class DurablePromptQueue @Inject constructor(
    private val database: ChatDatabaseV2,
    private val chats: ChatRepository,
    private val settings: SettingRepository,
    private val coordinator: AgentRunCoordinator,
    @param:ApplicationContext private val context: Context,
    private val gatewayStore: GatewayQueueStore,
    private val gatewayAvailability: GatewayAvailabilityRepository,
    private val gatewayScopes: dev.chungjungsoo.gptmobile.data.github.GatewayVerifiedScopeStore,
    modelPreparation: GatewayModelPreparationRepository,
    private val githubWatches: dagger.Lazy<dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatchRepository>
) {
    private val dao get() = database.pendingPromptDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelPreparations = GatewayQueuedModelPreparation(modelPreparation, scope, onPrepared = { prepared, finishedAt ->
        val profile = prepared.profile
        gatewayAvailability.requestRefresh(
            GatewayAvailabilityTarget("prepared", profile.uid, profile.name, profile.model, profile.engineeringConfig().copy(profileRevision = prepared.credentialRevision), false),
            finishedAt
        )
    }, now = android.os.SystemClock::elapsedRealtime)
    private val started = AtomicBoolean()
    private val preferences = context.getSharedPreferences("prompt_queue", Context.MODE_PRIVATE)
    private val wake = MutableStateFlow(0)
    val pending = dao.observePending()

    /** The consumed row is the durable correlation between request and accepted turn. */
    fun observeRequest(chatId: Int, requestId: String) = pending.map {
        findRequest(chatId, requestId)
    }.distinctUntilChanged()

    private suspend fun findRequest(chatId: Int, requestId: String) =
        dao.forChat(chatId).singleOrNull { prompt -> runCatching { prompt.details().requestId == requestId }.getOrDefault(false) }

    /** A queued voice turn can be consumed while Stop is pressed. The queue row and its runs commit together. */
    internal suspend fun stopVoiceRequest(chatId: Int, requestId: String): Set<String> = database.withTransaction {
        val prompt = findRequest(chatId, requestId) ?: return@withTransaction emptySet()
        if (prompt.details().tools.voiceResponsePolicy == null) return@withTransaction emptySet()
        val messageId = prompt.userMessageId
        if (messageId == null) {
            dao.deleteUnconsumed(prompt.id)
            emptySet()
        } else {
            database.agentRunDao().rawGetByChatId(chatId).filter { it.userMessageId == messageId }.mapTo(mutableSetOf()) { it.runId }
        }
    }

    private val _gatewayStates = MutableStateFlow<Map<Int, GatewayQueuedChatState>>(emptyMap())
    val gatewayStates = _gatewayStates.asStateFlow()

    // start() posts to the coordinator asynchronously. A posted start is not a durable acknowledgement.
    private val submittedRuns = mutableMapOf<String, Long>()
    private var queueRevision = 0L

    private data class QueueSource(val prompts: List<PendingPrompt>, val leases: List<GatewaySubmissionRecord>, val profiles: List<PlatformV2>, val features: AppFeatureSettings)

    private fun targetKey(selected: GatewayQueuedSelection): String = "gateway_queue:${selected.profileUid}:${dev.chungjungsoo.gptmobile.data.research.researchHash("${selected.model}|${selected.profileRevision}")}"

    private suspend fun targets(source: QueueSource): List<GatewayAvailabilityTarget> =
        (source.prompts.filterNot { it.paused }.mapNotNull { runCatching { it.details().gateway }.getOrNull() } + source.leases.mapNotNull { runCatching { gatewayStore.turn(it).accepted.gateway }.getOrNull() })
            .distinct().map { selected ->
                val profile = source.profiles.singleOrNull { it.uid == selected.profileUid }
                val revision = profile?.takeIf { selected.validate(it) == null }?.let { gatewayScopes.configurationRevision(it) }
                GatewayAvailabilityTarget(
                    targetKey(selected),
                    selected.profileUid,
                    profile?.name.orEmpty(),
                    selected.model,
                    profile?.takeIf { revision != null }?.copy(model = selected.model)?.engineeringConfig()?.copy(profileRevision = revision),
                    false
                )
            }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
            try {
                if (hasGatewayWork()) scheduleWake()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A background scheduler cannot revoke input that Room already owns.
            }
            observeDispatches()
        }.invokeOnCompletion { started.set(false) }
    }

    /** A nested network timeout must not permanently detach the only pending-input or readiness observer. */
    private fun <T> Flow<T>.retryQueueObservation(phase: String): Flow<T> = retryWhen { cause, attempt ->
        currentCoroutineContext().ensureActive()
        if (cause !is Exception) return@retryWhen false
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "GatewayQueue",
            "QUEUE_OBSERVATION_RETRY · phase=$phase · failure=${cause.javaClass.simpleName}",
            "W"
        )
        delay(1_000L shl attempt.coerceAtMost(4).toInt())
        true
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal suspend fun observeDispatches() = coroutineScope {
        // Wait for Room's real snapshot. A fabricated empty snapshot can cancel a wake in progress.
        val source = combine(pending, gatewayStore.active, settings.observePlatformV2s(), settings.observeFeatureSettings(), ::QueueSource)
            .distinctUntilChanged().retryQueueObservation("source").shareIn(this, SharingStarted.Eagerly, replay = 1)
        val availability = source.map(::targets).distinctUntilChanged().flatMapLatest(gatewayAvailability::observeQueued)
            .retryQueueObservation("availability").stateIn(this, SharingStarted.Eagerly, emptyMap())
        val preparationWake = combine(wake, modelPreparations.changes, database.gatewayJobDao().observeCachedJobs()) { requested, prepared, jobs -> Triple(requested, prepared, jobs) }
        combine(source, database.agentRunDao().observeActive(), coordinator.activeRuns, availability, preparationWake) { snapshot, active, live, ready, _ ->
            Triple(snapshot, active.map { it.chatId }.toSet() + live.values.map { it.chatId }, ready)
        }.onEach { (snapshot, busyChats, ready) ->
            dispatchSnapshot(snapshot, busyChats, ready)
        }.retryQueueObservation("dispatch").collect {}
    }

    /** Keep flow collection small enough for ART to compile; each transition still runs serially. */
    private suspend fun dispatchSnapshot(snapshot: QueueSource, busyChats: Set<Int>, ready: Map<String, GatewayAvailability>) {
        val prompts = snapshot.prompts
        val profiles = snapshot.profiles
        val preparationOwners = snapshot.leases.mapNotNull { lease ->
            val accepted = runCatching { gatewayStore.turn(lease) }.getOrNull() ?: return@mapNotNull null
            val selected = accepted.accepted.gateway ?: return@mapNotNull null
            val profile = profiles.singleOrNull { it.uid == selected.profileUid } ?: return@mapNotNull null
            preparationOwner(lease).takeIf {
                lease.receipt != GatewayQueueStore.MODEL_PREPARATION_BLOCKED &&
                    dao.get(accepted.promptId)?.paused == false &&
                    selected.profileUid !in pausedProfiles(lease.chatId) &&
                    snapshot.features.conversationGateway[lease.chatId] == selected &&
                    selected.exclusiveRouteBlocker(snapshot.features.gatewayExclusiveChats[lease.chatId]) == null &&
                    selected.validate(profile) == null
            }
        }.toSet()
        modelPreparations.retain(preparationOwners)
        val states = mutableMapOf<Int, GatewayQueuedChatState>()
        val eligibleHeads = mutableSetOf<String>()
        val counts = prompts.filter { runCatching { it.details().gateway != null }.getOrDefault(false) }.groupingBy { it.chatId }.eachCount()
        for (lease in snapshot.leases) {
            states[lease.chatId] = reconcile(lease, profiles, ready).copy(queuedCount = counts[lease.chatId] ?: 0)
        }
        val externalBlocker = if (counts.isNotEmpty() && database.gatewayJobDao().queuedDispatches().isEmpty()) {
            try {
                gatewayStore.sharedWorkBlocker()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "An earlier Gateway job could not be reconciled. Restore its original connection and check saved jobs before starting new work."
            }
        } else {
            null
        }
        val externalIdentity = if (externalBlocker != null) {
            try {
                gatewayStore.sharedBlockerIdentity()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                GatewayQueueBlocker(GatewayQueueBlockerKind.RECONCILIATION)
            }
        } else {
            null
        }
        prompts.groupBy { it.chatId }.forEach { (chatId, entries) ->
            val prompt = entries.first()
            try {
                dispatchPrompt(prompt, snapshot, busyChats, ready, counts, states, externalBlocker, externalIdentity, eligibleHeads)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Preserve failed submissions for user inspection and an explicit resume.
                if (!dao.pauseIfCurrentHead(prompt)) return@forEach
                if (runCatching { prompt.details().let { it.gateway != null || it.gatewayHandoff != null } }.getOrDefault(false)) states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.BLOCKED, counts[chatId] ?: 1, "The queued Gateway message could not start. Its input is saved; review the original profile and resume it."))
            }
        }
        val ranks = GatewayLocalQueueOrder.positions(prompts.map { GatewayLocalQueueEntry(it.id, it.chatId, it.position) }, eligibleHeads)
        val revision = "local:${++queueRevision}"
        val observedAt = System.currentTimeMillis()
        prompts.forEach { prompt ->
            val state = states[prompt.chatId]
            val rank = ranks[prompt.id]
            if (rank != null && state?.state == GatewayQueuedState.QUEUED && state.runId == null && dao.get(prompt.id)?.userMessageId == null) {
                states[prompt.chatId] = state.copy(position = GatewayQueuePosition(rank, "local_dispatcher", GatewayLocalQueueOrder.RESOURCE, revision = revision, observedAtMillis = observedAt))
            }
        }
        _gatewayStates.value = states
    }

    private suspend fun dispatchPrompt(
        prompt: PendingPrompt,
        snapshot: QueueSource,
        busyChats: Set<Int>,
        ready: Map<String, GatewayAvailability>,
        counts: Map<Int, Int>,
        states: MutableMap<Int, GatewayQueuedChatState>,
        externalBlocker: String?,
        externalIdentity: GatewayQueueBlocker?,
        eligibleHeads: MutableSet<String>
    ) {
        val chatId = prompt.chatId
        // A wake-up can retain this snapshot while the previous attempt pauses, edits, or consumes the row.
        if (dao.firstPending(chatId) != prompt) return
        val profiles = snapshot.profiles
        val payload = prompt.details()
        payload.gatewayHandoff?.let { handoff ->
            if (chatId in busyChats || prompt.paused) return
            val profile = profiles.singleOrNull { it.uid == handoff.profileUid && it.enabled }
            check(
                profile != null &&
                    payload.profileUids == listOf(handoff.profileUid) &&
                    payload.models[handoff.profileUid] == handoff.model &&
                    profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA &&
                    dev.chungjungsoo.gptmobile.data.agent.sameGatewayEndpoint(profile.apiUrl, handoff.endpoint)
            ) { "Restore the queued instruction's original Gateway profile and model." }
            val settled = gatewayStore.handoffSettled(handoff)
            val recovery = handoff.matchesRecovery(prompt.text, payload.recovery)
            val current = if (recovery && settled) null else gatewayStore.pendingClientHandoff(chatId, handoff.profileUid, handoff.endpoint, handoff.model)
            check(current == null || current.conversationId == handoff.conversationId && current.gatewayId == handoff.gatewayId && current.principalId == handoff.principalId && current.conversationRevision >= handoff.conversationRevision) { "The original Gateway conversation revision or account changed." }
            val action = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.action(
                recovery,
                settled,
                current?.jobId,
                handoff.jobId,
                current?.sourceMessageId == handoff.sourceMessageId,
                current?.canReturnResults == true
            )
            if (action == dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.Action.RETIRE_RECOVERY) {
                // A lost acknowledgement may have completed remotely. A fresh GET
                // retires only the redundant continuation, retaining the new input.
                coordinator.recoverInterruptedGatewayRuns()
                dao.deleteUnconsumed(prompt.id)
                return
            }
            if (action == dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.Action.WAIT) {
                states[chatId] = GatewayQueuedChatState(GatewayQueuedState.RECONCILING, snapshot.prompts.count { it.chatId == chatId }, "The original Gateway job is being reconciled. Its saved results must be returned before the queued instruction starts.", runId = handoff.runId)
                return
            }
        }
        val selected = payload.gateway
        if (selected != null) {
            val profile = profiles.singleOrNull { it.uid == selected.profileUid }
            val blocker = when {
                prompt.paused || selected.profileUid in pausedProfiles(chatId) -> "This Gateway message is paused."
                profile == null -> "The original Gateway profile is unavailable."
                snapshot.features.conversationGateway[chatId] != selected -> "The Gateway chat selection changed. Restore its accepted profile and model or remove this queued message."
                else -> selected.exclusiveRouteBlocker(snapshot.features.gatewayExclusiveChats[chatId]) ?: selected.validate(profile)
            }
            if (blocker != null) {
                gatewayStore.captureBlocker("CONFIGURATION")
                states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.BLOCKED, counts[chatId] ?: 1, blocker, blocker = GatewayQueueBlocker(if (prompt.paused || selected.profileUid in pausedProfiles(chatId)) GatewayQueueBlockerKind.PAUSED else GatewayQueueBlockerKind.CONFIGURATION, chatId = chatId, connectionProfileUid = selected.profileUid)))
                return
            }
            if (database.gatewayJobDao().queuedDeliveries(chatId).isNotEmpty()) {
                gatewayStore.captureBlocker("DELIVERY_PENDING")
                cancelPreparation(prompt)
                val delivery = database.gatewayJobDao().queuedDeliveries(chatId).first()
                states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.RECONCILING, counts[chatId] ?: 1, "The previous job has ended. Waiting for its saved reply before continuing this chat.", blocker = gatewayStore.blocker(delivery, GatewayQueueBlockerKind.DELIVERY)))
                return
            }
            val observation = ready[targetKey(selected)]
            if (selected.legacyInstanceAdmission(observation, android.os.SystemClock.elapsedRealtime()) == LegacyGatewayInstanceAdmission.DIFFERENT) {
                cancelPreparation(prompt)
                states[chatId] = GatewayQueuedChatState(
                    GatewayQueuedState.BLOCKED,
                    counts[chatId] ?: 1,
                    "A different Gateway installation answered. Restore the original connection; your message is saved.",
                    blocker = GatewayQueueBlocker(GatewayQueueBlockerKind.CONFIGURATION, chatId = chatId, connectionProfileUid = selected.profileUid)
                )
                return
            }
            if (!payload.gatewayReady(observation)) {
                gatewayStore.captureBlocker("GATEWAY_NOT_READY")
                states.putIfAbsent(chatId, waitingState(observation, selected.profileUid, counts[chatId] ?: 1, gallery = payload.tools.galleryOnly))
                return
            }
        }
        if (chatId in busyChats || prompt.paused) {
            if (selected != null && !prompt.paused) {
                val run = database.agentRunDao().rawGetByChatId(chatId).firstOrNull { it.status in setOf("QUEUED", "RUNNING", "WAITING_MEMORY", "WAITING_PROVIDER_LIMIT") }
                states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.QUEUED, counts[chatId] ?: 1, "Waiting for this chat's current task.", blocker = GatewayQueueBlocker(GatewayQueueBlockerKind.ACTIVE_TASK, chatId, run?.runId, run?.gatewayJobId, selected.profileUid)))
            }
            return
        }
        val pausedProfiles = preferences.getStringSet("paused_$chatId", emptySet()).orEmpty()
        if (payload.profileUids.any { it in pausedProfiles }) return
        if (!database.agentPersistenceDao().queuedTurnReady(chatId, pausedProfiles)) return
        val room = database.agentPersistenceDao().getChatRoom(chatId) ?: return
        if (payload.tools.combined == null && payload.profileUids.any { it !in room.activePlatform }) {
            // Preserve the requested model snapshot for explicit review; never silently reroute.
            dao.pauseIfCurrentHead(prompt)
            return
        }
        val targets = payload.profileUids.mapNotNull { uid -> profiles.firstOrNull { it.uid == uid && it.enabled } }
        if (targets.isEmpty() || targets.size != payload.profileUids.size) {
            dao.pauseIfCurrentHead(prompt)
            return
        }
        val githubUid = payload.tools.github?.mainProfileUid
        if (githubUid != null && payload.tools.combined == null) {
            val profile = targets.singleOrNull { it.uid == githubUid }
            val frozenModel = payload.models[githubUid]
            if (profile == null || frozenModel != null && frozenModel != profile.model) {
                // The accepted choice may have changed during the wait. Keep the queued input for review.
                dao.pauseIfCurrentHead(prompt)
                return
            }
        }
        val remote = targets.any { it.compatibleType != dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM }
        val features = settings.getFeatureSettings()
        val save = features.combinedSettingsJournal[chatId]
        if (save != null && !save.roomSettled && save.phase != dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.COMMITTED) return
        if ((payload.localOnly && remote) || (payload.requiresSpendAllowance && remote && (!features.spendBudget.enforced || features.tokenBudget.outputTokens <= 0))) {
            dao.pauseIfCurrentHead(prompt)
            return
        }
        if (payload.githubCiWatch != null && !githubWatches.get().validateQueuedContinuation(prompt)) {
            dao.pauseIfCurrentHead(prompt)
            return
        }
        if (selected != null) {
            // Eligibility is established before ranking. A paused/offline head,
            // decision or this chat's undelivered reply cannot occupy a fake rank.
            val lease = database.gatewayJobDao().queuedDispatches().firstOrNull()
            if (lease != null) {
                eligibleHeads += prompt.id
                gatewayStore.captureBlocker("ACTIVE_LEASE")
                cancelPreparation(prompt)
                val identity = gatewayStore.blocker(lease)
                val title = identity.title?.takeIf(String::isNotBlank) ?: "another Gateway task"
                states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.QUEUED, counts[chatId] ?: 1, "Waiting for $title in this device's Gateway queue.", blocker = identity))
                return
            }
            if (externalBlocker != null) {
                gatewayStore.captureBlocker("EXTERNAL_WORK")
                cancelPreparation(prompt)
                val state = when (externalIdentity?.kind) {
                    GatewayQueueBlockerKind.CAPACITY, GatewayQueueBlockerKind.ACTIVE_TASK -> GatewayQueuedState.QUEUED
                    GatewayQueueBlockerKind.DECISION -> GatewayQueuedState.BLOCKED
                    else -> GatewayQueuedState.RECONCILING
                }
                if (state == GatewayQueuedState.QUEUED) eligibleHeads += prompt.id
                states.putIfAbsent(chatId, GatewayQueuedChatState(state, counts[chatId] ?: 1, externalBlocker, blocker = externalIdentity))
                return
            }
            checkSavedJob(chatId, selected.profileUid)?.let { waiting ->
                gatewayStore.captureBlocker("SAVED_JOB")
                cancelPreparation(prompt)
                if (waiting.state == GatewayQueuedState.QUEUED) eligibleHeads += prompt.id
                states.putIfAbsent(chatId, waiting.copy(queuedCount = counts[chatId] ?: 1))
                return
            }
        }
        persistAndDispatchPrompt(prompt, payload, room, targets, pausedProfiles, ready, counts, states, features.ultraIntelligenceEnabled)
    }

    private suspend fun checkSavedJob(chatId: Int, profileUid: String): GatewayQueuedChatState? = try {
        gatewayStore.savedJobBlocker(chatId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        GatewayQueuedChatState(
            GatewayQueuedState.RECONCILING,
            message = "Your message is saved. Reconnect to the original Gateway to check this chat’s previous task.",
            blocker = GatewayQueueBlocker(GatewayQueueBlockerKind.CONNECTION, chatId, connectionProfileUid = profileUid)
        )
    }

    private suspend fun persistAndDispatchPrompt(
        prompt: PendingPrompt,
        payload: PendingPromptPayload,
        room: dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2,
        targets: List<PlatformV2>,
        pausedProfiles: Set<String>,
        ready: Map<String, GatewayAvailability>,
        counts: Map<Int, Int>,
        states: MutableMap<Int, GatewayQueuedChatState>,
        ultraEnabled: Boolean
    ) {
        val chatId = prompt.chatId
        val selected = payload.gateway
        val before = chats.fetchMessagesV2(chatId)
        val resolved = targets.map {
            it.copy(
                model = payload.models[it.uid] ?: it.model,
                reasoning = payload.tools.reasoning ?: it.reasoning,
                temperature = if (payload.tools.combined == null) it.temperature else payload.tools.combined.requested.temperatureFor(it.uid, it.temperature)
            )
        }
        val accepted = payload.tools.combined
        val dispatchTools = if (accepted == null) {
            payload.tools
        } else {
            check(accepted.requested.userPrompt == prompt.text && accepted.requested.participantUids == payload.profileUids && accepted.requested.requestedModels == payload.models) {
                "Queued Combined intent no longer matches its accepted snapshot."
            }
            val users = before.filter { it.platformType == null } + MessageV2(chatId = chatId, content = prompt.text, platformType = null)
            val rows = users.map { user -> before.filter { it.platformType != null && it.linkedMessageId == user.id } }
            payload.tools.copy(combined = chats.prepareCombinedTurn(accepted.copy(chatId = chatId), users, rows, resolved, payload.tools))
        }
        val acceptedRecord = dispatchTools.combined?.let {
            dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn(context = it, tools = dispatchTools).encode()
        }
        val turn = PersistAgentTurnRequest(
            chatRoom = room,
            userMessage = MessageV2(chatId = chatId, content = prompt.text, attachments = payload.attachments, platformType = null)
                .withPromptPresentation(dispatchTools, ultraEnabled),
            runs = resolved.map { AgentRunDraft(UUID.randomUUID().toString(), it.uid, it.compatibleType.name, it.model, synthesisSnapshot = acceptedRecord, displayRole = if (dispatchTools.isPhotoTurn && room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED) dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.DIRECT else null, acceptedIntelligenceSettings = dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings.capture(dispatchTools)) },
            chatPlatformModels = chats.fetchChatPlatformModels(chatId),
            queuedPromptId = prompt.id,
            queuedPausedProfiles = pausedProfiles
        )
        // Reading history and preparing a Combined turn can suspend. A profile
        // pause wakes the dispatcher, so leave this row for the fresh snapshot.
        if (this.pausedProfiles(chatId) != pausedProfiles) return
        val result = if (selected == null) {
            chats.persistAgentTurn(turn)
        } else {
            gatewayStore.persist(prompt, before, turn) ?: run {
                states.putIfAbsent(chatId, GatewayQueuedChatState(GatewayQueuedState.RECONCILING, counts[chatId] ?: 1, "Checking the current Gateway admission owner. Your message is saved."))
                return
            }
        }
        result.runs.forEach { run ->
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Send", "QUEUED_SEND_ACCEPTED · requestId=${payload.requestId ?: prompt.id} · queueId=${prompt.id} · runId=${run.runId} · chatId=$chatId · dispatched=false")
        }
        val users = before.filter { it.platformType == null } + result.userMessage
        val assistants = users.map { user ->
            (before + result.assistantMessages).filter { it.platformType != null && it.linkedMessageId == user.id }
        }
        val requests = result.runs.map { run ->
            AgentRunRequest(
                run.runId,
                chatId,
                result.assistantMessages.first { it.id == run.assistantMessageId },
                resolved.first { it.uid == run.profileUid },
                users,
                assistants,
                dispatchTools.copy(
                    combined = dispatchTools.combined?.forRole(
                        dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.CONTRIBUTOR,
                        run.profileUid
                    )
                )
            )
        }
        if (selected == null) {
            coordinator.start(requests)
        } else {
            val lease = requireNotNull(database.gatewayJobDao().queuedDispatches().singleOrNull { it.runId == requests.single().runId })
            states[chatId] = startGatewayTurn(lease, requests.single(), ready[targetKey(selected)])
                .copy(queuedCount = ((counts[chatId] ?: 1) - 1).coerceAtLeast(0))
        }
    }

    /** Use the persisted route for initial admission, lease recovery and the final dispatch check. */
    private fun PendingPromptPayload.gatewayReady(observation: GatewayAvailability?, allowPreparation: Boolean = true): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val selection = gateway ?: return false
        if (observation?.gatewayProfileUid != selection.profileUid) return false
        if (selection.legacyInstanceAdmission(observation, now) != LegacyGatewayInstanceAdmission.VERIFIED) return false
        if (tools.galleryOnly) {
            return GatewayQueueModelAdmission.maySearchPhotos(observation, selection.profileUid, now)
        }
        return GatewayQueueModelAdmission.maySubmit(observation, now) || allowPreparation && GatewayQueueModelAdmission.mayPrepare(observation, now)
    }

    private fun waitingState(observation: GatewayAvailability?, profileUid: String, count: Int = 0, runId: String? = null, gallery: Boolean = false): GatewayQueuedChatState {
        val now = android.os.SystemClock.elapsedRealtime()
        val route = observation?.takeIf { it.gatewayProfileUid == profileUid }?.fresh(now)
        val missingModel = !gallery && GatewayQueueModelAdmission.selectedModelMissing(route, profileUid, now)
        val unsupported = route?.isOnline == true && !route.conversationSyncSupported && route.freshnessRemainingMillis(now) > 0
        val configuration = missingModel || unsupported || route?.status in setOf(dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus.ACCESS_DENIED, dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus.CONFIGURATION_REQUIRED, dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus.INCOMPATIBLE)
        return GatewayQueuedChatState(
            if (configuration) GatewayQueuedState.BLOCKED else GatewayQueuedState.WAITING_FOR_GATEWAY,
            count,
            when {
                missingModel -> "The selected model is not available on the original Gateway. Restore that model on your computer; your saved message will continue when it is ready."
                unsupported -> "This Gateway must support saved conversations before queued work can start."
                configuration -> "The original Gateway profile needs its connection or access settings repaired. Your message is saved."
                route?.status == dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus.OFFLINE -> "Your message is saved and will be sent automatically when the Gateway reconnects."
                gallery -> "Checking the original Gateway for photo search. Your message is saved on this device."
                else -> "Your message is saved and will continue automatically when your selected model is ready."
            },
            runId,
            blocker = GatewayQueueBlocker(if (configuration) GatewayQueueBlockerKind.CONFIGURATION else GatewayQueueBlockerKind.CONNECTION)
        )
    }

    /** The local lease is acquired before preparation and retained until generation is reconciled. */
    internal suspend fun startGatewayTurn(lease: GatewaySubmissionRecord, request: AgentRunRequest, observation: GatewayAvailability?): GatewayQueuedChatState {
        val runId = requireNotNull(lease.runId)
        if (lease.receipt == GatewayQueueStore.MODEL_PREPARATION_BLOCKED) return modelPreparationBlocked(runId)
        if (runId in submittedRuns) return GatewayQueuedChatState(GatewayQueuedState.SENDING, runId = runId)
        return try {
            val original = gatewayStore.turn(lease)
            val selected = requireNotNull(original.accepted.gateway)
            check(request.runId == runId && request.chatId == lease.chatId && request.platform.uid == selected.profileUid && request.platform.model == selected.model && request.platform.apiUrl.trimEnd('/') == selected.endpoint && request.platform.compatibleType.name == selected.providerType) {
                "The queued Gateway execution destination changed."
            }
            val configured = ConfiguredDispatchAuthority.capture(settings, request.platform, request.chatId)
            val features = settings.getFeatureSettings()
            val credentialRevision = requireNotNull(gatewayScopes.configurationRevision(request.platform)) { "The original Gateway credentials are unavailable." }
            val acceptedTools = original.accepted.tools
            val gallery = acceptedTools.galleryOnly
            if (gallery) {
                check(request.chatToolConfig == acceptedTools && request.stage == null) {
                    "The queued photo request no longer matches its saved tool settings."
                }
            }
            val mode = ProfileReasoningPolicy.forRequest(
                request.platform.reasoning,
                acceptedTools.profileReasoningPreferences?.get(selected.profileUid),
                features.llamaReasoningModes[selected.profileUid],
                acceptedTools.reasoning
            )
            suspend fun validate() {
                currentCoroutineContext().ensureActive()
                configured.validate()
                check(gatewayScopes.configurationRevision(request.platform) == credentialRevision) { "The accepted Gateway credentials changed." }
                check(modelPreparationIdle(lease.chatId, selected.profileUid, runId)) { "An earlier Gateway generation must be reconciled before preparing this model." }
                check(gatewayStore.problem(lease) == null) { "The accepted Gateway selection changed or its chat was removed." }
                check(selected.profileUid !in preferences.getStringSet("paused_${lease.chatId}", emptySet()).orEmpty()) { "This Gateway message is paused." }
                val jobs = database.gatewayJobDao()
                check(jobs.queuedDispatches().singleOrNull() == lease) { "This queued Gateway message no longer owns its saved dispatch." }
                val run = requireNotNull(database.agentRunDao().getById(runId)) { "The queued Gateway run was removed." }
                check(run.status == "QUEUED" && run.startedAt == null && run.gatewayJobId == null && jobs.submissionsForRun(runId).isEmpty()) {
                    "An earlier Gateway generation must be reconciled before preparing this model."
                }
                check(run.chatId == lease.chatId && run.profileUid == selected.profileUid && run.modelSnapshot == selected.model && run.assistantMessageId == request.assistantMessage.id && run.userMessageId == lease.userMessageId) { "The accepted Gateway run changed." }
                val assistant = jobs.localMessage(run.assistantMessageId)
                check(assistant?.currentRunId == runId && assistant.ownershipFence == run.ownershipFence && request.assistantMessage.ownershipFence == run.ownershipFence) { "The queued Gateway reply changed ownership." }
                val prompt = dao.get(original.promptId)
                check(prompt != null && !prompt.paused && prompt.chatId == lease.chatId && prompt.userMessageId == run.userMessageId && prompt.details() == original.accepted) { "The accepted Gateway message was changed, paused or removed." }
                check(!gatewayStore.hasPendingWork(lease.chatId)) {
                    "An existing Gateway job needs reconciliation before loading this model."
                }
                // Preparation runs in its own scope. Ownership reads may suspend,
                // so recheck the captured authority before the load boundary.
                configured.validate()
            }
            validate()
            if (selected.legacyInstanceAdmission(observation, android.os.SystemClock.elapsedRealtime()) == LegacyGatewayInstanceAdmission.DIFFERENT) {
                return GatewayQueuedChatState(
                    GatewayQueuedState.BLOCKED,
                    message = "A different Gateway installation answered. Restore the original connection; your message is saved.",
                    runId = runId,
                    canCancelUnsubmitted = true,
                    blocker = GatewayQueueBlocker(GatewayQueueBlockerKind.CONFIGURATION, chatId = lease.chatId, connectionProfileUid = selected.profileUid)
                )
            }
            if (observation == null || observation.gatewayProfileUid != selected.profileUid || !original.accepted.gatewayReady(observation)) {
                return waitingState(observation, selected.profileUid, runId = runId, gallery = gallery).copy(canCancelUnsubmitted = true)
            }
            gatewayStore.verifyDestination(selected)
            // Server-side queuing does not verify a requested template toggle.
            if (!gallery && (!observation.canQueueSelectedModel || mode != ReasoningMode.AUTO)) {
                val preparation = modelPreparations.admission(
                    GatewayQueuedModelPreparation.Request(preparationOwner(lease), request.platform, mode, credentialRevision, checkReadyModel = true),
                    observation,
                    onRejected = { check(gatewayStore.blockModelPreparation(lease)) { "The saved model preparation could not be paused." } }
                ) {
                    validate()
                    true
                }
                if (preparation != null) {
                    gatewayStore.captureBlocker("MODEL_PREPARATION")
                    return preparation.copy(runId = runId, canCancelUnsubmitted = true, canRetryModelPreparation = preparation.state == GatewayQueuedState.BLOCKED)
                }
            }
            // The owned lease and fresh route evidence still gate dispatch.
            validate()
            if (!original.accepted.gatewayReady(observation, allowPreparation = false)) {
                return waitingState(observation, selected.profileUid, runId = runId, gallery = gallery).copy(canCancelUnsubmitted = true)
            }
            coordinator.start(listOf(request))
            submittedRuns[runId] = android.os.SystemClock.elapsedRealtime()
            modelPreparations.cancel(preparationOwner(lease))
            GatewayQueuedChatState(GatewayQueuedState.SENDING, runId = runId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val message = if (request.chatToolConfig?.galleryOnly == true) {
                "The Gateway photo search could not start. Check the saved profile and access settings, then resume it."
            } else {
                "The saved Gateway message could not prepare its original model. Review its queue, profile and access settings, then resume it."
            }
            GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = message, runId = runId, canCancelUnsubmitted = true)
        }
    }

    private fun modelPreparationBlocked(runId: String) = GatewayQueuedChatState(
        GatewayQueuedState.BLOCKED,
        message = "The Gateway rejected loading this exact model. Repair its model or access settings, then retry model preparation; this saved message has not been sent.",
        runId = runId,
        canCancelUnsubmitted = true,
        canRetryModelPreparation = true
    )

    private fun preparationOwner(lease: GatewaySubmissionRecord) = "lease:${lease.commandId}:${lease.fingerprint}"

    private suspend fun cancelPreparation(prompt: PendingPrompt) {
        database.gatewayJobDao().queuedDispatches().filter { lease ->
            lease.chatId == prompt.chatId && runCatching { gatewayStore.turn(lease).promptId == prompt.id }.getOrDefault(false)
        }.forEach { modelPreparations.cancel(preparationOwner(it)) }
    }

    private suspend fun modelPreparationIdle(chatId: Int, profileUid: String, ownedRunId: String): Boolean =
        coordinator.activeRuns.value.none { (runId, run) -> runId != ownedRunId && (run.chatId == chatId || run.profileUid == profileUid) } &&
            database.agentRunDao().rawObserveActive().first().none { it.runId != ownedRunId && (it.chatId == chatId || it.profileUid == profileUid) } &&
            gatewayStore.externalWorkBlocker(chatId) == null

    /** Only recover a lost local handoff. The same run, reply fence and lease must still be unstarted. */
    internal suspend fun recoverUnclaimedStart(lease: GatewaySubmissionRecord) {
        val runId = requireNotNull(lease.runId)
        val postedAt = submittedRuns[runId] ?: return
        if (android.os.SystemClock.elapsedRealtime() - postedAt < 15_000L || coordinator.hasActiveRuns(lease.chatId)) return
        withTimeoutOrNull(3_000L) {
            coordinator.withChatGate(lease.chatId) {
                if (!coordinator.hasActiveRuns(lease.chatId) && gatewayStore.ownsUnstartedTurn(lease)) {
                    submittedRuns.remove(runId)
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GatewayQueue", "QUEUE_LOCAL_START_UNCLAIMED · runId=$runId", "W")
                }
            }
        }
    }

    private suspend fun reconcile(lease: GatewaySubmissionRecord, profiles: List<PlatformV2>, ready: Map<String, GatewayAvailability>): GatewayQueuedChatState {
        val runId = requireNotNull(lease.runId)
        if (lease.state == "LOCAL_QUEUE_DELIVERY_PENDING") return reconcileDelivery(lease)
        return try {
            val run = database.agentRunDao().getById(runId)
            if (lease.receipt == "BACKUP_RESTORED" || run?.terminalError == "BACKUP_RESTORED") return GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = "This Gateway job was restored from a backup. Review its original saved job before allowing new work.", runId = runId)
            if (lease.receipt == GatewayQueueStore.MODEL_PREPARATION_BLOCKED) return modelPreparationBlocked(runId)
            val original = gatewayStore.turn(lease)
            val selected = requireNotNull(original.accepted.gateway)
            val remote = database.gatewayJobDao().submissionsForRun(runId)
            val observation = ready[targetKey(selected)]
            val connected = observation?.isConnected == true && observation.freshnessRemainingMillis(android.os.SystemClock.elapsedRealtime()) > 0
            if (connected) gatewayStore.refreshQueueObservation(lease)
            if (runId in coordinator.activeRuns.value) {
                modelPreparations.cancel(preparationOwner(lease))
                gatewayStore.remotePresentation(lease, connected)?.let { return it }
                val live = coordinator.activeRuns.value[runId]
                val state = when {
                    run?.status in setOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY") || live?.gatewayStage == "model_queue" -> GatewayQueuedState.QUEUED
                    run?.gatewayJobId == null -> GatewayQueuedState.SENDING
                    else -> GatewayQueuedState.RUNNING
                }
                return GatewayQueuedChatState(state, runId = runId, blocker = gatewayStore.blocker(lease, if (state == GatewayQueuedState.QUEUED) GatewayQueueBlockerKind.CAPACITY else GatewayQueueBlockerKind.ACTIVE_TASK))
            }
            if (run != null && (run.status == "QUEUED" || run.status == "INTERRUPTED" && run.startedAt == null) && remote.isEmpty() && run.gatewayJobId == null) {
                val blocker = gatewayStore.problem(lease)
                if (blocker != null) {
                    modelPreparations.cancel(preparationOwner(lease))
                    return GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = blocker, runId = runId, canCancelUnsubmitted = true)
                }
                if (selected.legacyInstanceAdmission(observation, android.os.SystemClock.elapsedRealtime()) == LegacyGatewayInstanceAdmission.DIFFERENT) {
                    modelPreparations.cancel(preparationOwner(lease))
                    return GatewayQueuedChatState(
                        GatewayQueuedState.BLOCKED,
                        message = "A different Gateway installation answered. Restore the original connection; your message is saved.",
                        runId = runId,
                        canCancelUnsubmitted = true,
                        blocker = GatewayQueueBlocker(GatewayQueueBlockerKind.CONFIGURATION, chatId = lease.chatId, connectionProfileUid = selected.profileUid)
                    )
                }
                if (!original.accepted.gatewayReady(observation)) {
                    return waitingState(observation, selected.profileUid, runId = runId, gallery = original.accepted.tools.galleryOnly).copy(canCancelUnsubmitted = true)
                }
                recoverUnclaimedStart(lease)
                if (runId !in submittedRuns) {
                    val profile = profiles.singleOrNull { it.uid == selected.profileUid } ?: return GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = "The original Gateway profile is unavailable.", runId = runId)
                    val request = gatewayStore.resumedRequest(lease, profile)
                        ?: return GatewayQueuedChatState(GatewayQueuedState.RECONCILING, message = "Checking the saved message and reply owner before starting.", runId = runId)
                    return startGatewayTurn(lease, request, observation)
                }
                return GatewayQueuedChatState(GatewayQueuedState.SENDING, message = "Starting the saved message on its original Gateway.", runId = runId)
            }
            if (run?.status in setOf("RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY")) {
                gatewayStore.remotePresentation(lease, connected)?.let { return it }
                return GatewayQueuedChatState(if (run?.status == "RUNNING") GatewayQueuedState.RUNNING else GatewayQueuedState.QUEUED, runId = runId)
            }
            if (gatewayStore.remoteSettled(lease)) {
                // Terminal execution proof releases the global fence independently
                // of transcript delivery, which may need a later read-only sync.
                val needsDelivery = gatewayStore.needsDelivery(lease)
                gatewayStore.release(lease, if (remote.isEmpty()) "NO_REMOTE_ADMISSION" else "VERIFIED_REMOTE_TERMINAL", pendingDelivery = needsDelivery)
                submittedRuns -= runId
                if (needsDelivery) {
                    return reconcileDelivery(lease)
                }
                GatewayQueuedChatState(GatewayQueuedState.QUEUED, message = "The previous Gateway job has ended.")
            } else {
                recoverSavedResult(lease)
                GatewayQueuedChatState(GatewayQueuedState.RECONCILING, message = "Checking the original Gateway job before starting the next message.", runId = runId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GatewayQueuedChatState(GatewayQueuedState.RECONCILING, message = "The previous Gateway outcome is not confirmed. Its saved job will be checked again when the original connection is available.", runId = runId)
        }
    }

    /** A stalled transcript read must not suppress independent recovery of the original saved result. */
    internal suspend fun recoverSavedResult(lease: GatewaySubmissionRecord) {
        try {
            withTimeoutOrNull(12_000L) { gatewayStore.refresh(lease) }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
        currentCoroutineContext().ensureActive()
        coordinator.recoverInterruptedGatewayRuns()
    }

    private suspend fun reconcileDelivery(lease: GatewaySubmissionRecord): GatewayQueuedChatState {
        if (lease.receipt == "BACKUP_RESTORED") return GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = "This saved reply was restored from a backup. Check its original job before continuing this chat.", runId = lease.runId)
        return try {
            if (!gatewayStore.deliveryReady(lease)) {
                recoverSavedResult(lease)
            }
            if (gatewayStore.deliveryReady(lease)) {
                gatewayStore.finishDelivery(lease)
                GatewayQueuedChatState(GatewayQueuedState.QUEUED, message = "The previous Gateway reply is saved.")
            } else {
                GatewayQueuedChatState(GatewayQueuedState.RECONCILING, message = "The Gateway job ended. Its saved reply must be restored before this chat continues.", runId = lease.runId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GatewayQueuedChatState(GatewayQueuedState.RECONCILING, message = "The Gateway job ended. Waiting to sync its saved reply before continuing this chat.", runId = lease.runId)
        }
    }

    suspend fun enqueue(chatId: Int, text: String, payload: PendingPromptPayload, deduplicationKey: String? = null) {
        require(chatId > 0 && (text.isNotBlank() || payload.attachments.isNotEmpty()))
        val room = requireNotNull(database.gatewayJobDao().localChat(chatId)) { "The conversation is unavailable." }
        val acceptedPayload = if (room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.GATEWAY) {
            // Native approved continuations already freeze their profile/model/tools.
            // Attach the same room's Gateway identity without changing that intent.
            val selected = requireNotNull(payload.gateway ?: settings.getFeatureSettings().conversationGateway[chatId]) { "The original Gateway selection must be saved with queued input." }
            require(!room.isTemporary && room.activePlatform == listOf(selected.profileUid) && payload.profileUids == listOf(selected.profileUid) && payload.models[selected.profileUid] == selected.model && payload.tools.combined == null)
            val live = settings.getFeatureSettings()
            check(live.conversationGateway[chatId] == selected) { "The Gateway selection changed before the message was saved." }
            selected.exclusiveRouteBlocker(live.gatewayExclusiveChats[chatId])?.let { error(it) }
            payload.copy(gateway = selected)
        } else {
            require(payload.gateway == null && chatId !in settings.getFeatureSettings().gatewayExclusiveChats) { "Gateway work requires its own saved conversation." }
            payload
        }
        val durableKey = deduplicationKey ?: acceptedPayload.requestId
        val promptId = durableKey?.let { UUID.nameUUIDFromBytes("$chatId:$it".toByteArray(Charsets.UTF_8)).toString() } ?: UUID.randomUUID().toString()
        val requestedHandoff = acceptedPayload.gatewayHandoff
        val recoveryAction = dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.fromText(text)
        require(requestedHandoff == null || recoveryAction == null || recoveryAction == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN && dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.renewedDuration(text) == null) {
            "Use the original task's recovery control to preserve this requested recovery policy. Its pending Gateway results and your draft are retained."
        }
        val continueOnly = requestedHandoff != null && acceptedPayload.attachments.isEmpty() && recoveryAction == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN
        val pending = if (continueOnly) {
            val handoff = requireNotNull(requestedHandoff)
            val recoveryId = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.recoveryId(handoff.runId, handoff.jobId)
            PendingPrompt(recoveryId, chatId, dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding.CONTINUATION_TEXT, Json.encodeToString(acceptedPayload.copy(attachments = emptyList(), recovery = handoff.recovery(), githubCiWatch = null)), 0)
        } else {
            PendingPrompt(promptId, chatId, text, Json.encodeToString(acceptedPayload), 0)
        }
        val inserted = database.withTransaction {
            acceptedPayload.gatewayHandoff?.let { handoff ->
                require(
                    handoff.chatId == chatId &&
                        acceptedPayload.gateway == null &&
                        acceptedPayload.tools.combined == null &&
                        acceptedPayload.profileUids == listOf(handoff.profileUid) &&
                        acceptedPayload.models[handoff.profileUid] == handoff.model &&
                        acceptedPayload.tools.github?.mainProfileUid == handoff.profileUid
                ) { "The queued Gateway handoff no longer matches its original task and profile." }
                val owner = requireNotNull(database.agentRunDao().getById(handoff.runId)) { "The original Gateway task is unavailable." }
                check(owner.chatId == chatId && owner.gatewayJobId == handoff.jobId && owner.profileUid == handoff.profileUid && owner.modelSnapshot == handoff.model && owner.status != "CANCELED") { "The original Gateway handoff changed before queueing." }
                if (!continueOnly && handoff.canReturnResults && owner.status !in setOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "WAITING_REMOTE_JOB") && acceptedPayload.recovery == null) {
                    val recoveryId = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.recoveryId(handoff.runId, handoff.jobId)
                    val recovery = acceptedPayload.copy(attachments = emptyList(), requestId = recoveryId, recovery = handoff.recovery(), githubCiWatch = null)
                    dao.enqueueHandoffRecovery(PendingPrompt(recoveryId, chatId, dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding.CONTINUATION_TEXT, Json.encodeToString(recovery), 0))
                }
            }
            val accepted = if (continueOnly) {
                dao.enqueueHandoffRecovery(pending, resumePaused = true)
            } else if (durableKey == null) {
                dao.enqueue(pending)
                true
            } else {
                dao.enqueueOnce(pending)
            }
            if (accepted && acceptedPayload.gateway != null) {
                val current = database.gatewayJobDao().localChat(chatId)
                if (current != null && !current.isTitleCustomized && current.title in setOf("", "Untitled Chat", "New Gateway Chat")) {
                    val title = text.replace(Regex("\\s+"), " ").trim().take(50).ifBlank { "Gateway attachment" }
                    chats.updateChatTitle(current, title, isCustomized = true)
                }
            }
            accepted
        }
        if (!inserted) {
            wake()
            return
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Send", "SEND_QUEUE_PERSISTED · requestId=${payload.requestId ?: promptId} · queueId=$promptId · chatId=$chatId")
        if (acceptedPayload.gateway != null || acceptedPayload.gatewayHandoff != null) scheduleWake()
        if (acceptedPayload.gateway != null) {
            _gatewayStates.update { current ->
                if (chatId in current) current else current + (chatId to GatewayQueuedChatState(GatewayQueuedState.SENDING))
            }
        }
        wake()
    }

    private fun scheduleWake() {
        try {
            GatewayQueueWakeWorker.schedule(context)
        } catch (_: Exception) {
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GatewayQueue", "BACKGROUND_WAKE_DEFERRED · persisted=true", "W")
        }
    }

    internal fun wake() {
        start()
        wake.update { it + 1 }
    }

    internal suspend fun hasGatewayWork(): Boolean = database.gatewayJobDao().queuedDispatches().isNotEmpty() ||
        database.gatewayJobDao().queuedDeliveries().isNotEmpty() ||
        pending.first().any { !it.paused && runCatching { it.details().let { payload -> payload.gateway != null || payload.gatewayHandoff != null } }.getOrDefault(false) }

    /** User-visible read-only retry, including a quarantined restored job with exact remote proof. */
    suspend fun checkGateway(chatId: Int): String? {
        val leases = (database.gatewayJobDao().queuedDispatches() + database.gatewayJobDao().queuedDeliveries(chatId)).filter { it.chatId == chatId }
        for (lease in leases) {
            val restored = lease.receipt == "BACKUP_RESTORED" || lease.runId?.let { database.agentRunDao().getById(it)?.terminalError } == "BACKUP_RESTORED"
            if (restored && !gatewayStore.reviewRestored(lease)) return "This backup has no verified terminal command for its original job. Open Gateway Jobs and reconcile that original job; it will not be submitted again."
        }
        val blocker = if (leases.isEmpty()) gatewayStore.externalWorkBlocker(chatId) else null
        wake()
        return blocker
    }

    /** Separate from saved-job checks: the user explicitly retries the exact blocked model load. */
    suspend fun retryGatewayModelPreparation(chatId: Int, runId: String): Boolean {
        val lease = database.gatewayJobDao().queuedDispatches().singleOrNull { it.chatId == chatId && it.runId == runId } ?: return false
        val resumed = if (lease.receipt == GatewayQueueStore.MODEL_PREPARATION_BLOCKED) {
            gatewayStore.resumeModelPreparation(lease)
        } else {
            gatewayStore.ownsUnstartedTurn(lease) && modelPreparations.retryBlocked(preparationOwner(lease))
        }
        if (resumed) {
            modelPreparations.cancel(preparationOwner(lease))
            wake()
        }
        return resumed
    }

    suspend fun cancelUnsubmittedGateway(chatId: Int): Boolean {
        database.gatewayJobDao().queuedDispatches().filter { it.chatId == chatId }.forEach { modelPreparations.cancel(preparationOwner(it)) }
        val canceled = gatewayStore.cancelUnsubmitted(chatId)
        if (canceled) wake()
        return canceled
    }

    fun observe(chatId: Int) = pending.map { entries -> entries.filter { it.chatId == chatId } }
    suspend fun remove(id: String) {
        val removed = dao.delete(id) ?: return
        cancelPreparation(removed)
    }

    suspend fun edit(expected: PendingPrompt, text: String) = withContext(Dispatchers.Default) {
        val payload = expected.details()
        require(!QueueManagementPolicy.hasBoundResearch(payload)) {
            "Remove the queued request and review the revised question in Research before sending it again."
        }
        require(text.isNotBlank() || payload.attachments.isNotEmpty()) { "Add a message or keep an attachment before saving." }
        require(payload.gatewayHandoff == null || dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.fromText(text) == null) {
            "Use the original task’s recovery controls to resume a Gateway job."
        }
        val combined = payload.tools.combined
        val updated = if (combined == null) {
            expected.payload
        } else {
            val accepted = combined.requested
            require(accepted.participantUids == payload.profileUids && accepted.requestedModels == payload.models) {
                "The saved Combined profiles changed. Remove this message and review the selected profiles before sending."
            }
            val requested = dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver.accept(
                settings = accepted.settings,
                singlePass = accepted.singlePass,
                participantUids = accepted.participantUids,
                requestedModels = accepted.requestedModels,
                userPrompt = text,
                settingsRevision = accepted.settingsRevision,
                preferredOwnerUid = accepted.preferredOwnerUid,
                requestedTemperatures = accepted.requestedTemperatures,
                acceptedResearch = accepted.acceptedResearch
            )
            // A shorter edit can narrow adaptive participation. Keep the queue
            // and the frozen plan on the same subset of the original profiles.
            val revised = payload.copy(
                profileUids = requested.participantUids,
                models = requested.requestedModels,
                tools = payload.tools.copy(
                    combined = combined.copy(
                        requested = requested,
                        plan = null,
                        rootBudgetId = UUID.randomUUID().toString()
                    )
                )
            )
            Json.encodeToString(revised)
        }
        check(dao.saveEdit(expected, text, updated)) {
            "The queued message changed or started while editing."
        }
    }
    suspend fun pause(id: String, paused: Boolean) {
        if (FollowUpProgressStore.canChange(id)) {
            val prompt = if (paused) dao.get(id) else null
            prompt?.let { cancelPreparation(it) }
            dao.pause(id, paused)
            // A rapid resume can hide the intermediate pause from StateFlow.
            prompt?.let { cancelPreparation(it) }
        }
    }
    suspend fun clearSelected(chatId: Int, ids: List<String>): Int {
        val removed = dao.clearSelected(chatId, ids)
        removed.forEach { cancelPreparation(it) }
        if (removed.isNotEmpty()) wake()
        return removed.size
    }

    suspend fun setSelectedPaused(chatId: Int, ids: List<String>, paused: Boolean): Int {
        val changed = dao.setSelectedPaused(chatId, ids, paused)
        if (paused) changed.forEach { cancelPreparation(it) }
        if (changed.isNotEmpty()) wake()
        return changed.size
    }

    suspend fun moveToEdge(id: String, first: Boolean) {
        dao.moveToEdge(id, first)
        wake()
    }

    suspend fun move(id: String, otherId: String) = dao.swap(id, otherId)
    fun pausedProfiles(chatId: Int): Set<String> = preferences.getStringSet("paused_$chatId", emptySet()).orEmpty().toSet()
    fun setPausedProfiles(chatId: Int, uids: Set<String>) {
        // SharedPreferences.commit() blocks until disk I/O completes. Profile pause state
        // is changed from the chat UI, so use apply(): it updates the in-memory value
        // immediately and persists asynchronously without blocking Compose's main thread.
        preferences.edit().putStringSet("paused_$chatId", uids.toSet()).apply()
        wake.update { it + 1 }
    }
}
