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
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    @Test fun ultraFiltersRecoveryAndExpandsOnlyTheSelectedNotebook() {
        val head = "a".repeat(40)
        val state = GitHubProgrammerState()
        val job = GatewayEngineeringJob(
            id = "job", repository = "owner/repo", branch = "working", state = "REVIEW",
            revision = 1, createdAt = 1.0, deadline = 10.0, message = "Review", headSha = head, executionMode = "full",
            engineeringAgents = listOf(
                Json.parseToJsonElement(
                    """{"id":"CI debugger","role":"doctor","head_sha":"$head","state":"FAILED","index":1,"observations":1,"failures":1,"recent_states":["FAILED"]}"""
                ).jsonObject,
                Json.parseToJsonElement(
                    """{"id":"design reviewer","role":"designer","head_sha":"$head","state":"REPORTED","index":3,"observations":1,"failures":0,"recent_states":["REPORTED"]}"""
                ).jsonObject
            )
        )
        val projection = projectExecutionDashboard(state, job, head)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CommandJourney(state, projection, job, head, null, motion = false)
                }
            }
        }
        compose.onNodeWithText("Active 0 · Flagged 1 · Notebooks 2").assertExists()
        compose.onNodeWithText("Designer").assertExists()
        compose.onNodeWithText("Show only agents needing attention").performScrollTo().performClick()
        compose.onNodeWithText("Designer").assertDoesNotExist()
        compose.onNodeWithText("Doctor").assertExists()
        compose.onNodeWithText("Step 2 of 3 · Rule out failed hypotheses").assertExists()
        compose.onNodeWithText("Tasks and memory").performScrollTo().performClick()
        compose.onNodeWithText("Personal memory").assertExists()
        compose.onNodeWithText("Recent · Failed").assertExists()
        compose.onNodeWithText("Recent · Reported").assertDoesNotExist()
        compose.onNodeWithText("Show all agents").performScrollTo().performClick()
        compose.onNodeWithText("Designer").assertExists()
        compose.onNodeWithText("Linked requirements verified").assertDoesNotExist()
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
