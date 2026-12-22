package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchAttemptWindowTest {
    @Test fun fastCannotSpendTheEntireDeadlineOnTheFirstRead() {
        assertEquals(4000L, SearchAttemptWindow.millis(6000, 8000, true, false, null))
        assertEquals(2000L, SearchAttemptWindow.millis(2000, 8000, false, false, null))
        assertEquals(6000L, SearchAttemptWindow.millis(6000, 8000, false, false, null))
    }

    @Test fun coldInstantAccommodatesHandshakeAndPreservesFailover() {
        assertEquals(2000L, SearchAttemptWindow.millis(2800, 8000, true, true, null))
        assertEquals(700L, SearchAttemptWindow.millis(1400, 8000, true, true, null))
        assertEquals(1400L, SearchAttemptWindow.millis(1400, 8000, false, true, null))
    }

    @Test fun historicalEstimatesCannotOverrideCurrentDeadlines() {
        assertEquals(900L, SearchAttemptWindow.millis(2800, 8000, true, true, 120))
        assertEquals(500L, SearchAttemptWindow.millis(500, 8000, true, true, Long.MAX_VALUE))
        assertEquals(800L, SearchAttemptWindow.millis(2800, 800, true, true, null))
        assertEquals(0L, SearchAttemptWindow.millis(-1, 8000, true, false, null))
    }
}
