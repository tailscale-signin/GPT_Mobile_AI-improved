package dev.chungjungsoo.gptmobile.presentation.ui.archive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.collectReusableProfileLabels
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.glassBackdrop
import dev.chungjungsoo.gptmobile.presentation.ui.home.FancySwipeChatCard
import dev.chungjungsoo.gptmobile.presentation.ui.home.HomeViewModel.ChatListState
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceRoomIdentity
import dev.chungjungsoo.gptmobile.util.getPlatformName
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedConversationsBar(
    archivedChats: List<ChatRoomV2>,
    platformState: List<PlatformV2>,
    onUnarchiveChat: (ChatRoomV2) -> Unit,
    onDeleteChat: (ChatRoomV2) -> Unit,
    onChatClick: (ChatRoomV2) -> Unit,
    unreadChatIds: Set<Int> = emptySet(),
    researchChatIds: Set<Int> = emptySet(),
    voiceRooms: Set<VoiceRoomIdentity> = emptySet(),
    modifier: Modifier = Modifier
) {
    var pendingDelete by androidx.compose.runtime.remember { mutableStateOf<ChatRoomV2?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    LaunchedEffect(archivedChats.isEmpty()) {
        if (archivedChats.isEmpty()) expanded = false
    }
    AnimatedVisibility(
        visible = archivedChats.isNotEmpty(),
        modifier = modifier,
        enter = slideInVertically(tween(300)) { it } + fadeIn(tween(300)),
        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(220))
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            IconButton(onClick = { expanded = true }, modifier = Modifier.size(64.dp)) {
                Icon(Icons.Rounded.Archive, stringResource(R.string.archived_chats), modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    pendingDelete?.let { room ->
        FadingAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.delete_chat_dialog_title)) },
            text = { Text(stringResource(R.string.delete_chat_dialog_message, room.title)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDeleteChat(room)
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (expanded && archivedChats.isNotEmpty()) {
        val halfHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * 0.5f }
        ModalBottomSheet(
            onDismissRequest = { expanded = false },
            sheetState = sheetState,
            dragHandle = null,
            modifier = Modifier.glassBackdrop(androidx.compose.material3.BottomSheetDefaults.ExpandedShape, captureAsPopup = true),
            containerColor = if (dev.chungjungsoo.gptmobile.presentation.common.hasGlassBackdrop()) androidx.compose.ui.graphics.Color.Transparent else dev.chungjungsoo.gptmobile.presentation.common.appOverlayTokens().background,
            contentColor = dev.chungjungsoo.gptmobile.presentation.common.appOverlayTokens().foreground,
            tonalElevation = 0.dp,
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
        ) {
            // The sheet measures half the window, so its only visible anchor is
            // the midpoint. Back and a downward swipe use the normal sheet exit.
            Column(Modifier.fillMaxWidth().height(halfHeight).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
                    HorizontalDivider(Modifier.size(width = 32.dp, height = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                }
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Archived conversations", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text("Swipe right to restore · swipe left to delete", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        scope.launch {
                            sheetState.hide()
                            expanded = false
                        }
                    }) { Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = MaterialTheme.colorScheme.primary) }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    items(archivedChats, key = { it.id }) { room ->
                        val state = rememberSwipeToDismissBoxState(
                            positionalThreshold = { it * 0.38f },
                            confirmValueChange = { value ->
                                when (value) {
                                    SwipeToDismissBoxValue.StartToEnd -> onUnarchiveChat(room)
                                    SwipeToDismissBoxValue.EndToStart -> pendingDelete = room
                                    SwipeToDismissBoxValue.Settled -> Unit
                                }
                                false
                            }
                        )
                        val profiles = platformState.filter { it.uid in room.enabledPlatform }
                        FancySwipeChatCard(
                            chatRoom = room,
                            chatListState = ChatListState(chats = archivedChats, voiceRooms = voiceRooms),
                            idx = 0,
                            usingPlatform = profiles.joinToString(", ") { it.name }.ifBlank { room.enabledPlatform.joinToString(", ") { platformState.getPlatformName(it) } },
                            isGenerating = false,
                            hasUnreadResponse = room.id in unreadChatIds,
                            isResearch = room.id in researchChatIds,
                            dismissState = state,
                            profileLabels = collectReusableProfileLabels(profiles.map { it.labels }),
                            onItemClick = {
                                expanded = false
                                onChatClick(room)
                            },
                            onItemLongClick = {},
                            isArchived = true,
                            rowActions = mapOf(
                                "Restore" to { onUnarchiveChat(room) },
                                "Delete" to { pendingDelete = room }
                            )
                        )
                    }
                }
            }
        }
    }
}
