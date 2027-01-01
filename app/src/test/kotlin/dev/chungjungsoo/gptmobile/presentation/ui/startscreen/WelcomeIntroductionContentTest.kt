package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WelcomeIntroductionContentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun starterAndProfileSetupAreReversibleBeforeTheFirstStep() {
        var enabled by androidx.compose.runtime.mutableStateOf(false)
        var profiles = 0
        var navigation = 0
        compose.setContent {
            MaterialTheme {
                WelcomeIntroductionContent(
                    0, false, false, null, false, { navigation++ }, { navigation++ }, {},
                    openProfiles = { profiles++ },
                    freeModels = { dev.chungjungsoo.gptmobile.presentation.ui.setting.FreeStarterSwitch(enabled, true, { enabled = it }) }
                )
            }
        }
        compose.onNodeWithTag("free_starter").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(true, enabled) }
        compose.onNodeWithTag("free_starter").performScrollTo().performClick()
        compose.onNodeWithTag("introduction_advanced").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(false, enabled)
            assertEquals(1, profiles)
            assertEquals(0, navigation)
        }
    }

    @Test fun firstLandingOffersRestoreBeforeStartingOrCompletingTheIntroduction() {
        var page by mutableIntStateOf(0)
        var restores = 0
        var finishes = 0
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(page, false, false, null, false, { page = it }, { finishes++ }, { restores++ }) } }
        compose.onNodeWithText("Restore a backup").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, restores)
            assertEquals(0, page)
            assertEquals(0, finishes)
        }
        compose.onNodeWithTag("introduction_continue").performClick()
        compose.onNodeWithTag("introduction_page_1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, finishes) }
    }

    @Test fun anExistingInstallCanBackUpAndReplayWithoutChangingSetup() {
        var exits = 0
        var page by mutableIntStateOf(0)
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(page, true, false, null, true, { page = it }, { exits++ }, {}) } }
        compose.onNodeWithText("Backup / Restore").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("introduction_continue").performClick()
        compose.onNodeWithTag("introduction_skip").performClick()
        compose.runOnIdle {
            assertEquals(1, page)
            assertEquals(1, exits)
        }
    }

    @Test fun activeRestoreOrProgressWriteDisablesCompetingNavigation() {
        var actions = 0
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(0, false, true, null, false, { actions++ }, { actions++ }, { actions++ }) } }
        compose.onNodeWithTag("introduction_continue").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("introduction_restore").performScrollTo().assertIsNotEnabled().performClick()
        compose.onNodeWithTag("introduction_skip").assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun optionalConnectionActionsStayOnTheTourUntilTheUserContinues() {
        var profiles = 0
        var localModels = 0
        var gateways = 0
        var finished = 0
        compose.setContent {
            MaterialTheme {
                WelcomeIntroductionContent(
                    1, false, false, null, false, {}, { finished++ }, {},
                    openProfiles = { profiles++ },
                    openLocalModels = { localModels++ },
                    openGateway = { gateways++ }
                )
            }
        }
        compose.onNodeWithTag("introduction_profiles").performScrollTo().performClick()
        compose.onNodeWithTag("introduction_local").performScrollTo().performClick()
        compose.onNodeWithTag("introduction_gateway").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, profiles)
            assertEquals(1, localModels)
            assertEquals(1, gateways)
            assertEquals(0, finished)
        }
    }

    @Test fun thePracticeSliderChangesThePreviewWithoutCompletingTheIntroduction() {
        var finished = 0
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(3, false, false, null, false, {}, { finished++ }, {}) } }
        compose.onNodeWithTag("introduction_effort_slider").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(IntelligenceEffort.PRO.sliderIndex.toFloat()) }
        compose.onNodeWithText("Expanded answers with more room for research and review.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, finished) }
    }

    @Test fun firstRunPresentsEveryTourPageAndKeepsSetupActions() {
        var page by mutableIntStateOf(0)
        var finishes = 0
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(page, false, false, null, false, { page = it }, { finishes++ }, {}) } }
        val actions = mapOf(1 to "profiles", 2 to "appearance", 3 to "effort_slider", 5 to "tools")
        for (step in 1..OnboardingProgress.LAST_PAGE) {
            compose.onNodeWithTag("introduction_continue").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("introduction_page_$step").assertIsDisplayed()
            actions[step]?.let { tag -> compose.onNodeWithTag("introduction_$tag").performScrollTo().assertIsDisplayed() }
            compose.runOnIdle { assertEquals(0, finishes) }
        }
        compose.onNodeWithTag("introduction_continue").performClick()
        compose.runOnIdle { assertEquals(1, finishes) }
    }

    @Test fun allExtendedPagesAreReachableWithoutConfiguringOptionalServices() {
        var page by mutableIntStateOf(0)
        var finished = 0
        compose.setContent { MaterialTheme { WelcomeIntroductionContent(page, false, false, null, true, { page = it }, { finished++ }, {}) } }
        repeat(OnboardingProgress.LAST_PAGE) {
            compose.onNodeWithTag("introduction_continue").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithTag("introduction_page_6").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, finished) }
        compose.onNodeWithTag("introduction_continue").performClick()
        compose.runOnIdle { assertEquals(1, finished) }
    }
}
