package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecoveryAction
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTransferStage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceTranslationRecognitionSetupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun missingPackShowsTheExactCpuDownloadAndOnlyAnExplicitClickSelectsIt() {
        var selections = 0
        var cancellations = 0
        render { setup(missing, useLocal = { selections++ }, cancel = { cancellations++ }) }
        val bytes = requireNotNull(VoiceRecognitionModelCatalog.pack(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU)).downloadBytes
        compose.onNodeWithText("Nemotron 3.5 · CPU · Recognize either language on this phone.").assertIsDisplayed()
        compose.onNodeWithText("Download local translation recognition · ${(bytes + 524_288) / 1_048_576} MiB").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, selections)
            assertEquals(0, cancellations)
        }
        compose.onNodeWithTag("voice_translation_recognition_use").performClick()
        compose.runOnIdle {
            assertEquals(1, selections)
            assertEquals(0, cancellations)
        }
    }

    @Test fun unknownPackStateWaitsForVerificationWithoutStartingOrOfferingADownload() {
        var selections = 0
        render { setup(null, useLocal = { selections++ }) }
        compose.onNodeWithText("Checking the local recognition pack…").assertIsDisplayed()
        compose.onNodeWithTag("voice_translation_recognition_use").assertDoesNotExist()
        compose.onNodeWithTag("voice_translation_recognition_cancel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, selections) }
    }

    @Test fun verifiedPackCanReplaceAndroidRecognitionWithoutOfferingAnotherDownload() {
        var selections = 0
        render { setup(installed, useLocal = { selections++ }) }
        compose.onNodeWithText("Installed and verified").assertIsDisplayed()
        compose.onNodeWithText("Use local translation").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, selections) }
    }

    @Test fun onlyTheSelectedLocalCpuModelCanClaimThatItIsInUse() {
        var configuration by mutableStateOf(VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_TINY))
        render { setup(installed, VoiceRecognitionBackend.LOCAL_MOONSHINE, configuration) }
        compose.onNodeWithText("Using local translation recognition").assertDoesNotExist()
        compose.onNodeWithTag("voice_translation_recognition_use").assertIsDisplayed()
        compose.runOnIdle { configuration = nemotron.copy(compute = VoiceRecognitionCompute.GPU) }
        compose.onNodeWithText("Using local translation recognition").assertDoesNotExist()
        compose.onNodeWithTag("voice_translation_recognition_use").assertIsDisplayed()
        compose.runOnIdle { configuration = nemotron }
        compose.onNodeWithText("Using local translation recognition").assertIsDisplayed()
        compose.onNodeWithTag("voice_translation_recognition_use").assertDoesNotExist()
    }

    @Test fun downloadingAndFailureKeepCancellationAndRetryExplicit() {
        var current by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 25, 100, transferStage = VoiceTransferStage.VERIFYING))
        var selections = 0
        var cancellations = 0
        render { setup(current, useLocal = { selections++ }, cancel = { cancellations++ }) }
        compose.onNodeWithTag("voice_translation_recognition_use").assertDoesNotExist()
        compose.onNodeWithText("Verifying voice files…").assertIsDisplayed()
        compose.onNodeWithTag("voice_translation_recognition_cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, selections)
            assertEquals(1, cancellations)
            current = LocalVoiceModelState(LocalVoiceModelStatus.FAILED, message = "Connection interrupted. Try the download again.")
        }
        compose.onNodeWithText("Connection interrupted. Try the download again.").assertIsDisplayed()
        compose.onNodeWithTag("voice_translation_recognition_cancel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, selections) }
        compose.onNodeWithTag("voice_translation_recognition_use").performClick()
        compose.runOnIdle { assertEquals(1, selections) }
    }

    @Test fun disabledPreferenceStateCannotSelectAnotherRecognitionModel() {
        var selections = 0
        render { setup(installed, useLocal = { selections++ }, enabled = false) }
        compose.onNodeWithTag("voice_translation_recognition_use").assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, selections) }
    }

    @Test fun translationDialogKeepsRecognitionSelectionSeparateFromItsVoicesAndLanguagePair() {
        var recognitionSelections = 0
        var speechInstalls = 0
        var pairChanges = 0
        compose.setContent {
            MaterialTheme {
                VoiceReplyLanguageDialog(
                    "en-US", true, {}, {}, {},
                    translationModel = installed,
                    translationRecognitionModel = installed,
                    changeTranslationPair = { pairChanges++ },
                    installTranslationModel = { speechInstalls++ },
                    useLocalTranslationRecognition = { recognitionSelections++ }
                )
            }
        }
        compose.onNodeWithTag("voice_reply_language_list").performScrollToNode(hasTestTag("voice_translation_recognition_use"))
        compose.runOnIdle {
            assertEquals(0, recognitionSelections)
            assertEquals(0, speechInstalls)
            assertEquals(0, pairChanges)
        }
        compose.onNodeWithTag("voice_translation_recognition_use").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, recognitionSelections)
            assertEquals(0, speechInstalls)
            assertEquals(0, pairChanges)
        }
    }

    @Test fun androidQuotaRecoveryOffersLocalSelectionBeforeTheRetryCountdownEnds() {
        var state by mutableStateOf(
            conversation().copy(
                remaining = 46,
                session = VoiceState(phase = VoicePhase.ERROR, notice = "Android speech service limit reached.", recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE)
            )
        )
        var selections = 0
        var microphoneAttempts = 0
        compose.setContent {
            MaterialTheme {
                VoiceConversationScreen(
                    state,
                    actions(useLocal = {
                        selections++
                        state = state.copy(
                            recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE,
                            recognitionConfiguration = nemotron,
                            session = VoiceState(phase = VoicePhase.PAUSED),
                            remaining = 0
                        )
                    }, listen = { microphoneAttempts++ })
                )
            }
        }
        compose.onNodeWithTag("voice_translation_recognition_use").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Try microphone after repair").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("voice_translation_recognition_use").performScrollTo().performClick()
        compose.onNodeWithTag("voice_translation_recognition_pack").assertDoesNotExist()
        compose.onNodeWithText("Android speech service limit reached.").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, selections)
            assertEquals(0, microphoneAttempts)
        }
    }

    @Test fun translationDialogDownloadsAndRemovesAlignmentWithoutChangingVoicesOrRecognition() {
        var alignment by mutableStateOf(missing)
        var installs = 0
        var removals = 0
        var unrelatedChanges = 0
        compose.setContent {
            MaterialTheme {
                VoiceReplyLanguageDialog(
                    "fr-FR", true, { unrelatedChanges++ }, { unrelatedChanges++ }, {},
                    translationModel = installed,
                    translationRecognitionModel = installed,
                    changeTranslationPair = { unrelatedChanges++ },
                    installTranslationModel = { unrelatedChanges++ },
                    useLocalTranslationRecognition = { unrelatedChanges++ },
                    forcedAlignmentModel = alignment,
                    installForcedAlignment = { installs++ },
                    removeForcedAlignment = { removals++ }
                )
            }
        }
        compose.onNodeWithTag("voice_reply_language_list").performScrollToNode(hasTestTag("download_pocket_forced_alignment"))
        compose.runOnIdle {
            assertEquals(0, installs)
            assertEquals(0, removals)
            assertEquals(0, unrelatedChanges)
        }
        compose.onNodeWithTag("download_pocket_forced_alignment").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, installs)
            alignment = installed
        }
        compose.onNodeWithTag("voice_reply_language_list").performScrollToNode(hasTestTag("remove_pocket_forced_alignment"))
        compose.onNodeWithTag("remove_pocket_forced_alignment").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, removals)
            assertEquals(0, unrelatedChanges)
        }
    }

    @Test fun selectedLocalDownloadUsesOneExistingSetupCard() {
        compose.setContent {
            MaterialTheme {
                VoiceConversationScreen(
                    conversation().copy(
                        recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE,
                        recognitionConfiguration = nemotron,
                        recognitionReady = false,
                        localModel = missing,
                        translationRecognitionModel = missing
                    ),
                    actions()
                )
            }
        }
        compose.onNodeWithTag("local_voice_setup").assertExists()
        compose.onNodeWithTag("voice_translation_recognition_pack").assertDoesNotExist()
    }

    @Test fun ordinaryVoiceModeDoesNotOfferTheTranslationRecoveryPack() {
        compose.setContent { MaterialTheme { VoiceConversationScreen(conversation().copy(translationMode = false), actions()) } }
        compose.onNodeWithTag("voice_translation_recognition_pack").assertDoesNotExist()
    }

    private fun render(content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
    }

    @Composable
    private fun setup(
        model: LocalVoiceModelState?,
        backend: VoiceRecognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
        configuration: VoiceRecognitionConfiguration = VoiceRecognitionConfiguration(),
        useLocal: () -> Unit = {},
        cancel: () -> Unit = {},
        enabled: Boolean = true
    ) = VoiceTranslationRecognitionSetup(model, backend, configuration, useLocal, cancel, enabled = enabled)

    private fun conversation() = VoiceConversationUiState(
        profileName = "Test profile", profiles = emptyList(), selectedProfileId = null, captions = true,
        session = VoiceState(phase = VoicePhase.PAUSED), status = "Ready", remaining = 0, localModel = installed,
        language = "en-US", recognitionReady = true, enabled = true, voiceReady = true, profileError = null,
        preferencesApplied = true, waitingApproval = false, draft = "", translationMode = true,
        recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, translationModel = installed,
        translationRecognitionModel = installed
    )

    private fun actions(useLocal: () -> Unit = {}, listen: () -> Unit = {}) = VoiceConversationActions(
        selectProfile = {}, openSettings = {}, showSettings = {}, installLocalModel = {}, cancelLocalModelInstall = {},
        changeDraft = {}, sendDraft = {}, listen = listen, recordAgain = {}, repair = {}, openVoiceConfiguration = {},
        replay = {}, openChat = {}, toggleMicrophone = listen, changeReplyLanguage = {}, changeTranslationMode = {}, end = {},
        useLocalTranslationRecognition = useLocal
    )

    private companion object {
        val installed = LocalVoiceModelState(LocalVoiceModelStatus.READY)
        val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)
        val nemotron = VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU)
    }
}
