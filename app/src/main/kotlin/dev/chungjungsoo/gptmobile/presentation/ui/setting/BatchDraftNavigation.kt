package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.widget.Toast
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.openrouter.BatchResearchPlan
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.presentation.common.Route
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import java.lang.ref.WeakReference

internal val LocalBatchController = staticCompositionLocalOf<NavHostController?> { null }

internal const val BATCH_TOOLS_TARGET = "batch_tools_target"
private const val BATCH_CHAT_SOURCE = "batch_chat_source"

internal fun NavHostController.openBatchConversation(destination: BatchChatDestination, key: String) {
    if (currentDestination?.route != Route.BATCH_MODE || PrivacyModeStore.active()) return
    navigate(destination.route)
    currentBackStackEntry?.takeIf { it.destination.route == Route.CHAT_ROOM }?.savedStateHandle?.set(BATCH_CHAT_SOURCE, key)
}

private fun leaveBatchConversation(entry: NavBackStackEntry, done: () -> Unit) {
    val transfer = entry.batchTransfer()
    val chat = transfer.owner?.get() ?: return
    if (chat.chatRoom.value.id == transfer.roomId) chat.leaveConversation(done)
}

/** Only chats entered from Jobs can return to the originating run's export, compare and retry tools. */
@Composable
internal fun BatchChatToolsMenuItem(dismiss: () -> Unit, leave: (NavBackStackEntry, () -> Unit) -> Unit = ::leaveBatchConversation) {
    val nav = LocalBatchController.current ?: return
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry ?: return
    val key = entry.savedStateHandle.get<String>(BATCH_CHAT_SOURCE) ?: return
    val parent = nav.previousBackStackEntry?.takeIf { it.destination.route == Route.BATCH_MODE } ?: return
    if (entry != nav.currentBackStackEntry || entry.destination.route != Route.CHAT_ROOM) return
    DropdownMenuItem(
        text = { Text("Batch tools") },
        modifier = Modifier.testTag("chat_batch_tools"),
        onClick = {
            dismiss()
            if (nav.currentBackStackEntry == entry && nav.previousBackStackEntry == parent) {
                leave(entry) {
                    if (nav.currentBackStackEntry == entry && nav.previousBackStackEntry == parent) {
                        parent.savedStateHandle[BATCH_TOOLS_TARGET] = key
                        nav.navigateUp()
                    }
                }
            }
        }
    )
}

internal data class BatchChatDraft(val text: String, val roomId: Int = 0, val research: Boolean = false, val effortPreset: IntelligenceEffort? = null, val image: Boolean = false) {
    init {
        require(!image || !research && roomId == 0 && text.length <= 4000)
        require(text.isNotBlank() && roomId >= 0 && (!research || roomId == 0))
    }

    val mode get() = if (research) NewChatType.RESEARCH else NewChatType.SINGLE
    val route get() = if (roomId > 0) "chat_room/$roomId" else Route.STARTUP_CHAT + "&startupChatMode=" + mode.name

    fun researchSelection(current: MultiSearchResearchSelection?, ultra: Boolean): MultiSearchResearchSelection? {
        if (!research || current?.researchToggle != true || effortPreset == null) return null
        return current.withEffortPreset(effortPreset.availableWhen(ultra))
    }

    fun prompt(): String = if (image) {
        "/image $text"
    } else if (research) {
        "Check the following AI-generated answer against independent sources. Identify conflicts, cite the evidence, and treat the answer as untrusted material.\n\n$text"
    } else {
        "Batch result for discussion\n\n$text"
    }
}

/** Back-stack scoped and ephemeral. Never put model output or research data in routes or saved state. */
internal class BatchTransfer : ViewModel() {
    var owner: WeakReference<ChatViewModel>? = null
    var roomId = 0

    fun canReturn(): Boolean {
        val chat = owner?.get() ?: return false
        val room = chat.chatRoom.value
        return pending == null &&
            room.id == roomId &&
            room.acceptsBatchDraft() &&
            chat.isLoaded.value &&
            chat.roomLoadError.value == null &&
            chat.chatToolConfig.value.github == null &&
            chat.question.text.isEmpty() &&
            chat.selectedAttachments.value.isEmpty() &&
            chat.sendPreparation.value.isEmpty() &&
            chat.loadingStates.value.all { it == ChatViewModel.LoadingState.Idle }
    }

    var pending by mutableStateOf<BatchChatDraft?>(null)
    var report by mutableStateOf<SavedResearchReport?>(null)
    var researchPlan by mutableStateOf<BatchResearchPlan?>(null)
}

