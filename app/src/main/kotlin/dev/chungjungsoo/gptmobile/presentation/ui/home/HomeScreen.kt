package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.chat.CompletedGeneration
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.collectReusableProfileLabels
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog as Dialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.diagnosticFrameTiming
import dev.chungjungsoo.gptmobile.presentation.common.glassBackdropSource
import dev.chungjungsoo.gptmobile.presentation.common.glassWindowBackdrop
import dev.chungjungsoo.gptmobile.presentation.ui.archive.ArchivedConversationsBar
import dev.chungjungsoo.gptmobile.util.getPlatformName
import kotlinx.coroutines.launch

enum class PlatformSortOrder {
    DEFAULT,
    NAME,
    PROVIDER,
    ENABLED_FIRST
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    homeViewModel: HomeViewModel = hiltViewModel(),
    settingOnClick: () -> Unit = {},
    onExistingChatClick: (chatRoom: ChatRoomV2, targetMessageId: Int?) -> Unit = { _, _ -> },
    navigateToNewChat: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    navigateToVoice: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    navigateToWorkspace: (Int) -> Unit = {},
    navigateToGateway: () -> Unit = {},
    onSearchMatchClick: ((dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch) -> Unit)? = null
) {
    val gatewayMenu: GatewayMenuViewModel = hiltViewModel()
    val gatewayConnections by gatewayMenu.connections.collectAsStateWithLifecycle()
    val gatewayQueueStates by homeViewModel.gatewayQueueStates.collectAsStateWithLifecycle(emptyMap())
    val queuedGatewayChatIds by homeViewModel.queuedGatewayChatIds.collectAsStateWithLifecycle()
    val gatewayProfileUids = remember(gatewayConnections) { gatewayConnections.filter { it.canBrowseHistory }.mapTo(mutableSetOf()) { it.profileUid } }
    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val homeFeatures by homeViewModel.featureSettings.collectAsStateWithLifecycle()
    val unassignedResearchRecovery by homeViewModel.unassignedResearchRecovery.collectAsStateWithLifecycle()
    val openExistingChat: (ChatRoomV2, Int?) -> Unit = { room, target ->
        val match = homeViewModel.searchState.value.page.matches.firstOrNull { it.room.id == room.id && it.messageId == target }
        if (match != null && onSearchMatchClick != null && homeViewModel.searchQuery.value.isNotBlank()) onSearchMatchClick(match) else onExistingChatClick(room, target)
    }
    val currentTab by homeViewModel.currentTab.collectAsStateWithLifecycle()
    val chatListState by homeViewModel.chatListState.collectAsStateWithLifecycle()
    val showSelectModelDialog by homeViewModel.showSelectModelDialog.collectAsStateWithLifecycle()
    val showDeleteWarningDialog by homeViewModel.showDeleteWarningDialog.collectAsStateWithLifecycle()
    val platformState by homeViewModel.platformState.collectAsStateWithLifecycle()
    val activeChatIds by homeViewModel.activeChatIds.collectAsStateWithLifecycle()
    val conversationProgress by homeViewModel.conversationProgress.collectAsStateWithLifecycle()
    val unreadChatIds by homeViewModel.unreadChatIds.collectAsStateWithLifecycle()
    val completedGenerations by homeViewModel.completedGenerations.collectAsStateWithLifecycle()
    val archivedChats by homeViewModel.archivedChats.collectAsStateWithLifecycle()
    val searchQuery by homeViewModel.searchQuery.collectAsStateWithLifecycle()
    val searchState by homeViewModel.searchState.collectAsStateWithLifecycle()
    val favoriteMessages by homeViewModel.favoriteMessages.collectAsStateWithLifecycle()
    val favoritePage by homeViewModel.favoritePage.collectAsStateWithLifecycle()
    val favoritePageNumber by homeViewModel.favoritePageNumber.collectAsStateWithLifecycle()
    val favoriteQuery by homeViewModel.favoriteSearchQuery.collectAsStateWithLifecycle()
    val favoriteGroups by homeViewModel.favoriteGroups.collectAsStateWithLifecycle()
    val selectedFavoriteGroup by homeViewModel.selectedFavoriteGroup.collectAsStateWithLifecycle()
    val messageGroups by homeViewModel.messageGroups.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val selectedRooms = remember(chatListState.chats, chatListState.selectedChatIds) { chatListState.chats.filter { it.id in chatListState.selectedChatIds } }
    val selectedChatCount = selectedRooms.size
    val selectedChat = selectedRooms.singleOrNull()
    val duplicatedChatMessage = stringResource(R.string.duplicated_chat)
    val archiveSnackbarState = remember { SnackbarHostState() }
    val homeScope = rememberCoroutineScope()

    var toolsOnOpen by remember { mutableStateOf(false) }
    var highlightOnOpen by remember { mutableStateOf(false) }
    var selectedDetailMessage by remember { mutableStateOf<MessageV2?>(null) }
    var showAddGroupDialog by remember { mutableStateOf(false) }
    var chatPendingDelete by remember { mutableStateOf<ChatRoomV2?>(null) }
    val conversationFolders by homeViewModel.folders.collectAsStateWithLifecycle()
    val selectedFolderId by homeViewModel.selectedFolderId.collectAsStateWithLifecycle()
    val folderError by homeViewModel.folderError.collectAsStateWithLifecycle()
    val deletionReceipt by homeViewModel.deletionReceipt.collectAsStateWithLifecycle()
    deletionReceipt?.let { receipt ->
        AlertDialog(
            onDismissRequest = homeViewModel::dismissDeletionReceipt,
            title = { Text("Conversation deletion") },
            text = { Text(receipt.summary()) },
            confirmButton = { TextButton(onClick = homeViewModel::dismissDeletionReceipt) { Text("Done") } }
        )
    }
    var movingChatIds by rememberSaveable { mutableStateOf<IntArray?>(null) }
    var folderQuery by rememberSaveable { mutableStateOf("") }
    var newFolderName by rememberSaveable { mutableStateOf("") }
    var newFolderColor by rememberSaveable { mutableStateOf<Long?>(null) }
    var choosingNewFolder by rememberSaveable { mutableStateOf(false) }
    val folderBusy by homeViewModel.folderBusy.collectAsStateWithLifecycle()
    val archived by homeViewModel.lastArchive.collectAsStateWithLifecycle()
    LaunchedEffect(archived) {
        archived?.let { receipt ->
            if (receipt.chatIds.isNotEmpty() && archiveSnackbarState.showSnackbar("Archived ${receipt.chatIds.size} conversations", "Undo", withDismissAction = true) == androidx.compose.material3.SnackbarResult.ActionPerformed) homeViewModel.undoArchive(receipt)
        }
    }
    val folderMove by homeViewModel.lastFolderMove.collectAsStateWithLifecycle()
    LaunchedEffect(folderMove) {
        folderMove?.let { receipt ->
            val label = receipt.destination?.let { id -> conversationFolders.firstOrNull { it.id == id }?.name } ?: "No folder"
            if (archiveSnackbarState.showSnackbar("Moved ${receipt.previous.size} conversations to $label", "Undo") == androidx.compose.material3.SnackbarResult.ActionPerformed) homeViewModel.undoFolderMove(receipt)
        }
    }

    var creatingFolderForChat by remember { mutableStateOf<Int?>(null) }
    var editingFolder by remember { mutableStateOf<dev.chungjungsoo.gptmobile.data.chat.ConversationFolder?>(null) }
    val folderBounds = remember { mutableStateMapOf<String, Rect>() }
    var pinBounds by remember { mutableStateOf<Rect?>(null) }
    var newFolderBounds by remember { mutableStateOf<Rect?>(null) }
    var draggedPointerX by remember { mutableFloatStateOf(0f) }
    val conversationBounds = remember { mutableStateMapOf<Int, Rect>() }
    val currentChats by rememberUpdatedState(chatListState.chats)
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val pinTargetHeight = with(LocalDensity.current) { 40.dp.toPx() }
    var conversationListTop by remember { mutableFloatStateOf(0f) }
    var draggedConversationId by remember { mutableStateOf<Int?>(null) }
    var draggedPointerY by remember { mutableFloatStateOf(0f) }
    var draggedDistanceY by remember { mutableFloatStateOf(0f) }
    val draggedConversation = chatListState.chats.firstOrNull { it.id == draggedConversationId }

    val selectionActions = buildMap<String, () -> Unit> {
        val unpinned = selectedRooms.count { !it.isFavorite }
        val pinned = selectedRooms.size - unpinned
        if (unpinned > 0) {
            put(
                if (pinned > 0) {
                    "Pin unpinned ($unpinned)"
                } else if (selectedRooms.size == 1) {
                    "Pin"
                } else {
                    "Pin selected"
                }
            ) { homeViewModel.pinSelectedChats(true) }
        }
        if (pinned > 0) {
            put(
                if (unpinned > 0) {
                    "Unpin pinned ($pinned)"
                } else if (selectedRooms.size == 1) {
                    "Unpin"
                } else {
                    "Unpin selected"
                }
            ) { homeViewModel.pinSelectedChats(false) }
        }
        if (selectedRooms.isNotEmpty()) {
            put("Move to folder") { movingChatIds = selectedRooms.map { it.id }.toIntArray() }
            put("Archive selected", homeViewModel::archiveSelectedChats)
            put("Delete selected", homeViewModel::openDeleteWarningDialog)
            if (selectedRooms.size == 1 && selectedRooms.single().id !in activeChatIds) put("Duplicate", homeViewModel::duplicateSelectedChat)
        }
    }
    val dragPoint = Offset(draggedPointerX, draggedPointerY)
    val hoveredFolder = conversationFolders.firstOrNull { folderBounds[it.id]?.contains(dragPoint) == true }?.id
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.usableUi()
    }
    LaunchedEffect(folderError) {
        folderError?.takeIf { movingChatIds == null }?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            homeViewModel.clearFolderError()
        }
    }
    LaunchedEffect(draggedConversationId) {
        if (draggedConversationId != null) {
            while (draggedConversationId != null) {
                if (draggedPointerY < conversationListTop + 140 && listState.canScrollBackward) {
                    listState.scroll { scrollBy(-16f) }
                }
                kotlinx.coroutines.delay(16)
            }
        }
    }
    val backFade = dev.chungjungsoo.gptmobile.presentation.common.rememberBackFade()
    val backFromHome: () -> Unit = {
        backFade.fade {
            when {
                chatListState.isSelectionMode -> homeViewModel.disableSelectionMode()
                chatListState.isSearchMode -> homeViewModel.disableSearchMode()
                selectedFolderId != null -> homeViewModel.selectFolder(null)
                currentTab != HomeTab.CHATS -> homeViewModel.selectTab(HomeTab.CHATS)
            }
        }
    }
    BackHandler(enabled = chatListState.isSelectionMode || chatListState.isSearchMode || selectedFolderId != null || currentTab != HomeTab.CHATS, onBack = backFromHome)

    /* State changes reached by the toolbar use the same back transition. */
    val closeSelection: () -> Unit = { backFade.fade(homeViewModel::disableSelectionMode) }
    val closeSearch: () -> Unit = { backFade.fade(homeViewModel::disableSearchMode) }

    LaunchedEffect(lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED && !chatListState.isSelectionMode && !chatListState.isSearchMode) {
            homeViewModel.fetchChats()
            homeViewModel.fetchPlatformStatus()
        }
    }

    val normalChats = currentTab == HomeTab.CHATS && !chatListState.isSelectionMode && !chatListState.isSearchMode
    val assist = if (normalChats) rememberAssistHome() else null
    val height = with(LocalDensity.current) { windowHeight.toDp() }
    val fontScale = LocalDensity.current.fontScale
    val hasHighlights = !assist?.cards.isNullOrEmpty()
    val stacked = assist?.preferences?.stackedHome == true
    val docked = !stacked && hasHighlights && height >= 540.dp
    val compact = height < 750.dp || fontScale > 1.15f || assist?.preferences?.compact == true
    val openAssistChat: (Int) -> Unit = { id ->
        homeViewModel.getChatRoom(id) { room -> if (room != null) homeViewModel.openConversation(room, openExistingChat) }
    }
    val completedButton: @Composable () -> Unit = {
        if (completedGenerations.isNotEmpty()) {
            val knownChats = remember(chatListState.chats, archivedChats) {
                (chatListState.chats + archivedChats).associateBy { it.id }
            }
            CompletedGenerationNavigator(
                items = completedGenerations,
                profileNames = platformState.associate { it.uid to plainProfileName(it.name, it.model.ifBlank { "AI profile" }) },
                chatTitles = completedGenerations.associate { item ->
                    val room = knownChats[item.visibleChatId]
                    item.chatId to ((room?.title ?: "Conversation ${item.visibleChatId}") + if (room?.isArchived == true) " · Archived" else "")
                },
                onOpen = { item ->
                    homeViewModel.consumeCompletedGeneration(item.runId)
                    homeViewModel.getChatRoom(item.chatId) { room ->
                        if (room != null) openExistingChat(room, item.assistantMessageId)
                    }
                }
            )
        }
    }
    Scaffold(
        modifier = modifier.then(backFade.modifier)
            .diagnosticFrameTiming("Home")
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(archiveSnackbarState) },
        topBar = {
            if (!stacked && assist != null && assist.preferences.greeting && height >= 600.dp && fontScale <= 1.4f) {
                AssistGreetingBar(
                    preferences = assist.preferences,
                    now = assist.now.toLocalDateTime(),
                    onSearch = homeViewModel::enableSearchMode,
                    onSettings = settingOnClick,
                    onPersonalize = assist.settings
                )
            } else {
                HomeTopBar(
                    highlights = {
                        if (!stacked && assist != null && hasHighlights && !docked) AssistHighlights(assist, true, openAssistChat)
                    },
                    selectionActions = selectionActions,
                    chatListState = chatListState,
                    scrollBehavior = scrollBehavior,
                    selectedChatCount = selectedChatCount,
                    canDuplicate = selectedChat != null && !activeChatIds.contains(selectedChat.id),
                    onCloseSelectionMode = closeSelection,
                    onDuplicateClick = {
                        homeViewModel.duplicateSelectedChat()
                        Toast.makeText(context, duplicatedChatMessage, Toast.LENGTH_SHORT).show()
                    },
                    onArchiveClick = homeViewModel::archiveSelectedChats,
                    onPinClick = { homeViewModel.pinSelectedChats(true) },
                    onUnpinClick = { homeViewModel.pinSelectedChats(false) },
                    onSelectAllClick = homeViewModel::selectAllChats,
                    onDeleteClick = homeViewModel::openDeleteWarningDialog,
                    onSettingClick = settingOnClick,
                    onSearchToggle = {
                        if (chatListState.isSearchMode) {
                            closeSearch()
                        } else {
                            homeViewModel.enableSearchMode()
                        }
                    },
                    onSearchQueryChanged = homeViewModel::updateSearchQuery,
                    searchQuery = searchQuery
                )
            }
        },
        bottomBar = {
            if (docked && assist != null) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    AssistHighlights(assist, compact, openAssistChat)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        completedButton()
                        dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceChatButton(onClick = navigateToVoice)
                        NewChatButton(onClick = navigateToNewChat)
                    }
                }
            }
        },
        floatingActionButton = {
            if (normalChats && !docked) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
                    dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceChatButton(onClick = navigateToVoice)
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        completedButton()
                        NewChatButton(onClick = navigateToNewChat)
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding).glassBackdropSource()) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (!chatListState.isSelectionMode && !chatListState.isSearchMode) {
                    HomeNavigationTabs(
                        selected = if (currentTab == HomeTab.FAVORITES) HomeDestination.FAVORITES else HomeDestination.CHATS,
                        onChats = { homeViewModel.selectTab(HomeTab.CHATS) },
                        gatewayOnline = gatewayConnections.any { it.canShowGatewayTab },
                        onGateway = navigateToGateway,
                        onFavorites = { homeViewModel.selectTab(HomeTab.FAVORITES) }
                    )
                }

                when (currentTab) {
                    HomeTab.CHATS -> {
                        if (chatListState.isSelectionMode) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.TriStateCheckbox(
                                    state = when {
                                        selectedChatCount == 0 -> androidx.compose.ui.state.ToggleableState.Off
                                        selectedChatCount == chatListState.chats.size -> androidx.compose.ui.state.ToggleableState.On
                                        else -> androidx.compose.ui.state.ToggleableState.Indeterminate
                                    },
                                    onClick = homeViewModel::selectAllChats,
                                    enabled = chatListState.chats.isNotEmpty()
                                )
                                Text("Select all (${chatListState.chats.size})", Modifier.weight(1f))
                                Text("$selectedChatCount selected")
                            }
                        }
                        if (!chatListState.isSearchMode && (assist == null || conversationFolders.isNotEmpty())) {
                            ConversationFolderStrip(
                                folders = conversationFolders,
                                selectedId = selectedFolderId,
                                hoveredId = hoveredFolder.takeIf { draggedConversationId != null },
                                onSelect = { if (!chatListState.isSelectionMode) homeViewModel.selectFolder(it) },
                                onEdit = { editingFolder = it },
                                onBounds = { id, bounds -> folderBounds[id] = bounds }
                            )
                        }
                        if (chatListState.isSearchMode) {
                            ConversationSearchControls(searchState, homeViewModel::filterSearch, homeViewModel::previousSearchPage, homeViewModel::nextSearchPage, homeViewModel::retrySearch)
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f).homeRowFades(listState, homeFeatures.edgeFades && !chatListState.isSelectionMode).onGloballyPositioned { conversationListTop = it.boundsInRoot().top },
                            contentPadding = PaddingValues(
                                top = 12.dp,
                                bottom = when {
                                    docked -> 12.dp
                                    completedGenerations.isEmpty() || chatListState.isSearchMode || chatListState.isSelectionMode -> 104.dp
                                    else -> 156.dp
                                }
                            ),
                            state = listState
                        ) {
                            if (unassignedResearchRecovery.isNotEmpty()) {
                                item(key = "home-unassigned-research-recovery", contentType = "recovery-notice") {
                                    dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchStorageRecoveryCard(unassignedResearchRecovery)
                                }
                            }
                            if (stacked && (assist.preferences.greeting || hasHighlights)) {
                                item(key = "assist-welcome", contentType = "assist") {
                                    val center = chatListState.chats.isEmpty() && archivedChats.isEmpty() && unassignedResearchRecovery.isEmpty()
                                    Box(
                                        if (center) Modifier.fillParentMaxHeight().fillMaxWidth() else Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AssistHomeWelcome(assist, openAssistChat) { navigateToNewChat(Offset.Unspecified) }
                                    }
                                }
                            }
                            if (chatListState.isSearchMode && chatListState.chats.isEmpty() && searchQuery.isNotEmpty() && !searchState.loading) {
                                item(key = "home-chats-empty", contentType = "empty-notice") {
                                    Text(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(32.dp),
                                        text = stringResource(R.string.no_search_results),
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            itemsIndexed(
                                items = chatListState.chats,
                                key = { _, it -> it.id },
                                contentType = { _, _ -> "chat-room-item" }
                            ) { idx, chatRoom ->
                                val chatProfiles = chatRoom.enabledPlatform.mapNotNull { uid ->
                                    platformState.firstOrNull { it.uid == uid }
                                }
                                val usingPlatform = chatProfiles.joinToString(", ") { plainProfileName(it.name, it.model) }
                                    .ifBlank {
                                        chatRoom.enabledPlatform.joinToString(", ") { uid -> platformState.getPlatformName(uid) }
                                    }
                                val chatProfileLabels = collectReusableProfileLabels(chatProfiles.map { it.labels })
                                DisposableEffect(chatRoom.id) {
                                    onDispose { conversationBounds.remove(chatRoom.id) }
                                }
                                val isGenerating = activeChatIds.contains(chatRoom.id)
                                val hasUnreadResponse = unreadChatIds.contains(chatRoom.id)
                                val isGitHub = chatRoom.id in homeFeatures.conversationGitHub
                                val isResearch = chatRoom.id in homeFeatures.researchChatIds || homeFeatures.conversationResearch[chatRoom.id]?.researchToggle == true
                                var hasTriggeredHaptic by remember { mutableStateOf(false) }
                                val dismissState = rememberSwipeToDismissBoxState(
                                    positionalThreshold = { totalDistance -> totalDistance * 0.38f },
                                    confirmValueChange = { dismissValue ->
                                        when (dismissValue) {
                                            SwipeToDismissBoxValue.StartToEnd -> {
                                                // Swipe Right -> Archive
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                homeViewModel.archiveChat(chatRoom)
                                                false
                                            }
                                            SwipeToDismissBoxValue.EndToStart -> {
                                                // Swipe Left -> Delete with confirmation
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                chatPendingDelete = chatRoom
                                                false
                                            }
                                            SwipeToDismissBoxValue.Settled -> false
                                        }
                                    }
                                )

                                // Trigger haptic feedback when crossing the swipe threshold
                                val swipeProgress = dismissState.progress
                                LaunchedEffect(dismissState.targetValue, swipeProgress) {
                                    if (dismissState.targetValue != SwipeToDismissBoxValue.Settled && swipeProgress >= 0.5f) {
                                        if (!hasTriggeredHaptic) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            hasTriggeredHaptic = true
                                        }
                                    } else if (dismissState.targetValue == SwipeToDismissBoxValue.Settled) {
                                        hasTriggeredHaptic = false
                                    }
                                }

                                if (chatListState.isSelectionMode || chatListState.isSearchMode) {
                                    ChatListItem(
                                        chatRoom = chatRoom,
                                        idx = idx,
                                        chatListState = chatListState,
                                        isGenerating = isGenerating,
                                        workProgress = conversationProgress[chatRoom.id],
                                        gatewayQueueNotice = gatewayQueueStates[chatRoom.id]?.let { it.message ?: it.label }
                                            ?: "Queued — awaiting Gateway connection".takeIf { chatRoom.id in queuedGatewayChatIds },
                                        hasUnreadResponse = hasUnreadResponse,
                                        isResearch = isResearch,
                                        isGitHub = isGitHub,
                                        usingPlatform = usingPlatform,
                                        profileLabels = chatProfileLabels,
                                        isGateway = chatRoom.conversationMode == ConversationMode.GATEWAY || chatRoom.id in homeFeatures.conversationGateway || chatProfiles.any { it.uid in gatewayProfileUids },
                                        isServerChat = chatProfiles.singleOrNull()?.compatibleType in setOf(ClientType.OLLAMA, ClientType.LLAMA, ClientType.LITERT_LM),
                                        onItemClick = {
                                            if (chatListState.isSelectionMode) {
                                                homeViewModel.selectChat(idx)
                                            } else {
                                                homeViewModel.openConversation(chatRoom, openExistingChat)
                                            }
                                        },
                                        onItemLongClick = {
                                            if (!chatListState.isSelectionMode) homeViewModel.enableSelectionMode()
                                            homeViewModel.selectChat(idx)
                                        },
                                        animateStatus = homeFeatures.responseAnimation,
                                        rowActions = selectionActions,
                                        searchMatch = searchState.page.matches.firstOrNull { it.room.id == chatRoom.id }.takeIf { chatListState.isSearchMode }
                                    )
                                } else {
                                    var dragging by remember(chatRoom.id) { mutableStateOf(false) }
                                    var dragOffset by remember(chatRoom.id) { mutableStateOf(Offset.Zero) }
                                    var dragOrigin by remember(chatRoom.id) { mutableStateOf(Offset.Zero) }
                                    val dragScale by animateFloatAsState(if (dragging) 1.03f else 1f, tween(180), label = "conversationDragScale")
                                    val translationX by animateFloatAsState(dragOffset.x, if (dragging) snap() else tween(220), label = "conversationDragX")
                                    val translationY by animateFloatAsState(dragOffset.y, if (dragging) snap() else tween(220), label = "conversationDragY")
                                    FancySwipeChatCard(
                                        dismissState = dismissState,
                                        rowActions = buildMap {
                                            put(if (chatRoom.isFavorite) "Unpin" else "Pin") { homeViewModel.moveConversationPin(chatRoom.id, if (chatRoom.isFavorite) -1 else 0) }
                                            if (chatRoom.isFavorite) {
                                                val pins = chatListState.chats.filter { it.isFavorite }
                                                val position = pins.indexOfFirst { it.id == chatRoom.id }
                                                if (position > 0) put("Move pin up") { homeViewModel.moveConversationPin(chatRoom.id, position - 1) }
                                                if (position < pins.lastIndex) put("Move pin down") { homeViewModel.moveConversationPin(chatRoom.id, position + 1) }
                                            }
                                            put("Move to folder") { movingChatIds = intArrayOf(chatRoom.id) }
                                            put("Archive") {
                                                homeViewModel.archiveChat(chatRoom)
                                            }
                                            put("Delete") { chatPendingDelete = chatRoom }
                                        },
                                        animateStatus = homeFeatures.responseAnimation,
                                        compact = homeFeatures.compactChatList,
                                        chatRoom = chatRoom,
                                        idx = idx,
                                        chatListState = chatListState,
                                        isGenerating = isGenerating,
                                        workProgress = conversationProgress[chatRoom.id],
                                        gatewayQueueNotice = gatewayQueueStates[chatRoom.id]?.let { it.message ?: it.label }
                                            ?: "Queued — awaiting Gateway connection".takeIf { chatRoom.id in queuedGatewayChatIds },
                                        hasUnreadResponse = hasUnreadResponse,
                                        isResearch = isResearch,
                                        isGitHub = isGitHub,
                                        usingPlatform = usingPlatform,
                                        profileLabels = chatProfileLabels,
                                        isGateway = chatRoom.conversationMode == ConversationMode.GATEWAY || chatRoom.id in homeFeatures.conversationGateway || chatProfiles.any { it.uid in gatewayProfileUids },
                                        isServerChat = chatProfiles.singleOrNull()?.compatibleType in setOf(ClientType.OLLAMA, ClientType.LLAMA, ClientType.LITERT_LM),
                                        onItemClick = {
                                            homeViewModel.openConversation(chatRoom, openExistingChat)
                                        },
                                        onItemLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            homeViewModel.enableSelectionMode()
                                            homeViewModel.selectChat(idx)
                                        },
                                        revealingLabels = dragging,
                                        dragHandleModifier = Modifier.onGloballyPositioned {
                                            if (!dragging) dragOrigin = it.localToRoot(Offset.Zero)
                                        }.pointerInput(chatRoom.id, chatRoom.isFavorite, windowHeight, pinTargetHeight) {
                                            detectDragGestures(
                                                onDragStart = { position ->
                                                    dragging = true
                                                    draggedConversationId = chatRoom.id
                                                    draggedDistanceY = 0f
                                                    draggedPointerX = dragOrigin.x + position.x
                                                    draggedPointerY = dragOrigin.y + position.y
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    dragOffset += amount
                                                    draggedDistanceY = dragOffset.y
                                                    draggedPointerX += amount.x
                                                    draggedPointerY += amount.y
                                                },
                                                onDragCancel = {
                                                    dragging = false
                                                    dragOffset = Offset.Zero
                                                    draggedConversationId = null
                                                },
                                                onDragEnd = {
                                                    val pins = currentChats.filter { it.isFavorite && it.id != chatRoom.id }
                                                    val centers = pins.mapNotNull { pin -> conversationBounds[pin.id]?.let { pin.id to it.center.y } }
                                                    val target = conversationPinDrop(
                                                        chatRoom.isFavorite,
                                                        draggedPointerY,
                                                        windowHeight,
                                                        (conversationBounds.values.minOfOrNull { it.top } ?: conversationListTop).coerceAtLeast(conversationListTop),
                                                        pinTargetHeight,
                                                        centers,
                                                        dragOffset.y
                                                    )
                                                    val point = Offset(draggedPointerX, draggedPointerY)
                                                    val folderTarget = conversationFolders.firstOrNull { folderBounds[it.id]?.contains(point) == true }
                                                    when {
                                                        newFolderBounds?.contains(point) == true -> creatingFolderForChat = chatRoom.id
                                                        pinBounds?.contains(point) == true -> homeViewModel.moveConversationPin(chatRoom.id, 0)
                                                        folderTarget != null -> homeViewModel.moveToFolder(chatRoom.id, folderTarget.id)
                                                        folderBounds[""]?.contains(point) == true -> homeViewModel.moveToFolder(chatRoom.id, null)
                                                        target != null -> {
                                                            val firstTop = (conversationBounds.values.minOfOrNull { it.top } ?: conversationListTop).coerceAtLeast(conversationListTop)
                                                            val globalTarget = when {
                                                                target < 0 -> -1
                                                                draggedPointerY <= firstTop + pinTargetHeight -> 0
                                                                else -> centers.sortedBy { it.second }.firstOrNull { it.second >= draggedPointerY }
                                                                    ?.let { next -> pins.indexOfFirst { it.id == next.first } }
                                                                    ?: centers.maxByOrNull { it.second }?.let { previous -> pins.indexOfFirst { it.id == previous.first } + 1 }
                                                                    ?: 0
                                                            }
                                                            homeViewModel.moveConversationPin(chatRoom.id, globalTarget)
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            Toast.makeText(context, if (target < 0) R.string.chat_unpinned else R.string.chat_pinned, Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                    dragging = false
                                                    dragOffset = Offset.Zero
                                                    draggedConversationId = null
                                                }
                                            )
                                        },
                                        modifier = Modifier.animateItem()
                                            .onGloballyPositioned { coordinates ->
                                                if (!dragging) conversationBounds[chatRoom.id] = coordinates.boundsInRoot()
                                            }
                                            .zIndex(if (dragging) 1f else 0f)
                                            .graphicsLayer {
                                                this.translationX = translationX
                                                this.translationY = translationY
                                                scaleX = dragScale
                                                scaleY = dragScale
                                            }

                                    )
                                }
                            }
                            if (archivedChats.isNotEmpty() && !chatListState.isSelectionMode && !chatListState.isSearchMode) {
                                item(key = "archived-conversations", contentType = "archive-button") {
                                    ArchivedConversationsBar(
                                        archivedChats = archivedChats,
                                        platformState = platformState,
                                        onUnarchiveChat = { room -> homeViewModel.unarchiveChat(room) },
                                        onDeleteChat = { room -> homeViewModel.deleteArchivedChat(room) },
                                        onChatClick = { room -> homeViewModel.openConversation(room, openExistingChat) },
                                        unreadChatIds = unreadChatIds,
                                        researchChatIds = homeFeatures.researchChatIds + homeFeatures.conversationResearch.filterValues { it.researchToggle }.keys,
                                        modifier = Modifier.padding(bottom = if (docked) 0.dp else 80.dp)
                                    )
                                }
                            }
                        }
                    }

                    HomeTab.FAVORITES -> {
                        FavoritesList(
                            favorites = favoriteMessages,
                            loadPreview = homeViewModel::loadFavoritePreview,
                            favoriteGroups = favoriteGroups,
                            selectedGroup = selectedFavoriteGroup,
                            messageGroups = messageGroups,
                            platformState = platformState,
                            onAssignGroup = homeViewModel::assignFavoriteMessageGroup,
                            onSelectGroup = homeViewModel::selectFavoriteGroup,
                            onAddGroupClick = { showAddGroupDialog = true },
                            onRenameGroup = homeViewModel::renameFavoriteGroup,
                            onDeleteGroup = homeViewModel::deleteFavoriteGroup,
                            onFavoriteClick = { message ->
                                homeViewModel.openFavorite(message) {
                                    toolsOnOpen = false
                                    highlightOnOpen = false
                                    selectedDetailMessage = it
                                }
                            },
                            onHighlight = { message ->
                                homeViewModel.openFavorite(message) {
                                    toolsOnOpen = false
                                    highlightOnOpen = true
                                    selectedDetailMessage = it
                                }
                            },
                            onTools = { message ->
                                homeViewModel.openFavorite(message) {
                                    toolsOnOpen = true
                                    highlightOnOpen = false
                                    selectedDetailMessage = it
                                }
                            },
                            onCopy = { message, markdown ->
                                homeViewModel.openFavorite(message) { full ->
                                    homeScope.launch { copyFavorite(context, full, markdown) }
                                }
                            },
                            onToggleFavorite = { message ->
                                homeViewModel.toggleFavorite(message.id, !message.isFavorite)
                            },
                            pageNumber = favoritePageNumber,
                            hasNextPage = favoritePage.next != null,
                            previousPage = homeViewModel::previousFavoritePage,
                            nextPage = homeViewModel::nextFavoritePage,
                            query = favoriteQuery,
                            onQuery = homeViewModel::updateFavoriteSearchQuery
                        )
                    }
                }
            }
            ConversationOrganizationTargets(
                visible = draggedConversation != null,
                pinHovered = pinBounds?.contains(dragPoint) == true,
                folderHovered = newFolderBounds?.contains(dragPoint) == true,
                onPinBounds = { pinBounds = it },
                onFolderBounds = { newFolderBounds = it },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        movingChatIds?.let { targets ->
            AlertDialog(
                onDismissRequest = { if (!folderBusy) movingChatIds = null },
                title = { Text("Move ${targets.size} conversations") },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(folderQuery, { folderQuery = it }, label = { Text("Search folders") }, enabled = !folderBusy)
                        folderError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        TextButton(onClick = { homeViewModel.moveSelectedToFolder(targets.toSet(), null) { movingChatIds = null } }, enabled = !folderBusy) { Text("No folder") }
                        conversationFolders.filter { it.name.contains(folderQuery, true) }.forEach { folder ->
                            TextButton(onClick = { homeViewModel.moveSelectedToFolder(targets.toSet(), folder.id) { movingChatIds = null } }, enabled = !folderBusy) { Text(folder.name) }
                        }
                        TextButton(onClick = { choosingNewFolder = !choosingNewFolder }, enabled = !folderBusy) { Text("Create folder") }
                        if (choosingNewFolder) {
                            OutlinedTextField(newFolderName, { newFolderName = it }, label = { Text("Folder name") }, enabled = !folderBusy)
                            TextButton(onClick = { newFolderColor = null }, enabled = !folderBusy) { Text(if (newFolderColor == null) "Follow theme · selected" else "Follow theme") }
                            FlowRow {
                                dev.chungjungsoo.gptmobile.data.chat.ConversationFolderStyle.colors.forEachIndexed { index, color ->
                                    androidx.compose.material3.RadioButton(
                                        selected = newFolderColor == color,
                                        onClick = { newFolderColor = color },
                                        enabled = !folderBusy,
                                        modifier = Modifier.semantics { contentDescription = "Folder colour ${index + 1}" },
                                        colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Color(color), unselectedColor = Color(color))
                                    )
                                }
                            }
                            TextButton(onClick = {
                                homeViewModel.moveSelectedToFolder(targets.toSet(), null, newFolderName, newFolderColor) {
                                    movingChatIds = null
                                    choosingNewFolder = false
                                    newFolderName = ""
                                    newFolderColor = null
                                }
                            }, enabled = !folderBusy && newFolderName.isNotBlank()) { Text("Create and move") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { movingChatIds = null }, enabled = !folderBusy) { Text("Cancel") } }
            )
        }
        creatingFolderForChat?.let { chatId ->
            ConversationFolderEditor(
                folder = null,
                onDismiss = { creatingFolderForChat = null },
                onSave = { name, color ->
                    homeViewModel.createFolder(chatId, name, color)
                    creatingFolderForChat = null
                }
            )
        }
        editingFolder?.let { folder ->
            ConversationFolderEditor(
                folder = folder,
                onDismiss = { editingFolder = null },
                onSave = { name, color ->
                    homeViewModel.editFolder(folder.id, name, color)
                    editingFolder = null
                },
                onDelete = {
                    homeViewModel.deleteFolder(folder.id)
                    editingFolder = null
                }
            )
        }

        if (showAddGroupDialog) {
            AddFavoriteGroupDialog(
                onDismissRequest = { showAddGroupDialog = false },
                onAddGroup = { newGroupName ->
                    homeViewModel.addFavoriteGroup(newGroupName)
                    showAddGroupDialog = false
                }
            )
        }

        chatPendingDelete?.let { chatToDelete ->
            AlertDialog(
                onDismissRequest = { chatPendingDelete = null },
                title = { Text(stringResource(R.string.delete_chat_dialog_title)) },
                text = {
                    Text(stringResource(R.string.delete_chat_dialog_message, chatToDelete.title) + "\n\n" + dev.chungjungsoo.gptmobile.data.privacy.CONVERSATION_DELETION_SCOPE)
                },
                confirmButton = {
                    TextButton(onClick = {
                        homeViewModel.deleteChat(chatToDelete)
                        chatPendingDelete = null
                    }) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { chatPendingDelete = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }

        selectedDetailMessage?.let { detailMessage ->
            val platformName = detailMessage.platformType?.let { platformState.getPlatformName(it) }
                ?: stringResource(R.string.unknown)
            val currentGroup = messageGroups[detailMessage.id]
            var retainMarks by remember(detailMessage.id) { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(detailMessage.id) {
                homeViewModel.getChatRoom(detailMessage.chatId) { room ->
                    retainMarks = room != null && !room.isTemporary && !room.privacyModeLocked
                }
            }
            val runId = detailMessage.effectiveRunId()
            val tools = if (!runId.isNullOrBlank() && retainMarks == true) {
                remember(detailMessage.chatId, runId) { homeViewModel.favoriteTools(detailMessage.chatId, runId) }
                    .collectAsStateWithLifecycle(initialValue = emptyList()).value
            } else {
                emptyList()
            }
            FavoriteDetailDialog(
                persistent = retainMarks,
                tools = tools,
                startHighlight = highlightOnOpen,
                startTools = toolsOnOpen,
                message = detailMessage,
                platformName = platformName,
                favoriteGroups = favoriteGroups,
                currentGroup = currentGroup,
                onDismiss = { selectedDetailMessage = null },
                onAssignGroup = { group ->
                    homeViewModel.assignFavoriteMessageGroup(detailMessage.id, group)
                },
                onViewInChat = {
                    homeViewModel.getChatRoom(detailMessage.chatId) { targetChat ->
                        selectedDetailMessage = null
                        if (targetChat != null) {
                            openExistingChat(targetChat, detailMessage.id)
                        }
                    }
                },
                onUnfavorite = {
                    homeViewModel.toggleFavorite(detailMessage.id, false)
                    selectedDetailMessage = null
                }
            )
        }

        if (showSelectModelDialog) {
            val insightsViewModel: NewChatInsightsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
            val insights by insightsViewModel.insights.collectAsStateWithLifecycle()
            val modelPreparation by homeViewModel.gatewayModelPreparation.collectAsStateWithLifecycle()
            LaunchedEffect(insightsViewModel) { insightsViewModel.refreshWhileVisible() }
            SelectPlatformDialog(
                platformState,
                selectedPlatformUids = chatListState.selectedPlatformUids,
                insights = insights,
                modelPreparation = modelPreparation,
                onRecheckModel = homeViewModel::recheckGatewayModel,
                onRefreshPrices = insightsViewModel::refreshNow,
                initialCombined = homeFeatures.lastChatMode == ConversationMode.COMBINED,
                onDismissRequest = { homeViewModel.closeSelectModelDialog() },
                onConfirmation = { platforms, conversationMode ->
                    homeViewModel.rememberChatSelection(platforms, conversationMode)
                    navigateToNewChat(androidx.compose.ui.geometry.Offset.Unspecified)
                    homeViewModel.closeSelectModelDialog()
                },
                onPlatformSelect = { homeViewModel.togglePlatformSelection(it) },
                onTogglePlatformFavorite = { platformId ->
                    val target = platformState.find { it.id == platformId }
                    if (target != null) {
                        homeViewModel.togglePlatformFavorite(platformId, !target.isFavorite)
                    }
                }
            )
        }

        if (showDeleteWarningDialog) {
            DeleteWarningDialog(
                onDismissRequest = homeViewModel::closeDeleteWarningDialog,
                onConfirm = {
                    homeViewModel.deleteSelectedChats()
                    homeViewModel.closeDeleteWarningDialog()
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompletedGenerationNavigator(
    items: List<CompletedGeneration>,
    profileNames: Map<String, String>,
    chatTitles: Map<Int, String>,
    onOpen: (CompletedGeneration) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(items.size) {
        if (items.size <= 1) expanded = false
    }

    if (expanded && items.size > 1) {
        ModalBottomSheet(onDismissRequest = { expanded = false }) {
            Text("New replies", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                items(items, key = { "${it.runId}:${it.revision}" }) { item ->
                    Surface(
                        onClick = {
                            expanded = false
                            onOpen(item)
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 8.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ) {
                                Icon(
                                    Icons.Rounded.ChatBubble,
                                    contentDescription = null,
                                    modifier = Modifier.padding(7.dp).size(17.dp)
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    chatTitles[item.chatId] ?: "Conversation ${item.chatId}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    (if (item.displayRole == dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.COMBINED) "Combined" else profileNames[item.profileUid] ?: "AI profile") +
                                        if (item.deliveryKind == "PARTIAL") " · Partial reply" else " · New reply",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    Box {
        FilledIconButton(
            onClick = {
                if (items.size == 1) onOpen(items.first()) else expanded = !expanded
            },
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            ),
            modifier = Modifier.size(52.dp)
        ) {
            Icon(
                Icons.Rounded.ChatBubble,
                contentDescription = if (items.size == 1) "1 new reply" else "${items.size} new replies",
                modifier = Modifier.size(25.dp)
            )
        }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 3.dp,
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Text(
                text = if (items.size > 99) "99+" else items.size.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

/**
 * Enhanced swipe-to-dismiss card with visual effects:
 * - Dynamic full-color transitions matching swipe direction (Green for Archive, Red for Delete)
 * - Continuous pulsating animation on revealed action icons (Archive / Delete)
 * - Clean card design without persistent action icons
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FancySwipeChatCard(
    dismissState: SwipeToDismissBoxState,
    chatRoom: ChatRoomV2,
    idx: Int,
    chatListState: HomeViewModel.ChatListState,
    isGenerating: Boolean,
    hasUnreadResponse: Boolean,
    usingPlatform: String,
    profileLabels: List<dev.chungjungsoo.gptmobile.data.model.ProfileLabel>,
    isGateway: Boolean = chatRoom.conversationMode == ConversationMode.GATEWAY,
    isServerChat: Boolean = false,
    isResearch: Boolean = false,
    isGitHub: Boolean = false,
    onItemClick: () -> Unit,
    onItemLongClick: () -> Unit,
    revealingLabels: Boolean = false,
    dragHandleModifier: Modifier = Modifier,
    isArchived: Boolean = false,
    rowActions: Map<String, () -> Unit> = emptyMap(),
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    animateStatus: Boolean = true,
    workProgress: ConversationWorkProgress? = null,
    gatewayQueueNotice: String? = null
) {
    val progress = dismissState.progress
    val swipeDirection = dismissState.dismissDirection
    val isSwipingStartToEnd = swipeDirection == SwipeToDismissBoxValue.StartToEnd ||
        dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd
    val isSwipingEndToStart = swipeDirection == SwipeToDismissBoxValue.EndToStart ||
        dismissState.targetValue == SwipeToDismissBoxValue.EndToStart

    // Only visible swipe affordances need an animation clock.
    val pulseScale = if (swipeDirection != SwipeToDismissBoxValue.Settled || dismissState.targetValue != SwipeToDismissBoxValue.Settled) {
        val infiniteTransition = rememberInfiniteTransition(label = "icon_pulse")
        val scale by infiniteTransition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.22f,
            animationSpec = infiniteRepeatable(animation = tween(300, easing = FastOutSlowInEasing), repeatMode = RepeatMode.Reverse),
            label = "pulse_scale"
        )
        scale
    } else {
        1f
    }

    // Full-color swipe backgrounds
    val archiveColor = MaterialTheme.colorScheme.primary
    val deleteColor = MaterialTheme.colorScheme.error
    val swipeContentColor = if (isSwipingEndToStart) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary

    // Card surface tint dynamically reacting to swipe progress
    val cardContainerColor = when {
        isSwipingStartToEnd && progress > 0.001f ->
            archiveColor.copy(alpha = (0.45f + progress * 0.45f).coerceIn(0.45f, 0.90f))
        isSwipingEndToStart && progress > 0.001f ->
            deleteColor.copy(alpha = (0.45f + progress * 0.45f).coerceIn(0.45f, 0.90f))
        else -> MaterialTheme.colorScheme.surface
    }

    val animatedCardColor = Color.Transparent

    val cardElevation = 0.dp

    SwipeToDismissBox(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        state = dismissState,
        backgroundContent = {
            val isArchiveTarget = isSwipingStartToEnd
            val isDeleteTarget = isSwipingEndToStart

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        when {
                            isArchiveTarget -> archiveColor
                            isDeleteTarget -> deleteColor
                            else -> Color.Transparent
                        }
                    )
                    .padding(horizontal = 24.dp),
                contentAlignment = if (isArchiveTarget) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                if (isArchiveTarget) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .shadow(4.dp, CircleShape)
                                .clip(CircleShape)
                                .background(swipeContentColor.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                                contentDescription = stringResource(if (isArchived) R.string.unarchive_chat else R.string.archive_chat),
                                tint = swipeContentColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Text(
                            text = stringResource(if (isArchived) R.string.unarchive_chat else R.string.archive_chat),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = swipeContentColor
                        )
                    }
                } else if (isDeleteTarget) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.delete),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = swipeContentColor
                        )
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .shadow(4.dp, CircleShape)
                                .clip(CircleShape)
                                .background(swipeContentColor.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = stringResource(R.string.delete),
                                tint = swipeContentColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = animatedCardColor,
                contentColor = MaterialTheme.colorScheme.onSurface
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = cardElevation)
        ) {
            ChatListItem(
                chatRoom = chatRoom,
                idx = idx,
                chatListState = chatListState,
                isGenerating = isGenerating,
                hasUnreadResponse = hasUnreadResponse,
                usingPlatform = usingPlatform,
                profileLabels = profileLabels,
                isGateway = isGateway,
                isServerChat = isServerChat,
                isResearch = isResearch,
                isGitHub = isGitHub,
                onItemClick = onItemClick,
                onItemLongClick = onItemLongClick,
                revealingLabels = revealingLabels,
                dragHandleModifier = dragHandleModifier,
                rowActions = rowActions,
                compact = compact,
                animateStatus = animateStatus,
                workProgress = workProgress,
                gatewayQueueNotice = gatewayQueueNotice
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatListItem(
    chatRoom: ChatRoomV2,
    idx: Int,
    chatListState: HomeViewModel.ChatListState,
    isGenerating: Boolean,
    hasUnreadResponse: Boolean,
    usingPlatform: String,
    profileLabels: List<dev.chungjungsoo.gptmobile.data.model.ProfileLabel>,
    isGateway: Boolean = chatRoom.conversationMode == ConversationMode.GATEWAY,
    isServerChat: Boolean = false,
    isResearch: Boolean = false,
    isGitHub: Boolean = false,
    onItemClick: () -> Unit,
    onItemLongClick: () -> Unit,
    revealingLabels: Boolean = false,
    dragHandleModifier: Modifier = Modifier,
    rowActions: Map<String, () -> Unit> = emptyMap(),
    compact: Boolean = false,
    animateStatus: Boolean = true,
    workProgress: ConversationWorkProgress? = null,
    gatewayQueueNotice: String? = null,
    searchMatch: dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch? = null
) {
    var menuOpen by rememberSaveable(chatRoom.id) { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val motionEnabled = animateStatus && android.animation.ValueAnimator.areAnimatorsEnabled() && lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    Column {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onLongClick = onItemLongClick,
                    onClick = onItemClick
                )
                .semantics {
                    customActions = rowActions.map { (label, action) ->
                        CustomAccessibilityAction(label) {
                            action()
                            true
                        }
                    }
                }
                .padding(start = 8.dp, end = 8.dp),
            trailingContent = if (chatListState.isSelectionMode && chatListState.selectedChats.getOrElse(idx) { false } && rowActions.isNotEmpty()) {
                {
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.conversation_actions)) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            rowActions.forEach { (label, action) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = {
                                    menuOpen = false
                                    action()
                                })
                            }
                        }
                    }
                }
            } else {
                null
            },
            headlineContent = { ConversationSubject(chatRoom.title, hasUnreadResponse, chatRoom.isFavorite) },
            leadingContent = {
                if (chatListState.isSelectionMode) {
                    Checkbox(
                        checked = chatListState.selectedChats.getOrElse(idx) { false },
                        onCheckedChange = { onItemClick() }
                    )
                } else {
                    Box(dragHandleModifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (isGenerating && !isGateway) {
                            if (motionEnabled) {
                                CircularProgressIndicator(Modifier.size(40.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                            } else {
                                CircularProgressIndicator(progress = { 1f }, modifier = Modifier.size(40.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (isGateway) {
                            GatewayConversationIcon(
                                isGenerating,
                                hasUnreadResponse,
                                animate = motionEnabled,
                                conversationType = conversationType(chatRoom, isResearch, isGitHub),
                                privacyEnabled = chatRoom.privacyModeLocked || chatRoom.privacyModeEnabled,
                                privacyLocked = chatRoom.privacyModeLocked
                            )
                        } else {
                            ConversationModeSymbol(chatRoom, isResearch, hasUnreadResponse, isGitHub)
                        }
                    }
                }
            },
            supportingContent = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ProfileNameText(usingPlatform, compact)
                    searchMatch?.snippet?.let { snippet ->
                        Text(snippet, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val source = when (searchMatch.kind) {
                            "attachment" -> "Attachment"
                            "document" -> "Saved answer · block ${(searchMatch.block ?: 0) + 1}"
                            "contribution" -> "Contributing reply"
                            "revision" -> "Earlier reply ${(searchMatch.revisionIndex ?: 0) + 1}"
                            else -> "Matching message"
                        }
                        Text(source + if (chatRoom.isArchived) " · Archived" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    gatewayQueueNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    ConversationProgressBar(workProgress, motionEnabled)
                    chatRoom.draftText?.takeIf { it.isNotBlank() }?.let { draft ->
                        Text("Draft: $draft", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        )
    }
}

@Composable
internal fun ConversationSubject(title: String, unread: Boolean, pinned: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            if (unread) stateDescription = "Unread reply"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Keep space for both indicators, even when the title needs an ellipsis.
        Text(
            title,
            Modifier.weight(1f, fill = false),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal
        )
        if (unread) {
            Box(
                Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape)
                    .testTag("unread_reply")
            )
        }
        if (pinned) {
            Icon(Icons.Rounded.PushPin, stringResource(R.string.pinned_chat), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ConversationModeSymbol(
    chatRoom: ChatRoomV2,
    isResearch: Boolean,
    hasUnreadResponse: Boolean,
    isGitHub: Boolean
) {
    ConversationIcon(
        conversationType(chatRoom, isResearch, isGitHub),
        gateway = false,
        working = false,
        unread = hasUnreadResponse,
        privacyEnabled = chatRoom.privacyModeLocked || chatRoom.privacyModeEnabled,
        privacyLocked = chatRoom.privacyModeLocked
    )
}

@Composable
internal fun FavoritesList(
    favorites: List<MessageV2>,
    loadPreview: suspend (MessageV2) -> FavoritePreview?,
    favoriteGroups: List<String>,
    selectedGroup: String,
    messageGroups: Map<Int, String>,
    platformState: List<PlatformV2>,
    onSelectGroup: (String) -> Unit,
    onAddGroupClick: () -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onAssignGroup: (Int, String?) -> Unit = { _, _ -> },
    onFavoriteClick: (MessageV2) -> Unit,
    onToggleFavorite: (MessageV2) -> Unit,
    onTools: (MessageV2) -> Unit = onFavoriteClick,
    onHighlight: (MessageV2) -> Unit = onFavoriteClick,
    onCopy: ((MessageV2, Boolean) -> Unit)? = null,
    pageNumber: Int = 1,
    hasNextPage: Boolean = false,
    previousPage: () -> Unit = {},
    nextPage: () -> Unit = {},
    query: String = "",
    onQuery: (String) -> Unit = {}
) {
    var groupMenu by remember { mutableStateOf<String?>(null) }
    var editingGroup by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = {
                searchOpen = !searchOpen
                if (!searchOpen) onQuery("")
            }) {
                Icon(Icons.Rounded.Search, contentDescription = "Search favourites")
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                query,
                onQuery,
                label = { Text("Search starred replies") },
                shape = RoundedCornerShape(24.dp),
                singleLine = true,
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = .5f),
                    unfocusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = .5f),
                    focusedTextColor = MaterialTheme.colorScheme.primary,
                    unfocusedTextColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            )
        }
        if (favorites.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.no_favorites_yet),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(favorites, key = { it.id }) { message ->
                    if (message.id == favorites.lastOrNull()?.id && hasNextPage) {
                        androidx.compose.runtime.LaunchedEffect(message.id, pageNumber, query, selectedGroup) { nextPage() }
                    }
                    val platformName = message.platformType?.let { platformState.getPlatformName(it) }
                        ?: stringResource(R.string.unknown)
                    var folderOpen by remember(message.id) { mutableStateOf(false) }
                    val assignedGroup = messageGroups[message.id]
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onFavoriteClick(message) },
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = platformName,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (assignedGroup != null) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(0.45f),
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = assignedGroup,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            FavoriteCardPreview(message, loadPreview)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { onToggleFavorite(message) }) {
                                    Icon(Icons.Rounded.Star, stringResource(R.string.unfavorite), tint = MaterialTheme.colorScheme.primary)
                                }
                                Spacer(Modifier.weight(1f))
                                if (onCopy != null) FavoriteCopyButton { markdown -> onCopy(message, markdown) }
                                Box {
                                    IconButton(onClick = { folderOpen = true }) {
                                        Icon(Icons.Rounded.Folder, "Assign to folder", tint = MaterialTheme.colorScheme.primary)
                                    }
                                    DropdownMenu(expanded = folderOpen, onDismissRequest = { folderOpen = false }) {
                                        (listOf<String?>(null) + favoriteGroups.filter { it != HomeViewModel.GROUP_ALL }).forEach { group ->
                                            DropdownMenuItem(text = { Text(group ?: "No folder") }, onClick = {
                                                onAssignGroup(message.id, group)
                                                folderOpen = false
                                            })
                                        }
                                        DropdownMenuItem(text = { Text("New folder") }, onClick = {
                                            folderOpen = false
                                            onAddGroupClick()
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        editingGroup?.let { original ->
            AlertDialog(
                onDismissRequest = { editingGroup = null },
                title = { Text("Edit favorite label") },
                text = {
                    OutlinedTextField(
                        value = editingText,
                        onValueChange = { editingText = it },
                        label = { Text("Label name") },
                        singleLine = true
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = editingText.isNotBlank(),
                        onClick = {
                            onRenameGroup(original, editingText)
                            editingGroup = null
                        }
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { editingGroup = null }) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
fun AddFavoriteGroupDialog(
    onDismissRequest: () -> Unit,
    onAddGroup: (String) -> Unit
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.add_group)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.group_name)) },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onAddGroup(text.trim()) }
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun FavoriteDetailDialog(
    message: MessageV2,
    platformName: String,
    favoriteGroups: List<String>,
    currentGroup: String?,
    onDismiss: () -> Unit,
    onAssignGroup: (String?) -> Unit,
    onViewInChat: () -> Unit,
    onUnfavorite: () -> Unit,
    persistent: Boolean? = false,
    tools: List<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent> = emptyList(),
    startHighlight: Boolean = false,
    startTools: Boolean = false
) {
    var showGroupDropdown by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding().glassWindowBackdrop(),
            color = dev.chungjungsoo.gptmobile.presentation.common.overlayWindowContainerColor()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Action Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = platformName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Group Selector
                        Box {
                            IconButton(onClick = { showGroupDropdown = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = stringResource(R.string.group_name),
                                    tint = if (currentGroup != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(
                                expanded = showGroupDropdown,
                                onDismissRequest = { showGroupDropdown = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.none_group)) },
                                    leadingIcon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                                    onClick = {
                                        onAssignGroup(null)
                                        showGroupDropdown = false
                                    }
                                )
                                favoriteGroups.filter { it != HomeViewModel.GROUP_ALL }.forEach { group ->
                                    DropdownMenuItem(
                                        text = { Text(group) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = if (currentGroup == group) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        onClick = {
                                            onAssignGroup(group)
                                            showGroupDropdown = false
                                        }
                                    )
                                }
                            }
                        }

                        // View in Chat
                        IconButton(onClick = onViewInChat) {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = stringResource(R.string.view_in_chat),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Unfavorite
                        IconButton(onClick = onUnfavorite) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = stringResource(R.string.unfavorite),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                HorizontalDivider()

                if (persistent == null) {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    FavoriteReader(message, persistent, tools, startHighlight, startTools)
                }
            }
        }
    }
}

@Composable
fun EnablePlatformWarningText() {
    Text(
        text = stringResource(R.string.enable_at_leat_one_platform),
        modifier = Modifier.padding(16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error
    )
}

@Composable
fun DeleteWarningDialog(
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.delete_selected_chats)) },
        text = { Text(stringResource(R.string.this_operation_can_t_be_undone) + "\n\n" + dev.chungjungsoo.gptmobile.data.privacy.CONVERSATION_DELETION_SCOPE) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun LazyListState.isScrollingUp(): Boolean {
    var previousIndex by remember(this) { mutableIntStateOf(firstVisibleItemIndex) }
    var previousScrollOffset by remember(this) { mutableIntStateOf(firstVisibleItemScrollOffset) }
    return remember(this) {
        derivedStateOf {
            if (previousIndex != firstVisibleItemIndex) {
                previousIndex > firstVisibleItemIndex
            } else {
                previousScrollOffset >= firstVisibleItemScrollOffset
            }.also {
                previousIndex = firstVisibleItemIndex
                previousScrollOffset = firstVisibleItemScrollOffset
            }
        }
    }.value
}

@Composable
fun NewChatButton(onClick: (androidx.compose.ui.geometry.Offset) -> Unit) {
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    LargeFloatingActionButton(
        onClick = { onClick(origin) },
        modifier = Modifier.size(72.dp).onGloballyPositioned { origin = it.localToRoot(androidx.compose.ui.geometry.Offset(it.size.width / 2f, it.size.height / 2f)) }.testTag("home_new_chat_icon"),
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Icon(
            ImageVector.vectorResource(R.drawable.ic_new_chat),
            contentDescription = stringResource(R.string.new_chat),
            modifier = Modifier.size(34.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeTopBar(
    selectionActions: Map<String, () -> Unit> = emptyMap(),
    chatListState: HomeViewModel.ChatListState,
    scrollBehavior: TopAppBarScrollBehavior,
    selectedChatCount: Int,
    canDuplicate: Boolean,
    onCloseSelectionMode: () -> Unit,
    onDuplicateClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onArchiveClick: () -> Unit = {},
    onPinClick: () -> Unit = {},
    onUnpinClick: () -> Unit = {},
    onSelectAllClick: () -> Unit = {},
    onSettingClick: () -> Unit,
    onSearchToggle: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    searchQuery: String,
    highlights: @Composable () -> Unit = {}
) {
    if (chatListState.isSelectionMode) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background, titleContentColor = MaterialTheme.colorScheme.onBackground, navigationIconContentColor = MaterialTheme.colorScheme.primary, actionIconContentColor = MaterialTheme.colorScheme.primary),
            title = { Text(stringResource(R.string.chats_selected, selectedChatCount)) },
            navigationIcon = {
                IconButton(onClick = onCloseSelectionMode) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
                }
            },
            actions = {
                var selectionMenu by remember { mutableStateOf(false) }
                if (selectionActions.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { selectionMenu = true }) { Icon(Icons.Rounded.MoreVert, "$selectedChatCount conversations selected") }
                        DropdownMenu(selectionMenu, { selectionMenu = false }) {
                            selectionActions.forEach { (label, action) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = {
                                    selectionMenu = false
                                    action()
                                })
                            }
                        }
                    }
                }
            }
        )
    } else if (chatListState.isSearchMode) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background, titleContentColor = MaterialTheme.colorScheme.onBackground, navigationIconContentColor = MaterialTheme.colorScheme.primary, actionIconContentColor = MaterialTheme.colorScheme.primary),
            title = {
                TextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChanged,
                    placeholder = { Text(stringResource(R.string.search_chats)) },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent
                    )
                )
            },
            navigationIcon = {
                IconButton(onClick = onSearchToggle) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
                }
            }
        )
    } else {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background, titleContentColor = MaterialTheme.colorScheme.onBackground, navigationIconContentColor = MaterialTheme.colorScheme.primary, actionIconContentColor = MaterialTheme.colorScheme.primary),
            title = highlights,
            actions = {
                IconButton(onClick = onSearchToggle, colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary)) {
                    Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.search))
                }
                IconButton(onClick = onSettingClick, colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary)) {
                    Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings))
                }
            },
            scrollBehavior = scrollBehavior
        )
    }
}
