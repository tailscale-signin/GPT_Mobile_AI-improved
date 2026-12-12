package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressArchitecture
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressBenchmark
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressCategory
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressCi
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressCommit
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressHistory
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPullRequest
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressReceipt
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressRequirement
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressScenario
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryProgressSnapshot
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressWorkflow
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises the production dashboard, its source callbacks and its responsive layout. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w600dp-h4200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GitHubProgressDashboardRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactDashboardKeepsMetricsReadableAndSourceLinksPinned() {
        val history = fixtureHistory()
        val opened = mutableListOf<String>()
        var refreshes = 0
        render({ history }, open = { opened += it }, refresh = { refreshes++ })

        compose.onNodeWithText("86.75%", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Requirements linked to evidence", useUnmergedTree = true).performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Requirements linked to evidence", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty())
        assertTrue(layouts.none { it.hasVisualOverflow })
        compose.onNodeWithText("Architecture ledger · bbbbbbbb").performScrollTo().performClick()
        compose.onNodeWithText("Performance evidence").performScrollTo().performClick()
        compose.onNodeWithText("Cold indexing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("232.57 seconds").assertIsDisplayed()
        compose.onNodeWithText("Open performance receipt").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Refresh progress report").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(
                listOf(
                    "https://github.com/example/app/blob/$head/docs/architecture/gateway-20-intelligence-10.json",
                    "https://github.com/example/app/blob/$head/docs/qualification/index.json"
                ),
                opened
            )
        }
    }

    @Test fun qualificationAndCiRemainSeparateAndSelectionResetsDisclosures() {
        var selectedScope by mutableStateOf("connection:example/app:feature/status")
        var history by mutableStateOf(fixtureHistory())
        render({ history }, scope = { selectedScope })
        compose.onNodeWithText("Overall completion scorecard").performScrollTo().performClick()
        compose.onNodeWithText("CI inventory is incomplete; no complete percentage is calculated.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mandatory qualification scenarios").performScrollTo().performClick()
        compose.onNodeWithText("Android process termination").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Outstanding").assertExists()
        compose.onNodeWithText("Recorded pass").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            selectedScope = "connection:example/other:main"
            history = GitHubProgressHistory().record(GitHubRepositoryProgressSnapshot("example/other", "main", "c".repeat(40), now))
        }
        compose.onNodeWithText("Android process termination").assertDoesNotExist()
        compose.onNodeWithText("Recorded pass").assertDoesNotExist()
        compose.onNodeWithText("example/other").performScrollTo().assertIsDisplayed()
    }

    @Test fun absentLedgersAndEmptyCiDoNotRenderInventedCompletionBars() {
        val history = GitHubProgressHistory().record(GitHubRepositoryProgressSnapshot("example/empty", "main", head, now))
        render({ history })
        compose.onNodeWithText("Overall completion scorecard").performScrollTo().performClick()
        compose.onNodeWithText("Release publication").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Not verified").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
        compose.onNodeWithTag("github_progress_dashboard").assertExists()
    }

    private fun render(history: () -> GitHubProgressHistory, scope: () -> String = { "connection:example/app:feature/status" }, open: (String) -> Unit = {}, refresh: () -> Unit = {}) {
        compose.setContent {
            GPTMobileTheme(themeMode = ThemeMode.DARK) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Surface(Modifier.width(320.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                            GitHubProgressDashboard(
                                history(),
                                refreshing = false,
                                error = null,
                                scopeKey = scope(),
                                onRefresh = refresh,
                                open = open,
                                sourceUrl = { path, revision -> "https://github.com/example/app/blob/$revision/$path" },
                                compareUrl = { from, to -> "https://github.com/example/app/compare/$from...$to" },
                                now = now
                            )
                        }
                    }
                }
            }
        }
    }

    private fun fixtureHistory(): GitHubProgressHistory {
        val firstHead = "a".repeat(40)
        val first = GitHubRepositoryProgressSnapshot(
            repository = "example/app",
            ref = "feature/status",
            headSha = firstHead,
            checkedAt = now - 60_000,
            pullRequest = GitHubProgressPullRequest(42, "Improve repository progress", "https://github.com/example/app/pull/42", "open", firstHead, "feature/status", "example/app", draft = true, mergeable = true, merged = false, commits = 20, changedFiles = 40),
            architecture = architecture.copy(identified = 343, partial = 57, hostEvidenceCount = 870, sourceBoundRecords = 870, receiptRecords = 830, requirements = listOf(GitHubProgressRequirement("A01", "Durable progress", "PARTIAL")))
        )
        val latest = first.copy(
            headSha = head,
            checkedAt = now,
            elapsedMs = 36_000,
            pullRequest = first.pullRequest!!.copy(headSha = head, commits = 25, changedFiles = 82),
            architecture = architecture,
            ci = GitHubProgressCi(head, false, listOf(GitHubProgressWorkflow("1", "build", "Android APK build", "success", "https://github.com/example/app/actions/runs/1", 1, head, "pull_request", "feature/status")), reportedRunTotal = 2, loadedRunCount = 1),
            commits = listOf(GitHubProgressCommit(head, "Add progress reporting", "https://github.com/example/app/commit/$head")),
            benchmarks = listOf(GitHubProgressBenchmark("Repository indexing", "docs/qualification/index.json", firstHead, "Linux host", "Recorded indexing measurement", "PASSED", listOf(dev.chungjungsoo.gptmobile.data.github.GitHubProgressMetric("Cold indexing", "232.57", "seconds")), limitations = listOf("Some files remain partially indexed.")))
        )
        return GitHubProgressHistory().record(first).record(latest).also { assertFalse(it.advancedRequirements().isEmpty()) }
    }

    private val architecture = GitHubProgressArchitecture(
        generation = "Gateway 20.0 / Intelligence Engine 10.0",
        baselineSha = "d".repeat(40),
        total = 400,
        identified = 347,
        partial = 53,
        missing = 0,
        components = 181,
        hostEvidenceCount = 907,
        sourceBoundRecords = 907,
        receiptRecords = 861,
        evidenceLinked = 282,
        categories = listOf(GitHubProgressCategory("A", "Intelligent task planning", 10, 9, 1, 0), GitHubProgressCategory("B", "Tool registry", 10, 10, 0, 0)),
        requirements = listOf(GitHubProgressRequirement("A01", "Durable progress", "IMPLEMENTATION_IDENTIFIED", evidenceCount = 4)),
        scenarios = listOf(GitHubProgressScenario("Android process termination", "NOT_RUN", emptyList()), GitHubProgressScenario("Large repository indexing", "PASSED", emptyList(), GitHubProgressReceipt("docs/qualification/index.json", "a".repeat(40), "e".repeat(64), "Linux host")))
    )

    private val head = "b".repeat(40)
    private val now = 100_000L
}
