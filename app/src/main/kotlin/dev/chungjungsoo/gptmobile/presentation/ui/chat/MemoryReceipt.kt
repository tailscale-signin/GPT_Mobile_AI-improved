package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.rag.RecalledFactRef
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import dev.chungjungsoo.gptmobile.presentation.common.LocalMemoryNavigation
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class MemoryReceiptViewModel @Inject constructor(internal val workspace: WorkspaceRepository) : ViewModel()

@Composable
internal fun MemoryReceipt(chat: Int?, references: List<RecalledFactRef>) {
    val items = remember(references) {
        references.groupBy { Triple(it.id, it.revision, it.destination) }.values.map { group -> group.firstOrNull { it.sent } ?: group.first() }
    }
    var open by remember(chat, items) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Memory · ${items.size}  ›") }
    if (!open) return
    val nav = LocalMemoryNavigation.current
    val workspace = hiltViewModel<MemoryReceiptViewModel>().workspace
    val scope = rememberCoroutineScope()
    var muted by remember { mutableStateOf(emptySet<String>()) }
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    suspend fun update(action: suspend (Int) -> Unit) {
        val id = chat?.takeIf { it > 0 } ?: return
        busy = true
        error = false
        try {
            action(id)
            muted = workspace.exclusions(id).facts
            pending = workspace.pendingMemorySkips(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(chat) { update { } }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Memory for this reply") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (error) Text("Unable to update this chat’s memory controls.", color = MaterialTheme.colorScheme.error)
                items.forEach { ref ->
                    Text(ref.reason.ifBlank { ref.label }, style = MaterialTheme.typography.titleSmall)
                    Text(
                        listOf(if (ref.sent) "Sent" else "Prepared", ref.destination.ifBlank { "Destination unknown" }, "v${ref.revision}").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(ref.id, style = MaterialTheme.typography.labelSmall)
                    if (chat != null && chat > 0) {
                        Row {
                            TextButton(
                                enabled = !busy && ref.id !in pending && ref.id !in muted,
                                onClick = { scope.launch { update { workspace.skipMemoryOnce(it, ref.id) } } }
                            ) { Text(if (ref.id in pending) "Skipping next" else "Skip once") }
                            TextButton(
                                enabled = !busy,
                                onClick = { scope.launch { update { workspace.muteMemory(it, ref.id, ref.id !in muted) } } }
                            ) { Text(if (ref.id in muted) "Unmute" else "Mute here") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = {
                open = false
                nav.library()
            }) { Text("Manage memory") }
        }
    )
}
