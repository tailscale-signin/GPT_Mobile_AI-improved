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
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chart exports are independent of GitHub's recorded-check table. */
@Composable
internal fun ChartExportController(data: AnswerDataset, mode: String, indices: List<Int>, active: List<Int>) {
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
    val png = rememberChartExport("PNG", "image/png", export, mode)
    val svg = rememberChartExport("SVG", "image/svg+xml", export, mode)
    val xlsx = rememberChartExport("XLSX", GitHubSummaryWorkbook.MIME_TYPE, export, mode)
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
internal class ChartExportRequest(source: AnswerDataset, private val mode: String) {
    private val data = source.copy(columns = source.columns.toList(), rows = source.rows.map { it.toList() })

    fun write(format: String, output: OutputStream) {
        when (format) {
            "XLSX" -> GitHubSummaryWorkbook.writeRows(output, data.exportColumns(), data.rows, "Chart data")
            "SVG" -> output.write(ChartExport.svg(data, mode).toByteArray(Charsets.UTF_8))
            "PNG" -> output.write(ChartExport.png(data, mode))
            else -> error("Unsupported chart format")
        }
    }
}

@Composable
private fun rememberChartExport(format: String, mime: String, data: AnswerDataset, mode: String): () -> Unit {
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
        pending = ChartExportRequest(data, mode)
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
    private data class Mark(val kind: String, val x: Float, val y: Float, val a: Float, val b: Float, val color: Int, val text: String = "")
    private const val WIDTH = 1200
    private const val HEIGHT = 720
    private val colors = listOf(0xFF2563EB.toInt(), 0xFF7C3AED.toInt(), 0xFF059669.toInt(), 0xFFB45309.toInt(), 0xFFBE123C.toInt(), 0xFF0E7490.toInt(), 0xFF475569.toInt())

    private fun marks(data: AnswerDataset, mode: String): List<Mark> = buildList {
        val scale = if (data.version == 2 && data.type !in setOf("table", "bars")) data.seriesScale() else data.barScale()
        val left = 70f
        val top = 90f
        val width = 1060f
        val height = 450f
        fun y(value: Float) = top + height * (1f - value)
        fun x(i: Int) = left + width * (i + .5f) / data.rows.size
        add(Mark("text", left, 48f, 0f, 0f, 0xFF172033.toInt(), data.title))
        for (i in 0..4) add(Mark("line", left, y(i / 4f), left + width, y(i / 4f), 0xFFD6DCE5.toInt()))
        val zero = y(scale.zero)
        for (col in 1 until data.columns.size) {
            val color = colors[(col - 1) % colors.size]
            val label = data.exportColumns()[col]
            val xLegend = left + ((col - 1) % 3) * 360f
            val yLegend = 615f + ((col - 1) / 3) * 36f
            add(Mark("rect", xLegend, yLegend - 17f, 18f, 18f, color))
            add(Mark("text", xLegend + 26f, yLegend, 0f, 0f, 0xFF172033.toInt(), label.take(23) + if (label.length > 23) "…" else ""))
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
        add(Mark("text", left, 574f, 0f, 0f, 0xFF172033.toInt(), data.rows.first()[0]))
        if (data.rows.size > 1) add(Mark("text", left + width * .75f, 574f, 0f, 0f, 0xFF172033.toInt(), data.rows.last()[0]))
    }

    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun svg(data: AnswerDataset, mode: String): String = buildString {
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $WIDTH $HEIGHT\"><rect width=\"100%\" height=\"100%\" fill=\"white\"/>")
        marks(data, mode).forEach { m ->
            val c = "#%06x".format(m.color and 0xffffff)
            when (m.kind) {
                "line" -> append("<line x1=\"${m.x}\" y1=\"${m.y}\" x2=\"${m.a}\" y2=\"${m.b}\" stroke=\"$c\" stroke-width=\"3\"/>")
                "rect" -> append("<rect x=\"${m.x}\" y=\"${m.y}\" width=\"${m.a}\" height=\"${m.b}\" fill=\"$c\"/>")
                "circle" -> append("<circle cx=\"${m.x}\" cy=\"${m.y}\" r=\"${m.a}\" fill=\"$c\"/>")
                "text" -> append("<text x=\"${m.x}\" y=\"${m.y}\" font-size=\"24\" fill=\"$c\">${escape(m.text)}</text>")
            }
        }
        append("</svg>")
    }

    fun png(data: AnswerDataset, mode: String): ByteArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            marks(data, mode).forEach { m ->
                paint.color = m.color
                paint.strokeWidth = 3f
                when (m.kind) {
                    "line" -> canvas.drawLine(m.x, m.y, m.a, m.b, paint)
                    "rect" -> canvas.drawRect(m.x, m.y, m.x + m.a, m.y + m.b, paint)
                    "circle" -> canvas.drawCircle(m.x, m.y, m.a, paint)
                    "text" -> {
                        paint.textSize = 24f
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
