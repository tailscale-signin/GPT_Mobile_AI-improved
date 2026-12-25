package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReplyOwnershipTest {
    private val identity = VoiceMessageIdentity(2, "run")
    private val message = MessageV2(id = 2, chatId = 1, content = "reply", platformType = "profile", currentRunId = "run", ownershipFence = 3)
    private val run = AgentRun("run", 1, 1, 2, "profile", "provider", "model", ownershipFence = 3)

    @Test
    fun automaticPlaybackNeedsBothSavedOwnersAndTheCurrentChat() {
        assertTrue(ownsVoiceReply(identity, 3, 1, message, run, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, message, null, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, null, run, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 2, message, run, emptySet()))
        assertFalse(ownsVoiceReply(identity.copy(revision = 0), 3, 1, message, run, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, message, run.copy(assistantMessageId = 4), emptySet()))
    }

    @Test
    fun delayedPreparationCannotSpeakAnOldGenerationAfterStopOrReplacement() {
        assertFalse(ownsVoiceReply(identity, 3, 1, message, run, setOf("run")))
        assertFalse(ownsVoiceReply(identity, 3, 1, message.copy(currentRunId = "other"), run, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, message.copy(ownershipFence = 4), run, emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, message, run.copy(ownershipFence = 4), emptySet()))
        assertFalse(ownsVoiceReply(identity, 3, 1, message.copy(ownershipFence = 4), run.copy(ownershipFence = 4), emptySet()))
        assertFalse(ownsVoiceReply(identity, null, 1, message, run, emptySet()))
    }
}
