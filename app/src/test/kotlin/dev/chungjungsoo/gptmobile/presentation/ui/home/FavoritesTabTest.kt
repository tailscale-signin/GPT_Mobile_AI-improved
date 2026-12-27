package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-w360dp-h760dp")
@OptIn(ExperimentalTestApi::class)
class FavoritesTabTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test fun searchAndFolderEmptyStatesFollowTheVisibleControls() {
        compose.setContent {
            MaterialTheme {
                var query by remember { mutableStateOf("") }
                var selected by remember { mutableStateOf("All") }
                Column {
                    FavoritesTopBar(query, { query = it }, {})
                    FavoriteFolderStrip(listOf("All", "Work"), selected, { selected = it }, {}, {}, {})
                    FavoriteEmptyState(query, selected, false)
                }
            }
        }
        compose.onNodeWithText("Tap the star on a reply to save it here.").assertIsDisplayed()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("No replies in this folder yet.").assertIsDisplayed()
        compose.onNodeWithTag("favorite_search").performTextInput("needle")
        compose.onNodeWithTag("favorite_search").performImeAction()
        compose.onNodeWithTag("favorite_search").assertIsNotFocused()
        compose.onNodeWithText("No favorites matching search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.onNodeWithText("No replies in this folder yet.").assertIsDisplayed()
    }

