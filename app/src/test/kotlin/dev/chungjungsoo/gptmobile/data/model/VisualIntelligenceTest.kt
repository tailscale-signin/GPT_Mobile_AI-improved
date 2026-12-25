package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualIntelligenceTest {
    private val spec = """
        {
          "version":2,"id":"benchmark","type":"line","title":"Benchmark",
          "xAxis":{"type":"category","label":"Level"},
          "yAxis":{"type":"number","label":"Score","min":0,"max":100},
          "categories":["Fast","High","Change"],
          "series":[{"id":"a","label":"System A","color":"#60A5FA","values":["40","55","15"]}],
          "sources":[{"title":"Study","url":"https://example.org/study"}],
          "rowSources":[[0],[0],[]],
          "calculations":[{"operation":"difference","row":2,"column":1,"left":0,"right":1,"decimals":0}]
        }
    """.trimIndent()

    @Test fun normalizesSeriesAndPreservesProvenanceAndBounds() {
        val data = AnswerDataset.parse(spec)
        assertNotNull(data)
        data!!
        assertEquals(listOf("Level", "System A"), data.columns)
        assertEquals(listOf("#60A5FA"), data.seriesColors)
        assertEquals(listOf(listOf(0), listOf(0), emptyList<Int>()), data.rowSources)
        assertEquals(100.0, data.seriesScale().maximum.toDouble(), 0.0)
        assertEquals(0.0, data.seriesScale().minimum.toDouble(), 0.0)
    }

    @Test fun rejectsFalseCalculationsInvalidSourcesAndUnsafeBounds() {
        assertNull(AnswerDataset.parse(spec.replace("\"55\",\"15\"", "\"55\",\"25\"")))
        assertNull(AnswerDataset.parse(spec.replace("[[0],[0],[]]", "[[1],[0],[]]")))
        assertNull(AnswerDataset.parse(spec.replace("\"max\":100", "\"max\":30")))
        assertNull(AnswerDataset.parse(spec.replace("#60A5FA", "url(evil)")))
        assertNull(AnswerDataset.parse(spec.replace("\"55\",\"15\"", "\"55\",null")))
    }

    @Test fun supportsAdditionalValidatedViewsAndRejectsInvalidStacks() {
        val base = """{"version":2,"type":"TYPE","title":"Values","columns":["Group","Count"],"rows":[["A","1"],["B","2"],["C","3"]]}"""
        for (type in listOf("step", "sparkline", "stacked-bar", "stacked-area", "lollipop", "heatmap", "radar", "histogram", "waterfall")) {
            assertTrue(type, AnswerDataset.parse(base.replace("TYPE", type))?.supportsSeriesChart == true)
        }
        assertNull(AnswerDataset.parse(base.replace("TYPE", "stacked-bar").replace("\"2\"", "\"-2\"")))
    }

    @Test fun selectsViewsAndPreservesExplicitGraphContract() {
        assertEquals(VisualIntentPlanner.View.TREND, VisualIntentPlanner.suggest("Show the trend over time"))
        assertEquals(VisualIntentPlanner.View.RELATIONSHIP, VisualIntentPlanner.suggest("Show the correlation"))
        assertNull(VisualIntentPlanner.suggest("Hello"))
        assertTrue(AnswerVisualCompletion.failures("Show a graph", "Here is a table.").contains("REQUESTED_GRAPH_MISSING"))
        assertFalse(AnswerVisualCompletion.failures("Show a graph", "No reliable data is available.").contains("INVALID_OR_INCOMPLETE_VISUAL"))
    }

    @Test fun validatesFinancialAndSurvivalData() {
        val candle = """{"version":2,"type":"candlestick","title":"Price","columns":["Date","Open","High","Low","Close"],"rows":[["Day 1","10","15","8","12"]]}"""
        assertNotNull(AnswerDataset.parse(candle))
        assertNull(AnswerDataset.parse(candle.replace("15", "9")))
        val bullet = """{"version":2,"type":"bullet","title":"Target","columns":["Name","Actual","Target","Min","Max"],"rows":[["A","60","75","0","100"]]}"""
        assertNotNull(AnswerDataset.parse(bullet))
        assertNull(AnswerDataset.parse(bullet.replace("60", "120")))
        val survival = """{"version":2,"type":"survival","title":"Survival","columns":["Time","Probability"],"rows":[["A","1"],["B","0.8"]]}"""
        assertNotNull(AnswerDataset.parse(survival))
        assertNull(AnswerDataset.parse(survival.replace("0.8", "1.2")))
        assertNull(AnswerDataset.parse(survival.replace("0.8", "0.9").replace("1", "0.7")))
    }

    @Test fun relativeAndLogViewsRespectMissingAndZeroValues() {
        val original = AnswerDataset(
            2,
            "line",
            "Trend",
            listOf("Date", "A"),
            listOf(
                listOf("Jan", "10"),
                listOf("Feb", ""),
                listOf("Mar", "15")
            )
        )
        val relative = ChartTransforms.relativeToFirst(original)!!
        assertEquals(listOf("0", "", "50"), relative.rows.map { it[1] })
        assertEquals("10", original.rows.first()[1])
        assertTrue(ChartTransforms.supportsLog(original))
        val zero = original.copy(rows = listOf(listOf("Jan", "0")) + original.rows.drop(1))
        assertNull(ChartTransforms.relativeToFirst(zero))
        assertFalse(ChartTransforms.supportsLog(zero))
    }

    @Test fun verifiesExplicitRateChanges() {
        assertEquals("INCONSISTENT_RATE_DIFFERENCE", NumericalClaimCheck.failure("From 3.6 to 6.4 per 10,000, an increase of 6.9 per 10,000"))
        assertNull(NumericalClaimCheck.failure("From 3.6 to 6.4 per 10,000, an increase of 2.8 per 10,000"))
        assertNull(NumericalClaimCheck.failure("From 3.6 to 6.4 per 1,000, an increase of 2.8 per 10,000"))
    }

    @Test fun verifiesDerivedValuesWithoutDividingByZero() {
        val data = AnswerDataset(2, "line", "Risk", listOf("Group", "Risk"), listOf(listOf("A", "3.6"), listOf("B", "6.4"), listOf("Difference", "2.8")))
        val calculation = VisualSpecV2.Calculation("difference", 2, 1, 0, 1, 1)
        assertTrue(VisualNumericalValidation.matches(data, calculation))
        assertFalse(VisualNumericalValidation.matches(data.copy(rows = data.rows.dropLast(1) + listOf(listOf("Difference", "6.9"))), calculation))
        assertFalse(VisualNumericalValidation.matches(data.copy(rows = listOf(listOf("A", "0")) + data.rows.drop(1)), calculation.copy(operation = "relative-change")))
    }

    @Test fun donutNamesUseValidatedDistributionData() {
        val spec = """{"version":1,"type":"donut","title":"Shares","columns":["Group","Value"],"rows":[["A","60"],["B","40"]]}"""
        assertEquals("distribution", AnswerDataset.parse(spec)?.type)
        assertEquals("distribution", AnswerDataset.parse(spec.replace("donut", "doughnut"))?.type)
        assertNull(AnswerDataset.parse(spec.replace("60", "-60")))
        assertNull(AnswerDataset.parse(spec.replace("60", "")))
    }
}
