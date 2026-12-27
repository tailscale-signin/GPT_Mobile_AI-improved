package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException

/** A removed or inaccessible revision leaves the normal targeted transcript visible. */
@Composable
internal fun ResearchNotificationReport(reportId: String, messageId: Int, room: ChatRoomV2, conversation: ChatViewModel) {
    val loaded by conversation.isLoaded.collectAsStateWithLifecycle()
    if (!loaded || messageId <= 0 || room.id <= 0 || room.isTemporary || room.privacyModeEnabled || room.privacyModeLocked || PrivacyModeStore.active()) return
    var dismissed by rememberSaveable(reportId) { mutableStateOf(false) }
    if (dismissed) return
    val context = LocalContext.current
    var report by remember(reportId, room.id, messageId) { mutableStateOf<SavedResearchReport?>(null) }
    LaunchedEffect(reportId, room.id, messageId) {
        val selected = try {
            ResearchReportLibrary(context.applicationContext).open(reportId, room.id, messageId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (selected == null || selected.id != reportId || !selected.receipt.matchesRevision(selected.text)) {
            dismissed = true
            Toast.makeText(context, "This saved revision is unavailable. Opening its conversation.", Toast.LENGTH_LONG).show()
        } else {
            report = selected
        }
    }
    report?.let { item ->
        ResearchReportDialog(
            report = item,
            onDismiss = { dismissed = true },
            onRecheck = {
                dismissed = true
                conversation.continueSavedResearch(it)
            },
            onNewQuestion = {
                dismissed = true
                conversation.startNewResearchQuestion(it)
            }
        )
    }
}
