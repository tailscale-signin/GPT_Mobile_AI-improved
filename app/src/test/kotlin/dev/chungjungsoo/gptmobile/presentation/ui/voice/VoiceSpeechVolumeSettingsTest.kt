package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceSpeechVolumeSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun speechVolumeSupportsBoostMuteAndNeutralReset() {
        var volume by mutableFloatStateOf(1f)
        val changes = mutableListOf<Float>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(380.dp)) {
                    VoiceSpeechVolumeSettings(volume) {
                        volume = it
                        changes += it
                    }
                }
            }
        }
        compose.onNodeWithText("Speech volume · 100%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Speech volume").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        compose.onNodeWithText("Speech volume · 200%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Speech volume").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.onNodeWithText("Speech volume · 0%").assertIsDisplayed()
        compose.onNodeWithText("Reset to 100%").performClick()
        compose.onNodeWithText("Speech volume · 100%").assertIsDisplayed()
        compose.onNodeWithText("Android system voices apply up to 100%", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(2f, 0f, 1f), changes)
            assertEquals(1f, volume, 0f)
        }
    }
}
