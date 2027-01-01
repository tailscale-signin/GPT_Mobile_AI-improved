package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class GitHubExecutionDashboardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun metricPreservesUnknownInsteadOfInventingZero() {
        compose.setContent {
            MaterialTheme {
                DashboardMetric("Observed failed runs", "Unknown", MaterialTheme.colorScheme.error)
            }
        }
        compose.onNodeWithText("Observed failed runs").assertExists()
        compose.onNodeWithText("Unknown").assertExists()
        compose.onNodeWithText("0").assertDoesNotExist()
    }

    @Test fun completedElapsedTimeUsesRecordedEnd() {
        compose.setContent {
            MaterialTheme {
                DashboardElapsedTime(start = 100L, end = 142L, running = false)
            }
        }
        compose.onNodeWithText("Elapsed · 42 s").assertExists()
    }

    @Test fun conflictingRequirementDoesNotDisplayVerifiedStatus() {
        compose.setContent {
            MaterialTheme {
                DashboardRequirementRow(
                    DashboardRequirement("r1", listOf("Check evidence"), DashboardRequirementStatus.CONFLICTING)
                )
            }
        }
        compose.onNodeWithText("Conflicting evidence").assertExists()
        compose.onNodeWithText("Verified").assertDoesNotExist()
    }

    @Test fun commandJourneyExpandsPublishingWithoutInventingRelease() {
        val state = GitHubProgrammerState()
        val projection = projectExecutionDashboard(state, null, "")
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CommandJourney(state, projection, null, "", null, motion = false)
                }
            }
        }
        compose.onNodeWithText("Ultra agents").assertDoesNotExist()
        compose.onNodeWithText("Release publication not verified").assertDoesNotExist()
        compose.onNodeWithText("Publishing").performScrollTo().performClick()
        compose.onNodeWithText("Release publication not verified").assertExists()
        compose.onNodeWithText("Publishing").performScrollTo().performClick()
        compose.onNodeWithText("Release publication not verified").assertDoesNotExist()
    }

    @Test fun failedCheckIsVisibleInsideItsRequirement() {
        compose.setContent {
            MaterialTheme {
                DashboardRequirementRow(
                    DashboardRequirement("r1", listOf("Android CI"), DashboardRequirementStatus.NOT_VERIFIED, listOf("Android CI"))
                )
            }
        }
        compose.onNodeWithText("Failed check · Android CI").assertExists()
        compose.onNodeWithText("Verified").assertDoesNotExist()
    }

    @Test fun failedOperationCanExpandWithMotionDisabled() {
        compose.setContent {
            MaterialTheme {
                ExecutionTimelineEntry(
                    ExecutionOperation("run:call", "run", "Read check", ExecutionState.FAILED, 1, "receipt", true),
                    motion = false
                )
            }
        }
        compose.onNodeWithText("Run run · receipt receipt").assertDoesNotExist()
        compose.onNodeWithText("Failed · Show receipt").performClick()
        compose.onNodeWithText("Run run · receipt receipt").assertExists()
        compose.onNodeWithText("Failed · Hide receipt").performClick()
        compose.onNodeWithText("Run run · receipt receipt").assertDoesNotExist()
    }
}
