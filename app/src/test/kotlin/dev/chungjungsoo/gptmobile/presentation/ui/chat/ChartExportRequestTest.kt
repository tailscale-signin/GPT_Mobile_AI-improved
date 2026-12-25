package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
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

    @Test fun magnifiedExportCarriesTheDisplayedScaleAndEscapedProjectionNote() {
        val trend = data.copy(
            columns = listOf("Year", "Population"),
            rows = listOf(listOf("2080", "10.28"), listOf("2085", "10.27"), listOf("2100", "10.19")),
            valueUnit = "billion people",
            dataStatus = "Projected <estimate> & rounded"
        )
        val scale = ChartTransforms.linearScale(trend, "line")
        val visible = chartExportWindow(trend, listOf(1, 2), listOf(1))
        val request = ChartExportRequest(visible, "line", scale)
        val svg = ByteArrayOutputStream().also { request.write("SVG", it) }.toString("UTF-8")
        assertTrue(svg.contains("10.18 to 10.29 billion people · zero excluded"))
        assertTrue(svg.contains("Projected &lt;estimate&gt; &amp; rounded"))
        assertTrue(svg.contains("Population (billion people)"))
        assertTrue(svg.contains("font-family=\"Arial, sans-serif\""))
        assertTrue(svg.contains(">10.27</text>") && svg.contains(">10.19</text>"))
        assertTrue(svg.contains(">2085</text>") && svg.contains(">2100</text>"))
        assertEquals(4, Regex("""text-anchor="middle"""").findAll(svg).count())
        assertFalse(svg.contains("2080"))
        val heights = Regex("""cy="([0-9.]+)"""").findAll(svg).map { it.groupValues[1].toFloat() }.toList()
        assertEquals(2, heights.size)
        assertTrue(heights.last() - heights.first() > 250f)
    }

    @Test fun crowdedExportsKeepEndpointsAndDoNotRoundOrInventPointLabels() {
        val crowded = data.copy(columns = listOf("Year", "Recorded"), rows = (1..9).map { listOf("Year $it", "100.$it") })
        fun render(source: AnswerDataset) = ByteArrayOutputStream().also { ChartExportRequest(source, "line").write("SVG", it) }.toString("UTF-8")
        val dense = render(crowded)
        assertTrue(">Year 1</text>" in dense && ">Year 9</text>" in dense)
        assertFalse(">Year 4</text>" in dense || ">100.4</text>" in dense)
        val wide = render(crowded.copy(rows = (1..8).map { listOf("200$it", "100.1234567890$it") }))
        assertTrue(">2004</text>" in wide)
        assertFalse(">100.12345678904</text>" in wide)
        val missing = render(crowded.copy(rows = listOf(listOf("A", "7"), listOf("B", ""), listOf("C", "8"))))
        assertEquals(2, Regex("<circle ").findAll(missing).count())
        assertFalse(">0</text>" in missing)
    }

    @Test fun exportedLabelsShareElapsedYearPositionsWithThePlot() {
        val irregular = data.copy(
            columns = listOf("Year", "Value"),
            rows = listOf(listOf("2020", "1"), listOf("2025", "2"), listOf("2040", "3"))
        )
        val svg = ByteArrayOutputStream().also { ChartExportRequest(irregular, "line").write("SVG", it) }.toString("UTF-8")
        val points = Regex("""<circle cx="([0-9.]+)"""").findAll(svg).map { it.groupValues[1].toFloat() }.toList()
        val labels = Regex("""<text x="([0-9.]+)"[^>]*>20[0-9]{2}</text>""").findAll(svg).map { it.groupValues[1].toFloat() }.toList()
        assertEquals(3, points.size)
        assertEquals(points, labels)
        assertEquals(0.25f, (points[1] - points[0]) / (points[2] - points[0]), 0.00001f)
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
