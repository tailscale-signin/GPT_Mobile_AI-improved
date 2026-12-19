package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTranscriptControllerTest {
    @Test fun navigatingThousandsOfTurnsKeepsOnlyThreePagesAndOverlapsBothDirections() = runTest {
        var first = 2000
        val controller = ConversationTranscriptController(backgroundScope, { 7 }, { first }, { _, anchor, overlap -> anchor + overlap }, { _, end, count -> end + count }, { error(it) })
        controller.older()
        assertEquals(80, controller.window.value.turns)
        controller.older()
        assertEquals(120, controller.window.value.turns)
        repeat(40) {
            controller.older()
            runCurrent()
            assertEquals(first + 79, controller.window.value.end)
            assertEquals(120, controller.window.value.turns)
            first -= 40
        }
        val oldEnd = controller.window.value.end!!
        controller.newer()
        runCurrent()
        assertEquals(oldEnd + 40, controller.window.value.end)
        assertEquals(120, controller.window.value.turns)
        controller.latest()
        assertEquals(40, controller.window.value.turns)
        assertNull(controller.window.value.end)
        assertEquals(1, controller.window.value.latestJump)
    }

    @Test fun delayedDatabaseReadCannotReplaceLatestOrAnotherConversation() = runTest {
        val result = CompletableDeferred<Int?>()
        var chat = 7
        val controller = ConversationTranscriptController(backgroundScope, { chat }, { 100 }, { _, _, _ -> result.await() }, { _, _, _ -> result.await() }, { error(it) })
        controller.window.value = TranscriptWindow(120, 220)
        controller.older()
        runCurrent()
        controller.latest()
        result.complete(179)
        runCurrent()
        assertNull(controller.window.value.end)
        controller.window.value = TranscriptWindow(120, 220)
        controller.newer()
        chat = 8
        runCurrent()
        assertEquals(220, controller.window.value.end)
    }

    @Test fun delayedReadFailuresCannotPublishIntoAnotherConversation() = runTest {
        val notices = mutableListOf<String>()
        for (older in listOf(true, false)) {
            val result = CompletableDeferred<Int?>()
            var chat = 7
            val controller = ConversationTranscriptController(backgroundScope, { chat }, { 100 }, { _, _, _ -> result.await() }, { _, _, _ -> result.await() }, notices::add)
            val page = TranscriptWindow(120, 220)
            controller.window.value = page
            if (older) controller.older() else controller.newer()
            runCurrent()
            chat = 8
            result.completeExceptionally(java.io.IOException("The previous conversation read failed"))
            runCurrent()
            assertEquals(page, controller.window.value)
        }
        assertEquals(emptyList<String>(), notices)
    }

    @Test fun delayedReadFailuresCannotPublishAfterReturningToLatestOrChangingPage() = runTest {
        val notices = mutableListOf<String>()
        for (older in listOf(true, false)) {
            for (latest in listOf(true, false)) {
                val result = CompletableDeferred<Int?>()
                val controller = ConversationTranscriptController(backgroundScope, { 7 }, { 100 }, { _, _, _ -> result.await() }, { _, _, _ -> result.await() }, notices::add)
                controller.window.value = TranscriptWindow(120, 220)
                if (older) controller.older() else controller.newer()
                runCurrent()
                if (latest) controller.latest() else controller.window.value = TranscriptWindow(120, 260)
                val destination = controller.window.value
                result.completeExceptionally(java.io.IOException("The previous page read failed"))
                runCurrent()
                assertEquals(destination, controller.window.value)
            }
        }
        assertEquals(emptyList<String>(), notices)
    }

    @Test fun currentConversationAndPageStillReportReadFailures() = runTest {
        val notices = mutableListOf<String>()
        for (older in listOf(true, false)) {
            val result = CompletableDeferred<Int?>()
            val controller = ConversationTranscriptController(backgroundScope, { 7 }, { 100 }, { _, _, _ -> result.await() }, { _, _, _ -> result.await() }, notices::add)
            val page = TranscriptWindow(120, 220)
            controller.window.value = page
            if (older) controller.older() else controller.newer()
            runCurrent()
            result.completeExceptionally(java.io.IOException("The current page read failed"))
            runCurrent()
            assertEquals(page, controller.window.value)
        }
        assertEquals(listOf("Older messages could not be loaded. Try again.", "Newer messages could not be loaded. Try again."), notices)
    }

    @Test fun returningToTailKeepsBoundAndResponseSelectionsSurvivePageEviction() = runTest {
        val controller = ConversationTranscriptController(backgroundScope, { 7 }, { 100 }, { _, _, _ -> null }, { _, _, _ -> null }, { error(it) })
        controller.window.value = TranscriptWindow(120, 220)
        controller.newer()
        runCurrent()
        assertNull(controller.window.value.end)
        assertEquals(120, controller.window.value.turns)
        val selections = ConversationSelectionMemory()
        selections.retain(listOf(1, 2), listOf(3, 4))
        selections.retain(listOf(3, 4), listOf(1, 2))
        assertEquals(listOf(3, 4), selections.restore(listOf(1, 2)))
        selections.retain((10..300).toList(), List(291) { 5 })
        assertEquals(listOf(0, 5), selections.restore(listOf(1, 300)))
    }

    @Test fun importedDisplayTimestampsDoNotChangeTheOlderIdBoundary() = runTest {
        val users = (121..240).map { id -> dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(id = id, content = "Prompt", platformType = null, createdAt = if (id == 200) 1 else id.toLong()) }.sortedBy { it.createdAt }
        assertEquals(200, users.first().id)
        val controller = ConversationTranscriptController(backgroundScope, { 7 }, { oldestTranscriptUserId(users) }, { _, first, overlap -> first + overlap }, { _, _, _ -> null }, { error(it) })
        controller.window.value = TranscriptWindow(120)
        controller.older()
        runCurrent()
        assertEquals(200, controller.window.value.end)
        assertEquals(121, oldestTranscriptUserId(users))
    }
}
