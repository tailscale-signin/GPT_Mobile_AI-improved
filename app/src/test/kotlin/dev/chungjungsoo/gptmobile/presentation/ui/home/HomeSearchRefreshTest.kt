package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import androidx.lifecycle.ViewModelStore
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.chat.CompletedGeneration
import dev.chungjungsoo.gptmobile.data.chat.ConversationFolderRepository
import dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore
import dev.chungjungsoo.gptmobile.data.chat.PinnedConversationOrderStore
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchPage
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRepository
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationPage
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceRoomIdentity
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceRoomPresentationStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class HomeSearchRefreshTest {
    @Test fun unreadVoiceRowWaitsForItsMarkerAndOnlyTextRowsAutoTargetTheReply() = withFixture { fixture ->
        val room = fixture.ordinary.single()
        val model = fixture.model
        val opened = mutableListOf<Int?>()
        backgroundScope.launch { model.completedGenerations.collect {} }
        fixture.publications.value = listOf(CompletedGeneration("run", room.id, 55, 123, revision = 1, contentDigest = "answer"))
        runCurrent()
        assertEquals(55, model.completedGenerations.value.single().assistantMessageId)
        model.openConversation(room) { _, target -> opened += target }
        runCurrent()
        assertTrue(opened.isEmpty())
        val voice = VoiceRoomIdentity(room.id, room.createdAt)
        fixture.voiceRooms.value = setOf(voice)
        runCurrent()
        assertEquals(setOf(voice), model.chatListState.value.voiceRooms)
        assertEquals(listOf<Int?>(null), opened)
        model.openConversation(room.copy(createdAt = room.createdAt + 1)) { _, target -> opened += target }
        runCurrent()
        assertEquals(listOf(null, 55), opened)
    }

    @Test fun pinningAnArchivedSearchResultCannotPublishTheOrdinaryHomeList() = withFixture { fixture ->
        val model = fixture.model
        model.enableSearchMode()
        model.filterSearch(ConversationSearchScope.ARCHIVED)
        advanceTimeBy(181)
        runCurrent()
        assertEquals(listOf(fixture.archived), model.chatListState.value.chats)

        fixture.pending = CompletableDeferred()
        model.enableSelectionMode()
        model.selectChat(0)
        model.pinSelectedChats(true)
        runCurrent()
        coVerify(exactly = 1) { fixture.folders.setPinnedMany(setOf(fixture.archived.id), true) }
        coVerify(exactly = 1) { fixture.chats.fetchChatListV2() }
        fixture.pending!!.complete(fixture.ordinary)
        runCurrent()

        assertTrue(model.chatListState.value.isSearchMode)
        assertEquals(ConversationSearchScope.ARCHIVED, model.searchState.value.request.scope)
        assertEquals(listOf(fixture.archived), model.chatListState.value.chats)
    }

    @Test fun anInflightHomeRefreshRespectsTheScopeSelectedBeforeItsDebounce() = withFixture { fixture ->
        val model = fixture.model
        fixture.pending = CompletableDeferred()
        model.fetchChats()
        runCurrent()
        model.enableSearchMode()
        model.filterSearch(ConversationSearchScope.ARCHIVED)
        fixture.pending!!.complete(listOf(ChatRoomV2(id = 9, title = "Stale ordinary read")))
        runCurrent()
        assertEquals(ConversationSearchScope.ALL, model.searchState.value.request.scope)
        assertEquals(fixture.ordinary, model.chatListState.value.chats)
        advanceTimeBy(181)
        runCurrent()
        assertEquals(listOf(fixture.archived), model.chatListState.value.chats)
    }

    @Test fun leavingSearchAllowsThePendingRefreshToPublishTheCurrentOrdinaryList() = withFixture { fixture ->
        val model = fixture.model
        model.enableSearchMode()
        model.updateSearchQuery("needle")
        advanceTimeBy(181)
        runCurrent()
        assertEquals(listOf(fixture.archived), model.chatListState.value.chats)

        fixture.pending = CompletableDeferred()
        model.fetchChats()
        runCurrent()
        fixture.ordinary = listOf(ChatRoomV2(id = 3, title = "New ordinary conversation"))
        model.disableSearchMode()
        fixture.pending!!.complete(fixture.ordinary)
        runCurrent()
        assertEquals(fixture.ordinary, model.chatListState.value.chats)
        advanceTimeBy(181)
        runCurrent()
        assertEquals(fixture.ordinary, model.chatListState.value.chats)
        assertEquals(ConversationSearchScope.ALL, model.searchState.value.request.scope)
    }

    private fun withFixture(test: suspend TestScope.(Fixture) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fixture = Fixture()
        try {
            advanceTimeBy(181)
            runCurrent()
            test(fixture)
        } finally {
            fixture.views.clear()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    private class Fixture {
        val views = ViewModelStore()
        val publications = MutableStateFlow<List<CompletedGeneration>>(emptyList())
        val voiceRooms = MutableStateFlow<Set<VoiceRoomIdentity>?>(null)
        val archived = ChatRoomV2(id = 2, title = "Archived needle", isArchived = true)
        var ordinary = listOf(ChatRoomV2(id = 1, title = "Ordinary"))
        var pending: CompletableDeferred<List<ChatRoomV2>>? = null
        val chats = mockk<ChatRepository>(relaxed = true)
        val folders = mockk<ConversationFolderRepository>(relaxed = true)
        val model: HomeViewModel

        init {
            val settings = mockk<SettingRepository>(relaxed = true)
            every { settings.observePlatformV2s() } returns flowOf(emptyList())
            every { settings.observeFeatureSettings() } returns flowOf(AppFeatureSettings())
            every { settings.observeFavoriteGroups() } returns flowOf(listOf("Starred"))
            every { settings.observeFavoriteMessageGroups() } returns flowOf(emptyMap())
            coEvery { chats.fetchChatListV2() } coAnswers { pending?.await() ?: ordinary }
            coEvery { chats.fetchArchivedChatListV2() } returns listOf(archived)
            coEvery { chats.searchMatchesV2(any()) } coAnswers { ordinary.map { ChatSearchMatch(it) } }
            every { folders.folders } returns flowOf(emptyList())
            every { folders.members } returns flowOf(emptyList())
            coEvery { folders.setPinnedMany(any(), any()) } returns listOf(archived.id)
            val coordinator = mockk<AgentRunCoordinator>(relaxed = true)
            every { coordinator.activeRuns } returns MutableStateFlow(emptyMap())
            val completions = mockk<GenerationCompletionStore>(relaxed = true)
            every { completions.items } returns publications
            val presentation = mockk<VoiceRoomPresentationStore>()
            every { presentation.rooms } returns voiceRooms
            val pinned = mockk<PinnedConversationOrderStore>(relaxed = true)
            every { pinned.order } returns MutableStateFlow(emptyList())
            val search = mockk<ConversationSearchRepository>()
            coEvery { search.maintain() } returns Unit
            every { search.observe(any(), any(), any()) } returns flowOf(ConversationSearchPage(listOf(ChatSearchMatch(archived))))
            every { search.favorites(any(), any(), any()) } returns flowOf(FavoriteConversationPage())
            model = HomeViewModel(chats, settings, coordinator, mockk(relaxed = true), mockk(relaxed = true), completions, folders, pinned, conversationSearch = search, voiceRooms = presentation)
                .also { views.put("home", it) }
        }
    }
}
