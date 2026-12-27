package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls

/** Exercise the same per-turn routing as ChatScreen, without injecting a feed or elapsed time. */
@OptIn(ExperimentalTestApi::class)
internal class ChatModeReplyScenarios(private val compose: ComposeContentTestRule) {
    private val firstFinding = "Two sources agree on the value. Device confirmation is still pending."
    private val secondFinding = "The test reached the server. Both requests returned a valid response."
    private val first = reply(2, "Alpha", "The backup is stored locally. It is available offline.", firstFinding)
    private val second = reply(3, "Beta", "The archive includes settings. Recovery is automatic.", secondFinding)
    private val firstRun = completed(first, 100, 108)
    private val secondRun = completed(second, 103, 120)
    private var selected by mutableIntStateOf(0)
    private var messages by mutableStateOf(emptyList<MessageV2>())
    private var runs by mutableStateOf(emptyList<AgentRun>())
    private var events by mutableStateOf(emptyList<ToolEvent>())

    fun singleReplyUsesItsRunAndTimeline() {
        messages = listOf(first.copy(content = "", timeline = first.timeline.take(1)))
        runs = listOf(firstRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        show(listOf("Alpha"))
        compose.onNodeWithText("Thinking").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("preview_task_summary").assertTextEquals(firstFinding)
        compose.onNodeWithTag("inference_origin").assertDoesNotExist()
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()

        compose.runOnIdle {
            messages = listOf(first)
            runs = listOf(firstRun)
        }
        checkAnswerAndHistory(first.content, firstFinding, "Worked for 8s")
    }

    fun standaloneGitHubUsesWorkspaceStepNotices() = checkGitHubSteps(embedded = false)

    fun embeddedGitHubRetainsWorkspaceStepNotices() = checkGitHubSteps(embedded = true)

    private fun checkGitHubSteps(embedded: Boolean) {
        val github = GitHubConversationContext("connection", "example", "repo", "main", "a".repeat(40), "Alpha")
        val checks = listOf("Checks: 1 / 9", "Checks: 3 / 9").map {
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, it, progressCheckpoint = true)
        }
        messages = listOf(first.copy(content = "", timeline = checks))
        runs = listOf(firstRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        show(listOf("Alpha"), tools = ChatMcpToolConfig(github = github), embedded = embedded)
        compose.onNodeWithTag("inference_origin").assertDoesNotExist()
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        // The collapsed task shows the current phase. The timeline contains the measured steps.
        compose.onNodeWithTag("preview_chevron", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_task_row").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Checks: 3 / 9").assertIsDisplayed()
        compose.onNodeWithText("Checks: 1 / 9").assertDoesNotExist()
    }

    fun privateReplyMasksCredentialsInLiveAndSavedSummaries() {
        val finding = "The request used Bearer example-token-value for access. The server accepted it yesterday."
        val masked = "The request used Bearer [redacted] for access. The server accepted it yesterday."
        val reply = reply(first.id, "Alpha", first.content, finding)
        messages = listOf(reply.copy(content = "", timeline = reply.timeline.take(1)))
        runs = listOf(firstRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        show(listOf("Alpha"), privateChat = true)
        compose.onNodeWithTag("preview_task_summary").assertTextEquals(masked)
        compose.onNodeWithText("example-token-value", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            messages = listOf(reply)
            runs = listOf(firstRun)
        }
        checkAnswerAndHistory(reply.content, masked, "Worked for 8s")
        compose.onNodeWithText("example-token-value", substring = true).assertDoesNotExist()
    }

    fun researchKeepsToolOutputOutOfTheReplyAndPreview() {
        val search = ToolEvent(
            eventId = "article-1",
            runId = firstRun.runId,
            sequence = 1,
            callId = "call-1",
            connectionUidSnapshot = null,
            connectionNameSnapshot = null,
            toolName = "research_examine_article",
            modelToolName = "research_examine_article",
            arguments = "{}",
            result = "PRIVATE TOOL RESULT",
            resultType = "TEXT",
            status = ToolEventStatus.RUNNING
        )
        val marker = AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 1)
        messages = listOf(first.copy(content = "", timeline = listOf(marker)))
        events = listOf(search)
        runs = listOf(firstRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        val research = MultiSearchResearchSelection(researchToggle = true, depth = 2)
        show(listOf("Alpha"), tools = ChatMcpToolConfig(research = research))
        compose.onNodeWithText("Reading an article").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("PRIVATE TOOL RESULT", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            events = listOf(search.copy(status = ToolEventStatus.COMPLETED, completedAt = 106))
            messages = listOf(first.copy(timeline = listOf(marker) + first.timeline))
            runs = listOf(firstRun)
        }
        checkAnswerAndHistory(first.content, firstFinding, "Worked for 8s")
        compose.onNodeWithText("PRIVATE TOOL RESULT", substring = true).assertDoesNotExist()
    }

    fun savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply() {
        val waiting = firstRun.copy(status = AgentRunStatus.WAITING_PROVIDER_LIMIT, completedAt = null)
        val deadline = ProviderWaitDeadline(waiting.runId, waiting.ownershipFence, 120, kind = ProviderWaitKind.GATEWAY_CAPABILITY)
        messages = listOf(first.copy(content = "", timeline = first.timeline.take(1)))
        runs = listOf(waiting)
        show(listOf("Alpha"), deadline = deadline)
        compose.onNodeWithText("Reconnecting to Gateway", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.runOnIdle {
            messages = listOf(first)
            runs = listOf(firstRun)
        }
        compose.onNodeWithText("Reconnecting to Gateway", substring = true).assertDoesNotExist()
        checkAnswerAndHistory(first.content, firstFinding, "Worked for 8s")
    }

    fun voiceTranscriptSeparatesPlaybackFromTiming() {
        messages = listOf(first)
        runs = listOf(firstRun)
        var read = false
        val voice = VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> read = true }, {}, {})
        show(listOf("Alpha"), voice = voice)
        compose.onNodeWithTag("voice_response_speaker_2").performScrollTo().performClick()
        compose.runOnIdle { check(read) }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("voice_spoken_answer").performScrollTo().performTouchInput { click() }
        compose.onNodeWithText("Worked for 8s").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performScrollTo().performClick()
        compose.onNodeWithText(firstFinding).performScrollTo().performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
    }

    fun multiChatUsesTheSelectedProfileRunAndTimeline() {
        messages = listOf(first, second)
        runs = listOf(firstRun, secondRun)
        show(listOf("Alpha", "Beta"))
        tapAnswer(first.content)
        compose.onNodeWithText("Worked for 8s").performScrollTo().assertIsDisplayed()

        compose.runOnIdle { selected = 1 }
        checkAnswerAndHistory(second.content, secondFinding, "Worked for 17s")
        compose.onNodeWithText(firstFinding).assertDoesNotExist()
    }

    fun combinedReplyUsesWorkersAndSynthesis() {
        messages = listOf(first, second.copy(content = "", timeline = emptyList()))
        runs = listOf(firstRun, secondRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        show(listOf("Alpha", "Beta"), combined = true)
        compose.onNodeWithTag("preview_task_summary").performScrollTo().assertTextEquals(first.content)
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val elapsed = compose.onNodeWithTag("response_elapsed")
        elapsed.assertDoesNotExist()
        compose.onNodeWithTag("preview_task_summary").performScrollTo().performTouchInput { click() }
        elapsed.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("preview_task_summary").performScrollTo().performTouchInput { click() }
        elapsed.assertDoesNotExist()

        val synthesis = MessageV2(
            id = 4,
            chatId = 1,
            linkedMessageId = 1,
            platformType = "Alpha",
            currentRunId = "combined-synthesis:merge",
            content = "You can restore the complete backup without a connection.",
            combinedSources = listOf(first, second).map { reply ->
                val uid = requireNotNull(reply.platformType)
                CombinedModelResponse(uid, uid, content = reply.content, attemptId = reply.currentRunId)
            }
        )
        val mergeRun = completed(synthesis, 120, 125)
        compose.runOnIdle {
            messages = listOf(first, second, synthesis.copy(content = ""))
            runs = listOf(firstRun, secondRun, mergeRun.copy(status = AgentRunStatus.RUNNING, completedAt = null))
        }
        compose.onNodeWithText("Combining the replies").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(2)
        compose.runOnIdle {
            messages = listOf(first, second, synthesis)
            runs = listOf(firstRun, secondRun, mergeRun)
        }
        // The merge itself took five seconds. The whole turn began with Alpha.
        checkAnswerAndHistory(synthesis.content, first.content, "Worked for 25s")
        compose.onNodeWithText(second.content).performScrollTo().assertIsDisplayed()
    }

    private fun tapAnswer(text: String) {
        // The real Markdown renderer prepares the visible answer on a background dispatcher.
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().performTouchInput { click() }
    }

    private fun checkAnswerAndHistory(answer: String, summary: String, duration: String) {
        val elapsed = compose.onNodeWithTag("response_elapsed")
        elapsed.assertDoesNotExist()
        tapAnswer(answer)
        elapsed.assertTextEquals(duration).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performScrollTo().performClick()
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertDoesNotExist()
        val paragraph = compose.onNodeWithText(summary)
        paragraph.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        elapsed.assertDoesNotExist()
        paragraph.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        elapsed.assertTextEquals(duration).performScrollTo().assertIsDisplayed()
        tapAnswer(answer)
        elapsed.assertDoesNotExist()
    }

    private fun reply(id: Int, profile: String, answer: String, finding: String) = MessageV2(
        id = id,
        chatId = 1,
        linkedMessageId = 1,
        platformType = profile,
        currentRunId = "run-$id",
        content = answer,
        timeline = listOf(
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, finding, progressCheckpoint = true, statusSummary = true, modelAuthored = true),
            AssistantTimelineItem(AssistantTimelineItemType.TEXT, answer)
        )
    )

    private fun completed(reply: MessageV2, start: Long, end: Long) = AgentRun(
        requireNotNull(reply.currentRunId), reply.chatId, reply.linkedMessageId, reply.id,
        requireNotNull(reply.platformType), "provider", "model", AgentRunStatus.COMPLETED,
        createdAt = start - 1, startedAt = start, completedAt = end
    )

    private fun show(
        profiles: List<String>,
        combined: Boolean = false,
        tools: ChatMcpToolConfig = ChatMcpToolConfig(),
        embedded: Boolean = false,
        privateChat: Boolean = false,
        deadline: ProviderWaitDeadline? = null,
        voice: VoiceMessageControls? = null
    ) {
        val lookup = profiles.associateWith { PlatformV2(uid = it, name = it, enabled = true, model = "model") }
        val question = MessageV2(id = 1, chatId = 1, platformType = null, content = "How does recovery work?")
        val settings = AppFeatureSettings(responseAnimation = false, researchFeature = ResearchFeatureSettings(articleCards = false))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalReadingMotionEnabled provides false,
                    LocalPrivateChat provides privateChat,
                    LocalChatProgressInHeader provides embedded,
                    LocalUniversalProgressInHeader provides false,
                    LocalVoiceMessageControls provides voice
                ) {
                    val busy = runs.any { it.status == AgentRunStatus.RUNNING }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ChatMessagePair(
                            replyRevision = 0, replyVisible = true, onAnswerDisplayed = {}, currentResearchTools = { tools },
                            messageIndex = 0, message = question, assistantMessages = messages, agentRunsById = runs.associateBy { it.runId },
                            activeAgentRuns = emptyMap(), runNoticesById = emptyMap(), providerWaitDeadlines = deadline?.let { mapOf(it.runId to it) }.orEmpty(),
                            toolEventsByRun = events.groupBy { it.runId },
                            platformIndexState = selected,
                            loadingStates = profiles.map { uid ->
                                if (runs.any { it.profileUid == uid && it.status == AgentRunStatus.RUNNING }) ChatViewModel.LoadingState.Loading else ChatViewModel.LoadingState.Idle
                            },
                            enabledPlatformsInChat = profiles, enabledPlatformLookup = lookup, disabledPlatformUids = emptySet(), activePlatformUids = profiles.toSet(),
                            canUseChat = true, isIdle = !busy, isActiveMessage = busy, maximumUserChatBubbleWidth = 400.dp, maximumOpponentChatBubbleWidth = 440.dp,
                            combinedMode = combined, smartSuggestionsEnabled = false, debugSettings = settings,
                            onEditQuestion = {}, onEditAssistant = { _, _ -> }, onCopyText = {}, onPlatformClick = { _, next -> selected = next },
                            onPlatformLongPress = {}, onSelectText = {}, onRetry = { _, _ -> }, onFavoriteClick = { _, _ -> },
                            onFavoriteLongPress = {}, onShowPreviousRevision = { _, _ -> }, onShowNextRevision = { _, _ -> },
                            loadCombinedBlocks = { _, _, _ -> error("All test replies are inline") },
                            resolveCombinedMessage = { it }
                        )
                    }
                }
            }
        }
    }
}
