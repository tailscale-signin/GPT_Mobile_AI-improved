package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalHighlightPart
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalResponseHighlights
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseDocument
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseHighlights
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponsePage
import dev.chungjungsoo.gptmobile.presentation.ui.chat.textPartPageKey
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FavoriteVoiceJumpTest {
    @get:Rule val compose = createComposeRule()

    @Test fun emptyVoiceReaderExplainsMissingTextWithoutExposingStoredContent() {
        val reply = MessageV2(id = 42, chatId = 17, content = "Hidden original", platformType = "voice", isFavorite = true)
        compose.setContent {
            MaterialTheme {
                FavoriteReplyContent(
                    message = reply,
                    persistent = false,
                    tools = emptyList(),
                    startHighlight = true,
                    startTools = false,
                    settings = AppFeatureSettings(),
                    originalSource = null,
                    loadCombinedBlocks = { _, _, _ -> emptyList() },
                    voiceDetails = FavoriteVoiceDetails("", false)
                )
            }
        }
        compose.onNodeWithTag("favorite_empty_reply").assertIsDisplayed()
        compose.onNodeWithText(reply.content, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("response_highlight_start").assertDoesNotExist()
        compose.onNodeWithTag("favorite_copy").assertDoesNotExist()
        compose.onNodeWithTag("favorite_tool_highlighter").performClick()
        compose.onNodeWithText("No recorded tools for this reply.").assertIsDisplayed()
    }

    @Test fun aRefreshingColourFilterCanBeClearedBeforeItsFirstMatchLoads() {
        val mint = 0xFF138C78.toInt()
        val pending = mutableStateOf<Int?>(mint)
        compose.setContent {
            MaterialTheme {
                FavoritePaletteHeader(0, null, emptyList(), pending.value) { pending.value = it }
            }
        }
        compose.onNodeWithContentDescription("Clear colour filter").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(pending.value == null) }
        compose.onNodeWithTag("favorite_ink_menu").assertDoesNotExist()
    }

    @Test fun jumpCanFindBothTranscriptAndOriginalMarksWithoutDuplicatingTheAnswer() {
        val text = "Second"
        val details = FavoriteVoiceDetails("First\n\n$text", allowOriginal = true)
        val transcript = ResponseMark(textPartPageKey(0, "prose:7:0", text), 0, 2)
        val original = ResponseMark(textPartPageKey(1, "prose:0:0", text), 2, 5)
        val highlights = ResponseHighlights(false).apply { marks = listOf(transcript, original) }
        lateinit var scope: CoroutineScope
        compose.setContent {
            MaterialTheme {
                scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalResponseHighlights provides highlights) {
                    val legacy = useOriginalVoiceLayout(details)
                    CompositionLocalProvider(LocalHighlightPart provides if (legacy) 1 else 0) {
                        ResponseDocument("voice") {
                            val page = if (legacy) "prose:0:0" else "prose:7:0"
                            ResponsePage(page, AnnotatedString(text), MaterialTheme.typography.bodyLarge) { value, ink, layout ->
                                Text(value, ink, onTextLayout = layout)
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { assertEquals(transcript, highlights.pages.single().marks.single()) }
        for (target in listOf(original, transcript)) {
            val found = AtomicBoolean(false)
            val stale = compose.runOnIdle {
                // Replace a pending section before it can clear the voice layout fallback.
                val pending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    highlights.jump(listOf(target.copy(block = 9)))
                }
                assertEquals(9, highlights.requestedBlock)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    found.set(highlights.jump(listOf(target)))
                }
                pending
            }
            compose.waitUntil(10_000L) { found.get() }
            assertTrue(stale.isCancelled)
            compose.runOnIdle {
                assertEquals(target, highlights.pages.single().marks.single())
                assertEquals(listOf(transcript, original), highlights.marks)
            }
            compose.runOnIdle { highlights.editing = true }
            compose.runOnIdle { highlights.editing = false }
            compose.runOnIdle { assertEquals(target, highlights.pages.single().marks.single()) }
        }
    }
}
