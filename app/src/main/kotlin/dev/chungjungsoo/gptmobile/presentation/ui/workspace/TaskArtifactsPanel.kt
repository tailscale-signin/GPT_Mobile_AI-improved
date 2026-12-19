package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Date

@Composable
internal fun TaskArtifactsPanel(chatId: Int?, model: WorkspaceViewModel, onChat: (Int) -> Unit) {
    val page by model.artifactPage.collectAsStateWithLifecycle()
    val catalog = page.catalog
    var selectedTask by rememberSaveable(chatId, page.pageNumber) { mutableStateOf<Int?>(null) }
    LaunchedEffect(chatId) { model.loadArtifacts() }
    val scoped = catalog.references.filter { it.chatId == chatId }
    val tasks = scoped.mapNotNull { it.taskMessageId }.distinct().sortedDescending()
    val visible = scoped.filter { selectedTask == null || (it.taskMessageId ?: 0) == selectedTask }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Task artifacts", style = MaterialTheme.typography.titleLarge)
            Text("Files, response documents, research sources, checks and saved work stay linked to their original conversation and task.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { model.loadArtifacts() }) { Text("Refresh saved references") }
            Text("Page ${page.pageNumber} · Task filters apply to this page. Research entries open their original saved findings and sources.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = model::previousArtifactPage, enabled = !page.loading && page.hasPrevious) { Text("Newer page") }
                TextButton(onClick = model::nextArtifactPage, enabled = !page.loading && page.next != null) { Text("Older page") }
            }
            if (page.loading) Text("Loading saved references…")
            page.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selectedTask == null, { selectedTask = null }, label = { Text("All tasks") }) }
                items(tasks, key = { it }) { task -> FilterChip(selectedTask == task, { selectedTask = task }, label = { Text("Task #$task") }) }
                if (scoped.any { it.taskMessageId == null }) {
                    item { FilterChip(selectedTask == 0, { selectedTask = 0 }, label = { Text("Unassigned references") }) }
                }
            }
        }
        if (!catalog.complete) {
            item {
                Text("Some attachment details exceed this metadata page. Open the original task to inspect those files.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (visible.isEmpty() && !page.loading && page.error == null) {
            item {
                Text(if (chatId == null) "Choose a conversation to inspect its artifacts." else "No retained artifact references are available for this selection.")
            }
        }
        items(visible, key = { it.id }) { reference ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(reference.title, style = MaterialTheme.typography.titleMedium)
                    Text(reference.kind + (reference.taskMessageId?.let { " · Task #$it" } ?: " · No task attribution"), style = MaterialTheme.typography.labelMedium)
                    if (reference.updatedAt > 0) Text(Date(reference.updatedAt).toString(), style = MaterialTheme.typography.bodySmall)
                    if (reference.detail.isNotBlank()) Text(reference.detail, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { model.openArtifact(reference, onChat) }) { Text("Open original task") }
                }
            }
        }
        item { Text("App-wide benchmark exports remain in Debug & statistics unless they have an explicit task owner.", style = MaterialTheme.typography.bodySmall) }
    }
}
