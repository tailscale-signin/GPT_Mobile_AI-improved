package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownPaging
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceAnswerPresentation
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@OptIn(ExperimentalTestApi::class)
class AnswerChartRenderRouteTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    private fun chart(title: String, first: Int) = """
        Results for PR #12 [S1].

        ```json
        {"type":"bar","title":"$title","labels":["PR #12","Baseline"],

        "values":[$first,23]}
        ```
    """.trimIndent()

    private val body = chart("Run comparison", 42)
    private val question = MessageV2(id = 1, chatId = 8, platformType = null, content = "Compare results")
    private val reply = MessageV2(id = 2, chatId = 8, linkedMessageId = 1, platformType = "a", currentRunId = "run-a", ownershipFence = 7, content = body)

    @Test fun privateChartUsesLocalSettingsAndTheNativeVersionTwoBarRenderer() {
        val payload = """{"version":2,"type":"bar","title":"Run comparison","columns":["Item","Value"],"rows":[["PR #12",42],["Baseline",23]]}"""
        show {
            CompositionLocalProvider(LocalPrivateChat provides true) {
                Answer("private", "```gptmobile-visual\n$payload\n```")
            }
        }
        verifyViews()
    }

    @Test fun temporaryChartStillExposesAllThreeViews() {
        show {
            CompositionLocalProvider(LocalEphemeralCharts provides true) {
                Answer("temporary", body)
            }
        }
        verifyViews()
    }

    @Test fun singleStreamingReplyBecomesInteractiveOnlyAfterItsFenceCloses() {
        val partial = reply.copy(content = body.removeSuffix("```"))
        val stored = groupPersistedMessages(listOf(question, partial), listOf("a"), question.chatId)
        val overlay = ConversationLiveOverlay()
        var visible by mutableStateOf(partial)
        show { Answer(visible.id, visible.effectiveContent(), loading = visible == partial) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Preparing visual…", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chart_view_overview").assertDoesNotExist()
        compose.onNodeWithText("\"values\"", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { visible = overlay.project(stored, mapOf(reply.id to reply)).assistantMessages.single().single() }
        verifyViews()
    }

    @Test fun multiProfileSelectionUsesTheChosenReplyAndStartsItsOwnChartInOverview() {
        val second = reply.copy(id = 3, platformType = "b", currentRunId = "run-b", content = chart("Second result", 30))
        val profiles = listOf("a", "b")
        val grouped = groupPersistedMessages(listOf(question, second, reply), profiles, question.chatId)
        val replies = ConversationTurnIndex().replies(grouped, question.id)
        var selected by mutableStateOf("a")
        show {
            ChatProfileDock(profiles, mapOf("a" to "Alpha", "b" to "Beta"), selected, emptySet(), emptySet(), false, false, { selected = requireNotNull(it) }, null)
            val current = replies.single { it.platformType == selected }
            Answer(current.id, current.effectiveContent())
        }
        verifyViews()
        selectTab("spotlight")
        compose.onNodeWithTag("dock_profile_b").performClick().assertIsSelected()
        verifyViews(title = "Second result", first = 30)
        compose.onNodeWithText("Run comparison").assertDoesNotExist()
    }

    @Test fun voiceTranscriptExposesTheInteractiveChartThroughRichDetails() {
        val text = "Results are ready.\n<details>\n$body\n</details>"
        val rich = VoiceSpeechText.richDetails(text)
        val controls = VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, {})
        show {
            CompositionLocalProvider(LocalVoiceMessageControls provides controls) {
                VoiceAnswerPresentation(text, rich, "voice", false, emptyList()) {
                    // Voice details use the rich fallback instead of the spoken timeline.
                    Answer("voice", rich, timeline = emptyList())
                }
            }
        }
        compose.onNodeWithTag("chart_view_overview").assertDoesNotExist()
        compose.onNodeWithTag("voice_answer_details_toggle").performClick()
        verifyViews()
        compose.onNodeWithTag("voice_answer_details_toggle").performClick()
        compose.onNodeWithTag("chart_view_overview").assertDoesNotExist()
    }

    @Test fun gatewayMessagePartsRenderOneChartInThePagedTranscript() {
        val text = runBlocking { assembleGatewayAnswer(body + "\n\n" + "Additional evidence. ".repeat(210)) }
        show { Answer("gateway", text) }
        verifyViews()
        compose.onNodeWithTag("inline_assistant_document").assertExists()
    }

    @Test fun restoredCombinedDocumentRendersOneChartAcrossTwoSavedPages() {
        val blocks = CombinedMarkdownPaging.frames(body, pageCharacters = body.indexOf("\"values\"")).mapIndexed { index, frame ->
            val text = body.substring(frame.start, frame.end)
            CombinedDocumentBlock(index, frame.start, text, researchHash(text), emptyList(), frame.openingFence, frame.closingFence, frame.tableHeader)
        }.toList()
        assertEquals(2, blocks.size)
        assertTrue(blocks.first().closingFence.isNotEmpty() && blocks.last().openingFence.isNotEmpty())
        val manifest = CombinedManifestReference("manifest", "run", "revision", body.length, blocks.size, researchHash(body))
        show { Answer("combined", "Archived answer", manifest = manifest, blocks = blocks) }
        verifyViews()
    }

    @Test fun researchPassagesRetainTheChartAfterParagraphSplitting() {
        show { Answer("research", body, research = true) }
        // Wait for the split paragraphs, as the temporary full answer can also show a chart.
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Chart passage").fetchSemanticsNodes().isNotEmpty() }
        verifyViews()
    }

    @Test fun gitHubReferencesDoNotTurnTheChartIntoCode() {
        val references = GitHubAssistantReferenceContext("owner", "project", "https://github.com")
        show {
            CompositionLocalProvider(LocalGitHubAssistantReferences provides references) {
                Answer("github", body)
            }
        }
        verifyViews()
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { content() }
            }
        }
    }

    @Composable
    private fun Answer(
        identity: Any,
        text: String,
        timeline: List<AssistantTimelineItem> = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, text)),
        loading: Boolean = false,
        research: Boolean = false,
        manifest: CombinedManifestReference? = null,
        blocks: List<CombinedDocumentBlock> = emptyList()
    ) {
        AssistantChronologicalContent(
            timeline = timeline,
            toolEvents = emptyList(),
            fallbackText = text,
            fallbackThoughts = "",
            contentIdentity = identity,
            isLoading = loading,
            animateResponse = false,
            debugMode = false,
            debugSettings = AppFeatureSettings(researchFeature = ResearchFeatureSettings(articleCards = research)),
            showReasoning = false,
            expanded = false,
            onExpandedChange = {},
            splitForPassageIndicators = research,
            passageIndicators = { if ("```json" in it) Text("Chart passage") },
            combinedManifest = manifest,
            loadCombinedBlocks = { _, start, count -> blocks.drop(start).take(count) }
        )
    }

    private fun selectTab(name: String) {
        compose.onNodeWithTag("chart_view_$name").performScrollTo().performClick().assertIsSelected()
    }

    private fun choosePalette(name: String) {
        compose.onNodeWithTag("chart_palette").performScrollTo().performClick()
        compose.onNodeWithTag("chart_palette_" + name.lowercase()).performScrollTo().performClick()
        compose.onNodeWithTag("chart_palette").assertTextContains(name)
    }

    private fun verifyViews(title: String = "Run comparison", first: Int = 42) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(title, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodesWithTag("chart_view_overview").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("chart_row_0").assertTextContains("PR #12").assertTextContains(first.toString())
        compose.onNodeWithText("\"values\"", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_palette").assertTextContains("Spectrum")
        choosePalette("Aurora")
        selectTab("spotlight")
        compose.onNodeWithTag("chart_palette").assertTextContains("Aurora")
        compose.onNodeWithTag("chart_view_overview").assertIsNotSelected()
        compose.onNodeWithText(first.toString()).assertExists()
        choosePalette("Sunset")
        selectTab("head_to_head")
        compose.onNodeWithTag("chart_palette").assertTextContains("Sunset")
        choosePalette("Spectrum")
        compose.onNodeWithContentDescription("Absolute difference ${first - 23}").assertExists()
        selectTab("overview")
        compose.onNodeWithTag("chart_row_0").assertIsSelected()
    }
}
