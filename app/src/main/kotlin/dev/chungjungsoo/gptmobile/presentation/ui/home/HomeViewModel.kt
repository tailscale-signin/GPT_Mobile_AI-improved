package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationPage
import dev.chungjungsoo.gptmobile.data.chat.search.FavoriteConversationSelection
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.GatewayModelSelectionController
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.domain.usecase.ManagePlatformsUseCase
import dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedOriginalSourceReader
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedInspectionLoader
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceRoomIdentity
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceRoomPresentationStore
import dev.chungjungsoo.gptmobile.presentation.ui.voice.isVoiceRoom
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class HomeTab {
    CHATS,
    FAVORITES
}

/** completionMessage can fall back to the latest reply when the requested one has gone away. */
internal fun MessageV2.matchesFavorite(request: MessageV2): Boolean =
    isFavorite &&
        id > 0 &&
        chatId > 0 &&
        platformType != null &&
        matchesFavoriteVersion(request)

internal fun automaticArchiveTargets(
    chats: List<ChatRoomV2>,
    activeIds: Set<Int>,
    maxVisible: Int = 20
): List<ChatRoomV2> {
    // Gateway work has its own destination and may be waiting offline without an
    // active run. The ordinary home quota must not archive those queued chats.
    val managed = chats.filter { it.conversationMode != dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.GATEWAY }
    val overflow = (managed.size - maxVisible).coerceAtLeast(0)
    if (overflow == 0) return emptyList()

    return managed
        .filter { !it.isFavorite && it.id !in activeIds }
        .sortedWith(compareBy<ChatRoomV2> { it.updatedAt }.thenBy { it.id })
        .take(overflow * 2)
        .filterIndexed { index, _ -> index % 2 == 0 }
        .take(overflow)
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val chatRepository: ChatRepository,
    private val settingRepository: SettingRepository,
    private val agentRunCoordinator: AgentRunCoordinator,
    private val managePlatformsUseCase: ManagePlatformsUseCase,
    private val conversationReadStateStore: dev.chungjungsoo.gptmobile.data.chat.ConversationReadStateStore,
    private val completionStore: GenerationCompletionStore,
    private val foldersRepository: dev.chungjungsoo.gptmobile.data.chat.ConversationFolderRepository,
    private val pinnedOrderStore: dev.chungjungsoo.gptmobile.data.chat.PinnedConversationOrderStore,
    private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null,
    private val combinedBudgets: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore? = null,
    gatewayPreparation: GatewayModelPreparationRepository? = null,
    private val conversationSearch: dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRepository? = null,
    private val database: dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2? = null,
    gatewayQueue: dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue? = null,
    private val voiceRooms: VoiceRoomPresentationStore? = null
) : ViewModel() {
    private val favoritePreviewDispatcher = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)

    /** The search index returns snippets. Highlight offsets require the original response. */
    internal suspend fun loadFavoritePreview(message: MessageV2): FavoritePreview? = withContext(favoritePreviewDispatcher) {
        try {
            val attached = serverOwnedChatIds.value ?: return@withContext null
            val room = database?.chatRoomDao()?.getChatRoom(message.chatId) ?: chatRepository.fetchChatRoom(message.chatId)
            if (room == null || room.id != message.chatId || room.isTemporary) return@withContext null
            if (room.id in attached && !room.permitsAttachedFavorite()) return@withContext null
            val full = chatRepository.completionMessage(message.chatId, message.id)?.takeIf { it.matchesFavorite(message) }
                ?: return@withContext null
            val source = if (room.conversationMode == ConversationMode.COMBINED) favoriteSourceReader(full) else null
            val persistent = !room.privacyModeLocked && !room.privacyModeEnabled
            val identity = VoiceRoomIdentity.persistent(room.id, room.createdAt, room.isTemporary)
            val voice = persistent &&
                identity != null &&
                room.conversationMode != ConversationMode.COMBINED &&
                identity in voiceRooms?.rooms?.filterNotNull()?.first().orEmpty() &&
                full.effectivePrivacyProtectedValues().isEmpty()
            FavoritePreview(full, persistent, source, if (voice) full.favoriteVoiceDetails() else null)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun favoriteSourceReader(message: MessageV2): CombinedOriginalSourceReader? {
        if (database == null || message.linkedMessageId <= 0 || message.effectiveCombinedManifest() != null) return null
        val final = database.agentPersistenceDao().combinedFinalMessage(message.chatId, message.linkedMessageId) ?: return null
        if (final.finalMessageId == message.id) return null
        val synthesis = database.messageDao().rawMessage(final.finalMessageId) ?: return null
        val manifest = synthesis.effectiveCombinedManifest() ?: return null
        val source = message.favoriteContributor(synthesis) ?: return null
        return CombinedOriginalSourceReader(source, combinedInspectionLoader(manifest, chatRepository::combinedSourceBlocks))
    }

    internal suspend fun favoriteDocumentBlocks(manifest: CombinedManifestReference, first: Int, count: Int): List<CombinedDocumentBlock> =
        chatRepository.combinedDocumentBlocks(manifest, first, count)

    private val gatewayModelSelection = GatewayModelSelectionController(gatewayPreparation, viewModelScope)
    val gatewayModelPreparation = gatewayModelSelection.states

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val MAX_MAIN_CHAT_COUNT = 20
        const val GROUP_ALL = FavoriteFolders.ALL
    }

    data class ChatListState(
        val chats: List<ChatRoomV2> = listOf(),
        val isSelectionMode: Boolean = false,
        val isSearchMode: Boolean = false,
        val selectedPlatformUids: Set<String> = emptySet(),
        val selectedChatIds: Set<Int> = emptySet(),
        val voiceRooms: Set<VoiceRoomIdentity> = emptySet(),
        val batchIds: Set<Int> = emptySet()
    ) {
        val selectedChats: List<Boolean> get() = chats.map { it.id in selectedChatIds }
    }

    val featureSettings = settingRepository.observeFeatureSettings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())

    val unassignedResearchRecovery = (researchSessions?.storageRecoveryState ?: flowOf(emptyMap()))
        .map { problems -> problems.values.filter { it.chatId == null }.sortedBy { it.recordId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentTab = MutableStateFlow(HomeTab.CHATS)
    val currentTab = _currentTab.asStateFlow()

    private val _chatListState = MutableStateFlow(ChatListState())
    val chatListState: StateFlow<ChatListState> = _chatListState.asStateFlow()

    val batchChatIds = (
        database?.workspaceDao()?.observe()?.map { records ->
            records.filter { it.kind == "batch_chat" }.mapNotNull { it.chatId }.toSet()
        } ?: flowOf(emptySet<Int>())
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val queuedGatewayChatIds = (database?.pendingPromptDao()?.observePending() ?: flowOf(emptyList()))
        .map { prompts ->
            prompts.filter { runCatching { it.details().gateway != null }.getOrDefault(false) }
                .mapTo(mutableSetOf<Int>()) { it.chatId }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val folders = foldersRepository.folders.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _selectedFolderId = MutableStateFlow<String?>(null)
    val selectedFolderId = _selectedFolderId.asStateFlow()
    private var folderMembers = emptyMap<Int, String>()
    private var outcomeAnchors = emptyMap<Int, Int?>()
    private var outcomeQuery = ""
    private var allChats = emptyList<ChatRoomV2>()
    private val serverOwnedChatIds = MutableStateFlow<Set<Int>?>(if (database == null) emptySet() else null)
    val gatewayQueueStates = gatewayQueue?.gatewayStates ?: flowOf(emptyMap())
    private val _folderError = MutableStateFlow<String?>(null)
    val folderError = _folderError.asStateFlow()
    private val _deletionReceipt = MutableStateFlow<dev.chungjungsoo.gptmobile.data.privacy.ConversationDeletionReceipt?>(null)
    val deletionReceipt = _deletionReceipt.asStateFlow()

    fun dismissDeletionReceipt() {
        _deletionReceipt.value = null
    }

    private fun publishFolderChats() {
        val searching = _searchQuery.value.isNotBlank() || _chatListState.value.isSearchMode && searchState.value.request.scope != dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope.ALL
        val owned = serverOwnedChatIds.value ?: return
        val visible = allChats.filter {
            it.id !in owned && (searching || _selectedFolderId.value == null || folderMembers[it.id] == _selectedFolderId.value)
        }
        _chatListState.update { it.copy(chats = sortChats(visible), selectedChatIds = it.selectedChatIds.intersect(visible.mapTo(mutableSetOf()) { room -> room.id })) }
    }

    fun selectFolder(id: String?) {
        _selectedFolderId.value = id
        publishFolderChats()
    }

    fun createFolder(chatId: Int, name: String, color: Long?) = folderAction {
        foldersRepository.create(chatId, name, color)
    }

    fun moveToFolder(chatId: Int, folderId: String?) = folderAction { foldersRepository.move(chatId, folderId) }
    fun editFolder(id: String, name: String, color: Long?) = folderAction { foldersRepository.edit(id, name, color) }
    fun deleteFolder(id: String) = folderAction {
        foldersRepository.delete(id)
        if (_selectedFolderId.value == id) selectFolder(null)
    }
    fun clearFolderError() {
        _folderError.value = null
    }

    private fun folderAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
                _folderError.value = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _folderError.value = if (failure is IllegalArgumentException) failure.message else "Could not update this folder. Please try again."
            }
        }
    }

    val folderBusy = MutableStateFlow(false)
    val lastFolderMove = MutableStateFlow<dev.chungjungsoo.gptmobile.data.chat.FolderMoveReceipt?>(null)

    fun moveSelectedToFolder(ids: Set<Int>, destination: String?, newName: String? = null, color: Long? = null, committed: () -> Unit) {
        if (!folderBusy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val receipt = if (newName == null) foldersRepository.moveMany(ids, destination) else foldersRepository.createAndMove(ids, newName, color)
                lastFolderMove.value = receipt
                _folderError.value = null
                disableSelectionMode()
                committed()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _folderError.value = error.message ?: "Could not move conversations. Try again."
            } finally {
                folderBusy.value = false
            }
        }
    }

    fun undoFolderMove(receipt: dev.chungjungsoo.gptmobile.data.chat.FolderMoveReceipt) = folderAction {
        val (_, missing) = foldersRepository.undo(receipt)
        lastFolderMove.value = null
        if (missing > 0) _folderError.value = "$missing conversations returned to No folder because the previous folder was deleted."
    }

    private val _platformState = MutableStateFlow(listOf<PlatformV2>())
    val platformState = _platformState.asStateFlow()

    private val _archivedChats = MutableStateFlow<List<ChatRoomV2>>(emptyList())
    val archivedChats = combine(_archivedChats, serverOwnedChatIds) { rooms, owned ->
        if (owned == null) emptyList() else rooms.filterNot { it.id in owned }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()
    private val searchController = conversationSearch?.let { ConversationSearchController(viewModelScope, it, chatRepository::searchMatchesV2) }
    val searchState = searchController?.state ?: MutableStateFlow(ConversationSearchState())
    fun filterSearch(scope: dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope) = searchController?.filter(scope)
    fun nextSearchPage() = searchController?.next()
    fun previousSearchPage() = searchController?.previous()
    fun retrySearch() {
        if (searchMaintenance?.isActive != true) startSearchMaintenance()
        searchController?.retry()
    }
    private var searchMaintenance: kotlinx.coroutines.Job? = null
    private fun startSearchMaintenance() {
        val source = conversationSearch ?: return
        searchMaintenance = viewModelScope.launch {
            try {
                source.maintain()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _folderError.value = "Search indexing paused. Open search and tap Retry to continue."
            }
        }
    }

    private val _favoriteSearchQuery = MutableStateFlow("")
    val favoriteSearchQuery = _favoriteSearchQuery.asStateFlow()

    private val _favoriteGroups = MutableStateFlow(FavoriteFolders.defaults)
    val favoriteGroups = _favoriteGroups.asStateFlow()
    private val _selectedFavoriteGroup = MutableStateFlow(GROUP_ALL)
    val selectedFavoriteGroup = _selectedFavoriteGroup.asStateFlow()
    private val _messageGroups = MutableStateFlow<Map<Int, String>>(emptyMap())
    val messageGroups = _messageGroups.asStateFlow()

    private val favoriteController = FavoriteConversationController(viewModelScope) { selected, cursor ->
        conversationSearch?.favorites(selected.query, selected.messageIds, cursor) ?: run {
            val rows = if (selected.query.isBlank()) chatRepository.observeFavoriteAssistantMessages() else chatRepository.searchFavoriteAssistantMessages(selected.query)
            rows.map { messages ->
                FavoriteConversationPage(messages.filter { selected.messageIds?.contains(it.id) != false }, query = selected.query)
            }
        }
    }

    private fun favoriteSelection(query: String, group: String, groups: Map<Int, String>) =
        FavoriteConversationSelection(query, group, if (group == GROUP_ALL) null else groups.filterValues { it == group }.keys)

    private val requestedFavorites = combine(_favoriteSearchQuery, _selectedFavoriteGroup, _messageGroups, _currentTab) { query, group, groups, tab ->
        if (tab == HomeTab.FAVORITES) favoriteSelection(query, group, groups) else null
    }.distinctUntilChanged()

    // An attached Gateway conversation stays out of the ordinary chat list. A user's
    // explicit favourites still belong here. Recheck privacy even if no snippet changed.
    private val favoriteRoomChanges = database?.invalidationTracker?.createFlow("chats_v2") ?: flowOf(emptySet())
    internal val favoriteState = combine(favoriteController.state, requestedFavorites, serverOwnedChatIds, favoriteRoomChanges) { state, requested, owned, _ ->
        if (owned == null || requested == null || state.selection != requested) {
            FavoriteConversationState(loading = requested != null)
        } else {
            val messages = state.page.messages
            val attached = messages.map { it.chatId }.distinct().filter { it in owned }
            val rooms = if (attached.isEmpty()) {
                emptyList()
            } else {
                try {
                    database?.chatRoomDao()?.getChatRoomsByIds(attached).orEmpty()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            state.copy(page = state.page.copy(messages = messages.visibleFavorites(owned, rooms)))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FavoriteConversationState())

    private fun currentFavoriteSelection() = favoriteSelection(_favoriteSearchQuery.value, _selectedFavoriteGroup.value, _messageGroups.value)
    fun nextFavoritePage() = favoriteController.next(currentFavoriteSelection())
    fun previousFavoritePage() = favoriteController.previous(currentFavoriteSelection())
    fun retryFavoritePage() = favoriteController.retry(currentFavoriteSelection())

    internal fun favoriteTools(chatId: Int, runId: String) =
        chatRepository.observeToolEvents(chatId).map { events ->
            events.filter { it.runId == runId }.sortedBy { it.sequence }
        }.catch {
            if (it is kotlinx.coroutines.CancellationException) throw it
            _folderError.value = "Tool history could not be loaded."
            emit(emptyList())
        }

    internal suspend fun openFavorite(message: MessageV2): FavoritePreview? {
        val full = loadFavoritePreview(message)
        if (full == null) _folderError.value = "This saved reply is unavailable. Try opening its conversation."
        return full
    }

    private val _showSelectModelDialog = MutableStateFlow(false)
    val showSelectModelDialog: StateFlow<Boolean> = _showSelectModelDialog.asStateFlow()

    private val _showDeleteWarningDialog = MutableStateFlow(false)
    val showDeleteWarningDialog: StateFlow<Boolean> = _showDeleteWarningDialog.asStateFlow()

    private val _activeChatIds = MutableStateFlow<Set<Int>>(emptySet())
    val activeChatIds = _activeChatIds.asStateFlow()
    val completedGenerations = combine(completionStore.items, serverOwnedChatIds) { rows, owned ->
        if (owned == null) emptyList() else homeUnreadReplies(rows, emptyMap()).filterNot { it.chatId in owned || it.visibleChatId in owned }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val unreadChatIds = completedGenerations.map { rows -> rows.mapTo(mutableSetOf()) { it.visibleChatId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    private var pinnedOrder: List<Int> = emptyList()

    private data class ProgressRows(val chatId: Int, val runs: List<dev.chungjungsoo.gptmobile.data.database.entity.AgentRun>, val messages: List<dev.chungjungsoo.gptmobile.data.database.entity.MessageV2>)
    private val progressRows = chatListState.map { it.chats.map { row -> row.id }.sorted() }.distinctUntilChanged().flatMapLatest { ids ->
        if (ids.isEmpty()) {
            flowOf(emptyList())
        } else {
            combinedBudgets?.loadProgress(ids.toSet())
            ids.forEach { researchSessions?.loadChat(it) }
            combine(
                ids.map { id ->
                    combine(chatRepository.observeAgentRuns(id), chatRepository.observeMessageWindow(id, 1)) { runs, messages -> ProgressRows(id, runs, messages) }
                }
            ) { it.toList() }
        }
    }

    // The list only needs run membership and ownership. Token and tool counters never change either.
    private val activeRunOwners = agentRunCoordinator.activeRuns.map { runs -> runs.mapValues { it.value.chatId } }.distinctUntilChanged()

    val conversationProgress = combine(progressRows, researchSessions?.sessions ?: flowOf(emptyMap()), combinedBudgets?.progress ?: flowOf(emptyMap()), activeRunOwners, featureSettings) { rows, sessions, budgets, active, features ->
        rows.mapNotNull { row ->
            val room = chatListState.value.chats.firstOrNull { it.id == row.chatId } ?: return@mapNotNull null
            val latestUser = row.messages.filter { it.platformType == null }.maxByOrNull { it.id } ?: return@mapNotNull null
            val answers = row.messages.filter { it.linkedMessageId == latestUser.id && it.platformType != null }
            val ownedRunIds = answers.mapNotNullTo(mutableSetOf()) { it.currentRunId }
            // Regeneration keeps historical runs under the same user turn. Only the
            // current answer owners may contribute status or completion evidence.
            val runs = row.runs.filter { it.userMessageId == latestUser.id && it.runId in ownedRunIds }
            val root = "${row.chatId}:${latestUser.id}"
            val evidence = sessions.values.filter { it.chatId == row.chatId && (it.turnId == root || it.snapshot.originatingUserMessageId == latestUser.id) }
            val budgetRoots = answers.mapNotNull { message -> message.timeline.lastOrNull { it.combinedTurn != null }?.combinedTurn?.rootBudgetId }.toSet()
            val budgetEntry = budgets.entries.filter { it.key in budgetRoots && it.value.chatId == row.chatId }.maxByOrNull { it.value.acceptedAtMillis }
            val combined = room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED
            val final = runs.filter { it.isCombinedFinal() }.maxWithOrNull(conversationAttemptOrder)
            val finalBudgetRoot = answers.firstOrNull { it.currentRunId == final?.runId }?.timeline?.lastOrNull { it.combinedTurn != null }?.combinedTurn?.rootBudgetId
            val delivery = conversationDeliveryEvidence(runs, row.messages, combined)
            val participants = runs.filterNot { it.isCombinedFinal() }.mapTo(linkedSetOf()) { it.profileUid }.ifEmpty { room.activePlatform.toSet() }
            conversationWorkProgress(
                research = row.chatId in features.researchChatIds || features.conversationResearch[row.chatId]?.researchToggle == true || evidence.isNotEmpty(),
                combined = combined,
                participants = participants,
                runs = runs,
                sessions = evidence,
                budget = budgetEntry?.value,
                active = ownedRunIds.any { active[it] == row.chatId },
                reportAccepted = delivery.reportAccepted,
                finalTextDelivered = delivery.textDelivered && (!combined || finalBudgetRoot != null && finalBudgetRoot == budgetEntry?.key)
            )?.let { row.chatId to it }
        }.toMap()
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).distinctUntilChanged().sample(150).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private fun sortChats(chats: List<ChatRoomV2>, activeIds: Set<Int> = _activeChatIds.value): List<ChatRoomV2> =
        chats.sortedWith(
            compareByDescending<ChatRoomV2> { it.isFavorite }
                .thenBy { if (it.isFavorite) pinnedOrder.indexOf(it.id).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE else Int.MAX_VALUE }
                .thenByDescending { activeIds.contains(it.id) }
                .thenByDescending { it.updatedAt }
                .thenBy { it.id }
        )

    init {
        if (gatewayPreparation != null) {
            combine(_platformState, _chatListState.map { it.selectedPlatformUids }.distinctUntilChanged(), settingRepository.observeFeatureSettings()) { available, selected, features ->
                val profiles = available.filter { it.enabled && it.uid in selected }
                profiles to profiles.associate { it.uid to ReasoningPolicy.preference(it.reasoning, features.llamaReasoningModes[it.uid]) }
            }.distinctUntilChanged().onEach { (profiles, modes) ->
                gatewayModelSelection.update(profiles, modes)
            }.launchIn(viewModelScope)
        }
        voiceRooms?.rooms?.filterNotNull()?.onEach { rooms ->
            _chatListState.update { it.copy(voiceRooms = rooms) }
        }?.launchIn(viewModelScope)
        pinnedOrderStore.order.onEach { order ->
            pinnedOrder = order
            _chatListState.update { it.copy(chats = sortChats(it.chats)) }
        }.launchIn(viewModelScope)
        viewModelScope.launch {
            try {
                pinnedOrderStore.read()
            } catch (canceled: kotlinx.coroutines.CancellationException) {
                throw canceled
            } catch (error: Exception) {
                _folderError.value = "Pinned conversation order could not be loaded."
            }
        }
        database?.gatewayJobDao()?.observeAttachedConversations()?.map { records ->
            records.mapNotNullTo(mutableSetOf()) { it.localChatId }.toSet()
        }?.distinctUntilChanged()?.onEach { ids ->
            serverOwnedChatIds.value = ids
            publishFolderChats()
        }?.launchIn(viewModelScope)
        settingRepository.observePlatformV2s().onEach(::replacePlatforms).launchIn(viewModelScope)
        foldersRepository.members.onEach { members ->
            folderMembers = members.associate { it.chatId to it.folderId }
            publishFolderChats()
        }.launchIn(viewModelScope)
        foldersRepository.folders.onEach { saved ->
            if (_selectedFolderId.value != null && saved.none { it.id == _selectedFolderId.value }) selectFolder(null)
        }.launchIn(viewModelScope)
        if (searchController != null && conversationSearch != null) {
            startSearchMaintenance()
            searchController.state.onEach { state ->
                if (state.request.text == _searchQuery.value && (_chatListState.value.isSearchMode || state.request.scope == dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope.ALL)) {
                    val hidden = hiddenWorkspaceChildIds()
                    val matches = if (state.request.text.isBlank()) state.page.matches.filterNot { it.room.id in hidden } else state.page.matches
                    outcomeAnchors = matches.filter { it.messageId != null }.associate { it.room.id to it.messageId }
                    outcomeQuery = state.request.text
                    allChats = matches.map { it.room }
                    publishFolderChats()
                }
            }.launchIn(viewModelScope)
        } else {
            // Set up debounced search for chats
            _searchQuery
                .debounce(SEARCH_DEBOUNCE_MS)
                .distinctUntilChanged()
                .mapLatest { query ->
                    val hidden = hiddenWorkspaceChildIds()
                    query to chatRepository.searchMatchesV2(query).filterNot { it.room.id in hidden }
                }
                .onEach { (query, rooms) ->
                    if (_searchQuery.value == query) {
                        outcomeAnchors = rooms.filter { it.messageId != null }.associate { it.room.id to it.messageId }
                        outcomeQuery = query
                        allChats = rooms.map { it.room }
                        publishFolderChats()
                    }
                }
                .launchIn(viewModelScope)
        }

        requestedFavorites.debounce { if (it?.query.isNullOrBlank()) 0L else SEARCH_DEBOUNCE_MS }
            .onEach(favoriteController::select).launchIn(viewModelScope)

        // Do not write defaults at startup. A slow initial read could overwrite the first edit.
        settingRepository.observeFavoriteGroups().distinctUntilChanged()
            .onEach { saved ->
                val folders = FavoriteFolders.fromStored(saved)
                _favoriteGroups.value = folders.names
                _selectedFavoriteGroup.value = folders.selected
            }
            .launchIn(viewModelScope)

        settingRepository.observeFavoriteMessageGroups().distinctUntilChanged()
            .onEach { _messageGroups.value = it }
            .launchIn(viewModelScope)

        activeRunOwners.map { it.values.toSet() }.distinctUntilChanged()
            .onEach { newActiveIds ->
                _activeChatIds.update { newActiveIds }
                _chatListState.update { current ->
                    if (!current.isSelectionMode) {
                        current.copy(chats = sortChats(current.chats, newActiveIds))
                    } else {
                        current
                    }
                }
            }
            .launchIn(viewModelScope)

        fetchArchivedChats()
    }

    fun selectTab(tab: HomeTab) {
        _currentTab.update { tab }
        disableSelectionMode()
    }

    fun updateFavoriteSearchQuery(query: String) {
        _favoriteSearchQuery.update { query }
    }

    private fun editFavoriteFolders(edit: (FavoriteFolders) -> FavoriteFolders) {
        viewModelScope.launch {
            try {
                settingRepository.mutateFavoriteFolders(edit)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _folderError.value = "The folder change could not be saved. Please try again."
            }
        }
    }

    fun selectFavoriteGroup(group: String) = editFavoriteFolders { it.select(group) }
    fun addFavoriteGroup(name: String, messageId: Int? = null) = editFavoriteFolders { it.create(name, messageId) }
    fun assignFavoriteMessageGroup(messageId: Int, groupName: String?) = editFavoriteFolders { it.assign(messageId, groupName) }
    fun renameFavoriteGroup(groupName: String, newName: String) = editFavoriteFolders { it.rename(groupName, newName) }
    fun deleteFavoriteGroup(groupName: String) = editFavoriteFolders { it.remove(groupName) }

    fun toggleFavorite(messageId: Int, isFavorite: Boolean) {
        viewModelScope.launch {
            try {
                chatRepository.setMessageFavorite(messageId, isFavorite)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _folderError.value = "Favourites could not be updated. Please try again."
            }
        }
    }

    private fun updatePinnedConversations(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (canceled: kotlinx.coroutines.CancellationException) {
                throw canceled
            } catch (error: Exception) {
                _folderError.value = "Pinned conversations could not be updated. Please try again."
            }
        }
    }

    fun toggleChatFavorite(chatId: Int, isFavorite: Boolean) {
        updatePinnedConversations {
            pinnedOrderStore.update { order -> if (isFavorite) movePinnedConversation(order, chatId, 0) else order - chatId }
            chatRepository.setChatFavorite(chatId, isFavorite)
            fetchChats()
        }
    }

    fun moveConversationPin(chatId: Int, targetIndex: Int) {
        updatePinnedConversations {
            val currentPins = _chatListState.value.chats.filter { it.isFavorite }.map { it.id }
            pinnedOrderStore.update { order -> if (targetIndex < 0) order - chatId else movePinnedConversation((order.filter { it in currentPins } + currentPins).distinct(), chatId, targetIndex) }
            chatRepository.setChatFavorite(chatId, targetIndex >= 0)
            fetchChats()
        }
    }

    fun togglePlatformFavorite(platformId: Int, isFavorite: Boolean) {
        viewModelScope.launch {
            managePlatformsUseCase.toggleFavoritePlatform(platformId, isFavorite)
            fetchPlatformStatus()
        }
    }

    fun togglePlatformSelection(uid: String) {
        if (_platformState.value.none { it.uid == uid && it.enabled }) return
        val selected = _chatListState.value.selectedPlatformUids
        val updated = updatePlatformSelection(if (uid in selected) selected - uid else selected + uid)
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.selectProfiles(updated.toList())
    }

    fun recheckGatewayModel(uid: String) = gatewayModelSelection.recheck(uid)

    private fun replacePlatforms(platforms: List<PlatformV2>) {
        _platformState.value = platforms
        val selected = updatePlatformSelection(_chatListState.value.selectedPlatformUids)
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.selectProfiles(selected.toList())
    }

    private fun updatePlatformSelection(requested: Set<String>): Set<String> {
        val selected = _platformState.value.filter { it.enabled && it.uid in requested }.mapTo(linkedSetOf()) { it.uid }
        _chatListState.update { it.copy(selectedPlatformUids = selected) }
        return selected
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.update { query }
        searchController?.query(query)
    }

    private suspend fun hiddenWorkspaceChildIds(): Set<Int> = emptySet()

    private suspend fun workspaceRooms(chat: ChatRoomV2): List<ChatRoomV2> = listOf(chat)

    private suspend fun forgetWorkspaceMappings(rooms: List<ChatRoomV2>) {
        val ids = rooms.mapTo(mutableSetOf()) { it.id }
        settingRepository.mutateFeatureSettings { features ->
            features.copy(
                multiChatWorkspaces = features.multiChatWorkspaces.filterKeys { it !in ids },
                researchChatIds = features.researchChatIds - ids,
                conversationResearch = features.conversationResearch.filterKeys { it !in ids }
            )
        }
    }

    fun openDeleteWarningDialog() {
        closeSelectModelDialog()
        _showDeleteWarningDialog.update { true }
    }

    fun closeDeleteWarningDialog() {
        _showDeleteWarningDialog.update { false }
    }

    fun rememberChatSelection(uids: List<String>, mode: String) {
        val valid = platformState.value.filter { it.enabled && it.uid in uids }.map { it.uid }
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current -> current.copy(lastChatProfileUids = valid, lastChatMode = mode) }
        }
    }

    fun openSelectModelDialog() {
        updatePlatformSelection(featureSettings.value.lastChatProfileUids.toSet())
        _showSelectModelDialog.update { true }
        disableSelectionMode()
    }

    fun closeSelectModelDialog() {
        _showSelectModelDialog.update { false }
        updatePlatformSelection(emptySet())
    }

    private suspend fun deleteConversations(roots: List<ChatRoomV2>) {
        val expanded = roots.flatMap { workspaceRooms(it) }.distinctBy { it.id }
        if (expanded.isEmpty()) return
        try {
            agentRunCoordinator.withChatGate(expanded.map { it.id }) {
                expanded.forEach { agentRunCoordinator.cancelChatAndJoin(it.id, dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.CHAT_DELETED) }
                _deletionReceipt.value = chatRepository.deleteChatsWithReceipt(expanded)
            }
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            _folderError.value = "Conversation deletion stopped before all cleanup was confirmed. Some local data may already be removed. Exported files, backups and remote records are retained separately."
            fetchChats()
            fetchArchivedChats()
            return
        }
        forgetWorkspaceMappings(expanded)
        disableSelectionMode()
        fetchChats()
        fetchArchivedChats()
    }

    fun deleteSelectedChats() {
        val selected = _chatListState.value.let { state -> state.chats.filter { it.id in state.selectedChatIds } }
        viewModelScope.launch { deleteConversations(selected) }
    }

    fun openConversation(room: ChatRoomV2, onOpen: (ChatRoomV2, Int?) -> Unit) {
        viewModelScope.launch {
            if (serverOwnedChatIds.value?.contains(room.id) != false || database?.gatewayJobDao()?.conversationsForChat(room.id)?.isNotEmpty() == true) return@launch
            if (outcomeQuery == _searchQuery.value) {
                outcomeAnchors[room.id]?.let {
                    onOpen(room, it)
                    return@launch
                }
            }
            val pending = completedGenerations.value.firstOrNull { it.visibleChatId == room.id }
            if (pending != null && pending.chatId != room.id) {
                val targetRoom = chatRepository.fetchChatRoom(pending.chatId)
                if (targetRoom != null) onOpen(targetRoom, pending.assistantMessageId)
                return@launch
            }
            // An unread reply is an implicit scroll hint. Only explicit message links
            // (search, favourites and completion shortcuts) should open the transcript.
            val target = pending?.assistantMessageId?.takeUnless {
                room.isVoiceRoom(voiceRooms?.rooms?.filterNotNull()?.first().orEmpty())
            }
            onOpen(room, target)
        }
    }

    fun markChatViewed(chatId: Int) {
        conversationReadStateStore.markViewed(chatId)
        completionStore.clearChat(chatId)
    }

    fun consumeCompletedGeneration(runId: String) {
        completionStore.consume(runId)
    }

    fun deleteChat(chatRoom: ChatRoomV2) {
        viewModelScope.launch { deleteConversations(listOf(chatRoom)) }
    }

    fun selectAllChats() {
        _chatListState.update { it.copy(isSelectionMode = true, selectedChatIds = if (it.selectedChatIds.size == it.chats.size) emptySet() else it.chats.mapTo(mutableSetOf()) { chat -> chat.id }) }
    }

    fun pinSelectedChats(pinned: Boolean) {
        val state = _chatListState.value
        val selected = state.chats.filterIndexed { index, _ -> state.selectedChats.getOrElse(index) { false } }
        if (selected.isEmpty()) return
        updatePinnedConversations {
            val ids = foldersRepository.setPinnedMany(selected.mapTo(mutableSetOf()) { it.id }, pinned)
            pinnedOrderStore.update { order -> if (pinned) (ids + order).distinct() else order - ids.toSet() }
            disableSelectionMode()
            fetchChats()
        }
    }

    data class ArchiveReceipt(val token: String, val chatIds: List<Int>)
    val lastArchive = MutableStateFlow<ArchiveReceipt?>(null)
    private val archiveOwners = mutableMapOf<Int, String>()

    fun archiveSelectedChats() {
        val state = _chatListState.value
        val selected = state.chats.filter { it.id in state.selectedChatIds }
        archiveConversations(selected)
    }

    private fun archiveConversations(selected: List<ChatRoomV2>) {
        if (selected.isEmpty()) return
        viewModelScope.launch {
            val ids = selected.flatMap { workspaceRooms(it) }.filterNot { it.isArchived }.map { it.id }.distinct()
            val token = java.util.UUID.randomUUID().toString()
            ids.forEach { id ->
                chatRepository.setChatArchived(id, isArchived = true)
                archiveOwners[id] = token
            }
            lastArchive.value = ArchiveReceipt(token, ids)
            disableSelectionMode()
            fetchChats()
            fetchArchivedChats()
        }
    }

    fun archiveChat(chatRoom: ChatRoomV2) = archiveConversations(listOf(chatRoom))

    fun undoArchive(receipt: ArchiveReceipt) {
        viewModelScope.launch {
            receipt.chatIds.filter { archiveOwners[it] == receipt.token }.forEach { id ->
                chatRepository.setChatArchived(id, isArchived = false)
                archiveOwners.remove(id)
            }
            if (lastArchive.value == receipt) lastArchive.value = null
            fetchChats()
            fetchArchivedChats()
        }
    }

    fun unarchiveChat(chatRoom: ChatRoomV2) {
        viewModelScope.launch {
            workspaceRooms(chatRoom).forEach {
                archiveOwners.remove(it.id)
                chatRepository.setChatArchived(it.id, isArchived = false)
            }
            fetchChats()
            fetchArchivedChats()
        }
    }

    fun deleteArchivedChat(chatRoom: ChatRoomV2) {
        deleteChat(chatRoom)
    }

    fun fetchArchivedChats() {
        viewModelScope.launch {
            val hidden = hiddenWorkspaceChildIds()
            val archived = chatRepository.fetchArchivedChatListV2().filterNot { it.id in hidden }
            _archivedChats.update { archived }
        }
    }

    fun duplicateSelectedChat() {
        viewModelScope.launch {
            val selectedChats = _chatListState.value.chats.filterIndexed { index, _ ->
                _chatListState.value.selectedChats.getOrElse(index) { false }
            }
            val selectedChat = selectedChats.singleOrNull() ?: return@launch
            val chats = agentRunCoordinator.withChatGate(selectedChat.id) {
                if (agentRunCoordinator.hasActiveRuns(selectedChat.id)) return@withChatGate null
                chatRepository.duplicateChatV2(selectedChat)
                chatRepository.fetchChatListV2()
            } ?: return@launch
            val sorted = sortChats(chats)
            _chatListState.update { it.copy(chats = sorted) }
            disableSelectionMode()
        }
    }

    fun disableSelectionMode() {
        _chatListState.update {
            it.copy(
                selectedChatIds = emptySet(),
                isSelectionMode = false
            )
        }
    }

    fun disableSearchMode() {
        _chatListState.update { it.copy(isSearchMode = false) }
        _searchQuery.update { "" }
        searchController?.reset()
    }

    fun enableSelectionMode() {
        _chatListState.update { it.copy(isSelectionMode = true) }
    }

    fun enableSearchMode() {
        disableSelectionMode()
        _chatListState.update { it.copy(isSearchMode = true) }
    }

    fun fetchChats() {
        viewModelScope.launch {
            var rawChats = chatRepository.fetchChatListV2()
            val hidden = hiddenWorkspaceChildIds()
            val owned = serverOwnedChatIds.value.orEmpty()
            val visibleChats = rawChats.filterNot { it.id in hidden || it.id in owned }

            // Keep the main screen manageable without aggressively hiding history.
            // Once more than 20 chats are visible, archive alternating oldest eligible
            // conversations until the visible count returns to 20. Pinned/favorite and
            // actively generating chats are never selected for automatic archival.
            if (visibleChats.size > MAX_MAIN_CHAT_COUNT) {
                val archiveTargets = automaticArchiveTargets(
                    chats = visibleChats.filter { it.id !in folderMembers },
                    activeIds = _activeChatIds.value,
                    maxVisible = MAX_MAIN_CHAT_COUNT
                )
                archiveTargets.forEach { root -> workspaceRooms(root).forEach { chatRepository.setChatArchived(it.id, isArchived = true) } }
                if (archiveTargets.isNotEmpty()) {
                    rawChats = chatRepository.fetchChatListV2()
                }
            }

            // A suspended ordinary refresh cannot replace a selected search page.
            if (_searchQuery.value.isBlank() && searchController?.acceptsOrdinaryRefresh() != false) {
                allChats = rawChats.filterNot { it.id in hidden }
                publishFolderChats()
            }
            fetchArchivedChats()
        }
    }

    fun getChatRoom(chatId: Int, onResult: (ChatRoomV2?) -> Unit) {
        val inMemory = _chatListState.value.chats.find { it.id == chatId }
            ?: _archivedChats.value.find { it.id == chatId }
        if (inMemory != null) {
            onResult(inMemory)
            return
        }
        viewModelScope.launch {
            onResult(chatRepository.fetchChatRoom(chatId))
        }
    }

    fun fetchPlatformStatus() {
        viewModelScope.launch {
            replacePlatforms(settingRepository.fetchPlatformV2s())
        }
    }

    fun selectChat(chatRoomIdx: Int) {
        if (chatRoomIdx < 0 || chatRoomIdx >= _chatListState.value.chats.size) return

        val id = _chatListState.value.chats[chatRoomIdx].id
        _chatListState.update { it.copy(selectedChatIds = if (id in it.selectedChatIds) it.selectedChatIds - id else it.selectedChatIds + id) }

        if (_chatListState.value.selectedChats.count { it } == 0) {
            disableSelectionMode()
        }
    }
}
