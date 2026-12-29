package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GhostScrollTest {
    private val scale = object : MotionDurationScale {
        override val scaleFactor = 1f
    }

    @get:Rule val compose = createComposeRule(effectContext = scale)

    @Test fun completionDoesNotRecomposeOrMoveTheReadersTranscriptInHistory() {
        var waiting by mutableStateOf(true)
        var compositions = 0
        var repositioned = false
        lateinit var list: LazyListState
        compose.mainClock.autoAdvance = false
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 3)
            rememberCompletionMotion(
                roomId = 3,
                newestPromptKey = "live",
                latestTurnItem = 19,
                signal = ChatCompletionSignal("answer", live = waiting, ready = !waiting),
                positioned = true,
                following = false,
                inspecting = false,
                scrollInput = remember { ChatScrollInput() },
                listState = list,
                animate = true
            ) { repositioned = true }
            SideEffect { compositions++ }
            LazyColumn(Modifier.size(220.dp), state = list) {
                items(20) { Text("Reply $it", Modifier.height(72.dp)) }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { waiting = false }
        repeat(5) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.mainClock.advanceTimeBy(COMPLETION_PROMPT_SCROLL_MILLIS.toLong() + 120)
        compose.waitForIdle()
        val count = compositions
        repeat(15) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.runOnIdle {
            assertFalse(repositioned)
            assertEquals(3, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            assertEquals(count, compositions)
        }
    }

    @Test fun completedLongAnswerReturnsToPromptBeforeOneDrawOnlySweep() {
        var live by mutableStateOf(true)
        var compositions = 0
        var repositioned = 0
        lateinit var list: LazyListState
        lateinit var motion: ChatCompletionMotion
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 1, initialFirstVisibleItemScrollOffset = 300)
            motion = rememberCompletionMotion(
                roomId = 3,
                newestPromptKey = "live",
                latestTurnItem = 1,
                signal = ChatCompletionSignal("answer", live, !live),
                positioned = true,
                following = true,
                inspecting = false,
                scrollInput = remember { ChatScrollInput() },
                listState = list,
                animate = true
            ) { repositioned++ }
            SideEffect { compositions++ }
            LazyColumn(Modifier.size(220.dp), state = list) {
                item { Spacer(Modifier.height(300.dp)) }
                item(key = "live") { Spacer(Modifier.height(900.dp)) }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            assertTrue(list.firstVisibleItemScrollOffset > 0)
            live = false
        }
        fun advance(millis: Long) {
            val end = compose.mainClock.currentTime + millis
            while (compose.mainClock.currentTime < end) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
        }
        advance(COMPLETION_PROMPT_SCROLL_MILLIS.toLong() + 160)
        val count = compose.runOnIdle {
            assertEquals("completion callbacks at composition $compositions", 1, repositioned)
            assertEquals(1, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            assertTrue(motion.reserveTurn)
            assertTrue(checkNotNull(motion.sweep).value in 0f..0.4f)
            compositions
        }
        advance(400)
        compose.runOnIdle {
            assertTrue(checkNotNull(motion.sweep).value in 0.4f..0.8f)
            assertEquals(count, compositions)
        }
        advance(650)
        compose.runOnIdle {
            assertTrue(motion.sweep == null)
            assertEquals("completion callbacks at composition $compositions", 1, repositioned)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
    }

    @Test fun restingFingerDefersTheReturnAndSweepUntilRelease() = finishUnderTouch(drag = false)

    @Test fun movingTheRestingFingerCancelsAPendingReturnEvenBetweenFrames() = finishUnderTouch(drag = true)

    private fun finishUnderTouch(drag: Boolean) {
        var live by mutableStateOf(true)
        var returned = 0
        var sawSweep = false
        lateinit var list: LazyListState
        lateinit var motion: ChatCompletionMotion
        val input = ChatScrollInput()
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 1, initialFirstVisibleItemScrollOffset = 150)
            motion = rememberCompletionMotion(
                roomId = 3,
                newestPromptKey = "live",
                latestTurnItem = 1,
                signal = ChatCompletionSignal("answer", live, !live),
                positioned = true,
                following = true,
                inspecting = false,
                scrollInput = input,
                listState = list,
                animate = true
            ) { returned++ }
            if (motion.sweep != null) SideEffect { sawSweep = true }
            LazyColumn(Modifier.size(220.dp), state = list) {
                item { Spacer(Modifier.height(300.dp)) }
                item(key = "live") { Spacer(Modifier.height(900.dp)) }
            }
        }
        compose.runOnIdle {
            input.recordPointer(true)
            live = false
        }
        compose.runOnIdle {
            assertEquals(0, returned)
            assertEquals(150, list.firstVisibleItemScrollOffset)
            assertTrue(motion.sweep == null)
            if (drag) input.recordUserDelta(20f)
            input.recordPointer(false)
        }
        compose.runOnIdle {
            assertEquals(if (drag) 0 else 1, returned)
            assertEquals(if (drag) 150 else 0, list.firstVisibleItemScrollOffset)
            assertEquals(!drag, motion.reserveTurn)
            assertEquals(!drag, sawSweep)
            assertTrue(motion.sweep == null)
        }
    }

    @Test fun changingToALiveProfileAllowsItsCompletionOnceWhileTheLatestTurnIsVisible() = switchProfile(true)

    @Test fun switchingProfilesInHistoryDoesNotPullTheReaderToTheLatestAnswer() = switchProfile(false)

    private fun switchProfile(latestVisible: Boolean) {
        var profile by mutableStateOf("a")
        var live by mutableStateOf(true)
        var returned = 0
        var lit = false
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = if (latestVisible) 2 else 0)
            val motion = rememberCompletionMotion(
                roomId = 3,
                newestPromptKey = "live",
                latestTurnItem = 3,
                signal = ChatCompletionSignal(profile, live, !live),
                positioned = true,
                following = false,
                inspecting = false,
                scrollInput = remember { ChatScrollInput() },
                listState = list,
                animate = true,
                tabPositionLocked = profile == "b"
            ) { returned++ }
            if (motion.sweep != null) SideEffect { lit = true }
            LazyColumn(Modifier.size(220.dp), state = list) {
                items(3) { Spacer(Modifier.height(100.dp)) }
                item(key = "live") { Spacer(Modifier.height(460.dp)) }
            }
        }
        compose.runOnIdle { profile = "b" }
        compose.runOnIdle {
            assertEquals(0, returned)
            live = false
        }
        compose.runOnIdle {
            assertEquals(if (latestVisible) 3 else 0, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
            assertEquals(latestVisible, lit)
            profile = "a"
        }
        compose.runOnIdle { assertEquals(if (latestVisible) 1 else 0, returned) }
    }

    @Test fun anotherSpokenReplyKeepsItsPositionOnCompletion() = protectedSpeech("older", detached = false)

    @Test fun manuallyDetachedSpeechKeepsItsPositionOnCompletion() = protectedSpeech("latest", detached = true)

    private fun protectedSpeech(spoken: String, detached: Boolean) {
        var live by mutableStateOf(true)
        var returns = 0
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemScrollOffset = 120)
            rememberCompletionMotion(
                roomId = 1,
                newestPromptKey = "prompt",
                latestTurnItem = 0,
                signal = ChatCompletionSignal("latest", live, !live),
                positioned = true,
                following = false,
                inspecting = detached,
                scrollInput = remember { ChatScrollInput() },
                listState = list,
                animate = true,
                spokenRunId = spoken
            ) { returns++ }
            LazyColumn(Modifier.size(200.dp), state = list) {
                item("prompt") { Spacer(Modifier.height(600.dp)) }
            }
        }
        compose.runOnIdle { live = false }
        compose.runOnIdle {
            assertEquals(0, returns)
            assertEquals(120, list.firstVisibleItemScrollOffset)
        }
    }

    @Test fun ghostFramesRespectFollowAndReaderScroll() {
        var body by mutableStateOf("Kept")
        var following by mutableStateOf(true)
        val lines = GitHubRenderedLines()
        var layouts = 0
        lateinit var state: LazyListState
        compose.setContent {
            MaterialTheme {
                state = rememberLazyListState()
                val input = rememberChatScrollInput(
                    state,
                    touchSlop = with(LocalDensity.current) { 48.dp.toPx() },
                    bottomTolerancePx = with(LocalDensity.current) { 24.dp.toPx() },
                    streamingTouchSlopPx = LocalViewConfiguration.current.touchSlop.takeIf { following },
                    onDetach = { following = false },
                    onFollow = { following = true }
                )
                GitHubLineAutoScroller(state, lines, enabled = following && !input.dragging, revision = 0, animate = true)
                LazyColumn(Modifier.width(280.dp).height(200.dp).then(input.modifier).testTag("list"), state = state) {
                    item {
                        GitHubLineScope(lines, "turn") {
                            Column {
                                Spacer(Modifier.height(650.dp))
                                GitHubLineDocument("response", body) {
                                    val writer = rememberGhostWriter("response", body, true, true)
                                    checkNotNull(writer)
                                    val mask = rememberGhostText(0, body.length, writer)
                                    val onLines = rememberGitHubTextLayout("source:0:0", 0)
                                    Text(body, modifier = mask.modifier, onTextLayout = { res ->
                                        mask.layout(res)
                                        onLines(res)
                                        layouts++
                                    })
                                }
                            }
                        }
                    }
                    item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(state.isAtGitHubBottom())
            assertTrue(lines.ledger.armed)
        }
        compose.mainClock.autoAdvance = false
        fun advance(n: Int) = repeat(n) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.runOnIdle { body += "\nA new line" }
        advance(3)
        val count = layouts
        val height = state.layoutInfo.visibleItemsInfo.first().size
        var offset = state.firstVisibleItemScrollOffset
        repeat(25) {
            advance(1)
            assertTrue("no backward drift", state.firstVisibleItemScrollOffset >= offset)
            offset = state.firstVisibleItemScrollOffset
            assertEquals(height, state.layoutInfo.visibleItemsInfo.first().size)
            assertEquals(count, layouts)
        }
        assertFalse("motion is still paced", lines.queue.isEmpty)
        compose.mainClock.autoAdvance = true
        // The reader moves back just one line, well below the ordinary 48 dp threshold.
        compose.onNodeWithTag("list").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + this.height * 0.16f, durationMillis = 800)
        }
        compose.waitForIdle()
        val detached = compose.runOnIdle {
            assertFalse(following)
            assertTrue(state.canScrollForward)
            state.firstVisibleItemScrollOffset
        }
        compose.runOnIdle { body += "\nAnother burst\nwhile reading" }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(detached, state.firstVisibleItemScrollOffset)
            assertTrue(lines.queue.isEmpty)
            assertFalse(lines.ledger.armed)
            assertFalse(following)
        }
        repeat(6) {
            if (compose.runOnIdle { state.canScrollForward }) {
                compose.onNodeWithTag("list").performTouchInput { swipeUp() }
                compose.waitForIdle()
            }
        }
        compose.runOnIdle {
            assertTrue(following)
            assertTrue(state.isAtGitHubBottom())
        }
    }
}
