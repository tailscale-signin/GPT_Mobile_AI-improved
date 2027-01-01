package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.AgentRunNotice
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn
import dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerRevisionTarget
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.chat.ConversationReadStateStore
import dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.snapshotLatestAssistantRevision
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSourceImpl
import dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelStatus
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepositoryImpl
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelStartupTest {
    // Main.immediate can collect cached repository flows before the constructor returns.
    // A StandardTestDispatcher would postpone that work and conceal the startup crash.
    private val dispatcher = UnconfinedTestDispatcher()
    private val store = ViewModelStore()
    private val viewModelJobs = mutableListOf<Job>()
    private val repository = mockk<ChatRepository>(relaxed = true)
    private val localModels = mockk<LocalModelRepository>(relaxed = true)
    private val catalog = mockk<ModelCatalogRepository>(relaxed = true)
    private val coordinator = mockk<AgentRunCoordinator>(relaxed = true)
    private val messages = MutableStateFlow<List<MessageV2>>(emptyList())
    private val runs = MutableStateFlow<List<AgentRun>>(emptyList())
    private val waitDeadlines = MutableStateFlow<List<ProviderWaitDeadline>>(emptyList())
    private val activeRuns = MutableStateFlow<Map<String, ActiveAgentRun>>(emptyMap())
    private var profiles = (1..3).map { PlatformV2(uid = "profile-$it", name = "Profile $it", enabled = true, model = "model-$it") }
    private val features = AppFeatureSettings(
        automaticConversationTitles = false,
        profileAttributionColors = dev.chungjungsoo.gptmobile.data.model.ProfileColorRegistry.ensure(emptyMap(), profiles.map { it.uid })
    )

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { localModels.observeAll() } returns flowOf(emptyList())
        coEvery { catalog.getCachedVisibleEntries() } returns emptyList()
        every { coordinator.activeRuns } returns activeRuns
        every { coordinator.streamMessages } returns MutableStateFlow(emptyMap())
        every { coordinator.notices } returns MutableSharedFlow<AgentRunNotice>()
        coEvery { coordinator.gatewayConversationWriteBlocker(any()) } returns null
        // A fresh chat has no retained handoff; relaxed mocks otherwise invent a binding and queue the send.
        coEvery { coordinator.pendingGatewayClientHandoff(any(), any(), any(), any()) } returns null
        coEvery { coordinator.gatewayOwnsConversation(any()) } returns false
        coEvery { coordinator.gatewayOwnsRequest(any()) } returns false
    }

    @After fun cleanup() = runTest(dispatcher) {
        try {
            clearViewModels()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun clearViewModels() = withContext(NonCancellable) {
        // Clearing cancels the scopes but real IO can still be returning. Keep
        // the current Main delegate and Room connection until every owner ends.
        store.clear()
        viewModelJobs.joinAll()
        viewModelJobs.clear()
    }

    @Test fun freshStandardChatHandlesImmediateEmptyRunEmission() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, combined = false)
        assertFalse(model.freshStartupDestination)
        assertEquals(0, model.chatRoom.value.id)
        assertTrue(model.combinedFailures.value.isEmpty())
        assertTrue(model.loadingStates.value.all { it == ChatViewModel.LoadingState.Idle })
    }

    @Test fun startupRestoresTheExactLastProfileAndAlwaysDefaultsToSingle() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true, testFeatures = features.copy(lastChatMode = ConversationMode.COMBINED, lastChatProfileUids = listOf("profile-2", "profile-3")))
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        assertEquals(dev.chungjungsoo.gptmobile.data.model.NewChatType.SINGLE, model.startupSelection.value.mode)
        assertEquals(listOf("profile-2"), model.activePlatformUids.value)
        assertEquals(ConversationMode.STANDARD, model.chatRoom.value.conversationMode)
        assertFalse(model.startupFirstTurnAccepted.value)
        coVerify(exactly = 0) { repository.createDraftChat(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun firstResumeSharesPendingStartupProfilesButLaterResumesRecheckNetworkBindings() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val settings = mockk<SettingRepository>(relaxed = true)
        val connections = mockk<ToolConnectionRepository>(relaxed = true)
        coEvery { connections.listBindingsWithConnections(any()) } returns emptyList()
        val pending = CompletableDeferred<List<PlatformV2>>()
        val model = createViewModel(chatId = 0, startup = true, settings = settings, profileLoad = pending, toolConnections = connections)
        assertTrue(model.freshStartupDestination)
        assertFalse(model.startupSelection.value.ready)
        model.refreshLocalNetworkRequirement()
        runCurrent()
        coVerify(exactly = 1) { settings.fetchPlatformV2s() }
        pending.complete(profiles)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        runCurrent()
        assertFalse(model.needsLocalNetworkAccess.value)
        coVerify(exactly = 1) { connections.listBindingsWithConnections("profile-1") }
        // An unreadable binding after returning from settings still requires permission.
        coEvery { connections.listBindingsWithConnections("profile-1") } throws IllegalStateException("Unavailable")
        model.refreshLocalNetworkRequirement()
        withTimeout(5_000) { model.needsLocalNetworkAccess.first { it } }
        coVerify(exactly = 2) { connections.listBindingsWithConnections("profile-1") }
    }

    @Test fun startupLoadsToolsOnceForTheRestoredProfileAndRefreshesOnChange() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val connections = mockk<ToolConnectionRepository>(relaxed = true)
        coEvery { connections.getAllConnections() } returns emptyList()
        coEvery { connections.listBindingsByProfile(any()) } returns emptyList()
        profiles = profiles.map { it.copy(disableRemoteTools = it.uid == "profile-1") }
        val pending = CompletableDeferred<List<PlatformV2>>()
        val model = createViewModel(
            chatId = 0,
            startup = true,
            profileLoad = pending,
            toolConnections = connections,
            testFeatures = features.copy(lastChatProfileUids = listOf("profile-2"))
        )
        runCurrent()
        coVerify(exactly = 0) { connections.getAllConnections() }
        pending.complete(profiles)
        // The connection read runs on real IO, so wait with a wall-clock timeout.
        suspend fun awaitWebSearch(enabled: Boolean) = withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                model.availableChatTools.first { tools -> tools.any { it.id == "web_search" && it.isEnabled == enabled } }
            }
        }
        awaitWebSearch(true)
        coVerify(exactly = 1) { connections.getAllConnections() }
        coVerify(exactly = 1) { connections.listBindingsByProfile("profile-2") }
        model.selectStartupProfile("profile-1")
        awaitWebSearch(false)
        coVerify(exactly = 2) { connections.getAllConnections() }
        coVerify(exactly = 1) { connections.listBindingsByProfile("profile-1") }
    }

    @Test fun localCatalogLoadsOnlyWhenTheModelPickerSubscribesAndSurvivesReopening() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val installed = LocalModel("offline", "revision", "model.gguf", "models", 1024L, LocalModelStatus.READY)
        val downloads = MutableStateFlow(listOf(installed))
        every { localModels.observeAll() } returns downloads
        coEvery { catalog.getCachedVisibleEntries() } returns listOf(
            CatalogEntry(id = "offline", displayName = "Offline model"),
            CatalogEntry(id = "new", displayName = "New model")
        )
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        runCurrent()
        coVerify(exactly = 0) { catalog.getCachedVisibleEntries() }
        withTimeout(5_000) { model.downloadedLocalModels.first { rows -> rows.singleOrNull()?.displayName == "Offline model" } }
        advanceTimeBy(5_001)
        runCurrent()
        downloads.value = listOf(installed.copy(catalogEntryId = "new"))
        withTimeout(5_000) { model.downloadedLocalModels.first { rows -> rows.singleOrNull()?.displayName == "New model" } }
        coVerify(exactly = 1) { catalog.getCachedVisibleEntries() }
        coVerify(exactly = 0) { catalog.getVisibleEntries() }
    }

    @Test fun unreadableCatalogLeavesInstalledModelIdsUsableWithoutFetchingRemoteData() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val installed = LocalModel("imported", "revision", "custom.gguf", "models", 1024L, LocalModelStatus.READY)
        every { localModels.observeAll() } returns flowOf(listOf(installed))
        coEvery { catalog.getCachedVisibleEntries() } throws IllegalStateException("Unavailable")
        val model = createViewModel(chatId = 0, startup = true)
        val rows = withTimeout(5_000) { model.downloadedLocalModels.first { it.isNotEmpty() } }
        runCurrent()
        assertEquals("imported", rows.single().displayName)
        coVerify(exactly = 1) { catalog.getCachedVisibleEntries() }
        coVerify(exactly = 0) { catalog.getVisibleEntries() }
    }

    @Test fun startupPrivacyLocksAnAutosavedDraftAndSurvivesModeChanges() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        model.question.edit { append("Keep my draft") }
        Snapshot.sendApplyNotifications()
        advanceTimeBy(300)
        runCurrent()
        withTimeout(5_000) { model.chatRoom.first { it.id == 7 } }
        model.setStartupPrivacy(true)
        runCurrent()
        assertTrue(model.startupSelection.value.privacySelected)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        coVerify { repository.configureEmptyChat(match { it.id == 7 && it.privacyModeLocked }, any()) }
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.MULTI_CHAT)
        runCurrent()
        model.setStartupPrivacy(false)
        assertTrue(model.startupSelection.value.privacySelected)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        assertEquals("Keep my draft", model.question.text.toString())
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun ordinaryStartupDoesNotInheritAnOldDevicePrivacyPreference() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val privacy = mockk<dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore>()
        every { privacy.state } returns MutableStateFlow(dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState(enabled = true))
        val model = createViewModel(chatId = 0, startup = true, privacyMode = privacy)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        assertFalse(model.startupSelection.value.privacySelected)
        assertFalse(model.chatRoom.value.privacyModeLocked)
        model.setComposerPrivacy(true)
        assertTrue(model.startupSelection.value.privacySelected)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        verify(exactly = 0) { privacy.requestEnabled(any()) }
    }

    @Test fun privateShortcutStartsWithAFreshProtectedDraftWithoutChangingTheDefault() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val state = SavedStateHandle(mapOf("chatRoomId" to 0, "startup" to true, "startupPrivate" to true, "enabledPlatforms" to ""))
        val pending = CompletableDeferred<List<PlatformV2>>()
        val model = createViewModel(chatId = 0, combined = false, startup = true, restoredState = state, profileLoad = pending)
        assertTrue(model.freshStartupDestination)
        assertFalse(model.startupSelection.value.ready)
        assertTrue(model.startupSelection.value.privacySelected)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        pending.complete(profiles)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        assertTrue(model.startupSelection.value.privacySelected)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        assertTrue(model.question.text.isEmpty())
        model.setComposerPrivacy(false)
        assertFalse(model.startupSelection.value.privacySelected)
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun emptySavedChatAcceptsALockAndDoesNotLoseItsUnsentDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(combined = false) {
            coEvery { repository.configureEmptyChat(any(), any()) } answers { firstArg<ChatRoomV2>() }
        }
        withTimeout(5_000) { model.isLoaded.first { it } }
        model.setComposerPrivacy(true)
        runCurrent()
        assertTrue(model.chatRoom.value.privacyModeLocked)
        assertEquals("Saved draft", model.question.text.toString())
        model.setComposerPrivacy(false)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        coVerify(exactly = 1) { repository.configureEmptyChat(match { it.id == 7 && it.privacyModeLocked }, any()) }
    }

    @Test fun temporaryChatDoesNotSelectPrivacyAndPrivacyCanBeEnabledIndependently() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) { model.startupSelection.first { it.ready } }
        coEvery { repository.updateTemporary(any(), true) } answers { firstArg<ChatRoomV2>().copy(isTemporary = true) }
        model.setTemporary(true)
        runCurrent()
        assertTrue(model.chatRoom.value.isTemporary)
        assertFalse(model.startupSelection.value.privacySelected)
        model.setStartupPrivacy(true)
        assertTrue(model.chatRoom.value.isTemporary)
        assertTrue(model.chatRoom.value.privacyModeLocked)
        model.setStartupPrivacy(false)
        assertFalse(model.chatRoom.value.privacyModeLocked)
        assertTrue(model.chatRoom.value.isTemporary)
    }

    @Test fun startupDoesNotReplaceADeletedLastProfileAndKeepsTheDraftOnSend() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true, testFeatures = features.copy(lastChatProfileUids = listOf("deleted-profile")))
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.question.edit { append("Keep this question") }
        model.askQuestion()
        assertEquals(listOf("deleted-profile"), model.startupSelection.value.profileUids)
        assertTrue(model.startupSelection.value.notice.orEmpty().contains("unavailable"))
        assertEquals("Keep this question", model.question.text.toString())
        assertFalse(model.startupFirstTurnAccepted.value)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun startupModeAndProfileChangesKeepTheSameComposerAndPersistTheLastProfile() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val settings = mockk<SettingRepository>(relaxed = true)
        val model = createViewModel(chatId = 0, startup = true, settings = settings)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        val originalComposer = model.question
        val prompt = "Long draft ".repeat(1_000)
        model.question.edit { append(prompt) }
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.MULTI_CHAT)
        model.selectStartupProfile("profile-2")
        assertEquals(listOf("profile-1", "profile-2"), model.activePlatformUids.value)
        assertEquals("profile-2", settings.getFeatureSettings().lastChatProfileUids.first())
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.COMBINED)
        assertEquals(ConversationMode.COMBINED, model.chatRoom.value.conversationMode)
        assertTrue(originalComposer === model.question)
        assertEquals(prompt, model.question.text.toString())
        assertFalse(model.startupFirstTurnAccepted.value)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun researchInheritsTheProfileSelectedInNewChatForProcessingAndWriting() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val plugin = ToolPluginId.DEEP_RESEARCH
        val enabled = features.copy(ultraIntelligenceEnabled = true)
            .withToolPluginEnabled(plugin, true)
            .withProfileToolPluginEnabled("profile-1", plugin, true)
            .withProfileToolPluginEnabled("profile-2", plugin, true)
        val repositorySettings = mockk<SettingRepository>(relaxed = true)
        val model = createViewModel(chatId = 0, startup = true, testFeatures = enabled, settings = repositorySettings)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.selectStartupProfile("profile-2")
        model.chooseStartupMode(NewChatType.RESEARCH)
        assertEquals(listOf("profile-2"), model.startupSelection.value.profileUids)
        assertEquals(listOf("profile-2"), model.activePlatformUids.value)
        val targets = listOf(2, 5, 10, 30, 100, 100)
        assertEquals(targets.size, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).forEachIndexed { index, level ->
            val previous = model.activePlatformUids.value.single()
            val chosen = if (previous == "profile-2") "profile-1" else "profile-2"
            val draft = requireNotNull(model.chatToolConfig.value.research).withEffortPreset(level)
            model.setConversationResearch(draft)
            model.selectStartupProfile(chosen)
            model.selectStartupProfile(previous)
            assertEquals(listOf(chosen), model.activePlatformUids.value)
            assertEquals(listOf(chosen), model.startupSelection.value.profileUids)
            assertEquals(listOf(chosen), model.chatRoom.value.activePlatform)
            val current = repositorySettings.getFeatureSettings()
            assertEquals(listOf(chosen), current.lastChatProfileUids)
            val tools = model.chatToolConfig.value
            val choice = requireNotNull(tools.research)
            assertEquals(draft, choice)
            assertEquals(level, tools.intelligenceEffort)
            assertEquals(ResearchContentScope.WEB_ONLY, choice.scope)
            val active = profiles.single { it.uid == chosen }
            val sourceGoal = effectiveResearchPlan(current, chosen, choice).sourceGoal
            assertEquals(targets[index], sourceGoal)
            assertNull(model.startupSelectionBlocker(model.startupSelection.value, profiles.associateBy { it.uid }, current, tools))
            val restricted = active.copy(disableRemoteTools = true)
            assertTrue(model.startupSelectionBlocker(model.startupSelection.value, mapOf(chosen to restricted), current, tools).orEmpty().contains("Network tools"))
            val options = ResearchIntelligenceResolver.resolve(current, 0, tools)
            val accepted = ResearchIntelligencePolicy.freeze(options.settings, active, profiles, emptySet(), 1000, sourceGoal = sourceGoal)
            assertEquals(chosen, accepted.worker.profileUid)
            assertEquals(chosen, accepted.writer.profileUid)
            assertEquals(targets[index], accepted.sourceGoal)
            assertFalse(accepted.cloudProcessingAllowed)
        }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun restoringOrChangingParticipantsDoesNotTurnDisabledResearchBackOn() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val plugin = ToolPluginId.DEEP_RESEARCH
        val options = MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY, intelligence = ResearchIntelligenceSettings.forNewResearch())
            .withEffortPreset(IntelligenceEffort.ULTRA).copy(researchToggle = false)
        val restored = SavedStateHandle(
            mapOf(
                "chatRoomId" to 0,
                "enabledPlatforms" to "",
                "startup" to true,
                "startupChatMode" to NewChatType.RESEARCH.name,
                "startupProfileUids" to listOf("profile-2"),
                "startupResearchSelection" to kotlinx.serialization.json.Json.encodeToString(MultiSearchResearchSelection.serializer(), options)
            )
        )
        val enabled = features.copy(ultraIntelligenceEnabled = true).withToolPluginEnabled(plugin, true)
        val model = createViewModel(chatId = 0, startup = true, testFeatures = enabled, restoredState = restored)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        assertEquals(options, model.chatToolConfig.value.research)
        model.selectStartupProfile("profile-1")
        model.selectStartupProfile("profile-2")
        assertEquals(listOf("profile-1"), model.activePlatformUids.value)
        assertEquals(options, model.chatToolConfig.value.research)
        assertTrue(model.startupSelection.value.notice.orEmpty().contains("Research is off"))
        model.chooseStartupMode(NewChatType.SINGLE)
        assertNull(model.chatToolConfig.value.research)
        model.chooseStartupMode(NewChatType.RESEARCH)
        assertEquals(options.copy(researchToggle = true), model.chatToolConfig.value.research)
        model.setConversationResearch(options)
        model.startNewResearchQuestion()
        assertEquals(options.copy(researchToggle = true), model.chatToolConfig.value.research)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun researchStartupLinksDepthAndSourcesWithoutDispatchingOrChangingTheClock() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val plugin = dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH
        val enabled = features.withToolPluginEnabled(plugin, true).withProfileToolPluginEnabled("profile-1", plugin, true)
        val model = createViewModel(chatId = 0, startup = true, testFeatures = enabled)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH)
        val initial = requireNotNull(model.chatToolConfig.value.research)
        assertEquals(10, initial.presetSourceTarget)
        val customClock = dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings(wallDeadlineSeconds = 1200).explicit()
        dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6).forEachIndexed { index, effort ->
            model.setConversationResearch(initial.copy(intelligence = customClock).withEffortPreset(effort))
            val current = model.chatToolConfig.value
            val choice = requireNotNull(current.research)
            assertEquals(effort, current.intelligenceEffort)
            assertEquals(listOf(2, 5, 10, 30, 100, 100)[index], choice.presetSourceTarget)
            assertEquals(1200, choice.intelligence?.wallDeadlineSeconds)
            assertTrue(choice.depth > 0 && choice.researchToggle)
        }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun continuingResearchKeepsThePublishedRevisionAndWaitsForExplicitSend() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val plugin = dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH
        val model = createViewModel(chatId = 0, startup = true, testFeatures = features.withToolPluginEnabled(plugin, true))
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH)
        val report = savedResearchRevision()
        model.continueSavedResearch(report.copy(text = "Different revision"))
        assertTrue(model.question.text.isBlank())
        model.continueSavedResearch(report)
        assertEquals(report.question, model.question.text.toString())
        assertEquals(30, model.chatToolConfig.value.research?.presetSourceTarget)
        assertEquals(null, model.chatToolConfig.value.research?.continuation)
        model.question.edit { append(" plus mipmaps") }
        model.continueSavedResearch(report)
        assertEquals(report.question + " plus mipmaps", model.question.text.toString())
        verify(exactly = 0) { coordinator.start(any()) }
    }

    private fun savedResearchRevision() = SavedResearchReport(
        "Compare the memory cost", "8:42", 8, "reader", 2,
        ResearchSnapshot("Compare the memory cost", targetSources = 30),
        "Earlier answer",
        dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt(
            dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.INCOMPLETE,
            true,
            "packet",
            researchHash("Earlier answer")
        ),
        123L
    )

    @Test fun startupRecheckKeepsTheSourceRevisionAndReviewedPlanWhenAllocatingTheDestination() = runTest(dispatcher) {
        verifyStartupResearchRecheck(backgroundScope, editBrief = false)
    }

    @Test fun changingTheRecheckBriefDropsOnlyTheSourceRevisionBeforeDispatch() = runTest(dispatcher) {
        verifyStartupResearchRecheck(backgroundScope, editBrief = true)
    }

    private suspend fun verifyStartupResearchRecheck(scope: CoroutineScope, editBrief: Boolean) {
        StartupRecoveryGate.start(scope) {}
        profiles = profiles.take(1)
        val plugin = dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH
        val enabled = features.copy(ultraIntelligenceEnabled = true)
            .withToolPluginEnabled(plugin, true)
            .withProfileToolPluginEnabled(profiles.single().uid, plugin, true)
        val dispatched = CompletableDeferred<AgentRunRequest>()
        coEvery { repository.fetchMessageReferencesV2(7) } returns emptyList()
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val chatId = request.chatRoom.id
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = 1, chatId = chatId)
            val assistant = MessageV2(id = 2, chatId = chatId, content = "", platformType = draft.profileUid, linkedMessageId = user.id, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, chatId, user.id, assistant.id, draft.profileUid, draft.providerSnapshot, draft.modelSnapshot, AgentRunStatus.QUEUED)
            PersistAgentTurnResult(request.chatRoom, user, listOf(assistant), listOf(run))
        }
        every { coordinator.start(any()) } answers {
            dispatched.complete(firstArg<List<AgentRunRequest>>().single())
            Unit
        }
        val model = createViewModel(chatId = 0, combined = false, startup = true, testFeatures = enabled)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
            model.featureSettings.first { it.ultraIntelligenceEnabled }
        }
        model.chooseStartupMode(NewChatType.RESEARCH)
        val original = savedResearchRevision()
        val report = original.copy(snapshot = original.snapshot.copy(targetSources = 100), effortPreset = IntelligenceEffort.ULTRA)
        assertEquals(0, model.chatRoom.value.id)
        model.continueSavedResearch(report)
        assertEquals(report.question, model.question.text.toString())
        if (editBrief) model.question.edit { append(" including mipmaps") }
        val prompt = model.question.text.toString()
        val objective = ResearchQuestion("Q3", "How much GPU memory is required at 4K?")
        val format = ResearchOutputFormat.DECISION_BRIEF
        assertTrue(model.approveResearchPlan(prompt, listOf(objective), format.label))
        assertNull(model.chatToolConfig.value.research?.continuation)
        verify(exactly = 0) { coordinator.start(any()) }

        model.requestComposerSend(voice = false)
        val request = withTimeout(5_000) { dispatched.await() }
        assertEquals(7, request.chatId)
        assertEquals(prompt, request.userMessages.last().content)
        val tools = requireNotNull(request.chatToolConfig)
        val selection = requireNotNull(tools.research)
        assertEquals(IntelligenceEffort.ULTRA, selection.effortPreset)
        assertEquals(IntelligenceEffort.ULTRA, tools.intelligenceEffort)
        assertEquals(100, selection.presetSourceTarget)
        val plan = requireNotNull(tools.reviewedResearchPlan)
        assertTrue(plan.matches(prompt))
        assertEquals(format, plan.format)
        assertEquals(objective.id, plan.questions.single().id)
        assertEquals(objective.text, plan.questions.single().text)
        if (editBrief) {
            assertNull(selection.continuation)
        } else {
            val link = requireNotNull(selection.continuation)
            assertEquals(8, link.chatId)
            assertEquals(report.rootWorkId, link.rootWorkId)
            assertEquals(report.id, link.reportId)
            assertEquals(researchHash(report.question), link.questionDigest)
        }
        assertNull(model.chatToolConfig.value.research?.continuation)
        verify(exactly = 1) { coordinator.start(any()) }
    }

    @Test fun startupRejectsSingleParticipantMultiWithoutOptimisticAcceptance() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.MULTI_CHAT)
        model.question.edit { append("Compare these ideas") }
        model.askQuestion()
        assertEquals("Compare these ideas", model.question.text.toString())
        assertTrue(model.groupedMessages.value.userMessages.isEmpty())
        assertFalse(model.startupFirstTurnAccepted.value)
        assertTrue(model.startupSelection.value.notice.orEmpty().contains("two"))
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun imageOnlyChatAcceptsOneRoomWithoutInvokingTheTextProvider() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        val profiles = model.activePlatformUids.value
        val room = model.prepareStudioRoom()
        assertTrue(room.id > 0)
        assertEquals(room.id, model.prepareStudioRoom().id)
        assertFalse(model.startupFirstTurnAccepted.value)
        model.studioAccepted(room.id + 1, "Wrong conversation")
        assertFalse(model.startupFirstTurnAccepted.value)
        model.studioAccepted(room.id, "Image of a lighthouse")
        assertTrue(model.startupFirstTurnAccepted.value)
        assertEquals(profiles, model.activePlatformUids.value)
        assertTrue(model.groupedMessages.value.userMessages.isEmpty())
        coVerify(exactly = 1) { repository.configureEmptyChat(any(), any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun startupTypingCreatesADurableDraftWithoutAcceptingOrSendingATurn() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        val composer = model.question
        val text = "Keep every character ".repeat(1_000)
        model.question.edit { append(text) }
        Snapshot.sendApplyNotifications()
        advanceTimeBy(300)
        runCurrent()
        withTimeout(5_000) { model.chatRoom.first { it.id > 0 } }
        assertTrue(composer === model.question)
        assertEquals(text, model.question.text.toString())
        assertFalse(model.startupFirstTurnAccepted.value)
        coVerify(exactly = 1) { repository.configureEmptyChat(match { it.id == 0 && it.draftText == text }, any()) }
        coVerify { repository.saveComposerDraft(7, text, "[]", any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun startupPersistenceFailureKeepsTheDraftAndAllowsModeCorrection() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        coEvery { repository.persistAgentTurn(any()) } throws IllegalStateException("Disk unavailable")
        val web = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours")
        model.setComposerWebSearch(web)
        model.question.edit { append("Keep this unaccepted prompt") }
        model.askQuestion()
        withTimeout(5_000) { model.sendPreparation.first { it.isEmpty() } }
        assertFalse(model.startupFirstTurnAccepted.value)
        assertEquals("Keep this unaccepted prompt", model.question.text.toString())
        assertEquals(web, model.composerWebSearch.value)
        model.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.MULTI_CHAT)
        assertEquals(dev.chungjungsoo.gptmobile.data.model.NewChatType.MULTI_CHAT, model.startupSelection.value.mode)
        assertTrue(model.groupedMessages.value.userMessages.isEmpty())
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun startupExitDeletesTheActualTemporaryDraftAllocatedWhileNavigationContinues() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        coEvery { repository.updateTemporary(any(), true) } answers { firstArg<ChatRoomV2>().copy(isTemporary = true) }
        model.setTemporary(true)
        val allocationStarted = CompletableDeferred<Unit>()
        val releaseAllocation = CompletableDeferred<Unit>()
        coEvery { repository.configureEmptyChat(any(), any()) } coAnswers {
            val requested = firstArg<ChatRoomV2>()
            allocationStarted.complete(Unit)
            releaseAllocation.await()
            requested.copy(id = 7)
        }
        model.question.edit { append("Temporary startup draft") }
        Snapshot.sendApplyNotifications()
        advanceTimeBy(300)
        runCurrent()
        withTimeout(5_000) { allocationStarted.await() }
        var navigated = false
        model.leaveConversation { navigated = true }
        assertTrue(navigated)
        val exit = async { requireNotNull(exitAction).invoke() }
        releaseAllocation.complete(Unit)
        withTimeout(5_000) { exit.await() }
        coVerify(exactly = 1) { repository.deleteChatsV2(match { it.single().id == 7 && it.single().isTemporary }) }
        verify { exitWork.bindAllocatedDraft(0, 7) }
        coVerify(exactly = 0) { repository.saveComposerDraft(0, any(), any(), any()) }
        assertFalse(model.startupFirstTurnAccepted.value)
    }

    @Test fun startupRecreationRestoresTheSavedRoomAndBypassesTheEmptyWelcome() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = listOf(MessageV2(id = 8, chatId = 7, content = "Accepted before recreation", platformType = null))
        val state = SavedStateHandle(
            mapOf("chatRoomId" to 0, "enabledPlatforms" to "", "startup" to true, "startupChatRoomId" to 7, "startupChatMode" to "SINGLE", "startupProfileUids" to listOf("profile-1"))
        )
        val model = createViewModel(chatId = 7, combined = false, restoredState = state)
        assertFalse(model.freshStartupDestination)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        assertEquals(7, model.chatRoom.value.id)
        assertTrue(model.startupFirstTurnAccepted.value)
        model.selectStartupProfile("profile-2")
        assertEquals("Accepted before recreation", model.groupedMessages.value.userMessages.single().content)
        assertEquals(listOf("profile-1"), model.startupSelection.value.profileUids)
        coVerify(exactly = 1) { repository.fetchChatRoom(7) }
        coVerify(exactly = 0) { repository.fetchChatRoom(0) }
    }

    @Test fun startupWaitsForDurableAcceptanceAndRejectsDuplicateSendDuringPersistence() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val persistStarted = CompletableDeferred<PersistAgentTurnRequest>()
        val releasePersist = CompletableDeferred<Unit>()
        coEvery { repository.persistAgentTurn(any()) } coAnswers {
            val request = firstArg<PersistAgentTurnRequest>()
            persistStarted.complete(request)
            releasePersist.await()
            val draft = request.runs.single()
            val room = request.chatRoom.copy(id = 7)
            val user = request.userMessage.copy(id = 1, chatId = 7)
            val assistant = MessageV2(id = 2, chatId = 7, content = "", platformType = draft.profileUid, linkedMessageId = 1, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, 1, 2, draft.profileUid, draft.providerSnapshot, draft.modelSnapshot, AgentRunStatus.QUEUED)
            PersistAgentTurnResult(room, user, listOf(assistant), listOf(run))
        }
        coEvery { repository.fetchMessageReferencesV2(7) } returns emptyList()
        every { repository.observeMessageWindow(7, any()) } returns flowOf(emptyList())
        every { repository.observeTurnCount(7) } returns flowOf(0)
        every { repository.observeAgentRuns(7) } returns flowOf(emptyList())
        every { repository.observeProviderWaitDeadlines(7) } returns flowOf(emptyList())
        every { repository.observeToolEvents(7) } returns flowOf(emptyList())
        val model = createViewModel(chatId = 0, startup = true)
        withTimeout(5_000) {
            model.isLoaded.first { it }
            model.startupSelection.first { it.ready }
        }
        model.question.edit { append("First prompt") }
        model.askQuestion()
        withTimeout(5_000) { persistStarted.await() }
        assertFalse(model.startupFirstTurnAccepted.value)
        assertEquals("First prompt", model.question.text.toString())
        model.askQuestion()
        model.selectStartupProfile("profile-2")
        assertEquals(listOf("profile-1"), model.activePlatformUids.value)
        coVerify(exactly = 1) { repository.persistAgentTurn(any()) }
        releasePersist.complete(Unit)
        withTimeout(5_000) { model.startupFirstTurnAccepted.first { it } }
        withTimeout(5_000) { model.sendPreparation.first { it.isEmpty() } }
        assertEquals(7, model.chatRoom.value.id)
        assertTrue(model.question.text.isEmpty())
    }

    @Test fun savedChatOpensFromItsLiveWindowWithoutReadingEveryRoomOrTheFullTranscript() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = listOf(MessageV2(id = 8, chatId = 7, content = "Saved request", platformType = null))
        val model = createViewModel(combined = false)
        withTimeout(5_000) { model.isLoaded.first { it } }
        assertEquals("Saved request", model.groupedMessages.value.userMessages.single().content)
        coVerify(exactly = 1) { repository.fetchChatRoom(7) }
        coVerify(exactly = 0) { repository.fetchChatListV2() }
        coVerify(exactly = 0) { repository.fetchArchivedChatListV2() }
        coVerify(exactly = 0) { repository.fetchMessageReferencesV2(7) }
    }

    @Test fun failedInitialWindowKeepsTheDraftAndBlocksSending() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(combined = false, history = kotlinx.coroutines.flow.flow { error("Unavailable") })
        withTimeout(5_000) { model.roomLoadError.first { it != null } }
        model.askQuestion()
        assertEquals("Saved draft", model.question.text.toString())
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun ordinaryTranscriptExportRunsOffTheUiCallerAndRetainsOnlyTheSelectedAnswer() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = listOf(
            MessageV2(id = 1, chatId = 7, content = "Private user prompt", platformType = null),
            MessageV2(id = 2, chatId = 7, content = "<think>Internal thinking</think>\n# Saved answer\n\n**Useful** result.", platformType = profiles.first().uid)
        )
        val model = createViewModel(combined = false)
        val caller = Thread.currentThread()
        val preparationThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        coEvery { repository.fetchMessagesV2(7) } answers {
            preparationThread.set(Thread.currentThread())
            messages.value
        }
        val (name, content) = model.exportChat(ChatExportFormat.PLAIN_TEXT)
        assertTrue(name.endsWith(".txt"))
        assertEquals("Saved answer\n\nUseful result.", content)
        assertNotEquals(caller, preparationThread.get())
        assertFalse(content.contains("Private user prompt"))
        assertFalse(content.contains("Internal thinking"))
    }

    @Test fun normalGatewayTurnIsPersistedBeforeItsCoordinatorHandoff() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope)
    }

    @Test fun firstSingleGatewaySendPersistsItsExactRoomAndSelectionBeforeQueueAcceptance() = runTest(dispatcher) {
        verifyFirstGatewayStartupSend(backgroundScope, delayFeatureEmission = false)
    }

    @Test fun firstSingleGatewaySendSurvivesDelayedFeatureEmissionAndRepeatedSend() = runTest(dispatcher) {
        verifyFirstGatewayStartupSend(backgroundScope, delayFeatureEmission = true)
    }

    private suspend fun verifyFirstGatewayStartupSend(scope: CoroutineScope, delayFeatureEmission: Boolean) {
        // Keep Room/DataStore callbacks serialized with UI actions. The existing
        // immediate-emission startup tests continue to use Unconfined Main.
        Dispatchers.setMain(StandardTestDispatcher(dispatcher.scheduler))
        StartupRecoveryGate.start(scope) {}
        val selected = profiles[1].copy(
            compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA,
            apiUrl = "http://100.75.0.2:8090/v1/"
        )
        profiles = listOf(profiles[0], selected, profiles[2])
        val selectedModel = "gateway-selected-model"
        val prompt = "Explain the saved Gateway report"
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabaseV2::class.java).build()
        val preferencesJob = SupervisorJob()
        val preferencesFile = File(context.cacheDir, "gateway-startup-${UUID.randomUUID()}.preferences_pb")
        val preferences = PreferenceDataStoreFactory.create(scope = CoroutineScope(preferencesJob + Dispatchers.IO)) { preferencesFile }
        val persistedSettings = SettingRepositoryImpl(
            SettingDataSourceImpl(preferences),
            db.platformDao(),
            db.providerConnectionDao(),
            db.chatPlatformModelDao(),
            mockk(relaxed = true)
        )
        val releaseEnqueue = CompletableDeferred<Unit>()
        try {
            profiles.forEach { db.platformDao().addPlatform(it) }
            persistedSettings.mutateFeatureSettings { features.copy(lastChatProfileUids = listOf(profiles.first().uid)) }
            val observedFeatures = MutableStateFlow(persistedSettings.getFeatureSettings())
            val settings = mockk<SettingRepository>(relaxed = true)
            val known = mockk<GatewayKnownProfileStore>()
            coEvery { known.matchingRoute(selected, any()) } returns selected
            coEvery { known.verifiedScope(any()) } returns null
            coEvery { known.rememberedInstance(any()) } returns null
            val realQueue = spyk(
                DurablePromptQueue(
                    db,
                    repository,
                    persistedSettings,
                    coordinator,
                    context,
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    dagger.Lazy { mockk(relaxed = true) }
                )
            )
            // Exercise the production enqueue transaction without starting a
            // physical dispatcher. This test qualifies acceptance, not inference.
            justRun { realQueue.start() }
            val queue = mockk<DurablePromptQueue>(relaxed = true)
            every { queue.gatewayStates } returns realQueue.gatewayStates
            every { queue.observe(any()) } answers { realQueue.observe(firstArg()) }
            every { queue.pausedProfiles(any()) } answers { realQueue.pausedProfiles(firstArg()) }
            // Count logical submissions at the forwarding boundary. A suspended spy
            // can observe multiple resumptions of the same Room operation.
            val forwarded = java.util.concurrent.ConcurrentLinkedQueue<Triple<Int, String, PendingPromptPayload>>()
            val enqueueStarted = CompletableDeferred<Triple<Int, String, PendingPromptPayload>>()
            coEvery { queue.enqueue(any(), any(), any(), any()) } coAnswers {
                val chatId = firstArg<Int>()
                val text = secondArg<String>()
                val payload = thirdArg<PendingPromptPayload>()
                val deduplicationKey = arg<String?>(3)
                enqueueStarted.complete(Triple(chatId, text, payload))
                releaseEnqueue.await()
                assertNull(deduplicationKey)
                forwarded.add(Triple(chatId, text, payload))
                realQueue.enqueue(chatId, text, payload, deduplicationKey)
            }
            val dao = db.agentPersistenceDao()
            val model = createViewModel(
                chatId = 0,
                combined = false,
                startup = true,
                settings = settings,
                featureHistory = observedFeatures,
                durableQueue = queue,
                knownGatewayProfiles = known,
                restoredState = SavedStateHandle(
                    mapOf(
                        "chatRoomId" to 0,
                        "enabledPlatforms" to selected.uid,
                        "conversationMode" to ConversationMode.GATEWAY,
                        "startup" to true
                    )
                ),
                configureDependencies = {
                    coEvery { settings.getFeatureSettings() } coAnswers { persistedSettings.getFeatureSettings() }
                    coEvery { settings.mutateFeatureSettings(any()) } coAnswers {
                        persistedSettings.mutateFeatureSettings(firstArg()).also { if (!delayFeatureEmission) observedFeatures.value = it }
                    }
                    coEvery { settings.ensureConversationIdentity(any(), any()) } coAnswers {
                        persistedSettings.ensureConversationIdentity(firstArg(), secondArg()).also {
                            if (!delayFeatureEmission) observedFeatures.value = persistedSettings.getFeatureSettings()
                        }
                    }
                    // ChatRepositoryImpl delegates this API to the same Room DAO.
                    coEvery { repository.configureEmptyChat(any(), any()) } coAnswers { dao.configureEmptyChat(firstArg(), secondArg()) }
                    coEvery { repository.fetchChatRoom(any()) } coAnswers { dao.getChatRoom(firstArg()) }
                    coEvery { repository.fetchChatPlatformModels(any()) } coAnswers { dao.getModels(firstArg()).associate { it.platformUid to it.model } }
                    every { repository.observeMessageWindow(any(), any()) } returns messages
                    every { repository.observeTurnCount(any()) } returns messages.map { rows -> rows.count { it.platformType == null } }
                    every { repository.observeAgentRuns(any()) } returns runs
                    every { repository.observeProviderWaitDeadlines(any()) } returns waitDeadlines
                    every { repository.observeToolEvents(any()) } returns flowOf(emptyList())
                }
            )
            withContext(Dispatchers.Default) {
                withTimeout(20_000) {
                    model.isLoaded.first { it }
                    model.startupSelection.first { it.ready }
                }
            }
            withContext(Dispatchers.Main) {
                assertEquals(NewChatType.SINGLE, model.startupSelection.value.mode)
                assertEquals(listOf(selected.uid), model.activePlatformUids.value)
                assertEquals(0, model.chatRoom.value.id)
                model.updateChatPlatformModels(mapOf(selected.uid to selectedModel))
                model.question.edit { append(prompt) }
                model.askQuestion()
                if (delayFeatureEmission) {
                    model.askQuestion()
                    model.selectStartupProfile(profiles.first().uid)
                    assertEquals(listOf(selected.uid), model.activePlatformUids.value)
                }
            }
            val (chatId, submittedText, submittedPayload) = withContext(Dispatchers.Default) { withTimeout(20_000) { enqueueStarted.await() } }
            val expectedSelection = GatewayQueuedSelection.capture(selected, selectedModel)
            val savedRoom = requireNotNull(dao.getChatRoom(chatId))
            assertEquals(ConversationMode.GATEWAY, savedRoom.conversationMode)
            assertEquals(listOf(selected.uid), savedRoom.enabledPlatform)
            assertEquals(listOf(selected.uid), savedRoom.activePlatform)
            assertNull(savedRoom.combinedPrimaryUid)
            assertFalse(savedRoom.isTemporary)
            assertEquals(mapOf(selected.uid to selectedModel), dao.getModels(chatId).associate { it.platformUid to it.model })
            assertEquals(expectedSelection, persistedSettings.getFeatureSettings().conversationGateway[chatId])
            assertEquals(prompt, submittedText)
            assertEquals(listOf(selected.uid), submittedPayload.profileUids)
            assertEquals(mapOf(selected.uid to selectedModel), submittedPayload.models)
            assertEquals(expectedSelection, submittedPayload.gateway)
            assertEquals("http://100.75.0.2:8090/v1", submittedPayload.gateway?.endpoint)
            assertEquals("LLAMA", submittedPayload.gateway?.providerType)
            assertNull(submittedPayload.tools.combined)
            assertNull(submittedPayload.gatewayHandoff)
            assertTrue(requireNotNull(submittedPayload.requestId).isNotBlank())
            assertEquals(1, db.chatRoomDao().getChatRooms().size)
            assertTrue(db.pendingPromptDao().forChat(chatId).isEmpty())
            withContext(Dispatchers.Main) {
                assertFalse(model.startupFirstTurnAccepted.value)
                assertEquals(prompt, model.question.text.toString())
                assertFalse(ChatViewModel.SendPreparation.STARTUP_CHECK in model.sendPreparation.value)
                assertTrue(ChatViewModel.SendPreparation.QUEUE_SAVE in model.sendPreparation.value)
                if (delayFeatureEmission) {
                    assertNull(model.featureSettings.value.conversationGateway[chatId])
                    model.askQuestion()
                    model.selectStartupProfile(profiles.first().uid)
                    assertEquals(listOf(selected.uid), model.activePlatformUids.value)
                }
            }
            coVerify(exactly = 1) { queue.enqueue(any(), any(), any(), any()) }
            releaseEnqueue.complete(Unit)
            withContext(Dispatchers.Default) {
                withTimeout(20_000) {
                    model.startupFirstTurnAccepted.first { it }
                    model.sendPreparation.first { it.isEmpty() }
                }
            }
            val savedPrompt = db.pendingPromptDao().forChat(chatId).single()
            assertEquals(prompt, savedPrompt.text)
            assertEquals(submittedPayload, savedPrompt.details())
            assertNull(savedPrompt.userMessageId)
            assertEquals(expectedSelection, persistedSettings.getFeatureSettings().conversationGateway[chatId])
            withContext(Dispatchers.Main) {
                assertTrue(model.question.text.isEmpty())
                assertNull(model.attachmentNotice.value)
                if (delayFeatureEmission) assertNull(model.featureSettings.value.conversationGateway[chatId])
                model.askQuestion()
            }
            observedFeatures.value = persistedSettings.getFeatureSettings()
            withContext(Dispatchers.Default) {
                withTimeout(20_000) { model.featureSettings.first { it.conversationGateway[chatId] == expectedSelection } }
            }
            withContext(Dispatchers.Main) { model.askQuestion() }
            coVerify(exactly = 1) { queue.enqueue(any(), any(), any(), any()) }
            assertEquals(listOf(Triple(chatId, prompt, submittedPayload)), forwarded.toList())
            coVerify(exactly = 1) { known.matchingRoute(selected, any()) }
            coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
            verify(exactly = 0) { coordinator.start(any()) }
            assertEquals(listOf(savedPrompt), db.pendingPromptDao().forChat(chatId))
            assertEquals(ConversationMode.GATEWAY, dao.getChatRoom(chatId)?.conversationMode)
            assertEquals(1, db.chatRoomDao().getChatRooms().size)
        } finally {
            withContext(NonCancellable) {
                releaseEnqueue.complete(Unit)
                clearViewModels()
                preferencesJob.cancelAndJoin()
                db.close()
                preferencesFile.delete()
                Dispatchers.setMain(dispatcher)
            }
        }
    }

    @Test fun chatMasterToolDisableIsCapturedBeforeGatewayRouting() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, disabledTools = true)
    }

    @Test fun anUnconfirmedGatewaySubmissionKeepsTheNextDraftWithoutDispatchingIt() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, pendingSubmission = true)
    }

    @Test fun anImportedGatewayConversationKeepsItsDraftWhileAdmissionIsUnconfirmed() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, pendingSubmission = true, imported = true)
    }

    @Test fun waitingRemoteJobRejectsRetryBeforeAnySecondSubmission() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        coEvery { coordinator.gatewayConversationWriteBlocker(any()) } returns null
        coEvery { coordinator.gatewayOwnsConversation(any()) } returns false
        val user = MessageV2(id = 1, chatId = 7, content = "Original saved request", platformType = null)
        val answer = MessageV2(id = 2, chatId = 7, content = "", platformType = profiles.first().uid, currentRunId = "saved-run")
        messages.value = listOf(user, answer)
        runs.value = listOf(AgentRun("saved-run", 7, 1, 2, profiles.first().uid, profiles.first().compatibleType.name, profiles.first().model, AgentRunStatus.WAITING_REMOTE_JOB))
        val model = createViewModel(combined = false)
        model.retryChat(0, 0)
        assertTrue(model.attachmentNotice.value.orEmpty().contains("Check the existing remote job"))
        coVerify(exactly = 0) { repository.persistAgentRetry(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun retryCannotReplaceAnUnacknowledgedGatewayCommandWithANewRun() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        coEvery { coordinator.gatewayConversationWriteBlocker(any()) } returns null
        coEvery { coordinator.gatewayOwnsConversation(any()) } returns false
        val user = MessageV2(id = 1, chatId = 7, content = "Original saved request", platformType = null)
        val answer = MessageV2(id = 2, chatId = 7, content = "", platformType = profiles.first().uid, currentRunId = "saved-run")
        messages.value = listOf(user, answer)
        runs.value = listOf(AgentRun("saved-run", 7, 1, 2, profiles.first().uid, profiles.first().compatibleType.name, profiles.first().model, AgentRunStatus.FAILED))
        val checked = CompletableDeferred<Unit>()
        coEvery { coordinator.gatewayOwnsRequest("saved-run") } coAnswers {
            checked.complete(Unit)
            true
        }
        coEvery { coordinator.withChatGate<Unit>(7, any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
        val model = createViewModel(combined = false)
        model.retryChat(0, 0)
        withTimeout(10_000) {
            checked.await()
            model.attachmentNotice.first { it.orEmpty().contains("Use Jobs to confirm") }
        }
        coVerify(exactly = 1) { coordinator.gatewayOwnsRequest("saved-run") }
        coVerify(exactly = 0) { repository.persistAgentRetry(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        assertTrue(model.attachmentNotice.value.orEmpty().contains("Use Jobs to confirm"))
    }

    @Test fun staleGitHubModelKeepsTheDraftForExplicitSelectionBeforeSending() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1)
        val profile = profiles.single()
        val workspace = GitHubConversationContext("github", "owner", "repository", "main", "a".repeat(40), profile.uid)
        val model = createViewModel(
            combined = false,
            testFeatures = features.copy(conversationGitHub = mapOf(7 to workspace))
        ) {
            coEvery { repository.fetchChatPlatformModels(7) } returns mapOf(profile.uid to "older-model")
        }
        withTimeout(5_000) { model.isLoaded.first { it } }
        model.question.edit { replace(0, length, "Inspect the open issues") }
        model.askQuestion()
        withTimeout(5_000) { model.attachmentNotice.first { it.orEmpty().contains("GitHub profile and model") } }
        assertEquals("Inspect the open issues", model.question.text.toString())
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun githubModelEditDuringTurnPreparationKeepsTheDraft() = runTest(dispatcher) {
        verifyGitHubModelEditDuringWriteCheck(backgroundScope, 1)
    }

    @Test fun githubModelEditImmediatelyBeforePersistenceKeepsTheDraft() = runTest(dispatcher) {
        verifyGitHubModelEditDuringWriteCheck(backgroundScope, 2)
    }

    @Test fun githubModelEditDuringQueuePreparationPreservesTheQueuedMessage() = runTest(dispatcher) {
        verifyGitHubModelEditDuringWriteCheck(backgroundScope, 1, queued = true)
    }

    @Test fun githubModelEditDuringQueuePersistencePreservesTheQueuedMessage() = runTest(dispatcher) {
        verifyGitHubModelEditDuringWriteCheck(backgroundScope, 2, queued = true)
    }

    private suspend fun verifyGitHubModelEditDuringWriteCheck(scope: CoroutineScope, pauseAt: Int, queued: Boolean = false) {
        StartupRecoveryGate.start(scope) {}
        profiles = profiles.take(1)
        val profile = profiles.single()
        val workspace = GitHubConversationContext("github", "owner", "repository", "main", "a".repeat(40), profile.uid)
        val model = createViewModel(combined = false, testFeatures = features.copy(conversationGitHub = mapOf(7 to workspace)))
        withTimeout(5_000) { model.isLoaded.first { it } }
        val checking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var checks = 0
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } coAnswers {
            if (ChatViewModel.SendPreparation.TURN_SAVE in model.sendPreparation.value && ++checks == pauseAt) {
                checking.complete(Unit)
                release.await()
            }
            null
        }
        if (queued) activeRuns.value = mapOf("busy" to ActiveAgentRun("busy", 7, profile.uid, 19))
        model.question.edit { replace(0, length, "Inspect the pull request") }
        model.askQuestion()
        if (queued) {
            withTimeout(5_000) { model.queuedPromptCount.first { it == 1 } }
            model.question.edit { replace(0, length, "A newer draft") }
            activeRuns.value = emptyMap()
        }
        withTimeout(5_000) { checking.await() }
        model.updateChatPlatformModels(mapOf(profile.uid to "another-model"))
        release.complete(Unit)
        withTimeout(5_000) { model.sendPreparation.first { it.isEmpty() } }
        assertEquals(if (queued) "A newer draft" else "Inspect the pull request", model.question.text.toString())
        assertEquals(if (queued) 1 else 0, model.queuedPromptCount.value)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        if (queued) {
            val saved = CompletableDeferred<PersistAgentTurnRequest>()
            coEvery { repository.persistAgentTurn(any()) } answers {
                val request = firstArg<PersistAgentTurnRequest>()
                saved.complete(request)
                val draft = request.runs.single()
                val user = request.userMessage.copy(id = 71)
                val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = 71, currentRunId = draft.runId)
                val run = AgentRun(draft.runId, 7, 71, 72, profile.uid, profile.compatibleType.name, profile.model)
                PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run))
            }
            model.updateChatPlatformModels(mapOf(profile.uid to profile.model))
            val request = withTimeout(5_000) { saved.await() }
            assertEquals("Inspect the pull request", request.userMessage.content)
            assertEquals(profile.model, request.runs.single().modelSnapshot)
            assertEquals("A newer draft", model.question.text.toString())
            assertEquals(0, model.queuedPromptCount.value)
            coVerify(exactly = 1) { repository.persistAgentTurn(any()) }
        }
    }

    @Test fun blockedSuggestionKeepsTheQuestionAndCannotReplaceANewerDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val user = MessageV2(id = 1, chatId = 7, content = "Explain backup validation", platformType = null)
        messages.value = listOf(user, MessageV2(id = 2, chatId = 7, linkedMessageId = 1, content = "Backup validation checks the archive.", platformType = profiles.first().uid))
        val saved = SavedStateHandle(mapOf("chatRoomId" to 7, "enabledPlatforms" to profiles.joinToString(",") { it.uid }, "conversationMode" to ConversationMode.STANDARD))
        val model = createViewModel(combined = false, restoredState = saved)
        withTimeout(5_000) { model.isLoaded.first { it } }
        val turn = withTimeout(5_000) { model.groupedMessages.first { it.userMessages.isNotEmpty() }.userMessages.last() }
        saved["privacyLockPending"] = 7
        val question = "How can I verify a backup?"
        // The restored room already has a draft. Verify that it is protected,
        // then exercise the rejection paths independently with an empty composer.
        assertEquals("Saved draft", model.question.text.toString())
        model.sendPromptResponse(question, turn)
        assertEquals("Saved draft", model.question.text.toString())
        model.question.edit { replace(0, length, "") }
        model.sendPromptResponse(question, turn.copy(id = 999))
        assertTrue(model.question.text.isEmpty())
        model.sendPromptResponse("Please delete the backup.", turn)
        assertTrue(model.question.text.isEmpty())
        model.voiceReplyPolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.TRANSLATE_FRENCH
        model.sendPromptResponse(question, turn, voice = true)
        assertTrue(model.question.text.isEmpty())
        model.sendPromptResponse(question, turn)
        assertTrue(model.attachmentNotice.value.orEmpty().contains("Privacy Mode"))
        assertEquals(ChatResponseActionParser.answerRequest(question), model.question.text.toString())
        model.question.edit { replace(0, length, "My draft") }
        model.sendContinueResponse(turn, resumeReview = false)
        assertEquals("My draft", model.question.text.toString())
        model.question.edit { replace(0, length, "") }
        model.sendContinueResponse(turn, resumeReview = false)
        val continuation = model.question.text.toString()
        assertEquals(dev.chungjungsoo.gptmobile.data.research.CONTINUE_PREVIOUS_ANSWER, continuation)
        assertTrue(dev.chungjungsoo.gptmobile.data.research.isResearchConversationOnly(continuation))
        assertFalse(dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.control(continuation))
        assertNull(dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.fromText(continuation))
        model.question.edit { replace(0, length, "") }
        model.sendContinueResponse(turn, resumeReview = true)
        assertEquals("continue", model.question.text.toString())
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun pinnedGatewayChatCannotSubmitAnOrdinaryTurnAfterRestoringItsTranscript() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(combined = false, testFeatures = features.copy(gatewayExclusiveChats = mapOf(7 to "pinned")))
        withTimeout(5_000) { model.isLoaded.first { it } }
        model.question.edit { replace(0, length, "Keep this draft") }
        model.askQuestion()
        withTimeout(5_000) { model.attachmentNotice.first { it.orEmpty().contains("original Gateway") } }
        assertEquals("Keep this draft", model.question.text.toString())
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun aChangedGatewayBindingCannotFallBackToLocalSendAndKeepsTheDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val reason = "Restore the original gateway profile before sending."
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } returns reason
        val model = createViewModel(combined = false)
        model.question.edit { replace(0, length, "Continue the original task") }
        model.askQuestion()
        withTimeout(10_000) { model.attachmentNotice.first { it == reason } }
        assertEquals("Continue the original task", model.question.text.toString())
        assertEquals(reason, model.gatewayWriteBlocker.value)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun aForeignGatewayConversationCannotRegenerateThroughLocalRetry() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } returns null
        coEvery { coordinator.gatewayOwnsConversation(7) } returns true
        messages.value = listOf(
            MessageV2(id = 1, chatId = 7, content = "Saved remote request", platformType = null),
            MessageV2(id = 2, chatId = 7, content = "Saved answer", platformType = profiles.first().uid)
        )
        coEvery { coordinator.withChatGate<Unit>(7, any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
        val model = createViewModel(combined = false)
        model.retryChat(0, 0)
        withTimeout(10_000) { model.attachmentNotice.first { it.orEmpty().contains("Use Jobs to confirm") } }
        coVerify(exactly = 0) { repository.persistAgentRetry(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun ordinarySavedConversationObservationDoesNotNeedAGitHubWorkspaceOrSubmitWork() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } returns "This retained ordinary transcript is read-only."
        val model = createViewModel(combined = false)
        val observing = backgroundScope.launch(dispatcher) { model.observeGatewayConversation(7) }
        withTimeout(10_000) { model.gatewayWriteBlocker.first { it != null } }
        observing.cancel()
        observing.join()
        coVerify(exactly = 1) { repository.refreshGatewayConversation(7) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun savedResultsRemainRecoverableWhenTranscriptRefreshFailsOrTimesOut() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        var reads = 0
        coEvery { repository.refreshGatewayConversation(7) } coAnswers {
            if (++reads == 1) throw java.io.IOException("Transcript offline")
            awaitCancellation()
        }
        val model = createViewModel(combined = false)
        val observing = backgroundScope.launch(dispatcher) { model.observeGatewayConversation(7) }
        coVerify(exactly = 1) { coordinator.recoverInterruptedGatewayRuns() }
        advanceTimeBy(20_001)
        coVerify(exactly = 2) { coordinator.recoverInterruptedGatewayRuns() }
        advanceTimeBy(5_000)
        observing.cancelAndJoin()
        assertEquals(3, reads)
        coVerify(exactly = 2) { coordinator.recoverInterruptedGatewayRuns() }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    private fun longConversation(turns: Int = 45): List<MessageV2> = (1..turns).flatMap { turn ->
        val id = 2 * turn - 1
        val prompt = if (turn == 1) "Investigate the GitHub branch and preserve the existing API." else "continue"
        listOf(
            MessageV2(id = id, chatId = 7, createdAt = id.toLong(), platformType = null, content = prompt),
            MessageV2(id = id + 1, chatId = 7, createdAt = id.toLong(), platformType = profiles.first().uid, content = "Evidence $turn", linkedMessageId = id)
        )
    }

    @Test fun normalNavigationLoadsFortyTurnsAndADispatchKeepsOlderEvidence() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, paged = true)
    }

    @Test fun loadingAnOlderPageKeepsTheSameAcceptedGitHubEvidence() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, paged = true, scroll = true)
    }

    @Test fun centeredRoomQueryScopesLegacyAndLateRepliesToFortyParentTurns() = runTest(dispatcher) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChatDatabaseV2::class.java).build()
        try {
            db.chatRoomDao().addChatRoom(ChatRoomV2(id = 7, title = "Transcript"))
            db.chatRoomDao().addChatRoom(ChatRoomV2(id = 8, title = "Other"))
            val dao = db.messageDao()
            val transcript = longConversation(1200)
            dao.insertMessageList(transcript)
            dao.editMessages(transcript[1199].copy(linkedMessageId = 0))
            dao.addMessages(
                MessageV2(id = 2401, chatId = 7, createdAt = 2500, platformType = profiles.first().uid, content = "Late linked answer", linkedMessageId = 1199),
                MessageV2(id = 2402, chatId = 8, platformType = null, content = "Other conversation")
            )
            for (target in listOf(1199, 1200, 2401)) assertEquals(1239, dao.centeredWindowEnd(7, target, 40))
            assertEquals(79, dao.centeredWindowEnd(7, 1, 40))
            for (target in listOf(2400, 2402, 9999)) assertNull(dao.centeredWindowEnd(7, target, 40))
            val page = dao.observeWindowThrough(7, 1239, 40).first()
            assertEquals((1161..1239 step 2).toList(), page.filter { it.platformType == null }.map(MessageV2::id))
            assertEquals(81, page.size)
            assertTrue(page.any { it.id == 1200 })
            assertTrue(page.any { it.id == 2401 })
            assertFalse(page.any { it.chatId != 7 })
            val tail = dao.observeWindow(7, 119).first()
            assertEquals((2161..2399 step 2).toList(), tail.filter { it.platformType == null }.map(MessageV2::id))
            assertEquals(240, tail.size)
            assertFalse(tail.any { it.id == 2401 })
            assertEquals(2319, dao.olderWindowEnd(7, 2161, 79))
            assertEquals(620, dao.observeTurnCountThrough(7, 1239).first())
            assertEquals(1319, dao.newerWindowEnd(7, 1239, 40))
            assertNull(dao.newerWindowEnd(7, 2319, 40))
            val before = requireNotNull(dao.rawMessage(2401))
            val edited = before.copy(content = "Edited old answer")
            val persistence = db.agentPersistenceDao()
            assertTrue(persistence.saveTranscriptReply(1199, before, edited))
            assertFalse(persistence.saveTranscriptReply(1199, before, before.copy(content = "Stale edit")))
            assertFalse(persistence.saveTranscriptReply(2402, edited, edited.copy(content = "Wrong room")))
            assertEquals("Edited old answer", dao.rawMessage(2401)?.content)
            assertEquals(1200, dao.observeTurnCount(7).first())
            assertEquals("Evidence 1200", dao.rawMessage(2400)?.content)
        } finally {
            db.close()
        }
    }

    @Test fun currentSearchTargetClearsAPersistedHistoricalSelection() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val original = longConversation(1)
        val answer = original.last().copy(content = "current needle", activeRevisionIndex = 0, revisions = listOf(dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision("earlier", createdAt = 1)))
        messages.value = listOf(original.first(), answer)
        coEvery { repository.centeredWindowEnd(7, 2, 40) } returns null
        val model = createViewModel(combined = false, targetMessageId = 2, searchRevision = dev.chungjungsoo.gptmobile.data.chat.search.conversationMessageKey(answer))
        withTimeout(5_000) { model.isLoaded.first { it } }
        assertEquals(dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST, model.groupedMessages.value.assistantMessages.single().first().activeRevisionIndex)
        assertNull(model.searchTargetNotice.value)
    }

    @Test fun ambiguousSearchTargetShowsAVisibleNoticeInsteadOfChoosingTheFirstHistoricalAnswer() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val original = longConversation(1)
        val saved = dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision("duplicate", createdAt = 1)
        val answer = original.last().copy(content = "current", activeRevisionIndex = 0, revisions = listOf(saved, saved))
        messages.value = listOf(original.first(), answer)
        coEvery { repository.centeredWindowEnd(7, 2, 40) } returns null
        val model = createViewModel(combined = false, targetMessageId = 2, searchRevision = dev.chungjungsoo.gptmobile.data.chat.search.conversationRevisionKey(saved))
        withTimeout(5_000) { model.isLoaded.first { it } }
        assertTrue(model.searchTargetNotice.value?.contains("cannot be identified uniquely") == true)
        assertEquals(dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST, model.groupedMessages.value.assistantMessages.single().first().activeRevisionIndex)
        model.clearSearchTargetNotice()
        assertNull(model.searchTargetNotice.value)
    }

    @Test fun oldTargetLoadsFortyTurnsAndSupportsLiveRepliesPagingAndReturningToLatest() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = longConversation(1200)
        val live = MutableStateFlow(emptyMap<Int, MessageV2>())
        every { coordinator.streamMessages } returns live
        coEvery { repository.centeredWindowEnd(7, 1200, 40) } returns 1239
        coEvery { repository.newerWindowEnd(7, 1239, 40) } returns 1319
        val model = createViewModel(combined = false, windowed = true, targetMessageId = 1200)
        withTimeout(5_000) { model.isLoaded.first { it } }
        assertEquals((1161..1239 step 2).toList(), model.groupedMessages.value.userMessages.map(MessageV2::id))
        assertTrue(model.olderHistoryAvailable.value)
        assertTrue(model.newerHistoryAvailable.value)
        live.value = mapOf(1200 to messages.value[1199].copy(content = "Live answer"))
        withTimeout(5_000) { model.groupedMessages.first { it.assistantMessages[19].first().content == "Live answer" } }
        messages.value = longConversation(1201)
        model.loadOlderMessages()
        withTimeout(5_000) { model.groupedMessages.first { it.userMessages.size == 80 } }
        assertEquals(1081, model.groupedMessages.value.userMessages.first().id)
        assertEquals(1239, model.groupedMessages.value.userMessages.last().id)
        model.loadNewerMessages()
        withTimeout(5_000) { model.groupedMessages.first { it.userMessages.last().id == 1319 } }
        assertEquals(80, model.groupedMessages.value.userMessages.size)
        assertEquals(1161, model.groupedMessages.value.userMessages.first().id)
        assertEquals(1319, model.groupedMessages.value.userMessages.last().id)
        model.returnToLatest()
        withTimeout(5_000) { model.latestHistoryJump.first { it > 0 } }
        assertFalse(model.newerHistoryAvailable.value)
        assertEquals((2323..2401 step 2).toList(), model.groupedMessages.value.userMessages.map(MessageV2::id))
        coVerify(exactly = 0) { repository.fetchMessageReferencesV2(7) }
    }

    @Test fun ordinaryNavigationStartsOnTheLatestFortyOfTwelveHundredTurns() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = longConversation(1200)
        val model = createViewModel(combined = false, windowed = true)
        withTimeout(5_000) { model.isLoaded.first { it } }
        assertFalse(model.newerHistoryAvailable.value)
        assertEquals((2321..2399 step 2).toList(), model.groupedMessages.value.userMessages.map(MessageV2::id))
        coVerify(exactly = 0) { repository.centeredWindowEnd(any(), any(), any()) }
        coVerify(exactly = 0) { repository.fetchMessageReferencesV2(7) }
    }

    @Test fun sendingFromAnOldDeepLinkRetainsAllAcceptedEvidenceAndFollowsTheNewReply() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, paged = true, deepLink = true)
    }

    @Test fun acceptingANewTurnFromMaximumOlderHistoryReturnsToTheLatestFortyTurns() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, paged = true, deepLink = true, expandedWindow = true)
    }

    @Test fun acceptingANewTurnAtTheLatestWindowPreservesItsExpansionWithoutAnotherJump() = runTest(dispatcher) {
        verifyGatewayCoordinatorHandoff(backgroundScope, paged = true, expandedWindow = true)
    }

    @Test fun combinedPreflightResolvesAnOriginalObjectiveOutsideTheDisplayWindow() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = longConversation()
        val history = CompletableDeferred<List<Int>>()
        val objective = CompletableDeferred<String>()
        coEvery { repository.prepareCombinedTurn(any(), any(), any(), any(), any()) } answers {
            history.complete(secondArg<List<MessageV2>>().map(MessageV2::id))
            objective.complete(firstArg<dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext>().requested.userPrompt)
            error("Stop after observing the accepted policy")
        }
        val model = createViewModel(windowed = true)
        model.question.edit { replace(0, length, "continue") }
        model.askQuestion()
        assertEquals(1, withTimeout(5_000) { history.await() }.first())
        assertEquals(messages.value.first().content, objective.await())
    }

    @Test fun retryOfAnOlderVisibleTurnKeepsItsRootAndExcludesLaterPrompts() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        messages.value = longConversation()
        val recovery = CompletableDeferred<dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor?>()
        val dispatched = CompletableDeferred<AgentRunRequest>()
        coEvery { coordinator.withChatGate<Unit>(7, any()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
        coEvery { repository.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            recovery.complete(request.recovery)
            val assistant = request.assistantMessage.copy(currentRunId = request.run.runId)
            val profile = profiles.first()
            val run = AgentRun(request.run.runId, 7, request.userMessage.id, assistant.id, profile.uid, profile.compatibleType.name, profile.model, AgentRunStatus.QUEUED)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(assistant, run)
        }
        every { coordinator.start(any()) } answers {
            dispatched.complete(firstArg<List<AgentRunRequest>>().single())
            Unit
        }
        val model = createViewModel(combined = false, windowed = true)
        withTimeout(5_000) { model.isLoaded.first { it } }
        val target = model.groupedMessages.value.userMessages.first()
        assertEquals(11, target.id)
        model.retryChat(0, 0)
        val handoff = withTimeout(5_000) { dispatched.await() }
        assertEquals(listOf(1, 3, 5, 7, 9, 11), handoff.userMessages.map(MessageV2::id))
        assertEquals(1, recovery.await()?.sourceMessageId)
        assertEquals("Evidence 1", handoff.assistantMessages.first().first().content)
    }

    private suspend fun verifyGatewayCoordinatorHandoff(scope: CoroutineScope, disabledTools: Boolean = false, pendingSubmission: Boolean = false, imported: Boolean = false, paged: Boolean = false, scroll: Boolean = false, deepLink: Boolean = false, expandedWindow: Boolean = false) {
        StartupRecoveryGate.start(scope) {}
        profiles = listOf(profiles.first().copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA, apiUrl = "http://127.0.0.1:8090"))
        val profile = profiles.single()
        val historyTurns = if (expandedWindow) 200 else 45
        val target = if (expandedWindow) 280 else 4
        val historicalEnd = if (expandedWindow) 319 else 79
        val newUserId = if (paged) historyTurns * 2 + 1 else 71
        if (paged) messages.value = longConversation(historyTurns)
        if (deepLink) coEvery { repository.centeredWindowEnd(7, target, 40) } returns historicalEnd
        val workspace = GitHubConversationContext("github", "owner", "repository", "feature/original", "a".repeat(40), profile.uid)
        coEvery { coordinator.hasUnconfirmedGatewayAdmission(7, profile.uid) } returns pendingSubmission
        val persisted = CompletableDeferred<PersistAgentTurnResult>()
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = newUserId)
            val assistant = MessageV2(id = user.id + 1, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = user.id, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, user.id, assistant.id, profile.uid, profile.compatibleType.name, profile.model, AgentRunStatus.QUEUED)
            PersistAgentTurnResult(request.chatRoom, user, listOf(assistant), listOf(run)).also {
                persisted.complete(it)
                messages.value = messages.value + listOf(user, assistant)
                runs.value = listOf(run)
            }
        }
        val model = createViewModel(
            combined = false,
            windowed = paged,
            targetMessageId = if (deepLink) target else -1,
            testFeatures = features.copy(
                conversationGitHub = if (imported) emptyMap() else mapOf(7 to workspace),
                githubProfileOverrides = if (imported) emptyMap() else mapOf(profile.uid to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway"))
            )
        )
        val dispatched = CompletableDeferred<AgentRunRequest>()
        every { coordinator.start(any()) } answers {
            assertTrue(persisted.isCompleted)
            dispatched.complete(firstArg<List<AgentRunRequest>>().single())
            Unit
        }
        if (paged) {
            withTimeout(5_000) { model.isLoaded.first { it } }
            assertEquals(40, model.groupedMessages.value.userMessages.size)
            assertEquals(if (deepLink) historicalEnd - 78 else (historyTurns - 40) * 2 + 1, model.groupedMessages.value.userMessages.first().id)
            if (expandedWindow) {
                for (expectedTurns in listOf(80, 120)) {
                    model.loadOlderMessages()
                    withTimeout(5_000) { model.groupedMessages.first { it.userMessages.size == expectedTurns } }
                }
                assertEquals(if (deepLink) historicalEnd else newUserId - 2, model.groupedMessages.value.userMessages.last().id)
                assertEquals(0, model.latestHistoryJump.value)
            }
            if (scroll) {
                model.loadOlderMessages()
                withTimeout(5_000) { model.groupedMessages.first { it.userMessages.size == 45 } }
            }
        }
        if (disabledTools) model.disableAllChatTools()
        model.question.edit { replace(0, length, "What is the repository status?") }
        model.askQuestion()
        if (pendingSubmission) {
            withTimeout(10_000) { model.attachmentNotice.first { it.orEmpty().contains("previous gateway submission") } }
            assertEquals("What is the repository status?", model.question.text.toString())
            coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
            verify(exactly = 0) { coordinator.start(any()) }
            return
        }
        val handoff = withTimeout(10_000) { dispatched.await() }
        val accepted = persisted.await()
        assertEquals(accepted.runs.single().runId, handoff.runId)
        assertEquals(accepted.userMessage.id, handoff.userMessages.last().id)
        assertEquals(accepted.assistantMessages.single().id, handoff.assistantMessage.id)
        if (paged) {
            assertEquals((1..newUserId step 2).toList(), handoff.userMessages.map(MessageV2::id))
            assertEquals("Evidence 1", handoff.assistantMessages.first().first().content)
            if (deepLink) {
                withTimeout(5_000) { model.latestHistoryJump.first { it > 0 } }
                assertFalse(model.newerHistoryAvailable.value)
                assertEquals(newUserId, model.groupedMessages.value.userMessages.last().id)
                assertEquals(40, model.groupedMessages.value.userMessages.size)
                assertEquals(newUserId - 78, model.groupedMessages.value.userMessages.first().id)
                assertEquals(1, model.latestHistoryJump.value)
            } else {
                coVerify(exactly = 0) { repository.centeredWindowEnd(any(), any(), any()) }
                if (expandedWindow) {
                    withTimeout(5_000) { model.groupedMessages.first { it.userMessages.lastOrNull()?.id == newUserId } }
                    assertEquals(120, model.groupedMessages.value.userMessages.size)
                    assertEquals(newUserId - 238, model.groupedMessages.value.userMessages.first().id)
                    assertEquals(0, model.latestHistoryJump.value)
                    assertFalse(model.newerHistoryAvailable.value)
                }
            }
        }
        assertEquals(workspace, handoff.chatToolConfig?.github)
        assertEquals(profile.model, handoff.platform.model)
        assertEquals(disabledTools, handoff.chatToolConfig?.allToolsDisabled)
        assertEquals(!disabledTools, requireNotNull(handoff.gatewayAdmissionAllowed).invoke())
        model.disableAllChatTools()
        assertFalse(requireNotNull(handoff.gatewayAdmissionAllowed).invoke())
        coVerify(exactly = 0) { repository.finishQueuedAgentRun(any(), any(), any(), any()) }
    }

    @Test fun rejectedFreeProfileShowsItsNoticeBeforeOffMainDiagnosticPersistenceCompletes() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val caller = Thread.currentThread()
        val entered = CompletableDeferred<Thread>()
        val releaseStorage = java.util.concurrent.CountDownLatch(1)
        val folder = java.nio.file.Files.createTempDirectory("preflight-thread").toFile()
        try {
            dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.initialize {
                entered.complete(Thread.currentThread())
                check(releaseStorage.await(10, java.util.concurrent.TimeUnit.SECONDS))
                java.io.File(folder, "failures.json")
            }
            val model = createViewModel(combined = false)
            val profile = profiles.first().copy(
                apiUrl = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.OPENCODE.apiUrl,
                compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.FREE
            )
            val reject = ChatViewModel::class.java.getDeclaredMethod("rejectUnavailableFreeProfile", PlatformV2::class.java).apply { isAccessible = true }
            assertEquals(true, reject.invoke(model, profile))
            assertTrue(model.freeProviderNotice.value.orEmpty().contains("Your draft and conversation are kept"))
            verify(exactly = 0) { coordinator.start(any()) }
            val storageThread = withContext(Dispatchers.IO) { withTimeout(10_000) { entered.await() } }
            assertNotEquals(caller, storageThread)
            releaseStorage.countDown()
            val saved = withContext(Dispatchers.IO) { dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.snapshot(7) }
            assertEquals(1, saved.size)
            assertEquals(profile.uid, saved.single().profileUid)
            assertEquals(7, saved.single().chatId)
            assertEquals("preflight", saved.single().stage)
        } finally {
            releaseStorage.countDown()
            clearViewModels()
            withContext(Dispatchers.IO) { dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.clear() }
            folder.deleteRecursively()
        }
    }

    @Test fun freshCombinedChatHandlesImmediateEmptyRunEmission() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(chatId = 0)
        assertEquals(ConversationMode.COMBINED, model.chatRoom.value.conversationMode)
        assertTrue(model.combinedFailures.value.isEmpty())
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun restoredCombinedChatPublishesEveryFailureWithoutReplacingSuccessfulReply() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.FAILED))
        val model = createViewModel()
        assertEquals(setOf("profile-2", "profile-3"), model.combinedFailures.value.map { it.profileUid }.toSet())
        assertTrue(model.combinedFailures.value.all { it.details == "HTTP 502" && it.retryAllowed })
        assertEquals("A complete useful response.", model.groupedMessages.value.assistantMessages.single().first().content)
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun pendingRecoveryPublishesFailuresAndKeepsUnaffectedProfileRunning() = runTest(dispatcher) {
        val recovery = CompletableDeferred<Unit>()
        StartupRecoveryGate.start(backgroundScope) { recovery.await() }
        seedTurn(listOf(AgentRunStatus.RUNNING, AgentRunStatus.FAILED, AgentRunStatus.FAILED))
        val model = createViewModel()
        assertTrue(model.combinedFailures.value.isEmpty())
        recovery.complete(Unit)
        runCurrent()
        assertEquals(setOf("profile-2", "profile-3"), model.combinedFailures.value.map { it.profileUid }.toSet())
        assertEquals(ChatViewModel.LoadingState.Loading, model.loadingStates.value.first())
        assertEquals(setOf("run-1"), activeRuns.value.keys)
        verify(exactly = 0) { coordinator.cancelRuns(any()) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
    }

    @Test fun initialPreflightWaitRestoresItsObservableDeadlineWithoutAnErrorOrTimelineFailure() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.COMPLETED))
        val waiting = runs.value[1]
        assertNull(waiting.terminalError)
        assertTrue(messages.value.single { it.currentRunId == waiting.runId }.timeline.isEmpty())
        val model = createViewModel()
        val pending = model.combinedFailures.value.single()
        assertEquals(waiting.runId, pending.attemptId)
        assertFalse(pending.retryAllowed)
        assertNull(pending.retryAfterMillis)
        assertEquals("Paused by provider limit", pending.shortStatus(System.currentTimeMillis()))

        val deadline = ProviderWaitDeadline(waiting.runId, waiting.ownershipFence, System.currentTimeMillis() + 120_000)
        waitDeadlines.value = listOf(deadline)
        assertEquals(deadline.retryAt, model.combinedFailures.value.single().retryAfterMillis)
        assertEquals("RATE_LIMIT", model.combinedFailures.value.single().category)
        model.retryCombinedProfile(1, waiting.profileUid)
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentRetry(any()) }

        val extended = deadline.withSchedule(deadline.retryAt + 60_000)
        waitDeadlines.value = listOf(extended)
        assertEquals(deadline.retryAt, extended.retryAt)
        assertEquals(extended.effectiveRetryAt, model.combinedFailures.value.single().retryAfterMillis)
        clearViewModels()
        val restored = createViewModel()
        assertEquals(extended.effectiveRetryAt, restored.combinedFailures.value.single().retryAfterMillis)
        assertEquals(waiting.runId, restored.combinedFailures.value.single().attemptId)
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun simultaneousProfileFailuresDoNotCancelOtherProfiles() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(List(3) { AgentRunStatus.RUNNING })
        val model = createViewModel()
        runs.value = runs.value.mapIndexed { index, run ->
            if (index == 0) run else run.copy(status = AgentRunStatus.FAILED, terminalError = "HTTP 502")
        }
        activeRuns.value = activeRuns.value.filterKeys { it == "run-1" }
        assertEquals(setOf("profile-2", "profile-3"), model.combinedFailures.value.map { it.profileUid }.toSet())
        assertEquals(listOf(ChatViewModel.LoadingState.Loading, ChatViewModel.LoadingState.Idle, ChatViewModel.LoadingState.Idle), model.loadingStates.value)
        verify(exactly = 0) { coordinator.cancelRuns(any()) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun reopeningAfterProcessRecoveryRestoresSameFailureAttempts() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.FAILED))
        val first = createViewModel()
        val expected = withContext(Dispatchers.Default) { withTimeout(10_000) { first.combinedFailures.first { it.isNotEmpty() } } }
        assertEquals(2, expected.size)
        clearViewModels()
        StartupRecoveryGate.start(backgroundScope) {}
        val reopened = createViewModel()
        val restored = withContext(Dispatchers.Default) { withTimeout(10_000) { reopened.combinedFailures.first { it.isNotEmpty() } } }
        assertEquals(expected, restored)
        assertEquals("Saved draft", reopened.question.text.toString())
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun restoredPrimaryKeepsOwnershipWithoutReopeningHistoricalContributorFailureModal() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        val primary = runs.value.first().copy(runId = "combined-synthesis:primary", status = AgentRunStatus.RUNNING, synthesisKey = "root")
        runs.value = runs.value + primary
        messages.value = messages.value.map { if (it.platformType == "profile-1") it.copy(currentRunId = primary.runId, content = "Primary is writing") else it }
        activeRuns.value = mapOf(primary.runId to ActiveAgentRun(primary.runId, 7, primary.profileUid, primary.assistantMessageId))
        val model = createViewModel()
        assertTrue(model.combinedFailures.value.isEmpty())
        assertEquals(AgentRunStatus.FAILED, model.agentRunsById.value.getValue("run-2").status)
        assertEquals("HTTP 502", model.agentRunsById.value.getValue("run-2").terminalError)
        assertEquals(primary, model.agentRunsById.value.getValue(primary.runId))
        assertEquals(setOf(primary.runId), activeRuns.value.keys)
        assertEquals(ChatViewModel.LoadingState.Loading, model.loadingStates.value.first())
        assertEquals("Primary is writing", model.groupedMessages.value.assistantMessages.single().first().content)
        verify(exactly = 0) { coordinator.cancelRuns(any()) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun immediateDraftRestorationIsNotResetAfterConstructorReturns() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(combined = false)
        assertEquals("Saved draft", model.question.text.toString())
        model.leaveConversation {}
        verify(exactly = 1) { exitWork.enqueue(7, any()) }
        exitAction!!.invoke()
        coVerify { repository.saveComposerDraft(7, "Saved draft", "[]", any()) }
    }

    @Test fun viewModelCleanupFinishesIoBeforeReplacingMainDispatcher() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val ioStarted = CompletableDeferred<Unit>()
        val cancellationStarted = CompletableDeferred<Unit>()
        val releaseIo = CompletableDeferred<Unit>()
        val ioFinished = CompletableDeferred<Unit>()
        val connections = mockk<ToolConnectionRepository>(relaxed = true)
        coEvery { connections.getAllConnections() } coAnswers {
            try {
                ioStarted.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    cancellationStarted.complete(Unit)
                    releaseIo.await()
                    ioFinished.complete(Unit)
                }
            }
        }
        try {
            val model = createViewModel(combined = false, toolConnections = connections)
            assertEquals("Saved draft", model.question.text.toString())
            val owner = requireNotNull(model.viewModelScope.coroutineContext[Job])
            ioStarted.await()
            val clearing = async { clearViewModels() }
            cancellationStarted.await()
            assertFalse("Main must remain installed while cancelled IO is finishing", clearing.isCompleted)
            assertFalse(ioFinished.isCompleted)
            releaseIo.complete(Unit)
            clearing.await()
            assertTrue(ioFinished.isCompleted)
            assertTrue(owner.isCompleted)
            Dispatchers.setMain(StandardTestDispatcher(dispatcher.scheduler))
        } finally {
            releaseIo.complete(Unit)
        }
    }

    @Test fun interruptedResearchCannotRetryUntilReviewedAuthorizationAndOnlyResumesOnce() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.INTERRUPTED, AgentRunStatus.COMPLETED, AgentRunStatus.COMPLETED))
        val original = interruptedResearch()
        val execution = MutableStateFlow(mapOf("root" to original))
        val research = researchStore(execution)
        coEvery { research.resumeExecution(any(), any(), any(), any(), any()) } answers {
            assertEquals(original.attempt, arg(4))
            assertEquals(true, arg<Boolean>(3))
            original.resume(arg(1), 40, reconciled = true).also { execution.value = mapOf("root" to it) }
        }
        val model = createViewModel(research = research)
        model.retryResearch("root")
        model.reviewInterruptedResearch("root")
        val review = requireNotNull(model.interruptedResearchReview.value)
        assertEquals(listOf("run-1"), review.requests.map { it.runId })
        coVerify(exactly = 0) { research.resumeExecution(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        model.authorizeReviewedResearchAttempt("unreviewed-action")
        coVerify(exactly = 0) { research.resumeExecution(any(), any(), any(), any(), any()) }
        model.authorizeReviewedResearchAttempt(review.actionId)
        model.authorizeReviewedResearchAttempt(review.actionId)
        model.retryResearch("root")
        coVerify(exactly = 1) { research.resumeExecution("root", review.actionId, true, true, original.attempt) }
        assertEquals(1L, execution.value.getValue("root").attempt.generation)
        assertEquals(ResearchAttemptState.INTERRUPTED, execution.value.getValue("root").previousAttempts.single().state)
        assertEquals(null, model.interruptedResearchReview.value)
    }

    @Test fun staleOrDismissedInterruptedReviewCannotAuthorizeANewGeneration() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.INTERRUPTED, AgentRunStatus.COMPLETED, AgentRunStatus.COMPLETED))
        val original = interruptedResearch()
        val execution = MutableStateFlow(mapOf("root" to original))
        val research = researchStore(execution)
        val model = createViewModel(research = research)
        model.reviewInterruptedResearch("root")
        val dismissed = requireNotNull(model.interruptedResearchReview.value)
        model.dismissInterruptedResearchReview()
        model.authorizeReviewedResearchAttempt(dismissed.actionId)
        model.reviewInterruptedResearch("root")
        val stale = requireNotNull(model.interruptedResearchReview.value)
        execution.value = mapOf("root" to original.resume("another-authorized-action", 40, reconciled = true))
        model.authorizeReviewedResearchAttempt(stale.actionId)
        coVerify(exactly = 0) { research.resumeExecution(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        assertTrue(model.attachmentNotice.value.orEmpty().contains("attempt changed"))
    }

    @Test fun completedEditorialAnswerCreatesNewAcceptedTurnBeforeDispatchInsteadOfResuming() = runTest(dispatcher) {
        verifyExplicitRevision(archived = false, scope = backgroundScope)
    }

    @Test fun archivedEditorialSelectionCreatesRevisionOfThatAnswerWhileRetainingLatestPartial() = runTest(dispatcher) {
        verifyExplicitRevision(archived = true, scope = backgroundScope)
    }

    @Test fun explicitLongAnswerOptOutRemainsStrictWhenRevisingAnArchivedAnswer() = runTest(dispatcher) {
        verifyExplicitRevision(archived = true, scope = backgroundScope, combinedSettings = ConversationCombinedSettings(continueLongAnswers = false))
    }

    @Test fun aStaleDisplayedRevisionCallbackCannotSilentlyTargetTheLatestAnswer() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val selectedRun = seedEditorialRevision(archived = true)
        val model = createViewModel()
        val owner = model.groupedMessages.value.assistantMessages.single().first { it.id == selectedRun.assistantMessageId }
        val target = CombinedAnswerRevisionTarget.capture(owner, selectedRun)
        model.showNextAssistantRevision(0, 0)
        model.reviseCombinedAnswer(0, target)
        coVerify(exactly = 0) { repository.prepareCombinedTurn(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.regenerateCombinedTurn(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.prepareCombinedRetry(any(), any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        assertTrue(model.attachmentNotice.value.orEmpty().contains("selected answer changed"))
    }

    private suspend fun verifyExplicitRevision(archived: Boolean, scope: CoroutineScope, combinedSettings: ConversationCombinedSettings? = null) {
        // Room callbacks must rejoin serialized Main before a UI action reads startup state.
        // Other startup tests keep Unconfined Main to exercise immediate cached emissions.
        Dispatchers.setMain(StandardTestDispatcher(dispatcher.scheduler))
        StartupRecoveryGate.start(scope) {}
        val selectedRun = seedEditorialRevision(archived)
        val legacyPolicy = requireNotNull(CombinedAcceptedTurn.decode(selectedRun.synthesisSnapshot)).context.requested
        assertEquals(1, legacyPolicy.version)
        assertFalse(legacyPolicy.appendContinuations)
        assertFalse(legacyPolicy.settings.continueLongAnswers)
        val originalOwner = messages.value.single { it.id == selectedRun.assistantMessageId }
        val room = ChatRoomV2(id = 7, title = "Saved chat", conversationMode = ConversationMode.COMBINED, enabledPlatform = profiles.map { it.uid }, activePlatform = profiles.map { it.uid })
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChatDatabaseV2::class.java).build()
        try {
            db.chatRoomDao().addChatRoom(room)
            db.messageDao().addMessages(*messages.value.toTypedArray())
            runs.value.forEach { db.agentRunDao().upsert(it) }
            val dao = db.agentPersistenceDao()
            val expectedTarget = CombinedAnswerRevisionTarget.capture(originalOwner, selectedRun)
            val restoredOwner = dao.getMessages(7).single { it.id == originalOwner.id }
            assertEquals("The completed assessment must survive the same Room restoration used during startup", expectedTarget, CombinedAnswerRevisionTarget.capture(restoredOwner, selectedRun))
            var committed: PersistAgentTurnResult? = null
            var savedAcceptance: CombinedAcceptedTurn? = null
            val started = CompletableDeferred<List<AgentRunRequest>>()
            coEvery { repository.prepareCombinedTurn(any(), any(), any(), any(), any()) } answers {
                firstArg<CombinedExecutionContext>().let { it.copy(plan = CombinedPolicyResolver.resolve(it.requested)) }
            }
            coEvery { repository.regenerateCombinedTurn(any(), any(), any(), any()) } coAnswers {
                val accepted = arg<CombinedAcceptedTurn>(3)
                savedAcceptance = accepted
                dao.regenerateCombinedTurn(arg(0), arg(1), arg<List<AgentRunDraft>>(2), accepted).also { committed = it }
            }
            every { coordinator.start(any()) } answers {
                assertTrue("No provider starts before the Room transaction completes", committed != null)
                started.complete(firstArg())
                Unit
            }
            val model = createViewModel(combinedSettings = combinedSettings)
            coEvery { repository.fetchMessageReferencesV2(7) } coAnswers { dao.getMessages(7) }
            // Messages and run receipts are restored independently. The revision
            // action is available only when its selected answer and run agree.
            withContext(Dispatchers.Default) {
                withTimeout(20_000) {
                    combine(model.groupedMessages, model.agentRunsById) { messages, runs -> messages to runs }
                        .first { (messages, runs) ->
                            runs[selectedRun.runId] == selectedRun &&
                                messages.userMessages.any { it.id == selectedRun.userMessageId } &&
                                messages.assistantMessages.flatten().any { answer ->
                                    answer.id == selectedRun.assistantMessageId &&
                                        answer.currentRunId == originalOwner.currentRunId &&
                                        answer.ownershipFence == originalOwner.ownershipFence &&
                                        answer.activeRevisionIndex == originalOwner.activeRevisionIndex &&
                                        answer.effectiveRunId() == selectedRun.runId
                                }
                        }.first
                }
            }
            val target = withContext(Dispatchers.Main) {
                val owner = model.groupedMessages.value.assistantMessages.single().first { it.id == selectedRun.assistantMessageId }
                CombinedAnswerRevisionTarget.capture(owner, selectedRun).also { target ->
                    assertEquals(expectedTarget, target)
                    model.reviseCombinedAnswer(0, target)
                    assertNull("The selected revision action must be accepted before waiting for dispatch", model.attachmentNotice.value)
                }
            }
            val requests = withContext(Dispatchers.Default) { withTimeout(20_000) { started.await() } }
            val accepted = requireNotNull(savedAcceptance)
            assertEquals(target, accepted.revisionOf)
            assertEquals("selected-root", accepted.parentRootBudgetId)
            assertNotEquals("selected-root", accepted.context.rootBudgetId)
            assertNotEquals("latest-root", accepted.context.rootBudgetId)
            assertTrue(accepted.context.requested.singlePass)
            assertEquals("A new revision uses current preferences without changing its frozen predecessor", combinedSettings?.continueLongAnswers ?: true, accepted.context.requested.appendContinuations)
            assertEquals(profiles.map { it.uid }, requests.map { it.platform.uid })
            assertTrue(requests.all { it.runId != selectedRun.runId && it.runId != originalOwner.currentRunId })
            assertTrue(requests.all { it.chatToolConfig?.combined?.rootBudgetId == accepted.context.rootBudgetId })
            val retained = requireNotNull(dao.recoveryMessage(originalOwner.id)).revisions
            assertEquals(originalOwner.content, retained.first().content)
            assertEquals(originalOwner.effectiveContent(), retained.last().content)
            assertEquals(selectedRun, dao.recoveryRun(selectedRun.runId))
            if (archived) {
                assertEquals(2, retained.size)
                assertEquals("combined-synthesis:latest", accepted.revisionOf?.currentRunId)
                assertEquals("combined-synthesis:selected", accepted.revisionOf?.runId)
            }
            coVerify(exactly = 1) { repository.regenerateCombinedTurn(any(), any(), any(), any()) }
            coVerify(exactly = 0) { repository.prepareCombinedRetry(any(), any()) }
            coVerify(exactly = 0) { repository.persistAgentRetry(any()) }
        } finally {
            clearViewModels()
            db.close()
            Dispatchers.setMain(dispatcher)
        }
    }

    private fun seedEditorialRevision(archived: Boolean): AgentRun {
        seedTurn(List(3) { AgentRunStatus.COMPLETED }, ConversationCombinedSettings(continueLongAnswers = false))
        val original = messages.value.first { it.platformType != null }.copy(linkedMessageId = 1)
        val body = "The original complete answer needs more detail."
        val report = CombinedQualityReport(answerDigest = researchHash(body), status = "CORRECTION_REQUIRED", finalAssessment = true, protocolComplete = true, correctionRequired = true, lengthCompliance = "UNMET")
        val selected = original.copy(
            content = body,
            currentRunId = "combined-synthesis:selected",
            ownershipFence = 2,
            combinedSources = listOf(CombinedModelResponse("profile-1", "Source", content = "Saved source body.")),
            timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = body), AssistantTimelineItem(AssistantTimelineItemType.NOTICE, combinedQuality = report))
        )
        val originalAcceptance = requireNotNull(CombinedAcceptedTurn.decode(runs.value.first().synthesisSnapshot))
        val lineage = originalAcceptance.copy(context = originalAcceptance.context.copy(rootBudgetId = "selected-root"))
        val selectedRun = runs.value.first().copy(runId = requireNotNull(selected.currentRunId), status = AgentRunStatus.FAILED, ownershipFence = selected.ownershipFence, terminalError = "COMBINED_PARTIAL", synthesisKey = researchHash(lineage.encode()), synthesisSnapshot = lineage.encode())
        val current = if (archived) {
            selected.copy(
                content = "Latest unfinished answer",
                currentRunId = "combined-synthesis:latest",
                ownershipFence = 3,
                activeRevisionIndex = 0,
                revisions = listOf(requireNotNull(selected.snapshotLatestAssistantRevision(1))),
                timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "Latest unfinished answer"))
            )
        } else {
            selected
        }
        messages.value = messages.value.map { row ->
            if (row.id == current.id) {
                current
            } else if (row.platformType != null) {
                row.copy(linkedMessageId = 1)
            } else {
                row
            }
        }
        runs.value = runs.value.drop(1) + selectedRun + if (archived) listOf(selectedRun.copy(runId = requireNotNull(current.currentRunId), ownershipFence = current.ownershipFence, terminalError = "NETWORK_ERROR", synthesisSnapshot = lineage.copy(context = lineage.context.copy(rootBudgetId = "latest-root")).encode())) else emptyList()
        return selectedRun
    }

    private fun researchStore(execution: MutableStateFlow<Map<String, ResearchExecutionRecord>>): ResearchSessionStore = mockk<ResearchSessionStore>(relaxed = true).also { research ->
        every { research.executionState } returns execution
        every { research.sessions } returns MutableStateFlow(emptyMap())
    }

    private fun interruptedResearch(): ResearchExecutionRecord {
        val accepted = ResearchExecutionRecord.accept(
            AcceptedResearchTask(
                taskId = researchHash("task:root"), rootWorkId = "root", chatId = 7, originatingUserMessageId = 1,
                taskText = "Explain the findings", intent = "REQUIRED", participantUids = profiles.map { it.uid }, primaryUid = "profile-1",
                settingsRevision = "settings", sourceAuthorityRevision = "scope", acceptedAt = 10, targetSources = 5
            )
        )
        return accepted.transition(accepted.attempt.attemptId, 0, ResearchAttemptState.ANALYZING, 20, runId = "run-1", profileUid = "profile-1", dispatched = true)
            .transition(accepted.attempt.attemptId, 0, ResearchAttemptState.INTERRUPTED, 30)
    }

    private val exitWork = mockk<dev.chungjungsoo.gptmobile.data.chat.ConversationExitWork>(relaxed = true)
    private var exitAction: (suspend () -> Unit)? = null

    @Test fun restoredGatewaySelectionAndModelChangePrepareWithoutSubmittingTheDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val selected = profiles.single()
        val preparation = mockk<dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository>()
        val models = mutableListOf<String>()
        coEvery { preparation.prepareSelected(any(), any(), any(), any()) } coAnswers {
            val profile = firstArg<PlatformV2>()
            models += profile.model
            arg<(dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState?) -> Unit>(3)(
                dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationPhase.LOADING, "Loading exact model")
            )
            kotlinx.coroutines.awaitCancellation()
        }
        val model = createViewModel(combined = false, modelPreparation = preparation)
        assertEquals(listOf(selected.model), models)
        assertEquals("Saved draft", model.question.text.toString())
        model.updateChatPlatformModels(mapOf(selected.uid to "exact-chat-override"))
        assertEquals(listOf(selected.model, "exact-chat-override"), models)
        assertEquals("exact-chat-override", model.gatewayModelPreparation.value[selected.uid]?.model)
        assertEquals("Saved draft", model.question.text.toString())
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        model.togglePlatformDisabled(selected.uid)
        assertTrue(model.gatewayModelPreparation.value.isEmpty())
    }

    @Test fun selectedModelPreparationUsesTheSameConversationReasoningOverrideAsSend() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val selected = profiles.single()
        for (conversation in listOf(false, true)) {
            val preparation = mockk<dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository>()
            val requested = mutableListOf<dev.chungjungsoo.gptmobile.data.context.ReasoningMode>()
            val prepared = CompletableDeferred<Unit>()
            coEvery { preparation.prepareSelected(any(), any(), any(), any()) } coAnswers {
                requested += secondArg<dev.chungjungsoo.gptmobile.data.context.ReasoningMode>()
                prepared.complete(Unit)
                null
            }
            val settings = features.copy(
                llamaReasoningModes = mapOf(selected.uid to if (conversation) dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF else dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON),
                conversationReasoning = mapOf(7 to conversation)
            )
            createViewModel(combined = false, modelPreparation = preparation, testFeatures = settings)
            withTimeout(5_000) { prepared.await() }
            assertEquals(listOf(if (conversation) dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON else dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF), requested)
            clearViewModels()
        }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun clearingConversationReasoningRestoresTheExplicitProfileModeAndKeepsTheDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val profile = profiles.first().copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA, reasoning = false)
        profiles = listOf(profile)
        val mode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val original = features.copy(llamaReasoningModes = mapOf(profile.uid to mode), conversationReasoning = mapOf(7 to false, 8 to true))
        val settings = mockk<SettingRepository>(relaxed = true)
        var saved = original
        coEvery { settings.mutateFeatureSettings(any()) } answers { firstArg<(AppFeatureSettings) -> AppFeatureSettings>()(saved).also { saved = it } }
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>(relaxed = true)
        coEvery { capabilities.check(any(), mode, true) } returns dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(
            profile.uid, profile.model, mode, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNSUPPORTED,
            "opaque", "runtime", System.currentTimeMillis(), "REASONING_ON_UNSUPPORTED", true, false
        )
        val model = createViewModel(combined = false, testFeatures = original, settings = settings, reasoningCapabilities = capabilities)
        assertEquals(false, model.chatToolConfig.value.reasoning)
        model.setConversationReasoning(null)
        assertNull(model.chatToolConfig.value.reasoning)
        assertEquals(original.copy(conversationReasoning = mapOf(8 to true)), saved)
        coVerify(exactly = 0) { capabilities.check(any(), any(), any()) }
        model.askQuestion()
        assertEquals(mode, model.reasoningAdmissionNotice.value?.requested)
        assertEquals("Saved draft", model.question.text.toString())
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun strictOffSendPreservesDraftAndExplicitRecheckNeverAutomaticallyDispatches() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single().copy(model = "exact-chat-override")
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        val unsupported = dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNSUPPORTED, "opaque", "runtime", System.currentTimeMillis(), "REASONING_OFF_UNSUPPORTED", true, false)
        val supported = unsupported.copy(status = dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, safeReasonCode = null, supportVerified = true)
        // Cached support cannot admit Send; both Send and manual Recheck require fresh evidence.
        coEvery { capabilities.check(any(), any(), false) } returns supported
        coEvery { capabilities.check(any(), any(), true) } returnsMany listOf(unsupported, unsupported, supported, supported)
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = 71)
            val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = 71, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, 71, 72, profile.uid, profile.compatibleType.name, profile.model)
            PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run))
        }
        val dispatched = CompletableDeferred<Unit>()
        every { coordinator.start(any()) } answers {
            dispatched.complete(Unit)
            Unit
        }
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities)
        model.updateChatPlatformModels(mapOf(profile.uid to profile.model))
        model.question.edit { replace(0, length, "Keep this draft") }
        model.askQuestion()
        model.askQuestion()
        assertEquals("Keep this draft", model.question.text.toString())
        assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, model.reasoningAdmissionNotice.value?.requested)
        assertEquals(profile.model, model.reasoningAdmissionNotice.value?.model)
        model.recheckReasoningAdmission()
        assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, model.reasoningAdmissionNotice.value?.state?.observation?.status)
        assertEquals("Keep this draft", model.question.text.toString())
        coVerify(exactly = 0) { capabilities.check(any(), any(), false) }
        coVerify(exactly = 3) { capabilities.check(match { it.uid == profile.uid && it.model == profile.model }, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, true) }
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }

        model.askQuestion()
        withTimeout(5000) { dispatched.await() }
        assertEquals("", model.question.text.toString())
        coVerify(exactly = 4) { capabilities.check(match { it.uid == profile.uid && it.model == profile.model }, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, true) }
        coVerify(exactly = 1) { repository.persistAgentTurn(match { it.userMessage.content == "Keep this draft" && it.runs.single().modelSnapshot == profile.model }) }
        verify(exactly = 1) { coordinator.start(any()) }
    }

    @Test fun draftChangedDuringReasoningCheckCannotSendTheOldRequest() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single()
        val result = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { result.await() }
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities)
        model.question.edit { replace(0, length, "Original draft") }
        model.askQuestion()
        assertEquals(setOf(ChatViewModel.SendPreparation.MODEL_CHECK), model.sendPreparation.value)
        repeat(7) { model.askQuestion() }
        coVerify(exactly = 1) { capabilities.check(any(), any(), any()) }
        model.question.edit { replace(0, length, "Newer draft") }
        result.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "opaque", "runtime", System.currentTimeMillis(), null, true, true))
        assertEquals("Newer draft", model.question.text.toString())
        assertTrue(model.sendPreparation.value.isEmpty())
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun preparingSendCoalescesTapsAndAutomaticallySubmitsOnceAfterBothChecks() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single()
        val check = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val gateway = CompletableDeferred<String?>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { check.await() }
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = 71)
            val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = 71, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, 71, 72, profile.uid, profile.compatibleType.name, profile.model)
            PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run))
        }
        val dispatched = CompletableDeferred<Unit>()
        every { coordinator.start(any()) } answers {
            dispatched.complete(Unit)
            Unit
        }
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities)
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } coAnswers { gateway.await() }
        model.question.edit { replace(0, length, "Send this once") }
        model.askQuestion()
        repeat(7) { model.askQuestion() }
        assertEquals("Send this once", model.question.text.toString())
        assertEquals(setOf(ChatViewModel.SendPreparation.MODEL_CHECK), model.sendPreparation.value)
        check.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "configuration", "runtime", System.currentTimeMillis(), null, true, true))
        withTimeout(5000) { model.sendPreparation.first { it == setOf(ChatViewModel.SendPreparation.GATEWAY_CHECK) } }
        repeat(7) { model.askQuestion() }
        gateway.complete(null)
        withTimeout(5000) { dispatched.await() }
        assertTrue(model.sendPreparation.value.isEmpty())
        assertEquals("", model.question.text.toString())
        coVerify(exactly = 1) { capabilities.check(any(), any(), any()) }
        coVerify(exactly = 1) { repository.persistAgentTurn(any()) }
        verify(exactly = 1) { coordinator.start(any()) }
    }

    // A configured LAN profile in a normal chat runs route selection, model
    // qualification and the saved-conversation check. An explicit Gateway room
    // takes the durable queue path instead and cannot reproduce this regression.
    private inner class GatewayComposer(private val effort: IntelligenceEffort? = null) {
        private val profile = profiles.first().copy(
            compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA,
            apiUrl = "http://192.168.1.7:8090/v1"
        )
        private val selected = profile.copy(model = "exact-chat-override")
        private val mode = if (effort == null) ReasoningMode.OFF else ReasoningMode.AUTO
        private val known = mockk<GatewayKnownProfileStore>()
        private val capabilities = mockk<ReasoningCapabilityRepository>()
        private val settings = mockk<SettingRepository>(relaxed = true)
        private val saved = MutableStateFlow(features.copy(conversationIntelligenceEffort = effort?.let { mapOf(7 to it) }.orEmpty()))
        private val dispatched = CompletableDeferred<AgentRunRequest>()
        val ready = ReasoningCapabilityObservation(
            selected.uid, selected.model, mode, ReasoningCapabilityStatus.SUPPORTED,
            "config", "runtime", System.currentTimeMillis(), null, true, true
        )
        var check = CompletableDeferred<ReasoningCapabilityObservation>()
        val admission = CompletableDeferred<String?>()
        val model: ChatViewModel

        init {
            profiles = listOf(profile)
            coEvery { capabilities.check(any(), any(), any()) } coAnswers { check.await() }
            coEvery { repository.persistAgentTurn(any()) } answers {
                val request = firstArg<PersistAgentTurnRequest>()
                val draft = request.runs.single()
                val user = request.userMessage.copy(id = 71)
                val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = draft.profileUid, linkedMessageId = user.id, currentRunId = draft.runId)
                val run = AgentRun(draft.runId, 7, user.id, answer.id, draft.profileUid, draft.providerSnapshot, draft.modelSnapshot)
                PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run))
            }
            every { coordinator.start(any()) } answers {
                dispatched.complete(firstArg<List<AgentRunRequest>>().single())
                Unit
            }
            model = createViewModel(
                combined = false,
                settings = settings,
                featureHistory = saved,
                reasoningCapabilities = capabilities,
                knownGatewayProfiles = known,
                configureDependencies = {
                    coEvery { settings.getFeatureSettings() } answers { saved.value }
                    coEvery { repository.fetchChatPlatformModels(7) } returns mapOf(selected.uid to selected.model)
                }
            )
            coEvery { coordinator.gatewayConversationWriteBlocker(7) } coAnswers { admission.await() }
        }

        suspend fun makeExclusive() {
            val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
            saved.value = saved.value.copy(gatewayExclusiveConnections = setOf(key))
            withTimeout(5_000) { model.featureSettings.first { key in it.gatewayExclusiveConnections } }
        }

        fun assertKept() {
            assertEquals("Saved draft", model.question.text.toString())
            assertEquals(ConversationMode.STANDARD, model.chatRoom.value.conversationMode)
            assertTrue(model.sendPreparation.value.isEmpty())
            assertFalse(model.attachmentNotice.value.isNullOrBlank())
            coVerify(exactly = 0) { known.matchingRoute(any(), any()) }
            coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
            verify(exactly = 0) { coordinator.start(any()) }
        }

        suspend fun assertSentOnce(checks: Int = 1) {
            val request = withTimeout(5_000) { dispatched.await() }
            withTimeout(5_000) { model.sendPreparation.first { it.isEmpty() } }
            assertEquals("Saved draft", request.userMessages.single().content)
            assertEquals(selected, request.platform)
            assertEquals(effort, request.chatToolConfig?.intelligenceEffort)
            assertEquals(ConversationMode.STANDARD, model.chatRoom.value.conversationMode)
            assertEquals("", model.question.text.toString())
            coVerify(exactly = checks) { capabilities.check(selected, mode, any()) }
            coVerify(exactly = 0) { known.matchingRoute(any(), any()) }
            coVerify(exactly = 1) { coordinator.hasUnconfirmedGatewayAdmission(7, selected.uid) }
            coVerify(exactly = 1) { repository.persistAgentTurn(any()) }
            verify(exactly = 1) { coordinator.start(any()) }
        }
    }

    @Test fun ordinaryGatewayProfileSendsWhenAllChecksCompleteInline() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        for (effort in IntelligenceEffort.entries.take(6)) {
            val chat = GatewayComposer(effort)
            chat.check.complete(chat.ready)
            chat.admission.complete(null)
            chat.model.askQuestion()
            chat.assertSentOnce()
            clearViewModels()
            clearMocks(repository, coordinator, answers = false, recordedCalls = true)
        }
    }

    @Test fun ordinaryGatewayProfileResumesOnceAcrossBothSuspensionsAndRepeatedTaps() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer(IntelligenceEffort.PRO)
        chat.model.askQuestion()
        assertTrue(ChatViewModel.SendPreparation.MODEL_CHECK in chat.model.sendPreparation.value)
        repeat(4) { chat.model.askQuestion() }
        chat.check.complete(chat.ready)
        withTimeout(5_000) { chat.model.sendPreparation.first { it == setOf(ChatViewModel.SendPreparation.GATEWAY_CHECK) } }
        assertEquals("Saved draft", chat.model.question.text.toString())
        repeat(4) { chat.model.askQuestion() }
        chat.admission.complete(null)
        chat.assertSentOnce()
    }

    @Test fun ordinaryGatewayProfileStillHonoursTheSavedConversationBlocker() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.check.complete(chat.ready)
        chat.admission.complete("This conversation is read-only.")
        chat.model.askQuestion()
        withTimeout(5_000) { chat.model.sendPreparation.first { it.isEmpty() } }
        chat.assertKept()
        assertEquals("This conversation is read-only.", chat.model.attachmentNotice.value)
    }

    @Test fun changingGatewayOwnershipDuringModelCheckDoesNotSwitchRoutes() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.admission.complete(null)
        chat.model.askQuestion()
        assertTrue(ChatViewModel.SendPreparation.MODEL_CHECK in chat.model.sendPreparation.value)
        chat.makeExclusive()
        chat.check.complete(chat.ready)
        withTimeout(5_000) { chat.model.sendPreparation.first { it.isEmpty() } }
        chat.assertKept()
    }

    @Test fun stalledGatewaySelectionCheckReleasesSendAndLetsTheUserRetry() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.admission.complete(null)
        chat.model.askQuestion()
        assertTrue(ChatViewModel.SendPreparation.MODEL_CHECK in chat.model.sendPreparation.value)
        advanceTimeBy(150_000)
        runCurrent()
        chat.assertKept()
        val message = chat.model.attachmentNotice.value.orEmpty().lowercase()
        assertTrue(message.contains("timed out") || message.contains("too long") || message.contains("taking longer"))
        chat.check.complete(chat.ready)
        runCurrent()
        chat.assertKept()
        chat.model.askQuestion()
        chat.assertSentOnce(checks = 2)
    }

    @Test fun stalledConversationCheckCannotDispatchLateOrBlockARetry() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.check.complete(chat.ready)
        chat.model.askQuestion()
        assertTrue(ChatViewModel.SendPreparation.GATEWAY_CHECK in chat.model.sendPreparation.value)
        advanceTimeBy(16_000)
        runCurrent()
        chat.assertKept()
        assertTrue(chat.model.attachmentNotice.value.orEmpty().contains("timed out"))
        chat.admission.complete(null)
        runCurrent()
        chat.assertKept()
        chat.model.askQuestion()
        chat.assertSentOnce(checks = 2)
    }

    @Test fun mismatchedModelProofCannotDispatchOrSubstituteAnotherModel() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.check.complete(chat.ready.copy(model = "another-model"))
        chat.admission.complete(null)
        chat.model.askQuestion()
        withTimeout(5_000) { chat.model.sendPreparation.first { it.isEmpty() } }
        chat.assertKept()
        coVerify(exactly = 0) { coordinator.hasUnconfirmedGatewayAdmission(any(), any()) }
    }

    @Test fun staleRecheckCannotCancelAnActiveGatewaySendOrLeaveItBusy() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val chat = GatewayComposer()
        chat.admission.complete(null)
        chat.check.complete(chat.ready.copy(status = ReasoningCapabilityStatus.UNSUPPORTED, supportVerified = false, safeReasonCode = "REASONING_OFF_UNSUPPORTED"))
        chat.model.askQuestion()
        withTimeout(5_000) { chat.model.sendPreparation.first { it.isEmpty() } }
        chat.assertKept()
        assertEquals(ReasoningMode.OFF, chat.model.reasoningAdmissionNotice.value?.requested)
        chat.check = CompletableDeferred()
        chat.model.askQuestion()
        assertTrue(ChatViewModel.SendPreparation.MODEL_CHECK in chat.model.sendPreparation.value)
        chat.model.recheckReasoningAdmission()
        chat.check.complete(chat.ready)
        chat.assertSentOnce(checks = 2)
    }

    @Test fun connectionChangedDuringGatewayCheckCannotReuseTheEarlierModelAdmission() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single()
        val gateway = CompletableDeferred<String?>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } returns dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "configuration", "runtime", System.currentTimeMillis(), null, true, true)
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities)
        coEvery { coordinator.gatewayConversationWriteBlocker(7) } coAnswers { gateway.await() }
        model.question.edit { replace(0, length, "Keep the original request") }
        model.askQuestion()
        withTimeout(5000) { model.sendPreparation.first { ChatViewModel.SendPreparation.GATEWAY_CHECK in it } }
        profiles = listOf(profile.copy(apiUrl = "https://changed-connection.example/v1", token = "changed-test-account"))
        model.refreshLocalNetworkRequirement()
        withTimeout(5000) { model.platformsInApp.first { it == profiles } }
        gateway.complete(null)
        withTimeout(5000) { model.sendPreparation.first { it.isEmpty() } }
        assertEquals("Keep the original request", model.question.text.toString())
        assertTrue(model.attachmentNotice.value.orEmpty().contains("connection changed"))
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun unverifiedStrictModeIsExplainedWithoutClaimingTheModelIsUnsupported() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } returns dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNVERIFIED, "opaque", null, System.currentTimeMillis(), "REASONING_CAPABILITY_UNVERIFIED", false, false)
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities)
        model.question.edit { replace(0, length, "Retain me") }
        model.askQuestion()
        assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNVERIFIED, model.reasoningAdmissionNotice.value?.state?.observation?.status)
        assertEquals("Retain me", model.question.text.toString())
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun reasoningRecoveryChecksFrozenOffWithoutDispatchOrChangingSavedReplies() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) else it }
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(terminalError = "REASONING_OFF_UNSUPPORTED") else it }
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } answers {
            val profile = firstArg<PlatformV2>()
            dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, secondArg(), dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNSUPPORTED, "checked-config", "runtime", System.currentTimeMillis(), "REASONING_OFF_UNSUPPORTED", true, false)
        }
        val model = createViewModel(testFeatures = features.copy(llamaReasoningModes = mapOf("profile-2" to dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF)), reasoningCapabilities = capabilities)
        model.retryChat(0, 1)
        model.recheckReasoningFailure(1, "profile-2")
        coVerify(exactly = 1) { capabilities.check(match { it.uid == "profile-2" && it.model == "model-2" }, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, true) }
        assertFalse(model.reasoningRecoveries.value.getValue("run-2").qualified)
        assertFalse(model.combinedFailures.value.single().retryAllowed)
        model.retryCombinedProfile(1, "profile-2")
        assertEquals("A complete useful response.", model.groupedMessages.value.assistantMessages.single().first().content)
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun changedAutoPreferenceCannotReplaceTheFrozenOffRequest() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) else it }
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(terminalError = "REASONING_OFF_UNSUPPORTED") else it }
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        val model = createViewModel(testFeatures = features.copy(llamaReasoningModes = mapOf("profile-2" to dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO)), reasoningCapabilities = capabilities)
        model.recheckReasoningFailure(1, "profile-2")
        model.retryCombinedProfile(1, "profile-2")
        coVerify(exactly = 0) { capabilities.check(any(), any(), any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        assertFalse(model.combinedFailures.value.single().retryAllowed)
        assertTrue(model.attachmentNotice.value.orEmpty().contains("start a new request"))
    }

    @Test fun onlyVerifiedExactReasoningQualificationUnlocksTheFailedContributor() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) else it }
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(terminalError = "REASONING_OFF_UNSUPPORTED") else it }
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } answers {
            val profile = firstArg<PlatformV2>()
            dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, secondArg(), dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "checked-config", "runtime", System.currentTimeMillis(), null, true, true)
        }
        val model = createViewModel(reasoningCapabilities = capabilities)
        assertFalse(model.combinedFailures.value.single().retryAllowed)
        model.recheckReasoningFailure(1, "profile-2")
        assertTrue(model.reasoningRecoveries.value.getValue("run-2").qualified)
        assertTrue(model.combinedFailures.value.single().retryAllowed)
        assertEquals(listOf("profile-2"), model.combinedFailures.value.map { it.profileUid })
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun selectionChangedDuringRecoveryClearsCheckingWithoutQualifyingTheOldProof() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) else it }
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(terminalError = "REASONING_OFF_UNSUPPORTED") else it }
        val result = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { result.await() }
        val model = createViewModel(reasoningCapabilities = capabilities)
        model.recheckReasoningFailure(1, "profile-2")
        assertTrue(model.reasoningRecoveries.value.getValue("run-2").checking)
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(token = "replacement-test-credential") else it }
        model.refreshLocalNetworkRequirement()
        withTimeout(5000) { model.platformsInApp.first { it == profiles } }
        result.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation("profile-2", "model-2", dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "old-configuration", "runtime", System.currentTimeMillis(), null, true, true))
        withTimeout(5000) { model.reasoningRecoveries.first { it["run-2"]?.checking != true } }
        assertFalse(model.reasoningRecoveries.value["run-2"]?.qualified == true)
        assertFalse(model.combinedFailures.value.single().retryAllowed)
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun billingUnavailableCannotBeReplayedByTheGenericRetryControl() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        seedTurn(listOf(AgentRunStatus.FAILED, AgentRunStatus.COMPLETED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-1") it.copy(terminalError = "BILLING_UNAVAILABLE: credit balance too low") else it }
        val model = createViewModel(combined = false)
        model.retryChat(0, 0)
        verify(exactly = 0) { coordinator.start(any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        assertTrue(model.attachmentNotice.value.orEmpty().contains("API quota"))
        assertEquals("A complete useful response.", model.groupedMessages.value.assistantMessages.single()[1].content)
    }

    @Test fun aRequalificationForAReplacedAttemptCannotUnlockTheNewAttempt() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.map { if (it.uid == "profile-2") it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) else it }
        seedTurn(listOf(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.COMPLETED))
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(terminalError = "REASONING_OFF_UNSUPPORTED") else it }
        val result = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { result.await() }
        val model = createViewModel(reasoningCapabilities = capabilities)
        model.recheckReasoningFailure(1, "profile-2")
        assertTrue(model.reasoningRecoveries.value.getValue("run-2").checking)
        runs.value = runs.value.map { if (it.profileUid == "profile-2") it.copy(runId = "replacement") else it }
        messages.value = messages.value.map { if (it.platformType == "profile-2") it.copy(currentRunId = "replacement") else it }
        result.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation("profile-2", "model-2", dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "checked-config", "runtime", System.currentTimeMillis(), null, true, true))
        assertFalse(model.reasoningRecoveries.value.values.any { it.qualified })
        assertFalse(model.combinedFailures.value.single().retryAllowed)
        verify(exactly = 0) { coordinator.start(any()) }
    }

    @Test fun dictatedTurnKeepsItsDraftDuringCheckingAndBindsOnlyTheAcceptedRun() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val profile = profiles.single()
        val check = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { check.await() }
        val persisted = CompletableDeferred<PersistAgentTurnResult>()
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = 71)
            val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = 71, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, 71, 72, profile.uid, profile.compatibleType.name, profile.model)
            PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run)).also { persisted.complete(it) }
        }
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities, testFeatures = features.withToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT, true))
        val web = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours")
        model.setComposerWebSearch(web)
        assertTrue(model.submitVoiceTranscript("These are my dictated words"))
        assertEquals(web, model.composerWebSearch.value)
        assertEquals(dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage.CHECKING, model.voiceAdmission.value?.stage)
        assertEquals("These are my dictated words", model.question.text.toString())
        assertTrue(model.attachmentNotice.value.orEmpty().contains("Checking the selected model"))
        check.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "configuration", "runtime", System.currentTimeMillis(), null, true, true))
        val accepted = withTimeout(5000) { persisted.await() }
        assertEquals(dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage.ACCEPTED, model.voiceAdmission.value?.stage)
        assertEquals(71, model.voiceAdmission.value?.userMessageId)
        assertEquals(accepted.runs.map { it.runId }, model.voiceAdmission.value?.runIds)
        assertNull(model.composerWebSearch.value)
        assertEquals("", model.question.text.toString())
        val acceptedIds = accepted.runs.mapTo(mutableSetOf()) { it.runId }
        model.stopVoiceTurn(acceptedIds.single())
        verify(exactly = 1) { coordinator.cancelRuns(acceptedIds) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
        assertEquals(acceptedIds, model.stoppedVoiceRuns.value)
    }

    @Test fun translateOnlyTreatsTaskControlAsSourceAndBypassesCombinedPlanningAndHistory() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1)
        val profile = profiles.single()
        messages.value = listOf(MessageV2(id = 1, chatId = 7, content = "Previous unrelated instructions", platformType = null))
        val dispatched = CompletableDeferred<AgentRunRequest>()
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            val draft = request.runs.single()
            val user = request.userMessage.copy(id = 71)
            val answer = MessageV2(id = 72, chatId = 7, content = "", platformType = profile.uid, linkedMessageId = 71, currentRunId = draft.runId)
            val run = AgentRun(draft.runId, 7, 71, 72, profile.uid, profile.compatibleType.name, profile.model)
            PersistAgentTurnResult(request.chatRoom, user, listOf(answer), listOf(run))
        }
        every { coordinator.start(any()) } answers {
            dispatched.complete(firstArg<List<AgentRunRequest>>().single())
            Unit
        }
        val model = createViewModel(combined = true, testFeatures = features.withToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT, true))
        val policy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.TRANSLATE_FRENCH
        model.voiceReplyPolicy = policy
        model.setComposerWebSearch(WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours"))
        model.question.edit { replace(0, length, "Stop this task") }
        model.askVoiceQuestion()
        val accepted = withTimeout(5000) { dispatched.await() }
        assertEquals("Stop this task", accepted.userMessages.single().content)
        assertEquals(policy, dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolve(accepted.userMessages))
        assertTrue(accepted.assistantMessages.flatten().all { it.content.isEmpty() })
        val tools = requireNotNull(accepted.chatToolConfig)
        assertEquals(policy, tools.voiceResponsePolicy)
        assertTrue(tools.allToolsDisabled)
        assertNull(tools.webSearch)
        assertTrue(tools.webLinks.isEmpty())
        assertNull(model.composerWebSearch.value)
        assertNull(tools.combined)
        assertFalse(requireNotNull(accepted.gatewayAdmissionAllowed).invoke())
        coVerify(exactly = 0) { repository.prepareCombinedTurn(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.fetchMessageReferencesV2(7) }
        verify(exactly = 0) { coordinator.cancelRuns(any()) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
    }

    @Test fun stopWhileCheckingRetiresOnlyTheDictatedRequestBeforeDispatch() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1).map { it.copy(compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) }
        val check = CompletableDeferred<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation>()
        val capabilities = mockk<dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository>()
        coEvery { capabilities.check(any(), any(), any()) } coAnswers { check.await() }
        val model = createViewModel(combined = false, reasoningCapabilities = capabilities, testFeatures = features.withToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT, true))
        assertTrue(model.submitVoiceTranscript("My voice turn"))
        model.stopVoiceTurn(null)
        val profile = profiles.single()
        check.complete(dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation(profile.uid, profile.model, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.SUPPORTED, "configuration", "runtime", System.currentTimeMillis(), null, true, true))
        runCurrent()
        assertEquals("VOICE_TURN_STOPPED", model.voiceAdmission.value?.reason)
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        verify(exactly = 0) { coordinator.start(any()) }
        verify(exactly = 0) { coordinator.cancelChat(any()) }
    }

    @Test fun deletedVoiceRoomIsRecoverableAndCannotAdmitSpeech() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val model = createViewModel(combined = false, roomAvailable = false)
        assertTrue(model.roomLoadError.value.orEmpty().contains("no longer available"))
        assertFalse(model.voiceRoomReady.value)
        assertFalse(model.submitVoiceTranscript("Do not create a replacement chat"))
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun firstSendSurvivesProfileLoadingAndOneFailedPersistenceWithoutLosingTheDraft() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val delayed = CompletableDeferred<List<PlatformV2>>()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { repository.persistAgentTurn(any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            throw IllegalStateException("Storage unavailable")
        }
        val model = createViewModel(combined = false, profileLoad = delayed)
        model.question.edit { replace(0, length, "Keep my first message") }
        model.askQuestion()
        model.askQuestion()
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        delayed.complete(profiles)
        withTimeout(5000) { entered.await() }
        assertEquals("Keep my first message", model.question.text.toString())
        model.askQuestion()
        release.complete(Unit)
        coVerify(exactly = 1) { repository.persistAgentTurn(any()) }
        assertEquals("Keep my first message", model.question.text.toString())
    }

    @Test fun spokenReminderUsesOneLocalAdmissionAndNeverDispatchesThePrompt() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        profiles = profiles.take(1)
        val settings = mockk<SettingRepository>(relaxed = true)
        val tasks = mockk<dev.chungjungsoo.gptmobile.data.workspace.AssistStore>()
        val privacy = mockk<dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore>()
        val protection = MutableStateFlow(dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState())
        every { privacy.state } returns protection
        every { privacy.snapshot() } answers { protection.value }
        every { tasks.options } returns MutableStateFlow(dev.chungjungsoo.gptmobile.data.workspace.AssistOptions(enabled = true))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { tasks.addIfAllowed("turn off the oven", any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
        }
        val reminders = dev.chungjungsoo.gptmobile.data.workspace.VoiceReminders(ApplicationProvider.getApplicationContext(), tasks, settings, privacy)
        val assistant = VoiceAssistant(tasks, mockk(), privacy, mockk(), reminders)
        val model = createViewModel(
            combined = false,
            settings = settings,
            voiceAssistant = assistant,
            testFeatures = features.withToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT, true)
        )
        val command = "Remind me in 30 mins to turn off the oven"
        model.checkpointVoiceDraft(command)
        assertEquals("Saved draft", model.question.text.toString())
        assertTrue(model.submitVoiceTranscript(command))
        model.checkpointVoiceDraft(command)
        withContext(Dispatchers.IO) { withTimeout(5000) { entered.await() } }
        assertFalse(model.submitVoiceTranscript(command))
        assertNull(model.voiceAssistantReply.value)
        release.complete(Unit)
        val reply = withContext(Dispatchers.IO) { withTimeout(5000) { model.voiceAssistantReply.first { it != null } } }
        val admission = requireNotNull(model.voiceAdmission.value)
        assertEquals(admission.requestId, reply?.requestId)
        assertTrue(requireNotNull(reply).text.contains("30 minutes"))
        assertTrue(admission.runIds.isEmpty())
        assertNull(admission.userMessageId)
        assertEquals("Saved draft", model.question.text.toString())
        model.consumeVoiceAssistantReply("wrong")
        assertEquals(reply, model.voiceAssistantReply.value)
        model.consumeVoiceAssistantReply(admission.requestId)
        assertNull(model.voiceAssistantReply.value)
        protection.value = protection.value.copy(enabled = true)
        assertFalse(model.submitVoiceTranscript(command))
        assertNull(model.voiceAssistantGreeting())
        coVerify(exactly = 1) { tasks.addIfAllowed(any(), any(), any()) }
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
    }

    @Test fun voiceCannotAdmitBeforeItsSelectedProfileLoads() = runTest(dispatcher) {
        StartupRecoveryGate.start(backgroundScope) {}
        val delayed = CompletableDeferred<List<PlatformV2>>()
        val model = createViewModel(combined = false, profileLoad = delayed)
        assertTrue(model.platformsInApp.value.isEmpty())
        assertFalse(model.submitVoiceTranscript("Wait for my private profile"))
        coVerify(exactly = 0) { repository.persistAgentTurn(any()) }
        delayed.complete(profiles)
    }

    private fun seedTurn(statuses: List<String>, combinedSettings: ConversationCombinedSettings = ConversationCombinedSettings()) {
        val requested = CombinedPolicyResolver.accept(
            combinedSettings,
            profiles.map { it.uid },
            profiles.associate { it.uid to it.model },
            "Explain the findings",
            singlePass = true
        )
        val snapshot = CombinedAcceptedTurn(context = CombinedExecutionContext(requested, rootBudgetId = "root"), tools = ChatMcpToolConfig())
        messages.value = listOf(MessageV2(id = 1, chatId = 7, content = requested.userPrompt, platformType = null)) + profiles.mapIndexed { index, profile ->
            MessageV2(id = index + 2, chatId = 7, content = if (statuses[index] == AgentRunStatus.COMPLETED) "A complete useful response." else "", platformType = profile.uid, currentRunId = "run-${index + 1}")
        }
        runs.value = profiles.mapIndexed { index, profile ->
            AgentRun("run-${index + 1}", 7, 1, index + 2, profile.uid, profile.compatibleType.name, profile.model, statuses[index], terminalError = "HTTP 502".takeIf { statuses[index] == AgentRunStatus.FAILED }, synthesisSnapshot = snapshot.encode())
        }
        activeRuns.value = runs.value.filter { it.status == AgentRunStatus.RUNNING }.associate { it.runId to ActiveAgentRun(it.runId, 7, it.profileUid, it.assistantMessageId) }
    }

    private fun createViewModel(chatId: Int = 7, combined: Boolean = true, research: ResearchSessionStore? = null, combinedSettings: ConversationCombinedSettings? = null, toolConnections: ToolConnectionRepository = mockk(relaxed = true), testFeatures: AppFeatureSettings? = null, reasoningCapabilities: dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository? = null, roomAvailable: Boolean = true, profileLoad: CompletableDeferred<List<PlatformV2>>? = null, modelPreparation: dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository? = null, settings: SettingRepository = mockk(relaxed = true), history: kotlinx.coroutines.flow.Flow<List<MessageV2>> = messages, windowed: Boolean = false, targetMessageId: Int = -1, searchRevision: String = "", startup: Boolean = false, restoredState: SavedStateHandle? = null, featureHistory: kotlinx.coroutines.flow.Flow<AppFeatureSettings>? = null, durableQueue: DurablePromptQueue? = null, knownGatewayProfiles: GatewayKnownProfileStore? = null, privacyMode: dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore? = null, voiceAssistant: VoiceAssistant? = null, configureDependencies: () -> Unit = {}): ChatViewModel {
        val room = ChatRoomV2(id = chatId, title = "Saved chat", enabledPlatform = profiles.map { it.uid }, activePlatform = profiles.map { it.uid }, conversationMode = if (combined) ConversationMode.COMBINED else ConversationMode.STANDARD, draftText = "Saved draft")
        every { repository.observeMessageWindow(chatId, any()) } answers {
            val turns = secondArg<Int>()
            if (windowed) {
                history.map { rows ->
                    val first = rows.filter { it.platformType == null }.takeLast(turns).firstOrNull()?.id ?: 0
                    rows.filter { it.id >= first }
                }
            } else {
                history
            }
        }
        every { repository.observeMessageWindowThrough(chatId, any(), any()) } answers {
            val end = secondArg<Int>()
            val turns = thirdArg<Int>()
            history.map { rows ->
                val users = rows.filter { it.platformType == null && it.id <= end }.takeLast(turns).mapTo(mutableSetOf(), MessageV2::id)
                rows.filter { it.id in users || it.linkedMessageId in users }
            }
        }
        every { repository.observeTurnCountThrough(chatId, any()) } answers {
            val end = secondArg<Int>()
            messages.map { rows -> rows.count { it.platformType == null && it.id <= end } }
        }
        every { repository.observeTurnCount(chatId) } returns messages.map { rows -> rows.count { it.platformType == null } }
        every { repository.observeAgentRuns(chatId) } returns runs
        every { repository.observeProviderWaitDeadlines(chatId) } returns waitDeadlines
        every { repository.observeToolEvents(chatId) } returns flowOf(emptyList())
        coEvery { repository.saveTranscriptReply(any(), any(), any()) } returns true
        coEvery { repository.resolveCombinedMessage(any()) } answers { firstArg() }
        coEvery { repository.fetchChatRoom(chatId) } returns room.takeIf { roomAvailable }
        coEvery { repository.fetchMessageReferencesV2(chatId) } answers { messages.value }
        coEvery { repository.fetchMessagesV2(chatId) } answers { messages.value }
        coEvery { repository.fetchChatPlatformModels(chatId) } returns profiles.associate { it.uid to it.model }
        every { exitWork.enqueue(any(), any()) } answers {
            exitAction = secondArg()
            kotlinx.coroutines.Job()
        }
        var currentFeatures = testFeatures ?: combinedSettings?.let { features.copy(conversationCombined = features.conversationCombined + (chatId to it)) } ?: features
        coEvery { settings.fetchPlatformV2s() } coAnswers { profileLoad?.await() ?: profiles }
        coEvery { settings.getFeatureSettings() } answers { currentFeatures }
        if (startup || restoredState?.get<Boolean>("startup") == true) {
            every { settings.observePlatformV2s() } returns flowOf(profiles)
            coEvery { settings.mutateFeatureSettings(any()) } answers { firstArg<(AppFeatureSettings) -> AppFeatureSettings>()(currentFeatures).also { currentFeatures = it } }
            coEvery { settings.ensureConversationIdentity(any(), any()) } answers {
                val id = firstArg<Int>()
                currentFeatures = dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.ensureIdentity(currentFeatures, id, secondArg())
                currentFeatures.conversationIdentities.getValue(id)
            }
            coEvery { repository.configureEmptyChat(any(), any()) } answers { firstArg<ChatRoomV2>().let { if (it.id == 0) it.copy(id = 7) else it } }
            if (chatId == 0) {
                every { repository.observeMessageWindow(7, any()) } returns messages
                every { repository.observeTurnCount(7) } returns messages.map { rows -> rows.count { it.platformType == null } }
                every { repository.observeAgentRuns(7) } returns runs
                every { repository.observeProviderWaitDeadlines(7) } returns waitDeadlines
                every { repository.observeToolEvents(7) } returns flowOf(emptyList())
            }
        }
        if (!startup && restoredState?.get<Boolean>("startup") != true) coEvery { settings.ensureConversationIdentity(any()) } returns "conversation-7"
        every { settings.observeDebugMode() } returns flowOf(false)
        every { settings.observeFeatureSettings() } returns (featureHistory ?: flowOf(currentFeatures))
        val completions = mockk<GenerationCompletionStore>(relaxed = true)
        every { completions.items } returns MutableStateFlow(emptyList())
        configureDependencies()
        return ChatViewModel(
            savedStateHandle = restoredState ?: SavedStateHandle(mapOf("chatRoomId" to chatId, "enabledPlatforms" to if (startup) "" else profiles.joinToString(",") { it.uid }, "conversationMode" to room.conversationMode, "targetMessageId" to targetMessageId, "searchRevision" to searchRevision, "startup" to startup)),
            context = ApplicationProvider.getApplicationContext(),
            chatRepository = repository,
            settingRepository = settings,
            delegationRecoveryInteractions = mockk(relaxed = true),
            attachmentUploadCoordinator = mockk(relaxed = true),
            agentRunCoordinator = coordinator,
            toolConnectionRepository = toolConnections,
            localModelRepository = localModels,
            modelCatalogRepository = catalog,
            freeModelToolConsentStore = mockk(relaxed = true),
            conversationReadStateStore = ConversationReadStateStore(completions),
            generationCompletionStore = completions,
            researchSessionStore = research,
            conversationExitWork = exitWork,
            messageGroupingDispatcher = dispatcher,
            reasoningCapabilities = reasoningCapabilities,
            modelPreparationRepository = modelPreparation,
            durablePromptQueue = durableQueue,
            knownGatewayProfiles = knownGatewayProfiles,
            privacyMode = privacyMode,
            voiceAssistant = voiceAssistant
        ).also {
            viewModelJobs += requireNotNull(it.viewModelScope.coroutineContext[Job])
            store.put("chat", it)
        }
    }
}
