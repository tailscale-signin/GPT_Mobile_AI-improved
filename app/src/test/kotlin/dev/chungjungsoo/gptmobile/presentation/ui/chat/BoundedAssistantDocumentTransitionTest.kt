package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchTarget
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.diagnostics.RenderingEffectDiagnostics
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun aPagedLegacyImageNeverShowsItsUriAndRendersOnceOnCompletion() {
        val rectangles = "%3Crect x='1' y='2' width='35' height='14' fill='%230099aa'/%3E".repeat(80)
        val answer = "Example\n\n![Test artwork](data:image/svg+xml,%3Csvg width='160' height='60'%3E$rectangles%3C/svg%3E)"
        assertTrue(answer.length > INLINE_RESPONSE_RENDER_CHARACTERS)
        var live by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                BoundedInlineAssistantDocument(
                    identity = "legacy-preview",
                    text = if (live) answer.dropLast(1) else answer,
                    wording = null,
                    proseColor = null,
                    streaming = live
                )
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(LegacyImageProjection.PENDING, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("%3Crect", substring = true).assertDoesNotExist()
        compose.runOnIdle { live = false }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Test artwork").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("data:image", substring = true).assertDoesNotExist()
        compose.onNodeWithText("%3Crect", substring = true).assertDoesNotExist()
    }

    @Test fun firstLivePageRetainsThePreviewHeightWhileFramesLoad() {
        val body = "A short sentence. ".repeat(250).take(INLINE_RESPONSE_RENDER_CHARACTERS) + "Z"
        val heights = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().height(480.dp).verticalScroll(rememberScrollState())) {
                    Box(Modifier.onSizeChanged { heights += it.height }) {
                        BoundedInlineAssistantDocument(
                            identity = "boundary",
                            text = body,
                            wording = null,
                            proseColor = null,
                            streaming = true,
                            articleCards = { block -> if (block == "Z") Text("Tail mounted") }
                        )
                    }
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Tail mounted").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle {
            assertTrue("First frame must contain the preview, not just a spinner", heights.first() > 24)
            assertTrue("Framing must not collapse the reply: $heights", heights.all { it >= heights.first() })
        }
    }

    @Test fun growingPastTwoPagesAndClosingACodeFenceKeepTheSamePageCompositions() {
        val pageEnd = ASSISTANT_RENDER_PAGE_CHARACTERS - 1
        var text by mutableStateOf("```kotlin\n".padEnd(pageEnd, 'a') + "\n" + "second".padEnd(pageEnd, 'b') + "\n")
        val mounts = mutableMapOf<String, Int>()
        compose.setContent {
            MaterialTheme {
                BoundedInlineAssistantDocument(
                    identity = "code",
                    text = text,
                    wording = null,
                    proseColor = null,
                    streaming = true,
                    articleCards = { block ->
                        val id = block.substringBefore('\n').take(6)
                        DisposableEffect(id) {
                            mounts[id] = mounts.getOrDefault(id, 0) + 1
                            onDispose {}
                        }
                        Text("mounted:$id:${block.length}")
                    }
                )
            }
        }
        fun awaitPage(label: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("mounted:$label").fetchSemanticsNodes().isNotEmpty() }
        }
        awaitPage("second:$ASSISTANT_RENDER_PAGE_CHARACTERS")
        compose.runOnIdle { text += "third" }
        awaitPage("third:5")
        compose.runOnIdle { text += "\n```" }
        awaitPage("third:9")
        compose.runOnIdle {
            assertEquals(1, mounts["second"])
            assertEquals(1, mounts["third"])
        }
    }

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
            compose.onAllNodesWithTag("inline_assistant_document").fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithTag("inline_assistant_document").isDisplayed()
        }
        compose.onNodeWithTag("combined_document").assertDoesNotExist()
    }

    @Test fun longAnswerOnlyComposesPagesNearTheViewportAndReopensThemWhenScrolling() {
        val answer = "START_PAGE\n\n" + "Some ordinary prose for this paragraph. ".repeat(420) + "\n\nEND_PAGE"
        compose.setContent {
            MaterialTheme {
                // Robolectric fonts can fit this entire answer in one window. Give each
                // mounted page real vertical space so the first and last cannot both fit.
                Column(Modifier.fillMaxWidth().height(480.dp).verticalScroll(rememberScrollState())) {
                    Text("Before answer")
                    BoundedInlineAssistantDocument(
                        identity = "paged",
                        text = answer,
                        wording = null,
                        proseColor = null,
                        articleCards = { block ->
                            Box(Modifier.fillMaxWidth().height(280.dp)) {
                                if (block.contains("START_PAGE")) Text("First page mounted")
                                if (block.contains("END_PAGE")) Text("Last page mounted")
                            }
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

    @Test fun splittingAnAnswerIntoResearchPassagesDoesNotLeaveAnEmptyFrame() {
        val heights = mutableListOf<Int>()
        val passages = listOf("First source", "Second source")
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().onSizeChanged { heights += it.height }) {
                    passages.forEachIndexed { index, text ->
                        ChatMarkdown(
                            content = text,
                            contentIdentity = "delivered:$index",
                            previewWhileFormatting = true,
                            animateStreaming = false
                        )
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText(passages.last()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle {
            assertTrue("Expected text in every layout: $heights", heights.isNotEmpty() && heights.all { it > 0 })
            assertFalse(RenderingEffectDiagnostics.snapshot().contains("STREAMING_FADE"))
        }
    }

    @Test fun aNewCombinedDocumentFadesOnceAndAnArchivedCopyDoesNotReplay() {
        val text = "Combined answer"
        val reference = CombinedManifestReference("doc", "run", "revision", text.length, 1, researchHash(text))
        var published by mutableStateOf(false)
        var turn by mutableStateOf(1)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                val delivery = rememberGhostDelivery(turn, pending = !published, hasText = published)
                CompositionLocalProvider(LocalGhostDelivery provides delivery) {
                    if (published) {
                        BoundedAssistantDocument(
                            identity = turn,
                            reference = reference,
                            loadBlocks = { _, _, _ -> listOf(CombinedDocumentBlock(0, 0, text, researchHash(text), emptyList())) },
                            wording = null,
                            proseColor = null,
                            articleCards = { Text("Loaded $turn") }
                        )
                    }
                }
            }
        }
        fun awaitDocument() {
            compose.waitUntil(5000) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodesWithText("Loaded $turn").fetchSemanticsNodes().isNotEmpty()
            }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        fun fading() = RenderingEffectDiagnostics.snapshot().contains("STREAMING_FADE")
        compose.runOnIdle { published = true }
        awaitDocument()
        assertTrue(fading())
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertFalse(fading())
            turn = 2
        }
        awaitDocument()
        assertFalse(fading())
    }

    @Test fun archivedSearchWaitsForPlacementBeforeRevealingTheRequestedPage() {
        val scroll = ScrollState(0)
        val pages = List(12) { "Archive page ${it.toString().padStart(2, '0')}" }
        val body = pages.joinToString("")
        val reference = CombinedManifestReference("document", "run", "revision", body.length, pages.size, researchHash(body))
        val target = ConversationSearchTarget(messageId = 1, documentId = reference.id, block = 9)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalConversationSearchTarget provides target) {
                    Column(Modifier.fillMaxWidth().height(480.dp).verticalScroll(scroll)) {
                        BoundedAssistantDocument(
                            identity = "archive",
                            reference = reference,
                            loadBlocks = { _, first, count ->
                                (first until minOf(first + count, reference.blockCount)).map { index ->
                                    val page = pages[index]
                                    CombinedDocumentBlock(index, page.length * index, page, researchHash(page), emptyList())
                                }
                            },
                            wording = null,
                            proseColor = null,
                            // Keep the destination outside the initial viewport even with tiny test fonts.
                            articleCards = { page -> Text("loaded:$page", Modifier.fillMaxWidth().height(640.dp)) }
                        )
                    }
                }
            }
        }
        val destination = "loaded:${pages[target.block]}"
        compose.waitUntil(10_000) {
            compose.onNodeWithTag("combined_document").isDisplayed() &&
                scroll.value > 0 &&
                compose.onAllNodesWithText(destination).fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithText(destination).isDisplayed()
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
