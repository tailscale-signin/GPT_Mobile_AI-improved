package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPromptBoundaryTest {
    private val boundary = ChatPromptBoundary()

    @Test fun oneSwipeAndItsFlingStopExactlyAtThePrompt() {
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(25f, 65, true))
        assertEquals(30f, boundary.consume(70f, 40, true))
        assertEquals(8f, boundary.consume(8f, 0, true))
        assertTrue(boundary.stopFling(3000f))
        assertEquals(47f, boundary.consume(47f, 0, false))
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(5f, 0, true))
        assertEquals(0f, boundary.consume(15f, -5, true))
        assertFalse(boundary.stopFling(3000f))
    }

    @Test fun aFlingCanReachTheStopButCannotCountAsAnotherDrag() {
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(40f, 90, true))
        assertFalse(boundary.stopFling(2000f))
        assertEquals(15f, boundary.consume(65f, 50, false))
        assertEquals(5f, boundary.consume(5f, 0, false))
        boundary.beginGesture()
        assertEquals(10f, boundary.consume(10f, 0, false))
        assertEquals(0f, boundary.consume(10f, 0, true))
    }

    @Test fun roundedArrivalEnablesOnlyTheNextGesture() {
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(0.8f, 1, true))
        boundary.reachedPrompt()
        assertTrue(boundary.stopFling(200f))
        assertEquals(0.2f, boundary.consume(0.2f, 0, false))
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(0.3f, 0, true))
        assertEquals(0f, boundary.consume(2f, 0, false))
    }

    @Test fun autoPositioningRequiresTwoPullsAndReadingDownRearmsTheStop() {
        boundary.beginGesture()
        assertEquals(40f, boundary.consume(40f, 0, true))
        assertEquals(30f, boundary.consume(30f, 0, true))
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(-35f, 0, true))
        assertFalse(boundary.stopFling(-500f))
        assertEquals(5f, boundary.consume(40f, 35, true))
        boundary.beginGesture()
        assertEquals(0f, boundary.consume(30f, 0, true))
        assertEquals(0f, boundary.consume(-45f, -30, true))
        assertEquals(5f, boundary.consume(20f, 15, true))
    }

    @Test fun historyRemainsFreeAndASecondWheelBurstCanEnterIt() {
        assertEquals(0f, boundary.consume(50f, -20, true))
        boundary.recordInput(false, 0)
        assertEquals(30f, boundary.consume(50f, 20, true))
        boundary.recordInput(false, 100)
        assertEquals(50f, boundary.consume(50f, 0, true))
        boundary.recordInput(false, 400)
        assertEquals(0f, boundary.consume(50f, 0, true))
        assertEquals(0f, boundary.consume(Float.NaN, 0, true))
    }
}
