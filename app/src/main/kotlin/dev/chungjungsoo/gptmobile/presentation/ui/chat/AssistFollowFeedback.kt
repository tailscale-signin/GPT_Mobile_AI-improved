package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollowNotice
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistViewModel

@Composable
internal fun rememberChatSnackbarHost(room: ChatRoomV2): SnackbarHostState {
    val host = remember { SnackbarHostState() }
    if (room.id <= 0 || room.isTemporary || room.privacyModeLocked || room.privacyModeEnabled || LocalPrivateChat.current) return host
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    if (lifecycle != Lifecycle.State.RESUMED) return host

    var pending by remember(room.id) { mutableStateOf<AssistFollowNotice.Event?>(null) }
    LaunchedEffect(room.id) {
        AssistFollowNotice.forChat(room.id).collect { pending = it }
    }

    // Avoid constructing the assistant on ordinary chat entry. Revoke the snackbar on a privacy or ownership change.
    val notice = pending ?: return host
    val vm = hiltViewModel<VirtualAssistViewModel>()
    val feed by vm.feed.collectAsStateWithLifecycle()
    val privateMode by vm.privateMode.collectAsStateWithLifecycle()
    val memoryReady by vm.memoryReady.collectAsStateWithLifecycle()
    if (!feed.configured) return host
    val follow = notice.followIn(feed)?.takeIf { !privateMode && memoryReady }
    LaunchedEffect(notice, follow?.id) {
        if (follow != null && notice.fresh()) {
            val duration = if (!follow.team) {
                "weekly for 30 days"
            } else if (follow.limit == 1) {
                "for the next game"
            } else {
                "for the next ${follow.limit} games"
            }
            val action = host.showSnackbar(
                "Virtual Assist is following ${follow.name} $duration.",
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Long
            )
            if (action == SnackbarResult.ActionPerformed && !vm.privateMode.value && notice.followIn(vm.feed.value)?.id == follow.id) {
                vm.removeFollow(follow.id)
            }
        }
        if (pending == notice) pending = null
    }
    return host
}
