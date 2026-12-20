package dev.chungjungsoo.gptmobile.data.research

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream

/** StaticLayout wraps Unicode at measured line boundaries. No WebView or remote resources. */
internal fun ResearchReportDocument.writePdf(output: OutputStream) {
    val pdf = PdfDocument()
    try {
        var pageNumber = 0
        val accent = Color.rgb(15, 109, 95)
        val ink = Color.rgb(27, 40, 39)
        val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
        }
        fun newPage(): PdfDocument.Page {
            val info = PdfDocument.PageInfo.Builder(612, 792, ++pageNumber).create()
            return pdf.startPage(info).apply {
                canvas.drawText("GPT MOBILE AI    /    RESEARCH", 44f, 37f, label)
                canvas.drawText(pageNumber.toString(), 540f, 37f, label)
                canvas.drawLine(44f, 45f, 568f, 45f, label)
            }
        }
        var page = newPage()
        var y = 58
        fun next() {
            pdf.finishPage(page)
            page = newPage()
            y = 58
        }
        fun paragraph(value: String, heading: Boolean = false) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (heading) accent else ink
                textSize = if (heading) 16f else 11.5f
                typeface = if (heading) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint, 524)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(1.5f, 1f).build()
            var start = 0
            while (start < layout.lineCount) {
                val top = layout.getLineTop(start)
                val available = 750 - y
                if (layout.getLineBottom(start) - top > available) {
                    next()
                    continue
                }
                var end = start + 1
                while (end < layout.lineCount && layout.getLineBottom(end) - top <= available) end++
                val height = layout.getLineBottom(end - 1) - top
                page.canvas.apply {
                    save()
                    clipRect(44, y, 568, y + height)
                    translate(44f, (y - top).toFloat())
                    layout.draw(this)
                    restore()
                }
                y += height + 5
                start = end
            }
        }
        try {
            for (block in exportBlocks()) {
                when (block) {
                    is ReportBlock.Paragraph -> paragraph(block.value, block.heading)
                    is ReportBlock.Table -> {
                        val series = block.comparison()
                        if (series != null) paragraph(block.columns[series.column], heading = true)
                        block.rows.forEachIndexed { index, row ->
                            if (y > 708) next()
                            paragraph(block.columns.zip(row).joinToString("    ·    ") { (column, cell) -> "$column  $cell" })
                            if (series != null) {
                                val span = (series.values[index] / series.maximum * 524).toFloat()
                                page.canvas.drawRect(44f, y - 3f, 44f + span, y + 1f, label)
                                y += 8
                            }
                        }
                    }
                }
            }
        } finally {
            pdf.finishPage(page)
        }
        pdf.writeTo(output)
    } finally {
        pdf.close()
    }
}
