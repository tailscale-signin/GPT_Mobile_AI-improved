package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerEditingStateTest {
    @Test fun visibleSoftKeyboardAndForegroundEditorAreBothRequired() {
        for (focus in listOf(false, true)) {
            for (ime in listOf(false, true)) {
                for (foreground in listOf(false, true)) {
                    assertEquals(focus && ime && foreground, ComposerEditingState(focus, ime, foreground).showEffort)
                }
            }
        }
    }
}
