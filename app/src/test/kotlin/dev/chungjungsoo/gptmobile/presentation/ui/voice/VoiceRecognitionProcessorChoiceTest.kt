package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceRecognitionProcessorChoiceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun automaticSelectionStaysDistinctFromAnExplicitProcessorAndReportsTheEffectiveChoice() {
        var automatic by mutableStateOf(true)
        var compute by mutableStateOf(VoiceRecognitionCompute.CPU)
        var automaticSelections = 0
        val explicitSelections = mutableListOf<VoiceRecognitionCompute>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(380.dp)) {
                    VoiceRecognitionModelChoices(
                        VoiceRecognitionModel.NEMOTRON_3_5,
                        compute,
                        0,
                        "en-US",
                        {},
                        {
                            automatic = false
                            compute = it
                            explicitSelections += it
                        },
                        {},
                        automaticCompute = automatic,
                        selectAutomaticCompute = {
                            automatic = true
                            automaticSelections++
                            compute = VoiceRecognitionCompute.CPU
                        }
                    )
                }
            }
        }
        compose.onNodeWithText("Automatic selects CPU for this phone.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Automatic (NPU if supported, CPU otherwise)").performClick()
        compose.onNodeWithText(VoiceRecognitionCompute.NPU.title).performClick()
        compose.onNodeWithText("Automatic selects", substring = true).assertDoesNotExist()
        compose.onNodeWithText(VoiceRecognitionCompute.NPU.title).performClick()
        compose.onNodeWithText("Automatic (NPU if supported, CPU otherwise)").performClick()
        compose.onNodeWithText("Automatic selects CPU for this phone.", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(VoiceRecognitionCompute.NPU), explicitSelections)
            assertEquals(1, automaticSelections)
            assertEquals(VoiceRecognitionCompute.CPU, compute)
            compute = VoiceRecognitionCompute.NPU
        }
        compose.onNodeWithText("Automatic (NPU if supported, CPU otherwise)").performClick()
        compose.onAllNodesWithText("Automatic (NPU if supported, CPU otherwise)").onLast().performClick()
        compose.runOnIdle {
            assertEquals(2, automaticSelections)
            assertEquals(VoiceRecognitionCompute.CPU, compute)
        }
    }

    @Test fun translationSetupNamesAndUsesOnlyTheSelectedAutomaticProcessor() {
        val configuration = VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.NPU, automaticCompute = true)
        compose.setContent {
            MaterialTheme {
                VoiceTranslationRecognitionSetup(
                    LocalVoiceModelState(LocalVoiceModelStatus.READY),
                    VoiceRecognitionBackend.LOCAL_MOONSHINE,
                    configuration,
                    {},
                    {},
                    targetConfiguration = configuration
                )
            }
        }
        compose.onNodeWithText("Nemotron 3.5 · Qualcomm NPU · Recognize either language on this phone.").assertIsDisplayed()
        compose.onNodeWithText("Using local translation recognition").assertIsDisplayed()
        compose.onNodeWithText("Only this processor's recognition pack is used.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("voice_translation_recognition_use").assertDoesNotExist()
    }

    @Test fun unresolvedCapabilityDisablesProcessorChoicesWithoutChangingTheCurrentSelection() {
        var selections = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    VoiceRecognitionModelChoices(
                        VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU, 0, "en-US",
                        { selections++ }, { selections++ }, {}, automaticCompute = true,
                        selectAutomaticCompute = { selections++ }, automaticComputeReady = false
                    )
                }
            }
        }
        compose.onNodeWithText("Checking recognition processor…").assertIsDisplayed()
        compose.onNodeWithText("Automatic (NPU if supported, CPU otherwise)").assertIsNotEnabled().performClick()
        compose.onNodeWithText(VoiceRecognitionModel.NEMOTRON_3_5.title).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, selections) }
    }

    @Test fun translationDownloadNamesAndRequestsTheDisplayedNpuPackOnlyAfterItsExplicitClick() {
        val target = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU).recognition
        var selections = 0
        compose.setContent {
            MaterialTheme {
                VoiceTranslationRecognitionSetup(
                    LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED),
                    VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                    VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_TINY),
                    { selections++ },
                    {},
                    targetConfiguration = target
                )
            }
        }
        val bytes = requireNotNull(VoiceRecognitionModelCatalog.pack(target.model, target.compute)).downloadBytes
        compose.onNodeWithText("Nemotron 3.5 · Qualcomm NPU · Recognize either language on this phone.").assertIsDisplayed()
        compose.onNodeWithText("Download local translation recognition · ${(bytes + 524_288) / 1_048_576} MiB").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, selections) }
        compose.onNodeWithTag("voice_translation_recognition_use").performClick()
        compose.runOnIdle { assertEquals(1, selections) }
    }
}
