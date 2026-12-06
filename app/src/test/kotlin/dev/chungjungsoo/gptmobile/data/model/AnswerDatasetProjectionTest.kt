package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
