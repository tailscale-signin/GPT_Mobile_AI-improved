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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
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

    @Test fun ghostFramesRespectFollowAndReaderScroll() {
        var body by mutableStateOf("Kept")
        var following by mutableStateOf(true)
        val lines = GitHubRenderedLines()
        var layouts = 0
        lateinit var state: LazyListState
        compose.setContent {
            MaterialTheme {
                state = rememberLazyListState()
                val input = rememberChatScrollInput(state, 8f, onDetach = { following = false }, onFollow = { following = true })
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
        compose.onNodeWithTag("list").performTouchInput { swipeDown() }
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
