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

    @Test fun equalLollipopsHaveDistinctStemsAndDotsEvenInTheDensestExport() {
        val source = data.copy(
            columns = listOf("Period") + (1..7).map { "Series $it" },
            rows = (1..64).map { listOf("Row $it") + List(7) { "12" } }
        )
        val output = svg(source, "lollipop")
        val points = Regex("""<circle cx="([0-9.]+)" cy="[0-9.]+" r="([0-9.]+)"""")
            .findAll(output).map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.sortedBy { it.first }.toList()
        assertEquals(64 * 7, points.size)
        assertTrue(points.zipWithNext().all { (a, b) -> a.first + a.second < b.first - b.second })
        val stems = Regex("""<line x1="([0-9.]+)" y1="[0-9.]+" x2="([0-9.]+)"""")
            .findAll(output).filter { it.groupValues[1] == it.groupValues[2] }.map { it.groupValues[1].toFloat() }.sorted().toList()
        assertEquals(points.map { it.first }, stems)
    }

    @Test fun spreadsheetPreservesLegacyUnitsForTheSelectedPair() {
        val source = AnswerDataset(
            1,
            "bars",
            "Durées",
            listOf("Étape", "Durée"),
            listOf(listOf("A", "45"), listOf("B", "20"), listOf("C", "30")),
            units = List(3) { "minutes" }
        )
        val pair = chartExportScope(source, "head-to-head", listOf(2, 0), listOf(1), all = false)
        val sheet = worksheet(ChartExportRequest(pair, "head-to-head"))
        assertTrue(">Unit<" in sheet && ">Durée<" in sheet)
        assertEquals(2, Regex(">minutes<").findAll(sheet).count())
        assertFalse(">20<" in sheet)
    }

    @Test fun relativeSpreadsheetHeadingsDistinguishChangesFromRawPercentages() {
        val source = data.copy(
            columns = listOf("Period", "Conversion", "Retention"),
            rows = listOf(listOf("Jan", "20", "40"), listOf("Feb", "30", "20"), listOf("Mar", "15", "")),
            valueUnit = "%",
            dataStatus = "calculated"
        )
        val raw = source.forChartSpreadsheet(relative = false)
        assertEquals(listOf("Period", "Conversion (%)", "Retention (%)"), raw.exportColumns())
        val transformed = requireNotNull(ChartTransforms.relativeToFirst(source))
        val full = transformed.forChartSpreadsheet(relative = true)
        assertEquals(
            listOf("Period", "Conversion (% change from first observation)", "Retention (% change from first observation)"),
            full.exportColumns()
        )
        assertEquals(listOf("Mar", "-25", ""), full.rows.last())

        val pair = chartExportScope(transformed, "head-to-head", listOf(2, 1), listOf(1), all = false)
        val sheet = pair.forChartSpreadsheet(relative = true)
        val csv = sheet.csvWithDetails(sheet.rows.indices.toList())
        assertEquals(
            listOf("\"Period\",\"Conversion (% change from first observation)\"", "\"Mar\",\"-25\"", "\"Feb\",\"50\""),
            csv.trimEnd().lines()
        )
        val xml = worksheet(ChartExportRequest(sheet, "head-to-head"))
        assertTrue(">Conversion (% change from first observation)<" in xml && ">-25<" in xml && ">50<" in xml)
        assertFalse("Retention" in xml || "Jan" in xml)
        assertTrue(">Conversion (%)</text>" in svg(pair, "head-to-head"))
    }

    @Test fun exportingAllPagesUsesTheOverviewOrderOnlyInOverview() {
        val source = data.copy(
            rows = (1..13).map { listOf("Row $it", it.toString(), (100 - it).toString()) },
            notes = (1..13).map { "Note $it" }
        )
        val ordered = source.orderedIndices(1, descending = true)
        val page = ordered.take(12)
        val full = chartExportScope(source, "overview", page, listOf(1), all = true, ordered = ordered)
        assertEquals(source.rows.reversed(), full.rows)
        assertEquals(source.notes.reversed(), full.notes)
        val visible = chartExportScope(source, "overview", page, listOf(1), all = false, ordered = ordered)
        assertEquals(full.rows.take(12).map { it.take(2) }, visible.rows)
        val spotlight = chartExportScope(source, "line", listOf(3, 4), listOf(1), all = true, ordered = ordered)
        assertEquals(source, spotlight)
    }

    @Test fun reorderedOverviewKeepsSignedHorizontalBarsAndTheSameCsvAndWorkbookRows() {
        val original = data.copy(
            columns = listOf("Period", "Latency"),
            rows = listOf(listOf("A", "8"), listOf("B & C", "-2"), listOf("Missing", "")),
            notes = listOf("first", "second", "third")
        )
        val ordered = chartExportScope(original, "overview", listOf(1, 0, 2), listOf(1), all = false)
        val output = svg(ordered, "overview")
        assertTrue(output.indexOf(">B &amp; C</text>") in 0 until output.indexOf(">A</text>"))
        assertTrue(">Not available</text>" in output && "Latency (ms)" in output)
        assertFalse("<circle" in output)
        val bars = Regex("""<rect x="([0-9.]+)" y="[0-9.]+" width="([0-9.]+)" height="[0-9.]+" fill="url\(#bar\d+\)"""")
            .findAll(output).map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.toList()
        assertEquals(2, bars.size)
        assertEquals(bars[0].first + bars[0].second, bars[1].first, 0.001f)
        assertEquals(4f, bars[1].second / bars[0].second, 0.001f)
        val csv = ordered.csvWithDetails(ordered.rows.indices.toList())
        assertTrue(csv.lines()[1].contains("second"))
        val sheet = worksheet(ChartExportRequest(ordered, "overview"))
        assertTrue(sheet.indexOf(">B &amp; C<") in 0 until sheet.indexOf(">A<"))
    }

    @Test fun overviewExportIncludesAllRowsAndMeasuresWithinBoundedDimensions() {
        val large = data.copy(rows = (1..64).map { listOf("Item $it", it.toString(), (it + 10).toString()) })
        val full = chartExportScope(large, "overview", listOf(0, 1), listOf(1), all = true)
        val output = svg(full, "overview")
        assertTrue(">Item 64</text>" in output && "Hidden" in output && ">74</text>" in output)
        val height = Regex("""viewBox="0 0 1200 (\d+)"""").find(output)!!.groupValues[1].toInt()
        assertTrue(height in 721..4096)
        assertTrue(Regex(""" y="([0-9.]+)"""").findAll(output).all { it.groupValues[1].toFloat() < height })
    }

    @Test fun headToHeadKeepsOnlyChosenRowsAndMeasureAndDrawsArcsFromZeroInBothDirections() {
        val original = data.copy(rows = listOf(listOf("Left", "-2.1", "41"), listOf("Other", "99", "42"), listOf("Right", "7.9", "43")))
        val pair = chartExportScope(original, "head-to-head", listOf(2, 0), listOf(1), all = true)
        assertEquals(listOf("Right", "Left"), pair.rows.map { it.first() })
        val output = svg(pair, "head-to-head")
        assertTrue(">10</text>" in output && "ms" in output)
        assertTrue(">Right</text>" in output && ">Left</text>" in output)
        assertFalse("Other" in output || "Hidden" in output)
        assertEquals(4, Regex("<path ").findAll(output).count())
        assertTrue(" 0 1 1 " in output && " 0 0 0 " in output)
        assertFalse("<circle" in output)
    }

    @Test fun headToHeadDoesNotPaintInventedArcsForZerosOrMissingValues() {
        val pair = data.copy(columns = listOf("Period", "Rate"), rows = listOf(listOf("A", "0"), listOf("B", "0")), valueUnit = "%")
        val zeros = svg(pair, "head-to-head")
        assertEquals(2, Regex("<path ").findAll(zeros).count())
        assertTrue("percentage points" in zeros && ">0</text>" in zeros)
        val missing = svg(pair.copy(rows = listOf(listOf("A", ""), listOf("B", "7"))), "head-to-head")
        assertTrue(">Not available</text>" in missing)
        assertEquals(3, Regex("<path ").findAll(missing).count())
    }

    @Test fun spotlightBarExportsKeepMiddleLabelsExactValuesAndEvidenceStatus() {
        val values = data.copy(
            columns = listOf("Phone", "Score"),
            rows = listOf(listOf("North", "10081"), listOf("Middle", ""), listOf("South", "9946")),
            rowStatus = listOf("observed", "estimated", "projected")
        )
        for (mode in listOf("grouped-bar", "lollipop")) {
            val chart = svg(values, mode)
            for (label in listOf("North", "Middle", "South", "10081", "9946", "observed", "estimated", "projected")) {
                assertTrue("$mode: $label", ">$label</text>" in chart)
            }
            assertFalse(">0</text>" in chart)
            assertTrue(Regex("""<text x="600.0"[^>]+text-anchor="middle"[^>]*>Middle</text>""").containsMatchIn(chart))
        }
    }

    @Test fun paletteAndProjectionBoundariesFollowTheOriginalRowsAcrossFormats() {
        val source = data.copy(
            columns = listOf("Year", "Score"),
            rows = listOf(listOf("2024", "6"), listOf("2025", "7"), listOf("2026", "8")),
            dataStatus = "",
            rowStatus = listOf("observed", "observed", "projected")
        )
        val window = chartExportWindow(source, listOf(2, 1), listOf(1))
        assertEquals(listOf("projected", "observed"), window.rowStatus)
        val sheet = worksheet(ChartExportRequest(window, "overview"))
        assertTrue(">Status<" in sheet && ">projected<" in sheet)
        val results = ChartPalette.entries.map { palette ->
            val tones = ChartExportInk(palette, listOf(2, 1), listOf(1))
            assertEquals(ChartExportInk(palette).gradient(source, 1, 2), tones.gradient(window, 1, 0))
            val export = ChartExport.svg(window, "overview", window.seriesScale(), tones)
            assertEquals(2, Regex("<linearGradient ").findAll(export).count())
            assertTrue(">projected</text>" in export && ">observed</text>" in export)
            export
        }
        assertEquals(3, results.distinct().size)
        assertEquals(1, Regex("stroke-dasharray").findAll(svg(source, "line")).count())
        val missing = source.copy(rows = listOf(source.rows.first(), listOf("2025", ""), source.rows.last()))
        assertFalse("stroke-dasharray" in svg(missing, "line"))
        val fixed = window.copy(seriesColors = listOf("#123456"))
        assertTrue("#123456" in svg(fixed, "overview"))
    }

    private fun svg(source: AnswerDataset, mode: String) =
        ByteArrayOutputStream().also { ChartExportRequest(source, mode).write("SVG", it) }.toString("UTF-8")

    private fun worksheet(request: ChartExportRequest): String {
        val bytes = ByteArrayOutputStream().also { request.write("XLSX", it) }.toByteArray()
        return ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (requireNotNull(zip.nextEntry).name != "xl/worksheets/sheet1.xml") zip.closeEntry()
            zip.readBytes().decodeToString()
        }
    }
}
