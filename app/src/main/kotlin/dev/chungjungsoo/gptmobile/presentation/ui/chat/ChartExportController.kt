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
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.data.github.GitHubSummaryWorkbook
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chart exports are independent of GitHub's recorded-check table. */
@Composable
internal fun ChartExportController(data: AnswerDataset, mode: String, indices: List<Int>, active: List<Int>, scale: AnswerBarScale) {
    val filtered = indices.size != data.rows.size || active.size != data.columns.size - 1
    var all by remember(data, indices, active) { mutableStateOf(false) }
    if (filtered) {
        Row(androidx.compose.ui.Modifier.horizontalScroll(rememberScrollState())) {
            FilterChip(selected = !all, onClick = { all = false }, label = { Text("Export visible data") })
            FilterChip(selected = all, onClick = { all = true }, label = { Text("Export all data") })
        }
    }
    val export = remember(data, indices, active, all) {
        if (filtered && !all) chartExportWindow(data, indices, active) else data
    }
    val png = rememberChartExport("PNG", "image/png", export, mode, scale)
    val svg = rememberChartExport("SVG", "image/svg+xml", export, mode, scale)
    val xlsx = rememberChartExport("XLSX", GitHubSummaryWorkbook.MIME_TYPE, export, mode, scale)
    Row(androidx.compose.ui.Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = png) { Text("Save PNG") }
        TextButton(onClick = svg) { Text("Save SVG") }
        TextButton(onClick = xlsx) { Text("Save XLSX") }
    }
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
        seriesColors = active.mapNotNull { data.seriesColors.getOrNull(it - 1) }
    )
}

/** Never redirect a picker callback to a newer answer. A lost in-memory request must be restarted. */
internal class ChartExportRequest(
    source: AnswerDataset,
    private val mode: String,
    private val scale: AnswerBarScale = ChartTransforms.linearScale(source, mode)
) {
    private val data = source.copy(columns = source.columns.toList(), rows = source.rows.map { it.toList() })

    fun write(format: String, output: OutputStream) {
        when (format) {
            "XLSX" -> GitHubSummaryWorkbook.writeRows(output, data.exportColumns(), data.rows, "Chart data")
            "SVG" -> output.write(ChartExport.svg(data, mode, scale).toByteArray(Charsets.UTF_8))
            "PNG" -> output.write(ChartExport.png(data, mode, scale))
            else -> error("Unsupported chart format")
        }
    }
}

