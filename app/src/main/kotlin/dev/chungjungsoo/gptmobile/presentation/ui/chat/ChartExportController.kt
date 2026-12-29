package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.data.github.GitHubSummaryWorkbook
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chart exports are independent of GitHub's recorded-check table. */
@Composable
internal fun ChartExportController(
    data: AnswerDataset,
    mode: String,
    indices: List<Int>,
    active: List<Int>,
    scale: AnswerBarScale,
    ordered: List<Int>,
    relative: Boolean,
    chartPalette: ChartPalette = ChartPalette.SPECTRUM
) {
    val filtered = indices.size != data.rows.size || active.size != data.columns.size - 1
    var all by remember(data, indices, active, mode) { mutableStateOf(false) }
    if (filtered && mode != "head-to-head") {
        Row(androidx.compose.ui.Modifier.horizontalScroll(rememberScrollState())) {
            FilterChip(selected = !all, onClick = { all = false }, label = { Text("Export visible data") })
            FilterChip(selected = all, onClick = { all = true }, label = { Text("Export all data") })
        }
    }
    val export = remember(data, mode, indices, active, all, ordered) {
        chartExportScope(data, mode, indices, active, all, ordered)
    }
    val exportScale = remember(export, mode, all, scale) {
        if (all) ChartTransforms.linearScale(export, mode) else scale
    }
    val spreadsheet = remember(export, relative) { export.forChartSpreadsheet(relative) }
    val csv = remember(spreadsheet) { spreadsheet.csvWithDetails(spreadsheet.rows.indices.toList()) }
    val ink = remember(data, mode, indices, active, ordered, all, chartPalette) {
        val complete = all && mode != "head-to-head"
        val rows = when {
            !complete -> indices
            mode != "overview" -> data.rows.indices.toList()
            indices.size == data.rows.size -> indices
            else -> ordered
        }
        val columns = if (complete) (1 until data.columns.size).toList() else active
        val colourByRow = data.columns.size == 2 || mode == "overview" || mode == "head-to-head"
        ChartExportInk(chartPalette, rows.toList(), columns.toList(), colourByRow)
    }
    val png = rememberChartExport("PNG", "image/png", export, mode, exportScale, ink)
    val svg = rememberChartExport("SVG", "image/svg+xml", export, mode, exportScale, ink)
    val xlsx = rememberChartExport("XLSX", GitHubSummaryWorkbook.MIME_TYPE, spreadsheet, mode, exportScale, ink)
    Row(androidx.compose.ui.Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = png) { Text("Save PNG") }
        TextButton(onClick = svg) { Text("Save SVG") }
        TextButton(onClick = xlsx) { Text("Save XLSX") }
        SaveAnswerText("Save CSV", "chart.csv", "text/csv", csv)
    }
}

/** CSV and XLSX omit the chart title that distinguishes relative changes from raw percentages. */
internal fun AnswerDataset.forChartSpreadsheet(relative: Boolean): AnswerDataset =
    if (relative) copy(valueUnit = "% change from first observation") else this

/** Overview can sort across pages. Spotlight keeps the original sequence even after a view switch. */
internal fun chartExportScope(
    data: AnswerDataset,
    mode: String,
    indices: List<Int>,
    active: List<Int>,
    all: Boolean,
    ordered: List<Int> = data.rows.indices.toList()
): AnswerDataset {
    if (!all || mode == "head-to-head") return chartExportWindow(data, indices, active)
    if (mode != "overview") return data
    val rows = if (indices.size == data.rows.size) indices else ordered
    return chartExportWindow(data, rows, (1 until data.columns.size).toList())
}

internal fun chartExportWindow(data: AnswerDataset, indices: List<Int>, active: List<Int>): AnswerDataset {
    require(indices.isNotEmpty() && active.isNotEmpty() && active.all { it in 1 until data.columns.size })
    val columns = listOf(0) + active
    return data.copy(
        columns = columns.map(data.columns::get),
        rows = indices.map { row -> columns.map(data.rows[row]::get) },
        units = indices.mapNotNull(data.units::getOrNull),
        notes = indices.mapNotNull(data.notes::getOrNull),
        rowSources = indices.mapNotNull(data.rowSources::getOrNull),
        rowStatus = indices.mapNotNull(data.rowStatus::getOrNull),
        seriesColors = active.mapNotNull { data.seriesColors.getOrNull(it - 1) }
    )
}

