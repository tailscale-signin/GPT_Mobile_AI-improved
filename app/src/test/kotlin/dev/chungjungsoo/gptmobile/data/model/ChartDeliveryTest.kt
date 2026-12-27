package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartDeliveryTest {
    private val raw = """{"version":2,"type":"bar","title":"Scores","columns":["Item","Score"],"rows":[["A",42],["B",null],["C","0"]],"valueUnit":"pts","sources":[{"title":"Lab","url":"https://example.org/results"}],"rowSources":[[0],[],[0]]}"""

    @Test fun normalizesProviderBarsBeforeCompletionOrDisplayWithoutChangingData() {
        val body = "```gptmobile-visual\n$raw\n```"
        val data = requireNotNull(VisualFenceAdapter.parse(null, raw))
        assertEquals("grouped-bar", data.type)
        assertEquals(listOf("42", "", "0"), data.rows.map { it[1] })
        assertEquals(listOf(listOf(0), emptyList(), listOf(0)), data.rowSources)
        assertEquals("pts", data.valueUnit)
        assertEquals(listOf(body.indices), AnswerDatasetProjection.visualRanges(body))
        assertTrue(AnswerVisualCompletion.failures("Show a bar chart", body).isEmpty())
        assertNull(VisualFenceAdapter.parse(null, raw.replace("[[0]", "[[1]")))
        assertNull(VisualFenceAdapter.parse(null, raw.replace("42", "true")))
        assertNull(VisualFenceAdapter.parse(null, raw.replace("https:", "javascript:")))
        assertEquals("grouped-bar", AnswerDataset.parse("""{"version":2,"type":"bar","title":"X","categories":["A"],"series":[{"id":"v","label":"V","values":["3"]}]}""")?.type)
    }

    @Test fun projectionBoundariesAndExportsUseExplicitStatusesOnly() {
        val mixed = raw.dropLast(1) + ""","rowStatus":["observed","estimated","projected"]}"""
        val chart = requireNotNull(VisualFenceAdapter.parse(null, mixed))
        assertFalse(chart.isProjected(0))
        assertTrue(chart.isProjected(2))
        assertTrue("estimated" in chart.markdown())
        assertTrue(chart.csvWithDetails(listOf(2)).contains("\"projected\""))
        assertNull(VisualFenceAdapter.parse(null, mixed.replace("observed", "verified")))
        assertNull(VisualFenceAdapter.parse(null, mixed.replace("\"estimated\",", "")))
        assertNull(VisualFenceAdapter.parse(null, mixed.dropLast(1) + ""","dataStatus":"observed"}"""))
        assertFalse(chart.copy(rowStatus = emptyList(), dataStatus = "observed and projected").isProjected(2))
    }

    @Test fun tableFallbackNeverRelaxesValidatorsOrPromotesIncompleteGraphs() {
        val other = raw.replace("\"bar\"", "\"column\"")
        assertNull(VisualFenceAdapter.parse(null, other))
        assertEquals("42", VisualFenceAdapter.tableFallback(other)?.rows?.first()?.last())
        assertNull(VisualFenceAdapter.tableFallback(other.replace("42", "\"NaN\"")))
        assertNull(VisualFenceAdapter.tableFallback(other.replace("https:", "javascript:")))
        assertNull(VisualFenceAdapter.tableFallback(other.dropLast(1)))
        assertNull(VisualFenceAdapter.tableFallback(other.replace("column\"", "box\"")))
    }

    @Test fun onlyAdjacentPlainTablesWithIdenticalHeadersAndCellsCanFold() {
        val prefix = "Result\n\n```gptmobile-visual\n$raw\n```\n\n"
        val table = "| Item | Score |\n| --- | ---: |\n| A | 42 |\n| B | |\n| C | 0 |"
        fun matches(before: String, after: String) = AnswerDatasetProjection.repeatsChart(before + after, before.length, after)
        assertTrue(matches(prefix, table))
        assertFalse(matches(prefix, table.replace("42", "43")))
        assertFalse(matches(prefix, table.replace("Score", "Other")))
        assertFalse(matches(prefix + "By region\n", table))
        assertFalse(matches(prefix, table + "\n| D | 1 |"))
        assertFalse(matches(prefix, table.replace("42", "42 [S1]")))
    }
}
