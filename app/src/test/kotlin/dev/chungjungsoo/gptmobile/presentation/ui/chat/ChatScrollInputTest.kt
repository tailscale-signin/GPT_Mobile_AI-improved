package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ChatScrollInputTest {
    @get:Rule val compose = createComposeRule()

    @Test fun shortHistoryDragRequiresLiveOutputAndActualTranscriptMovement() {
        var streaming by mutableStateOf(false)
        var detaches = 0
        lateinit var dispatcher: NestedScrollDispatcher
        lateinit var state: LazyListState
        var distance = 0f
        compose.setContent {
            state = rememberLazyListState(initialFirstVisibleItemIndex = 1)
            dispatcher = remember { NestedScrollDispatcher() }
            val child = remember { object : NestedScrollConnection {} }
            distance = with(LocalDensity.current) { 32.dp.toPx() }
            val input = rememberChatScrollInput(
                state,
                touchSlop = with(LocalDensity.current) { 48.dp.toPx() },
                streamingTouchSlopPx = LocalViewConfiguration.current.touchSlop.takeIf { streaming },
                onDetach = { detaches++ },
                onFollow = {}
            )
            LazyColumn(
                Modifier.width(240.dp).height(180.dp).then(input.modifier).nestedScroll(child, dispatcher).testTag("reader"),
                state = state
            ) {
                item { Spacer(Modifier.height(480.dp)) }
                item { Spacer(Modifier.size(1.dp)) }
            }
        }
        val reader = compose.onNodeWithTag("reader")
        reader.performTouchInput { swipeDown(startY = centerY, endY = centerY + distance, durationMillis = 800) }
        compose.runOnIdle {
            assertTrue(state.canScrollForward)
            assertEquals(0, detaches)
            streaming = true
        }
        reader.performTouchInput { down(center) }
        compose.runOnIdle {
            // The child consumed the entire gesture. The transcript did not move.
            val delta = Offset(0f, distance)
            dispatcher.dispatchPreScroll(delta, NestedScrollSource.UserInput)
            dispatcher.dispatchPostScroll(delta, Offset.Zero, NestedScrollSource.UserInput)
            assertEquals(0, detaches)
            // The same child continues beyond the idle chat's 48 dp threshold.
            dispatcher.dispatchPreScroll(delta, NestedScrollSource.UserInput)
            dispatcher.dispatchPostScroll(delta, Offset.Zero, NestedScrollSource.UserInput)
            assertEquals(0, detaches)
        }
        reader.performTouchInput { up() }
        reader.performTouchInput { swipeDown(startY = centerY, endY = centerY + distance, durationMillis = 800) }
        compose.runOnIdle { assertEquals(1, detaches) }
        // A long drag crosses both thresholds but expresses just one detach.
        reader.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(2, detaches) }
    }

    @Test fun wheelInsideAChildCannotSuspendOrReattachTheTranscript() {
        lateinit var input: ChatScrollInput
        lateinit var dispatcher: NestedScrollDispatcher
        lateinit var state: LazyListState
        var detaches = 0
        var follows = 0
        compose.setContent {
            state = rememberLazyListState(initialFirstVisibleItemIndex = 1)
            dispatcher = remember { NestedScrollDispatcher() }
            val child = remember { object : NestedScrollConnection {} }
            input = rememberChatScrollInput(state, 48f, streamingTouchSlopPx = 8f, onDetach = { detaches++ }, onFollow = { follows++ })
            LazyColumn(Modifier.width(240.dp).height(180.dp).then(input.modifier).nestedScroll(child, dispatcher), state = state) {
                item { Spacer(Modifier.height(480.dp)) }
                item { Spacer(Modifier.size(1.dp)) }
            }
        }
        fun childWheel(y: Float) = compose.runOnIdle {
            assertTrue(state.isAtGitHubBottom())
            val delta = Offset(0f, y)
            dispatcher.dispatchPreScroll(delta, NestedScrollSource.UserInput)
            dispatcher.dispatchPostScroll(delta, Offset.Zero, NestedScrollSource.UserInput)
        }
        childWheel(72f)
        compose.runOnIdle {
            assertFalse(input.dragging)
            assertFalse(input.scrollingFasterThanReading)
            assertEquals(0, detaches)
        }
        childWheel(-72f)
        compose.runOnIdle {
            assertFalse(input.dragging)
            assertFalse(input.shouldFollowAtBottom(true))
            assertEquals(0, follows)
        }
    }

    @Test fun aTapDoesNotArmHistoryAndEachNewPromptRequiresItsOwnFirstPull() {
        var key by mutableStateOf("first")
        lateinit var state: LazyListState
        lateinit var input: ChatScrollInput
        compose.setContent {
            state = rememberLazyListState(initialFirstVisibleItemIndex = 1)
            input = rememberChatScrollInput(state, 8f, promptKey = key, onDetach = {}, onFollow = {})
            LazyColumn(Modifier.size(240.dp, 180.dp).then(input.modifier).testTag("chat"), state = state) {
                item { Spacer(Modifier.height(400.dp)) }
                item(key = key) { Spacer(Modifier.height(180.dp)) }
            }
        }
        val chat = compose.onNodeWithTag("chat")
        chat.performTouchInput { down(center) }
        compose.runOnIdle { assertTrue(input.pointerActive) }
        chat.performTouchInput { up() }
        compose.runOnIdle {
            assertFalse(input.pointerActive)
            assertEquals(0L, input.dragSerial)
        }
        chat.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(1, state.firstVisibleItemIndex)
            assertTrue(input.dragSerial > 0L)
            key = "next"
        }
        chat.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(1, state.firstVisibleItemIndex) }
        chat.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test fun nestedReplyScrollReachesItsOwnTopBeforeTheNextPullCanOpenHistory() {
        lateinit var state: LazyListState
        lateinit var child: ScrollState
        var detaches = 0
        var follows = 0
        compose.setContent {
            state = rememberLazyListState(initialFirstVisibleItemIndex = 1)
            child = rememberScrollState(16)
            val input = rememberChatScrollInput(state, 8f, promptKey = "latest", onDetach = { detaches++ }, onFollow = { follows++ })
            LazyColumn(Modifier.size(240.dp, 180.dp).then(input.modifier), state = state) {
                item { Spacer(Modifier.height(400.dp)) }
                item(key = "latest") {
                    Column(input.replyModifier) {
                        Column(Modifier.size(240.dp, 180.dp).testTag("preview").verticalScroll(child)) {
                            Spacer(Modifier.height(600.dp))
                        }
                    }
                }
            }
        }
        val preview = compose.onNodeWithTag("preview")
        preview.performTouchInput { swipeUp(startY = centerY, endY = centerY * 0.66f, durationMillis = 200) }
        compose.runOnIdle {
            assertTrue(child.value > 16)
            assertEquals(0, follows)
            assertEquals(0, detaches)
        }
        preview.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(0, child.value)
            assertEquals(1, state.firstVisibleItemIndex)
            assertEquals(0, state.firstVisibleItemScrollOffset)
        }
        preview.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(0, state.firstVisibleItemIndex)
            assertTrue(detaches > 0)
        }
    }

    @Test fun deliberateDownwardInputAtTheBottomReattachesEvenWhenNoPixelsAreConsumed() {
        var following by mutableStateOf(false)
        var followCount = 0
        lateinit var state: LazyListState
        lateinit var dispatcher: NestedScrollDispatcher
        compose.setContent {
            MaterialTheme {
                state = rememberLazyListState(initialFirstVisibleItemIndex = 7)
                dispatcher = remember { NestedScrollDispatcher() }
                val childConnection = remember { object : NestedScrollConnection {} }
                val input = rememberChatScrollInput(state, 8f, onDetach = { following = false }, onFollow = {
                    following = true
                    followCount++
                })
                LazyColumn(
                    Modifier.width(240.dp).height(180.dp).then(input.modifier).nestedScroll(childConnection, dispatcher).testTag("conversation-edge"),
                    state = state
                ) {
                    items(7) { Text("Message $it", Modifier.height(40.dp)) }
                    item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
                }
            }
        }
        compose.runOnIdle {
            assertTrue(state.isAtGitHubBottom())
            assertFalse(following)
            // A wheel or continued drag at the edge leaves the whole delta
            // unconsumed. It still expresses the same return intent as the arrow.
            val downward = Offset(0f, -24f)
            dispatcher.dispatchPreScroll(downward, NestedScrollSource.UserInput)
            dispatcher.dispatchPostScroll(Offset.Zero, downward, NestedScrollSource.UserInput)
            assertTrue(following)
            assertEquals(1, followCount)
            dispatcher.dispatchPostScroll(Offset.Zero, downward, NestedScrollSource.SideEffect)
            assertEquals(1, followCount)
            following = false
        }
        // Reaching the edge while the finger is still down reattaches immediately.
        compose.onNodeWithTag("conversation-edge").performTouchInput { down(center) }
        compose.runOnIdle {
            val downward = Offset(0f, -24f)
            dispatcher.dispatchPreScroll(downward, NestedScrollSource.UserInput)
            dispatcher.dispatchPostScroll(Offset.Zero, downward, NestedScrollSource.UserInput)
            assertTrue(following)
            assertEquals(2, followCount)
        }
        compose.onNodeWithTag("conversation-edge").performTouchInput { up() }
        compose.runOnIdle {
            assertTrue(following)
            assertEquals(2, followCount)
        }
    }

    @Test fun manualFlingReattachesAndViewportChangesCannotAttachWithoutInput() {
        var following by mutableStateOf(true)
        var height by mutableStateOf(180.dp)
        lateinit var state: LazyListState
        compose.setContent {
            MaterialTheme {
                state = rememberLazyListState(initialFirstVisibleItemIndex = 7)
                val input = rememberChatScrollInput(state, 8f, onDetach = { following = false }, onFollow = { following = true })
                // The input owner is shared by every chat; no smooth-streaming
                // preference or animation is needed to express follow intent.
                LazyColumn(Modifier.width(240.dp).height(height).then(input.modifier).testTag("conversation"), state = state) {
                    items(7) { Text("Message $it", Modifier.height(40.dp)) }
                    item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
                }
            }
        }
        compose.runOnIdle { assertTrue(state.isAtGitHubBottom()) }
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertFalse(following)
            height = 600.dp
        }
        compose.runOnIdle {
            assertTrue(state.isAtGitHubBottom())
            assertFalse(following)
            height = 180.dp
        }
        compose.onNodeWithTag("conversation").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(state.isAtGitHubBottom())
            assertTrue(following)
        }
    }
}
