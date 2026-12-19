package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoundAnswerPresenceTest {
    @Test fun progressOnlyOutputNeverCountsAsTheFinalAnswerAcrossChunkBoundaries() {
        val output = "  <progress_update>I inspected the retained sources.</progress_update>\n"
        for (chunkSize in 1..output.length) {
            val presence = RoundAnswerPresence()
            output.chunked(chunkSize).forEach {
                presence.accept(it)
                assertFalse("chunk size $chunkSize", presence.hasAnswer)
            }
            presence.finish()
            assertFalse(presence.hasAnswer)
        }
    }

    @Test fun finalTextAfterPublicProgressIsAnAnswer() {
        val presence = RoundAnswerPresence()
        "<progress_update>Checking sources.</progress_update>Here is the result.".chunked(1).forEach(presence::accept)
        presence.finish()
        assertTrue(presence.hasAnswer)
    }

    @Test fun metadataAfterProgressStillNeedsAnAnswer() {
        val presence = RoundAnswerPresence()
        presence.accept("<progress_update>Checking.</progress_update><!-- chat_subject: Sources -->")
        presence.finish()
        assertFalse(presence.hasAnswer)
        presence.accept("The verified result.")
        assertTrue(presence.hasAnswer)
    }

    @Test fun sourceTranslationPreservesLiteralProgressTags() {
        val presence = RoundAnswerPresence(sourceTranslation = true)
        presence.accept("<progress_update>Translate this exact text.</progress_update>")
        assertTrue(presence.hasAnswer)
    }

    @Test fun atomicAnswerReplacementResetsPendingProgress() {
        val presence = RoundAnswerPresence()
        presence.accept("<progress_update>Unfinished progress")
        presence.replace("The published combined answer.")
        presence.finish()
        assertTrue(presence.hasAnswer)
    }

    @Test fun completionFlushesTextThatOnlyResemblesAProgressTag() {
        val presence = RoundAnswerPresence()
        presence.accept("<pro")
        assertFalse(presence.hasAnswer)
        presence.finish()
        assertTrue(presence.hasAnswer)
    }

    @Test fun trailingUnclosedProgressRequiresABoundaryEvenAfterAnswerText() {
        val presence = RoundAnswerPresence()
        presence.accept("The first result.")
        assertTrue(presence.hasAnswer)
        "<progress_update>Checking the next source.".chunked(1).forEach(presence::accept)
        assertTrue(presence.finish())
        assertTrue(presence.hasAnswer)
        assertFalse(presence.finish())
    }

    @Test fun unclosedProgressRequiresABoundaryWithoutInventingAnAnswer() {
        val presence = RoundAnswerPresence()
        presence.accept("<progress_update>Checking the source.")
        assertTrue(presence.finish())
        assertFalse(presence.hasAnswer)
    }

    @Test fun fragmentedThinkingOnlyOutputCannotLatchAVisibleAnswer() {
        for (output in listOf("<think>Reasoning only.</think>", "<THINK>Reasoning only.</THINK>")) {
            for (chunkSize in 1..output.length) {
                val presence = RoundAnswerPresence()
                output.chunked(chunkSize).forEach(presence::accept)
                presence.finish()
                assertFalse("chunk size $chunkSize", presence.hasAnswer)
            }
        }
    }

    @Test fun incompleteThinkingPrefixIsLiteralOnlyAfterCompletion() {
        val presence = RoundAnswerPresence()
        presence.accept("<thi")
        assertFalse(presence.hasAnswer)
        presence.finish()
        assertTrue(presence.hasAnswer)
    }

    @Test fun sourceTranslationNeverRequestsAProgressBoundary() {
        val presence = RoundAnswerPresence(sourceTranslation = true)
        presence.accept("<progress_update>Literal unfinished source")
        assertFalse(presence.finish())
        assertTrue(presence.hasAnswer)
    }
}
