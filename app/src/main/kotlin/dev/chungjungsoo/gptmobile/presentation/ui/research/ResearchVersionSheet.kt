package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.ResearchFamilies
import dev.chungjungsoo.gptmobile.data.research.ResearchReferences
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchReportSummary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.document
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun savedDate(time: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchVersionSheet(current: SavedResearchReport, onClose: () -> Unit, onOpen: (SavedResearchReport) -> Unit) {
    val context = LocalContext.current.applicationContext
    val library = remember(context) { ResearchReportLibrary(context) }
    ResearchVersionHistory(current, library, onClose, onOpen)
}

@Composable
internal fun ResearchVersionHistory(
    current: SavedResearchReport,
    library: ResearchReportLibrary,
    onClose: () -> Unit,
    onOpen: (SavedResearchReport) -> Unit
) {
    val list = rememberLazyListState()
    var versions by remember(current.id) { mutableStateOf<List<ResearchReportSummary>?>(null) }
    var selectedId by rememberSaveable(current.id) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val id = selectedId
    var comparison by remember(current.id, id, retry) { mutableStateOf<Pair<SavedResearchReport, List<String>>?>(null) }
    var error by remember(current.id, id, retry) { mutableStateOf(false) }
    LaunchedEffect(current.id, id, retry) {
        try {
            check(!PrivacyModeStore.active())
            val rows = withContext(Dispatchers.Default) { ResearchFamilies(library.index().reports)[current.id] }
            versions = rows
            if (id == null) return@LaunchedEffect
            val selected = rows.single { it.id == id }
            val other = requireNotNull(library.open(id, selected.chatId))
            check(other.question == current.question && !PrivacyModeStore.active())
            comparison = other to withContext(Dispatchers.Default) {
                listOf(current, other).map { report ->
                    val document = report.document()
                    val sample = document.blocks.filterIsInstance<ReportBlock.Paragraph>().firstOrNull { !it.heading }?.value
                    val summary = sample?.let { ResearchReferences(document).render(it) }.orEmpty()
                    listOf(document.status, summary.take(500) + if (summary.length > 500) "…" else "", document.limitations.firstOrNull().orEmpty())
                        .filter(String::isNotBlank).joinToString("\n\n")
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = true
        }
    }
    ResearchSheet(onDismissRequest = onClose) {
        LazyColumn(Modifier.fillMaxWidth().testTag("research_versions"), state = list, contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("Report versions", style = MaterialTheme.typography.headlineSmall) }
            if (error) item { Text("This version is unavailable. The current report is unchanged.") }
            if (versions == null && !error) item { Text("Loading versions…") }
            if (versions != null && versions.orEmpty().size < 2) item { Text("No other linked version is saved.") }
            val compared = comparison
            if (id != null && versions != null && compared == null && !error) item { Text("Loading comparison…") }
            if (compared != null) {
                item { Text("Opening passages · References belong to each version", style = MaterialTheme.typography.labelLarge) }
                items(compared.second.size) { index ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            val label = if (index == 0) "Current · v${current.revision}" else "Selected · v${compared.first.revision}"
                            Text(label, style = MaterialTheme.typography.titleSmall)
                            Text(compared.second[index])
                        }
                    }
                }
                item { TextButton(onClick = { onOpen(compared.first) }) { Text("Read version ${compared.first.revision}") } }
            }
            items(versions.orEmpty(), key = { it.id }) { row ->
                TextButton(onClick = {
                    // Keyed rows otherwise keep the tapped item on screen and hide the result above it.
                    list.requestScrollToItem(0)
                    if (row.id == selectedId && error) retry++
                    selectedId = row.id
                }, enabled = row.id != current.id) {
                    Column(Modifier.fillMaxWidth()) {
                        val action = if (row.id == current.id) "Current" else "Compare"
                        Text("$action · v${row.revision} · ${savedDate(row.savedAtMillis)}")
                        Text("${row.readable} sources read · ${if (row.complete) "Complete" else "Partial"} · ${row.topic}")
                    }
                }
            }
            item { TextButton(onClick = onClose) { Text("Back to report") } }
        }
    }
}
