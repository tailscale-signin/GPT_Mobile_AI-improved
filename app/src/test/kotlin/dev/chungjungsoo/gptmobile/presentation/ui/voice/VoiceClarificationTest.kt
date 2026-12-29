package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceClarificationTest {
    private val identity = VoiceMessageIdentity(2, "run")
    private val session = VoiceState(reply = "Which phones? Choose one:\n1. Android only\n2. iPhones only", replyComplete = true, followUpsReady = true)
    private val user = MessageV2(id = 1, chatId = 7, content = "Compare phones", platformType = null)
    private val reply = MessageV2(id = 2, chatId = 7, content = "<!-- chat_subject: Phones -->\n\n${session.reply}", platformType = "first", currentRunId = "run", linkedMessageId = 1, ownershipFence = 3)
    private val run = AgentRun("run", 7, 1, 2, "first", "provider", "model", AgentRunStatus.COMPLETED, ownershipFence = 3)

    private fun source(
        state: VoiceState = session,
        owner: VoiceMessageIdentity = identity,
        profile: String = "first",
        lastUser: MessageV2 = user,
        answer: MessageV2 = reply,
        active: AgentRun = run,
        stopped: Set<String> = emptySet()
    ) = voiceQuestionSource(state, owner, 7, profile, 3, lastUser, listOf(answer), mapOf("run" to active), stopped)

    @Test fun completedPlaybackOrIdleListenerCanShowChoicesUntilTheNextCapture() {
        assertEquals(reply, source())
        assertEquals(reply, source(session.copy(phase = VoicePhase.LISTENING)))
        assertNull(source(session.copy(phase = VoicePhase.SPEAKING)))
        assertNull(source(session.copy(phase = VoicePhase.LISTENING, transcript = "new words")))
        assertNull(source(session.copy(hasDraft = true)))
        assertNull(source(session.copy(awaitingReply = true)))
        assertNull(source(session.copy(replyComplete = false)))
        assertNull(source(session.copy(followUpsReady = false)))
    }

    @Test fun transcriptAnswersYieldToUnsubmittedVoiceInputEvenWhenPlaybackIsOff() {
        val paused = VoiceState(transcript = "Previously submitted")
        assertTrue(paused.canAnswerTranscriptQuestion())
        assertFalse(paused.copy(hasDraft = true).canAnswerTranscriptQuestion())
        assertFalse(paused.copy(awaitingReply = true).canAnswerTranscriptQuestion())
        assertFalse(paused.copy(submittedDraftRequestId = "pending").canAnswerTranscriptQuestion())
        for (phase in listOf(VoicePhase.STARTING, VoicePhase.LISTENING)) {
            assertTrue(VoiceState(phase = phase).canAnswerTranscriptQuestion())
            assertFalse(VoiceState(phase = phase, transcript = "New words").canAnswerTranscriptQuestion())
        }
        for (phase in listOf(VoicePhase.FINALIZING, VoicePhase.REVIEWING, VoicePhase.CLOSED)) {
            assertFalse(VoiceState(phase = phase).canAnswerTranscriptQuestion())
        }
    }

    @Test fun replayMustMatchTheLatestCompletedTurnAndOriginalPlaybackOwner() {
        assertNull(source(session.copy(reply = "Another question?")))
        assertNull(source(owner = identity.copy(revision = 0)))
        assertNull(source(owner = identity.copy(messageId = 8)))
        assertNull(source(profile = "other"))
        assertNull(source(lastUser = user.copy(id = 5)))
        assertNull(source(active = run.copy(status = AgentRunStatus.RUNNING)))
        assertNull(source(stopped = setOf("run")))
        assertNull(source(answer = reply.copy(ownershipFence = 4), active = run.copy(ownershipFence = 4)))
    }

    @Test fun translationOnlyTurnsStayTextEvenAfterSwitchingBackToNormalVoice() {
        val notice = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, voiceResponsePolicy = VoiceResponsePolicy.TRANSLATE_FRENCH)
        assertNull(source(lastUser = user.copy(timeline = listOf(notice))))
        assertEquals(reply, source(lastUser = user.copy(timeline = listOf(notice.copy(voiceResponsePolicy = VoiceResponsePolicy.REPLY_FRENCH)))))
    }
}
