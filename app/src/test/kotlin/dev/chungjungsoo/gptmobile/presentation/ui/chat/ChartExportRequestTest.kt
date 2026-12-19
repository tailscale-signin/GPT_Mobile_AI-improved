package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartExportRequestTest {
    private val data = AnswerDataset(
        2,
        "line",
        "A & B",
        listOf("Period", "Keep", "Hidden"),
        listOf(listOf("First", "7", "31"), listOf("Second", "8", "32"), listOf("Third", "9", "33")),
        valueUnit = "ms"
    )

    @Test fun visibleRangeExportsOnlySelectedRowsAndSeriesWithEscapedLabelsAndUnits() {
        val window = chartExportWindow(data, listOf(1, 2), listOf(1))
        assertEquals(listOf("Period", "Keep"), window.columns)
        assertEquals(listOf(listOf("Second", "8"), listOf("Third", "9")), window.rows)
        val request = ChartExportRequest(window, "line")
        val svg = ByteArrayOutputStream().also { request.write("SVG", it) }.toString("UTF-8")
        assertTrue(svg.contains("A &amp; B"))
        assertTrue(svg.contains("Keep (ms)"))
        assertTrue(svg.contains("Second") && svg.contains("Third"))
        assertFalse(svg.contains("First") || svg.contains("Hidden"))
        assertEquals(2, Regex("<circle ").findAll(svg).count())
        val sheet = worksheet(request)
        assertTrue(sheet.contains("Keep (ms)") && sheet.contains(">8<") && sheet.contains(">9<"))
        assertFalse(sheet.contains("Hidden") || sheet.contains("First") || sheet.contains(">32<"))
    }

    @Test fun pickerResultUsesTheOriginalSnapshotEvenIfRowsAreReplaced() {
        val rows = data.rows.toMutableList()
        val request = ChartExportRequest(data.copy(rows = rows), "line")
        rows[0] = listOf("Later", "123", "456")
        val sheet = worksheet(request)
        assertTrue(sheet.contains("First") && sheet.contains("Hidden"))
        assertFalse(sheet.contains("Later"))
    }

    private fun worksheet(request: ChartExportRequest): String {
        val bytes = ByteArrayOutputStream().also { request.write("XLSX", it) }.toByteArray()
        return ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (requireNotNull(zip.nextEntry).name != "xl/worksheets/sheet1.xml") zip.closeEntry()
            zip.readBytes().decodeToString()
        }
    }
}
