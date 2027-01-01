package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.presentation.ui.chat.answerPhotos
import dev.chungjungsoo.gptmobile.presentation.ui.chat.displayPhotoGroups
import dev.chungjungsoo.gptmobile.presentation.ui.chat.isPhotoReport
import dev.chungjungsoo.gptmobile.presentation.ui.chat.primaryPhotoReplyIndex
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerPhotoTimelineTest {
    private val group = PhotoGroup("Paris", listOf(PhotoHit("River", thumbnail = "https://thumb", page = "https://example.org/river", creator = "example.org", license = "", licenseUrl = "", provider = "Brave Images", previewId = "opaque")))

    private fun answer(vararg events: ApiState): Pair<String, List<AssistantTimelineItem>> = runBlocking {
        var content = ""
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(*events, ApiState.Done).collectApiStateUpdates(
            onUpdate = { text, _, items ->
                content = text
                timeline = items
            }
        )
        content to Json.decodeFromString<List<AssistantTimelineItem>>(Json.encodeToString(timeline))
    }

    @Test
    fun rowsAreSavedWithTheirToolCallAndLeaveTheAnswerTextAlone() {
        val (content, timeline) = answer(
            ApiState.ToolCall(0),
            ApiState.ToolCall(0, ToolPayloadMetrics(1, 1), photos = listOf(group)),
            ApiState.Success("Paris is pale stone.\n\nThe Seine crosses it.")
        )
        assertEquals("Paris is pale stone.\n\nThe Seine crosses it.", content)
        val placed = timeline.answerPhotos().single()
        assertEquals(0, placed.afterParts)
        assertEquals("Paris", placed.group.title)
        // The message keeps the address, so the photo can load again after its file expires.
        assertEquals("https://thumb", placed.group.photos.single().thumbnail)
    }

    @Test
    fun photosFromEarlierVersionsStillOpenWithoutAnAddress() {
        val saved = Json.encodeToString(group).replace(""""thumbnail":"https://thumb",""", "")
        assertTrue("thumbnail" !in saved)
        val hit = Json.decodeFromString<PhotoGroup>(saved).photos.single()
        assertEquals("", hit.thumbnail)
        assertEquals("opaque", hit.previewId)
    }

    @Test
    fun aLaterMetricUpdateKeepsTheRowAndPositionFollowsTheText() {
        val (_, timeline) = answer(
            ApiState.Success("Let me look."),
            ApiState.ToolCall(3, photos = listOf(group)),
            ApiState.ToolCall(3, ToolPayloadMetrics(2, 2)),
            ApiState.Success("Here it is.")
        )
        assertEquals(1, timeline.answerPhotos().single().afterParts)
    }

    @Test
    fun aWrittenAnswerWithPhotosIsNotAGalleryReply() {
        val (content, timeline) = answer(ApiState.ToolCall(0, photos = listOf(group)), ApiState.Success("Paris."))
        // Retry and Combined treat gallery replies differently, so an ordinary answer must not look like one.
        assertTrue(timeline.none { it.isPhotoReport() })
        assertTrue(timeline.displayPhotoGroups().isEmpty())
        val prompt = MessageV2(id = 7, chatId = 3, platformType = null, content = "Show me photos")
        val reply = MessageV2(id = 8, chatId = 3, linkedMessageId = 7, platformType = "main", content = content, timeline = timeline, currentRunId = "run")
        assertNull(primaryPhotoReplyIndex(prompt, listOf(reply)))
    }
}
