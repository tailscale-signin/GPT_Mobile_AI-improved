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
        assertTrue(ResearchAnswerPatch.describe(patch)!!.contains("Third finding"))
        assertNull(ResearchAnswerPatch.apply(candidate + "!", digest, patch))
    }

    @Test fun acceptsHarmlessWrappingAndNamesTheExactShapeProblem() {
        val candidate = "First claim. Second claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val patch = packet(digest, edit("First claim", "First finding"))
        assertEquals("First finding. Second claim.", ResearchAnswerPatch.apply(candidate, digest, "```json\n$patch\n```"))
        // The candidate is already bound by the caller, so a digest the model miscopied selects nothing else.
        assertEquals("First finding. Second claim.", ResearchAnswerPatch.apply(candidate, digest, packet("wrong", edit("First claim", "First finding"))))
        assertEquals("First finding. Second claim.", ResearchAnswerPatch.apply(candidate, digest, """{"replacements":[${edit("First claim", "First finding")}]}"""))
        val rejection = IntelligenceWorkflowSession.AdvisoryRejection.entries.associateBy { it.name }
        assertEquals(rejection["JSON_INVALID"], ResearchAnswerPatch.rejection("} not JSON {"))
        assertEquals(rejection["OBJECT_REQUIRED"], ResearchAnswerPatch.rejection("[]"))
        assertEquals(rejection["FIELDS_INVALID"], ResearchAnswerPatch.rejection("""{"edits":[]}"""))
        assertEquals(rejection["ITEM_COUNT_INVALID"], ResearchAnswerPatch.rejection(packet(digest, "")))
        assertEquals(rejection["TEXT_LENGTH_INVALID"], ResearchAnswerPatch.rejection(packet(digest, edit("same", "same"))))
        assertNull(ResearchAnswerPatch.rejection(patch))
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
