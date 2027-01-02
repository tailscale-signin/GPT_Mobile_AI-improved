package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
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
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import kotlin.math.abs

/** Exercise the same per-turn routing as ChatScreen, without injecting a feed or elapsed time. */
@OptIn(ExperimentalTestApi::class)
internal class ChatModeReplyScenarios(private val compose: ComposeContentTestRule) {
    private val question = MessageV2(id = 1, chatId = 1, platformType = null, content = "How does recovery work?")
    private val firstFinding = "Two sources agree on the value. Device confirmation is still pending."
    private val secondFinding = "The test reached the server. Both requests returned a valid response."
    private val first = reply(2, "Alpha", "The backup is stored locally. It is available offline.", firstFinding)
    private val second = reply(3, "Beta", "The archive includes settings. Recovery is automatic.", secondFinding)
    private val synthesis = MessageV2(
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
        compose.onNodeWithTag("preview_task_summary").performScrollTo().singleTap()
        elapsed.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("preview_task_summary").performScrollTo().singleTap()
        elapsed.assertDoesNotExist()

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

    private inner class Route(
        val name: String,
        val row: List<MessageV2> = listOf(first),
        val combined: Boolean = false,
        val tools: ChatMcpToolConfig = ChatMcpToolConfig(),
        val embedded: Boolean = false,
        val privateChat: Boolean = false,
        val deadline: ProviderWaitDeadline? = null,
        val voice: VoiceMessageControls? = null
    ) {
        val answer = row.last()
        val profiles = row.mapNotNull { it.platformType }.distinct()
        val completedRuns = row.map { completed(it, 100, 108) }
    }

    private fun replyRoutes(): List<Route> {
        val github = ChatMcpToolConfig(github = GitHubConversationContext("connection", "example", "repo", "main", "a".repeat(40), "Alpha"))
        val research = ChatMcpToolConfig(research = MultiSearchResearchSelection(researchToggle = true, depth = 2))
        val gateway = ProviderWaitDeadline(firstRun.runId, firstRun.ownershipFence, 120, kind = ProviderWaitKind.GATEWAY_CAPABILITY)
        val voice = VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, {})
        return listOf(
            Route("Single"),
            Route("GitHub", tools = github),
            Route("Embedded GitHub", tools = github, embedded = true),
            Route("Private", privateChat = true),
            Route("Research", tools = research),
            Route("Gateway", deadline = gateway),
            Route("Voice", voice = voice),
            Route("Multi", listOf(first, second)),
            Route("Combined", listOf(first, second, synthesis), combined = true)
        )
    }

