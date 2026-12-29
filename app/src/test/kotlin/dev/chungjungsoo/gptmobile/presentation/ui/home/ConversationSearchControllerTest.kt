package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.chat.ConversationHistoryRepository
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchPage
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRequest
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchSource
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationPage
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationSelection
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.MessageV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.RecordedChatOutcome
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationSearchControllerTest {
    @Test fun ordinaryRefreshOwnershipChangesBeforeDebouncedReadbackAndResetsWithSearch() = runTest {
        val controller = ConversationSearchController(backgroundScope, Source()) { emptyList() }
        assertTrue(controller.acceptsOrdinaryRefresh())
        controller.filter(ConversationSearchScope.ARCHIVED)
        assertFalse(controller.acceptsOrdinaryRefresh())
        assertEquals(ConversationSearchScope.ALL, controller.state.value.request.scope)
        controller.filter(ConversationSearchScope.ALL)
        assertTrue(controller.acceptsOrdinaryRefresh())
        controller.query("needle")
        assertFalse(controller.acceptsOrdinaryRefresh())
        assertEquals("", controller.state.value.request.text)
        controller.reset()
        assertTrue(controller.acceptsOrdinaryRefresh())
    }

    private class Source : ConversationSearchSource {
        val reads = mutableListOf<Pair<ConversationSearchRequest, ConversationSearchCursor?>>()
        val pages = MutableStateFlow(ConversationSearchPage())
        val candidates = mutableListOf<Set<Int>?>()
        val outcomePages = mutableMapOf<ConversationSearchCursor?, ConversationSearchPage>()
        var retries = 0
        override fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor?, chatIds: Set<Int>?): Flow<ConversationSearchPage> {
            reads += request to cursor
            candidates += chatIds
            return if (chatIds == null) pages else flowOf(outcomePages.getValue(cursor))
        }
        override suspend fun retry() {
            retries++
        }
    }

    @Test fun changingQueryCancelsOldSubscriptionAndRapidNextCannotSkipAPage() = runTest {
        val source = Source()
        val controller = ConversationSearchController(backgroundScope, source) { emptyList() }
        controller.query("first")
        advanceTimeBy(181)
        runCurrent()
        val next = ConversationSearchCursor(100, 10)
        source.pages.value = ConversationSearchPage(listOf(ChatSearchMatch(ChatRoomV2(id = 12, title = "One"))), next)
        runCurrent()
        controller.next()
        controller.next()
        advanceTimeBy(181)
        runCurrent()
        assertEquals(2, controller.state.value.pageNumber)
        assertEquals(next, source.reads.last().second)
        controller.filter(ConversationSearchScope.ARCHIVED)
        controller.query("new")
        advanceTimeBy(181)
        runCurrent()
        assertEquals(ConversationSearchRequest("new", ConversationSearchScope.ARCHIVED), source.reads.last().first)
        assertEquals(null, source.reads.last().second)
        assertEquals(1, controller.state.value.pageNumber)
        controller.retry()
        advanceTimeBy(181)
        runCurrent()
        assertEquals(1, source.retries)
    }

    @Test fun historicalOutcomeViewsArePagedAndEmptyQueriesReturnNormalConversationList() = runTest {
        val source = Source()
        val matches = (1..83).map { ChatSearchMatch(ChatRoomV2(id = it, title = "Room", updatedAt = it.toLong())) }
        source.outcomePages[null] = ConversationSearchPage(matches.reversed().take(40), ConversationSearchCursor(44, 44))
        source.outcomePages[ConversationSearchCursor(44, 44)] = ConversationSearchPage(matches.reversed().drop(40).take(40), ConversationSearchCursor(4, 4))
        val controller = ConversationSearchController(backgroundScope, source) { matches }
        controller.query("outcome:completed")
        advanceTimeBy(181)
        runCurrent()
        assertEquals((83 downTo 44).toList(), controller.state.value.page.matches.map { it.room.id })
        controller.next()
        advanceTimeBy(181)
        runCurrent()
        assertEquals((43 downTo 4).toList(), controller.state.value.page.matches.map { it.room.id })
        controller.previous()
        advanceTimeBy(181)
        runCurrent()
        assertEquals(83, controller.state.value.page.matches.first().room.id)
        controller.query("")
        advanceTimeBy(181)
        runCurrent()
        assertEquals(83, controller.state.value.page.matches.size)
        assertFalse(controller.state.value.loading)
        assertEquals(3, source.reads.size)
        assertTrue(source.candidates.all { it == (1..83).toSet() })
    }

    @Test fun blankFilteredViewsUseTheScopedPageOwnerWhileBlankAllKeepsTheOrdinaryList() = runTest {
        val ordinary = ChatSearchMatch(ChatRoomV2(id = 1, title = "Ordinary"))
        val filtered = ChatSearchMatch(ChatRoomV2(id = 2, title = "Selected"))
        for (filter in ConversationSearchScope.entries.filterNot { it == ConversationSearchScope.ALL }) {
            val source = Source().also { it.pages.value = ConversationSearchPage(listOf(filtered), ConversationSearchCursor(2, 2)) }
            val controller = ConversationSearchController(backgroundScope, source) { listOf(ordinary, filtered) }
            controller.filter(filter)
            advanceTimeBy(181)
            runCurrent()
            assertEquals(ConversationSearchRequest("", filter), source.reads.last().first)
            assertEquals(listOf(filtered), controller.state.value.page.matches)
            controller.next()
            advanceTimeBy(181)
            runCurrent()
            assertEquals(ConversationSearchCursor(2, 2), source.reads.last().second)
            controller.reset()
            advanceTimeBy(181)
            runCurrent()
            assertEquals(listOf(ordinary, filtered), controller.state.value.page.matches)
            assertEquals(1, controller.state.value.pageNumber)
            assertEquals(2, source.reads.size)
        }
    }

    @Test fun outcomeScopesRestrictCandidateConversationsAndPreserveTheirRecordedAnchor() = runTest {
        val ordinary = ChatSearchMatch(ChatRoomV2(id = 1, title = "Ordinary"), messageId = 10)
        val selected = ChatSearchMatch(ChatRoomV2(id = 2, title = "Selected"), messageId = 20)
        for (filter in ConversationSearchScope.entries) {
            val source = Source().also { it.outcomePages[null] = ConversationSearchPage(listOf(selected.copy(messageId = 999))) }
            val controller = ConversationSearchController(backgroundScope, source) { listOf(ordinary, selected) }
            controller.query("outcome:completed")
            controller.filter(filter)
            advanceTimeBy(181)
            runCurrent()
            assertEquals(ConversationSearchRequest("", filter), source.reads.last().first)
            assertEquals(setOf(1, 2), source.candidates.last())
            assertEquals(listOf(selected), controller.state.value.page.matches)
            assertEquals(ConversationSearchRequest("outcome:completed", filter), controller.state.value.request)
        }
    }

    @Test fun outcomeCandidateEnumerationIncludesArchivesWithoutChangingBlankHomeOrTemporaryPrivacy() = runTest {
        val ordinary = ChatRoomV2(id = 1, title = "Ordinary")
        val archived = ChatRoomV2(id = 2, title = "Archived", isArchived = true)
        val temporary = ChatRoomV2(id = 3, title = "Temporary", isTemporary = true)
        val rooms = Proxy.newProxyInstance(ChatRoomV2Dao::class.java.classLoader, arrayOf(ChatRoomV2Dao::class.java)) { _, method, _ ->
            when (method.name) {
                "getChatRooms" -> listOf(ordinary, temporary)
                "getArchivedChatRooms" -> listOf(archived)
                else -> error("Unexpected room read ${method.name}")
            }
        } as ChatRoomV2Dao
        val messages = Proxy.newProxyInstance(MessageV2Dao::class.java.classLoader, arrayOf(MessageV2Dao::class.java)) { _, method, _ -> error("Unexpected message read ${method.name}") } as MessageV2Dao
        val runs = Proxy.newProxyInstance(AgentRunDao::class.java.classLoader, arrayOf(AgentRunDao::class.java)) { _, method, args ->
            check(method.name == "chatsWithRecordedOutcome" && args[0] == "COMPLETED")
            listOf(RecordedChatOutcome(1, 10), RecordedChatOutcome(2, 20), RecordedChatOutcome(3, 30))
        } as AgentRunDao
        val history = ConversationHistoryRepository(rooms, messages, runs, null, null)
        assertEquals(listOf(ordinary, temporary), history.matches("").map { it.room })
        assertEquals(listOf(1 to 10, 2 to 20), history.matches("outcome:completed").map { it.room.id to it.messageId })
    }

    @Test fun favoriteNextRejectsThePreviousGroupBeforeAndDuringReplacementReadAndCancelsStaleReadback() = runTest {
        val first = FavoriteConversationSelection("", "First", setOf(1))
        val second = first.copy(group = "Second", messageIds = setOf(2))
        val third = first.copy(group = "Third", messageIds = setOf(3))
        val delayed = CompletableDeferred<Unit>()
        var cancelled = false
        val reads = mutableListOf<Pair<FavoriteConversationSelection, ConversationCollectionCursor?>>()
        val controller = FavoriteConversationController(backgroundScope) { selected, cursor ->
            flow {
                reads += selected to cursor
                if (selected == second) {
                    try {
                        delayed.await()
                    } finally {
                        cancelled = true
                    }
                }
                emit(FavoriteConversationPage(next = ConversationCollectionCursor(100, 10), cursor = cursor, query = selected.query))
            }
        }
        controller.select(first)
        runCurrent()
        controller.next(second) // The group changed before the debounced selection collector ran.
        runCurrent()
        assertEquals(listOf(first to null), reads)
        controller.select(second)
        runCurrent()
        controller.next(second)
        runCurrent()
        assertEquals(listOf(first to null, second to null), reads)
        assertTrue(controller.state.value.loading)
        controller.select(third)
        runCurrent()
        delayed.complete(Unit)
        runCurrent()
        assertTrue(cancelled)
        assertEquals(third, controller.state.value.selection)
        assertEquals(1, controller.state.value.pageNumber)
        assertEquals(null, controller.state.value.page.cursor)
    }

    @Test fun favoriteQueryMembershipRenameAndRemovalResetCursorsAndRapidNextCannotSkip() = runTest {
        val initial = FavoriteConversationSelection("", "Group", setOf(1, 2))
        val reads = mutableListOf<Pair<FavoriteConversationSelection, ConversationCollectionCursor?>>()
        val next = ConversationCollectionCursor(100, 10)
        val controller = FavoriteConversationController(backgroundScope) { selected, cursor ->
            reads += selected to cursor
            flowOf(FavoriteConversationPage(next = next, cursor = cursor, query = selected.query))
        }
        controller.select(initial)
        runCurrent()
        controller.next(initial)
        controller.next(initial)
        runCurrent()
        assertEquals(2, controller.state.value.pageNumber)
        assertEquals(next, reads.last().second)
        val changed = listOf(initial.copy(query = "query"), initial.copy(messageIds = setOf(2)), initial.copy(group = "Renamed"), initial.copy(group = "All", messageIds = null))
        for (selected in changed) {
            val before = reads.size
            controller.next(selected)
            runCurrent()
            assertEquals(before, reads.size)
            controller.select(selected)
            runCurrent()
            assertEquals(selected to null, reads.last())
            assertEquals(1, controller.state.value.pageNumber)
            controller.next(selected)
            runCurrent()
            assertEquals(2, controller.state.value.pageNumber)
            controller.previous(selected)
            runCurrent()
            assertEquals(1, controller.state.value.pageNumber)
        }
    }

    @Test fun favoritePagesRefreshFromStorageAndDoNotKeepRemovedReplies() = runTest {
        val first = MessageV2(id = 2, chatId = 1, platformType = "one", content = "Earlier page", isFavorite = true)
        val second = first.copy(id = 1, content = "Other page")
        val next = ConversationCollectionCursor(10, first.id)
        val request = FavoriteConversationSelection()
        val rows = MutableStateFlow(FavoriteConversationPage(messages = listOf(first), next = next))
        val controller = FavoriteConversationController(backgroundScope) { _, cursor ->
            if (cursor == null) rows else flowOf(FavoriteConversationPage(messages = listOf(second), cursor = cursor))
        }
        controller.select(request)
        runCurrent()
        controller.next(request)
        runCurrent()
        assertEquals(listOf(second), controller.state.value.page.messages)
        rows.value = FavoriteConversationPage(messages = listOf(second))
        controller.previous(request)
        runCurrent()
        assertEquals(listOf(second), controller.state.value.page.messages)
        controller.select(null)
        runCurrent()
        assertEquals(0, rows.subscriptionCount.value)
        assertTrue(controller.state.value.page.messages.isEmpty())
    }

    @Test fun failedFavoriteReadCanRetryWithoutEditingTheQuery() = runTest {
        var attempts = 0
        val request = FavoriteConversationSelection("needle")
        val controller = FavoriteConversationController(backgroundScope) { _, _ ->
            if (++attempts == 1) error("transient")
            flowOf(FavoriteConversationPage(query = request.query))
        }
        controller.select(request)
        runCurrent()
        assertTrue(controller.state.value.error != null)
        controller.retry(request)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(request.query, controller.state.value.page.query)
        assertEquals(null, controller.state.value.error)
    }

    @Test fun failedSearchIsRetryableAndDoesNotEndTheQueryOwner() = runTest {
        var fail = true
        val source = object : ConversationSearchSource {
            override fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor?, chatIds: Set<Int>?) = flow {
                if (fail) error("read unavailable")
                emit(ConversationSearchPage())
            }
            override suspend fun retry() {
                fail = false
            }
        }
        val controller = ConversationSearchController(backgroundScope, source) { emptyList() }
        controller.query("needle")
        advanceTimeBy(181)
        runCurrent()
        assertEquals("Search could not be refreshed. Saved conversations are kept.", controller.state.value.error)
        controller.retry()
        advanceTimeBy(181)
        runCurrent()
        assertEquals(null, controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }
}
