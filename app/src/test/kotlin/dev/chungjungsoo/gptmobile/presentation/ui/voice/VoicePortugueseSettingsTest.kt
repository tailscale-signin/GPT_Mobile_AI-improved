package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoicePortugueseSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun portugalAndAzoresSelectSeparatePortugalVoiceRouteWithoutStartingAnInstall() {
        var selected by mutableStateOf("en-US")
        var regional by mutableStateOf(VoicePortugueseProfile())
        val selections = mutableListOf<String>()
        var installs = 0
        compose.setContent {
            MaterialTheme {
                VoiceReplyLanguageDialog(
                    selected, false, {}, {
                        selected = it
                        selections += it
                    }, {},
                    profiles = VoiceReplyLanguages.translationProfiles,
                    portugueseProfile = regional,
                    changePortugueseProfile = { regional = it },
                    installTranslationModel = { installs++ }
                )
            }
        }
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
        scrollTo("voice_reply_language_azores")
        compose.onNodeWithText("Portugal voices with experimental São Miguel pronunciation").assertIsDisplayed()
        compose.onNodeWithTag("voice_reply_language_azores").performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals("pt-PT", selected)
            assertEquals(VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL), regional)
            assertEquals(0, installs)
        }
        scrollTo("voice_reply_language_pt-PT")
        compose.onNodeWithText("Text only · voice unavailable").assertDoesNotExist()
        compose.onNodeWithTag("voice_reply_language_pt-PT").performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(VoicePortugueseProfile(), regional)
            assertEquals(listOf("pt-PT", "pt-PT"), selections)
            assertFalse(requireNotNull(VoiceReplyLanguages.profile(selected)).voices.isEmpty())
            assertEquals(0, installs)
        }
    }

    @Test fun reselectingAzoresPreservesAnExistingIslandInsteadOfApplyingTheNewSelectionDefault() {
        var regional by mutableStateOf(VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.TERCEIRA))
        compose.setContent {
            MaterialTheme {
                VoiceReplyLanguageDialog(
                    "pt-PT",
                    false,
                    {},
                    {},
                    {},
                    profiles = VoiceReplyLanguages.translationProfiles,
                    portugueseProfile = regional,
                    changePortugueseProfile = { regional = it }
                )
            }
        }
        scrollTo("voice_reply_language_azores")
        compose.onNodeWithTag("voice_reply_language_azores").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(VoiceAzoresIsland.TERCEIRA, regional.island) }
        scrollTo("voice_portuguese_profile")
        compose.onNodeWithText("Terceira").assertIsDisplayed()
    }

    @Test fun regionalChoicesOfferEveryIslandAndKeepTheMetadataDistinctFromAVoice() {
        var regional by mutableStateOf(VoicePortugueseProfile())
        compose.setContent { MaterialTheme { Column { VoicePortugueseProfileChoices(regional, { regional = it }) } } }
        choose("Portugal", "Azores")
        compose.runOnIdle { assertEquals(VoiceAzoresIsland.SAO_MIGUEL, regional.island) }
        for (island in VoiceAzoresIsland.entries) {
            choose(regional.island.label, island.label)
            compose.runOnIdle {
                assertEquals(VoicePortugueseRegion.AZORES, regional.region)
                assertEquals(island, regional.island)
                assertEquals("pt-PT", regional.languageTag)
                assertEquals("PT-20", regional.regionCode)
            }
        }
        compose.onNodeWithText("Replies preserve the selected island preference. Speech uses the Portuguese base voice; a distinct accent for this island is not implemented.").assertIsDisplayed()
        choose("Azores", "Portugal")
        compose.onNodeWithText("Island").assertDoesNotExist()
        compose.runOnIdle { assertEquals(VoicePortugueseProfile(), regional) }
    }

    @Test fun saoMiguelCoverageChoicesKeepTheirExactSavedLevels() {
        var regional by mutableStateOf(VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL))
        compose.setContent { MaterialTheme { VoicePortugueseProfileChoices(regional, { regional = it }) } }
        choose("Expanded", "Light")
        compose.runOnIdle { assertEquals(.5f, regional.accentStrength, 0f) }
        choose("Light", "Mainland")
        compose.runOnIdle { assertEquals(0f, regional.accentStrength, 0f) }
        choose("Mainland", "Expanded")
        compose.runOnIdle { assertEquals(1f, regional.accentStrength, 0f) }
    }

    @Test fun portugueseModelControlsFollowTheirOwnInstallationState() {
        var model by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
        var installs = 0
        var cancels = 0
        var removes = 0
        compose.setContent { MaterialTheme { PortugueseSpeechModelCard(model, true, { installs++ }, { cancels++ }, { removes++ }) } }
        compose.onNodeWithTag("download_portuguese_speech").performClick()
        compose.runOnIdle {
            assertEquals(1, installs)
            model = LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING)
        }
        compose.onNodeWithTag("cancel_portuguese_speech").performClick()
        compose.runOnIdle {
            assertEquals(1, cancels)
            model = LocalVoiceModelState(LocalVoiceModelStatus.READY)
        }
        compose.onNodeWithTag("remove_portuguese_speech").performClick()
        compose.runOnIdle { assertEquals(1, removes) }
    }

    @Test fun disabledRegionalControlsCannotReplaceTheAcceptedPreference() {
        val regional = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)
        var changes = 0
        compose.setContent { MaterialTheme { VoicePortugueseProfileChoices(regional, { changes++ }, enabled = false) } }
        compose.onNodeWithText("Azores").assertIsNotEnabled().performClick()
        compose.onNodeWithText("São Miguel").assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, changes) }
    }

    @Test fun eitherTranslationSideSelectsPortugueseSpeechAndHonorsExplicitTextOnly() {
        var pair by mutableStateOf(VoiceTranslationPair())
        var installs = 0
        compose.setContent {
            MaterialTheme {
                VoiceReplyLanguageDialog(
                    "en-US",
                    true,
                    {},
                    {},
                    {},
                    translationPair = pair,
                    changeTranslationPair = { pair = it },
                    installTranslationModel = { installs++ }
                )
            }
        }
        for (baseSide in listOf(false, true)) {
            compose.runOnIdle { pair = VoiceTranslationPair() }
            val languageTag = if (baseSide) "voice_translation_base_language" else "voice_translation_target_language"
            val voiceTag = if (baseSide) "voice_translation_base_voice" else "voice_translation_target_voice"
            val originalLanguage = if (baseSide) "en-US" else "fr-FR"
            val originalLabel = requireNotNull(VoiceReplyLanguages.profile(originalLanguage)).label
            val portugalLabel = requireNotNull(VoiceReplyLanguages.profile("pt-PT")).label
            scrollTo(languageTag)
            choose(originalLabel, portugalLabel)
            compose.runOnIdle {
                assertEquals("pt-PT", if (baseSide) pair.baseLanguage else pair.translationLanguage)
                assertEquals(VoiceLanguageOutput.SPOKEN, if (baseSide) pair.baseOutput else pair.translationOutput)
                assertTrue((if (baseSide) pair.baseVoiceId else pair.translationVoiceId) in requireNotNull(VoiceReplyLanguages.profile("pt-PT")).voices)
                assertTrue(requireNotNull(pair.targetFor("pt-PT")).canSpeak)
                assertEquals(0, installs)
            }
            scrollTo(voiceTag)
            choose("Spoken", "Text only")
            compose.runOnIdle {
                assertEquals(VoiceLanguageOutput.TEXT_ONLY, if (baseSide) pair.baseOutput else pair.translationOutput)
                assertEquals("", if (baseSide) pair.baseVoiceId else pair.translationVoiceId)
                assertFalse(requireNotNull(pair.targetFor("pt-PT")).canSpeak)
            }
            compose.onNodeWithText("Voice for $portugalLabel").assertIsDisplayed()
            scrollTo(languageTag)
            choose(portugalLabel, originalLabel)
            compose.runOnIdle {
                val output = if (baseSide) pair.baseOutput else pair.translationOutput
                val voice = if (baseSide) pair.baseVoiceId else pair.translationVoiceId
                assertEquals(VoiceLanguageOutput.SPOKEN, output)
                assertTrue(voice in requireNotNull(VoiceReplyLanguages.profile(originalLanguage)).voices)
                assertTrue(requireNotNull(pair.targetFor(originalLanguage)).canSpeak)
                assertEquals(0, installs)
            }
        }
    }

    @Test fun ordinaryTextOnlyReplyRemainsVisibleWithCaptionsOffAndHasNoReplayAction() {
        var state by mutableStateOf(
            VoiceConversationUiState(
                profileName = "Test profile", profiles = emptyList(), selectedProfileId = null, captions = false,
                session = VoiceState(phase = VoicePhase.PAUSED, reply = "A resposta da Ribeira Quente.", replyComplete = true),
                status = "Ready", remaining = 0, localModel = LocalVoiceModelState(LocalVoiceModelStatus.READY),
                language = "pt-PT", recognitionReady = true, enabled = true, voiceReady = true, profileError = null,
                preferencesApplied = true, waitingApproval = false, draft = "", replyLanguage = "pt-PT",
                textOnlyReply = true, replyAvailabilityNotice = "Portuguese reply · text only"
            )
        )
        var replays = 0
        val actions = VoiceConversationActions(
            selectProfile = {}, openSettings = {}, showSettings = {}, installLocalModel = {}, cancelLocalModelInstall = {},
            changeDraft = {}, sendDraft = {}, listen = {}, recordAgain = {}, repair = {}, openVoiceConfiguration = {},
            replay = { replays++ }, openChat = {}, toggleMicrophone = {}, changeReplyLanguage = {}, changeTranslationMode = {}, end = {}
        )
        compose.setContent { MaterialTheme { VoiceConversationScreen(state, actions) } }
        compose.onNodeWithTag("voice_caption_text").assertIsDisplayed().assertTextEquals("A resposta da Ribeira Quente.")
        compose.onNodeWithContentDescription("Restart reply").assertDoesNotExist()
        compose.onNodeWithTag("voice_reply_availability").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, replays)
            state = state.copy(textOnlyReply = false, replyAvailabilityNotice = null)
        }
        compose.onNodeWithTag("voice_caption_text").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restart reply").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, replays) }
    }

    @Test fun unresolvedPortugueseVarietiesRequestAnExplicitSourceWithoutOfferingAMisleadingRecognitionInstall() {
        var state by mutableStateOf(
            VoiceConversationUiState(
                profileName = "Test profile", profiles = emptyList(), selectedProfileId = null, captions = false,
                session = VoiceState(phase = VoicePhase.PAUSED), status = "Ready", remaining = 0,
                localModel = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED), language = "pt-PT",
                recognitionReady = false, enabled = true, voiceReady = true, profileError = null,
                preferencesApplied = true, waitingApproval = false, draft = "", translationMode = true,
                recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE,
                translationPair = VoiceTranslationPair(baseLanguage = "pt-PT", translationLanguage = "pt-BR").normalized(),
                translationRecognitionModel = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)
            )
        )
        var installations = 0
        var microphoneAttempts = 0
        val actions = VoiceConversationActions(
            selectProfile = {}, openSettings = {}, showSettings = {}, installLocalModel = { installations++ }, cancelLocalModelInstall = {},
            changeDraft = {}, sendDraft = {}, listen = { microphoneAttempts++ }, recordAgain = {}, repair = {}, openVoiceConfiguration = {},
            replay = {}, openChat = {}, toggleMicrophone = { microphoneAttempts++ }, changeReplyLanguage = {}, changeTranslationMode = {}, end = {},
            useLocalTranslationRecognition = { installations++ }
        )
        compose.setContent { MaterialTheme { VoiceConversationScreen(state, actions) } }
        for (backend in VoiceRecognitionBackend.entries) {
            compose.runOnIdle { state = state.copy(recognitionBackend = backend) }
            compose.onNodeWithTag("voice_translation_source_required").performScrollTo().assertIsDisplayed()
                .assertTextEquals("Choose the spoken Portuguese variety in Translation languages before starting the microphone.")
            compose.onNodeWithTag("local_voice_setup").assertDoesNotExist()
            compose.onNodeWithTag("voice_translation_recognition_pack").assertDoesNotExist()
        }
        compose.runOnIdle {
            assertEquals(0, installations)
            assertEquals(0, microphoneAttempts)
            state = state.copy(
                recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE,
                translationPair = state.translationPair.copy(sourceLanguage = "pt-PT")
            )
        }
        compose.onNodeWithTag("voice_translation_source_required").assertDoesNotExist()
        compose.onNodeWithTag("local_voice_setup").assertIsDisplayed()
    }

    private fun scrollTo(tag: String) {
        compose.onNodeWithTag("voice_reply_language_list").performScrollToNode(hasTestTag(tag))
    }

    private fun choose(current: String, selected: String) {
        compose.onNodeWithText(current).performClick()
        compose.onNode(hasText(selected) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }
}
