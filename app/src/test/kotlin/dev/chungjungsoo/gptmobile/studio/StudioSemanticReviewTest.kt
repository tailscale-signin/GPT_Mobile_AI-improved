package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSemanticReviewTest {
    @Test fun subjectMentionsUseWholeWordsAndSupportedAliases() {
        assertEquals(listOf("car", "dog", "person", "sofa"), StudioSemanticReview.mentions("A woman on a couch, two dogs, and cars"))
        assertTrue(StudioSemanticReview.mentions("Carpet, dogwood, birdhouse").isEmpty())
    }

    @Test fun observationReportsOnlySupportedSubjects() {
        val review = StudioSemanticReview.compare("A dog beside a cat", listOf("dog", "dog", "unknown"))
        assertEquals(listOf("dog"), review.detected)
        assertEquals(listOf("dog"), review.overlapping)
        assertEquals(listOf("cat"), review.notDetected)
    }

    @Test fun negatedSubjectsAreMentionsNotRequirements() {
        val review = StudioSemanticReview.compare("A forest with no people", emptyList())
        assertEquals(listOf("person"), review.mentioned)
        assertTrue(review.overlapping.isEmpty())
    }
}
