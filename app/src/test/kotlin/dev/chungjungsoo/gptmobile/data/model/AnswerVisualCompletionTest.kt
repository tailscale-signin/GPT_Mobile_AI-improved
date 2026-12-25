package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerVisualCompletionTest {
    private val chart = "```gptmobile-visual\n{\"version\":2,\"type\":\"line\",\"title\":\"Trend\",\"columns\":[\"Time\",\"Value\"],\"rows\":[[\"A\",\"1\"],[\"B\",\"2\"]]}\n```"

    @Test fun explicitGraphCannotBeSatisfiedByTableAlone() {
        assertEquals(listOf("REQUESTED_GRAPH_MISSING"), AnswerVisualCompletion.failures("Show a graph of the results", "|A|B|"))
        assertTrue(AnswerVisualCompletion.failures("Show a graph of the results", chart).isEmpty())
        assertTrue(AnswerVisualCompletion.failures("Show a graph of the results", "There is insufficient numerical data to create a graph.").isEmpty())
    }

    @Test fun invalidAndIncompleteNativeBlocksAreDetected() {
        assertTrue("INVALID_OR_INCOMPLETE_VISUAL" in AnswerVisualCompletion.failures("Show results", chart.dropLast(3)))
        assertTrue("INVALID_OR_INCOMPLETE_VISUAL" in AnswerVisualCompletion.failures("Show results", chart.replace("\"1\"", "\"NaN\"")))
    }

    @Test fun respectsProseAndCodeRequestsAndOuterFences() {
        assertFalse(AnswerDataset.requiresGraph("Create a graph renderer implementation"))
        assertFalse(AnswerDataset.requiresGraph("Show the results without graphs"))
        assertTrue(AnswerVisualCompletion.failures("Explain the syntax", "````markdown\n$chart\n````").isEmpty())
    }
}
