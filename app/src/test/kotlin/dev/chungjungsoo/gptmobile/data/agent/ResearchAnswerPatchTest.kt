package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** Both PRO corrections in the reported run were thrown away for reasons like these. */
    @Test fun extraAndUnchangedRowsDoNotDiscardTheUsefulOnes() {
        val candidate = (1..6).joinToString(" ") { "Claim number $it stands." }
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val six = (1..6).joinToString(",") { edit("Claim number $it stands.", "Finding $it holds.") }
        assertEquals((1..6).joinToString(" ") { "Finding $it holds." }, ResearchAnswerPatch.apply(candidate, digest, packet(digest, six)))
        val withNoise = edit("Claim number 1 stands.", "Claim number 1 stands.") + "," + edit("", "x") + "," + edit("Claim number 2 stands.", "Finding 2 holds.")
        assertEquals(candidate.replace("Claim number 2 stands.", "Finding 2 holds."), ResearchAnswerPatch.apply(candidate, digest, packet(digest, withNoise)))
        assertFalse(ResearchAnswerPatch.describe(packet(digest, withNoise))!!.contains("Claim number 1"))
    }

    @Test fun onlyTheLastAttemptSkipsAPassageItCannotLocate() {
        val candidate = "First claim. Second claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val patch = packet(digest, edit("Missing claim.", "Fact.") + "," + edit("Second claim.", "Second finding."))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, patch))
        assertEquals("First claim. Second finding.", ResearchAnswerPatch.apply(candidate, digest, patch, partial = true))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("Missing claim.", "Fact.")), partial = true))
    }

    @Test fun anEditCannotTalkToTheReaderAboutTheDraft() {
        val candidate = "First claim. Second claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val leak = edit("Second claim.", "The links cited in the draft have no retained passages.")
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, leak)))
        assertEquals("First finding. Second claim.", ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("First claim.", "First finding.") + "," + leak)))
    }

    @Test fun aRewriteLosesItsNoteAboutTheDraftAndKeepsTheRest() {
        val note = "**Evidence gap:** Two links cited in the draft have no retained passages."
        assertEquals("First finding.\n\nSecond finding.", ResearchAnswerPatch.withoutInternalNotes("First claim.", "First finding.\n\nSecond finding.\n\n$note"))
        // An answer about a sports draft is untouched, and an answer is never emptied.
        val sports = "Orion Example was picked first in the draft."
        assertEquals(sports, ResearchAnswerPatch.withoutInternalNotes("", sports))
        assertEquals(note, ResearchAnswerPatch.withoutInternalNotes("", note))
    }

    @Test fun rejectsAmbiguousOverlappingAndMalformedEdits() {
        val candidate = "A claim. A claim. Another claim."
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("A claim", "Fact"))))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("Another claim", "Fact") + "," + edit("claim.", "Fact"))))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, "not JSON"))
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit("missing", "Fact"))))
    }

    @Test fun packetCommentaryCannotReplaceReaderFacingFacts() {
        val candidate = "He died on July 24, 2025. [S1]"
        val digest = IntelligenceExecutionPolicy.digest(candidate)
        val note = "The supplied excerpts do not specify the year."
        assertNull(ResearchAnswerPatch.apply(candidate, digest, packet(digest, edit(candidate, note))))
        assertEquals(candidate, ResearchAnswerPatch.withoutInternalNotes(candidate, "$candidate\n\n$note"))
    }
}