/** Coordinates refer to the source before filtering, sorting, zoom or comparison. */
internal data class ChartExportInk(
    val palette: ChartPalette = ChartPalette.SPECTRUM,
    val rows: List<Int> = emptyList(),
    val columns: List<Int> = emptyList(),
    val perRow: Boolean = true
) {
    fun gradient(data: AnswerDataset, column: Int, row: Int? = null): Pair<Int, Int> {
        data.seriesColors.getOrNull(column - 1)?.let {
            val explicit = it.drop(1).toInt(16) or 0xff000000.toInt()
            return explicit to explicit
        }
        val index = if (perRow && row != null && data.columns.size == 2) {
            rows.getOrNull(row) ?: row
        } else {
            (columns.getOrNull(column - 1) ?: column) - 1
        }
        val colors = palette.colors(index, dark = false)
        return colors.first().toArgb() to colors.last().toArgb()
    }
}

/** Never redirect a picker callback to a newer answer. A lost in-memory request must be restarted. */
internal class ChartExportRequest(
    source: AnswerDataset,
    private val mode: String,
    private val scale: AnswerBarScale = ChartTransforms.linearScale(source, mode),
    private val ink: ChartExportInk = ChartExportInk()
) {
    private val data = source.copy(
        columns = source.columns.toList(),
        rows = source.rows.map { it.toList() },
        units = source.units.toList(),
        notes = source.notes.toList(),
        rowStatus = source.rowStatus.toList(),
        seriesColors = source.seriesColors.toList()
    )

    fun write(format: String, output: OutputStream) {
        when (format) {
            "XLSX" -> {
                val headers = data.detailColumns()
                val rows = data.rows.mapIndexed { index, row -> row + data.detailsAt(index) }
                GitHubSummaryWorkbook.writeRows(output, headers, rows, "Chart data")
            }
            "SVG" -> output.write(ChartExport.svg(data, mode, scale, ink).toByteArray(Charsets.UTF_8))
            "PNG" -> output.write(ChartExport.png(data, mode, scale, ink))
            else -> error("Unsupported chart format")
        }
    }
}

@Composable
private fun rememberChartExport(format: String, mime: String, data: AnswerDataset, mode: String, scale: AnswerBarScale, ink: ChartExportInk): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ChartExportRequest?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val request = pending
        pending = null
        if (uri != null && request == null) {
            Toast.makeText(context, "Chart export expired. Please save again.", Toast.LENGTH_SHORT).show()
        } else if (uri != null && request != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                            request.write(format, output)
                        } ?: error("Document unavailable")
                    }.isSuccess
                }
                Toast.makeText(context, if (saved) "Chart saved" else "Could not save chart", Toast.LENGTH_SHORT).show()
            }
        }
    }
    return launch@{
        if (pending != null) return@launch
        pending = ChartExportRequest(data, mode, scale, ink)
        try {
            launcher.launch("chart.${format.lowercase()}")
        } catch (_: android.content.ActivityNotFoundException) {
            pending = null
            Toast.makeText(context, "No document picker available", Toast.LENGTH_SHORT).show()
        }
    }
}

/** Shared geometry keeps the raster and vector exports consistent. */
internal object ChartExport {
    private data class Mark(
        val kind: String,
        val x: Float,
        val y: Float,
        val a: Float,
        val b: Float,
        val color: Int,
        val text: String = "",
        val fontSize: Int = 24,
        val centered: Boolean = false,
        val bold: Boolean = false,
        val sweep: Float = 0f,
        val strokeWidth: Float = 3f,
        val endColor: Int? = null,
        val dashed: Boolean = false
    )
    private const val WIDTH = 1200
    private const val HEIGHT = 720
    private const val ARC_WIDTH = 24f
    private const val TRACK = 0xFFE2E8F0.toInt()

    private fun wrap(label: String, limit: Int): List<String> = buildList {
        var rest = label.trim()
        while (rest.isNotEmpty()) {
            val end = rest.offsetByCodePoints(0, minOf(limit, rest.codePointCount(0, rest.length)))
            val split = if (end == rest.length) end else rest.lastIndexOf(' ', end).takeIf { it >= end * 3 / 4 } ?: end
            add(rest.take(split))
            rest = rest.drop(split).trimStart()
        }
    }

    private fun shortLabel(text: String, width: Float, font: Int): String {
        val glyph = if (text.all { it.code < 128 }) .68f else 1f
        val limit = (width / (glyph * font)).toInt().coerceAtLeast(2)
        if (text.codePointCount(0, text.length) <= limit) return text
        return text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…"
    }

