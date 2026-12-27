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

    @Test fun previewsAndBothClipboardFormatsUseOnlyVisibleText() {
        val raw = "<think>Private</think>Summary. <details>**Visible**</details>"
        val message = reply.copy(content = raw, timeline = emptyList())
        val presentation = message.favoritePresentation(false)
        val voice = requireNotNull(message.favoriteVoiceDetails())
        assertEquals("Summary. \n**Visible**\n", favoriteCopyText(presentation, voice, markdown = true))
        assertTrue("Visible" in favoriteCopyText(presentation, voice, markdown = false))
        for (markdown in listOf(true, false)) {
            assertFalse("Private" in favoriteCopyText(presentation, voice, markdown))
            assertFalse("Private" in favoriteCopyText(presentation, null, markdown))
        }
        assertEquals(voice.text, favoriteSnippet(raw))
        assertEquals("Public", favoriteSnippet("Public<thi"))
        assertEquals("Public", favoriteSnippet("Public<analysis>Private"))
        assertEquals("", favoriteSnippet("<think>" + "private".repeat(100) + "</think>Public"))
        assertEquals("`<think>code</think>`", favoriteSnippet("`<think>code</think>`"))
    }

    @Test fun hiddenOnlyAnswersCannotReappearThroughTheTimelineOrCopyFallback() {
        val message = reply.copy(content = "<think>Private</think>")
        val presentation = message.favoritePresentation(false)
        val voice = requireNotNull(message.favoriteVoiceDetails())
        assertEquals("", presentation.text)
        assertTrue(presentation.timeline.isEmpty())
        assertEquals(FavoriteActions(false, false), presentation.actions(voice, null))
        assertEquals("", favoriteCopyText(presentation, voice, markdown = true))
        assertEquals("", favoriteCopyText(reply.favoritePresentation(false), voice, markdown = false))
    }

    @Test fun timelineOnlyVoiceAnswersSurviveToolBoundariesAndSplitReasoningTags() {
        val message = reply.copy(content = "")
        assertNull(message.favoriteVoiceDetails())
        val restored = message.favoritePresentation(false)
        assertEquals(listOf(first, last), restored.timeline)
        assertEquals(reply.content, favoriteCopyText(restored, null, markdown = true))
        assertEquals(FavoriteActions(true, true), restored.actions(null, null))
        val hidden = reply.copy(content = "<think>Private</think>" + reply.content)
        assertEquals(listOf(first, last), hidden.favoritePresentation(false).timeline)
        assertTrue(requireNotNull(hidden.favoriteVoiceDetails()).allowOriginal)
        val split = message.copy(timeline = listOf(first.copy(content = "<thi"), last.copy(content = "nk>Private</think>Public")))
        val clean = requireNotNull(split.favoriteVoiceDetails())
        assertEquals("Public", clean.text)
        assertFalse(clean.allowOriginal)
        val presentation = split.favoritePresentation(false)
        assertEquals("Public", presentation.text)
        assertTrue(presentation.timeline.isEmpty())
        val legacy = message.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER), first))
        assertNull(legacy.favoriteVoiceDetails())
        assertEquals(AssistantTimelineItemType.LEGACY_ORDER, legacy.favoritePresentation(false).timeline.single().type)
        assertFalse(legacy.favoritePresentation(false).hasHighlightableContent)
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
