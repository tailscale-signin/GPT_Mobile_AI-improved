package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.COMBINED_RECOVERY_MARKER
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.agent.CombinedPayload
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedReplyBodyTest {
    private fun manifest(text: String, count: Int) =
        CombinedManifestReference("document", "run", "revision", text.length, count, researchHash(text))

    private fun page(text: String, sequence: Int = 0, start: Int = 0) =
        CombinedDocumentBlock(sequence, start, text, researchHash(text), emptyList())

    @Test fun aPreviewInsideCodeCannotHideTheRealFollowUp() = runBlocking {
        val body = "Android backup restore can stall during validation.\n~~~text\n" +
            "a".repeat(CombinedPayload.PAGE_CHARACTERS * 9) +
            "\n~~~\nCheck the archive integrity.\nNext questions:\n- How can I verify Android backup integrity?"
        val blocks = CombinedPayload.pages(body).mapIndexed { index, (start, text) -> page(text, index, start) }.toList()
        val expected = manifest(body, blocks.size)
        val requests = mutableListOf<Pair<Int, Int>>()
        val visible = combinedReplyBody(expected) { ref, first, count ->
            assertEquals(expected, ref)
            requests.add(first to count)
            blocks.subList(first, first + count)
        }
        assertEquals(listOf(0 to 8, 8 to 2), requests)
        assertEquals(body, visible)
        assertFalse(ChatResponseActionParser.shouldShowContinuePrompt(visible, false))
        val actions = ChatResponseActionParser.suggestedReplies(visible, "Android backup restore stalls")
        assertEquals("How can I verify Android backup integrity?", actions.single().actionPrompt)
    }

    @Test fun hidesMetadataReasoningAndRecoveryAppendixBeforeDetectingContinue() = runBlocking {
        val visible = "First section. Should I continue with part 2?"
        val body = "<!-- chat_subject: Archive -->\n<think>Private question</think>\n$visible\n$COMBINED_RECOVERY_MARKER\nMore text."
        val actual = combinedReplyBody(manifest(body, 1)) { _, _, _ -> listOf(page(body)) }
        assertEquals(visible, actual)
        assertTrue(ChatResponseActionParser.shouldShowContinuePrompt(actual, false))
    }

    @Test fun missingReorderedOrMismatchedPagesNeverProduceAPartialAnswer() = runBlocking {
        val body = "Should I continue?"
        val ref = manifest(body, 1)
        val broken = listOf(
            emptyList(),
            listOf(page(body, 1)),
            listOf(page(body, start = 1)),
            listOf(page(body.dropLast(1))),
            listOf(page(body.replace('?', '!')))
        )
        for (pages in broken) {
            assertEquals("", combinedReplyBody(ref) { _, _, _ -> pages })
        }
        assertEquals("", combinedReplyBody(ref) { _, _, _ -> error("Removed document") })
    }

    @Test fun oversizeManifestsAreRejectedBeforeReading() = runBlocking {
        val ref = manifest("Answer", 1)
        var reads = 0
        for (bad in listOf(ref.copy(bodyLength = Int.MAX_VALUE), ref.copy(blockCount = Int.MAX_VALUE), ref.copy(blockCount = 0))) {
            val reply = combinedReplyBody(bad) { _, _, _ ->
                reads++
                emptyList()
            }
            assertEquals("", reply)
        }
        assertEquals(0, reads)
    }

    @Test(expected = CancellationException::class)
    fun cancellationDuringASwitchIsPropagated() {
        runBlocking { combinedReplyBody(manifest("Answer", 1)) { _, _, _ -> throw CancellationException() } }
    }
}
