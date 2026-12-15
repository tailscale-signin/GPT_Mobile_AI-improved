package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
}
