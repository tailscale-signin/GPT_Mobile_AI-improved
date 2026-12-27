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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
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
