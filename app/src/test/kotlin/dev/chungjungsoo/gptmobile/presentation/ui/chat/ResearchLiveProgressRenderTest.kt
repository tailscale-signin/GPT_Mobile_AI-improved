package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAnalysisSource
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchLiveActivity
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchWorkerRole
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w400dp-h1400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResearchLiveProgressRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun progressCombinesOnlyThisTurnAndReplacesControlsAfterDelivery() {
        val task = AcceptedResearchTask(
            taskId = researchHash("task:root"), rootWorkId = "root", chatId = 1, originatingUserMessageId = 1,
            taskText = "Research sources", intent = "REQUIRED", participantUids = listOf("a"), primaryUid = "a",
            settingsRevision = "settings", sourceAuthorityRevision = "scope", acceptedAt = 1, targetSources = 10
        )
        val source = ResearchSource("S1", "https://first.org/read", "Read", "Read", "A captured source covering the question.")
        val snapshot = ResearchSnapshot(task.taskText, rootWorkId = "root", sources = listOf(source))
        val sessions = listOf(
            ResearchSession("a", 1, snapshot),
            ResearchSession("b", 1, snapshot.copy(sources = listOf(source.copy(id = "S2")))),
            ResearchSession("unrelated", 1, snapshot.copy(rootWorkId = "another", sources = listOf(ResearchSource("S3", "https://unrelated.org", "Other", "Read", "Another report."))))
        )
        val callbacks = mutableListOf<String>()
        var execution by mutableStateOf(ResearchExecutionRecord.accept(task))
        var paused by mutableStateOf(false)
        val token = ResearchLiveActivity.start("root", ResearchWorkerRole.ANALYST, ResearchAnalysisSource("https://live.org/report?hidden"))
        try {
            compose.setContent {
                MaterialTheme {
                    ResearchAttemptProgressCard(
                        execution, {}, {}, {},
                        paused = paused,
                        onPause = { paused = true },
                        onResume = { paused = false },
                        onFinishNow = { callbacks += "finish" },
                        onBackground = { callbacks += "background" },
                        onOpenReport = { callbacks += "report" },
                        onContinue = { callbacks += "continue" },
                        sourceSessions = sessions
                    )
                }
            }
            compose.onNodeWithText("1 of 10 read").assertIsDisplayed()
            compose.onNodeWithText("live.org").assertIsDisplayed()
            compose.runOnIdle {
                execution = execution.transition(execution.attempt.attemptId, 0, ResearchAttemptState.ANALYZING, 2, evidenceRevision = "revision", readableSources = 3)
            }
            compose.onNodeWithText("3 of 10 read").assertIsDisplayed()
            compose.onNodeWithText("Pause").performClick()
            compose.onNodeWithText("live.org").assertDoesNotExist()
            compose.onNodeWithText("Resume").performClick()
            compose.onNodeWithText("Run in background").performClick()
            compose.onNodeWithText("Finish now").performClick()
            compose.onNodeWithText("Keep working").performClick()
            compose.runOnIdle { assertEquals(listOf("background"), callbacks) }
            compose.onNodeWithText("Finish now").performClick()
            compose.onNodeWithText("Finish with current evidence").performClick()
            compose.runOnIdle {
                execution = execution.transition(execution.attempt.attemptId, 0, ResearchAttemptState.PARTIAL, 3, checkpointId = "report")
            }
            compose.onNodeWithText("Pause").assertDoesNotExist()
            compose.onNodeWithText("Open report").performClick()
            compose.onNodeWithText("Continue research").performClick()
            compose.runOnIdle { assertEquals(listOf("background", "finish", "report", "continue"), callbacks) }
        } finally {
            ResearchLiveActivity.finish(token)
        }
    }
}
