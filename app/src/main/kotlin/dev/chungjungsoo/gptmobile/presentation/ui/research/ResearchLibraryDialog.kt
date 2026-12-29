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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.research.ResearchFamilies
import dev.chungjungsoo.gptmobile.data.research.ResearchLibraryIndex
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchReportSummary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.ui.setting.DeepResearchSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ResearchFeatureScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ResearchLibraryDialog(
    onDismiss: () -> Unit,
    onContinue: (SavedResearchReport) -> Unit,
    onNewResearch: () -> Unit = {},
    onNewQuestion: (SavedResearchReport) -> Unit = { onNewResearch() },
    allowDownloads: Boolean = true,
    chatId: Int? = null,
    viewModel: DeepResearchSettingsViewModel = hiltViewModel()
) = ResearchTheme {
    val context = LocalContext.current.applicationContext
    val library = remember(context) { ResearchReportLibrary(context) }
    val scope = rememberCoroutineScope()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val installed = settings.isToolPluginEnabled(ToolPluginId.DEEP_RESEARCH)
    val enabled = installed && settings.researchFeature.enabled
    val archive by viewModel.archiveRows.collectAsStateWithLifecycle()
    val executions by viewModel.libraryExecutions.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val comparisons by viewModel.comparison.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf("Reports") }
    var panel by rememberSaveable { mutableStateOf<Int?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var findingOffset by rememberSaveable { mutableIntStateOf(0) }
    var findingId by rememberSaveable { mutableStateOf<String?>(null) }
    var topic by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var articleId by rememberSaveable { mutableStateOf<String?>(null) }
    var versionId by rememberSaveable { mutableStateOf<String?>(null) }
    var index by remember { mutableStateOf<ResearchLibraryIndex?>(null) }
    var indexFailed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<SavedResearchReport?>(null) }
    var reportId by rememberSaveable { mutableStateOf<String?>(null) }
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
    LaunchedEffect(library, reload) {
        library.revisions.collect {
            indexFailed = false
            try {
                index = library.index()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                index = null
                indexFailed = true
            }
        }
    }
    LaunchedEffect(reportId) {
        report = null
        val id = reportId ?: return@LaunchedEffect
        try {
            report = library.open(id)
            if (report == null) {
                failure = "This version has been removed."
                reportId = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = "This version could not be opened."
            reportId = null
        }
    }
    LaunchedEffect(section, query, offset, panel, settings.researchFeature.peerReviewedOnly) {
        if (section == "Studies" && panel == null) {
            viewModel.loadArchive(query.trim(), "", offset, assessed = false, rank = false, state = "")
        }
    }
    val groups = remember(index) { ResearchFamilies(index?.reports.orEmpty()) }
    val rows = remember(index, query, topic) { groups.latest(index?.matching(query, topic).orEmpty()) }
    val findingFlow = remember(query, findingOffset, section) {
        if (section == "Findings") viewModel.findingPage(query, findingOffset) else kotlinx.coroutines.flow.flowOf(emptyList<dev.chungjungsoo.gptmobile.data.research.feature.ResearchOutcome>())
    }
    val findings by findingFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val live = remember(executions, chatId, query, allowDownloads) {
        executions.values.filter {
            allowDownloads &&
                chatId != null &&
                chatId > 0 &&
                it.accepted.chatId == chatId &&
                !it.attempt.state.terminal &&
                it.accepted.targetSources > 0 &&
                it.accepted.taskText.contains(query.trim(), true)
        }.sortedByDescending { it.attempt.updatedAt }
    }
    val lists = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    val sections = listOf("Reports", "Studies", "Findings")
    val list = lists[sections.indexOf(section).coerceAtLeast(0)]
    FadingDialog(fullScreenScene = true, onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("research-library"),
            topBar = {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Research") }
                    Text("Research", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { panel = 4 }) { Icon(Icons.Rounded.Tune, "Research settings") }
                }
            }
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (reportId != null && report == null) Text("Opening report…")
                LazyColumn(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().weight(1f),
                    state = list,
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Library", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                            TextButton(onClick = { panel = 0 }, enabled = enabled) {
                                Icon(Icons.Rounded.Add, null)
                                Text("Add study")
                            }
                        }
                    }
                    item {
                        OutlinedTextField(
                            value = query,
                            onValueChange = {
                                query = it.take(256)
                                findingOffset = 0
                                offset = 0
                                lists.forEach { other -> if (other != list) other.requestScrollToItem(0) }
                            },
                            leadingIcon = { Icon(Icons.Rounded.Search, "Search Library") },
                            trailingIcon = if (query.isBlank()) {
                                null
                            } else {
                                {
                                    IconButton(onClick = {
                                        query = ""
                                        findingOffset = 0
                                        offset = 0
                                    }) { Icon(Icons.Rounded.Close, "Clear search") }
                                }
                            },
                            placeholder = { Text("Find a title, topic or finding") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().testTag("research-library-search")
                        )
                    }
                    item {
                        ReadingTabs(sections, section) { section = it }
                    }
                    if (!enabled) {
                        item {
                            Text(
                                if (installed) "Research is off. Enable it in Research settings to start new work." else "Saved work is readable. Enable Deep Research in Plugins & Tools to start new work.",
                                color = readingAccent(true)
                            )
                        }
                    }
                    if (state.error != null && section != "Reports") item { Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error) }
                    when (section) {
                        "Reports" -> {
                            items(live, key = { "current-" + it.accepted.rootWorkId }) { execution ->
                                Column(Modifier.fillMaxWidth().clickable(onClick = onDismiss).padding(vertical = 10.dp)) {
                                    Text("Return to research · ${execution.attempt.state.name.lowercase().replace('_', ' ')}", color = MaterialTheme.colorScheme.primary)
                                    Text(execution.accepted.taskText, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            item {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Recent reports", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    TextButton(onClick = { creating = true }, enabled = !busy && index != null) { Text("New topic") }
                                }
                                if (busy || index == null && !indexFailed) LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (indexFailed) {
                                    Text("Your library couldn’t be opened. Check device storage.", color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = { reload++ }) { Text("Retry") }
                                }
                            }
                            if (index?.topics.orEmpty().size > 1 || topic != null) {
                                item {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        item { FilterChip(selected = topic == null, onClick = { topic = null }, label = { Text("All") }) }
                                        items(index?.topics.orEmpty(), key = { it }) { value ->
                                            FilterChip(selected = topic == value, onClick = { topic = value }, label = { Text(value, maxLines = 1) })
                                        }
                                    }
                                }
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
                                var expanded by rememberSaveable(row.id) { mutableStateOf(false) }
                                val versions = groups[row.id]
                                val visible = if (expanded) listOf(row) + versions.filterNot { it.id == row.id } else listOf(row)
                                visible.forEach { revision ->
                                    ResearchLibraryRow(
                                        revision,
                                        enabled = !busy,
                                        onOpen = { reportId = revision.id },
                                        onMove = { moving = revision },
                                        onRemove = { removing = revision }
                                    )
                                }
                                if (versions.size > 1) {
                                    TextButton(onClick = { expanded = !expanded }) {
                                        Text(if (expanded) "Hide versions" else "Show ${versions.size} versions")
                                    }
                                }
                            }
                            if (rows.isNotEmpty()) item { Text("Each report keeps its own citations and revision history.", style = MaterialTheme.typography.bodySmall) }
                        }
                        "Studies" -> {
                            item {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Saved studies", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    TextButton(onClick = { panel = 1 }) { Text("Manage archive") }
                                }
                                Text("Check the source again before reusing a saved study.", style = MaterialTheme.typography.bodySmall)
                                if (selected.isNotEmpty()) {
                                    Row {
                                        TextButton(onClick = { viewModel.compareVersions(selected) }, enabled = selected.size >= 2) { Text("Compare (${selected.size})") }
                                        TextButton(onClick = { selected = emptyList() }) { Text("Clear selection") }
                                    }
                                }
                            }
                            if (archive.isEmpty()) item { Text(if (query.isBlank()) "Add a study or import a citation to get started." else "No saved studies match this search.") }
                            items(archive, key = { it.workId }) { study ->
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    val id = study.latestVersionId
                                    Column(
                                        Modifier.fillMaxWidth().clickable {
                                            findingId = null
                                            articleId = study.workId
                                            versionId = id
                                        }.padding(vertical = 8.dp)
                                    ) {
                                        Text(study.title, style = MaterialTheme.typography.titleMedium)
                                        Text("${study.publicationYear ?: "Year unknown"} · ${study.coverage.name.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                                        Text("Peer review · ${study.peerReview.name.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                                        if (study.retracted == true) Text("Retraction reported", color = MaterialTheme.colorScheme.error)
                                    }
                                    FilterChip(
                                        selected = id in selected,
                                        onClick = { selected = if (id in selected) selected - id else selected + id },
                                        enabled = id in selected || selected.size < settings.researchFeature.comparisonLimit,
                                        label = { Text(if (id in selected) "Selected for comparison" else "Select for comparison") }
                                    )
                                    HorizontalDivider()
                                }
                            }
                            item {
                                Row {
                                    TextButton(onClick = {
                                        offset = (offset - 40).coerceAtLeast(0)
                                        list.requestScrollToItem(0)
                                    }, enabled = offset > 0) { Text("Previous") }
                                    TextButton(onClick = {
                                        offset += 40
                                        list.requestScrollToItem(0)
                                    }, enabled = archive.size == 40) { Text("Next 40") }
                                }
                            }
                        }
                        else -> {
                            item {
                                Text("Linked findings", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (settings.researchFeature.researchMemory) "Research memory is on. Open the captured version to review its evidence." else "Research memory is off. Open the captured version to review its evidence.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (findings.isEmpty()) item { Text("No matching findings. Examine a saved study to collect findings.") }
                            items(findings, key = { it.outcomeId }) { outcome ->
                                Column(
                                    Modifier.fillMaxWidth().clickable {
                                        findingId = outcome.outcomeId
                                        articleId = outcome.workId
                                        versionId = outcome.versionId
                                    }.padding(vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("${outcome.state.lowercase()} · ${savedDate(outcome.createdAt)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Text(outcome.reported, style = MaterialTheme.typography.titleMedium)
                                    if (outcome.limitations.isNotBlank()) Text(outcome.limitations, color = readingAccent(true))
                                    Text("Open supporting evidence", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                                HorizontalDivider()
                            }
                            if (findingOffset > 0 || findings.size == 40) {
                                item {
                                    Row {
                                        TextButton(onClick = {
                                            findingOffset = (findingOffset - 40).coerceAtLeast(0)
                                            list.requestScrollToItem(0)
                                        }, enabled = findingOffset > 0) { Text("Previous") }
                                        TextButton(onClick = {
                                            findingOffset += 40
                                            list.requestScrollToItem(0)
                                        }, enabled = findings.size == 40) { Text("Next 40") }
                                    }
                                }
                            }
                            item { TextButton(onClick = { panel = 2 }) { Text("Manage findings") } }
                        }
                    }
                }
                if (enabled) {
                    ReadingAction("New research", Modifier.widthIn(max = 760.dp).padding(vertical = 8.dp), new = true) {
                        onDismiss()
                        onNewResearch()
                    }
                }
            }
        }
    }
    panel?.let { ResearchFeatureScreen(onClose = { panel = null }, viewModel = viewModel, initialTab = it) }
    if (panel == null && comparisons.isNotEmpty()) ResearchComparisonDialog(comparisons, viewModel::closeComparison)
    articleId?.let { work ->
        val selectedFinding = findings.singleOrNull { it.outcomeId == findingId && it.workId == work && it.versionId == versionId }
        ResearchArticleDialog(work, versionId, onClose = { articleId = null }, finding = selectedFinding)
    }
    report?.let { current ->
        val recheck: ((SavedResearchReport) -> Unit)? = if (enabled) {
            { item ->
                reportId = null
                onDismiss()
                onContinue(item)
            }
        } else {
            null
        }
        ResearchReportDialog(
            report = current,
            onDismiss = { reportId = null },
            onLibrary = { reportId = null },
            onRecheck = recheck,
            onNewQuestion = {
                reportId = null
                onDismiss()
                onNewQuestion(it)
            },
            allowDownloads = allowDownloads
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
                        if (index?.topics.isNullOrEmpty()) item { Text("Create a topic to move this report.") }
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
            ResearchCover(row.topic + row.question)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.question, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val state = if (row.complete) "Complete" else "Partial"
                val unread = if (row.unread) "New · " else ""
                Text(
                    "$unread$state · ${row.readable} of ${row.target} sources",
                    color = if (row.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text("${row.topic} · v${row.revision} · ${savedDate(row.savedAtMillis)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        Column {
            IconButton(onClick = { expanded = true }, enabled = enabled) { Icon(Icons.Rounded.MoreVert, "Options for ${row.question}") }
            ResearchMenu("Report options", expanded = expanded, onDismissRequest = { expanded = false }) {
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
