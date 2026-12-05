package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchPage
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRequest
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchSource
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationSearchControllerTest {
    private class Source : ConversationSearchSource {
        val reads = mutableListOf<Pair<ConversationSearchRequest, ConversationSearchCursor?>>()
        val pages = MutableStateFlow(ConversationSearchPage())
        var retries = 0
        override fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor?): Flow<ConversationSearchPage> {
            reads += request to cursor
            return pages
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
        assertEquals(0, source.reads.size)
    }

    @Test fun failedSearchIsRetryableAndDoesNotEndTheQueryOwner() = runTest {
        var fail = true
        val source = object : ConversationSearchSource {
            override fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor?) = flow {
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
