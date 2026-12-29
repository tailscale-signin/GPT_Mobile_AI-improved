package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteHighlightsTest {
    private val snippet = MessageV2(id = 17, chatId = 8, content = "Cabin", platformType = "gateway:one", isFavorite = true)
    private val mint = 0xff8ee8dd.toInt()
    private val marks = listOf(
        ResponseMark("a".repeat(43), 0, 2, mint, "Mint", 30),
        ResponseMark("a".repeat(43), 3, 5),
        ResponseMark("b".repeat(43), 0, 5, mint, "Another name", 100)
    )

    @Test fun colourFilterWaitsForEachReplyAndReleasesWhenTheLastMatchIsGone() {
        val other = snippet.copy(id = 18)
        val page = listOf(snippet, other)
        val yellow = FavoriteHighlights(listOf(FavoriteInk(marks[1].color, "Yellow", 1)))
        val green = FavoriteHighlights(listOf(FavoriteInk(mint, "Mint", 2)))
        val results = mutableMapOf<Int, FavoriteHighlights>()
        fun selected() = favoriteInkResults(page, results, mint)
        assertEquals(FavoriteInkResults(emptyList(), mint, true), selected())
        results[other.id] = yellow
        assertEquals(FavoriteInkResults(emptyList(), mint, true), selected())
        assertEquals(FavoriteInkResults(page, null, false), favoriteInkResults(page, results, null))
        results[snippet.id] = green
        assertEquals(FavoriteInkResults(listOf(snippet), mint, false), selected())
        results.remove(other.id)
        assertEquals(FavoriteInkResults(listOf(snippet), mint, true), selected())
        results[other.id] = yellow
        results[snippet.id] = FavoriteHighlights()
        assertEquals(FavoriteInkResults(page, null, false), selected())
        val invalid = listOf(snippet.copy(id = 0), other.copy(chatId = 0))
        assertEquals(FavoriteInkResults(invalid, null, false), favoriteInkResults(invalid, emptyMap(), mint))
    }

    @Test fun anEmptyVoiceProjectionDoesNotExposeStaleColourLabels() {
        val hidden = FavoritePreview(snippet, true, voiceDetails = FavoriteVoiceDetails("", false))
        assertEquals(FavoriteHighlights(), summarizeFavoriteHighlights(snippet, hidden) { error("Must not open hidden ink") })
    }

    @Test fun allCustomColoursSurviveTheLongAnswerPreviewLimit() {
        val extra = (1..10).map { ResponseMark("c".repeat(43), it, it + 1, 0xff000000.toInt() + it, "Ink $it") }
        val info = summarizeFavoriteHighlights(snippet, FavoritePreview(snippet.copy(content = "x".repeat(5000)), true)) { marks + extra }
        assertNull(info.preview)
        assertEquals(12, info.inks.size)
        assertEquals(FavoriteInk(mint, "Mint", 2), info.inks.first())
        assertTrue(info.includes(extra.last().color))
        assertFalse(info.includes(0xfff48fb1.toInt()))
        assertTrue(info.includes(null))
        assertEquals(4, favoritePalette(info.inks + info.inks).first().count)
    }

    @Test fun boundedPreviewsKeepTheWholeColourPaletteEvenForLargeTimelines() {
        fun summarize(full: MessageV2) = summarizeFavoriteHighlights(snippet, FavoritePreview(full, true)) { marks }
        val line = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "a".repeat(128))
        val atLimit = snippet.copy(content = "a".repeat(4096), timeline = List(32) { line })
        val visible = summarize(atLimit)
        assertEquals(atLimit, visible.preview)
        listOf(
            atLimit.copy(content = "b".repeat(4097)),
            snippet.copy(timeline = List(33) { line.copy(content = "b") }),
            snippet.copy(timeline = listOf(line.copy(content = "b".repeat(4097))))
        ).forEach {
            val overBudget = summarize(it)
            assertNull(overBudget.preview)
            assertEquals(visible.inks, overBudget.inks)
        }
    }

    @Test fun staleRevisionDifferentMessageAndPrivateRepliesHaveNoColourMetadata() {
        val receipt = PrivacyProtectionReceipt.create(snippet.content, listOf(PrivacyProtectedRange(0, 5)))
        val protected = snippet.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, privacyProtection = receipt)))
        listOf(
            FavoritePreview(snippet.copy(id = 31), true),
            FavoritePreview(snippet.copy(chatId = 31), true),
            FavoritePreview(snippet.copy(activeRevisionIndex = 1), true),
            FavoritePreview(protected, true),
            FavoritePreview(snippet, false),
            null
        ).forEach { assertEquals(FavoriteHighlights(), summarizeFavoriteHighlights(snippet, it) { error("Invalid owners must not open mark files") }) }
    }

    @Test fun privateAndStaleSearchRowsCannotClaimALegacyFileBeforeTheOwnerOpensIt() = runBlocking {
        val root = Files.createTempDirectory("favorite-legacy").toFile()
        try {
            val latest = snippet.copy(currentRunId = "assistant:run")
            val legacy = ResponseHighlightStore(root, latest.chatId, latest.favoriteResponseIdentity())
            legacy.save(emptyList(), marks)
            val before = legacy.changes.value
            val receipt = PrivacyProtectionReceipt.create(latest.content, listOf(PrivacyProtectedRange(0, 5)))
            val protected = latest.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, privacyProtection = receipt)))
            listOf(
                null,
                FavoritePreview(latest, false),
                FavoritePreview(protected, true),
                FavoritePreview(latest.copy(currentRunId = "retry"), true),
                FavoritePreview(latest.copy(chatId = 100), true)
            ).forEach { rejected ->
                assertEquals(FavoriteHighlights(), readFavoriteHighlights(root, latest) { rejected })
                assertEquals(before, legacy.changes.value)
                assertEquals(marks, legacy.load())
            }
            val allowed = readFavoriteHighlights(root, latest) { FavoritePreview(latest, true) }
            assertEquals(2, allowed.inks.size)
            assertTrue(legacy.changes.value > before)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun savedColoursFollowChatEditsWithoutLookingUpUnmarkedReplies() = runBlocking {
        val root = Files.createTempDirectory("favorite-highlight").toFile()
        try {
            val store = ResponseHighlightStore.forResponse(root, snippet.chatId, "17:gateway:one:run:42:-1:", editIndex = 0)
            val updates = ResponseHighlightStore.changes(root, snippet.chatId)
            var reads = 0
            suspend fun read() = readFavoriteHighlights(root, snippet) {
                reads++
                FavoritePreview(snippet, true)
            }
            assertEquals(FavoriteHighlights(), read())
            assertEquals(0, reads)
            store.save(emptyList(), marks)
            assertEquals(1L, updates.value)
            assertEquals(2, read().inks.size)
            assertEquals(1, reads)
            store.save(marks, emptyList())
            assertEquals(2L, updates.value)
            assertEquals(FavoriteHighlights(), read())
            assertEquals(1, reads)
        } finally {
            root.deleteRecursively()
        }
    }
}
