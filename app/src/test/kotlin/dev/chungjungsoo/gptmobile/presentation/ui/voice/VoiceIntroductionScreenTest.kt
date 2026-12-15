package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class VoiceIntroductionScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun firstEntryKeepsTechnicalSetupHiddenUntilRequestedAndNeverStartsAChatAutomatically() {
        var progress by mutableStateOf(VoiceIntroductionProgress())
        var starts = 0
        compose.setContent {
            MaterialTheme {
                VoiceEntryScreen(
                    VoiceEntryState(loaded = true), Offset.Unspecified, {}, { starts++ }, {}, {},
                    modelsReady = false, introduction = progress, changePage = { progress = progress.show(it) },
                    setup = { Text("Download controls") }
                )
            }
        }
        compose.onNodeWithText("Meet Voice").assertIsDisplayed()
        compose.onNodeWithText("Download controls").assertDoesNotExist()
        compose.onNodeWithTag("voice_intro_recommended").performScrollTo().performClick()
        compose.onNodeWithText("Download controls").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(VoiceIntroductionPage.SETUP, progress.page)
            assertEquals(0, starts)
        }
    }

    @Test fun skipUsesTheExplicitExitActionWithoutStartingOrChangingAProfile() {
        var starts = 0
        var skipped = 0
        var profiles = 0
        compose.setContent {
            MaterialTheme {
                VoiceEntryScreen(
                    VoiceEntryState(loaded = true), Offset.Unspecified, { profiles++ }, { starts++ }, {}, {},
                    modelsReady = false, introduction = VoiceIntroductionProgress(), skip = { skipped++ }
                )
            }
        }
        compose.onNodeWithTag("voice_intro_skip").performClick()
        compose.runOnIdle {
            assertEquals(1, skipped)
            assertEquals(0, starts)
            assertEquals(0, profiles)
        }
    }

    @Test fun completedTutorialShowsReadyEntryAndStillRequiresAnExplicitStart() {
        var starts = 0
        compose.setContent {
            MaterialTheme {
                VoiceEntryScreen(
                    VoiceEntryState(loaded = true, profiles = listOf(PlatformV2(uid = "selected", name = "My AI")), selected = "selected"),
                    Offset.Unspecified,
                    {},
                    { starts++ },
                    {},
                    {},
                    introduction = VoiceIntroductionProgress().finish()
                )
            }
        }
        compose.onNodeWithText("Meet Voice").assertDoesNotExist()
        compose.onNodeWithTag("voice_intro_skip").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithTag("voice_enable_start").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test fun candidateVoiceCanBeAuditionedBeforeTheSavedVoiceChanges() {
        val changes = mutableListOf<String>()
        val previews = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    VoiceIntroductionPersonalization(
                        VoicePreferences(language = "en-US"),
                        VoiceBackendSettings(backend = VoiceSpeechBackend.POCKET_CPU, streamingVoiceId = "alba", loaded = true),
                        speechReady = true, previewState = VoiceSetupPreviewState(), save = {}, selectStreamingVoice = changes::add,
                        preview = { voice, _ -> previews.add(voice) }, stopPreview = {}, setup = {}, next = {}
                    )
                }
            }
        }
        compose.onNodeWithText("Alba").performScrollTo().performClick()
        compose.onNodeWithText("Marius").performClick()
        compose.onNodeWithTag("voice_intro_preview").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("marius"), previews)
            assertEquals(emptyList<String>(), changes)
        }
        compose.onNodeWithTag("voice_intro_use_voice").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("marius"), changes) }
    }

    @Test fun replayFromSettingsDoesNotMutateSavedPreferences() {
        var changes = 0
        compose.setContent { MaterialTheme { VoiceSettingsTestContent(changed = { changes++ }) } }
        compose.onNodeWithTag("voice_settings_tab_setup").performClick()
        compose.onNodeWithTag("voice_intro_replay").performScrollTo().performClick()
        compose.onNodeWithText("Meet Voice").assertIsDisplayed()
        repeat(3) { compose.onNodeWithTag("voice_intro_replay_continue").performScrollTo().performClick() }
        compose.onNodeWithTag("voice_settings_tab_setup").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, changes) }
    }
}
