package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchTarget
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w480dp-h1000dp-mdpi")
@OptIn(ExperimentalTestApi::class)
class BoundedAssistantDocumentTransitionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longOrdinaryResponseUsesInlinePagesRatherThanNestedDocumentViewport() {
        val answer = List(90) { "Paragraph ${it + 1}. " + "A useful explanation. ".repeat(4) }.joinToString("\n\n")
        compose.setContent {
            MaterialTheme {
                BoundedInlineAssistantDocument(
                    identity = "ordinary-long-answer",
                    text = answer,
                    wording = null,
                    proseColor = null
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onNodeWithTag("inline_assistant_document").isDisplayed()
        }
        compose.onNodeWithTag("combined_document").assertDoesNotExist()
    }

    @Test fun longAnswerOnlyComposesPagesNearTheViewportAndReopensThemWhenScrolling() {
        val answer = "START_PAGE\n\n" + "Some ordinary prose for this paragraph. ".repeat(420) + "\n\nEND_PAGE"
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Before answer")
                    BoundedInlineAssistantDocument(
                        identity = "paged",
                        text = answer,
                        wording = null,
                        proseColor = null,
                        articleCards = { block ->
                            if (block.contains("START_PAGE")) Text("First page mounted")
                            if (block.contains("END_PAGE")) Text("Last page mounted")
                        }
                    )
                    Text("After answer")
                }
            }
        }
        fun awaitPage(label: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        awaitPage("First page mounted")
        compose.onNodeWithText("Last page mounted").assertDoesNotExist()
        compose.onNodeWithText("After answer").performScrollTo()
        awaitPage("Last page mounted")
        compose.onNodeWithText("First page mounted").assertDoesNotExist()
        compose.onNodeWithText("Before answer").performScrollTo()
        awaitPage("First page mounted")
        compose.onNodeWithText("Last page mounted").assertDoesNotExist()
    }

    @Test fun archivedSearchWaitsForPlacementBeforeRevealingTheRequestedPage() {
        val scroll = ScrollState(0)
        val body = "An archived paragraph. ".repeat(40)
        val reference = CombinedManifestReference("document", "run", "revision", 11040, 12, researchHash(body.repeat(12)))
        val target = ConversationSearchTarget(messageId = 1, documentId = reference.id, block = 9)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalConversationSearchTarget provides target) {
                    Column(Modifier.verticalScroll(scroll)) {
                        BoundedAssistantDocument(
                            identity = "archive",
                            reference = reference,
                            loadBlocks = { _, first, count ->
                                (first until minOf(first + count, reference.blockCount)).map { index ->
                                    CombinedDocumentBlock(index, body.length * index, body, researchHash(body), emptyList())
                                }
                            },
                            wording = null,
                            proseColor = null
                        )
                    }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onNodeWithTag("combined_document").isDisplayed() && scroll.value > 0
        }
    }

    @Test fun changedRevisionHidesTheOldPageUntilTheNewBoundedReadCompletes() {
        var reference by mutableStateOf(CombinedManifestReference("document", "run", "old", 8, 1, researchHash("old page")))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                BoundedAssistantDocument(
                    identity = "same-bubble",
                    reference = reference,
                    loadBlocks = { selected, first, count ->
                        assertEquals(0, first)
                        assertEquals(4, count)
                        reads += selected.revisionId
                        if (selected.revisionId == "new") {
                            entered.complete(Unit)
                            release.await()
                        }
                        val text = "${selected.revisionId} page"
                        listOf(CombinedDocumentBlock(0, 0, text, researchHash(text), emptyList()))
                    },
                    wording = null,
                    proseColor = null,
                    articleCards = { Text("loaded:$it") }
                )
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("loaded:old page").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { reference = reference.copy(revisionId = "new", bodyDigest = researchHash("new page")) }
        // Lazy item recomposition also needs Android layout; an external deferred
        // predicate alone does not drain Robolectric's pending platform work.
        compose.waitForIdle()
        compose.waitUntil(5_000) { entered.isCompleted }
        compose.onNodeWithText("loaded:old page").assertDoesNotExist()
        compose.onNodeWithText("loaded:new page").assertDoesNotExist()
        release.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("loaded:new page").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("loaded:old page").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("old", "new"), reads) }
    }
}
