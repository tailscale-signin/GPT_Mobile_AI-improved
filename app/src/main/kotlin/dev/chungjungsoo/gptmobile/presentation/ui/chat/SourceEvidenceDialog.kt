package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalWebRefinement = compositionLocalOf<((linksOnly: Boolean, widerDates: Boolean, avoid: List<String>) -> Unit)?> { null }
internal val LocalSourcePins = compositionLocalOf<SourcePins?> { null }

internal class SourcePins {
    val pages = mutableStateMapOf<String, ReviewedSource>()
}

/** Pins are deliberately scoped to this open conversation, never written to a saved-state bundle. */
@Composable
internal fun rememberSourcePins(chatViewModel: ChatViewModel): SourcePins? {
    val room by chatViewModel.chatRoom.collectAsStateWithLifecycle()
    return remember(chatViewModel, room.id, room.ephemeralCharts()) {
        if (room.id <= 0 || room.ephemeralCharts()) null else SourcePins()
    }
}

@Composable
internal fun SourceEvidenceDialog(input: SourceReviewInput, onBack: () -> Unit, onDone: () -> Unit) {
    val review by produceState<SourceReview?>(null, input) {
        value = withContext(Dispatchers.Default) { input.collectReview() }
    }
    FadingDialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.safeDrawingPadding().imePadding().padding(12.dp).widthIn(max = 700.dp)
                .fillMaxWidth().fillMaxHeight(0.92f).testTag("source-evidence-dialog"),
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Evidence review", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onBack) { Text("Back") }
                }
                val loaded = review
                if (loaded == null) {
                    CircularProgressIndicator()
                } else {
                    SourceReviewList(loaded, onDone)
                }
            }
        }
    }
}

