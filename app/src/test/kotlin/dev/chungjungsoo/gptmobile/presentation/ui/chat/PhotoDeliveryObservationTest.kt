package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoDeliveryObservationTest {
    @Test fun offscreenDrawCannotQualifyOnScrollWithoutANewDraw() {
        val events = mutableListOf<String>()
        val observer = PhotoDeliveryObservation(events::add)
        observer.positioned(100, 100, 49f, 100f)
        observer.drawn()
        observer.positioned(100, 100, 50f, 100f)
        assertEquals(listOf("PREVIEW_PLACED", "PREVIEW_DRAWN"), events)
        repeat(3) { observer.drawn() }
        assertEquals(1, events.count { it == "PREVIEW_DRAWN_IN_VIEWPORT" })
    }

    @Test fun invalidLayoutClearsPreviouslyVisibleBounds() {
        val events = mutableListOf<String>()
        val observer = PhotoDeliveryObservation(events::add)
        observer.positioned(100, 100, 100f, 100f)
        observer.positioned(0, 0, 0f, 0f)
        observer.drawn()
        assertEquals(0, events.count { it == "PREVIEW_DRAWN_IN_VIEWPORT" })
    }
}
