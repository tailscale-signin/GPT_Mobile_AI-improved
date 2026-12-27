package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class UltraLimitControlsTest {
    @get:Rule val compose = createComposeRule()
    private val initial = ModelDelegationSettings(enabled = true, targetProfileUid = "helper").normalized()
    private var settings by mutableStateOf(initial)
    private var busy by mutableStateOf(false)

    private fun show(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UltraLimitControls(settings, !busy) { change -> settings = change(settings).normalized() }
                }
            }
        }
        return restoration
    }

    @Test fun stepperHonoursBoundsAndLeavesOtherSettingsAlone() {
        show()
        val less = compose.onNodeWithContentDescription("Decrease parallel specialists")
        val more = compose.onNodeWithContentDescription("Increase parallel specialists")
        less.assertIsNotEnabled()
        repeat(3) { more.performClick() }
        more.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(initial.copy(maxConcurrentDelegates = 4), settings) }
        less.performClick()
        compose.runOnIdle {
            assertEquals(initial.copy(maxConcurrentDelegates = 3), settings)
            busy = true
        }
        less.assertIsNotEnabled()
        more.assertIsNotEnabled()
        compose.onNodeWithText("Preparation time").assertIsNotEnabled()
    }

    @Test fun sliderAndExactSecondsShareOneDraftAndOnlySetPersistsIt() {
        val restoration = show()
        compose.onNodeWithText("3 min").performClick()
        val input = compose.onNodeWithTag("ultra_number_input")
        val set = compose.onNodeWithTag("ultra_number_set")
        input.performTextReplacement("29")
        set.assertIsNotEnabled()
        input.performTextReplacement("3601")
        set.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Preparation time").performSemanticsAction(SemanticsActions.SetProgress) { it(246f) }
        input.assertTextContains("240")
        input.performTextReplacement("127")
        restoration.emulateSavedInstanceStateRestore()
        input.assertTextContains("127")
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        compose.runOnIdle { assertEquals(initial, settings) }
        compose.onNodeWithText("3 min").performClick()
        input.assertTextContains("180").performTextReplacement("127")
        set.performClick()
        compose.onNodeWithText("2 min 7 s").assertIsDisplayed()
        compose.runOnIdle { assertEquals(initial.copy(preparationTimeoutSeconds = 127), settings) }
    }

    @Test fun profileTeamWarningTracksReviewerAndMinimumOutputLimit() {
        settings = initial.copy(maxLocalModelCalls = 2, maxOutputTokens = 128)
        show()
        val warning = compose.onNodeWithText("Profile teams need at least", substring = true)
        warning.assertDoesNotExist()
        compose.runOnIdle { settings = settings.copy(reviewerEnabled = true) }
        compose.onNodeWithText("at least 3 calls", substring = true).assertIsDisplayed()
        compose.runOnIdle { settings = settings.copy(maxLocalModelCalls = 3) }
        warning.assertDoesNotExist()
        compose.runOnIdle { settings = settings.copy(maxOutputTokens = 127) }
        warning.assertIsDisplayed()
    }

    @Test fun advancedGroupsHideDetailsAndRespectDependentChunkLimits() {
        show()
        compose.onNodeWithText("Calls and tokens").assertDoesNotExist()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Tokens per chunk").assertDoesNotExist()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        compose.onNodeWithText("Tokens per chunk").performScrollTo().performClick()
        val input = compose.onNodeWithTag("ultra_number_input")
        val set = compose.onNodeWithTag("ultra_number_set")
        input.performTextReplacement("6001")
        set.assertIsNotEnabled()
        input.performTextReplacement("1601")
        set.performClick()
        compose.runOnIdle { assertEquals(initial.copy(chunkSizeTokens = 1601, retryChunkSizeTokens = 1601), settings) }
        compose.onNodeWithText("Tokens per retry chunk").performScrollTo().performClick()
        input.performTextReplacement("1602")
        set.assertIsNotEnabled()
        input.performTextReplacement("500")
        set.performClick()
        compose.runOnIdle { assertEquals(initial.copy(chunkSizeTokens = 1601, retryChunkSizeTokens = 500), settings) }
    }
}
