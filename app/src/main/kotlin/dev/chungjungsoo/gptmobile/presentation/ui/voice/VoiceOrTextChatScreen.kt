package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatScreen
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatViewModelOwner

/** Reopening a voice-origin conversation retains its voice presentation without changing routing. */
@Composable
internal fun VoiceOrTextChatScreen(
    chatViewModel: ChatViewModel,
    onBackAction: () -> Unit,
    onNavigateToLocalModels: () -> Unit,
    onReviewEvidenceAccess: () -> Unit,
    onProfileSettings: (String) -> Unit,
    onOpenConversation: (Int, Boolean) -> Unit,
    bottomInteractionContent: (@Composable () -> Unit)?,
    onManageProfiles: () -> Unit = {},
    onNewChat: (() -> Unit)? = null,
    onNewPrivateChat: (() -> Unit)? = null,
    onNewResearch: (() -> Unit)? = null,
    onOpenBatch: (() -> Unit)? = null
) {
    val owner = chatViewModelOwner() ?: return
    // A newly created text destination has no previous voice identity. Keep the decision
    // stable when autosave assigns its first room ID, so typing never remounts the composer.
    val voiceEntry = if (chatViewModel.freshStartupDestination) {
        null
    } else {
        val presentation: VoiceRoomPresentationViewModel = hiltViewModel(owner)
        val rooms by presentation.rooms.collectAsStateWithLifecycle()
        val room by chatViewModel.chatRoom.collectAsStateWithLifecycle()
        val roomError by chatViewModel.roomLoadError.collectAsStateWithLifecycle()
        // The placeholder has no identity. Mounting text chat now can consume the opening
        // event before the saved room is available. Let failed loads render their error.
        if (roomError == null && (rooms == null || room.id < 0)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return
        }
        room.savedVoiceEntry(rooms.orEmpty(), chatViewModel.targetMessageId)
    }
    val features by chatViewModel.featureSettings.collectAsStateWithLifecycle()
    if (voiceEntry != null && !features.voiceChatTurnedOff) {
        VoiceChatScreen(
            onEnd = onBackAction,
            model = chatViewModel,
            entry = voiceEntry,
            onNavigateToLocalModels = onNavigateToLocalModels,
            onReviewEvidenceAccess = onReviewEvidenceAccess,
            onProfileSettings = onProfileSettings,
            onOpenConversation = onOpenConversation,
            bottomInteractionContent = bottomInteractionContent
        )
    } else {
        ChatScreen(
            onManageProfiles = onManageProfiles,
            onNewChat = onNewChat,
            onNewPrivateChat = onNewPrivateChat,
            onNewResearch = onNewResearch,
            onOpenBatch = onOpenBatch,
            chatViewModel = chatViewModel,
            onBackAction = onBackAction,
            onNavigateToLocalModels = onNavigateToLocalModels,
            onReviewEvidenceAccess = onReviewEvidenceAccess,
            onProfileSettings = onProfileSettings,
            onOpenConversation = onOpenConversation,
            bottomInteractionContent = bottomInteractionContent
        )
    }
}
