package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.queue.FollowUpInbox
import dev.chungjungsoo.gptmobile.data.queue.FollowUpPhase
import dev.chungjungsoo.gptmobile.data.queue.FollowUpProgress
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.queue.QueueManagementPolicy
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.GatewayQueueUi
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.delay

/** Only local, unclaimed prompts are actionable. Stable keys keep moves and edits bound to prompt identity. */
@Composable
internal fun QueueManagement(
    prompts: List<PendingPrompt>,
    progress: Map<String, FollowUpProgress>,
    receiptFor: (PendingPrompt) -> GitHubDecisionBubbleData?,
    onEdit: (PendingPrompt, String) -> Unit,
    onRemove: (String) -> Unit,
    onMove: (String, String) -> Unit,
    onPause: (String, Boolean) -> Unit,
    onDelete: (List<String>) -> Unit,
    onMoveToEdge: (String, Boolean) -> Unit,
    onSetPaused: (List<String>, Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (prompts.isEmpty()) return
    val chatId = prompts.first().chatId
    val listState = rememberLazyListState()
    var selection by remember(chatId) { mutableStateOf<Set<String>?>(null) }
    var deleting by remember(chatId) { mutableStateOf<List<String>?>(null) }
    var editing by remember(chatId) { mutableStateOf<PendingPrompt?>(null) }
    var moved by remember(chatId) { mutableStateOf<Pair<String, Int>?>(null) }

    // A keyed LazyColumn follows the old first item through a swap. Keep its new neighbour visible too.
    LaunchedEffect(prompts) {
        val (id, oldIndex) = moved ?: return@LaunchedEffect
        moved = null
        val index = prompts.indexOfFirst { it.id == id }
        if (index >= 0 && index != oldIndex) {
            val start = listState.firstVisibleItemIndex
            val end = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: start
            if (index !in start..end) {
                listState.animateScrollToItem(index)
            } else if (oldIndex == start - 1 && index == start) {
                listState.scrollToItem(oldIndex)
            }
        }
    }

    // Refresh the labels and lock actions at the actual deadline without recomposing at frame rate.
    val deadlines = remember(prompts, progress) { prompts.mapNotNull { progress[it.id]?.deadlineMs } }
    var now by remember(deadlines) { mutableLongStateOf(System.nanoTime() / 1_000_000L) }
    LaunchedEffect(deadlines) {
        while (true) {
            val wait = deadlines.filter { it > now }.minOfOrNull { (it - now - 1L) % 1000L + 1L } ?: break
            delay(wait)
            now = System.nanoTime() / 1_000_000L
        }
    }

    fun canChange(row: PendingPrompt): Boolean {
        val state = progress[row.id]
        return row.userMessageId == null && state?.phase != FollowUpPhase.MERGING && (state?.deadlineMs ?: Long.MAX_VALUE) > now
    }

    // Decode attachment and routing metadata once per visible row, including its neighbours.
    val actions = remember(prompts, progress) {
        prompts.map { row -> lazy(LazyThreadSafetyMode.NONE) { QueueManagementPolicy.actions(row) } }
    }
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth().heightIn(max = 360.dp), shape = RoundedCornerShape(22.dp), color = colors.surfaceContainer) {
        Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val checked = selection
                if (checked == null) {
                    Text(
                        stringResource(R.string.pending_queue_title, prompts.size),
                        modifier = Modifier.weight(1f).padding(start = 10.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall
                    )
                    TextButton(onClick = { selection = emptySet() }) { Text(stringResource(R.string.pending_queue_select)) }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.pending_queue_answer))
                    }
                } else {
                    val available = prompts.filter { canChange(it) }
                    val selected = available.filter { it.id in checked }
                    val ids = selected.map { it.id }
                    val allLabel = stringResource(R.string.pending_queue_select_all)
                    Checkbox(
                        checked = selected.isNotEmpty() && selected.size == available.size,
                        onCheckedChange = { all -> selection = if (all) available.map { it.id }.toSet() else emptySet() },
                        modifier = Modifier.semantics { contentDescription = allLabel },
                        enabled = available.isNotEmpty()
                    )
                    Text(stringResource(R.string.pending_queue_selected, ids.size), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    IconButton(enabled = selected.any { !it.paused }, onClick = { onSetPaused(ids, true) }) {
                        Icon(Icons.Rounded.Pause, stringResource(R.string.queue_pause))
                    }
                    IconButton(enabled = selected.any { it.paused }, onClick = { onSetPaused(ids, false) }) {
                        Icon(Icons.Rounded.PlayArrow, stringResource(R.string.queue_resume))
                    }
                    IconButton(enabled = ids.isNotEmpty(), onClick = { deleting = ids }) {
                        Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.queue_remove))
                    }
                    IconButton(onClick = { selection = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.done)) }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false).testTag("pending_queue"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(prompts, key = { _, prompt -> prompt.id }) { index, prompt ->
                    val receipt = receiptFor(prompt)
                    val active = canChange(prompt)
                    val state = progress[prompt.id]
                    val canEdit = active && receipt == null && actions[index].value.canEdit
                    val movable = active && actions[index].value.canMove
                    val earlier = prompts.getOrNull(index - 1)
                    val later = prompts.getOrNull(index + 1)
                    val up = movable && earlier != null && canChange(earlier) && actions[index - 1].value.canMove
                    val down = movable && later != null && canChange(later) && actions[index + 1].value.canMove
                    val checked = selection
                    val selected = active && checked?.contains(prompt.id) == true
                    val rowClick = when {
                        checked != null -> Modifier.toggleable(value = selected, enabled = active, role = Role.Checkbox) {
                            selection = if (it) checked + prompt.id else checked - prompt.id
                        }
                        canEdit -> Modifier.clickable(onClickLabel = stringResource(R.string.pending_queue_edit)) { editing = prompt }
                        else -> Modifier
                    }
                    Surface(
                        modifier = Modifier.animateItem().fillMaxWidth(),
                        color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                modifier = Modifier.weight(1f).then(rowClick).heightIn(min = 52.dp).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (checked != null) {
                                    Checkbox(checked = selected, enabled = active, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                                } else {
                                    Surface(
                                        shape = CircleShape,
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        color = if (index == 0) colors.primaryContainer else colors.surfaceContainerHighest
                                    ) {
                                        Text((index + 1).toString(), Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                QueuedPromptBubble(prompt, actions[index].value.payload, state, receipt, now)
                            }
                            if (checked == null && active) {
                                if (movable && prompts.size > 1) {
                                    IconButton(enabled = up, onClick = {
                                        earlier?.let {
                                            moved = prompt.id to index
                                            onMove(it.id, prompt.id)
                                        }
                                    }) {
                                        Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.pending_queue_earlier, index + 1))
                                    }
                                    IconButton(enabled = down, onClick = {
                                        later?.let {
                                            moved = prompt.id to index
                                            onMove(prompt.id, it.id)
                                        }
                                    }) {
                                        Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.pending_queue_later, index + 1))
                                    }
                                }
                                QueueOptions(
                                    number = index + 1,
                                    paused = prompt.paused,
                                    canEdit = canEdit,
                                    canMoveUp = up,
                                    canMoveDown = down,
                                    onEdit = { editing = prompt },
                                    onPause = { onPause(prompt.id, !prompt.paused) },
                                    onMoveToEdge = { first ->
                                        moved = prompt.id to index
                                        onMoveToEdge(prompt.id, first)
                                    },
                                    onRemove = { deleting = listOf(prompt.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { snapshot ->
        val index = prompts.indexOfFirst { it.id == snapshot.id }
        val current = prompts.getOrNull(index)
        val valid = current != null &&
            canChange(current) &&
            current.text == snapshot.text &&
            current.payload == snapshot.payload &&
            receiptFor(current) == null &&
            actions[index].value.canEdit
        EditQueuedPrompt(
            snapshot = snapshot,
            valid = valid,
            remaining = progress[snapshot.id]?.deadlineMs?.minus(now),
            onDismiss = { editing = null },
            onSave = { text ->
                onEdit(snapshot, text)
                editing = null
            }
        )
    }
    deleting?.let { ids ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (ids.size == 1) stringResource(R.string.pending_queue_remove_one) else stringResource(R.string.pending_queue_remove_many, ids.size)) },
            text = { Text(stringResource(R.string.pending_queue_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    if (selection == null) onRemove(ids.single()) else onDelete(ids)
                    deleting = null
                    selection = null
                }) { Text(stringResource(R.string.queue_remove), color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.queue_cancel)) } }
        )
    }
}

@Composable
private fun QueuedPromptBubble(prompt: PendingPrompt, details: PendingPromptPayload?, state: FollowUpProgress?, receipt: GitHubDecisionBubbleData?, now: Long) {
    val attachments = details?.attachments.orEmpty()
    val remaining = state?.deadlineMs?.minus(now)
    val status = when {
        state?.phase == FollowUpPhase.MERGING -> stringResource(R.string.pending_queue_added)
        remaining != null && remaining <= 0L -> stringResource(R.string.pending_queue_adding)
        remaining != null -> stringResource(R.string.pending_queue_countdown, (remaining + 999L) / 1000L)
        prompt.paused -> stringResource(R.string.pending_queue_paused)
        details?.gateway != null || details?.gatewayHandoff != null -> GatewayQueueUi.SAVED_LOCALLY
        else -> null
    }
    Column(Modifier.padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        if (receipt != null) {
            GitHubDecisionBubble(receipt)
        } else {
            if (prompt.text.isNotBlank() || attachments.isEmpty()) {
                Text(prompt.text.ifBlank { stringResource(R.string.queue_attachment) }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (attachments.isNotEmpty()) {
                Text(
                    attachments.joinToString(" · ") { it.resolvedDisplayName },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (remaining != null) {
            val initial = remember(state.deadlineMs) { remaining.coerceIn(0L, FollowUpInbox.GRACE_MS) }
            var running by remember(state.deadlineMs) { mutableStateOf(false) }
            LaunchedEffect(state.deadlineMs) { running = true }
            val fraction by animateFloatAsState(
                targetValue = if (running) 1f else 1f - initial.toFloat() / FollowUpInbox.GRACE_MS,
                animationSpec = tween(initial.toInt(), easing = LinearEasing),
                label = "Follow-up countdown"
            )
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun QueueOptions(
    number: Int,
    paused: Boolean,
    canEdit: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: () -> Unit,
    onPause: () -> Unit,
    onMoveToEdge: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.pending_queue_options, number)) }
        FadingDropdownMenu(open, onDismissRequest = { open = false }) {
            if (canEdit) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.queue_edit)) },
                    leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                    onClick = {
                        open = false
                        onEdit()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(if (paused) R.string.queue_resume else R.string.queue_pause)) },
                leadingIcon = { Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null) },
                onClick = {
                    open = false
                    onPause()
                }
            )
            if (canMoveUp) {
                DropdownMenuItem(text = { Text(stringResource(R.string.pending_queue_first)) }, onClick = {
                    open = false
                    onMoveToEdge(true)
                })
            }
            if (canMoveDown) {
                DropdownMenuItem(text = { Text(stringResource(R.string.pending_queue_last)) }, onClick = {
                    open = false
                    onMoveToEdge(false)
                })
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.queue_remove), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    onRemove()
                }
            )
        }
    }
}

@Composable
private fun EditQueuedPrompt(snapshot: PendingPrompt, valid: Boolean, remaining: Long?, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember(snapshot) { mutableStateOf(snapshot.text) }
    val attachments = remember(snapshot) { snapshot.details().attachments }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pending_queue_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().testTag("pending_queue_editor"),
                    label = { Text(stringResource(R.string.queue_prompt)) },
                    maxLines = 5
                )
                if (attachments.isNotEmpty()) {
                    Text(
                        stringResource(R.string.pending_queue_attached, attachments.joinToString(" · ") { it.resolvedDisplayName }),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (!valid) {
                    Text(stringResource(R.string.pending_queue_stale), style = MaterialTheme.typography.bodySmall)
                } else if (remaining != null) {
                    Text(stringResource(R.string.pending_queue_countdown, (remaining + 999L) / 1000L), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && (text.isNotBlank() || attachments.isNotEmpty()) && text != snapshot.text,
                onClick = { onSave(text) }
            ) { Text(stringResource(R.string.queue_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.queue_cancel)) } }
    )
}
