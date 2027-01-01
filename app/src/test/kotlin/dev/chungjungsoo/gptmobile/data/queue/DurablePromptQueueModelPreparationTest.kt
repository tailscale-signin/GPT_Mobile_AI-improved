package dev.chungjungsoo.gptmobile.data.queue

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.GatewayJobRecord
import dev.chungjungsoo.gptmobile.data.database.entity.GatewaySubmissionRecord
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayJobSummary
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityTarget
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilities
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayModelPreparationReceipt
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Real Room lease/ownership checks and selected-model preparation, with a captured generation boundary. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DurablePromptQueueModelPreparationTest {
    private lateinit var database: ChatDatabaseV2
    private lateinit var store: GatewayQueueStore
    private lateinit var queue: DurablePromptQueue
    private lateinit var preparation: GatewayModelPreparationRepository
    private val settings = mockk<SettingRepository>()
    private val scopes = mockk<dev.chungjungsoo.gptmobile.data.github.GatewayVerifiedScopeStore>()
    private val availability = mockk<GatewayAvailabilityRepository>(relaxed = true)
    private val coordinator = mockk<AgentRunCoordinator>(relaxed = true)
    private val profile = PlatformV2(uid = "gateway", name = "Accepted gateway", compatibleType = ClientType.LLAMA, apiUrl = "https://queue-model.example/v1", model = "accepted-model", reasoning = true)
    private val selection = GatewayQueuedSelection.capture(profile, profile.model)
    private var currentProfile = profile
    private var features = AppFeatureSettings()
    private var permission = "accepted"
    private var ready = false
    private var reads = 0
    private var discoveries = 0
    private var loads = 0
    private var rejectLoad = false
    private var onRead: suspend () -> Unit = {}
    private var onLoad: suspend () -> Unit = {}
    private val dispatched = mutableListOf<AgentRunRequest>()

    @Before fun open() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        RuntimeEnvironment.getApplication().getSharedPreferences("prompt_queue", Context.MODE_PRIVATE).edit().clear().commit()
        coEvery { scopes.configurationRevision(any()) } returns "original-credential-revision"
        coEvery { settings.fetchPlatformV2s() } answers { listOf(currentProfile) }
        coEvery { settings.getFeatureSettings() } answers { features }
        coEvery { settings.providerActivationRequired(any()) } returns false
        coEvery { settings.providerPermissionRevision(any()) } answers { permission }
        every { coordinator.activeRuns } returns MutableStateFlow(emptyMap())
        every { coordinator.start(any()) } answers { dispatched += firstArg<List<AgentRunRequest>>() }
        store = GatewayQueueStore(database, settings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        preparation = GatewayModelPreparationRepository(
            {
                discoveries++
                GatewayCapabilities(gatewayVersion = "16.0.0", features = mapOf("model_preparation_v1" to JsonPrimitive(true)))
            },
            { selected, mode ->
                reads++
                assertEquals(profile.uid, selected.uid)
                assertEquals(profile.model, selected.model)
                assertEquals(ReasoningMode.OFF, mode)
                onRead()
                ReasoningCapabilityObservation(selected.uid, selected.model, mode, if (ready) ReasoningCapabilityStatus.SUPPORTED else ReasoningCapabilityStatus.UNVERIFIED, "revision", "runtime", 1, if (ready) null else "SELECTED_MODEL_NOT_LOADED", ready, ready)
            },
            { selected, operation ->
                loads++
                assertEquals(profile.uid, selected.uid)
                assertEquals(profile.model, selected.model)
                assertTrue(dispatched.isEmpty())
                onLoad()
                ready = !rejectLoad
                if (rejectLoad) {
                    GatewayModelPreparationReceipt("gptmobile.gateway.model-preparation.v1", operation, selected.model, "LOAD_REJECTED", "NOT_DISPATCHED", false, 0, "UNLOADED")
                } else {
                    GatewayModelPreparationReceipt("gptmobile.gateway.model-preparation.v1", operation, selected.model, "WAITING_FOR_MODEL", "DISPATCHED", true, 1, "LOADING")
                }
            },
            { 0 },
            pause = {},
            maxPolls = 2
        )
        queue = newQueue()
    }

    private fun newQueue() = DurablePromptQueue(database, mockk(relaxed = true), settings, coordinator, RuntimeEnvironment.getApplication(), store, availability, scopes, preparation, dagger.Lazy { mockk(relaxed = true) })

    @After fun close() = database.close()

    private suspend fun claim(tools: ChatMcpToolConfig = ChatMcpToolConfig(reasoning = false)): Pair<GatewaySubmissionRecord, AgentRunRequest> {
        val initial = ChatRoomV2(title = "Queued model preparation", enabledPlatform = listOf(profile.uid), conversationMode = ConversationMode.GATEWAY)
        val room = initial.copy(id = database.chatRoomDao().addChatRoom(initial).toInt())
        features = features.copy(conversationGateway = features.conversationGateway + (room.id to selection))
        val accepted = PendingPromptPayload(profileUids = listOf(profile.uid), models = mapOf(profile.uid to profile.model), tools = tools, gateway = selection)
        val prompt = PendingPrompt(UUID.randomUUID().toString(), room.id, "Accepted exact-model prompt", Json.encodeToString(accepted), 0)
        database.pendingPromptDao().enqueue(prompt)
        val result = requireNotNull(
            store.persist(
                requireNotNull(database.pendingPromptDao().get(prompt.id)),
                emptyList(),
                PersistAgentTurnRequest(room, MessageV2(chatId = room.id, content = prompt.text, platformType = null), listOf(AgentRunDraft(UUID.randomUUID().toString(), profile.uid, profile.compatibleType.name, profile.model)), mapOf(profile.uid to profile.model), queuedPromptId = prompt.id)
            )
        )
        val lease = database.gatewayJobDao().queuedDispatches().single { it.runId == result.runs.single().runId }
        return lease to requireNotNull(store.resumedRequest(lease, profile))
    }

    private fun observation(sleeping: Boolean = false) = GatewayAvailability(
        if (sleeping) GatewayAvailabilityStatus.MODEL_UNAVAILABLE else GatewayAvailabilityStatus.ONLINE,
        gatewayProfileUid = profile.uid,
        conversationSyncSupported = true,
        observedAtElapsedMillis = SystemClock.elapsedRealtime(),
        failureCode = if (sleeping) "SELECTED_MODEL_NOT_LOADED" else null
    )

    private suspend fun settledStart(dispatcher: DurablePromptQueue, lease: GatewaySubmissionRecord, request: AgentRunRequest): GatewayQueuedChatState = withTimeout(5_000) {
        var state = dispatcher.startGatewayTurn(lease, request, observation())
        while (state.state == GatewayQueuedState.PREPARING) {
            delay(1)
            state = dispatcher.startGatewayTurn(lease, request, observation())
        }
        state
    }

    private val galleryTools = ChatMcpToolConfig(
        galleryOnly = true,
        profileReasoningPreferences = mapOf(profile.uid to ProfileReasoningPreference(ReasoningMode.ON)),
        webSearch = WebSearchOptions(query = "Mars", maxCostMicrousd = 0L)
    )

    private fun observeGalleryGateway() {
        every { settings.observeFeatureSettings() } returns flowOf(features)
        every { settings.observePlatformV2s() } returns flowOf(listOf(profile))
        every { availability.observeQueued(any()) } answers {
            val targets = firstArg<List<GatewayAvailabilityTarget>>()
            val unavailable = observation(sleeping = true).copy(failureCode = "SELECTED_MODEL_NOT_AVAILABLE")
            flowOf(targets.associate { it.profileUid to unavailable })
        }
    }

    @Test fun queuedGalleryStartsOnceWithoutASelectedModelLoad() = runBlocking {
        val room = ChatRoomV2(title = "Photo search", enabledPlatform = listOf(profile.uid), conversationMode = ConversationMode.GATEWAY)
        val chatId = database.chatRoomDao().addChatRoom(room).toInt()
        features = features.copy(conversationGateway = mapOf(chatId to selection))
        val payload = PendingPromptPayload(
            profileUids = listOf(profile.uid),
            models = mapOf(profile.uid to profile.model),
            tools = galleryTools,
            gateway = selection
        )
        val text = "Show me pictures of Mars"
        database.pendingPromptDao().enqueue(PendingPrompt("gallery", chatId, text, Json.encodeToString(payload), 1))
        val chats = mockk<ChatRepository>()
        coEvery { chats.fetchMessagesV2(chatId) } returns emptyList()
        coEvery { chats.fetchChatPlatformModels(chatId) } returns payload.models
        val dispatcher = DurablePromptQueue(database, chats, settings, coordinator, RuntimeEnvironment.getApplication(), store, availability, scopes, preparation, dagger.Lazy { mockk() })
        observeGalleryGateway()
        val observer = launch { dispatcher.observeDispatches() }
        try {
            withTimeout(10_000) { while (dispatched.isEmpty()) delay(10) }
            verify(atLeast = 1) { availability.observeQueued(match { targets -> targets.any { it.gatewayProfileUid == profile.uid } }) }
            val request = dispatched.single()
            assertEquals(text, request.userMessages.last().content)
            assertEquals(galleryTools, request.chatToolConfig)
            val lease = database.gatewayJobDao().queuedDispatches().single()
            assertEquals(request.runId, lease.runId)
            assertEquals(GatewayQueuedState.SENDING, dispatcher.startGatewayTurn(lease, request, observation()).state)
            assertEquals(listOf(request), dispatched)
            assertEquals(0, discoveries + reads + loads)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun restoredGalleryKeepsItsLeaseAndWebRestrictionsWithoutPreparingInference() = runBlocking {
        val (lease, original) = claim(galleryTools)
        observeGalleryGateway()
        val restarted = newQueue()
        val observer = launch { restarted.observeDispatches() }
        try {
            withTimeout(10_000) { while (dispatched.isEmpty()) delay(10) }
            verify(atLeast = 1) { availability.observeQueued(match { targets -> targets.any { it.gatewayProfileUid == profile.uid } }) }
            assertEquals(listOf(original), dispatched)
            assertEquals(galleryTools, dispatched.single().chatToolConfig)
            assertEquals(lease, database.gatewayJobDao().queuedDispatches().single())
            assertEquals(0, discoveries + reads + loads)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun galleryCannotDispatchWithStaleEvidenceChangedToolsOrAPausedProfile() = runBlocking {
        val (lease, request) = claim(galleryTools)
        val stale = observation()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(21))
        assertEquals(GatewayQueuedState.WAITING_FOR_GATEWAY, queue.startGatewayTurn(lease, request, stale).state)
        val foreign = observation().copy(gatewayProfileUid = "other")
        assertEquals(GatewayQueuedState.WAITING_FOR_GATEWAY, queue.startGatewayTurn(lease, request, foreign).state)
        val changed = request.copy(chatToolConfig = galleryTools.copy(galleryOnly = false))
        assertEquals(GatewayQueuedState.BLOCKED, queue.startGatewayTurn(lease, changed, observation()).state)
        RuntimeEnvironment.getApplication().getSharedPreferences("prompt_queue", Context.MODE_PRIVATE).edit().putStringSet("paused_${lease.chatId}", setOf(profile.uid)).commit()
        assertEquals(GatewayQueuedState.BLOCKED, queue.startGatewayTurn(lease, request, observation()).state)
        assertTrue(dispatched.isEmpty())
        assertEquals(lease, database.gatewayJobDao().queuedDispatches().single())
        assertEquals(0, discoveries + reads + loads)
    }

    @Test fun unrelatedSavedToolWaitDoesNotBlockModelPreparationOrCauseDuplicateDispatch() = runBlocking {
        val (lease, request) = claim()
        val saved = GatewayJobSummary("older-job", "generation", title = "Test all tools", model = profile.model, state = "needs_attention", phase = "waiting_for_client_tool", acceptedAt = 1.0)
        val history = GatewayJobRecord("older", "installation", "principal", saved.jobKind, saved.jobId, null, profile.uid, profile.apiUrl, profile.uid, Json.encodeToString(saved), 1)
        database.gatewayJobDao().saveJobs(listOf(history))
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, request).state)
        settledStart(queue, lease, request)
        assertEquals(listOf(request), dispatched)
        assertEquals(history, database.gatewayJobDao().job(history.key))
    }

    @Test fun acceptedLeasePreparesItsFrozenModelThenFreshReadinessStartsTheSameRunOnce() = runBlocking {
        val (lease, request) = claim()
        val first = queue.startGatewayTurn(lease, request, observation(sleeping = true))
        assertEquals(GatewayQueuedState.PREPARING, first.state)
        withTimeout(5_000) { while (reads < 2) delay(1) }
        assertEquals(1, loads)
        assertEquals(2, reads)
        assertTrue(dispatched.isEmpty())
        assertEquals(lease, database.gatewayJobDao().queuedDispatches().single())
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, request).state)
        settledStart(queue, lease, request)
        assertEquals(listOf(request), dispatched)
        assertEquals(1, loads)
        assertEquals(2, reads)
        assertEquals(request.runId, database.agentRunDao().getById(request.runId)?.runId)
    }

    @Test fun serverQueueSupportCannotSkipTheAcceptedReasoningMode() = runBlocking {
        val tools = ChatMcpToolConfig(profileReasoningPreferences = mapOf(profile.uid to ProfileReasoningPreference(ReasoningMode.OFF)))
        val (lease, request) = claim(tools)
        val first = queue.startGatewayTurn(lease, request, observation().copy(canQueueSelectedModel = true))
        assertEquals(GatewayQueuedState.PREPARING, first.state)
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, request).state)
        assertEquals(2, reads)
        assertEquals(listOf(request), dispatched)
    }

    @Test fun lostLocalStartRetriesOnlyTheOriginalUnclaimedRunWithoutADeferredOwner() = runBlocking {
        val (lease, request) = claim()
        val online = observation()
        ready = true
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, request).state)
        coEvery { coordinator.withChatGate<Unit>(lease.chatId, any()) } coAnswers { secondArg<suspend () -> Unit>()() }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(16))
        every { coordinator.hasActiveRuns(lease.chatId) } returns true
        queue.recoverUnclaimedStart(lease)
        queue.startGatewayTurn(lease, request, online)
        assertEquals(listOf(request), dispatched)
        every { coordinator.hasActiveRuns(lease.chatId) } returns false
        queue.recoverUnclaimedStart(lease)
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, request).state)
        assertEquals(listOf(request, request), dispatched)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(16))
        database.gatewayJobDao().insertSubmission(lease.copy(commandId = "unknown-generation", state = "OUTCOME_UNKNOWN"))
        queue.recoverUnclaimedStart(lease)
        queue.startGatewayTurn(lease, request, observation())
        assertEquals(2, dispatched.size)
        assertFalse(store.ownsUnstartedTurn(lease))
    }

    @Test fun availabilityFailureResubscribesAndStartsSavedRunOnceWithoutAnotherTap() = runBlocking {
        val (lease, request) = claim(ChatMcpToolConfig(reasoning = null))
        every { settings.observeFeatureSettings() } returns flowOf(features)
        every { settings.observePlatformV2s() } returns flowOf(listOf(profile))
        var attempts = 0
        every { availability.observeQueued(any()) } answers {
            val target = firstArg<List<GatewayAvailabilityTarget>>().single()
            flow {
                if (++attempts == 1) throw IOException("temporary readiness failure")
                emit(mapOf(target.profileUid to observation().copy(canQueueSelectedModel = true)))
            }
        }
        val observer = launch { queue.observeDispatches() }
        try {
            withTimeout(10_000) { while (dispatched.isEmpty()) delay(10) }
            assertEquals(listOf(request), dispatched)
            assertEquals(2, attempts)
            assertEquals(lease, database.gatewayJobDao().queuedDispatches().single())
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun failedTranscriptReadStillReconcilesTheSavedJob() = runBlocking {
        val (lease, _) = claim()
        val unavailable = mockk<GatewayQueueStore>()
        coEvery { unavailable.refresh(lease) } throws IOException("offline")
        val dispatcher = DurablePromptQueue(database, mockk(), settings, coordinator, RuntimeEnvironment.getApplication(), unavailable, availability, scopes, preparation, dagger.Lazy { mockk() })
        dispatcher.recoverSavedResult(lease)
        coVerify(exactly = 1) { coordinator.recoverInterruptedGatewayRuns() }
        assertTrue(dispatched.isEmpty())
    }

    @Test fun aPauseWhileLoadingQueuedHistoryWaitsForResumeThenDispatchesExactlyOnce() = runBlocking {
        val room = ChatRoomV2(title = "Queued message", enabledPlatform = listOf(profile.uid))
        val chatId = database.chatRoomDao().addChatRoom(room).toInt()
        val payload = PendingPromptPayload(profileUids = listOf(profile.uid), models = mapOf(profile.uid to profile.model))
        val prompt = PendingPrompt("waiting", chatId, "Next question", Json.encodeToString(payload), 1)
        database.pendingPromptDao().enqueue(prompt)
        every { settings.observeFeatureSettings() } returns flowOf(features)
        every { settings.observePlatformV2s() } returns flowOf(listOf(profile))
        every { availability.observeQueued(any()) } returns flowOf(emptyMap())
        val chats = mockk<ChatRepository>()
        val dispatcher = DurablePromptQueue(database, chats, settings, coordinator, RuntimeEnvironment.getApplication(), store, availability, scopes, preparation, dagger.Lazy { mockk() })
        var prepared = false
        coEvery { chats.fetchMessagesV2(chatId) } returns emptyList()
        coEvery { chats.fetchChatPlatformModels(chatId) } answers {
            if (!prepared) {
                dispatcher.setPausedProfiles(chatId, setOf(profile.uid))
                prepared = true
            }
            payload.models
        }
        coEvery { chats.persistAgentTurn(any()) } coAnswers {
            database.agentPersistenceDao().persistAgentTurn(firstArg())
        }
        val observer = launch { dispatcher.observeDispatches() }
        try {
            withTimeout(5_000) { while (!prepared) delay(1) }
            coVerify(exactly = 0) { chats.persistAgentTurn(any()) }
            assertEquals(prompt.id, database.pendingPromptDao().firstPending(chatId)?.id)
            dispatcher.setPausedProfiles(chatId, emptySet())
            withTimeout(5_000) { while (dispatched.isEmpty()) delay(1) }
            assertEquals(prompt.text, dispatched.single().userMessages.last().content)
            assertTrue(database.pendingPromptDao().pendingForChat(chatId).isEmpty())
            coVerify(exactly = 1) { chats.persistAgentTurn(any()) }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun pausedProfileBeforePreparationCannotLoadOrDispatch() = runBlocking {
        val (lease, request) = claim()
        RuntimeEnvironment.getApplication().getSharedPreferences("prompt_queue", Context.MODE_PRIVATE).edit().putStringSet("paused_${lease.chatId}", setOf(profile.uid)).commit()
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(0, discoveries)
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
    }

    @Test fun cancelledLeaseWhileMetadataIsInFlightStopsBeforeModelLoad() = runBlocking {
        val (lease, request) = claim()
        onRead = { assertTrue(store.cancelUnsubmitted(lease.chatId)) }
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
        assertEquals("CANCELED", database.agentRunDao().getById(request.runId)?.status)
    }

    @Test fun profileChangeWhileMetadataIsInFlightCannotLoadOldOrReplacementModel() = runBlocking {
        val (lease, request) = claim()
        onRead = { currentProfile = profile.copy(token = "changed-credential", model = "replacement-model") }
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
        assertEquals(lease, database.gatewayJobDao().queuedDispatches().single())
    }

    @Test fun revokedPermissionBeforeLoadCannotStartAnAcceptedPrompt() = runBlocking {
        val (lease, request) = claim()
        onRead = { permission = "revoked" }
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
    }

    @Test fun cancellationAfterModelLoadCannotStartGeneration() = runBlocking {
        val (lease, request) = claim()
        onLoad = { assertTrue(store.cancelUnsubmitted(lease.chatId)) }
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(1, loads)
        assertTrue(dispatched.isEmpty())
        assertEquals("CANCELED", database.agentRunDao().getById(request.runId)?.status)
    }

    @Test fun startedOrUnknownGenerationCannotEnterModelPreparation() = runBlocking {
        val (lease, request) = claim()
        val run = requireNotNull(database.agentRunDao().getById(request.runId))
        for (started in listOf(run.copy(startedAt = 1), run.copy(status = "RUNNING"), run.copy(gatewayJobId = "existing-remote-generation"))) {
            database.agentRunDao().upsert(started)
            assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        }
        database.agentRunDao().upsert(run)
        database.gatewayJobDao().insertSubmission(lease.copy(commandId = "unknown-generation", state = "OUTCOME_UNKNOWN"))
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        assertEquals(0, discoveries)
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
    }

    @Test fun undispatchedRestartKeepsTheOriginalAcceptedRunAndReasoning() = runBlocking {
        val (lease, original) = claim()
        val run = requireNotNull(database.agentRunDao().getById(original.runId))
        database.agentRunDao().upsert(run.copy(status = "INTERRUPTED", completedAt = 1, terminalError = "SERVICE_STOPPED"))
        val restarted = requireNotNull(store.resumedRequest(lease, profile))
        assertEquals(original, restarted)
        assertEquals(GatewayQueuedState.SENDING, settledStart(queue, lease, restarted).state)
        assertEquals(1, loads)
        assertEquals(listOf(original), dispatched)
        assertFalse(dispatched.single().platform.reasoning)
        verify(exactly = 1) { coordinator.start(listOf(restarted)) }
    }

    @Test fun definitiveRejectionSurvivesRepeatedReadinessAndRestartUntilExplicitRetry() = runBlocking {
        val (lease, request) = claim()
        rejectLoad = true
        assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, lease, request).state)
        val blocked = database.gatewayJobDao().queuedDispatches().single()
        assertEquals(GatewayQueueStore.MODEL_PREPARATION_BLOCKED, blocked.receipt)
        repeat(3) {
            assertEquals(GatewayQueuedState.BLOCKED, settledStart(queue, blocked, request).state)
            assertEquals(GatewayQueuedState.BLOCKED, settledStart(newQueue(), blocked, request).state)
        }
        assertEquals(1, loads)
        assertEquals(1, discoveries)
        assertTrue(dispatched.isEmpty())
        assertTrue(store.resumeModelPreparation(blocked))
        rejectLoad = false
        val resumed = database.gatewayJobDao().queuedDispatches().single()
        assertEquals(GatewayQueuedState.SENDING, settledStart(newQueue(), resumed, request).state)
        assertEquals(2, loads)
        assertEquals(listOf(request), dispatched)
    }

    @Test fun preparationRetryCannotClearAReplacedLeaseOrChangedRunOwner() = runBlocking {
        val (lease, request) = claim()
        assertTrue(store.blockModelPreparation(lease))
        val blocked = database.gatewayJobDao().queuedDispatches().single()
        assertFalse(store.resumeModelPreparation(lease))
        val replacement = blocked.copy(fingerprint = "changed-lease")
        database.gatewayJobDao().saveSubmission(replacement)
        assertFalse(store.resumeModelPreparation(blocked))
        assertEquals(replacement, database.gatewayJobDao().queuedDispatches().single())
        database.gatewayJobDao().saveSubmission(blocked)
        database.agentPersistenceDao().updateMessage(request.assistantMessage.copy(ownershipFence = request.assistantMessage.ownershipFence + 1))
        assertFalse(store.resumeModelPreparation(blocked))
        assertEquals(blocked, database.gatewayJobDao().queuedDispatches().single())
        assertEquals(0, loads)
    }

    @Test fun preparationRetryCannotClearStartedRestoredOrUnknownGeneration() = runBlocking {
        val (lease, request) = claim()
        assertTrue(store.blockModelPreparation(lease))
        val blocked = database.gatewayJobDao().queuedDispatches().single()
        val run = requireNotNull(database.agentRunDao().getById(request.runId))
        for (changed in listOf(run.copy(startedAt = 1), run.copy(status = "RUNNING"), run.copy(gatewayJobId = "saved-generation"), run.copy(terminalError = "BACKUP_RESTORED"))) {
            database.agentRunDao().upsert(changed)
            assertFalse(store.resumeModelPreparation(blocked))
            assertEquals(blocked, database.gatewayJobDao().queuedDispatches().single())
        }
        database.agentRunDao().upsert(run)
        database.gatewayJobDao().insertSubmission(lease.copy(commandId = "unknown-generation", state = "OUTCOME_UNKNOWN"))
        assertFalse(store.resumeModelPreparation(blocked))
        assertEquals(blocked, database.gatewayJobDao().queuedDispatches().single())
        assertEquals(0, loads)
        assertTrue(dispatched.isEmpty())
    }
}