    @Test fun tapTargetsOpenDistinctActionsAndPlainPreviewsAvoidFullMessageReads() {
        val calls = mutableListOf<String>()
        var cardWidth by mutableStateOf(360.dp)
        val reply = MessageV2(chatId = 193, id = 271, content = "Snippet", platformType = "one", isFavorite = true)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(cardWidth)) {
                    FavoriteReplyCard(
                        message = reply,
                        platform = "Profile",
                        group = null,
                        groups = listOf("All", "Work"),
                        loadPreview = { error("A preview without highlights should use its snippet") },
                        onOpen = { calls += "open" },
                        onHighlight = { calls += "highlight" },
                        onTools = { calls += "tools" },
                        onCopy = { calls += if (it) "markdown" else "text" },
                        onRemove = { calls += "remove" },
                        onAssign = { calls += it.orEmpty() },
                        onCreate = { calls += "create" }
                    )
                }
            }
        }
        compose.onNodeWithTag("favorite_reply_271").performClick()
        compose.onNodeWithText("Highlight").assertIsDisplayed().performClick()
        compose.runOnIdle { cardWidth = 272.dp }
        compose.onNodeWithText("Highlight").assertDoesNotExist()
        compose.onNodeWithContentDescription("Highlight").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Tool activity").assertIsDisplayed().performClick()
        compose.onNodeWithTag("favorite_copy").performClick()
        compose.onNodeWithText("Plain text").performClick()
        compose.onNodeWithTag("favorite_copy").performClick()
        compose.onNodeWithText("Markdown").performClick()
        compose.onNodeWithContentDescription("Assign to folder").performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithContentDescription("Remove from favorites").performClick()
        compose.runOnIdle { assertEquals(listOf("open", "highlight", "highlight", "tools", "text", "markdown", "Work", "remove"), calls) }
    }

    @Test fun blankSnippetsEnableHighlightOnlyForReadableAnswers() {
        val snippet = MessageV2(chatId = 193, id = 271, content = "", platformType = "one", isFavorite = true)
        val file = ChatAttachment("", "", "Notes.pdf", "application/pdf", 12L)
        var request by mutableStateOf(snippet)
        compose.setContent {
            MaterialTheme {
                FavoriteReplyCard(
                    message = request,
                    platform = "Profile",
                    group = null,
                    groups = listOf("All"),
                    highlights = FavoriteHighlights(),
                    loadPreview = { message ->
                        val text = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Answer")
                        val full = when {
                            message.activeRevisionIndex >= 0 -> message.copy(revisions = listOf(AssistantRevision("", createdAt = 1)))
                            message.id == snippet.id -> message.copy(attachments = listOf(file))
                            else -> message.copy(timeline = listOf(text))
                        }
                        FavoritePreview(full, true)
                    },
                    onOpen = {},
                    onHighlight = {},
                    onTools = {},
                    onCopy = {},
                    onRemove = {},
                    onAssign = {},
                    onCreate = {}
                )
            }
        }
        compose.onNodeWithText("Highlight").assertDoesNotExist()
        compose.onNodeWithContentDescription("Highlight").assertDoesNotExist()
        compose.onNodeWithTag("favorite_copy").assertDoesNotExist()
        compose.runOnIdle { request = snippet.copy(id = 272) }
        compose.waitUntil(5_000L) { compose.onAllNodesWithText("Highlight").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Highlight").assertIsDisplayed()
        compose.runOnIdle { request = snippet.copy(id = 272, activeRevisionIndex = 0, content = "Previous snippet") }
        compose.onNodeWithText("Highlight").assertDoesNotExist()
        compose.onNodeWithContentDescription("Highlight").assertDoesNotExist()
        compose.onNodeWithTag("favorite_copy").assertDoesNotExist()
    }

    @Test fun fileOnlyReaderShowsTheAttachmentWithoutEmptyTextActions() {
        val file = ChatAttachment("", "", "Notes.pdf", "application/pdf", 12L)
        val reply = MessageV2(chatId = 193, id = 271, content = "", platformType = "one", isFavorite = true, attachments = listOf(file))
        compose.setContent {
            MaterialTheme {
                FavoriteReplyContent(
                    message = reply,
                    persistent = true,
                    tools = emptyList(),
                    startHighlight = true,
                    startTools = false,
                    settings = AppFeatureSettings(),
                    originalSource = null,
                    loadCombinedBlocks = { _, _, _ -> emptyList() }
                )
            }
        }
        compose.onNodeWithContentDescription("Notes.pdf").assertIsDisplayed()
        compose.onNodeWithTag("favorite_empty_reply").assertDoesNotExist()
        compose.onNodeWithTag("response_highlight_start").assertDoesNotExist()
        compose.onNodeWithTag("favorite_copy").assertDoesNotExist()
        compose.onNodeWithTag("favorite_tool_highlighter").assertIsDisplayed()
    }

    @Test fun filteredCardOpensTheMatchingColourEvenWhenItWasInOverflow() {
        val inks = (1..6).map { FavoriteInk(0xff900000.toInt() + it, "Custom $it", it) }
        val palette = favoritePalette(inks + inks.first())
        val taps = mutableListOf<Int?>()
        val reply = MessageV2(chatId = 193, id = 271, content = "Snippet", platformType = "one", isFavorite = true)
        compose.setContent {
            MaterialTheme {
                var filter by remember { mutableStateOf<Int?>(inks.last().color) }
                Column {
                    FavoritePaletteHeader(if (filter == null) 2 else 1, null, palette, filter) { filter = it }
                    FavoriteReplyCard(
                        message = reply,
                        platform = "Profile",
                        group = null,
                        groups = listOf("All"),
                        loadPreview = { error("Filtering should reuse the loaded colours") },
                        highlights = FavoriteHighlights(inks),
                        filter = filter,
                        onIsolate = { taps += it },
                        onOpen = { taps.add(null) },
                        onHighlight = {},
                        onTools = {},
                        onCopy = {},
                        onRemove = {},
                        onAssign = {},
                        onCreate = {}
                    )
                }
            }
        }
        compose.onNodeWithText("1 reply  ·  6 highlights").assertIsDisplayed()
        compose.onNodeWithContentDescription("Isolate Custom 6, 6 highlights").assertIsSelected().assertIsDisplayed().performClick()
        compose.onNodeWithText("Snippet", useUnmergedTree = true).performTouchInput { click() }
        compose.onNodeWithContentDescription("Isolate Custom 1, 1 highlight").performClick()
        compose.onNodeWithTag("favorite_ink_menu").performClick()
        compose.onNodeWithText("2 replies  ·  22 highlights").assertIsDisplayed()
        compose.onNodeWithContentDescription("Isolate Custom 6, 6 highlights").assertDoesNotExist()
        compose.onNodeWithText("Snippet", useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(inks.last().color, inks.last().color, inks.first().color, null), taps) }
    }

    @Test fun sameNamedColoursAreDistinctInFiltersActiveChipAndCardActions() {
        val inks = listOf(FavoriteInk(0xFF138C78.toInt(), "Mint", 1), FavoriteInk(0xFF138C79.toInt(), "Mint", 1))
        val taps = mutableListOf<Int?>()
        compose.setContent {
            MaterialTheme {
                var filter by remember { mutableStateOf<Int?>(null) }
                Column {
                    FavoritePaletteHeader(1, null, inks, filter) {
                        filter = it
                        taps += it
                    }
                    FavoriteInkRow(271, inks, inks.firstOrNull { it.color == filter }) { taps += it }
                }
            }
        }
        val menu = compose.onNodeWithTag("favorite_ink_menu")
        menu.performClick()
        compose.onNodeWithContentDescription("Filter #138C78 · Mint, 1 highlight").assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter #138C79 · Mint, 1 highlight").performClick()
        menu.assertTextContains("#138C79 · Mint")
        compose.onNodeWithContentDescription("Isolate #138C79 · Mint, 1 highlight").assertIsSelected().performClick()
        compose.onNodeWithContentDescription("Isolate #138C78 · Mint, 1 highlight").performClick()
        menu.performClick()
        compose.runOnIdle { assertEquals(listOf(inks.last().color, inks.last().color, inks.first().color, null), taps) }
    }

    @Test fun customSwatchesOpenTheCorrectColourAndFiltersCanBeCleared() {
        val inks = (1..6).map { FavoriteInk(0xff900000.toInt() + it, "Custom $it", it) }
        val taps = mutableListOf<Int?>()
        compose.setContent {
            MaterialTheme {
                var filter by remember { mutableStateOf<Int?>(null) }
                Column {
                    FavoritePaletteHeader(1, null, inks, filter) {
                        filter = it
                        taps += it
                    }
                    FavoriteInkRow(271, inks) { taps += it }
                }
            }
        }
        compose.onNodeWithContentDescription("Show all highlight colours").performClick()
        compose.onNodeWithContentDescription("Isolate Custom 6, 6 highlights").assertIsDisplayed().performClick()
        compose.onNodeWithTag("favorite_ink_menu").performClick()
        compose.onNodeWithContentDescription("Filter Custom 1, 1 highlight").performClick()
        compose.onNodeWithTag("favorite_ink_menu").performClick()
        compose.runOnIdle { assertEquals(listOf(inks.last().color, inks.first().color, null), taps) }
    }
}
