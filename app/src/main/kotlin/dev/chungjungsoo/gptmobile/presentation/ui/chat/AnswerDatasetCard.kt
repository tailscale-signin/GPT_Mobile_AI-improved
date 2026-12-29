package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalEphemeralCharts = staticCompositionLocalOf { false }

internal fun dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2.ephemeralCharts() =
    isTemporary || privacyModeLocked || privacyModeEnabled

@Composable
internal fun AnswerDatasetCard(original: AnswerDataset, tableOnly: Boolean = false) {
    val privateChat = LocalPrivateChat.current || LocalEphemeralCharts.current
    // Recreate open editors and chart state if a conversation changes privacy mode.
    key(privateChat, tableOnly) {
        CompositionLocalProvider(LocalPrivateChat provides privateChat) { AnswerDatasetContent(original, privateChat, tableOnly) }
    }
}

@Composable
private fun AnswerDatasetContent(original: AnswerDataset, privateChat: Boolean, tableOnly: Boolean) {
    val store = chartPreferences()
    val labelKey = remember(original) { ChartLabelStore.key(original) }
    var data by remember(original, labelKey) {
        mutableStateOf(if (privateChat || tableOnly) original else ChartLabelStore.read(store, labelKey, original))
    }
    var column by rememberSaveable(data) { mutableIntStateOf(-1) }
    var descending by rememberSaveable(data) { mutableStateOf(false) }
    var limit by rememberSaveable(data) { mutableIntStateOf(8) }
    val hasVisual = data.supportsStatisticalChart || data.supportsSeriesChart || data.supportsBarChart || data.type in setOf("diagram", "metrics", "overview", "timeline", "distribution", "places")
    var visual by rememberSaveable(original) { mutableStateOf(!tableOnly && hasVisual && data.type != "table") }
    val indices = remember(data, column, descending) { data.orderedIndices(column, descending) }
    val interactive = visual &&
        (data.supportsSeriesChart || data.supportsBarChart) &&
        data.type !in setOf("heatmap", "radar", "histogram", "waterfall")
    val saveLabels: (ChartLabels?) -> Unit = { labels ->
        if (labels == null) {
            if (!privateChat) store.edit().remove(labelKey).apply()
            data = original
        } else {
            if (!privateChat) ChartLabelStore.save(store, labelKey, labels)
            data = original.copy(title = labels.title, columns = labels.columns)
        }
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(data.title, Modifier.semantics { heading() }.then(rememberAnswerTextSweep()), style = MaterialTheme.typography.titleMedium)
            if (data.caption.isNotBlank()) Text(data.caption, rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (data.dataStatus.isNotBlank()) Text("Data status: ${data.dataStatus}", rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (data.rowStatus.isNotEmpty()) {
                Text(data.rowStatus.distinct().joinToString(" · ") { it.replaceFirstChar(Char::uppercase) }, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall)
            }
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
                indices.take(limit).forEach { index ->
                    val row = data.rows[index]
                    TextButton(onClick = { openFailed = runCatching { handler.openUri(row[1]) }.isFailure }) {
                        Text("${row[0]} · ${AnswerDataset.sourceHost(row[1])}", rememberAnswerTextSweep())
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
            } else if (interactive) {
                // Two answers can have the same rows but different measures. Local label edits
                // keep the original identity, while a replacement chart starts in Overview.
                key(labelKey) { InteractiveAnswerChart(data, saveLabels, preferenceSource = original) }
            } else if (visual) {
                AnswerBars(data, indices.take(limit))
            } else {
                val compareValues = VisualPreferences.enabled(store, "automatic") &&
                    VisualPreferences.enabled(store, "preferGraphs") &&
                    store.getString("frequency", "Rich") != "Minimal"
                AnswerDataTable(data, indices.take(limit), column, descending, compareValues) { index ->
                    descending = column == index && !descending
                    column = index
                }
            }
            if (limit < indices.size && !(visual && (data.supportsStatisticalChart || data.supportsSeriesChart || data.supportsBarChart || data.type in setOf("diagram", "places", "overview", "timeline", "distribution")))) TextButton(onClick = { limit += 8 }) { Text("Show more rows (${indices.size - limit} remaining)") }
            if (!interactive) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (!tableOnly && hasVisual && data.interaction.tableView) {
                        TextButton(onClick = { visual = !visual }) {
                            DatasetActionIcon(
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
                    if (!tableOnly && (data.supportsSeriesChart || data.supportsStatisticalChart || data.supportsBarChart)) {
                        EditChartLabels(data, saveLabels)
                    }
                    val csv = remember(data, indices) { data.csvWithDetails(indices) }
                    SaveAnswerText("Save CSV", "answer.csv", "text/csv", csv)
                }
            }
            if (data.sources.isNotEmpty() && VisualPreferences.enabled(store, "sources")) {
                val handler = androidx.compose.ui.platform.LocalUriHandler.current
                var openFailed by remember(data) { mutableStateOf(false) }
                data.sources.forEach { source ->
                    TextButton(onClick = { openFailed = runCatching { handler.openUri(source.url) }.isFailure }) {
                        Text("${source.title} · ${AnswerDataset.sourceHost(source.url)}", rememberAnswerTextSweep())
                    }
                }
                if (openFailed) Text("Could not open this source.", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** One scroll container keeps headers and values aligned, including at large font scales. */
@Composable
internal fun AnswerDataTable(
    data: AnswerDataset,
    indices: List<Int>,
    sortColumn: Int,
    descending: Boolean,
    compareValues: Boolean,
    onSort: (Int) -> Unit
) {
    val numeric = remember(data) {
        data.columns.indices.map { column ->
            val values = data.rows.map { it[column] }.filter(String::isNotBlank)
            values.isNotEmpty() && values.all { AnswerDataset.number(it) != null }
        }
    }
    val series = remember(data) { data.supportsSeriesChart }
    val statistical = remember(data) { data.supportsStatisticalChart }
    // Compare only a single common-unit column. Sorting and pagination never change the domain.
    val scale = remember(data, compareValues) {
        if (compareValues && data.supportsBarChart && data.rows.count { it[1].isNotBlank() } >= 2) data.barScale() else null
    }
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)) {
        val minWidth = 112.dp * fontScale.coerceIn(1f, 2f)
        val cellWidth = if (constraints.hasBoundedWidth) maxOf(minWidth, maxWidth / data.columns.size) else minWidth
        val rowWidth = cellWidth * data.columns.size
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Row(Modifier.width(rowWidth).background(colors.primaryContainer)) {
                data.columns.forEachIndexed { index, label ->
                    val state = when {
                        sortColumn != index -> "Unsorted"
                        descending -> "Descending"
                        else -> "Ascending"
                    }
                    TextButton(
                        onClick = { onSort(index) },
                        modifier = Modifier.width(cellWidth).semantics {
                            heading()
                            stateDescription = state
                        }
                    ) {
                        val arrow = when {
                            sortColumn != index -> ""
                            descending -> " ↓"
                            else -> " ↑"
                        }
                        Text(
                            label + arrow,
                            modifier = Modifier.fillMaxWidth().then(rememberAnswerTextSweep()),
                            color = colors.onPrimaryContainer,
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = if (numeric[index]) TextAlign.End else TextAlign.Start
                        )
                    }
                }
            }
            indices.forEachIndexed { position, index ->
                val tint = if (position % 2 == 0) colors.surfaceContainerLow else colors.surfaceContainerHigh
                Column(Modifier.width(rowWidth).background(tint)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        data.rows[index].forEachIndexed { cell, raw ->
                            val value = when {
                                statistical -> data.statisticalValue(index, cell)
                                cell > 0 && series -> data.seriesValue(index, cell)
                                cell == 1 && data.units.isNotEmpty() -> data.displayedValue(index)
                                else -> raw.ifBlank { "Not available" }
                            }
                            val bar = if (cell == 1 && scale != null) AnswerDataset.number(raw) else null
                            val decoration = if (bar != null && scale != null) {
                                val start = scale.zero
                                val end = scale.position(bar)
                                val color = if (bar.signum() < 0) colors.tertiary else colors.primary
                                Modifier.drawBehind {
                                    val left = minOf(start, end) * size.width
                                    val extent = kotlin.math.abs(end - start) * size.width
                                    drawRect(color.copy(alpha = 0.13f), Offset(left, 0f), Size(extent, size.height))
                                    val x = start * size.width
                                    drawLine(colors.outline, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                                }
                            } else {
                                Modifier
                            }
                            // Keep the comparison bar outside the text mask.
                            Text(
                                value,
                                modifier = Modifier.width(cellWidth).then(decoration).padding(horizontal = 10.dp, vertical = 9.dp).then(rememberAnswerTextSweep()),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = if (cell == 0) FontWeight.Medium else FontWeight.Normal,
                                color = if (raw.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                                textAlign = if (numeric[cell]) TextAlign.End else TextAlign.Start
                            )
                        }
                    }
                    if (data.rowStatus.isNotEmpty() || !data.notes.getOrNull(index).isNullOrBlank()) {
                        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) { DatasetRowNote(data, index) }
                    }
                }
            }
        }
    }
}

/** Bind a picker result to the exact content visible when the user requested the export. */
@Composable
internal fun DatasetActionIcon(label: String, export: Boolean = false) {
    androidx.compose.material3.Icon(
        if (export) androidx.compose.material.icons.Icons.Filled.Share else androidx.compose.material.icons.Icons.Filled.Refresh,
        contentDescription = label
    )
}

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
        }) { if (mime == "text/csv") DatasetActionIcon(label, true) else Text(label) }
    }
}