    private fun MutableList<Mark>.overview(data: AnswerDataset, scale: AnswerBarScale, top: Float, ink: Int, tones: ChartExportInk) {
        require(data.rows.size in 1..64 && data.columns.size in 2..8)
        val single = data.columns.size == 2
        val cell = 760f / (data.columns.size - 1)
        val width = if (single) 492f else cell - 16f
        val headers = data.exportColumns()
        val rowHeight = ((HEIGHT - top - 70f) / data.rows.size).coerceIn(48f, 74f)
        add(Mark("text", 70f, top, 0f, 0f, ink, shortLabel(headers.first(), 270f, 20), 20, bold = true))
        for (column in 1 until data.columns.size) {
            val x = 370f + cell * (column - 1)
            val color = tones.gradient(data, column).first
            val font = if (single) 20 else 16
            add(Mark("text", x, top, 0f, 0f, color, shortLabel(headers[column], cell - 8f, font), font, bold = true))
            val zero = x + width * scale.zero
            data.rows.forEachIndexed { index, row ->
                val y = top + 14f + (index + .5f) * rowHeight
                if (column == 1) {
                    val status = data.rowStatus.getOrNull(index)
                    add(Mark("text", 70f, y + if (status == null) 7f else -2f, 0f, 0f, ink, shortLabel(row.first(), 280f, 20), 20))
                    if (status != null) add(Mark("text", 70f, y + 17f, 0f, 0f, ink, status, 15))
                }
                val value = AnswerDataset.number(row[column])
                val barY = y - if (single) 9f else 17f
                val barHeight = if (single) 18f else 10f
                add(Mark("rect", x, barY, width, barHeight, TRACK))
                if (value != null && value.signum() != 0) {
                    val end = x + width * scale.position(value)
                    val (start, finish) = tones.gradient(data, column, index)
                    add(Mark("rect", minOf(zero, end), barY, abs(end - zero), barHeight, start, endColor = finish))
                }
                add(Mark("line", zero, barY - 2f, zero, barY + barHeight + 2f, ink))
                val raw = row[column].ifBlank { "Not available" }
                val valueWidth = if (single) 244f else width
                val size = (valueWidth / (.63f * raw.length)).toInt().coerceIn(1, if (single) 22 else 17)
                val valueX = if (single) x + width + 24f else x
                add(Mark("text", valueX, y + if (single) 7f else 14f, 0f, 0f, ink, raw, size, bold = true))
            }
        }
    }

    private fun MutableList<Mark>.comparison(data: AnswerDataset, scale: AnswerBarScale, top: Float, ink: Int, unit: String, tones: ChartExportInk) {
        require(data.rows.size == 2 && data.columns.size == 2)
        val cx = 320f
        val cy = top + 275f
        val values = data.rows.map { AnswerDataset.number(it[1]) }
        val start = 135f + 270f * scale.zero
        val header = data.exportColumns()[1]
        wrap(header, 24).forEachIndexed { i, line ->
            add(Mark("text", 620f, top + 34f + i * 26f, 0f, 0f, ink, line, 20, bold = true))
        }
        data.rows.forEachIndexed { index, row ->
            val radius = 230f - 42f * index
            val color = tones.gradient(data, 1, index).first
            add(Mark("arc", cx, cy, radius, 135f, TRACK, sweep = 270f))
            values[index]?.let { value ->
                val extent = 270f * (scale.position(value) - scale.zero)
                if (extent != 0f) add(Mark("arc", cx, cy, radius, start, color, sweep = extent))
            }
            val y = top + 220f + 126f * index
            add(Mark("rect", 620f, y - 18f, 20f, 20f, color))
            add(Mark("text", 654f, y, 0f, 0f, ink, shortLabel(row.first(), 476f, 22), 22))
            val raw = row[1].ifBlank { "Not available" }
            val font = (476f / (.63f * raw.length)).toInt().coerceIn(1, 34)
            add(Mark("text", 654f, y + 46f, 0f, 0f, color, raw, font, bold = true))
            data.rowStatus.getOrNull(index)?.let { add(Mark("text", 654f, y + 70f, 0f, 0f, ink, it, 18)) }
        }
        val difference = values[0]?.let { first -> values[1]?.let { second -> (first - second).abs().stripTrailingZeros() } }
        val label = difference?.toPlainString() ?: "Not available"
        val font = (300f / (.63f * label.length)).toInt().coerceIn(1, 54)
        add(Mark("text", cx, cy - 48f, 0f, 0f, ink, "Difference", 23, centered = true))
        add(Mark("text", cx, cy + 14f, 0f, 0f, ink, label, font, centered = true, bold = true))
        if (difference != null && unit.isNotBlank()) {
            val suffix = if (unit == "%") {
                if (difference.compareTo(java.math.BigDecimal.ONE) == 0) "percentage point" else "percentage points"
            } else {
                unit
            }
            wrap(suffix, 17).forEachIndexed { i, line ->
                add(Mark("text", cx, cy + 52f + 24f * i, 0f, 0f, ink, line, 18, centered = true))
            }
        }
    }

