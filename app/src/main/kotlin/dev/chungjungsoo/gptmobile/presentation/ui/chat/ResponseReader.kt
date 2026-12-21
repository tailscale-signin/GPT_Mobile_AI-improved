package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownFrame
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownPaging
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ResponseReader(
    text: String,
    page: Int,
    onPage: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val paged = LocalReadingComfort.current.pagedReader
    val frames by produceState<List<CombinedMarkdownFrame>>(emptyList(), text, paged) {
        value = withContext(Dispatchers.Default) {
            CombinedMarkdownPaging.frames(text, if (paged) 2400 else 9600).toList()
        }
    }
    val index = page.coerceIn(0, frames.lastIndex.coerceAtLeast(0))
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Reader", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
            }
            val visible = if (paged) frames.getOrNull(index)?.let(::listOf).orEmpty() else frames
            key(if (paged) index else 0) {
                SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                        itemsIndexed(visible, key = { _, frame -> frame.start }) { _, frame ->
                            val body = frame.openingFence + frame.tableHeader + text.substring(frame.start, frame.end) + frame.closingFence
                            ChatMarkdown(body, contentIdentity = frame.start, animateStreaming = false)
                        }
                    }
                }
            }
            if (paged && frames.size > 1) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(enabled = index > 0, onClick = { onPage(index - 1) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Previous") }
                    Text("${index + 1} / ${frames.size}", style = MaterialTheme.typography.labelLarge)
                    TextButton(enabled = index < frames.lastIndex, onClick = { onPage(index + 1) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Next") }
                }
            }
        }
    }
}
