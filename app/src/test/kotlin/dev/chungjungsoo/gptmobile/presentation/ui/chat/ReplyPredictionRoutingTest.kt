package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyPredictionRoutingTest {
    private val user = MessageV2(id = 1, chatId = 4, platformType = null, content = "Review the design")
    private val reply = MessageV2(id = 3, chatId = 4, platformType = "b", linkedMessageId = 1, content = "Report. ".repeat(700), currentRunId = "run", ownershipFence = 7)
    private val run = AgentRun("run", 4, 1, 3, "b", "api", "model", AgentRunStatus.COMPLETED, ownershipFence = 7)
    private val room = ChatRoomV2(id = 4, title = "Design", enabledPlatform = listOf("a", "b"))

    @Test fun longReportsUseTheSelectedWriterWithoutRelaxingClarificationLimits() {
        val other = reply.copy(id = 2, platformType = "a", currentRunId = null)
        val rows = listOf(other, reply)
        val runs = mapOf("run" to run)
        assertNull(clarificationSource(user, rows, 1, false, runs))
        val selected = clarificationSource(user, rows, 1, false, runs, forPrediction = true)
        assertEquals(reply, selected)
        assertFalse(room.acceptsClarification(selected, room.activePlatform, emptySet(), "a"))
        assertFalse(room.acceptsClarification(selected, room.activePlatform, setOf("b"), null))
        assertNotEquals(ReplyTurn(other).key, ReplyTurn(reply).key)
        assertNotEquals(ReplyTurn(reply.copy(ownershipFence = 8)).key, ReplyTurn(reply).key)
    }

    @Test fun staleIncompleteAndTranslationTurnsCannotPredict() {
        fun source(turn: AgentRun = run, answer: MessageV2 = reply, prompt: MessageV2 = user) =
            clarificationSource(prompt, listOf(answer), 0, false, mapOf("run" to turn), forPrediction = true)
        assertNull(source(run.copy(status = AgentRunStatus.WAITING_FOR_APPROVAL)))
        assertNull(source(run.copy(ownershipFence = 8)))
        assertNull(source(run.copy(userMessageId = 9)))
        assertNull(source(answer = reply.copy(content = "  ")))
        val translation = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, voiceResponsePolicy = VoiceResponsePolicy.TRANSLATE_FRENCH))
        assertNull(source(answer = reply.copy(timeline = translation)))
        assertNull(source(prompt = user.copy(timeline = translation)))
    }
}
