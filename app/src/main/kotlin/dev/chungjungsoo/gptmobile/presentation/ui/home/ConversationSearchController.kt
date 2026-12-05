package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchPage
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRequest
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchSource
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

data class ConversationSearchState(
    val request: ConversationSearchRequest = ConversationSearchRequest(""),
    val page: ConversationSearchPage = ConversationSearchPage(),
    val pageNumber: Int = 1,
    val loading: Boolean = false,
    val error: String? = null
)

/** Owns bounded result pages and cancels stale queries without growing a retained result list. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
internal class ConversationSearchController(
    private val scope: CoroutineScope,
    private val source: ConversationSearchSource,
    private val fallback: suspend (String) -> List<ChatSearchMatch>
) {
    private data class Selection(val request: ConversationSearchRequest = ConversationSearchRequest(""), val cursors: List<ConversationSearchCursor?> = listOf(null), val refresh: Int = 0)
    private val selection = MutableStateFlow(Selection())
    private val mutable = MutableStateFlow(ConversationSearchState())
    val state = mutable.asStateFlow()

    init {
        selection.debounce(180).flatMapLatest { selected ->
            val original = selected.request
            val pages = if (original.text.isBlank() || dev.chungjungsoo.gptmobile.data.github.GitHubSavedOutcome.query(original.text) != null) {
                flow {
                    val matches = fallback(original.text)
                    if (original.text.isBlank()) {
                        emit(ConversationSearchPage(matches = matches))
                    } else {
                        val cursor = selected.cursors.last()
                        val page = matches.sortedWith(compareByDescending<ChatSearchMatch> { it.room.updatedAt }.thenByDescending { it.room.id }).filter { cursor == null || it.room.updatedAt < cursor.updatedAt || it.room.updatedAt == cursor.updatedAt && it.room.id < cursor.chatId }.take(41)
                        val shown = page.take(40)
                        emit(ConversationSearchPage(shown, shown.lastOrNull()?.takeIf { page.size > 40 }?.let { ConversationSearchCursor(it.room.updatedAt, it.room.id) }))
                    }
                }
            } else {
                source.observe(original, selected.cursors.last())
            }
            pages.map { ConversationSearchState(original, it, selected.cursors.size) }
                .onStart { mutable.value = ConversationSearchState(original, pageNumber = selected.cursors.size, loading = true) }
                .catch { failure ->
                    if (failure is CancellationException) throw failure
                    emit(ConversationSearchState(original, pageNumber = selected.cursors.size, error = "Search could not be refreshed. Saved conversations are kept."))
                }
        }.onEach { mutable.value = it }.launchIn(scope)
    }

    fun query(text: String) {
        val old = selection.value
        if (old.request.text != text) selection.value = Selection(old.request.copy(text = text))
    }

    fun filter(filter: ConversationSearchScope) {
        val old = selection.value
        if (old.request.scope != filter) selection.value = Selection(old.request.copy(scope = filter))
    }

    fun next() {
        val old = selection.value
        val shown = state.value
        val next = shown.page.next ?: return
        if (!shown.loading && shown.request == old.request && shown.pageNumber == old.cursors.size) selection.compareAndSet(old, old.copy(cursors = old.cursors + next))
    }

    fun previous() {
        val old = selection.value
        if (old.cursors.size > 1) selection.compareAndSet(old, old.copy(cursors = old.cursors.dropLast(1)))
    }

    fun retry() = scope.launch {
        try {
            source.retry()
            val old = selection.value
            selection.value = old.copy(refresh = old.refresh + 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(loading = false, error = "Search could not be refreshed. Saved conversations are kept.")
        }
    }
}
