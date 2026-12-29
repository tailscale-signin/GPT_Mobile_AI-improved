package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.ReportCheck
import dev.chungjungsoo.gptmobile.data.research.ReportReadingItem
import dev.chungjungsoo.gptmobile.data.research.ReportReference
import dev.chungjungsoo.gptmobile.data.research.ResearchFamilies
import dev.chungjungsoo.gptmobile.data.research.ResearchReading
import dev.chungjungsoo.gptmobile.data.research.ResearchReferences
import dev.chungjungsoo.gptmobile.data.research.ResearchReportDocument
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.checkSummary
import dev.chungjungsoo.gptmobile.data.research.comparison
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchExcerpt
import dev.chungjungsoo.gptmobile.data.research.readableWorkCount
import dev.chungjungsoo.gptmobile.data.research.reading
import dev.chungjungsoo.gptmobile.data.research.writePdf
import dev.chungjungsoo.gptmobile.data.research.writeWord
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.chat.InteractiveAnswerChart
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalChartQuestion
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Save only the selected publication identity. Reopen the exact linked capture after recreation. */
@Composable
internal fun rememberResearchVersionId(report: SavedResearchReport) = rememberSaveable(report.id) { mutableStateOf<String?>(null) }

internal suspend fun ResearchReportLibrary.openLinkedRevision(
    original: SavedResearchReport,
    id: String,
    allowFiles: Boolean
): SavedResearchReport? {
    if (!allowFiles || PrivacyModeStore.active() || !original.receipt.matchesRevision(original.text)) return null
    val selected = withContext(Dispatchers.Default) {
        ResearchFamilies(index().reports)[original.id].singleOrNull { it.id == id }
    } ?: return null
    if (PrivacyModeStore.active()) return null
    return open(id, expectedChatId = selected.chatId)?.takeIf {
        !PrivacyModeStore.active() && it.id == id && it.question == original.question && it.receipt.matchesRevision(it.text)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchReportDialog(
    report: SavedResearchReport,
    onDismiss: () -> Unit,
    onContinue: (() -> Unit)? = null,
    allowDownloads: Boolean = true,
    onRecheck: ((SavedResearchReport) -> Unit)? = null,
    onNewQuestion: ((SavedResearchReport) -> Unit)? = null,
    onLibrary: (() -> Unit)? = null
) = key(report.id) {
    var selectedId by rememberResearchVersionId(report)
    val id = selectedId ?: report.id
    val allowFiles = allowDownloads && !PrivacyModeStore.active()
    val context = LocalContext.current.applicationContext
    ResearchTheme {
        key(id, allowFiles) {
            var loaded by remember { mutableStateOf<Pair<SavedResearchReport, ResearchReading>?>(null) }
            var failed by remember { mutableStateOf(false) }
            var versions by rememberSaveable { mutableStateOf(false) }
            var follow by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(id, allowFiles) {
                try {
                    val revision = if (id == report.id) {
                        report
                    } else {
                        requireNotNull(ResearchReportLibrary(context).openLinkedRevision(report, id, allowFiles))
                    }
                    val reading = withContext(Dispatchers.Default) { revision.reading() }
                    check(id == report.id || !PrivacyModeStore.active())
                    loaded = revision to reading
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed = true
                }
            }
            FadingDialog(fullScreenScene = true, onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                val revision = loaded?.first
                val current = loaded?.second
                Scaffold(
                    modifier = Modifier.fillMaxSize().testTag("research_report"),
                    topBar = {
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                            Text("Research report", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (current != null && revision != null && allowFiles) {
                                IconButton(onClick = { versions = true }) { Icon(Icons.Rounded.History, "Report versions") }
                                dev.chungjungsoo.gptmobile.presentation.ui.setting.OpenReportInBatch(revision, onDismiss)
                                ReportDownloads(current.document, revision.id)
                            }
                        }
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        when {
                            failed -> Text("This report could not be verified. Reopen it from the original conversation.")
                            current == null || revision == null -> CircularProgressIndicator()
                            else -> ReportBody(current, revision, allowFiles) {
                                if (onRecheck != null || onContinue != null && revision.id == report.id) {
                                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        ReadingAction("Continue research", Modifier.weight(1f).testTag("research_report_continue")) {
                                            when {
                                                onNewQuestion != null && onRecheck != null -> follow = true
                                                onRecheck != null -> onRecheck(revision)
                                                else -> onContinue?.invoke()
                                            }
                                        }
                                        if (onLibrary != null) IconButton(onClick = onLibrary) { Icon(Icons.AutoMirrored.Rounded.LibraryBooks, "Open Library") }
                                    }
                                }
                            }
                        }
                    }
                }
                if (versions && allowFiles && revision != null) {
                    ResearchVersionSheet(revision, { versions = false }) {
                        versions = false
                        selectedId = it.id
                    }
                }
                if (follow && revision != null && onRecheck != null && onNewQuestion != null) {
                    ResearchSheet(onDismissRequest = { follow = false }) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Continue research", style = MaterialTheme.typography.headlineSmall)
                            Text("Review the draft and its new deadline before sending. The current report stays unchanged.")
                            TextButton(onClick = {
                                follow = false
                                onRecheck(revision)
                            }) { Text("Recheck version ${revision.revision}") }
                            TextButton(onClick = {
                                follow = false
                                onNewQuestion(revision)
                            }) { Text("Ask a new question") }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReportBody(reader: ResearchReading, report: SavedResearchReport, allowFiles: Boolean, actions: @Composable () -> Unit) {
    val document = reader.document
    var tab by rememberSaveable { mutableStateOf("Report") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    val references = remember(document) { ResearchReferences(document) }
    val source = remember(document, sourceId) { document.sources.singleOrNull { it.id == sourceId && references[it.id] != null } }
    val reading = LocalReadingComfort.current
    val reportScroll = rememberLazyListState()
    val sourcesScroll = rememberLazyListState()
    val activityScroll = rememberLazyListState()
    val checksBySource = remember(document) { document.checks.groupBy { it.sourceId } }
    val conflicts = remember(document) { document.checks.filter { it.result == "Contradicted" || it.counterEvidence.isNotBlank() } }
    val snapshot = report.snapshot
    val archiveFailures by dev.chungjungsoo.gptmobile.data.research.ResearchArchiveWrites.failures.collectAsState()
    val recentTools = remember(snapshot) { snapshot.toolEvents.takeLast(40).asReversed() }
    val width = if (reading.limitLineWidth) Modifier.widthIn(max = 760.dp) else Modifier
    val selected: @Composable (ReportReference) -> Unit = { ref ->
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { TextButton(onClick = { sourceId = null }) { Text("Back to report") } }
            item { ReferenceCard(ref, references.label(ref.id), compact = true) }
            items(checksBySource[ref.id].orEmpty()) { CheckCard(it) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        // At large font sizes a fixed footer and tabs can leave a short window with no reading area.
        val scrollActions = maxHeight < 288.dp
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
            Column(Modifier.weight(1f, fill = false).then(width).fillMaxSize().padding(horizontal = 16.dp)) {
                ReadingTabs(listOf("Report", "Sources", "Activity"), tab) { tab = it }
                key(tab) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        state = when (tab) {
                            "Sources" -> sourcesScroll
                            "Activity" -> activityScroll
                            else -> reportScroll
                        },
                        contentPadding = PaddingValues(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        when (tab) {
                            "Sources" -> {
                                item {
                                    val read = document.sources.count { it.passage.isNotBlank() }
                                    Text("Source record", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                                    ResearchCoverageBar(ResearchCoverage(read, 0, document.sources.size - read), Modifier.padding(vertical = 12.dp))
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf("All", "Fact-checks", "Supports", "Conflicts").forEach { title ->
                                            FilterChip(selected = title == filter, onClick = { filter = title }, label = { Text(title) })
                                        }
                                    }
                                }
                                if (filter == "Fact-checks") {
                                    if (document.checks.isEmpty()) item { Text("No claim checks were retained for this revision.") }
                                    document.checkSummary()?.let { tally -> item { ComparisonCard(tally, references) {} } }
                                    items(document.checks) { check ->
                                        CheckCard(check)
                                        references[check.sourceId]?.let { number ->
                                            TextButton(onClick = { sourceId = check.sourceId }) { Text("Open source $number") }
                                        }
                                    }
                                } else {
                                    // Sources that the report cites come first.
                                    val matches = document.sources.sortedByDescending { references[it.id] != null }.filter { ref ->
                                        val checks = checksBySource[ref.id].orEmpty()
                                        when (filter) {
                                            "Supports" -> checks.any { it.result == "Supported" }
                                            "Conflicts" -> checks.any { it.result == "Contradicted" || it.counterEvidence.isNotBlank() }
                                            else -> true
                                        }
                                    }
                                    if (matches.isEmpty()) item { Text(if (filter == "All") "No saved sources for this revision." else "No sources match this filter.") }
                                    items(matches) { ref ->
                                        ReferenceCard(ref, references.label(ref.id), compact = false, checks = checksBySource[ref.id].orEmpty(), onOpen = { sourceId = ref.id }.takeIf { references[ref.id] != null })
                                    }
                                }
                            }
                            "Activity" -> {
                                item {
                                    Text("Run history", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                                    Text(document.status, Modifier.padding(top = 4.dp, bottom = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    ResearchFigures(listOf("${snapshot.searches}" to "searches", "${snapshot.engineResponses}" to "responses", "${snapshot.engineFailures}" to "failures"))
                                    Text("${document.checks.count { it.result != "Unchecked" }} claim checks · ${document.checks.count { it.independent }} independently reviewed", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                                items(document.limitations) { Text(it, style = MaterialTheme.typography.bodySmall) }
                                if (recentTools.isEmpty()) item { Text("No tool outcomes were retained for this revision.") }
                                items(recentTools) { event ->
                                    val service = event.reader.ifBlank { event.engine }.ifBlank { "Research tool" }
                                    Text("$service · ${event.outcome}", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            else -> {
                                item { ReportHeader(report, document, conflicts.size, saveFailed = report.id in archiveFailures) }
                                val firstProse = reader.items.indexOfFirst {
                                    it is ReportReadingItem.Content && it.block is ReportBlock.Paragraph && !it.block.heading
                                }.coerceAtLeast(0)
                                itemsIndexed(reader.items) { index, item ->
                                    when (item) {
                                        is ReportReadingItem.Chart -> ReportChart(item, references, allowFiles) { sourceId = it }
                                        is ReportReadingItem.Content -> when (val block = item.block) {
                                            is ReportBlock.Paragraph -> ReportText(block, references) { sourceId = it }
                                            is ReportBlock.Table -> ComparisonCard(block, references) { sourceId = it }
                                        }
                                    }
                                    if (index == firstProse && conflicts.isNotEmpty()) {
                                        val conflict = conflicts.first()
                                        ReportNotice("Where the result changes", conflict.counterEvidence.ifBlank { conflict.rationale.ifBlank { conflict.text } }, ResearchTone.ERROR, Modifier.padding(top = 14.dp)) {
                                            TextButton(onClick = {
                                                tab = "Sources"
                                                filter = "Conflicts"
                                            }) { Text("Review conflicting evidence") }
                                        }
                                    }
                                }
                                // A partial report already opens with the first one.
                                val limits = document.limitations.drop(if (document.status.startsWith("Partial")) 1 else 0)
                                if (limits.isNotEmpty()) {
                                    item { ReportNotice("Limits", limits.joinToString("\n"), ResearchTone.NEUTRAL, Modifier.padding(top = 18.dp)) }
                                }
                            }
                        }
                        if (scrollActions) item { actions() }
                    }
                }
                if (!scrollActions) actions()
            }
            if (source != null && wide) {
                BackHandler { sourceId = null }
                Box(Modifier.width(350.dp)) { key(source.id) { selected(source) } }
            }
        }
        if (source != null && !wide) ResearchSheet(onDismissRequest = { sourceId = null }) { selected(source) }
    }
}

/** What the report is, whether it finished, and how much evidence is behind it. */
@Composable
private fun ReportHeader(report: SavedResearchReport, document: ResearchReportDocument, conflicts: Int, saveFailed: Boolean) {
    val partial = !document.status.startsWith("Complete")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResearchPill(if (partial) "Partial report" else "Complete", if (partial) ResearchTone.WARNING else ResearchTone.GOOD)
            Text(listOfNotNull(report.topic.takeUnless { it == "Unfiled" }, "Version ${report.revision}").joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(document.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        ResearchFigures(
            listOf(
                "${report.snapshot.sources.readableWorkCount()}" to if (report.snapshot.targetSources > 0) "of ${report.snapshot.targetSources} sources read" else "sources read",
                "${document.checks.count { it.result == "Supported" }}" to "claims supported",
                "$conflicts" to "conflicts"
            )
        )
        if (saveFailed) {
            Text("Saved in chat only. Could not add this report to the Research library. Check storage and export a copy if needed.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (partial) document.limitations.firstOrNull()?.let { ReportNotice("This report is not finished", it, ResearchTone.WARNING) }
    }
}

@Composable
private fun ReportNotice(title: String, text: String, tone: ResearchTone, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val color = researchToneColor(tone)
    Column(
        modifier.fillMaxWidth().background(color.copy(alpha = 0.10f), RoundedCornerShape(18.dp)).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (action == null) 14.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = color)
        Text(text, style = MaterialTheme.typography.bodyMedium)
        action?.invoke()
    }
}

@Composable
private fun CheckCard(check: ReportCheck) {
    val tone = when (check.result) {
        "Supported" -> ResearchTone.GOOD
        "Contradicted" -> ResearchTone.ERROR
        else -> ResearchTone.NEUTRAL
    }
    ResearchPanel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ResearchPill(check.result + if (check.independent) " · Independently reviewed" else "", tone)
            Text(check.text, style = MaterialTheme.typography.titleSmall)
            check.quote?.let { quote ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(researchToneColor(tone).copy(alpha = 0.6f), RoundedCornerShape(2.dp)))
                    Text("“$quote”", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (check.rationale.isNotBlank()) Text(check.rationale, style = MaterialTheme.typography.bodySmall)
            if (check.counterEvidence.isNotBlank()) Text("Counterevidence · ${check.counterEvidence}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ReferenceCard(reference: ReportReference, label: String, compact: Boolean, checks: List<ReportCheck> = emptyList(), onOpen: (() -> Unit)? = null) {
    val handler = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    var failure by remember { mutableStateOf(false) }
    val number = label.removeSurrounding("[", "]").takeIf { it.toIntOrNull() != null }
    ResearchPanel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (number != null) {
                    Box(Modifier.size(30.dp).background(colors.primaryContainer, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                        Text(number, style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(ResearchExcerpt.title(reference.title), style = MaterialTheme.typography.titleMedium)
                    val host = reference.url?.let { url -> runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() }
                    Text(listOfNotNull(reference.published.takeIf(String::isNotBlank), host).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Text(reference.description, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
            if (reference.passage.isNotBlank()) {
                if (compact) {
                    reference.passage.chunked(4000).forEach { chunk -> Text(chunk, style = MaterialTheme.typography.bodyMedium) }
                    Text("Capture · ${reference.version.take(16)}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                } else {
                    ResearchExcerpt.of(reference.passage, 220)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                }
            }
            if (checks.isNotEmpty()) {
                val contradicted = checks.count { it.result == "Contradicted" }
                Text(
                    (if (checks.size == 1) "1 claim checked" else "${checks.size} claims checked") + if (contradicted > 0) " · $contradicted contradicted" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (contradicted > 0) colors.error else colors.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onOpen != null) TextButton(onClick = onOpen) { Text("View passage") }
                reference.url?.let { url -> TextButton(onClick = { failure = runCatching { handler.openUri(url) }.isFailure }) { Text("Open original") } }
            }
            if (failure) Text("Could not open this source.", color = colors.error)
        }
    }
}

@Composable
private fun ReportChart(chart: ReportReadingItem.Chart, references: ResearchReferences, allowFiles: Boolean, onSource: (String) -> Unit) {
    val data = chart.data
    val sourceHandler = object : UriHandler {
        override fun openUri(uri: String) {
            chart.sources[uri]?.let(onSource)
        }
    }
    Card(Modifier.fillMaxWidth().testTag("research_report_visual")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ReportText(ReportBlock.Paragraph(data.title, heading = true), references, onSource)
            if (data.caption.isNotBlank()) ReportText(ReportBlock.Paragraph(data.caption), references, onSource)
            if (data.dataStatus.isNotBlank()) Text(data.dataStatus, style = MaterialTheme.typography.labelMedium)
            if (data.rowStatus.isNotEmpty()) Text(data.rowStatus.distinct().joinToString(" · "), style = MaterialTheme.typography.labelMedium)
            // Archive links open the original revision's source panel. No composer action is inherited.
            CompositionLocalProvider(LocalUriHandler provides sourceHandler, LocalChartQuestion provides null) {
                InteractiveAnswerChart(data, allowExport = allowFiles)
            }
            if (chart.unresolved) Text("Some chart sources could not be matched to this revision.", style = MaterialTheme.typography.bodySmall)
            chart.sources.values.distinct().forEach { id ->
                TextButton(onClick = { onSource(id) }) { Text("Open source ${references.label(id)}") }
            }
        }
    }
}

@Composable
private fun ComparisonCard(table: ReportBlock.Table, references: ResearchReferences, onSource: (String) -> Unit) {
    val series = remember(table) { table.comparison() }
    var mode by rememberSaveable(table) { mutableStateOf(if (series == null) "Table" else "Chart") }
    Card(Modifier.fillMaxWidth().testTag("research_report_visual")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (series != null) {
                ReportText(ReportBlock.Paragraph(table.columns[series.column], heading = true), references, onSource)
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
                val track = MaterialTheme.colorScheme.outlineVariant
                val colors = with(MaterialTheme.colorScheme) { listOf(primary, tertiary, secondary) }
                if (mode == "Diagram") Text("Circle area represents the value.", style = MaterialTheme.typography.bodySmall)
                table.rows.forEachIndexed { index, row ->
                    val color = colors[index % colors.size]
                    val fraction = (series.values[index] / series.maximum).toFloat()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { ReportText(ReportBlock.Paragraph(row.first()), references, onSource) }
                        Canvas(Modifier.weight(1f).height(if (mode == "Chart") 16.dp else 56.dp)) {
                            if (mode == "Chart") {
                                val corner = CornerRadius(size.height / 2f)
                                drawRoundRect(track, cornerRadius = corner)
                                if (fraction > 0f) drawRoundRect(color, size = Size(size.width * fraction, size.height), cornerRadius = corner)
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
private fun ReportDownloads(document: ResearchReportDocument, reportId: String) {
    var expanded by remember { mutableStateOf(false) }
    // Two reports may have identical prose and different captures. The text digest alone is insufficient.
    var pending by rememberSaveable(reportId) { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun save(uri: android.net.Uri?, format: String) {
        if (pending != "$reportId:$format") return
        pending = null
        if (uri != null && !PrivacyModeStore.active()) {
            writing = true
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
                writing = false
                Toast.makeText(context, result, Toast.LENGTH_LONG).show()
            }
        }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { save(it, "pdf") }
    val word = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")) { save(it, "docx") }
    Box {
        IconButton(onClick = { expanded = true }, enabled = pending == null && !writing, modifier = Modifier.testTag("research_report_download")) { Icon(Icons.Rounded.Download, "Download") }
        ResearchMenu("Download report", expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((label, format) in listOf("PDF" to "pdf", "Word (.docx)" to "docx")) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, onClick = {
                    expanded = false
                    pending = "$reportId:$format"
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
