package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceHistory
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class VoiceSettingsNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun resettingAnExplicitRateRestoresTheNormalPlaybackValue() {
        val rate = mutableStateOf(1.2f)
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column { VoiceSpeechRateSetting(rate.value) { rate.value = it } }
            }
        }
        compose.onNodeWithText("Speech rate · 1.20×").assertExists()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Speech rate · 1.0×").assertExists()
        compose.runOnIdle { assertEquals(1.0f, rate.value, 0f) }
    }

    @Test fun tabsKeepChangesAndHideAdvancedControlsUntilRequested() {
        var changes = 0
        var volume = 1f
        compose.setContent { MaterialTheme { VoiceSettingsTestContent(changed = { changes++ }, volumeChanged = { volume = it }) } }
        compose.onNodeWithTag("voice_settings_tab_voice").assertIsSelected()
        compose.onNodeWithText("Speech rate · 1.0×").assertIsDisplayed()
        compose.onNodeWithText("Recognition CPU threads").assertDoesNotExist()
        compose.onNodeWithContentDescription("Speech volume").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        compose.onNodeWithTag("voice_settings_tab_languages").performClick().assertIsSelected()
        compose.onNodeWithText("Reply language").assertIsDisplayed()
        compose.onNodeWithTag("voice_settings_tab_setup").performClick().assertIsSelected()
        compose.onNodeWithText("Local recognition model").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Recognition CPU threads").assertDoesNotExist()
        compose.onNodeWithTag("voice_settings_advanced").performScrollTo().performClick()
        compose.onNodeWithText("Recognition CPU threads").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("voice_settings_tab_voice").performClick()
        compose.onNodeWithText("Speech volume · 150%").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, changes)
            assertEquals(1.5f, volume, 0f)
        }
    }

    @Test fun settingsAndCardsOverrideAnUnrelatedInheritedTextColourInBothThemes() {
        var dark by mutableStateOf(false)
        var page = Color.Unspecified
        var card = Color.Unspecified
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(LocalContentColor provides Color.Magenta) {
                    VoiceSettingsPage({}, VoiceSettingsTab.VOICE, {}) {
                        val pageColour = LocalContentColor.current
                        SideEffect { page = pageColour }
                        VoiceSettingsCard("Contrast") {
                            val cardColour = LocalContentColor.current
                            SideEffect { card = cardColour }
                            Text("Readable body text")
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(lightColorScheme().onSurface, page)
            assertEquals(lightColorScheme().onSurface, card)
            dark = true
        }
        compose.runOnIdle {
            assertEquals(darkColorScheme().onSurface, page)
            assertEquals(darkColorScheme().onSurface, card)
        }
    }

    @Test fun aRunningBenchmarkRetainsItsStopActionAndBlocksConfiguration() {
        var stopped = 0
        compose.setContent {
            MaterialTheme {
                VoiceSettingsScreen(
                    voiceSettingsTestState().copy(benchmarkRunning = true),
                    voiceSettingsTestActions(),
                    voiceContent = {},
                    languageContent = {},
                    engineContent = {},
                    tuningContent = {},
                    benchmarkContent = { androidx.compose.material3.Button(onClick = { stopped++ }) { Text("Stop benchmark") } }
                )
            }
        }
        compose.onNodeWithText("Stop benchmark").assertIsDisplayed().performClick()
        compose.onNodeWithText("Speech rate · 1.0×").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, stopped) }
    }
}

@Composable
internal fun VoiceSettingsTestContent(changed: () -> Unit = {}, volumeChanged: (Float) -> Unit = {}) {
    var tuning by remember { mutableStateOf(VoiceTuningPreferences()) }
    var pair by remember { mutableStateOf(VoiceTranslationPair()) }
    var translating by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf("en-US") }
    val history = remember { VoicePerformanceHistory() }
    VoiceSettingsScreen(
        voiceSettingsTestState(),
        voiceSettingsTestActions(changed),
        voiceContent = {
            VoiceChoice("Speaking voice", "alba", listOf("alba" to "Alba", "azelma" to "Azelma"), { changed() })
            VoiceChoice("Audio output", "speaker", listOf("speaker" to "Phone speaker"), { changed() })
        },
        languageContent = {
            VoiceReplyLanguageSettings(language, VoiceReplyLanguages.translationProfiles, { language = it }, translating, { translating = it }, pair, { pair = it }, VoicePortugueseProfile(), {}, {})
        },
        engineContent = {
            VoiceChoice("Speech engine", VoiceSpeechBackend.POCKET_CPU.name, listOf(VoiceSpeechBackend.POCKET_CPU.name to "Pocket streaming · English CPU"), { changed() })
            Text("Voice pack installed")
            PocketForcedAlignmentModelCard(LocalVoiceModelState(LocalVoiceModelStatus.READY), true, changed, changed, changed)
        },
        tuningContent = { tab ->
            VoiceTuningSettings(tuning, {
                tuning = it
                volumeChanged(it.speechVolume)
            }, history, null, {}, SpeechLanguages.default, tab)
        },
        benchmarkContent = { Text("Run full voice benchmark") }
    )
}

internal fun voiceSettingsTestState() = VoiceSettingsUiState(
    profiles = emptyList(), activeProfiles = emptyList(), session = VoiceState(), saveError = null,
    localModel = LocalVoiceModelState(LocalVoiceModelStatus.READY), language = "en-US",
    recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE, recognitionConfiguration = VoiceRecognitionConfiguration(),
    recognitionComputeAutomatic = true, recognitionAutomaticReady = true, recognitionEvidence = emptyMap(),
    synthesis = VoiceSynthesisPreferences(), kokoroVoice = KokoroVoice.HEART, editBeforeSend = false,
    captions = true, spokenReplies = true, buttonSounds = true, kokoroModel = LocalVoiceModelState(LocalVoiceModelStatus.READY),
    kokoroThreads = 0, rate = 1f, pause = VoicePauseDuration.NATURAL, performance = VoicePerformanceMode.AUTO,
    speakWhileGenerating = true, kokoroBucket = MediaPipeKokoroBucket.AUTO, incrementalSpeech = true,
    nativeModelVariant = KokoroModelVariant.INT8, modelChangeRunning = false, modelChangeError = null,
    speechBackend = VoiceSpeechBackend.POCKET_CPU
)

internal fun voiceSettingsTestActions(changed: () -> Unit = {}) = VoiceSettingsActions(
    done = changed, selectProfile = { changed() }, installLocalModel = changed, cancelLocalModelInstall = changed,
    removeLocalModel = changed, changeLanguage = { _, _ -> changed() }, selectRecognitionModel = { changed() },
    selectRecognitionCompute = { changed() }, selectAutomaticRecognitionCompute = changed, selectRecognitionThreads = { changed() },
    changeReview = { changed() }, changeCaptions = { changed() }, changeSpokenReplies = { changed() }, changeButtonSounds = { changed() },
    selectKokoroThreads = { changed() }, installKokoroModel = changed, cancelKokoroInstall = changed, removeKokoroModel = changed,
    selectNativeModelVariant = { changed() }, previewKokoro = { _, _ -> changed() }, changeRate = { changed() },
    changePause = { changed() }, changePerformance = { changed() }, useConversationalFast = changed, useNaturalSpeech = changed,
    changeSpeakWhileGenerating = { changed() }, changeKokoroBucket = { changed() }, changeIncrementalSpeech = { changed() }
)
