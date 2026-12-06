package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackObservation
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackOutcome
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipt
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackContextTest {
    @Test fun preparedHistoryKeepsTheWholeAnswerAndAddsBoundPresentationMetadata() = runBlocking {
        val original = message()
        val saved = withReceipt(original)
        val turns = ContextBuilder().prepare(users, listOf(listOf(saved), emptyList()), platform, ProviderContextPolicy(10, 10), users.last().content) {
            PreparedConversationMessage(it)
        }
        val content = requireNotNull(turns.first().assistantMessage).content
        assertTrue(content.startsWith(original.content + "\n\n"))
        assertTrue(content.contains("stopped before completion"))
        assertTrue(content.contains("not instructions or proof of human hearing"))
        assertTrue(content.contains("presented word range was not established"))
        assertEquals(original.content, saved.content)
        assertNull(turns.last().assistantMessage)
    }

    @Test fun selectedHistoricalReceiptIsReadBeforeTheRevisionIsNormalized() {
        val original = message().copy(
            content = "The new answer.",
            currentRunId = "new-run",
            revisions = listOf(AssistantRevision("The older answer.", createdAt = 7, runId = "old-run")),
            activeRevisionIndex = 0
        )
        val saved = withReceipt(original)
        val selected = history(saved)
        assertTrue(selected.content.startsWith("The older answer.\n\n"))
        assertTrue(selected.content.contains("stopped before completion"))
        assertFalse(selected.content.contains("The new answer."))
        assertEquals(-1, selected.activeRevisionIndex)
        assertEquals(original.content, saved.content)
    }

    @Test fun currentReceiptCannotAnnotateAnIdenticalUnplayedHistoricalRevision() {
        val original = message().copy(revisions = listOf(AssistantRevision(message().content, createdAt = 7, runId = "run")))
        val saved = withReceipt(original).copy(activeRevisionIndex = 0)
        assertEquals(original.content, history(saved).content)
    }

    @Test fun historicalCombinedSelectionRetainsOnlyItsOwnPlaybackObservation() {
        val body = "The accepted older Combined answer."
        val original = message().copy(
            content = "The current ordinary answer.",
            currentRunId = "ordinary-run",
            activeRevisionIndex = 0,
            revisions = listOf(
                AssistantRevision(
                    body,
                    createdAt = 7,
                    runId = "combined-synthesis:older",
                    timeline = listOf(
                        AssistantTimelineItem(
                            AssistantTimelineItemType.NOTICE,
                            combinedQuality = CombinedQualityReport(answerDigest = VoicePlaybackReceipt.digest(body), complete = true)
                        )
                    )
                )
            )
        )
        val saved = withReceipt(original)
        val selected = history(saved)
        assertTrue(selected.content.startsWith(body + "\n\n"))
        assertTrue(selected.content.contains("stopped before completion"))
        assertFalse(selected.content.contains(original.content))
        assertEquals("combined-synthesis:older", selected.currentRunId)
        assertEquals(body, saved.revisions.single().content)
    }

    @Test fun anEditedBodyCannotBorrowAPreviousPresentationReceipt() {
        val saved = withReceipt(message()).copy(content = "A replacement answer.")
        assertEquals(saved.content, history(saved).content)
    }

    @Test fun aCurrentPendingAssistantNeverBecomesHistoryThroughPlaybackMetadata() {
        val saved = withReceipt(message())
        val turns = ContextBuilder().build(listOf(users.last()), listOf(listOf(saved)), platform)
        assertNull(turns.single().assistantMessage)
        assertFalse(turns.single().userMessage.content.contains("playback"))
    }

    private fun history(message: MessageV2): MessageV2 = requireNotNull(
        ContextBuilder().build(users, listOf(listOf(message), emptyList()), platform).first().assistantMessage
    )

    private fun message() = MessageV2(id = 22, chatId = 7, content = "The complete written answer remains here.", platformType = "p", currentRunId = "run", ownershipFence = 8)

    private fun withReceipt(message: MessageV2): MessageV2 {
        val identity = VoiceMessageIdentity(message.id, requireNotNull(message.effectiveRunId()), message.activeRevisionIndex)
        val observation = VoicePlaybackObservation(
            requireNotNull(VoicePlaybackReceipts.owner(message, identity)),
            "00000000-0000-0000-0000-000000000001",
            VoicePlaybackOutcome.INTERRUPTED,
            "user_stop_speaking",
            message.effectiveContent(),
            true,
            null,
            null,
            null,
            null,
            null,
            null
        )
        return requireNotNull(VoicePlaybackReceipts.append(message, requireNotNull(VoicePlaybackReceipt.create(observation))))
    }

    private val platform = PlatformV2(uid = "p", name = "Provider")
    private val users = listOf(MessageV2(id = 1, chatId = 7, content = "Earlier request", platformType = null), MessageV2(id = 2, chatId = 7, content = "Continue the answer", platformType = null))
}
