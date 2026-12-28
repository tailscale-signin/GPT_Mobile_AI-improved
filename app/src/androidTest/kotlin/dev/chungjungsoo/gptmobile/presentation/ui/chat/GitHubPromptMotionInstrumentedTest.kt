package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceTranscript
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptReader
import dev.chungjungsoo.gptmobile.presentation.ui.voice.rememberVoiceScrollOwner
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubPromptMotionInstrumentedTest {
    @get:Rule val composeRule = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        }
    )

    @Test fun spokenReplyYieldsToCompletionAndResumesWithoutReplayingTheSweep() {
        val reply = MessageV2(id = 2, chatId = 1, platformType = "Voice", content = "A spoken reply", currentRunId = "voice")
        val reader = VoiceTranscriptReader(
            reply.voiceIdentity(),
            7L,
            MutableStateFlow(VoiceCaptionCursor()),
            mutableStateOf(VoiceState(phase = VoicePhase.SPEAKING, captionPresentationId = 7L))
        )
        val motion = ChatCompletionMotion()
        var live by mutableStateOf(true)
        var returns = 0
        lateinit var list: LazyListState
        composeRule.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 1, initialFirstVisibleItemScrollOffset = 160)
            CompositionLocalProvider(LocalVoiceTranscript provides reader) {
                val spoken = rememberVoiceScrollOwner(
                    list,
                    listOf(listOf(reply)),
                    firstTurn = 0,
                    headers = 1,
                    revealingRunId = motion.revealingRunId,
                    ready = true,
                    dragging = false
                )
                rememberCompletionMotion(
                    roomId = 1,
                    newestPromptKey = "latest",
                    latestTurnItem = 1,
                    signal = ChatCompletionSignal("voice", live, !live),
                    positioned = true,
                    following = false,
                    inspecting = spoken?.detached == true,
                    scrollInput = remember { ChatScrollInput() },
                    listState = list,
                    animate = true,
                    spokenRunId = spoken?.message?.runId,
                    motion = motion
                ) { returns++ }
                LazyColumn(Modifier.size(240.dp, 260.dp), state = list) {
                    item { Spacer(Modifier.height(200.dp)) }
                    item("latest") { Spacer(Modifier.height(700.dp)) }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            assertTrue(reader.viewport === list)
            assertTrue(list.firstVisibleItemScrollOffset > 0)
            live = false
        }
        fun advanceFrames(count: Int) {
            repeat(count) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
        }
        advanceFrames(8)
        composeRule.runOnIdle {
            assertEquals("returns=$returns, offset=${list.firstVisibleItemScrollOffset}", "voice", motion.revealingRunId)
            assertTrue(reader.viewport == null && reader.speaking)
        }
        advanceFrames(32)
        composeRule.runOnIdle {
            assertEquals(1, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            assertTrue(motion.sweep != null && reader.viewport == null)
        }
        advanceFrames(62)
        composeRule.runOnIdle {
            assertTrue(reader.viewport === list && !reader.detached)
            assertTrue(motion.sweep == null && motion.revealingRunId == null)
            assertEquals(1, returns)
        }
    }

    @Test fun shortReplyClearsHistoryAndTheSecondSwipeReopensItEvenWithMotionOff() {
        var live by mutableStateOf(true)
        var following by mutableStateOf(true)
        lateinit var state: LazyListState
        lateinit var motion: ChatCompletionMotion
        composeRule.setContent {
            state = rememberLazyListState()
            val input = rememberChatScrollInput(
                state,
                8f,
                promptKey = "latest",
                onDetach = { following = false },
                onFollow = { following = true }
            )
            motion = rememberCompletionMotion(
                roomId = 1,
                newestPromptKey = "latest",
                latestTurnItem = 4,
                signal = ChatCompletionSignal("reply", live, !live),
                positioned = true,
                following = following,
                inspecting = false,
                scrollInput = input,
                listState = state,
                animate = false
            ) { following = false }
            LazyColumn(
                modifier = Modifier.size(250.dp, 260.dp).then(input.modifier).testTag("transcript"),
                state = state,
                contentPadding = PaddingValues(top = 20.dp, bottom = 40.dp)
            ) {
                items(4) { Spacer(Modifier.height(100.dp)) }
                item(key = "latest") {
                    StableChatResponseViewport("answer", if (motion.reserveTurn) 200.dp else 0.dp) {
                        Spacer(Modifier.height(60.dp))
                    }
                }
            }
        }
        composeRule.runOnIdle { live = false }
        fun assertPromptAtTop() = composeRule.runOnIdle {
            assertEquals(4, state.firstVisibleItemIndex)
            assertEquals(0, state.firstVisibleItemScrollOffset)
            assertTrue(motion.sweep == null)
        }
        assertPromptAtTop()
        val transcript = composeRule.onNodeWithTag("transcript")
        transcript.performTouchInput { swipeDown() }
        assertPromptAtTop()
        transcript.performTouchInput { swipeDown() }
        composeRule.runOnIdle { assertTrue(state.firstVisibleItemIndex < 4) }
    }

    @Test fun flingFromInsideTheAnswerStopsAtThePromptAndRearmsAfterReadingDown() {
        lateinit var state: LazyListState
        composeRule.setContent {
            state = rememberLazyListState(initialFirstVisibleItemIndex = 3, initialFirstVisibleItemScrollOffset = 90)
            val input = rememberChatScrollInput(state, 8f, promptKey = "latest", onDetach = {}, onFollow = {})
            LazyColumn(Modifier.size(240.dp, 260.dp).then(input.modifier).testTag("long"), state = state) {
                items(3) { Spacer(Modifier.height(150.dp)) }
                item(key = "latest") { Spacer(Modifier.height(460.dp)) }
            }
        }
        val transcript = composeRule.onNodeWithTag("long")
        repeat(2) { pass ->
            if (pass == 1) transcript.performTouchInput { swipeUp() }
            composeRule.runOnIdle { assertTrue(state.firstVisibleItemScrollOffset > 0) }
            transcript.performTouchInput { swipeDown(durationMillis = 150) }
            composeRule.runOnIdle {
                assertEquals(3, state.firstVisibleItemIndex)
                assertEquals(0, state.firstVisibleItemScrollOffset)
            }
        }
        transcript.performTouchInput { swipeDown() }
        composeRule.runOnIdle { assertTrue(state.firstVisibleItemIndex < 3) }
    }

    @Test fun shortStreamHandsOffToPromptAndKeepsTheNextSwipeBoundary() = verifyHandoff(long = false)

    @Test fun longStreamHandsOffToPromptAndKeepsTheNextSwipeBoundary() = verifyHandoff(long = true)

    private fun verifyHandoff(long: Boolean) {
        var live by mutableStateOf(true)
        var height by mutableStateOf(55.dp)
        var following by mutableStateOf(true)
        var completions = 0
        lateinit var motion: ChatCompletionMotion
        lateinit var list: LazyListState
        composeRule.setContent {
            list = rememberLazyListState()
            val dragging by list.interactionSource.collectIsDraggedAsState()
            val input = rememberChatScrollInput(
                list,
                48f,
                promptKey = "question",
                onDetach = { following = false },
                onFollow = { following = true }
            )
            motion = rememberCompletionMotion(
                roomId = 7,
                newestPromptKey = "question",
                latestTurnItem = 3,
                signal = ChatCompletionSignal("run1", live, !live),
                positioned = true,
                following = following,
                inspecting = false,
                scrollInput = input,
                listState = list,
                animate = true
            ) {
                completions++
                following = false
            }
            GitHubScrollMotion(
                listState = list,
                enabled = true,
                mode = universalChatScrollMode(false, GitHubScrollMode.FOLLOW_BOTTOM, following),
                dragging = input.dragging || dragging,
                renderedLines = remember { GitHubRenderedLines() },
                promptKey = "question",
                promptItem = 3,
                revision = 0,
                fontScale = 1f,
                animate = true
            )
            LazyColumn(
                Modifier.size(275.dp, 320.dp).then(input.modifier).testTag("transcript"),
                state = list,
                contentPadding = PaddingValues(top = 40.dp, bottom = 60.dp)
            ) {
                items(3) { Spacer(Modifier.height(150.dp)) }
                item("question") {
                    StableChatResponseViewport("main", if (motion.reserveTurn) 220.dp else 0.dp) {
                        Spacer(Modifier.height(44.dp))
                        Spacer(Modifier.then(input.replyModifier).height(height))
                    }
                }
                item("chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
            }
        }
        composeRule.runOnIdle {
            assertFalse(list.canScrollForward)
            height = if (long) 860.dp else 72.dp
        }
        composeRule.runOnIdle {
            assertFalse(list.canScrollForward)
            live = false
        }
        composeRule.runOnIdle {
            assertEquals(1, completions)
            assertFalse(following)
            assertEquals(3, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            height += 15.dp
        }
        composeRule.runOnIdle { assertEquals(0, list.firstVisibleItemScrollOffset) }
        val reader = composeRule.onNodeWithTag("transcript")
        if (long) {
            reader.performTouchInput { swipeUp(durationMillis = 125) }
            composeRule.runOnIdle { assertTrue(list.firstVisibleItemScrollOffset > 0) }
        }
        reader.performTouchInput { swipeDown(durationMillis = 120) }
        composeRule.runOnIdle {
            assertEquals(3, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
        reader.performTouchInput { swipeDown() }
        composeRule.runOnIdle {
            assertTrue(list.firstVisibleItemIndex < 3)
            assertEquals(1, completions)
        }
    }

    @Test fun promptMovesOverOneAndHalfSecondsWithoutAnImmediateJump() {
        lateinit var state: LazyListState
        var submitted by mutableStateOf(false)
        composeRule.setContent {
            state = rememberLazyListState()
            Box(Modifier.size(320.dp, 300.dp)) {
                LazyColumn(state = state) {
                    items(8) { Spacer(Modifier.height(100.dp)) }
                    item { Spacer(Modifier.height(300.dp)) }
                }
            }
            LaunchedEffect(submitted) { if (submitted) state.animateToGitHubPrompt(8) }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { submitted = true }
        composeRule.mainClock.advanceTimeBy(32)
        composeRule.runOnIdle { assertTrue(state.firstVisibleItemIndex < 8) }
        composeRule.mainClock.advanceTimeBy(700)
        composeRule.runOnIdle { assertTrue(state.firstVisibleItemIndex in 1..7) }
        composeRule.mainClock.advanceTimeBy(850)
        composeRule.runOnIdle {
            assertEquals(8, state.firstVisibleItemIndex)
            assertTrue(state.firstVisibleItemScrollOffset <= 2)
        }
    }

    @Test fun reattachmentWaitsForTheUserScrollAndRechecksAnchorIntent() {
        lateinit var state: LazyListState
        lateinit var scope: CoroutineScope
        lateinit var gesture: Job
        var submitted by mutableStateOf(0)
        var attached by mutableStateOf(true)
        composeRule.setContent {
            state = rememberLazyListState()
            scope = rememberCoroutineScope()
            Box(Modifier.size(320.dp, 300.dp)) {
                LazyColumn(state = state) {
                    items(8) { Spacer(Modifier.height(100.dp)) }
                    item { Spacer(Modifier.height(300.dp)) }
                }
            }
            LaunchedEffect(submitted) {
                if (submitted > 0) state.animateToGitHubPrompt(8, shouldAnchor = { attached })
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            gesture = scope.launch { state.scroll(MutatePriority.UserInput) { awaitCancellation() } }
        }
        composeRule.waitUntil(5_000) { state.isScrollInProgress }
        composeRule.runOnIdle { submitted++ }
        composeRule.mainClock.advanceTimeBy(1600)
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
        composeRule.runOnIdle { gesture.cancel() }
        composeRule.mainClock.advanceTimeBy(1700)
        composeRule.runOnIdle { assertEquals(8, state.firstVisibleItemIndex) }

        // A bottom-button or history-detach decision made while waiting wins.
        composeRule.runOnIdle {
            gesture = scope.launch {
                state.scrollToItem(0)
                state.scroll(MutatePriority.UserInput) { awaitCancellation() }
            }
        }
        composeRule.mainClock.advanceTimeBy(32)
        composeRule.waitUntil(5_000) { state.firstVisibleItemIndex == 0 && state.isScrollInProgress }
        composeRule.runOnIdle { submitted++ }
        composeRule.mainClock.advanceTimeBy(32)
        composeRule.runOnIdle {
            attached = false
            gesture.cancel()
        }
        composeRule.mainClock.advanceTimeBy(1700)
        composeRule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }
}
