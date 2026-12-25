package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPrompt
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceConversationCaptionPreferenceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun captionToggleAlwaysPreservesUserWordsAndNeverInvokesStopOrListeningActions() {
        var captions by mutableStateOf(false)
        var session by mutableStateOf(VoiceState(phase = VoicePhase.LISTENING, transcript = "Please keep my words visible"))
        var microphoneActions = 0
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme {
                VoiceConversationScreen(
                    state(session, captions),
                    actions(captions = {
                        captions = it
                        changes += it
                    }, microphone = { microphoneActions++ })
                )
            }
        }
        compose.onNodeWithTag("voice_captions_toggle").assertIsOff().assertIsDisplayed()
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.transcript).assertIsDisplayed()
        compose.onNodeWithContentDescription("Finish speaking").assertIsDisplayed()
        compose.onNodeWithTag("voice_captions_toggle").performClick().assertIsOn()
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.transcript)
        compose.onNodeWithTag("voice_captions_toggle").performClick().assertIsOff()
        compose.runOnIdle { session = session.copy(phase = VoicePhase.FINALIZING) }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.transcript)
        compose.runOnIdle { session = VoiceState(phase = VoicePhase.SPEAKING, reply = "Here is the spoken reply", replyComplete = true) }
        compose.onNodeWithTag("voice_caption_text").assertDoesNotExist()
        compose.onNodeWithTag("voice_captions_toggle").performClick().assertIsOn()
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.reply)
        compose.runOnIdle {
            assertEquals(0, microphoneActions)
            assertEquals(listOf(true, false, true), changes)
        }
    }

    @Test fun hiddenAssistantCaptionsKeepTranslationSourceAndTextOnlyRepliesReadable() {
        var session by mutableStateOf(VoiceState(phase = VoicePhase.SPEAKING, reply = "Où est la gare ?", replyComplete = true, translationPrompt = VoiceTranslationPrompt(1L, "Where is the station?")))
        var textOnly by mutableStateOf(false)
        compose.setContent {
            MaterialTheme { VoiceConversationScreen(state(session, false).copy(translationMode = true, textOnlyReply = textOnly), actions()) }
        }
        compose.onNodeWithTag("voice_translation_source").assertTextEquals("Where is the station?").assertIsDisplayed()
        compose.onNodeWithTag("voice_caption_text").assertDoesNotExist()
        compose.runOnIdle {
            textOnly = true
            session = session.copy(phase = VoicePhase.PAUSED)
        }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals("Où est la gare ?")
        compose.onNodeWithTag("voice_translation_source").assertTextEquals("Where is the station?")
    }

    @Test fun restoringTranslationCaptionsRetainsTheLastReplyAcrossTheNextInput() {
        var captions by mutableStateOf(true)
        var session by mutableStateOf(VoiceState(phase = VoicePhase.SPEAKING, reply = "Où est la gare ?", replyComplete = true, translationPrompt = VoiceTranslationPrompt(1L, "Where is the station?")))
        compose.setContent {
            MaterialTheme { VoiceConversationScreen(state(session, captions).copy(translationMode = true), actions(captions = { captions = it })) }
        }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals("Où est la gare ?")
        compose.onNodeWithTag("voice_captions_toggle").performClick().assertIsOff()
        compose.onNodeWithTag("voice_caption_text").assertDoesNotExist()
        compose.runOnIdle {
            session = VoiceState(phase = VoicePhase.LISTENING, transcript = "Is it nearby?", translationPrompt = VoiceTranslationPrompt(2L, "Is it nearby?"))
        }
        compose.onNodeWithTag("voice_translation_source").assertTextEquals("Is it nearby?").assertIsDisplayed()
        compose.onNodeWithTag("voice_captions_toggle").performClick().assertIsOn()
        compose.onNodeWithTag("voice_caption_text").assertTextEquals("Où est la gare ?")
        compose.onNodeWithTag("voice_translation_source").assertTextEquals("Is it nearby?")
    }

    @Test fun transcriptSurfaceKeepsListeningAndFinalizingTextWhenAssistantCaptionsAreOff() {
        var session by mutableStateOf(VoiceState(phase = VoicePhase.LISTENING, transcript = "The same user transcript"))
        var captions by mutableStateOf(false)
        compose.setContent { MaterialTheme { VoiceTranscriptCaptions(session, captions) } }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.transcript)
        compose.runOnIdle { session = session.copy(phase = VoicePhase.FINALIZING) }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.transcript)
        compose.runOnIdle { session = VoiceState(phase = VoicePhase.SPEAKING, reply = "The assistant response", replyComplete = true) }
        compose.onNodeWithTag("voice_caption_text").assertDoesNotExist()
        compose.runOnIdle { captions = true }
        compose.onNodeWithTag("voice_caption_text").assertTextEquals(session.reply)
    }

    @Test fun peakListeningPulseFitsAboveTheBottomCaptionAndChatControls() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                VoiceConversationScreen(state(VoiceState(phase = VoicePhase.LISTENING, transcript = "Your spoken words always stay visible", level = .8f), false), actions())
            }
        }
        compose.mainClock.advanceTimeBy(1400)
        compose.onNodeWithTag("voice_captions_toggle").assertIsDisplayed()
        compose.onNodeWithContentDescription("Finish speaking").assertIsDisplayed()
        val microphone = compose.onNodeWithTag("voice_microphone_toggle").fetchSemanticsNode().boundsInRoot
        val captions = compose.onNodeWithTag("voice_captions_toggle").fetchSemanticsNode().boundsInRoot
        assertTrue("The 24% pulse must fit above the action row", microphone.bottom <= captions.top)
        val directory = System.getProperty("voice.screenshots") ?: return
        compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            val file = File(directory, "main-voice-listening-caption-toggle.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    @Test fun missingPortuguesePackOffersDirectRepairWithoutForcingTextOnlyUsersToDownload() {
        var required by mutableStateOf(true)
        var pack by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
        var downloads = 0
        compose.setContent {
            MaterialTheme {
                VoiceConversationScreen(
                    state(VoiceState(phase = VoicePhase.PAUSED), false).copy(
                        replyLanguage = "pt-PT",
                        textOnlyReply = true,
                        portugueseModel = pack,
                        portugueseSetupRequired = required
                    ),
                    actions(installPortuguese = { downloads++ })
                )
            }
        }
        compose.onNodeWithTag("voice_portuguese_download_recovery").performClick()
        compose.runOnIdle {
            assertEquals(1, downloads)
            pack = LocalVoiceModelState(LocalVoiceModelStatus.READY)
        }
        compose.onNodeWithTag("voice_portuguese_download_recovery").assertDoesNotExist()
        compose.runOnIdle {
            pack = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)
            required = false
        }
        compose.onNodeWithTag("voice_portuguese_download_recovery").assertDoesNotExist()
    }

    private fun state(session: VoiceState, captions: Boolean) = VoiceConversationUiState(
        profileName = "Voice assistant", profiles = emptyList(), selectedProfileId = null, captions = captions,
        session = session, status = if (session.phase == VoicePhase.LISTENING) "Listening" else "Voice chat", remaining = 0,
        localModel = LocalVoiceModelState(LocalVoiceModelStatus.READY), language = "en-US", recognitionReady = true,
        enabled = true, voiceReady = true, profileError = null, preferencesApplied = true, waitingApproval = false,
        draft = "", recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
    )

    private fun actions(captions: (Boolean) -> Unit = {}, microphone: () -> Unit = {}, installPortuguese: () -> Unit = {}) = VoiceConversationActions(
        selectProfile = {}, openSettings = {}, showSettings = {}, installLocalModel = {}, cancelLocalModelInstall = {},
        changeDraft = {}, sendDraft = {}, listen = microphone, recordAgain = {}, repair = {}, openVoiceConfiguration = {},
        replay = {}, openChat = {}, toggleMicrophone = microphone, changeReplyLanguage = {}, changeTranslationMode = {},
        end = {}, changeCaptions = captions, installPortugueseModel = installPortuguese
    )
}
