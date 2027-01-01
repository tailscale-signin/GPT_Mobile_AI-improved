package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w400dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResearchRunMonitorRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sixLevelsFollowTheAcceptedGoalAndConfirmPartialDelivery() {
        val prompt = "Compare outcomes"
        val question = "Which method was faster?"
        val task = AcceptedResearchTask(
            taskId = researchHash("task:root"), rootWorkId = "root", chatId = 1, originatingUserMessageId = 1,
            taskText = prompt, intent = "REQUIRED", participantUids = listOf("a"), primaryUid = "a",
            settingsRevision = "settings", sourceAuthorityRevision = "scope", acceptedAt = 1,
            reviewedPlan = ReviewedResearchPlan(researchHash(prompt), listOf(ReviewedResearchQuestion("Q1", question)), ResearchOutputFormat.FULL_REPORT)
        )
        var level by mutableStateOf(IntelligenceEffort.INSTANT)
        var paused by mutableStateOf(false)
        var finishes = 0
        compose.setContent {
            MaterialTheme {
                val target = requireNotNull(MultiSearchResearchSelection().withEffortPreset(level).presetSourceTarget)
                val accepted = ResearchExecutionRecord.accept(task.copy(effortPreset = level, targetSources = target))
                val reading = accepted.transition(accepted.attempt.attemptId, 0, ResearchAttemptState.FETCHING, 2, readableSources = 1)
                ResearchRunMonitor(
                    reading, null, emptyList(), emptyMap(), 1, live = true, paused = paused, debug = false,
                    actions = ResearchRunActions(
                        close = {}, pause = { paused = true }, resume = { paused = false }, finish = { finishes++ },
                        stop = {}, background = null, retry = {}, review = {}, scope = null, open = null, follow = null
                    )
                )
            }
        }
        compose.onNodeWithTag("research_run_monitor").assertIsDisplayed()
        IntelligenceEffort.entries.take(6).forEachIndexed { index, effort ->
            compose.runOnIdle { level = effort }
            val target = listOf(2, 5, 10, 30, 100, 100, 8)[index]
            compose.onNodeWithContentDescription("1 of $target read").assertIsDisplayed()
            compose.onNodeWithText("Reading sources").assertIsDisplayed()
        }
        compose.onNodeWithText("Plan").performClick()
        compose.onNodeWithText(question).assertIsDisplayed()
        compose.onNodeWithText("Open").assertIsDisplayed()
        compose.onNodeWithText("Sources").performClick()
        compose.onNodeWithText("Sources will appear after discovery.").assertIsDisplayed()
        compose.onNodeWithText("Activity").performClick()
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Finish now").assertDoesNotExist()
        compose.onNodeWithText("Resume").performClick()
        compose.onNodeWithText("Finish now").performClick()
        compose.runOnIdle { assertEquals(0, finishes) }
        compose.onNodeWithText("Finish with current evidence").performClick()
        compose.runOnIdle { assertEquals(1, finishes) }
    }
}
