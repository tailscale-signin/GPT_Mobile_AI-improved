package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchCursor
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchPage
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRequest
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchSource
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationPage
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationSelection
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emitAll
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
            val pages = if (original.text.isBlank() && original.scope == ConversationSearchScope.ALL) {
                flow {
                    emit(ConversationSearchPage(matches = fallback(original.text)))
                }
            } else if (dev.chungjungsoo.gptmobile.data.github.GitHubSavedOutcome.query(original.text) != null) {
                flow {
                    val anchors = fallback(original.text).associateBy { it.room.id }
                    emitAll(
                        source.observe(original.copy(text = ""), selected.cursors.last(), anchors.keys).map { page ->
                            page.copy(matches = page.matches.mapNotNull { match -> anchors[match.room.id]?.copy(room = match.room) })
                        }
                    )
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

    fun reset() {
        selection.value = Selection()
    }

    /** Read the selected request immediately, before its debounced readback starts. */
    fun acceptsOrdinaryRefresh(): Boolean = selection.value.request.let { it.text.isBlank() && it.scope == ConversationSearchScope.ALL }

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

internal data class FavoriteConversationState(
    val selection: FavoriteConversationSelection? = null,
    val page: FavoriteConversationPage = FavoriteConversationPage(),
    val pageNumber: Int = 1,
    val loading: Boolean = false,
    val error: String? = null
)

/** A cursor belongs to the exact query, group and member selection that produced it. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FavoriteConversationController(
    scope: CoroutineScope,
    load: (FavoriteConversationSelection, ConversationCollectionCursor?) -> Flow<FavoriteConversationPage>
) {
    private data class Selection(
        val request: FavoriteConversationSelection,
        val cursors: List<ConversationCollectionCursor?> = listOf(null),
        val refresh: Int = 0
    )

    private val selection = MutableStateFlow<Selection?>(null)
    private val mutable = MutableStateFlow(FavoriteConversationState())
    val state = mutable.asStateFlow()

    init {
        // Observe only the visible page. A frozen list of earlier pages kept deleted stars alive.
        selection.flatMapLatest { selected ->
            if (selected == null) return@flatMapLatest kotlinx.coroutines.flow.emptyFlow()
            val initial = FavoriteConversationState(selected.request, pageNumber = selected.cursors.size)
            flow { emitAll(load(selected.request, selected.cursors.last())) }
                .map { initial.copy(page = it) }
                .onStart { emit(initial.copy(loading = true)) }
                .catch { failure ->
                    if (failure is CancellationException) throw failure
                    emit(initial.copy(error = "Saved replies could not be refreshed."))
                }
                .map { selected to it }
        }.onEach { (selected, page) ->
            if (selection.value == selected) mutable.value = page
        }.launchIn(scope)
    }

    fun select(request: FavoriteConversationSelection?) {
        if (request == null) {
            selection.value = null
            mutable.value = FavoriteConversationState()
        } else if (selection.value?.request != request) {
            selection.value = Selection(request.copy(messageIds = request.messageIds?.toSet()))
        }
    }

    fun retry(current: FavoriteConversationSelection) {
        val old = selection.value ?: return
        if (old.request == current && state.value.error != null) selection.compareAndSet(old, old.copy(refresh = old.refresh + 1))
    }

    fun next(current: FavoriteConversationSelection) {
        val old = selection.value ?: return
        val shown = state.value
        val next = shown.page.next ?: return
        if (old.request == current && shown.selection == current && !shown.loading && shown.pageNumber == old.cursors.size && shown.page.cursor == old.cursors.last() && next !in old.cursors) {
            selection.compareAndSet(old, old.copy(cursors = old.cursors + next))
        }
    }

    fun previous(current: FavoriteConversationSelection) {
        val old = selection.value ?: return
        val shown = state.value
        if (old.request == current && shown.selection == current && !shown.loading && shown.pageNumber == old.cursors.size && old.cursors.size > 1) {
            selection.compareAndSet(old, old.copy(cursors = old.cursors.dropLast(1)))
        }
    }
}
