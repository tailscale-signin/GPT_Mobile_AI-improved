package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class VoiceFirstUseInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private var previews = 0
    private var stops = 0
    private var starts = 0
    private var types = 0
    private var pauses = 0
    private var downloads = 0
    private var retries = 0
    private var skips = 0
    private var selected by mutableStateOf("a")

    private fun voice(
        ready: Boolean = false,
        playing: Boolean = false,
        progress: VoiceSetupProgress? = null,
        installation: VoiceInstallState = VoiceInstallState()
    ) = VoiceFirstUse(
        name = "Alba",
        language = "en-US",
        ready = ready,
        applying = false,
        setupError = null,
        installation = installation,
        progress = progress,
        downloadBytes = if (ready || progress != null) null else 1024L,
        offerPacks = true,
        previewState = VoiceSetupPreviewState(playing = playing),
        play = if (ready) {
            { previews += 1 }
        } else {
            null
        },
        stop = { stops++ },
        download = { downloads++ },
        retry = { retries++ },
        pause = { pauses++ },
        type = { types++ }
    )

    private fun render(current: () -> VoiceFirstUse) {
        compose.setContent {
            MaterialTheme {
                val landing = current()
                VoiceEntryScreen(
                    state = VoiceEntryState(
                        loaded = true,
                        profiles = listOf(PlatformV2(uid = "a", name = "Personal"), PlatformV2(uid = "b", name = "Studio")),
                        selected = selected
                    ),
                    origin = Offset.Unspecified,
                    select = { selected = it },
                    start = { starts++ },
                    back = {},
                    settings = {},
                    modelsReady = landing.ready,
                    introduction = VoiceIntroductionProgress(),
                    skip = { skips++ },
                    firstUse = landing
                )
            }
        }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()

    @Test fun previewAndProfileSelectionDoNotStartCaptureOrCreateAChat() {
        var playing by mutableStateOf(false)
        render { voice(ready = true, playing = playing) }
        compose.onNodeWithText("Set up voice").performScrollTo().assertIsDisplayed()
        tap("voice_setup_preview")
        compose.runOnIdle {
            assertEquals(1, previews)
            playing = true
        }
        tap("voice_setup_preview")
        compose.runOnIdle { assertEquals(1, stops) }
        tap("voice_setup_profile")
        compose.onNodeWithText("Studio").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("b", selected)
            assertEquals(0, starts)
            assertEquals(0, downloads)
        }
        tap("voice_enable_start")
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test fun aMissingPackNeverStartsFromCompositionOrPreview() {
        render { voice() }
        tap("voice_setup_preview")
        compose.onNodeWithText("Preview voice").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, previews)
            assertEquals(0, starts)
            assertEquals(0, downloads)
        }
    }

    @Test fun continuePausesAndResumesTheDownloadWithoutBlockingText() {
        val transfer = VoiceSetupProgress(listOf(VoiceSetupPack("speech", "Voice", 100, LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 43, 100))))
        var current by mutableStateOf(voice())
        render { current }
        tap("voice_intro_recommended")
        compose.runOnIdle {
            assertEquals(1, downloads)
            current = voice(progress = transfer)
        }
        compose.onNodeWithText("43%").performScrollTo().assertIsDisplayed()
        tap("voice_setup_cancel")
        compose.runOnIdle {
            assertEquals(1, pauses)
            current = voice(progress = transfer, installation = VoiceInstallState(phase = "CANCELLED"))
        }
        tap("voice_setup_retry")
        compose.runOnIdle {
            assertEquals(1, retries)
            current = voice(progress = transfer)
        }
        tap("voice_setup_type")
        compose.runOnIdle {
            assertEquals(1, types)
            assertEquals(0, starts)
            assertEquals(1, downloads)
        }
    }

    @Test fun notNowDoesNotOpenAChat() {
        render { voice(ready = true) }
        tap("voice_intro_skip")
        compose.runOnIdle {
            assertEquals(1, skips)
            assertEquals(0, starts)
            assertEquals(0, types)
        }
    }
}
