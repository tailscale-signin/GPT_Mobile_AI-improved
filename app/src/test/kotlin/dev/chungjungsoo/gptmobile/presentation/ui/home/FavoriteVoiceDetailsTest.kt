package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteVoiceDetailsTest {
    private val first = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Summary.\n\n")
    private val last = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Link https://example.org")
    private val reply = MessageV2(
        platformType = "voice",
        content = first.content + last.content,
        timeline = listOf(first, AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 1), last)
    )

    @Test fun detailsUseTheTranscriptOffsetsAcrossToolsAndPreserveTheOriginalWhenSafe() {
        val details = requireNotNull(reply.favoriteVoiceDetails())
        assertEquals(VoiceSpeechText.richDetails(reply.content), details.text)
        assertTrue(details.allowOriginal)
        assertNull(reply.copy(timeline = emptyList()).favoriteVoiceDetails())
        assertNull(reply.copy(currentRunId = "combined-synthesis:saved").favoriteVoiceDetails())
        assertFalse(requireNotNull(reply.copy(content = "Revised").favoriteVoiceDetails()).allowOriginal)
    }

    @Test fun explicitDetailsAreUnwrappedWithoutMakingHiddenReasoningAvailableOnJump() {
        val raw = "<think>Private</think>Summary. <details>Visible facts</details>"
        val details = requireNotNull(reply.copy(content = raw, timeline = emptyList()).favoriteVoiceDetails())
        assertTrue("Visible facts" in details.text)
        assertFalse("Private" in details.text)
        assertFalse("<details>" in details.text)
        assertFalse(details.allowOriginal)
        assertEquals("", reply.copy(content = "<think>Private</think>").favoriteVoiceDetails()?.text)
    }
}