    fun quietStarsAcrossThemeAndModeMatrix() {
        val themes = NexusPalettes.profiles
        val routes = replyRoutes()
        check(themes.distinctBy { it.id }.size == 19 && routes.distinctBy { it.name }.size == 9)
        var theme by mutableStateOf(themes.first())
        val temporary = Route("Temporary")
        lateinit var pageScroll: ScrollState
        var current by mutableStateOf<Route?>(null)
        var source by mutableStateOf<String?>(null)
        val settings = AppFeatureSettings(messageTimestamps = false, researchFeature = ResearchFeatureSettings(articleCards = false))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val route = current ?: return@setContent
            key(route.name) {
                val scheme = resolveThemeColorScheme(DynamicTheme.OFF, theme.mode == ThemeMode.DARK, null, theme.palette)
                MaterialTheme(colorScheme = scheme) {
                    CompositionLocalProvider(
                        LocalReadingComfort provides ReadingComfortSettings(alwaysShowActions = true),
                        LocalReadingMotionEnabled provides true,
                        LocalPrivateChat provides route.privateChat,
                        LocalChatProgressInHeader provides route.embedded,
                        LocalUniversalProgressInHeader provides false,
                        LocalVoiceMessageControls provides route.voice
                    ) {
                        pageScroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().background(scheme.background).verticalScroll(pageScroll)) {
                            Reply(
                                route.profiles,
                                route.combined,
                                route.tools,
                                route.deadline,
                                settings,
                                selectedCombinedProfileUid = source,
                                onFavoriteClick = if (route == temporary) null else ::toggleFavorite
                            )
                        }
                    }
                }
            }
        }
        val stars = compose.onNodeWithTag("quiet_stars", useUnmergedTree = true)
        val add = compose.onNodeWithContentDescription("Favorite")
        val remove = compose.onNodeWithContentDescription("Remove from favorites")
        for (route in routes + temporary) {
            compose.runOnIdle {
                current = route
                theme = themes.first()
                source = null
                selected = if (route.combined) 0 else route.row.lastIndex
                // Even a stale favorite flag must not decorate an unsavable temporary reply.
                messages = route.row.dropLast(1) + route.answer.copy(isFavorite = true)
                runs = route.completedRuns
            }
            awaitAnswer(route.answer)
            compose.mainClock.advanceTimeBy(1_600)
            if (route == temporary) {
                add.assertDoesNotExist()
                remove.assertDoesNotExist()
                stars.assertDoesNotExist()
                continue
            }
            // On a small screen with large type the toolbar starts below the viewport. Only the page can scroll to it.
            compose.runOnIdle { pageScroll.dispatchRawDelta(pageScroll.maxValue.toFloat()) }
            compose.mainClock.advanceTimeByFrame()
            val answer = compose.onNodeWithText(route.answer.content, useUnmergedTree = true)
            val control = favoriteControl("Remove from favorites")
            val bounds = answer.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            // Keep the same saved answer mounted. A new palette must repaint the
            // visible stars without moving the answer or losing its action.
            val savedInk = themes.map { profile ->
                compose.runOnUiThread { theme = profile }
                compose.mainClock.advanceTimeBy(64)
                control.assertIsDisplayed()
                check(answer.fetchSemanticsNode().boundsInRoot == bounds) { "${route.name} moved on ${profile.name}" }
                stars.gutterInk(route.name, profile)
            }.last()

            // The first composition and the first animation frame follow the tap.
            // Bracket the 1,500 ms boundary and sample the dim part in both directions.
            favoriteControl("Remove from favorites", openOverflow = true).performClick()
            compose.mainClock.advanceTimeBy(1_152)
            check(stars.gutterInk(route.name, theme) in 1 until savedInk) { "${route.name} did not fade out" }
            compose.mainClock.advanceTimeBy(320)
            stars.assertIsDisplayed()
            compose.mainClock.advanceTimeBy(96)
            stars.assertDoesNotExist()
            check(answer.fetchSemanticsNode().boundsInRoot == bounds) { "${route.name} moved when unfavorited" }
            favoriteControl("Favorite", openOverflow = true).performClick()
            compose.mainClock.advanceTimeBy(384)
            val appearingInk = stars.gutterInk(route.name, theme)
            compose.mainClock.advanceTimeBy(1_184)
            check(appearingInk in 1 until stars.gutterInk(route.name, theme)) { "${route.name} did not fade in" }
            check(answer.fetchSemanticsNode().boundsInRoot == bounds) { "${route.name} moved when favorited" }
            compose.runOnIdle {
                check(messages.single { it.isFavorite }.id == route.answer.id) { route.name }
            }
            if (route.combined) {
                // Alpha's original reply was replaced by the synthesis. Its projected
                // source inherits the saved flag, but has no independent favorite action.
                compose.runOnIdle {
                    messages = messages.filterNot { it.id == first.id }
                    source = first.platformType
                }
                awaitAnswer(first)
                stars.assertDoesNotExist()
                remove.assertDoesNotExist()
                add.assertDoesNotExist()
                compose.runOnIdle { source = second.platformType }
                awaitAnswer(second)
                // At large font sizes the saved-reply panel pushes the toolbar below the
                // viewport. Its own horizontal scroller cannot move the page vertically.
                compose.runOnIdle { pageScroll.dispatchRawDelta(pageScroll.maxValue.toFloat()) }
                compose.mainClock.advanceTimeByFrame()
                compose.onNodeWithText(second.content, useUnmergedTree = true).assertIsDisplayed()
                stars.assertDoesNotExist()
                favoriteControl("Favorite", openOverflow = true).performClick()
                compose.mainClock.advanceTimeBy(1_568)
                stars.assertIsDisplayed()
                compose.runOnIdle {
                    check(messages.single { it.id == second.id }.isFavorite)
                    check(messages.single { it.id == synthesis.id }.isFavorite)
                    // The tab switch retains the tallest reply's viewport.
                    pageScroll.dispatchRawDelta(-pageScroll.value.toFloat())
                    source = null
                }
                awaitAnswer(synthesis)
                compose.onNodeWithText(synthesis.content, useUnmergedTree = true).assertIsDisplayed()
                stars.assertIsDisplayed()
            }
        }
    }

    private fun favoriteControl(label: String, openOverflow: Boolean = false): SemanticsNodeInteraction {
        if (compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()) {
            return compose.onNodeWithContentDescription(label).performScrollTo().assertIsDisplayed()
        }
        val overflow = compose.onNodeWithTag("response_action_overflow").performScrollTo().assertIsDisplayed()
        if (!openOverflow) return overflow
        overflow.performClick()
        compose.mainClock.advanceTimeBy(320)
        return compose.onNodeWithText(label).assertIsDisplayed()
    }

    // PixelCopy includes the reply behind the transparent stars. Sample only the
    // empty top and bottom gutters, accounting for density and antialiasing.
    private fun SemanticsNodeInteraction.gutterInk(route: String, theme: SavedThemeProfile): Int {
        val image = captureToImage()
        val height = with(compose.density) { 7.dp.roundToPx() }
        val strip = IntArray(image.width * height)
        val background = theme.palette.background.toInt()
        var ink = 0
        var marked = 0
        for (top in intArrayOf(0, image.height - height)) {
            image.readPixels(strip, 0, top, image.width, height)
            for (pixel in strip) {
                val difference = abs((pixel shr 16 and 255) - (background shr 16 and 255)) +
                    abs((pixel shr 8 and 255) - (background shr 8 and 255)) +
                    abs((pixel and 255) - (background and 255))
                if (difference > 8) {
                    ink += difference
                    marked++
                }
            }
        }
        check(marked in 2 until strip.size) { "$route / ${theme.name} had unexpected star coverage ($marked pixels)" }
        return ink
    }

    private fun toggleFavorite(chatId: Int, messageId: Int) {
        val reply = messages.single { it.chatId == chatId && it.id == messageId }
        messages = ChatViewModel.GroupedMessages(listOf(question), listOf(messages))
            .withSavedFavorite(chatId, messageId, !reply.isFavorite).assistantMessages.single()
    }

    private fun awaitAnswer(reply: MessageV2) {
        compose.mainClock.advanceTimeBy(64)
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText(reply.content, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    fun finishedRepliesReturnToPromptAndSweepAcrossAllModes() {
        val routes = replyRoutes()
        var current by mutableStateOf<Route?>(null)
        var busy by mutableStateOf(true)
        var returns = 0
        lateinit var state: LazyListState
        lateinit var motion: ChatCompletionMotion
        val settings = AppFeatureSettings(responseAnimation = true, researchFeature = ResearchFeatureSettings(articleCards = false))
        compose.setContent {
            val route = current ?: return@setContent
            key(route.name) {
                state = rememberLazyListState()
                val input = rememberChatScrollInput(state, 8f, promptKey = "latest", onDetach = {}, onFollow = {})
                val signal = chatCompletionSignal(
                    prompt = question,
                    replies = messages,
                    selectedIndex = selected,
                    combined = route.combined,
                    github = route.tools.github != null,
                    runs = runs.associateBy { it.runId },
                    activeIds = if (busy) setOf(requireNotNull(route.answer.currentRunId)) else emptySet(),
                    busy = busy
                )
                motion = rememberCompletionMotion(
                    roomId = question.chatId,
                    newestPromptKey = "latest",
                    latestTurnItem = 1,
                    signal = signal,
                    positioned = true,
                    following = true,
                    inspecting = false,
                    scrollInput = input,
                    listState = state,
                    animate = settings.responseAnimation,
                    returnToPrompt = true
                ) { returns++ }
                MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF4081), onSurface = Color.White, surface = Color.Black)) {
                    Surface(color = Color.Black) {
                        LazyColumn(Modifier.size(360.dp, 520.dp).then(input.modifier), state = state) {
                            item { Spacer(Modifier.height(64.dp)) }
                            item(key = "latest") {
                                CompositionLocalProvider(
                                    LocalReadingMotionEnabled provides true,
                                    LocalPrivateChat provides route.privateChat,
                                    LocalChatProgressInHeader provides route.embedded,
                                    LocalUniversalProgressInHeader provides false,
                                    LocalVoiceMessageControls provides route.voice,
                                    LocalAnswerSweep provides motion.sweep
                                ) {
                                    Reply(
                                        route.profiles,
                                        route.combined,
                                        route.tools,
                                        route.deadline,
                                        settings,
                                        if (motion.reserveTurn) 520.dp else 0.dp,
                                        input.replyModifier
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        for (route in routes) {
            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                current = route
                returns = 0
                busy = true
                selected = if (route.combined) 0 else route.row.lastIndex
                messages = route.row.dropLast(1) + route.answer.copy(content = "", timeline = emptyList())
                val status = if (route.deadline != null) AgentRunStatus.WAITING_PROVIDER_LIMIT else AgentRunStatus.RUNNING
                runs = route.completedRuns.dropLast(1) + route.completedRuns.last().copy(status = status, completedAt = null)
            }
            compose.mainClock.advanceTimeBy(64)
            // Let the real asynchronous Markdown renderer publish the final text
            // before the outstanding generation state settles.
            compose.runOnIdle {
                messages = route.row
                runs = route.completedRuns
            }
            compose.mainClock.autoAdvance = true
            val answer = route.answer.content
            compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(answer, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                check(returns == 0 && motion.sweep == null && state.firstVisibleItemIndex == 0) { route.name }
                busy = false
            }
            val deadline = compose.mainClock.currentTime + 1_500
            while (motion.sweep == null && compose.mainClock.currentTime < deadline) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.runOnIdle {
                check(returns == 1 && state.firstVisibleItemIndex == 1 && state.firstVisibleItemScrollOffset == 0) { route.name }
            }
            compose.mainClock.advanceTimeBy(480)
            compose.runOnIdle { check(motion.sweep?.value?.let { it in 0.4f..0.55f } == true) { route.name } }
            val lit = accentPixels(answer)
            compose.mainClock.advanceTimeBy(464)
            compose.runOnIdle { check((motion.sweep?.value ?: 0f) > .9f) { route.name } }
            compose.mainClock.advanceTimeBy(112)
            compose.runOnIdle {
                check(motion.sweep == null && returns == 1 && state.firstVisibleItemIndex == 1 && state.firstVisibleItemScrollOffset == 0) { route.name }
            }
            check(lit > accentPixels(answer)) { "Missing theme sweep on ${route.name} answer text" }
        }
    }

    private fun accentPixels(answer: String): Int {
        val image = compose.onNodeWithText(answer, useUnmergedTree = true).assertIsDisplayed().captureToImage()
        val pixels = IntArray(image.width * image.height)
        image.readPixels(pixels)
        return pixels.count {
            val color = Color(it)
            color.red > color.green + .2f && color.red > color.blue + .1f
        }
    }

    // Each tap toggles details. Two taps inside the selection timeout can select
    // a word and open the platform magnifier instead, especially on a virtual clock.
    private fun SemanticsNodeInteraction.singleTap() = performTouchInput {
        advanceEventTime(viewConfiguration.doubleTapTimeoutMillis + 1L)
        click()
    }

    private fun tapAnswer(text: String) {
        // The real Markdown renderer prepares the visible answer on a background dispatcher.
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().singleTap()
    }

    private fun checkAnswerAndHistory(answer: String, summary: String, duration: String) {
        val elapsed = compose.onNodeWithTag("response_elapsed")
        elapsed.assertDoesNotExist()
        tapAnswer(answer)
        elapsed.assertTextEquals(duration).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performScrollTo().performClick()
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertDoesNotExist()
        val paragraph = compose.onNodeWithText(summary)
        paragraph.performScrollTo().assertIsDisplayed().singleTap()
        elapsed.assertDoesNotExist()
        paragraph.performScrollTo().assertIsDisplayed().singleTap()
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
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Reply(profiles, combined, tools, deadline, settings)
                    }
                }
            }
        }
    }

    @Composable
    private fun Reply(
        profiles: List<String>,
        combined: Boolean,
        tools: ChatMcpToolConfig,
        deadline: ProviderWaitDeadline?,
        settings: AppFeatureSettings,
        reservedHeight: Dp = 0.dp,
        replyScroll: Modifier = Modifier,
        selectedCombinedProfileUid: String? = null,
        onFavoriteClick: ((Int, Int) -> Unit)? = { _, _ -> }
    ) {
        val busy = runs.any { it.status == AgentRunStatus.RUNNING }
        val lookup = profiles.associateWith { PlatformV2(uid = it, name = it, enabled = true, model = "model") }
        Box(Modifier.heightIn(min = reservedHeight)) {
            ChatMessagePair(
                replyScroll = replyScroll,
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
                combinedMode = combined, selectedCombinedProfileUid = selectedCombinedProfileUid, smartSuggestionsEnabled = false, debugSettings = settings,
                onEditQuestion = {}, onEditAssistant = { _, _ -> }, onCopyText = {}, onPlatformClick = { _, next -> selected = next },
                onPlatformLongPress = {}, onSelectText = {}, onRetry = { _, _ -> }, onFavoriteClick = onFavoriteClick,
                onFavoriteLongPress = {}, onShowPreviousRevision = { _, _ -> }, onShowNextRevision = { _, _ -> },
                loadCombinedBlocks = { _, _, _ -> error("All test replies are inline") },
                resolveCombinedMessage = { it }
            )
        }
    }
}
