package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GitHubLiveProgressTest {
    @get:Rule val compose = createComposeRule()
    private fun line(text: String, summary: Boolean = false) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = text, progressCheckpoint = true, statusSummary = summary)

    @Test fun richActivitySummaryShowsVerificationDetailsWithoutDisclosureControls() {
        val summary = "# GitHub verification report\n\nOverview of the checks.\n\n### Verification details\n\n" +
            (1..40).joinToString("\n\n") { "Observed check $it with its complete result." } +
            "\n\nFinal verification caveat."
        compose.setContent {
            MaterialTheme { PublicActivitySummary(summary, animateEntry = false, lineIdentity = "complete", sourceOwned = false) }
        }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithTag("github_activity_rich_summary").fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithText("Final verification caveat.", substring = true).runCatching { fetchSemanticsNode() }.isSuccess
        }
        compose.onNodeWithText("Show receipts and verification details").assertDoesNotExist()
        compose.onNodeWithText("Show more text", substring = true).assertDoesNotExist()
    }

    @Test fun reducedEffectsFreezeProgressAtAVisiblePhaseAndRecoverAfterCooldown() {
        compose.mainClock.autoAdvance = false
        lateinit var phase: androidx.compose.runtime.State<Float>
        val guard = dev.chungjungsoo.gptmobile.data.diagnostics.FrameEffectPressure.guard
        try {
            compose.setContent { phase = rememberGitHubProgressMotion(true) }
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle { guard.observeCriticalStall(300_000_000L, 0L) }
            compose.mainClock.advanceTimeBy(32)
            compose.runOnIdle { assertEquals(0.5f, phase.value, 0f) }
            compose.mainClock.advanceTimeBy(2000)
            compose.runOnIdle { assertEquals(0.5f, phase.value, 0f) }
            compose.runOnIdle { guard.recoverAfterCooldown(30_000L) }
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle { assertTrue(phase.value != 0.5f) }
        } finally {
            guard.recoverAfterCooldown(30_000L)
        }
    }

    @Test fun arrivalFadeUsesOneAndAHalfSecondsAndDoesNotReplayWhenTheThemeChanges() {
        compose.mainClock.autoAdvance = false
        var dark by mutableStateOf(false)
        lateinit var opacity: State<Float>
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                opacity = rememberGitHubActivityEntry()
                androidx.compose.material3.Text("The saved result is available.")
            }
        }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { assertTrue(opacity.value > 0f && opacity.value < 1f) }
        compose.mainClock.advanceTimeBy(688)
        compose.runOnIdle { assertTrue("The entrance remains in progress before its 1500 ms deadline", opacity.value in 0.35f..0.85f) }
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle {
            assertEquals(1f, opacity.value, 0f)
            dark = true
        }
        compose.mainClock.advanceTimeBy(16)
        compose.runOnIdle { assertEquals(1f, opacity.value, 0f) }
    }

    @Test fun replacementCrossfadeKeepsItsExitForOneAndAHalfSecondsAndAnnouncesOnlyCurrentText() {
        compose.mainClock.autoAdvance = false
        val previous = "The repository read is recorded."
        val replacement = "The test result is still pending."
        var text by mutableStateOf(previous)
        val rendered = mutableSetOf<String>()
        compose.setContent {
            MaterialTheme {
                GitHubActivityCrossfade(text) { displayed, _ ->
                    DisposableEffect(displayed) {
                        rendered.add(displayed)
                        onDispose { rendered.remove(displayed) }
                    }
                    Text(displayed)
                }
            }
        }
        compose.onNodeWithText(previous).assertExists()
        compose.runOnIdle { text = replacement }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithText(previous).assertDoesNotExist()
        compose.onNodeWithText(replacement).assertExists()
        compose.runOnIdle { assertEquals(setOf(previous, replacement), rendered) }
        compose.mainClock.advanceTimeBy(720)
        compose.runOnIdle { assertEquals("The 500 ms replacement fade has finished", setOf(replacement), rendered) }
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle { assertEquals(setOf(replacement), rendered) }
        compose.onAllNodes(androidx.compose.ui.test.hasText(replacement)).assertCountEquals(1)
    }
}
