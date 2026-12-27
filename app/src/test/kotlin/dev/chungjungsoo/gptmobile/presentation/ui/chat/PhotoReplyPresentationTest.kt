package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voicePhotoGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoReplyPresentationTest {
    private val prompt = MessageV2(id = 7, chatId = 3, platformType = null, content = "Show photos of France")
    private val group = PhotoGroup("Paris", listOf(PhotoHit("River", page = "https://example.org/river", creator = "Lou", license = "CC0", licenseUrl = "", provider = "Openverse")))
    private val report = AssistantTimelineItem(
        AssistantTimelineItemType.TEXT,
        content = "**Photo results** · 1 photo",
        outputLineage = OutputLineage(OutputOrigin.APPLICATION_REPORT),
        photoGroups = listOf(group)
    )
    private val reply = MessageV2(id = 8, chatId = 3, linkedMessageId = 7, platformType = "main", content = report.content, timeline = listOf(report), currentRunId = "run", ownershipFence = 4)
    private val slot = MessageV2(chatId = 3, platformType = "other", content = "")
    private val run = AgentRun("run", 3, 7, 8, "main", "provider", "model", ownershipFence = 4)

    @Test
    fun primaryCanOccupyAnyCombinedSlotButCannotReplaceOtherAnswers() {
        assertEquals(1, primaryPhotoReplyIndex(prompt, listOf(slot, reply)))
        assertEquals(0, primaryPhotoReplyIndex(prompt, listOf(reply, slot)))
        assertNull(primaryPhotoReplyIndex(prompt, listOf(reply, slot.copy(linkedMessageId = 7, currentRunId = "other"))))
        assertNull(primaryPhotoReplyIndex(prompt, listOf(reply, slot.copy(currentRunId = "combined-synthesis:7"))))
        assertNull(primaryPhotoReplyIndex(prompt, listOf(reply, reply.copy(platformType = "other"))))
        assertNull(primaryPhotoReplyIndex(prompt.copy(id = 9), listOf(reply)))
        assertNull(primaryPhotoReplyIndex(prompt.copy(chatId = 5), listOf(reply)))
    }

    @Test
    fun revisionAndAuthorshipAreNeverInferredFromMatchingText() {
        val model = report.copy(outputLineage = OutputLineage(OutputOrigin.MODEL_TEXT))
        val historical = AssistantRevision(report.content, createdAt = 1, timeline = listOf(model))
        val selected = reply.copy(revisions = listOf(historical), activeRevisionIndex = 0)
        assertNull(primaryPhotoReplyIndex(prompt, listOf(selected)))
        assertTrue(listOf(model, report.copy(type = AssistantTimelineItemType.NOTICE)).displayPhotoGroups().isEmpty())
        assertEquals(listOf(group), listOf(model, report).displayPhotoGroups())
    }

    @Test
    fun blockedAppSearchStillSelectsItsSlotAndOffersSpecificGuidance() {
        for (code in listOf("PHOTO_SUBJECT_REQUIRED", "PHOTO_RESULTS_EMPTY", "PHOTO_SEARCH_UNAVAILABLE", "PHOTO_SEARCH_MODE_UNSUPPORTED")) {
            val failure = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, profileFailure = ProfileFailureRecord(code, retryAllowed = false))
            assertEquals(1, primaryPhotoReplyIndex(prompt, listOf(slot, reply.copy(content = "", timeline = listOf(failure)))))
            assertTrue(!photoFailureMessage(code).isNullOrBlank())
        }
        assertNull(photoFailureMessage("PROVIDER_ERROR"))
    }

    @Test
    fun voiceGalleryFollowsOnlyTheOwnedReply() {
        fun display(message: MessageV2 = reply, text: String = report.content, stopped: Set<String> = emptySet()) =
            voicePhotoGroups(VoiceMessageIdentity(8, "run"), 3, "main", 4, text, listOf(listOf(slot, message)), run, stopped)

        assertEquals(listOf(group), display())
        assertTrue(display(text = "different answer").isEmpty())
        assertTrue(display(stopped = setOf("run")).isEmpty())
        assertTrue(display(reply.copy(id = 9)).isEmpty())
        assertTrue(display(reply.copy(chatId = 6)).isEmpty())
        assertTrue(display(reply.copy(currentRunId = "replacement")).isEmpty())
        assertTrue(display(reply.copy(ownershipFence = 5)).isEmpty())
        assertTrue(display(reply.copy(platformType = "other")).isEmpty())
        val proof = PrivacyProtectionReceipt.create(report.content, listOf(PrivacyProtectedRange(2, 7)))
        assertTrue(display(reply.copy(timeline = listOf(report, AssistantTimelineItem(AssistantTimelineItemType.NOTICE, privacyProtection = proof)))).isEmpty())
    }
}
