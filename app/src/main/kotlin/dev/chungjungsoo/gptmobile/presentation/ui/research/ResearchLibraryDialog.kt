package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.research.ResearchLibraryIndex
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchReportSummary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.glassWindowBackdrop
import dev.chungjungsoo.gptmobile.presentation.common.overlayWindowContainerColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ResearchLibraryDialog(
    onDismiss: () -> Unit,
    onContinue: (SavedResearchReport) -> Unit,
    onNewResearch: () -> Unit = {}
) {
    val context = LocalContext.current.applicationContext
    val library = remember(context) { ResearchReportLibrary(context) }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var topic by rememberSaveable { mutableStateOf<String?>(null) }
    var index by remember { mutableStateOf<ResearchLibraryIndex?>(null) }
    var report by remember { mutableStateOf<SavedResearchReport?>(null) }
    var moving by remember { mutableStateOf<ResearchReportSummary?>(null) }
    var removing by remember { mutableStateOf<ResearchReportSummary?>(null) }
    var creating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "The library couldn’t complete that action. Check device storage and try again."
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(library) {
        library.revisions.collect {
            try {
                index = library.index()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                index = null
                failure = "Your library couldn’t be opened. Return to Research and try again."
            }
        }
    }
    val rows = remember(index, query, topic) { index?.matching(query, topic).orEmpty() }
    FadingDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().glassWindowBackdrop().testTag("research-library"),
            containerColor = overlayWindowContainerColor(),
            topBar = {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Research") }
                    Text("Library", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = {
                        onDismiss()
                        onNewResearch()
                    }) { Text("New research") }
                }
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(256) },
                        label = { Text("Find research or topics") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("research-library-search")
                    )
                }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(selected = topic == null, onClick = { topic = null }, label = { Text("All") }) }
                        items(index?.topics.orEmpty(), key = { it }) { value ->
                            FilterChip(selected = topic == value, onClick = { topic = value }, label = { Text(value, maxLines = 1) })
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (rows.size == 1) "1 report" else "${rows.size} reports", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { creating = true }, enabled = !busy && index != null) { Text("New topic") }
                    }
                    if (busy || index == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (rows.isEmpty() && index != null) {
                    item {
                        Text(
                            if (query.isNotBlank() || topic != null) "No reports match this view." else "Completed and partial reports appear here. Temporary and private chats stay out of the library.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(rows, key = { it.id }) { row ->
                    ResearchLibraryRow(
                        row,
                        enabled = !busy,
                        onOpen = {
                            perform {
                                report = library.open(row.id)
                                if (report == null) failure = "This report has been removed."
                            }
                        },
                        onMove = { moving = row },
                        onRemove = { removing = row }
                    )
                }
            }
        }
    }
    report?.let { current ->
        ResearchReportDialog(
            report = current,
            onDismiss = { report = null },
            onContinue = {
                report = null
                onDismiss()
                onContinue(current)
            }
        )
    }
    if (creating) {
        NewResearchTopicDialog(
            onDismiss = { creating = false },
            onCreate = { name ->
                creating = false
                val owner = moving
                moving = null
                perform {
                    val created = library.createTopic(name)
                    if (owner != null) library.move(owner.id, created)
                    query = ""
                    topic = created
                }
            }
        )
    } else {
        moving?.let { row ->
            FadingAlertDialog(
                onDismissRequest = { moving = null },
                title = { Text("Move to topic") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(index?.topics.orEmpty(), key = { it }) { destination ->
                            TextButton(
                                onClick = {
                                    moving = null
                                    perform {
                                        library.move(row.id, destination)
                                        topic = destination
                                        query = ""
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (row.topic == destination) "$destination (current)" else destination) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { creating = true }) { Text("New topic") } },
                dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } }
            )
        }
    }
    removing?.let { row ->
        FadingAlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove version ${row.revision}?") },
            text = { Text("Remove “${row.question}” from the library? Other versions and chat messages stay available.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    perform { library.remove(row.id) }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }
        )
    }
    failure?.let { explanation ->
        FadingAlertDialog(
            onDismissRequest = { failure = null },
            title = { Text("Library unavailable") },
            text = { Text(explanation) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text("Close") } }
        )
    }
}

@Composable
private fun ResearchLibraryRow(
    row: ResearchReportSummary,
    enabled: Boolean,
    onOpen: () -> Unit,
    onMove: () -> Unit,
    onRemove: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable(enabled = enabled, onClick = onOpen).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Rounded.Description, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.question, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val state = if (row.complete) "Complete" else "Partial"
                val unread = if (row.unread) "New · " else ""
                Text(
                    "$unread$state · ${row.readable} of ${row.target} sources",
                    color = if (row.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text("${row.topic} · v${row.revision}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column {
            IconButton(onClick = { expanded = true }, enabled = enabled) { Icon(Icons.Rounded.MoreVert, "Options for ${row.question}") }
            FadingDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("Move to topic") }, onClick = {
                    expanded = false
                    onMove()
                })
                DropdownMenuItem(text = { Text("Remove version") }, onClick = {
                    expanded = false
                    onRemove()
                })
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun NewResearchTopicDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    FadingAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New topic") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(64).filterNot(Char::isISOControl) },
                label = { Text("Topic name") },
                singleLine = true,
                isError = name.trim().equals("All", ignoreCase = true)
            )
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank() && !name.trim().equals("All", true)) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
