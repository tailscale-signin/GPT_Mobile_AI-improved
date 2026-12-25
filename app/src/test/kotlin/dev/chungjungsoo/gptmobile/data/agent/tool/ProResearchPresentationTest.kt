package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProResearchPresentationTest {
    @Test fun proAddsCommentaryAndRelevantTheorySearches() {
        val original = listOf("primary evidence", "timeline", "corrections")
        val directions = ProResearchPresentation.directions("Why did the incident happen?", original)
        assertEquals(original, directions.filter { it in original })
        assertTrue(directions.any { "blogs" in it })
        assertTrue(directions.any { "theories" in it })
        assertFalse(ProResearchPresentation.directions("Explain the history", original).any { "theories" in it })
        assertTrue(ProResearchPresentation.directions("Answer briefly", emptyList()).isEmpty())
    }

    @Test fun guidanceSeparatesSpeculationAndRequiresEvidence() {
        val guidance = ProResearchPresentation.guidance("What caused the incident?")
        assertTrue("clearly labeled" in guidance)
        assertTrue("opposing evidence" in guidance)
        assertTrue("popularity alone" in guidance)
        assertFalse("reported theories" in ProResearchPresentation.guidance("Describe a historical building"))
    }

    @Test fun proVisualsRespectCapacityAndTextOnlyRequests() {
        assertEquals("", AnswerDataset.proVisualInstruction(2048))
        assertTrue("gptmobile-visual" in AnswerDataset.proVisualInstruction(8192))
        assertFalse(AnswerDataset.allowsAutomaticVisuals("Use text only"))
        assertTrue(AnswerDataset.allowsAutomaticVisuals("Compare annual revenue"))
    }
}