    private fun marks(data: AnswerDataset, mode: String, scale: AnswerBarScale, tones: ChartExportInk): List<Mark> = buildList {
        val left = 70f
        val width = 1060f
        val ink = 0xFF172033.toInt()
        val muted = 0xFF475569.toInt()
        val single = data.columns.size == 2
        val shortTrend = mode in setOf("line", "step", "sparkline") && data.rows.size <= 8
        val categories = mode in setOf("grouped-bar", "lollipop")
        val shortCategories = categories && data.rows.size <= 10
        val labelValues = single && (shortTrend || shortCategories)
        var headerY = 14f
        fun header(text: String, fontSize: Int, bold: Boolean = false) {
            val glyphWidth = if (text.all { it.code < 128 || it == '·' }) .66f else 1f
            wrap(text, (width / (fontSize * glyphWidth)).toInt()).forEach { line ->
                headerY += fontSize + 7f
                add(Mark("text", left, headerY, 0f, 0f, if (bold) ink else muted, line, fontSize, bold = bold))
            }
        }
        header(data.title, 29, bold = true)
        val unit = data.valueUnit.ifBlank { data.units.firstOrNull().orEmpty() }
        header(ChartTransforms.scaleLabel(scale, unit), 20)
        header(data.dataStatus, 18)
        if (mode in setOf("line", "area", "step", "sparkline") && data.rows.indices.any(data::isProjected)) {
            header("Dashed line · Projected values", 18)
        }
        if (mode == "overview") {
            overview(data, scale, headerY + 42f, ink, tones)
            return@buildList
        }
        if (mode == "head-to-head") {
            comparison(data, scale, headerY + 12f, ink, unit, tones)
            return@buildList
        }
        val top = headerY + if (labelValues) 52f else 24f
        val hasStatuses = shortCategories && data.rowStatus.isNotEmpty()
        val height = (if (hasStatuses) 520f else 540f) - top
        fun y(value: Float) = top + height * (1f - value)
        val positions = ChartTransforms.xPositions(data, mode, data.rows.indices.toList())
        fun x(i: Int) = left + width * positions[i]
        fun fits(i: Int, label: String, fontSize: Int): Boolean {
            val before = if (i == 0) 2 * (x(i) - left) else x(i) - x(i - 1)
            val after = if (i == data.rows.lastIndex) 2 * (left + width - x(i)) else x(i + 1) - x(i)
            val glyphWidth = if (label.all { it in "0123456789.-/" }) .68f else 1.05f
            return label.codePointCount(0, label.length) * fontSize * glyphWidth <= minOf(before, after) - 12f
        }
        for (i in 0..4) add(Mark("line", left, y(i / 4f), left + width, y(i / 4f), 0xFFD6DCE5.toInt()))
        val zero = y(scale.zero)
        val seriesCount = data.columns.size - 1
        val cell = width / data.rows.size
        val radius = if (mode == "lollipop") minOf(4f, cell * .32f / seriesCount) else 4f
        for (col in 1 until data.columns.size) {
            val color = tones.gradient(data, col).first
            val offset = if (mode == "lollipop") (col - 1 - (seriesCount - 1) / 2f) * cell * .75f / seriesCount else 0f
            val label = data.exportColumns()[col]
            val xLegend = left + ((col - 1) % 3) * 360f
            val yLegend = 615f + ((col - 1) / 3) * 36f
            add(Mark("rect", xLegend, yLegend - 17f, 18f, 18f, color))
            if (single) {
                wrap(label, 46).forEachIndexed { line, text ->
                    add(Mark("text", xLegend + 26f, yLegend + 28f * line, 0f, 0f, ink, text, 22))
                }
            } else {
                add(Mark("text", xLegend + 26f, yLegend, 0f, 0f, ink, label.take(23) + if (label.length > 23) "…" else ""))
            }
            var previous: Pair<Float, Float>? = null
            data.rows.forEachIndexed { index, row ->
                val value = AnswerDataset.number(row[col])
                if (value == null) {
                    previous = null
                } else {
                    val px = x(index) + offset
                    val py = y(scale.position(value))
                    val (start, finish) = tones.gradient(data, col, index)
                    val mark = if (mode == "lollipop") start else color
                    if (mode == "grouped-bar") {
                        val bar = cell * .76f / seriesCount
                        add(Mark("rect", px - cell * .38f + (col - 1) * bar + bar * .05f, minOf(zero, py), bar * .9f, abs(zero - py), start, endColor = finish))
                    } else {
                        if (mode == "lollipop") add(Mark("line", px, zero, px, py, mark, strokeWidth = minOf(3f, radius)))
                        previous?.let { (oldX, oldY) ->
                            val projected = data.isProjected(index - 1) || data.isProjected(index)
                            if (mode == "step") {
                                add(Mark("line", oldX, oldY, px, oldY, color, dashed = projected))
                                add(Mark("line", px, oldY, px, py, color, dashed = projected))
                            } else if (mode != "lollipop") {
                                add(Mark("line", oldX, oldY, px, py, color, dashed = projected))
                            }
                        }
                        add(Mark("circle", px, py, radius, 0f, mark))
                    }
                    previous = px to py
                }
            }
        }
        // Keep exact labels when they fit, and leave crowded observations to the table.
        if (labelValues) {
            data.rows.forEachIndexed { i, row ->
                val value = AnswerDataset.number(row[1]) ?: return@forEachIndexed
                if (!fits(i, row[1], 22)) return@forEachIndexed
                val pointY = y(scale.position(value))
                val labelWidth = row[1].length * 14f + 8f

                // Keep label backgrounds clear of a rising segment on either side.
                fun rise(other: Int): Float {
                    val next = data.rows.getOrNull(other)?.get(1)?.let(AnswerDataset::number) ?: return 0f
                    val dy = pointY - y(scale.position(next))
                    if (mode == "step") return if (other < i) dy else 0f
                    return dy * labelWidth / (2f * abs(x(i) - x(other)))
                }
                val offset = if (categories) 16f else maxOf(16f, 9f + maxOf(rise(i - 1), rise(i + 1)))
                if (offset > 46f) return@forEachIndexed
                val labelY = pointY - offset
                add(Mark("rect", x(i) - labelWidth / 2, labelY - 21f, labelWidth, 25f, 0xFFFFFFFF.toInt()))
                add(Mark("text", x(i), labelY, 0f, 0f, ink, row[1], 22, centered = true, bold = true))
            }
        }
        if (shortCategories) {
            // Centre every label on its own bar group. Reserve a second line for evidence status.
            data.rows.forEachIndexed { i, row ->
                val status = data.rowStatus.getOrNull(i)
                val title = shortLabel(row[0], cell - 16f, 20)
                add(Mark("text", x(i), if (hasStatuses) 552f else 574f, 0f, 0f, muted, title, 20, centered = true))
                if (status != null) add(Mark("text", x(i), 575f, 0f, 0f, muted, status, 15, centered = true))
            }
        } else if (shortTrend && data.rows.indices.all { fits(it, data.rows[it][0], 20) }) {
            data.rows.forEachIndexed { i, row ->
                add(Mark("text", x(i), 574f, 0f, 0f, muted, row[0], 20, centered = true))
            }
        } else {
            add(Mark("text", left, 574f, 0f, 0f, muted, data.rows.first()[0]))
            if (data.rows.size > 1) add(Mark("text", left + width * .75f, 574f, 0f, 0f, muted, data.rows.last()[0]))
        }
    }

    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun height(marks: List<Mark>, mode: String): Int {
        if (mode != "overview" && mode != "head-to-head") return HEIGHT
        val bottom = marks.maxOf { it.y + if (it.kind == "arc") it.a else 0f }
        return (bottom.toInt() + 40).coerceIn(HEIGHT, 4096)
    }

