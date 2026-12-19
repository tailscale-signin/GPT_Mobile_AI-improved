package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerEditingStateTest {
    @Test fun foregroundFocusShowsTheChipWithEitherSoftOrHardwareKeyboard() {
        for (focus in listOf(false, true)) {
            for (ime in listOf(false, true)) {
                for (foreground in listOf(false, true)) {
                    assertEquals(focus && foreground, ComposerEditingState(focus, ime, foreground).showEffort)
                }
            }
        }
    }

    @Test fun modeTriggerCannotOverlapTextOrOpenAnUnsettledComposer() {
        assertEquals(false, ComposerEditingState(true, true, true, controlsSettled = false).showEffort)
        assertEquals(true, ComposerEditingState(true, true, true, controlsSettled = true).showEffort)
    }
}
