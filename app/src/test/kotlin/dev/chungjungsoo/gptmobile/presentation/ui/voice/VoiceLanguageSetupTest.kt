package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceTransferStage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceLanguageSetupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun firstOpeningDescribesTheSupportedProcessorsAndOnlyClicksSelectTheExactPreset() {
        val selections = mutableListOf<VoiceSetupPreset>()
        var retries = 0
        var cancellations = 0
        render {
            setup(select = selections::add, retry = { retries++ }, cancel = { cancellations++ })
        }
        compose.onNodeWithText("Choose your voice languages").assertIsDisplayed()
        compose.onAllNodesWithText("Nemotron 3.5 ASR Streaming 0.6B · CPU recognition").assertCountEquals(2)
        compose.onNodeWithText("Only the selected processor pack is downloaded.", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(emptyList<VoiceSetupPreset>(), selections)
            assertEquals(0, retries)
            assertEquals(0, cancellations)
        }
        compose.onNodeWithTag("voice_setup_english").performScrollTo().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(VoiceSetupPreset.ENGLISH, VoiceSetupPreset.MULTILINGUAL), selections) }
    }

    @Test fun aSupportedPhoneShowsAndSelectsTheExactNpuPlanAndItsSingleProcessorDownloadSize() {
        val plans = VoiceSetupPreset.entries.associateWith { it.plan(VoiceRecognitionCompute.NPU) }
        val selected = mutableListOf<VoiceSetupPlan>()
        render {
            VoiceLanguageSetup(null, missing, missing, VoiceInstallState(), false, false, null, selected::add, {}, {}, {}, plans = plans)
        }
        compose.onAllNodesWithText("Nemotron 3.5 ASR Streaming 0.6B · Qualcomm NPU recognition").assertCountEquals(2)
        compose.onNodeWithText("Nemotron 3.5 ASR Streaming 0.6B · CPU recognition").assertDoesNotExist()
        val english = plans.getValue(VoiceSetupPreset.ENGLISH)
        val size = Formatter.formatShortFileSize(ApplicationProvider.getApplicationContext<Application>(), english.downloadBytes)
        compose.onNodeWithText("Download · $size").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPlan>(), selected) }
        compose.onNodeWithTag("voice_setup_english").performClick()
        compose.runOnIdle { assertEquals(listOf(english), selected) }
    }

    @Test fun anUnresolvedProcessorCannotSelectOrDownloadAndAClosedSetupIgnoresLatePlans() {
        var plans by mutableStateOf<Map<VoiceSetupPreset, VoiceSetupPlan>?>(null)
        var open by mutableStateOf(true)
        var selected = 0
        render {
            if (open) VoiceLanguageSetup(null, missing, missing, VoiceInstallState(), false, false, null, { selected++ }, {}, {}, {}, plans = plans)
        }
        compose.onAllNodesWithText("Checking recognition processor…").assertCountEquals(2)
        compose.onNodeWithTag("voice_setup_english").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle {
            assertEquals(0, selected)
            open = false
        }
        compose.waitForIdle()
        compose.runOnIdle { plans = VoiceSetupPreset.entries.associateWith { it.plan(VoiceRecognitionCompute.NPU) } }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, selected) }
    }

    @Test fun theAcceptedProcessorStaysVisibleWhenAvailablePlansChangeBeforeRetry() {
        val accepted = VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU, forcedAlignment = false)
        var retried: VoiceSetupPlan? = null
        render {
            VoiceLanguageSetup(
                accepted, missing, missing, VoiceInstallState("CANCELLED"), false, false, null, {},
                { retried = accepted }, {}, {}, plans = VoiceSetupPreset.entries.associateWith { it.plan(VoiceRecognitionCompute.CPU) }
            )
        }
        compose.onNodeWithText("Nemotron 3.5 ASR Streaming 0.6B · Qualcomm NPU recognition").assertIsDisplayed()
        compose.onNodeWithText("Nemotron 3.5 ASR Streaming 0.6B · CPU recognition").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(accepted, retried) }
    }

    @Test fun applyingASelectionDisablesOtherPresetAndAdvancedActions() {
        var actions = 0
        render {
            setup(applying = true, select = { actions++ }, advanced = { actions++ })
        }
        compose.onNodeWithTag("voice_setup_english").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().assertIsNotEnabled().performClick()
        compose.onNodeWithText("Voice settings").performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun waitingForNetworkCanBeCancelledAndOnlyAnExplicitResumeRestartsIt() {
        var installation by mutableStateOf(VoiceInstallState("WAITING_NETWORK", pendingReason = "CONNECTIVITY"))
        var starts = 0
        var cancellations = 0
        render {
            setup(selected = VoiceSetupPreset.MULTILINGUAL, installation = installation, retry = { starts++ }, cancel = { cancellations++ })
        }
        compose.onNodeWithText("Waiting for an internet connection…").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, starts)
            assertEquals(1, cancellations)
            installation = VoiceInstallState("CANCELLED")
        }
        compose.onNodeWithText("Download paused. Your verified files are kept.").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_cancel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test fun savedDownloadFailureRemainsRecoverableWithoutReplacingTheSelectedPreset() {
        var selections = 0
        var retries = 0
        var reports = 0
        render {
            setup(
                selected = VoiceSetupPreset.MULTILINGUAL,
                recognition = LocalVoiceModelState(LocalVoiceModelStatus.FAILED, message = "Connection interrupted. Resume to continue."),
                installation = VoiceInstallState("FAILED", "NETWORK_IO"),
                select = { selections++ },
                retry = { retries++ },
                report = { reports++ }
            )
        }
        compose.onNodeWithText("Connection interrupted. Resume to continue.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, retries) }
        compose.onNodeWithText("Report download problem").performClick()
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle {
            assertEquals(0, selections)
            assertEquals(1, reports)
            assertEquals(1, retries)
        }
    }

    @Test fun oneInstalledPackDoesNotHideTheMissingPackOrStartAnotherDownload() {
        var retries = 0
        render {
            setup(selected = VoiceSetupPreset.ENGLISH, recognition = installed, retry = { retries++ })
        }
        compose.onNodeWithText("Verified and installed").assertIsDisplayed()
        compose.onNodeWithText("Not installed").assertIsDisplayed()
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, retries) }
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun readyPacksNeedNoDownloadAndDoNotExposeStalePendingActions() {
        var actions = 0
        render {
            setup(
                selected = VoiceSetupPreset.ENGLISH,
                recognition = installed,
                speech = installed,
                installation = VoiceInstallState("QUEUED"),
                ready = true,
                retry = { actions++ },
                cancel = { actions++ }
            )
        }
        compose.onNodeWithText("Both voice packs are ready.").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_cancel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun aStaleReadyFlagCannotDeclareAMissingSelectedPackInstalled() {
        render { setup(selected = VoiceSetupPreset.MULTILINGUAL, recognition = installed, ready = true) }
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.onNodeWithText("Not installed").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_retry").assertIsDisplayed()
    }

    @Test fun installedPacksCannotHideAnUnfinishedPreferenceSave() {
        var retries = 0
        render {
            setup(
                selected = VoiceSetupPreset.ENGLISH,
                recognition = installed,
                speech = installed,
                ready = true,
                error = "The speech model choice could not be saved.",
                retry = { retries++ }
            )
        }
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.onNodeWithText("The speech model choice could not be saved.").assertIsDisplayed()
        compose.onNodeWithText("Retry voice setup").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun transferProgressBelongsToTheActivePackAndRetainsCancellation() {
        var cancellations = 0
        render {
            setup(
                selected = VoiceSetupPreset.MULTILINGUAL,
                recognition = installed,
                speech = LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 25, 100, transferStage = VoiceTransferStage.VERIFYING),
                installation = VoiceInstallState("RUNNING"),
                cancel = { cancellations++ }
            )
        }
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_cancel").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, cancellations) }
    }

    @Test fun browsingAlternateLanguageSupportDoesNotReplaceAnExistingDownload() {
        val selections = mutableListOf<VoiceSetupPreset>()
        render { setup(selected = VoiceSetupPreset.ENGLISH, select = selections::add) }
        compose.onNodeWithText("Change language support").performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPreset>(), selections) }
        compose.onNodeWithText("Back to current download").performScrollTo().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPreset>(), selections) }
        compose.onNodeWithText("Change language support").performScrollTo().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(VoiceSetupPreset.MULTILINGUAL), selections) }
    }

    @Test fun anInterruptedPreferenceSaveShowsTheErrorAndAllowsTheExplicitRecoveryAction() {
        var retries = 0
        render {
            setup(selected = VoiceSetupPreset.MULTILINGUAL, error = "Your voice setup could not be saved.", retry = { retries++ })
        }
        compose.onNodeWithText("Your voice setup could not be saved.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, retries) }
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun legacyMultilingualSetupStaysReadyWithoutAddingAnUnselectedAlignmentPack() {
        var retries = 0
        render {
            setup(selected = VoiceSetupPreset.MULTILINGUAL, recognition = installed, speech = installed, ready = true, forcedAlignment = missing, retry = { retries++ })
        }
        compose.onNodeWithText("Both voice packs are ready.").assertIsDisplayed()
        compose.onNodeWithText("Pocket word timing").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, retries) }
    }

    @Test fun newMultilingualSetupShowsItsMissingThirdPackDespiteCoreVoiceReadiness() {
        var retries = 0
        render {
            setup(selected = VoiceSetupPreset.MULTILINGUAL, recognition = installed, speech = installed, ready = true, includeForcedAlignment = true, forcedAlignment = missing, retry = { retries++ })
        }
        compose.onNodeWithText("Pocket word timing").assertIsDisplayed()
        compose.onNodeWithText("Not installed").assertIsDisplayed()
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.onNodeWithText("All three model packs are installed.").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, retries) }
        compose.onNodeWithTag("voice_setup_retry").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun thirdPackProgressCanBeCancelledAndCompletionRequiresItsVerifiedState() {
        var alignment by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 25, 100, transferStage = VoiceTransferStage.TRANSFERRING))
        var cancellations = 0
        render {
            setup(
                selected = VoiceSetupPreset.MULTILINGUAL,
                recognition = installed,
                speech = installed,
                ready = true,
                includeForcedAlignment = true,
                forcedAlignment = alignment,
                installation = VoiceInstallState("RUNNING"),
                cancel = { cancellations++ }
            )
        }
        compose.onNodeWithText("All three model packs are installed.").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_cancel").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, cancellations)
            alignment = installed
        }
        compose.onNodeWithText("All three model packs are installed.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_cancel").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
    }

    @Test fun unknownAlignmentPackWaitsForVerificationForBothSelectedPresets() {
        var preset by mutableStateOf(VoiceSetupPreset.MULTILINGUAL)
        var actions = 0
        render {
            setup(selected = preset, recognition = installed, speech = installed, ready = true, includeForcedAlignment = true, forcedAlignment = null, retry = { actions++ })
        }
        compose.onNodeWithText("Checking your selected voice packs…").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.runOnIdle { preset = VoiceSetupPreset.ENGLISH }
        compose.onNodeWithText("Checking your selected voice packs…").assertIsDisplayed()
        compose.onNodeWithText("Both voice packs are ready.").assertDoesNotExist()
        compose.onNodeWithText("Pocket word timing").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    private val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED, 0, 100)
    private val installed = LocalVoiceModelState(LocalVoiceModelStatus.READY, 100, 100)

    private fun render(content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
    }

    @Composable
    private fun setup(
        selected: VoiceSetupPreset? = null,
        recognition: LocalVoiceModelState? = missing,
        speech: LocalVoiceModelState? = missing,
        installation: VoiceInstallState = VoiceInstallState(),
        applying: Boolean = false,
        ready: Boolean = false,
        error: String? = null,
        select: (VoiceSetupPreset) -> Unit = {},
        retry: () -> Unit = {},
        cancel: () -> Unit = {},
        advanced: () -> Unit = {},
        report: () -> Unit = {},
        includeForcedAlignment: Boolean = false,
        forcedAlignment: LocalVoiceModelState? = null
    ) {
        VoiceLanguageSetup(
            selected?.plan(forcedAlignment = includeForcedAlignment), recognition, speech, installation, applying, ready, error,
            { select(it.preset) }, retry, cancel, advanced, report, forcedAlignmentModel = forcedAlignment,
            plans = VoiceSetupPreset.entries.associateWith { it.plan() }
        )
    }
}
