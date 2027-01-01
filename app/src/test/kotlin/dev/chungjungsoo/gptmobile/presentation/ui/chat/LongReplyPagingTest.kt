package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A reply that outgrows one page changes renderer and starts new pages while the reader watches. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LongReplyPagingTest {
    @get:Rule val compose = createComposeRule()

    private val paragraphs = List(160) { "Part $it has **bold text** and a sentence that is long enough to wrap onto a second line of the screen." }

    /** On-screen text by content, with its position. */
    private fun visibleParagraphs(): Map<String, Float> = compose
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
        .fetchSemanticsNodes(atLeastOneRootRequired = true)
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text to node.boundsInRoot.top } }
        .toMap()

    @Test fun textAlreadyOnScreenNeverDisappearsOrShowsItsSourceWhilePagesAreAdded() {
        var count by mutableStateOf(1)
        lateinit var list: LazyListState
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                list = rememberLazyListState()
                val viewport = FollowLatest(list)
                Box(Modifier.size(400.dp, 700.dp)) {
                    LazyColumn(viewport.listModifier(PaddingValues(bottom = 60.dp)), state = list, contentPadding = PaddingValues(bottom = 60.dp)) {
                        item(key = "turn") {
                            ChatTurnFrame(viewport, "turn", fillsScreen = true) {
                                val position = LocalChatAnswerPosition.current
                                Box(remember(position) { position!!.answer }.holdHeight(true)) {
                                    AssistantChronologicalContent(
                                        timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, paragraphs.take(count).joinToString("\n\n"))),
                                        toolEvents = emptyList(),
                                        fallbackText = "",
                                        fallbackThoughts = "",
                                        contentIdentity = "live",
                                        isLoading = true,
                                        animateResponse = false,
                                        debugMode = false,
                                        showReasoning = false,
                                        expanded = false,
                                        onExpandedChange = {}
                                    )
                                }
                            }
                        }
                        item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
                    }
                }
            }
        }
        var shown = emptyMap<String, Float>()
        var formatted = false
        val problems = mutableListOf<String>()
        for (next in 2..70) {
            compose.runOnUiThread { count = next }
            repeat(6) { frame ->
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                Thread.sleep(4)
                val now = visibleParagraphs()
                val raw = now.keys.any { "**" in it }
                if (!raw && now.keys.any { "bold text" in it }) formatted = true
                if (raw && formatted) problems += "part $next frame $frame shows raw source"
                shown.forEach { (text, y) ->
                    // Text near the edges may scroll out. The rest stays and only glides up.
                    if (y in 60f..560f) {
                        val moved = now[text]?.let { it - y }
                        when {
                            moved == null -> problems += "part $next frame $frame lost '${text.take(12)}' at $y"
                            moved > 1f -> problems += "part $next frame $frame moved '${text.take(12)}' down by $moved"
                            moved < -40f -> problems += "part $next frame $frame moved '${text.take(12)}' up by ${-moved}"
                        }
                    }
                }
                shown = now.filterKeys { it.startsWith("Part ") }
            }
        }
        assertTrue("The reply was never formatted", formatted)
        assertTrue("The paged renderer took over", compose.onAllNodesWithTag("inline_assistant_document").fetchSemanticsNodes().isNotEmpty())
        assertTrue("${problems.size} problems: ${problems.take(12)}", problems.isEmpty())
    }
}
