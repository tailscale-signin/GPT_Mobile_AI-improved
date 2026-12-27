package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioImageControlsTest {
    private val request = StudioRequest(
        StudioModel(StudioRoute.OPENROUTER, "original", "Original"),
        "Restore face",
        StudioOperation.INPAINT,
        references = listOf("input.png"),
        mask = "mask.png",
        seed = 33,
        localCaption = "Portrait by the lake"
    )
    private val image = StudioImage("id", 1, "result.png", request, StudioReceipt("Original", ""), 800, 600, 256, 1)

    @Test
    fun savedDefaultsRetryPreservesInputsWhileNewEditsOnlyCarryTheSelectedResult() {
        val defaults = StudioForm(route = StudioRoute.DEVICE, seed = "42", quality = StudioQuality.PRO)
        val retry = defaults.forImage(image, null)
        assertEquals(StudioRoute.DEVICE, retry.route)
        assertEquals("42", retry.seed)
        assertEquals(request.references, retry.references)
        assertEquals(request.mask, retry.mask)
        assertEquals(request.operation, retry.operation)
        assertEquals(request.prompt, retry.prompt)
        assertEquals(request.localCaption, retry.localCaption)
        assertEquals(image.id, retry.parent)
        val next = defaults.forImage(image, StudioOperation.EDIT)
        assertEquals(listOf(image.path), next.references)
        assertEquals("", next.prompt)
        assertEquals("", next.localCaption)
        assertNull(next.mask)
        assertEquals(StudioQuality.PRO, next.quality)
        assertEquals("33", image.draft(null).seed)
    }

    @Test
    fun privateEditsAndRetriesNeverInheritACloudProfileOrChangeTheSavedChoice() {
        val cloud = StudioForm(
            route = StudioRoute.OPENROUTER,
            key = request.model.key,
            style = "Ink",
            quality = StudioQuality.ADVANCED,
            ratio = "4:5",
            count = 2
        )
        for (operation in listOf(StudioOperation.EDIT, StudioOperation.VARIATION, null)) {
            val local = cloud.forImage(image, operation, privateMode = true)
            assertEquals(StudioRoute.DEVICE, local.route)
            assertNull(local.key)
            assertEquals("Ink", local.style)
            assertEquals(StudioQuality.ADVANCED, local.quality)
            assertEquals(1, local.count)
            assertEquals("", local.ratio)
            assertEquals(if (operation == null) request.references else listOf(image.path), local.references)
            val public = cloud.forImage(image, operation, privateMode = false)
            assertEquals(request.model.key, public.key)
            assertEquals(2, public.count)
            assertEquals("4:5", public.ratio)
        }
    }

    @Test
    fun selectionIsExclusiveAndDoesNotExpandAfterRoomIdentityChanges() {
        val value = mutableStateOf<String?>(null)
        val current = StudioSelection(value, "1/10/")
        val other = image.copy(id = "other")
        assertFalse(current.expanded(image))
        current.toggle(image)
        assertTrue(current.expanded(image.copy(favourite = true)))
        assertFalse(StudioSelection(value, "1/11/").expanded(image))
        current.toggle(other)
        assertFalse(current.expanded(image))
        assertTrue(current.expanded(other))
        current.toggle(other)
        assertNull(value.value)
    }

    @Test
    fun portraitAndPanoramaPanStayInsideFittedBitmapWithZoomCentredUnderFinger() {
        val screen = IntSize(400, 800)
        val panorama = IntSize(2000, 500)
        val zoom = StudioZoom().transform(screen, panorama, 2f, Offset(100f, 450f))
        assertEquals(2f, zoom.scale)
        assertEquals(Offset(100f, 0f), zoom.pan)
        assertEquals(Offset(-200f, 0f), zoom.transform(screen, panorama, 1f, delta = Offset(-800f, 500f)).pan)
        val portrait = IntSize(300, 2400)
        val limit = StudioZoom().transform(screen, portrait, 9f, delta = Offset(900f, 9000f))
        assertEquals(6f, limit.scale)
        assertEquals(Offset(100f, 2000f), limit.pan)
        assertEquals(StudioZoom(), limit.transform(screen, portrait, 0.01f))
        assertEquals(zoom, zoom.transform(screen, panorama, Float.NaN))
        assertEquals(StudioZoom(), zoom.transform(IntSize.Zero, panorama, 1f))
    }
}