@Composable
private fun SourceReviewList(review: SourceReview, onDone: () -> Unit) {
    val ephemeral = LocalPrivateChat.current || LocalEphemeralCharts.current
    val pins = LocalSourcePins.current?.takeUnless { ephemeral }
    val draft = LocalChartQuestion.current
    val refine = LocalWebRefinement.current
    val engines = remember(review) { review.records.flatMap { it.engines }.distinct() }
    var comparing by remember(review) { mutableStateOf<List<ReviewedSource>>(emptyList()) }
    var topic by remember(review) { mutableStateOf("") }
    var expanded by remember(review) { mutableStateOf<String?>(null) }
    val canDraft = !ephemeral && draft != null && refine != null

    fun prepare(text: String, linksOnly: Boolean = false, wider: Boolean = false, avoid: List<String> = emptyList()) {
        if (!canDraft) return
        refine?.invoke(linksOnly, wider, avoid)
        draft?.invoke(text)
        onDone()
    }
    LazyColumn(Modifier.testTag("source-review-list"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(review.runs) { run ->
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(run.label, style = MaterialTheme.typography.titleSmall)
                    Text("Found ${run.found ?: "—"}   ·   Filtered ${run.filtered ?: "—"}")
                    Text("Opened ${run.opened}   ·   Sent ${run.sent ?: "—"}   ·   Cited ${run.cited}")
                    if (run.limited) Note("Some source data exceeded the review limit. Counts and export may be incomplete.")
                }
            }
        }
        item {
            Note("Found and filtered count search hits. Opened counts distinct pages. Sent counts verified deliveries by URL. Cited counts references in the displayed answer. A dash means no record.")
        }
        val comparison = when {
            comparing.size == 2 -> SourceDifference(comparing[0], comparing[1], "")
            comparing.isEmpty() -> review.difference
            else -> null
        }
        if (comparison != null) {
            item {
                Text(if (comparing.isEmpty()) "Possible disagreement" else "Selected passages", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(comparison.left, comparison.right).forEach { entry ->
                        Column(Modifier.weight(1f)) {
                            Text(entry.publisher, style = MaterialTheme.typography.titleSmall)
                            Note(entry.published ?: "Undated")
                            SelectionContainer { Text(entry.passage.take(500), style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                if (canDraft && comparison.topic.isNotBlank()) {
                    TextButton(onClick = {
                        prepare("Check only the differing reports about “${comparison.topic}”. Do dates, definitions or units explain the difference? Cite the evidence.")
                    }) { Text("Draft a check of this difference") }
                }
            }
        }
        if (comparing.isNotEmpty()) {
            item {
                TextButton(onClick = { comparing = emptyList() }) {
                    Text(if (comparing.size == 1) "Choose a second passage below · Clear" else "Clear comparison")
                }
            }
        }
        if (canDraft) {
            item {
                OutlinedTextField(
                    value = topic,
                    onValueChange = { topic = it.take(400) },
                    modifier = Modifier.fillMaxWidth().testTag("source-review-gap"),
                    label = { Text("Missing evidence") },
                    placeholder = { Text("Enter just the unanswered part") },
                    singleLine = true
                )
                val question = "Search only for this missing evidence and cite it. ${topic.trim()}"
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { prepare(question) }, enabled = topic.isNotBlank()) { Text("Retry topic") }
                    TextButton(onClick = { prepare(question, wider = true) }, enabled = topic.isNotBlank()) { Text("All dates") }
                    if (engines.isNotEmpty()) {
                        TextButton(onClick = { prepare(question, avoid = engines) }, enabled = topic.isNotBlank()) { Text("Other engines") }
                    }
                }
                Note("Actions add a draft for your review before sending. Other engines skips the listed providers.")
            }
        }
        if (pins != null && pins.pages.isNotEmpty()) {
            item {
                Text("Pinned in this chat", style = MaterialTheme.typography.titleMedium)
                pins.pages.values.toList().forEach { source ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(source.url, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { pins.pages.remove(source.id) }) { Text("Unpin") }
                    }
                }
                if (canDraft) {
                    TextButton(onClick = {
                        prepare(
                            "Read only these pages again and summarize changes since the previous capture.\n" +
                                pins.pages.values.joinToString("\n") { it.url },
                            linksOnly = true
                        )
                    }) { Text("Draft refresh of pinned pages") }
                }
            }
        }
        if (!ephemeral && review.records.isNotEmpty()) item { SourceExportActions(review) }
        item {
            HorizontalDivider()
            Text("Publisher groups · ${review.groups.size}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
            Note("Shared domains, canonical links and attributed originals suggest related sources. They cannot establish independence. Select a group to inspect its records.")
        }
        items(review.groups.entries.toList(), key = { it.key }) { (name, records) ->
            Column {
                val changes = if (pins == null) {
                    false
                } else {
                    records.any { source ->
                        pins.pages[source.id]?.let { passageChanges(it, source) }?.let { it.added.isNotEmpty() || it.removed.isNotEmpty() } == true
                    }
                }
                TextButton(onClick = { expanded = if (expanded == name) null else name }, modifier = Modifier.fillMaxWidth()) {
                    Text(name, Modifier.weight(1f))
                    Text((if (changes) "Changed · " else "") + "${records.size}  " + if (expanded == name) "−" else "+")
                }
                if (expanded == name) {
                    records.forEach { source ->
                        val selected = source in comparing
                        SourceInspector(source, pins, selected, onCompare = {
                            comparing = if (selected) comparing - source else (comparing + source).takeLast(2)
                        })
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SourceInspector(source: ReviewedSource, pins: SourcePins?, comparing: Boolean, onCompare: () -> Unit) {
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    val error = stringResource(R.string.chat_sources_link_error)
    val baseline = pins?.pages?.get(source.id)
    val changes = remember(baseline, source) { baseline?.let { passageChanges(it, source) } }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(source.title.ifBlank { source.publisher.ifBlank { "Unavailable source" } }, style = MaterialTheme.typography.titleSmall)
        Note("${source.publisher} · ${source.published ?: "Undated"}")
        Note("ID ${source.id} · ${source.groupReason.ifBlank { "Site domain" }}")
        if (source.timestamp.isNotEmpty()) Note("Retrieved ${source.timestamp}")
        if (source.providers.isNotEmpty()) Note("Providers · ${source.providers}")
        if (source.url.isNotEmpty()) SelectionContainer { Note(source.url) }
        source.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (source.passage.isNotBlank()) {
            val kind = when {
                source.exactSpan -> "Matched request excerpt"
                source.opened -> "Retained page excerpt"
                else -> "Search preview"
            }
            Note(kind + (if (source.cited) " · Cited" else "") + (if (source.sent) " · Sent" else ""))
            SelectionContainer { Text(source.passage, style = MaterialTheme.typography.bodyMedium) }
        }
        if (changes != null) {
            Text("Changes in retained excerpts", style = MaterialTheme.typography.titleSmall)
            if (changes.added.isEmpty() && changes.removed.isEmpty()) Note("No sentence changes detected.")
            changes.removed.forEach { Note("Before · $it") }
            changes.added.forEach { Note("Now · $it") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (source.url.isNotEmpty()) {
                TextButton(onClick = {
                    runCatching { handler.openUri(source.inspectionUrl) }.onFailure { Toast.makeText(context, error, Toast.LENGTH_SHORT).show() }
                }) { Text(source.page?.let { "Open page $it" } ?: "Open original") }
            }
            if (pins != null && source.opened && source.passage.isNotBlank()) {
                FilterChip(
                    selected = baseline != null,
                    enabled = baseline != null || pins.pages.size < 8,
                    onClick = { if (baseline == null) pins.pages[source.id] = source else pins.pages.remove(source.id) },
                    label = { Text(if (baseline == null) "Pin" else "Pinned") }
                )
                if (changes != null) TextButton(onClick = { pins.pages[source.id] = source }) { Text("Update baseline") }
            }
            if (source.passage.isNotBlank()) FilterChip(selected = comparing, onClick = onCompare, label = { Text("Compare") })
        }
    }
}

@Composable
private fun SourceExportActions(review: SourceReview) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun save(uri: android.net.Uri?, render: () -> String) {
        if (uri == null || busy) return
        busy = true
        scope.launch {
            val success = try {
                withContext(Dispatchers.IO) {
                    val stream = requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(render()) }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                busy = false
            }
            Toast.makeText(context, if (success) "Source records saved" else "Unable to save source records", Toast.LENGTH_SHORT).show()
        }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { save(it) { review.export(false) } }
    val markdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { save(it) { review.export(true) } }
    val project = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { save(it) { review.projectJson() } }
    Column {
        Text("Save source records", style = MaterialTheme.typography.titleMedium)
        Note("Includes original links, short excerpts and access issues.")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { csv.launch("sources.csv") }, enabled = !busy) { Text("CSV") }
            TextButton(onClick = { markdown.launch("sources.md") }, enabled = !busy) { Text("Markdown") }
            TextButton(onClick = { project.launch("research-project.json") }, enabled = !busy) { Text("Project JSON") }
        }
    }
}
