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
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    private val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)
    private val installed = LocalVoiceModelState(LocalVoiceModelStatus.READY)
    private val plans = VoiceSetupPreset.entries.associateWith { it.plan() }

    @Test fun oneTapAcceptsTheExactPlanOnceWithoutASecondConfirmation() {
        val selections = mutableListOf<VoiceSetupPlan>()
        render { setup(select = selections::add) }
        compose.onNodeWithText("Choose language support").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_continue").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPlan>(), selections) }
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("voice_setup_multilingual").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("voice_setup_english").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(plans.getValue(VoiceSetupPreset.MULTILINGUAL)), selections) }
    }

    @Test fun insufficientStorageDoesNotDispatchAndUserCanRetryTheSamePack() {
        val selections = mutableListOf<VoiceSetupPlan>()
        val free = java.util.concurrent.atomic.AtomicLong(0L)
        render { setup(select = selections::add, availableBytes = { free.get() }) }
        val pack = compose.onNodeWithTag("voice_setup_english")
        pack.performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Free up", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPlan>(), selections) }
        free.set(Long.MAX_VALUE)
        pack.performScrollTo().performClick()
        compose.waitUntil(5000) { selections.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(plans.getValue(VoiceSetupPreset.ENGLISH)), selections) }
    }

    @Test fun unavailableAndChangedProcessorPlansRequireAnExplicitNewSelection() {
        var available by mutableStateOf<Map<VoiceSetupPreset, VoiceSetupPlan>?>(null)
        val selections = mutableListOf<VoiceSetupPlan>()
        render { setup(available = available, select = selections::add) }
        compose.onNodeWithTag("voice_setup_english").assertIsNotEnabled()
        compose.runOnIdle { available = plans }
        compose.runOnIdle { available = VoiceSetupPreset.entries.associateWith { it.plan(VoiceRecognitionCompute.NPU) } }
        compose.runOnIdle { assertEquals(emptyList<VoiceSetupPlan>(), selections) }
        compose.onNodeWithTag("voice_setup_english").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU)), selections) }
    }

    @Test fun multilingualLocalesDistinguishPortugalAndBrazilWithoutClaimingRecognitionFlags() {
        render { setup(selected = plans.getValue(VoiceSetupPreset.MULTILINGUAL)) }
        compose.onNodeWithContentDescription(java.util.Locale.forLanguageTag("pt-PT").displayName).assertIsDisplayed()
        compose.onNodeWithContentDescription(java.util.Locale.forLanguageTag("pt-BR").displayName).assertIsDisplayed()
        compose.onNodeWithText("28 languages", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Download details").performScrollTo().performClick()
        compose.onNodeWithText("Recognition: 28 languages").performScrollTo().assertIsDisplayed()
    }

    @Test fun pendingDownloadCanBeCancelledAndOnlyExplicitResumeRestartsIt() {
        var installation by mutableStateOf(VoiceInstallState("WAITING_NETWORK", pendingReason = "CONNECTIVITY"))
        var resumed = 0
        var cancelled = 0
        render { setup(selected = plans.getValue(VoiceSetupPreset.MULTILINGUAL), installation = installation, retry = { resumed++ }, cancel = { cancelled++ }) }
        compose.onNodeWithText("Waiting for an internet connection…").assertIsDisplayed()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_cancel").performClick()
        compose.runOnIdle { installation = VoiceInstallState("CANCELLED") }
        compose.onNodeWithText("Download paused. Your verified files are kept.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, resumed)
            assertEquals(1, cancelled)
        }
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(1, resumed) }
    }

    @Test fun portugalRemainsVisibleAndBlocksReadyUntilVerified() {
        var portugal by mutableStateOf(missing)
        render { setup(selected = plans.getValue(VoiceSetupPreset.MULTILINGUAL), recognition = installed, speech = installed, alignment = installed, portugal = portugal, ready = true) }
        compose.onNodeWithText("3 of 4 packs verified").assertIsDisplayed()
        compose.onNodeWithText("Portuguese (Portugal) still needs to be installed.").assertIsDisplayed()
        compose.onNodeWithText("Voice is ready").assertDoesNotExist()
        compose.runOnIdle { portugal = installed }
        compose.onNodeWithText("4 of 4 packs verified").assertIsDisplayed()
        compose.onNodeWithText("Voice is ready").assertIsDisplayed()
    }

    @Test fun portugalTransferParticipatesInCancellationAndUnknownStateCannotClaimReady() {
        var portugal by mutableStateOf<LocalVoiceModelState?>(null)
        var cancelled = 0
        render { setup(selected = plans.getValue(VoiceSetupPreset.MULTILINGUAL), recognition = installed, speech = installed, alignment = installed, portugal = portugal, ready = true, cancel = { cancelled++ }) }
        compose.onNodeWithText("Checking your selected voice packs…").assertIsDisplayed()
        compose.runOnIdle { portugal = LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 123, 400, transferStage = VoiceTransferStage.VERIFYING) }
        compose.onNodeWithTag("voice_setup_cancel").performClick()
        compose.runOnIdle { assertEquals(1, cancelled) }
        compose.onNodeWithText("Voice is ready").assertDoesNotExist()
    }

    @Test fun installedFilesCannotHideAnUnfinishedPreferenceSave() {
        var retries = 0
        render { setup(selected = plans.getValue(VoiceSetupPreset.ENGLISH), recognition = installed, speech = installed, alignment = installed, ready = true, error = "Voice settings could not be saved", retry = { retries++ }) }
        compose.onNodeWithText("Voice is ready").assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun readySetupOffersSampleButNeverPlaysItOnEntryOrRecomposition() {
        var sampleState by mutableStateOf(VoiceSetupPreviewState())
        var played = 0
        var stopped = 0
        render { setup(selected = plans.getValue(VoiceSetupPreset.ENGLISH), recognition = installed, speech = installed, alignment = installed, ready = true, preview = { played++ }, previewState = sampleState, stop = { stopped++ }) }
        compose.runOnIdle {
            assertEquals(0, played)
            sampleState = VoiceSetupPreviewState(completed = true)
        }
        compose.runOnIdle { assertEquals(0, played) }
        compose.onNodeWithTag("voice_setup_preview").performClick()
        compose.runOnIdle {
            assertEquals(1, played)
            sampleState = VoiceSetupPreviewState(playing = true)
        }
        compose.onNodeWithTag("voice_setup_preview").performClick()
        compose.runOnIdle { assertEquals(1, stopped) }
    }

    @Test fun alternateSupportAndApplyingStateCannotDuplicateInstallation() {
        var applying by mutableStateOf(false)
        var selected = 0
        render { setup(selected = plans.getValue(VoiceSetupPreset.ENGLISH), applying = applying, select = { selected++ }) }
        compose.onNodeWithText("Change language support").performScrollTo().performClick()
        compose.onNodeWithTag("voice_setup_multilingual").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, selected)
            applying = true
        }
        compose.onNodeWithTag("voice_setup_continue").assertDoesNotExist()
        compose.onNodeWithText("Voice settings").performScrollTo().assertIsNotEnabled()
    }

    @Test fun legacyPlanDoesNotSilentlyAcquireNewPacks() {
        val plan = plans.getValue(VoiceSetupPreset.MULTILINGUAL).let { it.copy(install = it.install.copy(portugal = false, forcedAlignment = false)) }
        render { setup(selected = plan, recognition = installed, speech = installed, ready = true) }
        compose.onNodeWithText("2 of 2 packs verified").assertIsDisplayed()
        compose.onNodeWithText("Voice is ready").assertIsDisplayed()
        compose.onNodeWithContentDescription(java.util.Locale.forLanguageTag("pt-PT").displayName).assertDoesNotExist()
        compose.onNodeWithTag("voice_setup_retry").assertDoesNotExist()
    }

    @Test fun interruptedDownloadRetainsRetryAndReportingWithoutSelectingAnotherPlan() {
        var selected = 0
        var retries = 0
        var reports = 0
        render {
            setup(selected = plans.getValue(VoiceSetupPreset.MULTILINGUAL), recognition = missing.copy(status = LocalVoiceModelStatus.FAILED, message = "Download interrupted"), installation = VoiceInstallState("FAILED", "NETWORK_IO"), select = { selected++ }, retry = { retries++ }, report = { reports++ })
        }
        compose.onNodeWithText("Download interrupted").assertIsDisplayed()
        compose.onNodeWithText("Report download problem").performScrollTo().performClick()
        compose.onNodeWithTag("voice_setup_retry").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(0, selected)
            assertEquals(1, retries)
            assertEquals(1, reports)
        }
    }

    private fun render(content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
    }

    @Composable
    private fun setup(
        selected: VoiceSetupPlan? = null,
        recognition: LocalVoiceModelState? = missing,
        speech: LocalVoiceModelState? = missing,
        alignment: LocalVoiceModelState? = missing,
        portugal: LocalVoiceModelState? = missing,
        installation: VoiceInstallState = VoiceInstallState(),
        applying: Boolean = false,
        ready: Boolean = false,
        error: String? = null,
        available: Map<VoiceSetupPreset, VoiceSetupPlan>? = plans,
        select: (VoiceSetupPlan) -> Unit = {},
        retry: () -> Unit = {},
        cancel: () -> Unit = {},
        report: () -> Unit = {},
        preview: (() -> Unit)? = null,
        previewState: VoiceSetupPreviewState = VoiceSetupPreviewState(),
        availableBytes: (suspend () -> Long)? = null,
        stop: () -> Unit = {}
    ) {
        VoiceLanguageSetup(selected, recognition, speech, installation, applying, ready, error, select, retry, cancel, {}, report, forcedAlignmentModel = alignment, plans = available, portugalModel = portugal, preview = preview, previewState = previewState, stopPreview = stop, availableBytes = availableBytes)
    }
}
