package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.agent.CombinedCommittedDraft
import dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedDraftPacerTest {
    private fun draft(text: String) = ApiState.CombinedAnswer(text, CombinedCommittedDraft.report(text, "revision", emptyList(), setOf("a")))

    @Test fun aSlowSaveSkipsOldDraftsAndKeepsTheNewest() {
        var now = 0L
        val pacer = CombinedDraftPacer { now }
        pacer.offer(draft("One."))
        assertEquals("One.", pacer.take(force = false)?.text)
        now += 2_000_000_000L
        pacer.published()
        pacer.offer(draft("One.\n\nTwo."))
        pacer.offer(draft("One.\n\nTwo.\n\nThree."))
        assertNull("The next save waits twice as long as the last one took", pacer.take(force = false))
        now += 4_000_000_000L
        assertEquals("One.\n\nTwo.\n\nThree.", pacer.take(force = false)?.text)
        assertNull(pacer.take(force = true))
        pacer.published()
        pacer.offer(draft("Last."))
        assertEquals("The end of the stream does not wait", "Last.", pacer.take(force = true)?.text)
    }

    @Test fun onlyDraftsAreHeldBack() {
        assertTrue(CombinedDraftPacer.isDraft(draft("Text.")))
        assertFalse(CombinedDraftPacer.isDraft(ApiState.CombinedAnswer("Text.", CombinedQualityReport(complete = true))))
        assertFalse(CombinedDraftPacer.isDraft(ApiState.CombinedAnswer("Text.", CombinedCommittedDraft.fromFinal("Text.", CombinedQualityReport()))))
    }

    @Test fun aStreamThatEndsWithAnErrorStillShowsItsNewestDraft() = runTest {
        val paragraphs = (1..30).map { "Paragraph $it of the answer." }
        val published = mutableListOf<String>()
        var now = 0L
        flow {
            for (count in 1..paragraphs.size) emit(draft(paragraphs.take(count).joinToString("\n\n")))
            emit(ApiState.Error("The provider stopped."))
        }.collectApiStateUpdates(
            onUpdate = { _, _, _ -> },
            onCombinedAnswer = { content, _, _ ->
                published += content
                now += 3_000_000_000L
                true
            },
            nanoTimeProvider = { now }
        )
        assertEquals(paragraphs.joinToString("\n\n"), published.last())
        assertTrue("${published.size} saves for ${paragraphs.size} drafts", published.size <= 3)
    }
}
