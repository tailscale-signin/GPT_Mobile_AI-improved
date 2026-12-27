package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.workspace.ReplyLearningGrant
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionSettings
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun acceptedWordingFollowsTheDraftAndOffersExpireOutsideComposition() = runTest {
        val grant = ReplyLearningGrant(1, 0, 0, false)
        val store = mockk<ReplyPredictionStore>()
        every { store.learningGrant() } returns grant
        every { store.settings } returns MutableStateFlow(ReplyPredictionSettings(true, true, 1, 1))
        val session = ReplyPredictionSession(store, this, StandardTestDispatcher(testScheduler))
        val first = ReplyTurn(reply.copy(id = 2, platformType = "a", currentRunId = null))
        val wording = "Double check and enhance"
        session.bind(first)
        session.accept(ComposerPrediction(first.key, wording, "Used before"))
        session.bind(null)
        val selected = ReplyTurn(reply)
        session.bind(selected)
        coEvery { store.record(4, 3, 4, wording, expected = selected, grant = grant) } returns false
        requireNotNull(session.capture(4)).saved(4, 4)
        runCurrent()
        coVerify(exactly = 1) { store.record(4, 3, 4, wording, expected = selected, grant = grant) }
        assertNull(session.offer.value)

        session.clearDraft()
        coEvery { store.record(4, 3, 5, expected = selected, grant = grant) } returns true
        requireNotNull(session.capture(4)).saved(4, 5)
        runCurrent()
        assertEquals(5, session.offer.value?.reply)
        advanceTimeBy(10_000)
        coEvery { store.record(4, 3, 6, expected = selected, grant = grant) } returns true
        session.transcript(reply).saved(4, 6)
        advanceTimeBy(6_000)
        assertEquals(6, session.offer.value?.reply)
        advanceTimeBy(9_000)
        runCurrent()
        assertNull(session.offer.value)
    }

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
