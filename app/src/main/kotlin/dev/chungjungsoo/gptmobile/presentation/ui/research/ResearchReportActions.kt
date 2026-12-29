package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ResearchReportActions(val open: () -> Unit, val continueResearch: () -> Unit)

/** Scope both the pending read and dialog to the selected turn, attempt or transcript revision. */
@Composable
internal fun researchReportActions(
    identity: String,
    allowDownloads: Boolean,
    onContinue: (SavedResearchReport) -> Unit,
    onNewResearch: ((SavedResearchReport) -> Unit)? = null,
    onLibrary: (() -> Unit)? = null,
    load: suspend () -> SavedResearchReport?
): ResearchReportActions = key(identity) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selected by remember { mutableStateOf<SavedResearchReport?>(null) }
    var loading by remember { mutableStateOf(false) }
    fun resolve(continueNow: Boolean) {
        if (loading) return
        loading = true
        scope.launch {
            val report = try {
                withContext(Dispatchers.IO) { load()?.takeIf { it.receipt.matchesRevision(it.text) } }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            } finally {
                loading = false
            }
            when {
                report == null -> Toast.makeText(context, "This report revision is unavailable. Check the saved sources.", Toast.LENGTH_LONG).show()
                continueNow -> onContinue(report)
                else -> selected = report
            }
        }
    }
    selected?.let { report ->
        ResearchReportDialog(
            report,
            allowDownloads = allowDownloads,
            onDismiss = { selected = null },
            onRecheck = {
                selected = null
                onContinue(it)
            },
            onNewQuestion = onNewResearch?.let { action ->
                { item ->
                    selected = null
                    action(item)
                }
            },
            onLibrary = onLibrary?.let { action ->
                {
                    selected = null
                    action()
                }
            }
        )
    }
    ResearchReportActions({ resolve(false) }, { resolve(true) })
}

/** Legacy turns must not borrow the newest report or evidence from a sibling profile. */
internal fun transcriptResearchReport(
    owner: MessageV2,
    receipt: ResearchDeliveryReceipt,
    sessions: List<ResearchSession>
): SavedResearchReport? {
    val text = owner.effectiveContent()
    if (text.isBlank() || !receipt.matchesRevision(text)) return null
    val session = sessions.singleOrNull { it.runId == owner.effectiveRunId() && it.chatId == owner.chatId } ?: return null
    val snapshot = session.snapshot
    if (snapshot.taskChatId != 0 && snapshot.taskChatId != owner.chatId) return null
    if (!snapshot.sources.map { it.id }.containsAll(receipt.sourceIds)) return null
    return SavedResearchReport(
        question = snapshot.task,
        rootWorkId = snapshot.rootWorkId.ifBlank { session.turnId },
        chatId = owner.chatId,
        runId = session.runId,
        revision = if (owner.hasHistoricalRevisionSelected()) owner.activeRevisionIndex + 1L else owner.revisions.size + 1L,
        snapshot = snapshot,
        text = text,
        receipt = receipt,
        messageId = owner.id,
        savedAtMillis = snapshot.updatedAt,
        complete = snapshot.complete && receipt.accepted
    )
}
