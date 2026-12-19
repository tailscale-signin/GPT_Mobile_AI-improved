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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFailure
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkPreparationReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessCheck
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BenchmarkOverviewRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun checkSetupIsAnExplicitActionAndUnknownCostIsNeverShownAsFree() {
        var checks = 0
        var setup by mutableStateOf<BenchmarkSetupInspection?>(null)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BenchmarkStartPlan(BenchmarkPlanPreview(25, 2, true), setup, true) {
                        checks++
                        setup = BenchmarkSetupInspection("profile", "config", BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1)
                    }
                }
            }
        }
        compose.onNodeWithText("API cost: Unknown; final usage and route-specific prices are required").assertExists()
        compose.onNodeWithText("Check setup").performScrollTo().performClick()
        compose.onNodeWithText("Checking setup…").assertIsNotEnabled().performClick()
        assertEquals(1, checks)
    }

    @Test fun metadataSuccessRetainsTheRuntimeQualificationBoundary() {
        val setup = BenchmarkSetupInspection(
            "profile",
            "config",
            BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1,
            checking = false,
            receipt = BenchmarkReadinessReceipt(1, null, listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED)), setOf("configuration", "json"))
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { BenchmarkStartPlan(BenchmarkPlanPreview(25, 2, true), setup, true) {} }
            }
        }
        compose.onNodeWithText("Configuration check passed · execution not yet verified").assertExists()
        compose.onNodeWithText("Ready").assertDoesNotExist()
    }

    @Test fun changingTheProfileKeepsTheLinkedRepairActionAndHistoricalFailureVisible() {
        val failed = BenchmarkRun(
            "run", "profile", "Profile", "fixture", "model", "original-config", false, BenchmarkMode.STANDARD, 1_000,
            preparation = BenchmarkPreparationReceipt(
                "preparation",
                "configuration",
                "FAILED",
                1_000,
                endedAt = 2_000,
                failure = BenchmarkFailure("MODEL_UNAVAILABLE", "configuration", "Model files need attention.")
            )
        )
        var currentConfigKey by mutableStateOf(failed.configKey)
        var actionsEnabled by mutableStateOf(true)
        var repairAvailable by mutableStateOf(true)
        var repairs = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UnifiedProfileBenchmarkPanel(
                        run = failed,
                        enabled = actionsEnabled,
                        onRun = {},
                        onExport = {},
                        exportEnabled = false,
                        currentConfigKey = currentConfigKey,
                        onRepair = if (repairAvailable) ({ repairs++ }) else null
                    )
                }
            }
        }
        compose.onNodeWithText("Run current suite after repair").assertExists()
        compose.runOnIdle { currentConfigKey = "repaired-config" }
        compose.onNodeWithText("Saved result from an earlier profile configuration. Run again to evaluate the current settings.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("What needs attention").assertExists()
        compose.onNodeWithText("Run current suite after repair").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, repairs)
        compose.runOnIdle { actionsEnabled = false }
        compose.onNodeWithText("Run current suite after repair").assertIsNotEnabled()
        compose.runOnIdle { repairAvailable = false }
        compose.onNodeWithText("Run current suite after repair").assertDoesNotExist()
    }
}
