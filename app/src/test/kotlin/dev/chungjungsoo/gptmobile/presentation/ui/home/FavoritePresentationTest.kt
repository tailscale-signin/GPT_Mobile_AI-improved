package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.agent.COMBINED_RECOVERY_MARKER
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.highlightEditIndex
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedSourceReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.resetActiveRevision
import dev.chungjungsoo.gptmobile.data.database.entity.snapshotLatestAssistantRevision
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritePresentationTest {
    private val saved = MessageV2(id = 17, chatId = 8, linkedMessageId = 7, content = "First answer", platformType = "gateway:one", currentRunId = "run:1", isFavorite = true)
    private val mark = ResponseMark("a".repeat(43), 0, 2, 0xff8ee8dd.toInt(), "Mint", 30)

    private fun store(root: File, reply: MessageV2) =
        ResponseHighlightStore.forResponse(root, reply.chatId, reply.favoriteResponseIdentity(), reply.effectiveRunId(), reply.highlightEditIndex())

    @Test fun archivedSnippetResolvesItsOwnRunWhileRetryKeepsTheLatestSlot() = runBlocking {
        val root = Files.createTempDirectory("favorite-retry").toFile()
        try {
            val retry = saved.copy(currentRunId = "run:2", content = "Retry", revisions = listOf(AssistantRevision(saved.content, createdAt = 1, runId = saved.currentRunId)))
            val selected = retry.copy(activeRevisionIndex = 0)
            val snippet = selected.copy(revisions = emptyList(), content = "Saved reply")
            store(root, saved).save(emptyList(), listOf(mark))
            store(root, retry).save(emptyList(), listOf(mark.copy(color = 0xffff0000.toInt(), label = "Red")))
            var reads = 0
            val result = readFavoriteHighlights(root, snippet) {
                reads++
                FavoritePreview(selected, true)
            }
            assertEquals(1, reads)
            assertEquals("Mint", result.inks.single().label)
            assertEquals("Red", readFavoriteHighlights(root, retry) { FavoritePreview(retry, true) }.inks.single().label)
            assertTrue(readFavoriteHighlights(root, saved) { FavoritePreview(retry, true) }.inks.isEmpty())
            assertFalse(selected.matchesFavoriteVersion(retry))
            assertFalse(snippet.matchesFavoriteVersion(snippet))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun editingAReplyTwiceKeepsTheColoursOfEachVersionSeparateWithTheSameRun() = runBlocking {
        val root = Files.createTempDirectory("favorite-edits").toFile()
        try {
            fun MessageV2.edited(text: String) = copy(
                content = text,
                revisions = listOf(requireNotNull(snapshotLatestAssistantRevision())) + revisions
            ).resetActiveRevision()
            suspend fun palette(full: MessageV2) = readFavoriteHighlights(root, full.copy(revisions = emptyList())) {
                FavoritePreview(full, true)
            }.inks.map { it.label }

            val firstEdit = saved.edited("First edit")
            val secondEdit = firstEdit.edited("Second edit")
            store(root, saved).save(emptyList(), listOf(mark))
            assertTrue(palette(firstEdit).isEmpty())
            val red = mark.copy(color = 0xffff0000.toInt(), label = "Red")
            store(root, firstEdit).save(emptyList(), listOf(red))
            assertTrue(palette(secondEdit).isEmpty())
            assertEquals(listOf("Red"), palette(secondEdit.copy(activeRevisionIndex = 0)))
            assertEquals(listOf("Mint"), palette(secondEdit.copy(activeRevisionIndex = 1)))
            store(root, firstEdit).save(listOf(red), emptyList())
            assertTrue(palette(secondEdit.copy(activeRevisionIndex = 0)).isEmpty())
            assertEquals(listOf("Mint"), palette(secondEdit.copy(activeRevisionIndex = 1)))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun aMarkMadeOnlyOnTheEditedVersionIsFoundFromTheLatestSnippet() = runBlocking {
        val root = Files.createTempDirectory("favorite-latest-edit").toFile()
        try {
            for (original in listOf(saved, saved.copy(id = 18, currentRunId = null))) {
                val edited = original.copy(content = "Edited", revisions = listOf(requireNotNull(original.snapshotLatestAssistantRevision())))
                store(root, edited).save(emptyList(), listOf(mark))
                val snippet = edited.copy(revisions = emptyList())
                val info = readFavoriteHighlights(root, snippet) { FavoritePreview(edited, true) }
                assertEquals(mark.color, info.inks.single().color)
                val archived = readFavoriteHighlights(root, snippet.copy(activeRevisionIndex = 0)) {
                    FavoritePreview(edited.copy(activeRevisionIndex = 0), true)
                }
                assertTrue(archived.inks.isEmpty())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun archivedCombinedReplyRetainsItsStoredBlockFramingAndPalette() {
        val manifest = CombinedManifestReference("document", "run:1", "revision", 20, 2, "digest", materialized = true)
        val historical = AssistantRevision("Original answer", createdAt = 1, runId = "run:1", combinedManifest = manifest)
        val selected = saved.copy(activeRevisionIndex = 0, currentRunId = "run:2", revisions = listOf(historical), combinedManifest = manifest.copy(id = "other"))
        val answer = selected.favoritePresentation(github = false)
        assertEquals("Original answer", answer.text)
        assertEquals(manifest, answer.manifest)
        val info = summarizeFavoriteHighlights(selected.copy(revisions = emptyList()), FavoritePreview(selected, true)) { listOf(mark.copy(block = 1)) }
        assertNull(info.preview)
        assertEquals(mark.color, info.inks.single().color)
    }

    @Test fun retainedContributorBelongsToOneUserTurnAndRun() {
        val document = CombinedSourceReference("synthesis", "payload", 1, 12, "digest")
        val source = CombinedModelResponse("gateway:one", "A", content = saved.content, attemptId = saved.currentRunId, originalDocument = document)
        val combined = saved.copy(id = 18, combinedSources = listOf(source))
        assertEquals(source, saved.favoriteContributor(combined))
        assertNull(saved.favoriteContributor(combined.copy(chatId = 10)))
        assertNull(saved.favoriteContributor(combined.copy(linkedMessageId = 33)))
        assertNull(saved.copy(currentRunId = "retry").favoriteContributor(combined))
    }

    @Test fun inlineCombinedRecoveryDoesNotShiftTheVisibleMarkdownOrLeakIntoTheTimeline() {
        val body = "<!-- chat_subject: Hello -->\nAnswer\n$COMBINED_RECOVERY_MARKER\nRecovery"
        val combined = saved.copy(content = body, currentRunId = "combined-synthesis:1", timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, body)))
        val answer = combined.favoritePresentation(github = false)
        assertTrue(answer.combined)
        assertEquals("Answer", answer.text)
        assertEquals("Answer", answer.timeline.single().content)
    }

    @Test fun githubUsesPublicProgressAndPrefersTheFinalAnswer() {
        val progress = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "Checked the renderer.", progressCheckpoint = true, modelAuthored = true)
        val delegated = progress.copy(content = "Internal task", delegatedTool = true)
        val pending = saved.copy(content = "", timeline = listOf(progress, delegated))
        val label = pending.favoritePresentation(github = true)
        assertEquals(progress.content, label.timeline.single().content)
        assertTrue(label.progressOnly)
        assertFalse(label.hasHighlightableContent)
        assertEquals(FavoriteActions(false, false), label.actions(null, null))
        val complete = pending.copy(content = "<!-- chat_subject: Rendering -->\nChanges verified.")
        val answer = complete.favoritePresentation(github = true)
        assertEquals("Changes verified.", answer.text)
        assertTrue(answer.timeline.isEmpty())
    }

    @Test fun progressAndRevisionSnippetsWaitForTheSelectedAnswerBeforeShowingTextActions() {
        val ticker = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Working on the renderer", statusSummary = true)
        val progress = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "Checking layout", progressCheckpoint = true, modelAuthored = true)
        val github = saved.copy(content = ticker.content, timeline = listOf(ticker, progress))
        assertFalse(github.copy(timeline = emptyList()).hasImmediateFavoriteText(github = true))
        assertEquals(FavoriteActions(false, false), github.favoritePresentation(true).actions(null, null))
        val revision = saved.copy(activeRevisionIndex = 0, revisions = listOf(AssistantRevision("", createdAt = 1)))
        assertFalse(revision.copy(revisions = emptyList()).hasImmediateFavoriteText(github = false))
        assertEquals(FavoriteActions(false, false), revision.favoritePresentation(false).actions(null, null))
        assertFalse(saved.copy(content = "Saved reply · open to read").hasImmediateFavoriteText(github = false))
        assertTrue(saved.hasImmediateFavoriteText(github = false))
    }

    @Test fun restoredTimelineOffersTheMarkerForReadableTextOnly() {
        val part = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Saved answer")
        val restored = saved.copy(content = "", timeline = listOf(part))
        assertTrue(restored.favoritePresentation(false).hasHighlightableContent)
        val status = restored.copy(timeline = listOf(part.copy(statusSummary = true)))
        assertFalse(status.favoritePresentation(false).hasHighlightableContent)
    }

    @Test fun controlTextRemainsReadableWithoutOfferingAMarkerForTheAggregate() {
        val part = AssistantTimelineItem(AssistantTimelineItemType.TEXT, saved.content)
        val control = part.copy(statusSummary = true)
        for (item in listOf(control, part.copy(progressCheckpoint = true), part.copy(delegatedTool = true))) {
            val message = saved.copy(timeline = listOf(item))
            val presentation = message.favoritePresentation(false)
            assertFalse(message.hasImmediateFavoriteText(github = false))
            assertFalse(presentation.hasHighlightableContent)
            assertEquals(FavoriteActions(false, true), presentation.actions(null, null))
            assertEquals(saved.content, favoriteCopyText(presentation, null, markdown = true))
        }
        val voice = saved.copy(content = "<details>Visible</details>", timeline = listOf(control))
        assertEquals(FavoriteActions(false, true), voice.favoritePresentation(false).actions(requireNotNull(voice.favoriteVoiceDetails()), null))
        val cleaned = saved.copy(content = "<think>Private</think>Visible", timeline = listOf(control))
        assertFalse(cleaned.favoritePresentation(false).hasHighlightableContent)
        val legacy = AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER)
        for (timeline in listOf(emptyList(), listOf(legacy, control), listOf(control, part))) {
            val answer = saved.copy(timeline = timeline)
            assertTrue(answer.hasImmediateFavoriteText(github = false))
            assertTrue(answer.favoritePresentation(false).hasHighlightableContent)
        }
        val manifest = CombinedManifestReference("document", "run:1", "revision", 20, 2, "digest", materialized = true)
        assertTrue(saved.copy(timeline = listOf(control), combinedManifest = manifest).favoritePresentation(false).hasHighlightableContent)
    }

    @Test fun aReaderOrPendingOpenMustStillOwnTheVisibleSavedVersion() {
        val room = ChatRoomV2(id = saved.chatId, title = "Attached")
        val snippet = saved.copy(content = "First")
        val reply = FavoritePreview(saved, true)
        val page = listOf(snippet)
        assertTrue(reply.isCurrentFavorite(snippet, page))
        val locked = page.visibleFavorites(setOf(room.id), listOf(room.copy(privacyModeLocked = true)))
        assertFalse(reply.isCurrentFavorite(snippet, locked))
        assertFalse(reply.isCurrentFavorite(snippet, emptyList()))
        assertFalse(reply.isCurrentFavorite(snippet, listOf(snippet.copy(currentRunId = "retry"))))
        assertFalse(reply.isCurrentFavorite(snippet, listOf(snippet.copy(activeRevisionIndex = 0))))
        assertFalse(reply.isCurrentFavorite(snippet, listOf(snippet.copy(content = "Edited"))))
        assertFalse(FavoritePreview(saved.copy(currentRunId = "retry"), true).isCurrentFavorite(snippet, page))
    }

    @Test fun explicitlyStarredGatewayRepliesKeepTheirOrderAndHidePrivateOrMissingRooms() {
        val room = ChatRoomV2(id = saved.chatId, title = "Attached")
        val second = saved.copy(id = 16, chatId = 6)
        val page = listOf(saved, saved.copy(id = 12, isFavorite = false), second)
        val attached = setOf(room.id)
        assertEquals(listOf(saved, second), page.visibleFavorites(attached, listOf(room)))
        listOf(room.copy(privacyModeLocked = true), room.copy(privacyModeEnabled = true), room.copy(isTemporary = true), null).forEach {
            assertEquals(listOf(second), page.visibleFavorites(attached, listOfNotNull(it)))
        }
    }
}