@Composable
private fun rememberChartExport(format: String, mime: String, data: AnswerDataset, mode: String, scale: AnswerBarScale): () -> Unit {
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
        pending = ChartExportRequest(data, mode, scale)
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
        val bold: Boolean = false
    )
    private const val WIDTH = 1200
    private const val HEIGHT = 720
    private val colors = listOf(0xFF2563EB.toInt(), 0xFF7C3AED.toInt(), 0xFF059669.toInt(), 0xFFB45309.toInt(), 0xFFBE123C.toInt(), 0xFF0E7490.toInt(), 0xFF475569.toInt())

    private fun wrap(label: String, limit: Int): List<String> = buildList {
        var rest = label.trim()
        while (rest.isNotEmpty()) {
            val end = rest.offsetByCodePoints(0, minOf(limit, rest.codePointCount(0, rest.length)))
            val split = if (end == rest.length) end else rest.lastIndexOf(' ', end).takeIf { it >= end * 3 / 4 } ?: end
            add(rest.take(split))
            rest = rest.drop(split).trimStart()
        }
    }

    private fun marks(data: AnswerDataset, mode: String, scale: AnswerBarScale): List<Mark> = buildList {
        val left = 70f
        val width = 1060f
        val ink = 0xFF172033.toInt()
        val muted = 0xFF475569.toInt()
        val single = data.columns.size == 2
        val shortTrend = mode in setOf("line", "step", "sparkline") && data.rows.size <= 8
        var headerY = 14f
        fun header(text: String, fontSize: Int, bold: Boolean = false) {
            val glyphWidth = if (text.all { it.code < 128 || it == '·' }) .66f else 1f
            wrap(text, (width / (fontSize * glyphWidth)).toInt()).forEach { line ->
                headerY += fontSize + 7f
                add(Mark("text", left, headerY, 0f, 0f, if (bold) ink else muted, line, fontSize, bold = bold))
            }
        }
        header(data.title, 29, bold = true)
        header(ChartTransforms.scaleLabel(scale, data.valueUnit), 20)
        header(data.dataStatus, 18)
        val top = headerY + if (shortTrend && single) 52f else 24f
        val height = 540f - top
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
        for (col in 1 until data.columns.size) {
            val color = colors[(col - 1) % colors.size]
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
                    val px = x(index)
                    val py = y(scale.position(value))
                    if (mode == "grouped-bar") {
                        val cell = width / data.rows.size
                        val bar = cell * .76f / (data.columns.size - 1)
                        add(Mark("rect", px - cell * .38f + (col - 1) * bar, minOf(zero, py), bar * .9f, abs(zero - py), color))
                    } else {
                        if (mode == "lollipop") add(Mark("line", px, zero, px, py, color))
                        previous?.let { (oldX, oldY) ->
                            if (mode == "step") {
                                add(Mark("line", oldX, oldY, px, oldY, color))
                                add(Mark("line", px, oldY, px, py, color))
                            } else if (mode != "lollipop") {
                                add(Mark("line", oldX, oldY, px, py, color))
                            }
                        }
                        add(Mark("circle", px, py, 4f, 0f, color))
                    }
                    previous = px to py
                }
            }
        }
        // Keep exact labels when they fit, and leave crowded observations to the table.
        if (shortTrend && single && data.rows.indices.all { fits(it, data.rows[it][1], 22) }) {
            data.rows.forEachIndexed { i, row ->
                val value = AnswerDataset.number(row[1]) ?: return@forEachIndexed
                val pointY = y(scale.position(value))
                val labelWidth = row[1].length * 14f + 8f

                // Keep label backgrounds clear of a rising segment on either side.
                fun rise(other: Int): Float {
                    val next = data.rows.getOrNull(other)?.get(1)?.let(AnswerDataset::number) ?: return 0f
                    val dy = pointY - y(scale.position(next))
                    if (mode == "step") return if (other < i) dy else 0f
                    return dy * labelWidth / (2f * abs(x(i) - x(other)))
                }
                val offset = maxOf(16f, 9f + maxOf(rise(i - 1), rise(i + 1)))
                if (offset > 46f) return@forEachIndexed
                val labelY = pointY - offset
                add(Mark("rect", x(i) - labelWidth / 2, labelY - 21f, labelWidth, 25f, 0xFFFFFFFF.toInt()))
                add(Mark("text", x(i), labelY, 0f, 0f, ink, row[1], 22, centered = true, bold = true))
            }
        }
        if (shortTrend && data.rows.indices.all { fits(it, data.rows[it][0], 20) }) {
            data.rows.forEachIndexed { i, row ->
                add(Mark("text", x(i), 574f, 0f, 0f, muted, row[0], 20, centered = true))
            }
        } else {
            add(Mark("text", left, 574f, 0f, 0f, muted, data.rows.first()[0]))
            if (data.rows.size > 1) add(Mark("text", left + width * .75f, 574f, 0f, 0f, muted, data.rows.last()[0]))
        }
    }

    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun svg(data: AnswerDataset, mode: String, scale: AnswerBarScale): String = buildString {
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $WIDTH $HEIGHT\" font-family=\"Arial, sans-serif\"><rect width=\"100%\" height=\"100%\" fill=\"white\"/>")
        marks(data, mode, scale).forEach { m ->
            val c = "#%06x".format(m.color and 0xffffff)
            when (m.kind) {
                "line" -> append("<line x1=\"${m.x}\" y1=\"${m.y}\" x2=\"${m.a}\" y2=\"${m.b}\" stroke=\"$c\" stroke-width=\"3\"/>")
                "rect" -> append("<rect x=\"${m.x}\" y=\"${m.y}\" width=\"${m.a}\" height=\"${m.b}\" fill=\"$c\"/>")
                "circle" -> append("<circle cx=\"${m.x}\" cy=\"${m.y}\" r=\"${m.a}\" fill=\"$c\"/>")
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

    fun png(data: AnswerDataset, mode: String, scale: AnswerBarScale): ByteArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            marks(data, mode, scale).forEach { m ->
                paint.color = m.color
                paint.strokeWidth = 3f
                when (m.kind) {
                    "line" -> canvas.drawLine(m.x, m.y, m.a, m.b, paint)
                    "rect" -> canvas.drawRect(m.x, m.y, m.x + m.a, m.y + m.b, paint)
                    "circle" -> canvas.drawCircle(m.x, m.y, m.a, paint)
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
