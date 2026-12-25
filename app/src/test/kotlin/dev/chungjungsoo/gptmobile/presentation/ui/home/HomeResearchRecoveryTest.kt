package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import androidx.lifecycle.ViewModelStore
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.chat.ConversationFolderRepository
import dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore
import dev.chungjungsoo.gptmobile.data.chat.PinnedConversationOrderStore
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import dev.chungjungsoo.gptmobile.data.research.ResearchStorageProblem
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class HomeResearchRecoveryTest {
    @Test fun homeShowsOnlyUnassignedRecoveryAndRemovesResolvedAssociationsWithoutStartingWork() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val views = ViewModelStore()
        try {
            val unassigned = ResearchStorageProblem("a", "execution", "RESEARCH_SCHEMA_UPGRADE_REQUIRED", observedSchemaVersion = 2, supportedSchemaVersion = 1)
            val assigned = ResearchStorageProblem("b", "task", chatId = 7)
            val problems = MutableStateFlow(mapOf("a" to unassigned, "b" to assigned))
            val research = mockk<ResearchSessionStore>(relaxed = true)
            every { research.storageRecoveryState } returns problems
            every { research.sessions } returns MutableStateFlow(emptyMap())
            val settings = mockk<SettingRepository>(relaxed = true)
            every { settings.observePlatformV2s() } returns flowOf(emptyList())
            every { settings.observeFeatureSettings() } returns flowOf(AppFeatureSettings())
            every { settings.observeFavoriteGroups() } returns flowOf(listOf("Starred"))
            every { settings.observeFavoriteMessageGroups() } returns flowOf(emptyMap())
            val coordinator = mockk<AgentRunCoordinator>(relaxed = true)
            every { coordinator.activeRuns } returns MutableStateFlow(emptyMap())
            val completions = mockk<GenerationCompletionStore>(relaxed = true)
            every { completions.items } returns MutableStateFlow(emptyList())
            val folders = mockk<ConversationFolderRepository>(relaxed = true)
            every { folders.folders } returns flowOf(emptyList())
            every { folders.members } returns flowOf(emptyList())
            val pinned = mockk<PinnedConversationOrderStore>(relaxed = true)
            every { pinned.order } returns MutableStateFlow(emptyList())
            val model = HomeViewModel(mockk(relaxed = true), settings, coordinator, mockk(relaxed = true), mockk(relaxed = true), completions, folders, pinned, researchSessions = research)
                .also { views.put("home", it) }
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.unassignedResearchRecovery.collect() }
            runCurrent()

            assertEquals(listOf(unassigned), model.unassignedResearchRecovery.value)
            assertNull(problems.value.getValue("a").chatId)
            problems.value = mapOf("a" to unassigned.copy(chatId = 3), "b" to assigned)
            runCurrent()
            assertTrue(model.unassignedResearchRecovery.value.isEmpty())
            problems.value = emptyMap()
            runCurrent()
            assertTrue(model.unassignedResearchRecovery.value.isEmpty())
            verify(exactly = 0) { coordinator.start(any()) }
        } finally {
            views.clear()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
