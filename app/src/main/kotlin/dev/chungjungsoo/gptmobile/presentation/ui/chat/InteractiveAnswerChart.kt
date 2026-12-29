package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import java.math.BigDecimal

private val chartSelectionSaver = listSaver<ChartSelection, Int>(
    save = { listOf(it.view.ordinal, it.first, it.second, it.column, it.order.ordinal, it.start, it.count, if (it.showAll) 1 else 0) },
    restore = {
        ChartSelection(
            ChartView.entries.getOrNull(it[0]) ?: ChartView.OVERVIEW,
            it[1],
            it[2],
            it[3],
            ChartOrder.entries.getOrNull(it[4]) ?: ChartOrder.ORIGINAL,
            it[5],
            it[6],
            it.getOrNull(7) == 1
        )
    }
)

/** Layout, selected rows and viewport belong to this answer, never to the whole chat. */
@Composable
internal fun InteractiveAnswerChart(
    original: AnswerDataset,
    onEdit: ((ChartLabels?) -> Unit)? = null,
    preferenceSource: AnswerDataset = original,
    allowExport: Boolean = true
) {
    val store = chartPreferences()
    val haptics = LocalHapticFeedback.current
    val animations = ChartAppearance.animationsEnabled(store)
    val fullscreen = original.interaction.fullscreen && VisualPreferences.enabled(store, "fullscreen")
    val identity = remember(original.rows, original.datasetId, original.type) { Triple(original.datasetId, original.type, original.rows) }
    var expanded by rememberSaveable(identity) { mutableStateOf(false) }
    var more by rememberSaveable(identity) { mutableStateOf(false) }
    var table by rememberSaveable(identity) { mutableStateOf(false) }
    var relative by rememberSaveable(identity) { mutableStateOf(false) }
    var logarithmic by rememberSaveable(identity) { mutableStateOf(false) }
    val relativeData = remember(original) { ChartTransforms.relativeToFirst(original) }
    val ranks = remember(original) { if (original.isScoreRanking()) original.rows.indices.map(original::scoreRank) else emptyList() }
    val gapData = remember(original) { original.gapFromHighest() }
    var gap by rememberSaveable(identity) { mutableStateOf(false) }
    val modes = remember(original) {
        when (original.type) {
            "stacked-bar", "stacked-area" -> listOf(original.type)
            "bars", "table" -> listOf("lollipop", "grouped-bar")
            else -> listOf("lollipop", "grouped-bar", "line", "area", "step", "sparkline")
        }
    }
    val initialMode = when (original.type) {
        "survival" -> "step"
        "bars", "table", "grouped-bar" -> "grouped-bar"
        else -> original.type
    }
    // Labels can be edited locally. Always identify saved filters by the unedited dataset.
    val preferenceKey = remember(preferenceSource) {
        val key = with(preferenceSource) { datasetId.ifBlank { title + columns + rows } }
        java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    val privateChat = LocalPrivateChat.current
    val rememberView = allowExport && !privateChat && VisualPreferences.enabled(store, "remember")
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val theme = store.getString("theme", "Adaptive").orEmpty()
    val originalLabel = when {
        original.seriesColors.isNotEmpty() -> "Original colours"
        theme != "Adaptive" && theme in VisualPreferences.themes -> theme
        else -> null
    }
    val savedPalette = if (rememberView && originalLabel == null) store.getString("chartPalette", null) else null
    var paletteName by rememberSaveable(identity, privateChat, savedPalette, originalLabel, rememberView) { mutableStateOf(savedPalette) }
    val selectedPalette = ChartPalette.from(paletteName)
    val useOriginal = paletteName == null && originalLabel != null
    fun choosePalette(choice: ChartPalette?) {
        paletteName = choice?.name
        if (rememberView && originalLabel == null && choice != null) store.edit().putString("chartPalette", choice.name).apply()
    }
    val allMask = (1 shl (original.columns.size - 1)) - 1
    var style by rememberSaveable(identity) {
        mutableStateOf(if (rememberView) store.getString("mode:$preferenceKey", null) ?: initialMode else initialMode)
    }
    var mask by rememberSaveable(identity) {
        mutableIntStateOf(if (rememberView) store.getInt("mask:$preferenceKey", allMask) else allMask)
    }
    val mode = style.takeIf { it in modes } ?: initialMode
    val visibleMask = mask.takeIf { it in 1..allMask && original.interaction.legendToggle } ?: allMask
    // The first visible measure may be different after a saved legend filter.
    var state by rememberSaveable(identity, stateSaver = chartSelectionSaver) {
        mutableStateOf(ChartSelection(column = visibleMask.countTrailingZeroBits() + 1))
    }
    val selection = state.bounded(original)
    val showGap = gap && !relative && !table && selection.view == ChartView.OVERVIEW && gapData != null
    val source = when {
        showGap -> requireNotNull(gapData)
        relative && !table -> relativeData ?: original
        else -> original
    }
    // Preserve explicit series colours and accessibility themes until the reader picks another palette.
    val data = remember(source, useOriginal, dark, theme) {
        when {
            useOriginal && source.seriesColors.isEmpty() -> {
                val legacy = ChartAppearance.colors(theme, dark).take(source.columns.lastIndex)
                source.copy(seriesColors = legacy.map { "#" + (it.toArgb() and 0xFFFFFF).toString(16).padStart(6, '0') })
            }
            !useOriginal && source.seriesColors.isNotEmpty() -> source.copy(seriesColors = emptyList())
            else -> source
        }
    }
    fun saveStyle(next: String, nextMask: Int) {
        style = next
        mask = nextMask
        if (!rememberView) return
        val editor = store.edit()
        val keys = store.all.keys.filter { it.startsWith("mode:") }
        if (keys.size >= 100 && "mode:$preferenceKey" !in keys) {
            val oldest = keys.first().substringAfter(':')
            editor.remove("mode:$oldest").remove("mask:$oldest")
        }
        editor.putString("mode:$preferenceKey", next).putInt("mask:$preferenceKey", nextMask).apply()
    }
    fun change(next: ChartSelection) {
        if (next.first != selection.first && store.getBoolean("haptics", false)) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        state = next.bounded(data)
    }
    fun switchTo(view: ChartView) {
        table = false
        more = false
        change(selection.copy(view = view))
        if (view == ChartView.SPOTLIGHT) {
            val bit = 1 shl (selection.column - 1)
            if ((bit and visibleMask) == 0) saveStyle(mode, visibleMask or bit)
        }
    }
    val spotlight = selection.view == ChartView.SPOTLIGHT
    val compare = selection.view == ChartView.HEAD_TO_HEAD
    val orderSource = if (showGap) original else data
    val ordered = remember(orderSource, selection.order, selection.column) { selection.orderedRows(orderSource) }
    val indices = selection.visibleRows(ordered)
    val active = if (spotlight) {
        (1 until data.columns.size).filter { visibleMask and (1 shl (it - 1)) != 0 }
    } else {
        listOf(selection.column)
    }
    val exportMode = when (selection.view) {
        ChartView.OVERVIEW -> "overview"
        ChartView.SPOTLIGHT -> mode
        ChartView.HEAD_TO_HEAD -> "head-to-head"
    }
    // Keep all dates for stable panning, but let only visible series set the axis.
    val visibleData = remember(data, active) {
        if (active.size == data.columns.lastIndex) data else chartExportWindow(data, data.rows.indices.toList(), active)
    }
    val scale = remember(visibleData, exportMode) {
        when {
            exportMode in setOf("stacked-bar", "stacked-area") -> {
                val high = visibleData.rows.maxOf { row ->
                    row.drop(1).mapNotNull(AnswerDataset::number).fold(BigDecimal.ZERO, BigDecimal::add)
                }
                AnswerBarScale(BigDecimal.ZERO, high)
            }
            else -> ChartTransforms.linearScale(visibleData, exportMode)
        }
    }
    val palette = remember(data.seriesColors, selectedPalette, dark, data.columns.size) {
        if (data.seriesColors.isEmpty()) {
            List(data.columns.lastIndex) { selectedPalette.colors(it, dark).last() }
        } else {
            data.seriesColors.map { Color(("FF" + it.drop(1)).toLong(16)) }
        }
    }
    val logAllowed = remember(visibleData, mode, relative) {
        !relative && mode in setOf("line", "step", "sparkline", "area") && ChartTransforms.supportsLog(visibleData)
    }
    val log = spotlight && logarithmic && logAllowed
    val dated = remember(data) { data.rows.all { runCatching { java.time.LocalDate.parse(it.first()) }.isSuccess } }
    fun chooseStyle(option: String) {
        switchTo(ChartView.SPOTLIGHT)
        saveStyle(option, visibleMask or (1 shl (selection.column - 1)))
        logarithmic = false
    }

    @Composable
    fun Body(full: Boolean) {
        // Keep the chat scroll position while only the dialog exposes chart controls.
        Column(
            modifier = if (!full && expanded && fullscreen) Modifier.clearAndSetSemantics {} else Modifier,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!table) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ChartPaletteMenu(selectedPalette, originalLabel, useOriginal, ::choosePalette)
                }
            }
            ChartViewSwitcher(selection.view, animations, ::switchTo)
            if (table) {
                ChartTable(original, allowExport)
            } else {
                if (!spotlight && data.columns.size > 2) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (1 until data.columns.size).forEach { column ->
                            FilterChip(
                                selected = column == selection.column,
                                onClick = { change(selection.copy(column = column)) },
                                label = { Text(data.columns[column], rememberAnswerTextSweep()) }
                            )
                        }
                    }
                } else if (compare && !data.columns[1].equals(data.chartUnit(), ignoreCase = true)) {
                    Text(data.columns[1], rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (relative) {
                    FilterChip(selected = true, onClick = { relative = false }, label = { Text("Change from first (%)") })
                }
                when (selection.view) {
                    ChartView.OVERVIEW -> ChartOverview(
                        data, selection, indices, ordered, scale, animations, showGap, ranks,
                        onGap = if (gapData == null || relative) null else { enabled -> gap = enabled },
                        onChange = ::change
                    )
                    ChartView.HEAD_TO_HEAD -> HeadToHeadChart(data, selection, scale, animations, ::change)
                    ChartView.SPOTLIGHT -> {
                        val summary = remember(visibleData, mode, indices) { ChartTransforms.trendSummary(visibleData, mode, indices.first(), indices.last()) }
                        if (summary != null) TrendComparison(summary)
                        // A filtered multi-series chart still uses the original measure's colour.
                        val colourByRow = data.columns.size == 2 && data.seriesColors.isEmpty() && mode in setOf("grouped-bar", "lollipop")
                        val accent = if (colourByRow) selectedPalette.colors(selection.first, dark).last() else palette[selection.column - 1]
                        SpotlightReadout(data, active, selection, accent) { change(selection.select(it)) }
                        SpotlightPlot(
                            visibleData, mode, indices, scale,
                            active.map { palette[it - 1] },
                            selection.first, full, log,
                            onSelect = { change(selection.select(it)) },
                            onResize = { change(selection.copy(count = it)) },
                            colourByRow = colourByRow
                        )
                        SpotlightScrubber(data, selection, accent, ::change)
                        if (data.columns.size > 2) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                (1 until data.columns.size).forEach { column ->
                                    val bit = 1 shl (column - 1)
                                    FilterChip(
                                        selected = column in active,
                                        enabled = data.interaction.legendToggle && (column !in active || active.size > 1),
                                        onClick = {
                                            val result = visibleMask xor bit
                                            val focus = when {
                                                column !in active -> column
                                                column == selection.column -> active.first { it != column }
                                                else -> selection.column
                                            }
                                            change(selection.copy(column = focus))
                                            saveStyle(mode, result)
                                        },
                                        label = { Text(data.columns[column], rememberAnswerTextSweep(), color = ChartAppearance.readable(palette[column - 1], dark)) }
                                    )
                                }
                            }
                        }
                        if (!more && "lollipop" in modes) {
                            ChartStyleChips((modes.take(2) + mode).distinct(), mode, ::chooseStyle)
                        }
                        if (data.interaction.pan && indices.size < data.rows.size) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                val prev = (selection.start - selection.count).coerceAtLeast(0)
                                val next = minOf(data.rows.lastIndex, indices.last() + 1)
                                TextButton(onClick = { change(selection.select(prev).copy(start = prev)) }, enabled = selection.start > 0) { Text("Previous") }
                                TextButton(onClick = { change(selection.select(next).copy(start = next)) }, enabled = indices.last() < data.rows.lastIndex) { Text("Next") }
                            }
                        }
                    }
                }
                val selectedRows = if (compare) selection.pair() else listOf(selection.first)
                selectedRows.forEach { row ->
                    if (compare && (!data.notes.getOrNull(row).isNullOrBlank() || !data.rowSources.getOrNull(row).isNullOrEmpty())) {
                        Text(data.rows[row].first(), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium)
                    }
                    DatasetRowNote(data, row, showStatus = false)
                    if (data.rowSources.isNotEmpty() && VisualPreferences.enabled(store, "sources")) {
                        val handler = LocalUriHandler.current
                        data.rowSources[row].forEach { sourceIndex ->
                            val source = data.sources[sourceIndex]
                            TextButton(onClick = { runCatching { handler.openUri(source.url) } }) { Text(source.title, rememberAnswerTextSweep()) }
                        }
                    }
                }
                if (LocalChartQuestion.current != null) {
                    HorizontalDivider()
                    AskAboutChartPoint(if (showGap) original else data, selection.first, selectedRows.getOrNull(1), active)
                }
            }
            Row(Modifier.fillMaxWidth().testTag("chart_toolbar"), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    if (data.interaction.tableView) {
                        TextButton(onClick = {
                            table = !table
                            more = false
                        }) { DatasetActionIcon(if (table) "View chart" else "View table") }
                    }
                    TextButton(onClick = { more = !more }) { Text(if (more) "Less" else "More") }
                }
                if (fullscreen || full) {
                    IconButton(onClick = { expanded = !full }) {
                        Icon(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (full) "Close" else "Fullscreen")
                    }
                }
            }
            if (more) {
                if (!table) {
                    Text("Spotlight style", style = MaterialTheme.typography.labelMedium)
                    ChartStyleChips(modes, mode.takeIf { spotlight }, ::chooseStyle)
                    if (spotlight && selection.first > 0 && mode != "grouped-bar") {
                        active.forEach { column ->
                            val previous = AnswerDataset.number(data.rows[selection.first - 1][column])
                            val current = AnswerDataset.number(data.rows[selection.first][column])
                            if (previous != null && current != null) {
                                val delta = (current - previous).stripTrailingZeros().toPlainString()
                                val unit = if (data.chartUnit() == "%") "percentage points" else data.chartUnit()
                                Text("${data.columns[column]} change from ${data.rows[selection.first - 1][0]}: $delta $unit".trim(), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (relativeData != null) {
                            FilterChip(selected = relative, onClick = {
                                gap = false
                                relative = !relative
                                logarithmic = false
                            }, label = { Text("Relative %") })
                        }
                        if (spotlight && logAllowed) {
                            FilterChip(selected = logarithmic, onClick = { logarithmic = !logarithmic }, label = { Text("Log scale") })
                        }
                        if (spotlight && data.interaction.zoom) {
                            TextButton(onClick = { change(selection.copy(count = selection.count / 2)) }, enabled = selection.count > 1) { Text("Zoom in") }
                            TextButton(onClick = { change(selection.copy(count = selection.count * 2)) }, enabled = selection.count < data.rows.size) { Text("Zoom out") }
                            if (dated) {
                                listOf(7, 30, data.rows.size).forEachIndexed { index, size ->
                                    TextButton(onClick = {
                                        val offset = (data.rows.size - size).coerceAtLeast(0)
                                        change(selection.select(offset).copy(start = offset, count = size))
                                    }) { Text(if (index == 2) "All dates" else "Latest $size") }
                                }
                            }
                        }
                        TextButton(onClick = {
                            relative = false
                            gap = false
                            logarithmic = false
                            change(ChartSelection())
                            saveStyle(initialMode, allMask)
                        }) { Text("Reset view") }
                    }
                }
                if (onEdit != null) EditChartLabels(original, onEdit)
                if (allowExport && !table && !log && exportMode in setOf("overview", "head-to-head", "grouped-bar", "line", "step", "sparkline", "lollipop") && (!compare || indices.size == 2)) {
                    ChartExportController(data, exportMode, indices, active, scale, ordered, relative, chartPalette = selectedPalette)
                } else if (allowExport && !table) {
                    val csv = remember(data, indices, active, relative) {
                        chartExportWindow(data, indices, active).forChartSpreadsheet(relative).csvWithDetails(indices.indices.toList())
                    }
                    SaveAnswerText("Save CSV", "chart.csv", "text/csv", csv)
                }
            }
        }
    }
    CompositionLocalProvider(LocalChartPalette provides selectedPalette) { Body(false) }
    if (expanded && fullscreen) {
        WithoutResponseSelection {
            Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text(original.title, style = MaterialTheme.typography.titleLarge)
                        if (original.caption.isNotBlank()) Text(original.caption, style = MaterialTheme.typography.bodySmall)
                        if (original.dataStatus.isNotBlank()) Text(original.dataStatus, style = MaterialTheme.typography.bodySmall)
                        CompositionLocalProvider(LocalChartPalette provides selectedPalette) { Body(true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartStyleChips(modes: List<String>, mode: String?, onMode: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        modes.forEach { option ->
            FilterChip(
                selected = mode == option,
                onClick = { onMode(option) },
                label = { Text(if (option == "grouped-bar") "Bars" else option.replace('-', ' ').replaceFirstChar { it.uppercase() }) }
            )
        }
    }
}

@Composable
private fun ChartTable(data: AnswerDataset, allowExport: Boolean) {
    var sortColumn by rememberSaveable { mutableIntStateOf(-1) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableIntStateOf(8) }
    val indices = remember(data, sortColumn, descending) { data.orderedIndices(sortColumn, descending) }
    val store = chartPreferences()
    val compareValues = VisualPreferences.enabled(store, "automatic") && VisualPreferences.enabled(store, "preferGraphs") && store.getString("frequency", "Rich") != "Minimal"
    AnswerDataTable(data, indices.take(limit), sortColumn, descending, compareValues) { column ->
        descending = column == sortColumn && !descending
        sortColumn = column
    }
    if (limit < indices.size) TextButton(onClick = { limit += 8 }) { Text("Show more rows (${indices.size - limit} remaining)") }
    if (allowExport) {
        val csv = remember(data, indices) { data.csvWithDetails(indices) }
        SaveAnswerText("Save CSV", "answer.csv", "text/csv", csv)
    }
}

@Composable
private fun TrendComparison(summary: ChartTransforms.TrendSummary) {
    Surface(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary.description },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(summary.interval, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium)
            Text(summary.values, rememberAnswerTextSweep(), style = MaterialTheme.typography.titleLarge)
            Text(summary.change, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelLarge)
        }
    }
}
