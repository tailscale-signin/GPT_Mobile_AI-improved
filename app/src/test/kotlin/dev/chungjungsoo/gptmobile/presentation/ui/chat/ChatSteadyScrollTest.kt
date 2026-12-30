package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Follows every written line on screen, frame by frame, while a reply arrives. Positions are read right after the
 * frame's own layout pass, so a correction that comes one frame late counts as a jump.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatSteadyScrollTest {
    private val scale = object : MotionDurationScale {
        override val scaleFactor = 1f
    }

    @get:Rule val compose = createComposeRule(effectContext = scale)

    private inner class Chat(followWhileGenerating: Boolean = true) {
        val prompts = mutableStateListOf(prompt(1), prompt(2), prompt(3))
        val lines = mutableStateListOf(6, 9, 40)
        val steps = mutableStateListOf<Int>()
        var tail by mutableIntStateOf(0)
        var top by mutableStateOf(60.dp)
        var bottom by mutableStateOf(100.dp)
        var height by mutableStateOf(700.dp)
        var writing by mutableStateOf(false)
        var mode by mutableStateOf(GitHubScrollMode.FOLLOW_BOTTOM)
        var opening by mutableStateOf(false)
        var shown by mutableStateOf(true)
        var taps = 0
        val newPromptMode = newPromptFollowMode(followWhileGenerating)
        lateinit var list: LazyListState
        private val nodes = HashMap<String, LayoutCoordinates>()
        private var before = emptyMap<String, Float>()

        fun prompt(id: Int, saved: Boolean = true) = MessageV2(id = if (saved) id else 0, chatId = 1, content = "Question $id", platformType = null, createdAt = id * 100L)

        private fun mark(id: String) = Modifier.onGloballyPositioned { nodes[id] = it }

        fun y(id: String) = nodes[id]?.takeIf { it.isAttached }?.positionInRoot()?.y

        @Composable
        fun Content() {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 5)
            val keys = rememberChatTurnKeys()
            val input = rememberChatScrollInput(
                list,
                48f,
                bottomTolerancePx = 24f,
                streamingTouchSlopPx = 8f.takeIf { mode == GitHubScrollMode.FOLLOW_BOTTOM },
                onDetach = { mode = GitHubScrollMode.USER_HISTORY },
                onFollow = { mode = GitHubScrollMode.FOLLOW_BOTTOM }
            )
            val presence = remember { ChatListPresence() }
            val viewport = rememberChatViewportAnchor(list, input) { presence.present }
            ChatNewPromptEffect(true, prompts.lastOrNull()?.let { keys.key(it, prompts.lastIndex) }, prompts.size, true, 0) { mode = newPromptMode }
            ChatFollower(viewport, mode, promptItem = prompts.lastIndex, settling = opening)
            val turns = prompts.toList()
            if (!shown) return
            val padding = PaddingValues(top = top, bottom = bottom)
            Box(Modifier.size(400.dp, height)) {
                LazyColumn(
                    Modifier.chatListPresence(presence, list).fillMaxSize().then(input.modifier).then(viewport.listModifier(padding)).testTag("chat"),
                    state = list,
                    contentPadding = padding
                ) {
                    chatTurns(turns, viewport, { index, message -> keys.key(message, index) }, { index, message -> index == turns.lastIndex && keys.sentHere(message) }) { index, _ ->
                        val live = index == turns.lastIndex
                        Spacer(Modifier.height(60.dp).then(mark("prompt$index")))
                        Column(if (live) Modifier.animateContentSize(tween(240)) else Modifier) {
                            if (live) steps.forEach { step -> key(step) { Spacer(Modifier.height(if (step % 3 == 2) 110.dp else 32.dp)) } }
                        }
                        Column(Modifier.fillMaxWidth().then(LocalChatAnswerPosition.current!!.answer).holdHeight(live && writing).clickable { taps++ }) {
                            repeat(lines[index]) { line -> key(line) { Spacer(Modifier.height(26.dp).then(mark("line$index.$line"))) } }
                            if (live) Spacer(Modifier.height(tail.dp))
                        }
                    }
                    item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
                }
            }
        }

        fun start() {
            compose.mainClock.autoAdvance = false
            compose.setContent { Content() }
            frames(3)
            compose.runOnUiThread { assertFalse("The chat opens at its end", list.canScrollForward) }
        }

        /** Draws [count] frames and returns how far the visible text moved in each. Positive is down, away from the reader. */
        fun frames(count: Int, change: (Int) -> Unit = {}): List<Float> = List(count) { frame ->
            compose.runOnUiThread { change(frame) }
            compose.mainClock.advanceTimeByFrame()
            var move = 0f
            compose.runOnUiThread {
                val end = height.value - bottom.value
                val now = nodes.filterValues { it.isAttached }.mapValues { it.value.positionInRoot().y }.filterValues { it >= top.value && it < end }
                val moves = now.mapNotNull { (id, y) -> before[id]?.takeIf { id.startsWith("line") }?.let { y - it } }.sorted()
                before = now
                move = moves.getOrNull(moves.size / 2) ?: 0f
            }
            compose.waitForIdle()
            move
        }

        fun send() {
            val id = prompts.size + 1
            prompts += prompt(id, saved = false)
            lines += 0
            writing = true
        }

        fun saveLast() {
            prompts[prompts.lastIndex] = prompt(prompts.size)
        }
    }

    private fun List<Float>.assertGlides(biggest: Float) {
        assertTrue("moved down by ${max()} px at frame ${indexOf(max())}", max() <= 1f)
        assertTrue("moved up by ${-min()} px at frame ${indexOf(min())}", -min() <= biggest)
    }

    @Test fun aLongReplyGlidesWhileStepsFormattingAndTheHeaderChangeAroundIt() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread { chat.writing = true }
        chat.frames(700) { frame ->
            if (frame % 9 == 0 && frame < 600) chat.lines[2]++
            if (frame == 60) chat.steps += 0
            if (frame == 200) chat.steps += 2
            // A table is measured as plain text for a few frames.
            chat.tail = if (frame in 300..306) 0 else 48
            if (frame == 380) chat.top = 108.dp
            if (frame == 460) chat.top = 60.dp
            if (frame == 640) {
                chat.steps.clear()
                chat.writing = false
            }
        }.assertGlides(biggest = 6f)
        compose.runOnUiThread { assertFalse(chat.list.canScrollForward) }
    }

    @Test fun aBriefReformatMovesNothingAndALastingOneClosesGradually() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread {
            chat.writing = true
            chat.tail = 78
        }
        chat.frames(120)
        val brief = chat.frames(40) { frame -> chat.tail = if (frame in 5..14) 0 else 78 }
        assertEquals("the text moved $brief", 0f, brief.maxOf { kotlin.math.abs(it) }, 0f)
        val lasting = chat.frames(80) { chat.tail = 0 }
        assertEquals("the space closed", 78f, lasting.sum(), 1f)
        assertTrue("the space closed by ${lasting.max()} px in one frame", lasting.max() <= 12f)
    }

    @Test fun aFastReplyStaysOnScreenAtAnEvenPace() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread { chat.writing = true }
        val moves = chat.frames(300) {
            chat.lines[2]++
            assertTrue("fell behind by ${chat.list.distanceToEnd()}", chat.list.distanceToEnd() < 540f)
        }
        moves.assertGlides(biggest = 32f)
        val uneven = moves.drop(120).zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
        assertTrue("the pace changed by $uneven px", uneven <= 6f)
    }

    @Test fun textStaysExactlyWhereItIsForAReaderWhoScrolledBack() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread { chat.writing = true }
        chat.frames(60) { if (it % 6 == 0) chat.lines[2]++ }
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, 14f), 16) }
            up()
        }
        chat.frames(90)
        compose.runOnUiThread { assertEquals(GitHubScrollMode.USER_HISTORY, chat.mode) }
        chat.frames(1)
        val moves = chat.frames(400) { frame ->
            if (frame % 6 == 0) chat.lines[2]++
            if (frame == 40) chat.steps += 2
            if (frame == 120) chat.top = 108.dp
            if (frame == 200) chat.steps.clear()
            if (frame == 280) chat.top = 60.dp
            if (frame == 340) chat.bottom = 160.dp
        }
        assertEquals(0f, moves.maxOf { kotlin.math.abs(it) }, 0f)
    }

    @Test fun aNewPromptRisesToTheTopAndAShortReplyDoesNotScrollAtAll() {
        val chat = Chat()
        chat.start()
        chat.frames(120) { frame ->
            if (frame == 0) chat.send()
            // Saving gives the prompt its database ID while it is moving.
            if (frame == 8) chat.saveLast()
        }.assertGlides(biggest = 45f)
        compose.runOnUiThread { assertEquals(60f, chat.y("prompt3")!!, 1f) }
        chat.frames(1)
        val still = chat.frames(240) { frame ->
            if (frame % 10 == 0 && frame < 120) chat.lines[3]++
            if (frame == 200) chat.writing = false
            assertEquals(60f, chat.y("prompt3")!!, 1f)
        }
        assertEquals(0f, still.maxOf { kotlin.math.abs(it) }, 0f)
        // The short turn gives up its spare room in the same frame in which the next prompt takes it.
        chat.frames(120) { if (it == 0) chat.send() }.assertGlides(biggest = 45f)
        compose.runOnUiThread { assertEquals(60f, chat.y("prompt4")!!, 1f) }
    }

    @Test fun withFollowingOffOnlyTheNewPromptComesIntoView() {
        val chat = Chat(followWhileGenerating = false)
        chat.start()
        chat.frames(120) { if (it == 0) chat.send() }.assertGlides(biggest = 45f)
        chat.frames(300) { frame ->
            if (frame % 4 == 0) chat.lines[3]++
            assertEquals(60f, chat.y("prompt3")!!, 1f)
        }
        compose.runOnUiThread { assertTrue(chat.list.canScrollForward) }
    }

    @Test fun textMovesTogetherWithTheKeyboard() {
        val chat = Chat()
        chat.start()
        for (step in listOf((-15).dp, 15.dp)) {
            repeat(20) {
                compose.runOnUiThread { chat.height += step }
                compose.mainClock.advanceTimeByFrame()
                compose.runOnUiThread {
                    val end = chat.list.layoutInfo.viewportSize.height - chat.bottom.value
                    assertEquals("the last line left the keyboard's edge at step $it", end - 1f - 26f, chat.y("line2.39")!!, 0f)
                }
                compose.waitForIdle()
            }
        }
    }

    @Test fun aShortReplyKeepsItsPromptOnTopWhileTheKeyboardOpensAndCloses() {
        val chat = Chat()
        chat.start()
        chat.frames(130) { frame ->
            if (frame == 0) chat.send()
            if (frame in 100..103) chat.lines[3]++
        }
        for (step in listOf((-15).dp, 15.dp)) {
            val moves = chat.frames(20) { chat.height += step }
            assertEquals("the reply moved $moves", 0f, moves.maxOf { kotlin.math.abs(it) }, 0f)
        }
        chat.frames(30) { assertEquals(60f, chat.y("prompt3")!!, 1f) }
    }

    @Test fun aRestingFingerHoldsTheTextAndATapStillWorksWhileTextArrives() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread { chat.writing = true }
        chat.frames(40) { if (it % 3 == 0) chat.lines[2]++ }
        val node = compose.onNodeWithTag("chat")
        node.performTouchInput { down(center) }
        chat.frames(1)
        val held = chat.frames(20) { if (it % 3 == 0) chat.lines[2]++ }
        assertEquals(0f, held.maxOf { kotlin.math.abs(it) }, 0f)
        node.performTouchInput { up() }
        val released = chat.frames(200) { }
        compose.runOnUiThread {
            assertEquals("the tap reached the answer", 1, chat.taps)
            assertEquals(GitHubScrollMode.FOLLOW_BOTTOM, chat.mode)
            assertFalse(chat.list.canScrollForward)
        }
        released.assertGlides(biggest = 28f)
    }

    @Test fun aChatThatIsStillOpeningStaysAtItsEndWithoutAGlide() {
        val chat = Chat()
        chat.start()
        compose.runOnUiThread { chat.opening = true }
        chat.frames(2)
        repeat(6) {
            compose.runOnUiThread { chat.lines[2] += 12 }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { assertEquals(0f, chat.list.distanceToEnd(), 0f) }
            compose.waitForIdle()
        }
    }

    // Phone report #4370: the list left the screen while its follower was still scrolling it.
    @Test fun followingStopsWhenTheListLeavesTheScreenAndResumesWhenItReturns() {
        val chat = Chat()
        chat.start()
        repeat(3) {
            chat.frames(6) { chat.lines[2] += 2 }
            compose.runOnUiThread { assertTrue(chat.list.canScrollForward) }
            compose.runOnUiThread { chat.shown = false }
            chat.frames(20) { chat.lines[2]++ }
            compose.runOnUiThread { chat.shown = true }
            chat.frames(200)
            compose.runOnUiThread { assertFalse(chat.list.canScrollForward) }
        }
    }

    @Test fun earlierMessagesAreAddedAboveWithoutMovingTheText() {
        val older = List(3) { MessageV2(id = it + 1, chatId = 1, content = "Older $it", platformType = null, createdAt = it + 1L) }
        val recent = List(4) { MessageV2(id = it + 10, chatId = 1, content = "Recent $it", platformType = null, createdAt = it + 10L) }
        var messages by mutableStateOf(recent)
        var sent = 0
        lateinit var list: LazyListState
        lateinit var position: ChatHistoryPosition
        var row: LayoutCoordinates? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            list = rememberLazyListState()
            val keys = rememberChatTurnKeys()
            // The chat screen passes its list rows by value too.
            val turns = messages
            position = rememberChatHistoryPosition(list, turns, keys) { it + 1 }
            ChatNewPromptEffect(true, keys.key(turns.last(), turns.lastIndex), turns.size, true, 0) { sent++ }
            LazyColumn(Modifier.size(400.dp, 500.dp), state = list) {
                item(key = "load-earlier-messages") { Spacer(Modifier.height(48.dp)) }
                items(turns.size, key = { keys.key(turns[it], it) }) { index ->
                    Spacer(Modifier.height(300.dp).then(if (turns[index].id == 10) Modifier.onGloballyPositioned { row = it } else Modifier))
                }
            }
        }
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.runOnUiThread {
            assertEquals(48f, row!!.positionInRoot().y, 0f)
            position.capture(messages)
            messages = older + recent
        }
        repeat(4) {
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { assertEquals(48f, row!!.positionInRoot().y, 0f) }
            compose.waitForIdle()
        }
        compose.runOnUiThread {
            assertEquals(4, list.layoutInfo.visibleItemsInfo.first { it.offset >= 0 }.index)
            assertEquals("Paging is not a new prompt", 0, sent)
        }
    }

    @Test fun aSavedPageThatLoadsTallerThanItsEstimateDoesNotMoveTheTextBelowIt() {
        val heights = mutableStateListOf(900, 400, 900)
        lateinit var list: LazyListState
        val pages = arrayOfNulls<LayoutCoordinates>(3)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 0, initialFirstVisibleItemScrollOffset = 1100)
            val viewport = rememberChatViewportAnchor(list)
            Box(Modifier.size(400.dp, 600.dp)) {
                LazyColumn(Modifier.fillMaxSize().then(viewport.listModifier(PaddingValues(top = 60.dp))), state = list, contentPadding = PaddingValues(top = 60.dp)) {
                    item(key = "turn") {
                        ChatTurnFrame(viewport, "turn", fillsScreen = false) {
                            val position = LocalChatAnswerPosition.current!!
                            Column(position.answer) {
                                heights.forEachIndexed { index, height ->
                                    Spacer(Modifier.height(height.dp).then(remember { position.page(index) }).onGloballyPositioned { pages[index] = it })
                                }
                            }
                        }
                    }
                }
            }
        }
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        // The end of the second page and the start of the third one are on screen.
        val before = compose.runOnUiThread { pages[2]!!.positionInRoot().y }
        assertTrue("the third page starts at $before", before in 61f..500f)
        for (height in listOf(1300, 700, 1500)) {
            compose.runOnUiThread { heights[1] = height }
            repeat(3) {
                compose.mainClock.advanceTimeByFrame()
                compose.runOnUiThread { assertEquals(before, pages[2]!!.positionInRoot().y, 0f) }
                compose.waitForIdle()
            }
        }
    }
}
