package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerDatasetProjectionTest {
    private val data = AnswerDataset(1, "metrics", "Measurements", listOf("Metric", "Value"), listOf(listOf("Errors", "0"), listOf("Time", "")), notes = listOf("Observed", "Unavailable"))
    private val json = Json.encodeToString(data)

    @Test fun copyingBothFenceLanguagesProducesReadableValuesWithoutControlJson() {
        for (language in listOf("gpt-ui", "gptmobile-visual", "GPTMOBILE-VISUAL")) {
            val projected = AnswerDatasetProjection.markdown("Before\n```$language\n$json\n```\nAfter")
            assertTrue(projected.startsWith("Before\n**Measurements**"))
            assertTrue(projected.contains("| Errors | 0 | Observed |"))
            assertTrue(projected.contains("| Time | Not available | Unavailable |"))
            assertTrue(projected.endsWith("After"))
            assertFalse(projected.contains("\"rows\""))
        }
    }

    @Test fun unfinishedAndInvalidPayloadsStayAvailableAsOriginalText() {
        for (original in listOf("```gpt-ui\n$json", "```gptmobile-visual\n{}\n```", "```gpt-ui\n${json.dropLast(1)}\n```", "```gpt-ui\n" + "x".repeat(32769) + "\n```")) {
            assertEquals(original, AnswerDatasetProjection.markdown(original))
        }
    }

    @Test fun examplesInsideAnOrdinaryCodeFenceAreNeverPromotedToAVisual() {
        val original = "````markdown\n```gptmobile-visual\n$json\n```\n````"
        assertEquals(original, AnswerDatasetProjection.markdown(original))
        val quoted = "> ```gpt-ui\n> $json\n> ```"
        assertEquals(quoted, AnswerDatasetProjection.markdown(quoted))
    }

    @Test fun longerClosingFencesIndentationAndMultipleCardsRetainSurroundingProse() {
        val original = "  ~~~gpt-ui\r\n$json\r\n  ~~~~~\r\nBetween\n```gptmobile-visual\n$json\n```\nEnd"
        val projected = AnswerDatasetProjection.markdown(original)
        assertEquals(2, Regex("\\*\\*Measurements\\*\\*").findAll(projected).count())
        assertTrue(projected.contains("Between\n"))
        assertTrue(projected.endsWith("End"))
    }

    @Test fun anInvalidCardDoesNotPreventALaterValidCardFromExporting() {
        val invalid = "```gpt-ui\n{}\n```\n"
        val original = invalid + "```gpt-ui\n$json\n```"
        assertEquals(invalid + data.markdown(), AnswerDatasetProjection.markdown(original))
    }

    @Test fun mixedEstimatesAndProjectionsRenderBothChartsWithExactUnitsAndNotes() {
        val history = """{"version":2,"type":"line","title":"World population: growth followed by projected decline","columns":["Year","Population"],"rows":[["1950","2.49"],["1975","4.07"],["2000","6.15"],["2024","8.16"],["2050","9.66"],["2080","10.28"],["2100","10.19"]],"valueUnit":"billion people","dataStatus":"estimated through 2024; UN medium projection from 2025 onward"}"""
        val projected = """{"version":2,"type":"line","title":"Projected change after the global population peak","columns":["Year","Population"],"rows":[["2080","10.28"],["2085","10.27"],["2090","10.25"],["2095","10.22"],["2100","10.19"]],"valueUnit":"billion people","dataStatus":"UN medium projection; approximate rounded values"}"""
        val answer = "Growth\n```gptmobile-visual\n$history\n```\n\nPost-peak change\n```gptmobile-visual\n$projected\n```\nRegional differences"
        val ranges = AnswerDatasetProjection.visualRanges(answer)
        assertEquals(2, ranges.size)
        val charts = ranges.map { range ->
            val fence = answer.substring(range)
            val block = requireNotNull(AnswerDocumentV2.visual("gptmobile-visual", fence.substringAfter('\n').substringBeforeLast("```"), fence))
            assertEquals(fence, block.markdown)
            assertTrue(block.dataset.supportsSeriesChart)
            block.dataset
        }
        assertEquals(listOf(7, 5), charts.map { it.rows.size })
        assertEquals("estimated through 2024; UN medium projection from 2025 onward", charts[0].dataStatus)
        assertEquals("UN medium projection; approximate rounded values", charts[1].dataStatus)
        assertEquals("10.19 billion people", charts[1].seriesValue(4, 1))
        assertTrue(AnswerVisualCompletion.failures("Show a graph of population change", answer).isEmpty())
        val copy = AnswerDatasetProjection.markdown(answer)
        assertTrue(charts.all { it.dataStatus in copy && it.title in copy })
        assertTrue("| 2100 | 10.19 |" in copy && "Population (billion people)" in copy)
        assertFalse("gptmobile-visual" in copy)
        assertTrue("Post-peak change" in copy && copy.endsWith("Regional differences"))
    }

    @Test fun previewHidesIncompleteAndCompleteChartPayloadsAndPreservesCodeExamples() {
        val open = "Start\n```gptmobile-visual\n"
        for (end in 0..json.length) {
            assertEquals("Start\nLoading", AnswerDatasetProjection.streamingPreview(open + json.take(end), "Loading"))
        }
        val complete = "$open$json\n```\n"
        val partial = complete + "Middle\n~~~GPT-UI\n{"
        assertEquals("Start\nLoading\nMiddle\nLoading", AnswerDatasetProjection.streamingPreview(partial, "Loading"))
        assertEquals(1, AnswerDatasetProjection.visualRanges(partial).size)
        val example = "````markdown\n$complete````\n"
        assertEquals(example, AnswerDatasetProjection.streamingPreview(example, "Loading"))
    }

    @Test fun statusDescriptionsRemainBoundedPlainTextAndCannotClaimVerification() {
        val series = AnswerDataset(2, "line", "Trend", listOf("Year", "Value"), listOf(listOf("2024", "1"), listOf("2050", "2")))
        for (status in listOf("projected", "Forecast", "Observed 2019–24, estimates from 2025")) {
            val data = series.copy(dataStatus = status)
            assertEquals(data, AnswerDataset.parse(Json.encodeToString(data)))
        }
        for (status in listOf("verified", "verified projection", "observed\nresults", "estimated <b>markup</b>", "projected\u202E", "projected " + "x".repeat(151))) {
            assertNull(status, AnswerDataset.parse(Json.encodeToString(series.copy(dataStatus = status))))
        }
        assertNull(AnswerDataset.parse(Json.encodeToString(data.copy(dataStatus = "projected"))))
    }
}
