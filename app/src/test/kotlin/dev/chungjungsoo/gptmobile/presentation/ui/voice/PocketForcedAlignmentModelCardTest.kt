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
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore
import dev.chungjungsoo.gptmobile.data.voice.VoiceTransferStage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PocketForcedAlignmentModelCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun missingPackDescribesAllLanguagesAndOnlyAnExplicitClickStartsTheDownload() {
        var installs = 0
        var cancels = 0
        var removals = 0
        render {
            card(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED), install = { installs++ }, cancel = { cancels++ }, remove = { removals++ })
        }
        compose.onNodeWithText("Multilingual word alignment").assertIsDisplayed()
        compose.onNodeWithText("Word timing for Pocket Multilingual in English, French, German, Spanish, Italian, Portuguese and Dutch.").assertIsDisplayed()
        compose.onNodeWithText("Download multilingual word timing · 313 MiB").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(328_184_981L, PocketForcedAlignmentModelStore.TOTAL_BYTES)
            assertEquals(0, installs)
            assertEquals(0, cancels)
            assertEquals(0, removals)
        }
        compose.onNodeWithTag("download_pocket_forced_alignment").performClick()
        compose.runOnIdle {
            assertEquals(1, installs)
            assertEquals(0, cancels)
            assertEquals(0, removals)
        }
    }

    @Test fun unknownAndCheckingStatesWaitWithoutStartingOrOfferingADownload() {
        var state by mutableStateOf<LocalVoiceModelState?>(null)
        var actions = 0
        render { card(state, install = { actions++ }, cancel = { actions++ }, remove = { actions++ }) }
        compose.onNodeWithText("Checking the multilingual word timing pack…").assertIsDisplayed()
        compose.onNodeWithTag("download_pocket_forced_alignment").assertDoesNotExist()
        compose.runOnIdle { state = LocalVoiceModelState(LocalVoiceModelStatus.CHECKING) }
        compose.onNodeWithTag("cancel_pocket_forced_alignment").assertDoesNotExist()
        compose.onNodeWithTag("remove_pocket_forced_alignment").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun downloadAndVerificationExposeRealProgressAndCancellationWithoutStartingAnotherJob() {
        var state by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, downloadedBytes = 50, totalBytes = 100, transferStage = VoiceTransferStage.TRANSFERRING))
        var installs = 0
        var cancels = 0
        render { card(state, enabled = false, install = { installs++ }, cancel = { cancels++ }) }
        compose.onNodeWithText("Downloading voice files…").assertIsDisplayed()
        val progress = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(.5f, progress.current, .001f)
        compose.onNodeWithTag("download_pocket_forced_alignment").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(transferStage = VoiceTransferStage.VERIFYING) }
        compose.onNodeWithText("Verifying voice files…").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        compose.onNodeWithTag("cancel_pocket_forced_alignment").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(0, installs)
            assertEquals(1, cancels)
        }
    }

    @Test fun cancelledDownloadNeedsAnExplicitResumeAndDoesNotRunOnRecomposition() {
        var state by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING))
        var installs = 0
        var cancels = 0
        render { card(state, install = { installs++ }, cancel = { cancels++ }) }
        compose.onNodeWithTag("cancel_pocket_forced_alignment").performScrollTo().performClick()
        compose.runOnIdle {
            state = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED, message = "Download cancelled.")
        }
        compose.onNodeWithText("Download cancelled.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cancel_pocket_forced_alignment").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, installs)
            assertEquals(1, cancels)
        }
        compose.onNodeWithTag("download_pocket_forced_alignment").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, installs) }
    }

    @Test fun failedPackPreservesItsReasonAndRetryIsAnExplicitAction() {
        var installs = 0
        render { card(LocalVoiceModelState(LocalVoiceModelStatus.FAILED, message = "Download interrupted. Retry to continue."), install = { installs++ }) }
        compose.onNodeWithText("Download interrupted. Retry to continue.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Retry multilingual word timing · 313 MiB").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, installs) }
        compose.onNodeWithTag("download_pocket_forced_alignment").performClick()
        compose.runOnIdle { assertEquals(1, installs) }
    }

    @Test fun installedPackOffersRemovalAndKeepsTheAlignmentFallbackVisible() {
        var removals = 0
        render { card(LocalVoiceModelState(LocalVoiceModelStatus.READY), remove = { removals++ }) }
        compose.onNodeWithText("Pack installed and verified").assertIsDisplayed()
        compose.onNodeWithText("Aligns the spoken text with the generated audio on this phone before playback. This adds preparation time. If word alignment cannot be verified, captions follow each spoken phrase.").assertIsDisplayed()
        compose.onNodeWithTag("download_pocket_forced_alignment").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, removals) }
        compose.onNodeWithTag("remove_pocket_forced_alignment").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, removals) }
    }

    @Test fun disabledSelectionPreventsBothDownloadAndRemoval() {
        var state by mutableStateOf(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
        var actions = 0
        render { card(state, enabled = false, install = { actions++ }, remove = { actions++ }) }
        compose.onNodeWithTag("download_pocket_forced_alignment").performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle { state = LocalVoiceModelState(LocalVoiceModelStatus.READY) }
        compose.onNodeWithTag("remove_pocket_forced_alignment").performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    private fun render(content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
    }

    @Composable
    private fun card(state: LocalVoiceModelState?, enabled: Boolean = true, install: () -> Unit = {}, cancel: () -> Unit = {}, remove: () -> Unit = {}) =
        PocketForcedAlignmentModelCard(state, enabled, install, cancel, remove)
}
