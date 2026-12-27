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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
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

    private fun editNumber(label: String, value: Int) {
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("ultra_number_input").performTextReplacement(value.toString())
        compose.onNodeWithTag("ultra_number_set").performClick()
    }

    @Test fun allTwentyFourControlsRoundTripAndResetWithoutChangingTheTeam() {
        val before = initial.copy(
            approvedWorkerUids = listOf("helper"),
            reviewerEnabled = true,
            reviewerProfileUid = "reviewer",
            reviewerMinimumScore = 93,
            strategy = 67,
            automaticResearch = false
        ).withRemoteWorkersAllowed(true).normalized()
        settings = before
        show()
        var expected = before.copy(maxConcurrentDelegates = 3)
        repeat(2) { compose.onNodeWithContentDescription("Increase parallel specialists").performClick() }
        compose.runOnIdle { assertEquals(expected, settings) }
        fun change(label: String, value: Int, next: ModelDelegationSettings) {
            editNumber(label, value)
            compose.runOnIdle { assertEquals(label, next, settings) }
            expected = next
        }
        change("Preparation time", 127, expected.copy(preparationTimeoutSeconds = 127))
        compose.onNodeWithTag("delegation_advanced").performScrollTo().performClick()
        compose.onNodeWithText("Search and pages").performScrollTo().performClick()
        change("Search queries", 17, expected.copy(maxSearchQueries = 17))
        change("Results per search engine", 6, expected.copy(searchResultsPerEngine = 6))
        change("Pages to read", 0, expected.copy(maxPages = 0))
        change("Crawl depth", 3, expected.copy(crawlDepth = 3))
        change("Parallel page requests", 7, expected.copy(pageFetchConcurrency = 7))
        change("Characters per page", 42001, expected.copy(maxPageCharacters = 42001))
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        change("Specialist calls per turn", 18, expected.copy(maxLocalModelCalls = 18))
        change("Research requests per turn", 5, expected.copy(maxCallsPerTurn = 5))
        change("Output tokens per call", 791, expected.copy(maxOutputTokens = 791))
        change("Brief tokens", 401, expected.copy(handoffTokens = 401))
        change("Input characters per step", 6101, expected.copy(maxInputCharacters = 6101))
        change("Input tokens per specialist", 9001, expected.copy(maxInputTokensPerDelegate = 9001))
        change("Tokens per chunk", 8001, expected.copy(chunkSizeTokens = 8001))
        change("Tokens per retry chunk", 7001, expected.copy(retryChunkSizeTokens = 7001))
        change("Tool result threshold in characters", 923, expected.copy(compactionThresholdCharacters = 923))
        compose.onNodeWithText("Timeouts").performScrollTo().performClick()
        change("Research timeout", 81, expected.copy(timeoutSeconds = 81))
        change("First response", 14, expected.copy(timeToFirstTokenTimeoutSeconds = 14))
        change("Idle time", 17, expected.copy(idleTokenTimeoutSeconds = 17))
        change("Runtime per specialist", 91, expected.copy(maxDelegateRuntimeSeconds = 91))
        compose.onNodeWithText("Retries and battery").performScrollTo().performClick()
        change("Retries per specialist", 0, expected.copy(localRetryLimit = 0))
        change("Discarded local tokens per turn", 14001, expected.copy(maxWastedLocalTokensPerTurn = 14001))
        change("Low battery threshold", 21, expected.copy(lowBatteryThresholdPercent = 21))
        assertEquals(24, UltraLimits.all.size)
        assertEquals(24, UltraLimits.all.distinctBy { it.label }.size)
        assertEquals(24, UltraLimits.all.count { it.changed(settings) })
        assertEquals(0, UltraLimits.all.count { it.changed(before) })
        val original = AppFeatureSettings(delegation = before)
        val stored = FeatureSettingsJson.merge(null, original, original.copy(delegation = settings))
        val restored = FeatureSettingsJson.decode(stored)
        assertEquals(expected, restored.delegation.normalized())
        val reset = restored.copy(delegation = restored.delegation.resetUltraLimits().normalized())
        val resetBytes = FeatureSettingsJson.merge(stored, restored, reset)
        assertEquals(before, FeatureSettingsJson.decode(resetBytes).delegation.normalized())
    }

    @Test fun restoreOneLimitOnlyChangesTheDraftUntilConfirmed() {
        val original = initial.copy(maxPages = 2, maxSearchQueries = 6, lowBatteryThresholdPercent = 20)
        settings = original
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        val group = compose.onNodeWithText("Search and pages")
        group.assertTextContains("2 adjusted").performClick()
        val pages = compose.onNodeWithText("Pages to read")
        val restore = compose.onNodeWithTag("ultra_number_default")
        pages.performScrollTo().performClick()
        compose.onNodeWithTag("ultra_number_input").performTextReplacement("999")
        restore.performScrollTo().performClick()
        compose.onNodeWithTag("ultra_number_input").assertTextContains(initial.maxPages.toString())
        restore.assertIsNotEnabled()
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        compose.runOnIdle { assertEquals(original, settings) }
        pages.performScrollTo().performClick()
        compose.runOnIdle { busy = true }
        restore.assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        restore.performScrollTo().performClick()
        compose.onNodeWithTag("ultra_number_set").performClick()
        group.assertTextContains("1 adjusted")
        compose.runOnIdle { assertEquals(original.copy(maxPages = initial.maxPages), settings) }
    }

    @Test fun restoringInputPreviewsDependentChangesAndNeverRaisesAParentCeiling() {
        settings = initial.copy(maxInputTokensPerDelegate = 9000, chunkSizeTokens = 8000, retryChunkSizeTokens = 7000)
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        compose.onNodeWithText("Input tokens per specialist").performScrollTo().performClick()
        val restore = compose.onNodeWithTag("ultra_number_default")
        restore.performScrollTo().performClick()
        compose.onNodeWithText("Chunk and retry sizes will also drop to 6000 tokens.").assertExists()
        compose.onNodeWithTag("ultra_number_set").performClick()
        compose.runOnIdle { assertEquals(initial.copy(chunkSizeTokens = 6000, retryChunkSizeTokens = 6000), settings) }
        editNumber("Input tokens per specialist", 1500)
        compose.onNodeWithText("Tokens per chunk").performScrollTo().performClick()
        restore.assertDoesNotExist()
        compose.onNodeWithText("Default 5000 exceeds the current limit of 1500.").assertExists()
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        compose.runOnIdle { assertEquals(1500, settings.maxInputTokensPerDelegate) }
    }

    @Test fun shortIntegerRangeExposesEachValueToAccessibility() {
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Search and pages").performScrollTo().performClick()
        compose.onNodeWithText("Crawl depth").performScrollTo().performClick()
        val slider = compose.onNodeWithContentDescription("Crawl depth")
        val info = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..8f, info.range)
        assertEquals(7, info.steps)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        compose.onNodeWithTag("ultra_number_set").performClick()
        compose.runOnIdle { assertEquals(initial.copy(crawlDepth = 2), settings) }
    }

    @Test fun steppedSlidersExposeTheirActualIncrementsAndAnnounceExactTypedValues() {
        show()
        compose.onNodeWithText("Preparation time").performClick()
        val slider = compose.onNodeWithContentDescription("Preparation time")
        val info = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(30f..3600f, info.range)
        assertEquals(118, info.steps)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(info.current + 30f) }
        val input = compose.onNodeWithTag("ultra_number_input")
        input.assertTextContains("210").performTextReplacement("211")
        assertEquals("3 min 31 s", slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.onNodeWithTag("ultra_number_set").performClick()
        compose.runOnIdle { assertEquals(211, settings.preparationTimeoutSeconds) }
    }

    @Test fun unevenAndTwoValueChunkRangesStayAdjustableAtBothEnds() {
        settings = initial.copy(maxInputTokensPerDelegate = 1602, chunkSizeTokens = 1000).normalized()
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        compose.onNodeWithText("Tokens per chunk").performScrollTo().performClick()
        val slider = compose.onNodeWithContentDescription("Tokens per chunk")
        val info = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(1000f..1602f, info.range)
        assertEquals(1, info.steps)
        val input = compose.onNodeWithTag("ultra_number_input")
        for (target in listOf(1301, 1602, 1301, 1000)) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { it(target.toFloat()) }
            input.assertTextContains(target.toString())
        }
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        editNumber("Input tokens per specialist", 1001)
        compose.onNodeWithText("Tokens per chunk").performScrollTo().performClick()
        slider.assertDoesNotExist()
        compose.onNode(hasText("1001") and hasAnyAncestor(isDialog())).performClick()
        input.assertTextContains("1001")
        compose.onNodeWithTag("ultra_number_set").performClick()
        compose.runOnIdle { assertEquals(1001, settings.chunkSizeTokens) }
    }

    @Test fun inputEditorPreviewsOnlyDependentChangesAndCancelKeepsBothChunkSizes() {
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        compose.onNodeWithText("Input tokens per specialist").performScrollTo().performClick()
        val input = compose.onNodeWithTag("ultra_number_input")
        input.performTextReplacement("1501")
        compose.onNodeWithText("Chunk and retry sizes will also drop to 1501 tokens.").assertExists()
        val chunk = initial.retryChunkSizeTokens + 1
        input.performTextReplacement(chunk.toString())
        compose.onNodeWithText("Chunk size will also drop to $chunk tokens.").assertExists()
        input.performTextReplacement("999")
        compose.onNodeWithText("Chunk size will also drop to $chunk tokens.").assertDoesNotExist()
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        compose.runOnIdle { assertEquals(initial, settings) }
    }

    @Test fun pausedRunsStillClampDependentChunksWhenInputShrinks() {
        settings = initial.copy(orchestrationEnabled = false).normalized()
        show()
        compose.onNodeWithTag("delegation_advanced").performClick()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        editNumber("Input tokens per specialist", 1501)
        compose.runOnIdle {
            assertEquals(1501, settings.maxInputTokensPerDelegate)
            assertEquals(1501, settings.chunkSizeTokens)
            assertEquals(1501, settings.retryChunkSizeTokens)
            assertEquals(false, settings.orchestrationEnabled)
            assertEquals(false, settings.enabled)
        }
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

    @Test fun requiredReviewWarningClearsOnlyAfterSavingEnoughCalls() {
        val step = DelegationPlanStep("first", DelegationTemplate.Role.STRUCTURED_COMPARISON)
        settings = initial.copy(
            taskPlan = DelegationTaskPlan(steps = listOf(step, step.copy(id = "second"))),
            reviewMode = DelegationReviewMode.REQUIRED,
            maxLocalModelCalls = 3
        ).normalized()
        show()
        val warning = compose.onNodeWithText("at least 4 specialist calls", substring = true)
        warning.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("delegation_advanced").performScrollTo().performClick()
        compose.onNodeWithText("Calls and tokens").performScrollTo().performClick()
        compose.onNodeWithText("Specialist calls per turn").performScrollTo().performClick()
        compose.onNodeWithTag("ultra_number_input").performTextReplacement("4")
        compose.onNodeWithTag("ultra_number_cancel").performClick()
        warning.assertExists()
        editNumber("Specialist calls per turn", 4)
        warning.assertDoesNotExist()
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
        compose.onNodeWithText("Retry size will also drop to 1601 tokens.").assertExists()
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
