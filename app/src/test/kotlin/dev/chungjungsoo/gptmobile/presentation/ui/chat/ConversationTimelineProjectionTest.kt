package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class ConversationTimelineProjectionTest {
    private val reply = MessageV2(id = 2, chatId = 7, platformType = "one", content = "Start", currentRunId = "run", ownershipFence = 2)
    private val other = MessageV2(id = 4, chatId = 7, platformType = "one", content = "Settled")
    private val overlay = ConversationLiveOverlay()
    private fun transcript() = ChatViewModel.GroupedMessages(
        userMessages = listOf(MessageV2(id = 1, chatId = 7, platformType = null, content = "Prompt"), MessageV2(id = 3, chatId = 7, platformType = null, content = "Other")),
        assistantMessages = listOf(listOf(reply), listOf(other))
    )

    @Test fun liveOverlayChangesOnlyItsOwnedRowAndRejectsAnotherRunFenceOrChat() {
        val base = transcript()
        val next = reply.copy(content = "Start plus live tokens")
        val live = overlay.project(base, mapOf(2 to next))
        assertSame(base.userMessages, live.userMessages)
        assertSame(base.assistantMessages[1], live.assistantMessages[1])
        assertSame(next, live.assistantMessages[0][0])
        assertSame(live, overlay.project(base, mapOf(2 to next, 99 to next.copy(id = 99, chatId = 50))))
        for (stale in listOf(next.copy(chatId = 8), next.copy(currentRunId = "old"), next.copy(ownershipFence = 1))) {
            assertSame(base, overlay.project(base, mapOf(2 to stale)))
        }
        assertSame(base, overlay.project(base, emptyMap()))
    }

    @Test fun visibleTurnLookupsFollowPageIdentityAndIgnoreEvictedMessages() {
        val index = ConversationTurnIndex()
        val base = transcript()
        assertSame(base.assistantMessages[0], index.replies(base, 1))
        val live = overlay.project(base, mapOf(2 to reply.copy(content = "Live")))
        assertEquals("Live", index.replies(live, 1).single().content)
        val page = base.copy(userMessages = base.userMessages.drop(1), assistantMessages = base.assistantMessages.drop(1))
        assertEquals(emptyList<MessageV2>(), index.replies(page, 1))
        assertSame(page.assistantMessages[0], index.replies(page, 3))
    }

    @Test fun structuralSubscriberRetainsIdentityDuringTokensButReceivesCompletionAndEvictions() {
        val projection = ConversationStructureProjection()
        val base = transcript()
        val initial = projection.project(base, setOf("run"))
        repeat(300) { token ->
            val live = overlay.project(base, mapOf(2 to reply.copy(content = "token $token", timestamp = token.toLong())))
            assertSame(initial, projection.project(live, setOf("run")))
        }
        val final = overlay.project(base, mapOf(2 to reply.copy(content = "Complete")))
        val settled = projection.project(final, emptySet())
        assertNotSame(initial, settled)
        assertEquals("Complete", settled.assistantMessages[0][0].content)
        val page = base.copy(userMessages = base.userMessages.drop(1), assistantMessages = base.assistantMessages.drop(1))
        assertEquals(listOf(3), projection.project(page, emptySet()).userMessages.map { it.id })
    }
}