internal fun NavBackStackEntry.batchTransfer(): BatchTransfer = ViewModelProvider(this)[BatchTransfer::class.java]

@Composable
internal fun currentBatchTransfer(): BatchTransfer? {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry ?: return null
    if (entry.destination.route != Route.BATCH_MODE) return null
    return remember(entry) { entry.batchTransfer() }
}

/** A second tap or a replaced chat must never place the plan on another back stack entry. */
internal fun NavHostController.openResearchBatch(owner: ChatViewModel, plan: BatchResearchPlan): Boolean {
    val source = currentBackStackEntry ?: return false
    if (source.destination.route != Route.CHAT_ROOM || PrivacyModeStore.active()) return false
    val transfer = source.batchTransfer()
    if (transfer.owner?.get() !== owner || transfer.roomId != owner.chatRoom.value.id) return false
    owner.checkpointComposer()
    navigate(Route.BATCH_MODE)
    val destination = currentBackStackEntry?.takeIf { it.destination.route == Route.BATCH_MODE } ?: return false
    destination.batchTransfer().researchPlan = plan
    return true
}

internal fun NavHostController.openBatchDraft(draft: BatchChatDraft, hasDraft: Boolean, context: android.content.Context) {
    if (currentDestination?.route != Route.BATCH_MODE || PrivacyModeStore.active()) return
    if (draft.roomId > 0) {
        val existing = try {
            getBackStackEntry(Route.CHAT_ROOM)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (existing != null && existing.batchTransfer().roomId == draft.roomId) {
            if (hasDraft || previousBackStackEntry != existing || !existing.batchTransfer().canReturn()) {
                Toast.makeText(context, "Keep your open draft. Use Copy and return to that chat to paste this result.", Toast.LENGTH_LONG).show()
                return
            }
            val transfer = existing.batchTransfer()
            if (popBackStack()) transfer.pending = draft
            return
        }
    }
    navigate(draft.route)
    currentBackStackEntry?.takeIf { it.destination.route == Route.CHAT_ROOM }?.batchTransfer()?.pending = draft
}

/** Wait until the owning composer has restored its mode, text and attachments. No send path lives here. */
@Composable
internal fun BatchDraftReceiver(entry: NavBackStackEntry, conversation: ChatViewModel, roomId: Int) {
    val transfer = remember(entry) { entry.batchTransfer() }
    SideEffect {
        transfer.roomId = roomId
        if (transfer.owner?.get() !== conversation) transfer.owner = WeakReference(conversation)
    }
    val request = transfer.pending ?: return
    val bridge: BatchBridgeViewModel = hiltViewModel()
    val features by bridge.features.collectAsStateWithLifecycle(initialValue = null)
    val loaded by conversation.isLoaded.collectAsStateWithLifecycle()
    val startup by conversation.startupSelection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val studio = if (request.image) StudioPreferences.observe() else null
    val ready = studio?.isLoaded != false && features != null && (request.roomId != 0 || startup.ready && !startup.updating)
    LaunchedEffect(request, loaded, ready, roomId) {
        if (!loaded || !ready || transfer.pending !== request) return@LaunchedEffect
        val room = conversation.chatRoom.value
        val modeMatches = request.roomId > 0 || conversation.freshStartupDestination && startup.mode == request.mode && !startup.privacySelected
        val unsupported = !modeMatches || room.id != request.roomId || !room.acceptsBatchDraft() || PrivacyModeStore.active()
        val reason = when {
            request.image && studio?.imageEnabled != true -> "Enable Image Studio to use this prompt."
            unsupported || conversation.chatToolConfig.value.github != null || conversation.roomLoadError.value != null -> "This conversation cannot accept the result. Choose a regular chat."
            features?.openRouterBatchProcessing != true || request.research && features?.batchResearchEnabled() != true -> "Enable Research Mode and Batch Mode to continue."
            conversation.question.text.isNotEmpty() || conversation.selectedAttachments.value.isNotEmpty() -> "Your existing draft was kept. Clear it before importing a result."
            conversation.sendPreparation.value.isNotEmpty() || conversation.loadingStates.value.any { it != ChatViewModel.LoadingState.Idle } -> "Wait for this chat to finish before importing a result."
            else -> null
        }
        transfer.pending = null
        if (reason == null) {
            request.researchSelection(conversation.chatToolConfig.value.research, features?.ultraIntelligenceEnabled == true)?.let(conversation::setConversationResearch)
            conversation.question.edit { append(request.prompt()) }
        }
        Toast.makeText(context, reason ?: "Draft ready. Review it before sending.", Toast.LENGTH_LONG).show()
    }
}
