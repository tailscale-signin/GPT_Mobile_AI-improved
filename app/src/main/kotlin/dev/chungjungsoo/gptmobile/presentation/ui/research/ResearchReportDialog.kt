package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.ReportCheck
import dev.chungjungsoo.gptmobile.data.research.ReportReference
import dev.chungjungsoo.gptmobile.data.research.ResearchReportDocument
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.checkSummary
import dev.chungjungsoo.gptmobile.data.research.comparison
import dev.chungjungsoo.gptmobile.data.research.document
import dev.chungjungsoo.gptmobile.data.research.writePdf
import dev.chungjungsoo.gptmobile.data.research.writeWord
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchReportDialog(
    report: SavedResearchReport,
    onDismiss: () -> Unit,
    onContinue: (() -> Unit)? = null,
    allowDownloads: Boolean = true
) = key(report.id) {
    var document by remember { mutableStateOf<ResearchReportDocument?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(report.id) {
        try {
            document = withContext(Dispatchers.Default) { report.document() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    FadingDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("research_report"),
            topBar = {
                TopAppBar(
                    title = { Text("Research report") },
                    navigationIcon = { TextButton(onClick = onDismiss) { Text("Back") } }
                )
            }
        ) { padding ->
            val current = document
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                when {
                    failed -> Text("This report could not be verified. Reopen it from the original conversation.")
                    current == null -> CircularProgressIndicator()
                    else -> ReportBody(current, report.snapshot, allowDownloads && !PrivacyModeStore.active(), onContinue)
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ReportBody(document: ResearchReportDocument, snapshot: ResearchSnapshot, allowDownloads: Boolean, onContinue: (() -> Unit)?) {
    var tab by rememberSaveable { mutableStateOf("Report") }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    val references = remember(document) { document.sources.groupBy { it.id }.mapNotNull { it.value.singleOrNull() }.associateBy { it.id } }
    val source = references[sourceId]
    val reading = LocalReadingComfort.current
    val reportScroll = rememberLazyListState()
    val sourcesScroll = rememberLazyListState()
    val activityScroll = rememberLazyListState()
    val checksBySource = remember(document) { document.checks.groupBy { it.sourceId } }
    val recentTools = remember(snapshot) { snapshot.toolEvents.takeLast(40).asReversed() }
    val width = if (reading.limitLineWidth) Modifier.widthIn(max = 760.dp) else Modifier
    Column(width.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(document.status, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Report", "Sources", "Activity").forEach { label ->
                FilterChip(selected = label == tab, onClick = { tab = label }, label = { Text(label) })
            }
        }
        key(tab) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = when (tab) {
                    "Sources" -> sourcesScroll
                    "Activity" -> activityScroll
                    else -> reportScroll
                },
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (tab) {
                    "Sources" -> {
                        if (document.sources.isEmpty()) item { Text("No saved sources for this revision.") }
                        document.checkSummary()?.let { tally -> item { ComparisonCard(tally, emptySet()) {} } }
                        items(document.sources) { reference ->
                            Column {
                                ReferenceCard(reference, compact = false)
                                val checks = checksBySource[reference.id].orEmpty()
                                if (checks.isNotEmpty()) {
                                    TextButton(onClick = { sourceId = reference.id }) {
                                        Text("${checks.size} claims · ${checks.count { it.result == "Contradicted" }} contradicted")
                                    }
                                }
                            }
                        }
                    }
                    "Activity" -> {
                        item {
                            Text(snapshot.phase, style = MaterialTheme.typography.titleLarge)
                            Text("${snapshot.searches} searches · ${snapshot.engineResponses} responses · ${snapshot.engineFailures} failures")
                            Text("${document.checks.count { it.result != "Unchecked" }} claim checks · ${document.checks.count { it.independent }} independently reviewed")
                        }
                        items(document.limitations) { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (recentTools.isEmpty()) item { Text("No tool outcomes were retained for this revision.") }
                        items(recentTools) { event ->
                            val service = event.reader.ifBlank { event.engine }.ifBlank { "Research tool" }
                            Text("$service · ${event.outcome}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    else -> {
                        item { Text(document.title, style = MaterialTheme.typography.headlineSmall) }
                        items(document.limitations) { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(document.blocks) { block ->
                            when (block) {
                                is ReportBlock.Paragraph -> ReportText(block, references.keys) { sourceId = it }
                                is ReportBlock.Table -> ComparisonCard(block, references.keys) { sourceId = it }
                            }
                        }
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (allowDownloads) ReportDownloads(document)
            if (onContinue != null) {
                OutlinedButton(onClick = onContinue, modifier = Modifier.testTag("research_report_continue")) {
                    Text("Continue research")
                }
            }
        }
    }
    if (source != null) {
        FadingDialog(onDismissRequest = { sourceId = null }) {
            androidx.compose.material3.Surface(shape = MaterialTheme.shapes.large) {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item { TextButton(onClick = { sourceId = null }) { Text("Back to report") } }
                    item { ReferenceCard(source, compact = true) }
                    items(document.checks.filter { it.sourceId == source.id }) { CheckCard(it, null) }
                }
            }
        }
    }
}

@Composable
private fun CheckCard(check: ReportCheck, onSource: (() -> Unit)?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val status = check.result + if (check.independent) " · Independently reviewed" else ""
            Text(status, style = MaterialTheme.typography.titleSmall, color = if (check.result == "Contradicted") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text(check.text)
            check.quote?.let { Text("“$it”", style = MaterialTheme.typography.bodyMedium) }
            if (check.rationale.isNotBlank()) Text(check.rationale, style = MaterialTheme.typography.bodySmall)
            if (check.counterEvidence.isNotBlank()) Text("Counterevidence · ${check.counterEvidence}", style = MaterialTheme.typography.bodySmall)
            if (onSource != null) TextButton(onClick = onSource) { Text("View [${check.sourceId}]") }
        }
    }
}

@Composable
private fun ReferenceCard(reference: ReportReference, compact: Boolean) {
    val handler = LocalUriHandler.current
    var failure by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(reference.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("[${reference.id}] ${reference.title}", style = MaterialTheme.typography.titleMedium)
            Text(reference.description, style = MaterialTheme.typography.labelMedium)
            reference.published.takeIf { it.isNotBlank() }?.let { Text("Published $it", style = MaterialTheme.typography.bodySmall) }
            if (reference.passage.isNotBlank()) {
                Text("Capture · ${reference.version.take(16)}", style = MaterialTheme.typography.bodySmall)
                if (expanded || compact) {
                    reference.passage.chunked(4000).forEach { chunk ->
                        Text(chunk, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (!compact) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide passage" else "Read passage") }
            }
            reference.url?.let { url ->
                Text(url, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { failure = runCatching { handler.openUri(url) }.isFailure }) { Text("Open original") }
            }
            if (failure) Text("Could not open this source.", color = MaterialTheme.colorScheme.error)
        }
    }
}

private val inlineId = Regex("""\[(S[0-9a-f]{1,16})]""")

@Composable
private fun ReportText(block: ReportBlock.Paragraph, references: Set<String>, onSource: (String) -> Unit) {
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Bold))
    val content = buildAnnotatedString {
        var start = 0
        for (citation in inlineId.findAll(block.value)) {
            val id = citation.groupValues[1]
            if (id !in references) continue
            append(block.value.substring(start, citation.range.first))
            withLink(LinkAnnotation.Clickable(id, linkStyle) { onSource(id) }) { append(citation.value) }
            start = citation.range.last + 1
        }
        append(block.value.substring(start))
    }
    val reading = LocalReadingComfort.current
    val style = if (block.heading) {
        MaterialTheme.typography.titleLarge
    } else {
        MaterialTheme.typography.bodyLarge.copy(
            fontSize = reading.size.bodySp.sp,
            lineHeight = (reading.size.lineSp + reading.lineHeightAdjustment.coerceIn(-2, 8)).sp
        )
    }
    Text(content, style = style)
}

@Composable
private fun ComparisonCard(table: ReportBlock.Table, references: Set<String>, onSource: (String) -> Unit) {
    val series = remember(table) { table.comparison() }
    var mode by rememberSaveable(table) { mutableStateOf(if (series == null) "Table" else "Chart") }
    Card(Modifier.fillMaxWidth().testTag("research_report_visual")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (series != null) {
                Text(table.columns[series.column], style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Chart", "Table", "Diagram").forEach { label ->
                        FilterChip(selected = mode == label, onClick = { mode = label }, label = { Text(label) })
                    }
                }
            }
            if (mode == "Table" || series == null) {
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    (listOf(table.columns) + table.rows).forEach { row ->
                        Row {
                            row.forEach { cell ->
                                Box(Modifier.width(135.dp).padding(5.dp)) {
                                    ReportText(ReportBlock.Paragraph(cell), references, onSource)
                                }
                            }
                        }
                    }
                }
            } else {
                val color = MaterialTheme.colorScheme.primary
                if (mode == "Diagram") Text("Circle area represents the value.", style = MaterialTheme.typography.bodySmall)
                table.rows.forEachIndexed { index, row ->
                    val fraction = (series.values[index] / series.maximum).toFloat()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { ReportText(ReportBlock.Paragraph(row.first()), references, onSource) }
                        Canvas(Modifier.weight(1f).height(if (mode == "Chart") 16.dp else 56.dp)) {
                            if (mode == "Chart") {
                                drawRect(color, size = Size(size.width * fraction, size.height))
                            } else {
                                val radius = size.minDimension * sqrt(fraction) / 2f
                                drawCircle(color, radius, center = Offset(size.width / 2f, size.height / 2f))
                            }
                        }
                        Text("${row[series.column]} ${series.unit}".trimEnd(), Modifier.weight(0.8f), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportDownloads(document: ResearchReportDocument) {
    var expanded by remember { mutableStateOf(false) }
    var pending by rememberSaveable(document.revisionId) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun save(uri: android.net.Uri?, format: String) {
        if (pending != format) return
        if (uri == null || PrivacyModeStore.active()) {
            pending = null
        } else {
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) {
                        check(uri.scheme == "content")
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            if (format == "pdf") document.writePdf(out) else document.writeWord(out)
                        }
                    }
                    "Report saved"
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    "Could not save report. Try another location."
                }
                pending = null
                Toast.makeText(context, result, Toast.LENGTH_LONG).show()
            }
        }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { save(it, "pdf") }
    val word = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")) { save(it, "docx") }
    Box {
        Button(onClick = { expanded = true }, enabled = pending == null, modifier = Modifier.testTag("research_report_download")) { Text("Download") }
        androidx.compose.material3.DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((label, format) in listOf("PDF" to "pdf", "Word (.docx)" to "docx")) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, onClick = {
                    expanded = false
                    pending = format
                    try {
                        (if (format == "pdf") pdf else word).launch("Research-${document.revisionId.take(10)}.$format")
                    } catch (_: android.content.ActivityNotFoundException) {
                        pending = null
                        Toast.makeText(context, "No document picker available.", Toast.LENGTH_LONG).show()
                    }
                })
            }
        }
    }
}
