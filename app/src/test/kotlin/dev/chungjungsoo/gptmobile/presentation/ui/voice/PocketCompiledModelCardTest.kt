package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PocketCompiledModelCardTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test fun installedSharedTimingDoesNotRequireTheLegacyPackOrOfferToRemoveTheSharedPack() {
        var installs = 0
        var removals = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PocketCompiledModelCard(
                        state = LocalVoiceModelState(LocalVoiceModelStatus.READY),
                        captionState = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED),
                        voiceId = "alba",
                        selectVoice = {},
                        enabled = true,
                        install = { installs++ },
                        cancel = {},
                        remove = { removals++ },
                        showVoiceSelection = false,
                        forcedCaptionState = LocalVoiceModelState(LocalVoiceModelStatus.READY)
                    )
                }
            }
        }
        compose.onNodeWithText("Using the shared Pocket word timing pack.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("download_pocket_compiled").assertDoesNotExist()
        compose.onNodeWithText("Remove voice and caption packs").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, installs)
            assertEquals(0, removals)
        }
        compose.onNodeWithText("Remove voice pack").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, removals) }
    }
}
