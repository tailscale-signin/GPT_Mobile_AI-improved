package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchAnswerPatchTest {
    private fun packet(digest: String, edits: String) = """{"candidateDigest":"$digest","replacements":[$edits]}"""
    private fun edit(before: String, after: String) = """{"before":"$before","after":"$after"}"""

    @Test fun appliesOnlyBoundUniqueReplacements() {
        val candidate = "First claim. Second claim. Third claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val patch = packet(digest, edit("First claim", "First finding") + "," + edit("Third claim", "Third finding"))
        assertEquals("First finding. Second claim. Third finding.", ResearchAnswerPatch.apply(candidate, digest, patch))
        assertTrue(ResearchAnswerPatch.describe(patch, digest)!!.contains("Third finding"))
        assertNull(ResearchAnswerPatch.apply(candidate + "!", digest, patch))
    }

    @Test fun rejectsAmbiguousOverlappingAndMalformedEdits() {
        val candidate = "A claim. A claim. Another claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("A claim", "Fact"))))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("Another claim", "Fact") + "," + edit("claim.", "Fact"))))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, "not JSON"))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("missing", "Fact"))))
    }
}
