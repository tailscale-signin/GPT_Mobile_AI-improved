package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPhotoFrameTest {
    private fun frame(width: Int, height: Int, density: Float = 3f, single: Boolean = true): ChatPhotoFrame {
        val hit = PhotoHit("Portrait", "", "", "", "", "", "", previewWidth = width, previewHeight = height)
        return ChatPhotoFrame.forPhoto(hit, density, single, 1.55f, 520f)
    }

    @Test fun oldMessagesAndInvalidMetadataReserveTheOriginalFrame() {
        for ((w, h) in listOf(0 to 0, 200 to 0, -1 to 40, 8192 to 8192, Int.MAX_VALUE to 300)) {
            assertEquals(ChatPhotoFrame(1.55f, 520f), frame(w, h))
        }
    }

    @Test fun portraitsKeepTheirShapeWithoutTakingOverTheEntirePhone() {
        val portrait = frame(1080, 1440)
        assertEquals(0.75f, portrait.aspect, 0.001f)
        assertEquals(390f, portrait.maxWidthDp / portrait.aspect, 0.001f)
        for (density in listOf(1f, 2.75f, 3.5f, Float.NaN)) {
            for ((w, h) in listOf(240 to 480, 1600 to 1200, 3500 to 300, 96 to 720, 1920 to 1080)) {
                val result = frame(w, h, density)
                assertTrue(result.maxWidthDp in 156f..520f)
                assertTrue(result.maxWidthDp / result.aspect <= 390.01f)
            }
        }
    }

    @Test fun aTinySinglePreviewDoesNotStretchToTheWidthOfTheWholeReply() {
        assertEquals(156f, frame(240, 192).maxWidthDp, 0.01f)
        assertEquals(520f, frame(1600, 900).maxWidthDp, 0.01f)
        assertTrue(frame(240, 192, single = false).maxWidthDp > frame(240, 192).maxWidthDp)
    }
}
