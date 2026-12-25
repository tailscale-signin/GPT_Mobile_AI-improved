package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerViewportTest {
    @Test fun precompositionHiddenTabsAndBackgroundDrawsDoNotStartTheVisibilityTimer() {
        val viewport = AnswerViewport()
        assertEquals("DRAW_ONLY", viewport.observe(true, true, true, true))
        viewport.intersects = false
        assertNull(viewport.observe(true, true, true, true))
        viewport.intersects = true
        assertNull(viewport.observe(false, true, true, true))
        assertNull(viewport.observe(true, false, true, true))
        assertNull(viewport.observe(true, true, false, true))
        assertNull(viewport.observe(true, true, true, false))
        assertEquals("IN_VIEW", viewport.observe(true, true, true, true))
        assertNull(viewport.observe(true, true, true, true))
    }
}