    private fun arcPath(mark: Mark): String {
        fun point(angle: Float): String {
            val radians = Math.toRadians(angle.toDouble())
            return "${mark.x + mark.a * cos(radians).toFloat()} ${mark.y + mark.a * sin(radians).toFloat()}"
        }
        val large = if (abs(mark.sweep) > 180f) 1 else 0
        val clockwise = if (mark.sweep > 0f) 1 else 0
        return "M ${point(mark.b)} A ${mark.a} ${mark.a} 0 $large $clockwise ${point(mark.b + mark.sweep)}"
    }

    fun svg(data: AnswerDataset, mode: String, scale: AnswerBarScale, tones: ChartExportInk = ChartExportInk()): String = buildString {
        val drawing = marks(data, mode, scale, tones)
        val height = height(drawing, mode)
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $WIDTH $height\" font-family=\"Arial, sans-serif\"><rect width=\"100%\" height=\"100%\" fill=\"white\"/>")
        drawing.forEachIndexed { index, m ->
            val start = "#%06x".format(m.color and 0xffffff)
            val c = if (m.endColor != null && m.endColor != m.color && m.a > 0f && m.b > 0f) {
                val end = "#%06x".format(m.endColor and 0xffffff)
                val direction = if (mode == "overview") "" else " x2=\"0%\" y2=\"100%\""
                append("""<defs><linearGradient id="bar$index"$direction><stop stop-color="$start"/><stop offset="100%" stop-color="$end"/></linearGradient></defs>""")
                "url(#bar$index)"
            } else {
                start
            }
            val dash = if (m.dashed) " stroke-dasharray=\"12 8\"" else ""
            when (m.kind) {
                "line" -> append("<line x1=\"${m.x}\" y1=\"${m.y}\" x2=\"${m.a}\" y2=\"${m.b}\" stroke=\"$c\" stroke-width=\"${m.strokeWidth}\"$dash/>")
                "rect" -> append("<rect x=\"${m.x}\" y=\"${m.y}\" width=\"${m.a}\" height=\"${m.b}\" fill=\"$c\"/>")
                "circle" -> append("<circle cx=\"${m.x}\" cy=\"${m.y}\" r=\"${m.a}\" fill=\"$c\"/>")
                "arc" -> append("<path d=\"${arcPath(m)}\" fill=\"none\" stroke=\"$c\" stroke-width=\"$ARC_WIDTH\" stroke-linecap=\"round\"/>")
                "text" -> {
                    append("<text x=\"${m.x}\" y=\"${m.y}\" font-size=\"${m.fontSize}\" fill=\"$c\"")
                    if (m.centered) append(" text-anchor=\"middle\"")
                    if (m.bold) append(" font-weight=\"bold\"")
                    append(">${escape(m.text)}</text>")
                }
            }
        }
        append("</svg>")
    }

    fun png(data: AnswerDataset, mode: String, scale: AnswerBarScale, tones: ChartExportInk = ChartExportInk()): ByteArray {
        val drawing = marks(data, mode, scale, tones)
        val bitmap = Bitmap.createBitmap(WIDTH, height(drawing, mode), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            drawing.forEach { m ->
                paint.color = m.color
                paint.pathEffect = if (m.dashed) android.graphics.DashPathEffect(floatArrayOf(12f, 8f), 0f) else null
                paint.shader = if (m.endColor != null && m.endColor != m.color && m.a > 0f && m.b > 0f) {
                    val horizontal = mode == "overview"
                    android.graphics.LinearGradient(
                        m.x,
                        m.y,
                        if (horizontal) m.x + m.a else m.x,
                        if (horizontal) m.y else m.y + m.b,
                        m.color,
                        m.endColor,
                        android.graphics.Shader.TileMode.CLAMP
                    )
                } else {
                    null
                }
                paint.strokeWidth = m.strokeWidth
                when (m.kind) {
                    "line" -> canvas.drawLine(m.x, m.y, m.a, m.b, paint)
                    "rect" -> canvas.drawRect(m.x, m.y, m.x + m.a, m.y + m.b, paint)
                    "circle" -> canvas.drawCircle(m.x, m.y, m.a, paint)
                    "arc" -> {
                        paint.style = Paint.Style.STROKE
                        paint.strokeCap = Paint.Cap.ROUND
                        paint.strokeWidth = ARC_WIDTH
                        canvas.drawArc(m.x - m.a, m.y - m.a, m.x + m.a, m.y + m.a, m.b, m.sweep, false, paint)
                        paint.style = Paint.Style.FILL
                        paint.strokeCap = Paint.Cap.BUTT
                    }
                    "text" -> {
                        paint.textSize = m.fontSize.toFloat()
                        paint.textAlign = if (m.centered) Paint.Align.CENTER else Paint.Align.LEFT
                        paint.typeface = if (m.bold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.SANS_SERIF
                        canvas.drawText(m.text, m.x, m.y, paint)
                    }
                }
            }
            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
