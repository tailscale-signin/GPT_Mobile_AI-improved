package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AnswerDatasetCard(original: AnswerDataset) {
    val store = chartPreferences()
    val labelKey = remember(original) { ChartLabelStore.key(original) }
    var data by remember(original, labelKey) { mutableStateOf(ChartLabelStore.read(store, labelKey, original)) }
    var column by rememberSaveable(data) { mutableIntStateOf(-1) }
    var descending by rememberSaveable(data) { mutableStateOf(false) }
    var limit by rememberSaveable(data) { mutableIntStateOf(8) }
    val hasVisual = data.supportsStatisticalChart || data.supportsSeriesChart || data.supportsBarChart || data.type in setOf("diagram", "metrics", "overview", "timeline", "distribution", "places")
    var visual by rememberSaveable(data) { mutableStateOf(hasVisual && data.type != "table") }
    val indices = remember(data, column, descending) { data.orderedIndices(column, descending) }
    val ordered = remember(data, indices) { indices.map(data.rows::get) }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(data.title, style = MaterialTheme.typography.titleMedium)
            if (data.caption.isNotBlank()) Text(data.caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (data.dataStatus.isNotBlank()) Text("Data status: ${data.dataStatus}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (visual && data.type == "places") {
                val map = remember(data) {
                    val places = data.rows.mapIndexed { index, row -> dev.chungjungsoo.gptmobile.data.agent.tool.NearbyPlace(index.toString(), row[0], row[1].toDouble(), row[2].toDouble(), 0.0) }
                    val first = places.first()
                    LocationMapData(dev.chungjungsoo.gptmobile.data.agent.tool.MapCoordinate(first.latitude, first.longitude), places, null, showOrigin = false, title = data.title)
                }
                EmbeddedLocationMap(map)
            } else if (data.type == "sources") {
                val handler = androidx.compose.ui.platform.LocalUriHandler.current
                var openFailed by remember(data) { mutableStateOf(false) }
                ordered.take(limit).forEach { row ->
                    TextButton(onClick = { openFailed = runCatching { handler.openUri(row[1]) }.isFailure }) {
                        Text("${row[0]} · ${AnswerDataset.sourceHost(row[1])}")
                    }
                }
                if (openFailed) Text("Could not open this source.", color = MaterialTheme.colorScheme.error)
            } else if (visual && data.type == "metrics") {
                AnswerMetricCards(data, indices)
            } else if (visual && data.type == "timeline") {
                AnswerTimeline(data, indices)
            } else if (visual && data.type == "overview") {
                AnswerOverview(data, indices)
            } else if (visual && data.type == "distribution") {
                AnswerDistribution(data, indices)
            } else if (visual && data.type == "diagram") {
                AnswerRelationshipDiagram(data)
            } else if (visual && data.type in setOf("heatmap", "radar", "histogram", "waterfall")) {
                AdvancedAnswerChart(data)
            } else if (visual && data.type in setOf("candlestick", "bullet")) {
                FinancialAnswerChart(data)
            } else if (visual && data.type in setOf("box", "bubble", "forest")) {
                SpecializedAnswerChart(data)
            } else if (visual && data.supportsStatisticalChart) {
                StatisticalAnswerChart(data)
            } else if (visual && (data.supportsSeriesChart || data.supportsBarChart)) {
                InteractiveAnswerChart(data)
            } else if (visual) {
                AnswerBars(data, indices.take(limit))
            } else {
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    Row {
                        data.columns.forEachIndexed { index, label ->
                            val state = when {
                                column != index -> "Unsorted"
                                descending -> "Descending"
                                else -> "Ascending"
                            }
                            TextButton(
                                onClick = {
                                    descending = column == index && !descending
                                    column = index
                                },
                                modifier = Modifier.width(136.dp).semantics { stateDescription = state }
                            ) { Text(label + if (column == index) (if (descending) " ↓" else " ↑") else "") }
                        }
                    }
                    indices.take(limit).forEach { index ->
                        HorizontalDivider()
                        Row {
                            data.rows[index].forEachIndexed { cell, value ->
                                Text(
                                    if (data.supportsStatisticalChart) {
                                        data.statisticalValue(index, cell)
                                    } else if (cell > 0 && data.supportsSeriesChart) {
                                        data.seriesValue(index, cell)
                                    } else if (cell == 1 && data.units.isNotEmpty()) {
                                        data.displayedValue(index)
                                    } else {
                                        value.ifBlank { "Not available" }
                                    },
                                    Modifier.width(136.dp).padding(6.dp)
                                )
                            }
                        }
                        DatasetRowNote(data, index)
                    }
                }
            }
            if (limit < ordered.size && !(visual && (data.supportsStatisticalChart || data.supportsSeriesChart || data.supportsBarChart || data.type in setOf("diagram", "places", "overview", "timeline", "distribution")))) TextButton(onClick = { limit += 8 }) { Text("Show more rows (${ordered.size - limit} remaining)") }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (hasVisual && data.interaction.tableView) {
                    TextButton(onClick = { visual = !visual }) {
                        Text(
                            if (visual) {
                                "View table"
                            } else if (data.type == "places") {
                                "View map"
                            } else if (data.type == "metrics") {
                                "View metrics"
                            } else if (data.type == "timeline") {
                                "View timeline"
                            } else if (data.type == "overview") {
                                "View overview"
                            } else if (data.type == "diagram") {
                                "View diagram"
                            } else {
                                "View chart"
                            }
                        )
                    }
                }
                if (data.supportsSeriesChart || data.supportsStatisticalChart || data.supportsBarChart) {
                    EditChartLabels(data) { labels ->
                        if (labels == null) {
                            store.edit().remove(labelKey).apply()
                            data = original
                        } else {
                            ChartLabelStore.save(store, labelKey, labels)
                            data = original.copy(title = labels.title, columns = labels.columns)
                        }
                    }
                }
                val csv = remember(data, indices) { data.csvWithDetails(indices) }
                SaveAnswerText("Save CSV", "answer.csv", "text/csv", csv)
            }
            if (data.sources.isNotEmpty() && VisualPreferences.enabled(store, "sources")) {
                val handler = androidx.compose.ui.platform.LocalUriHandler.current
                var openFailed by remember(data) { mutableStateOf(false) }
                data.sources.forEach { source ->
                    TextButton(onClick = { openFailed = runCatching { handler.openUri(source.url) }.isFailure }) {
                        Text("${source.title} · ${AnswerDataset.sourceHost(source.url)}")
                    }
                }
                if (openFailed) Text("Could not open this source.", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Bind a picker result to the exact content visible when the user requested the export. */
@Composable
internal fun SaveAnswerText(label: String, filename: String, mime: String, content: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val snapshot = pending
        pending = null
        if (uri != null && snapshot != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(snapshot) } != null
                    } catch (_: IOException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                }
                Toast.makeText(context, if (saved) "File saved" else "Could not write the file", Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (content.length <= 65536) {
        TextButton(onClick = {
            pending = content
            launcher.launch(filename)
        }) { Text(label) }
    }
}
