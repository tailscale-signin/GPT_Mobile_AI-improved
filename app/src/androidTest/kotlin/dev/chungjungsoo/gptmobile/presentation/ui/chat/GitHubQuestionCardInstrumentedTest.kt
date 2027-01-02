package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubQuestionCardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val answers = mutableListOf<Pair<Int?, String?>>()

    private fun showQuestions(count: Int = 1) {
        val questions = List(count) { index ->
            GitHubChatDecision(
                id = "question-$index",
                chatId = 1,
                sourceMessageId = index + 1,
                profileUid = "test",
                workspace = "test",
                question = "Which branch?",
                context = "",
                options = listOf(GitHubDecisionOption("First"), GitHubDecisionOption("Second")),
                recommended = 0
            )
        }
        compose.setContent {
            MaterialTheme {
                GitHubDecisionQueue(questions) { decision ->
                    GitHubDecisionCard(
                        decision = decision,
                        waiting = true,
                        onAnswer = { option, text -> answers.add(option to text) },
                        onResume = { error("Unexpected resume") },
                        onStop = { error("Unexpected cancellation") },
                        compact = true
                    )
                }
            }
        }
    }

    @Test
    fun selectingRequiresExplicitSend() {
        showQuestions()
        compose.onNodeWithText("1 of 1").assertExists()
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithTag("github_decision_option_1").performClick().assertIsSelected()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.runOnIdle { assertEquals(listOf(1 to null), answers) }
    }

    @Test
    fun customAnswerReplacesSelectionAndSurvivesMinimizeAndNavigation() {
        showQuestions(2)
        compose.onNodeWithTag("github_decision_option_0").performClick()
        compose.onNodeWithTag("github_decision_custom").performScrollTo().performTextInput("My branch")
        compose.onNodeWithText("Later").performClick()
        compose.onNodeWithTag("github_decision_next").performScrollTo().performClick()
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithTag("github_decision_previous").performClick()
        compose.onNodeWithText("Resume question").performClick()
        compose.onNodeWithTag("github_decision_custom").assertTextContains("My branch")
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.runOnIdle { assertEquals(listOf(null to "My branch"), answers) }
    }

    private val report = GitHubChatDecision(
        "report", 1, 7, "profile", "scope", "How should I handle reports without enough evidence to confirm a defect?", "",
        listOf(GitHubDecisionOption("Verified fixes only"), GitHubDecisionOption("Mitigate each report"), GitHubDecisionOption("Close after any action")),
        recommended = 1, persistent = true, runId = "original", expectedHeadSha = "a".repeat(40)
    )

    @Test fun scrollingParentDoesNotCollapseQuestionOptionsOrCustomAnswer() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(300.dp).height(320.dp).verticalScroll(rememberScrollState())) {
                    GitHubDecisionQueue(listOf(report)) { item ->
                        GitHubDecisionCard(item, false, { option, answer -> answers.add(option to answer) }, {}, {}, compact = true)
                    }
                }
            }
        }
        compose.onNodeWithTag("github_decision_question").assertIsDisplayed()
        compose.onNodeWithTag("github_decision_custom").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("github_decision_option_2").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("github_decision_send").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(2 to null), answers) }
    }

    @Test fun collapsedViewportOpensOneDialogWithTheSameDraftAndSelection() {
        val height = mutableStateOf(800.dp)
        compose.setContent {
            MaterialTheme {
                GitHubDecisionDock(listOf(report), null, height.value) { item ->
                    GitHubDecisionCard(item, false, { option, text -> answers.add(option to text) }, {}, {}, compact = true, tint = ReplyTint.Ultra)
                }
            }
        }
        compose.onNodeWithTag("github_decision_question").assertIsDisplayed()
        compose.onNodeWithTag("github_decision_option_1").performScrollTo().performClick()
        compose.runOnIdle { height.value = 120.dp }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.onNodeWithTag("github_decision_dialog").assertIsDisplayed()
        compose.onNodeWithTag("github_decision_option_1").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("github_decision_send").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(1 to null), answers) }
    }

    @Test fun modeCardsRenderDistinctQuestionInkAndBorders() {
        val mode = mutableStateOf(ReplyTint.Pro)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                GitHubDecisionDock(listOf(report), null, 760.dp) { item ->
                    GitHubDecisionCard(item, false, { _, _ -> }, {}, {}, compact = true, tint = mode.value)
                }
            }
        }
        for (tint in listOf(ReplyTint.Pro, ReplyTint.Ultra)) {
            compose.runOnIdle { mode.value = tint }
            val ink = compose.onNodeWithTag("github_decision_question").assertIsDisplayed().captureToImage().toPixelMap()
            val card = compose.onNodeWithTag("github_decision_report").captureToImage().toPixelMap()
            val pro = tint == ReplyTint.Pro
            fun matches(c: Color): Boolean = if (pro) {
                c.blue > .8f && c.green > .55f && c.red < .55f
            } else {
                c.red > .8f && c.blue > .64f && c.green < .65f
            }
            assertTrue("Question ink for $tint", (0 until ink.height).any { y -> (0 until ink.width).any { x -> matches(ink[x, y]) } })
            val edge = (card.width / 5 until 4 * card.width / 5).count { x ->
                (0 until minOf(5, card.height)).any { y ->
                    val color = card[x, y]
                    color.blue > .55f && if (pro) color.green > color.red else color.red > color.green
                }
            }
            assertTrue("Visible mode border for $tint", edge > card.width / 8)
            compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        }
    }

    @Test fun questionColorsStayReadableInBothThemes() {
        for (host in listOf(darkColorScheme(), lightColorScheme())) {
            for (tint in listOf(ReplyTint.Pro, ReplyTint.Ultra)) {
                val colors = host.questionColors(tint)
                for (panel in listOf(colors.surface, colors.primaryContainer)) {
                    val a = colors.onSurface.luminance()
                    val b = panel.luminance()
                    assertTrue("Readable $tint text", (maxOf(a, b) + .05f) / (minOf(a, b) + .05f) >= 4.5f)
                }
                assertEquals(colors.onSurface, colors.primary)
                assertEquals(colors.primary, colors.onSurfaceVariant)
                assertEquals(colors.primary, colors.onPrimaryContainer)
            }
        }
    }

    @Test fun compactReviewKeepsBothActionsVisibleWhileScrollingChoices() {
        val question = ChatClarification("Which details?", listOf(ClarificationOption("CPU"), ClarificationOption("GPU"), ClarificationOption("Battery")), multiple = true, choiceCount = 1..2)
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(
                    prompt = question,
                    maxHeight = 166.dp,
                    onSend = { indices, detail -> answers.add(indices.single() to detail) },
                    onDismiss = { error("Unexpected dismissal") },
                    onSendOriginal = { error("Unexpected original") },
                    reviewPlan = true,
                    tint = ReplyTint.Pro
                )
            }
        }
        compose.onNodeWithText("Keep original").assertIsDisplayed()
        compose.onNodeWithTag("clarification_send").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_2").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("clarification_send").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(2 to ""), answers) }
    }

    @Test fun restoredCardWakesOnlyTheOriginalTaskOnce() {
        val cache = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = java.io.File(cache, "question-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        try {
            val store = GitHubChatDecisions(GitHubRepositoryStateStore(dir))
            runBlocking {
                GitHubChatDecisions(GitHubRepositoryStateStore(dir)).request(report, waitForAnswer = false)
                store.load()
            }
            compose.setContent {
                MaterialTheme {
                    val waiting = store.decisions.collectAsState().value.filter { it.requiresAnswer }
                    GitHubDecisionDock(waiting, null, 760.dp) { item ->
                        GitHubDecisionCard(item, false, { option, text -> answers.add(option to text) }, {}, {}, compact = true)
                    }
                }
            }
            compose.onNodeWithTag("github_decision_question").assertIsDisplayed()
            compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
            compose.onNodeWithTag("github_decision_option_0").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("github_decision_send").assertIsDisplayed().performClick()
            val answer = compose.runOnIdle { answers.single() }
            runBlocking {
                assertTrue(store.respond(report.id, 1, "scope", answer.first, answer.second).accepted)
                assertTrue(!store.respond(report.id, 1, "scope", 1).accepted)
                val restored = GitHubChatDecisions(GitHubRepositoryStateStore(dir))
                restored.load()
                val saved = restored.decisions.value.single { it.awaitingDelivery }
                assertEquals("original", saved.runId)
                assertEquals(7, saved.sourceMessageId)
                assertEquals("Verified fixes only", saved.answer)
                val queue = GitHubDecisionResumeQueue()
                val valid = setOf(saved.id)
                queue.restore(valid)
                assertEquals(null, queue.next(valid, busy = true))
                assertEquals(saved.id, queue.next(valid, busy = false))
                queue.restore(valid)
                assertEquals(null, queue.next(valid, busy = false))
                restored.delivered(saved.id)
                assertTrue(restored.decisions.value.none { it.awaitingDelivery || it.requiresAnswer })
            }
            compose.onNodeWithTag("github_decision_queue").assertDoesNotExist()
            compose.onNodeWithTag("github_decision_send").assertDoesNotExist()
        } finally {
            dir.deleteRecursively()
        }
    }
}
