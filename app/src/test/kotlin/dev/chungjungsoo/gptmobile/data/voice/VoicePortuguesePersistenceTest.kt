package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePortuguesePersistenceTest {
    @Test fun acceptedVoiceSurvivesQueuedSubmissionAndTimelineSerialization() {
        for (translate in listOf(false, true)) {
            val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
            val policy = VoiceResponsePolicy.forLanguage("pt-PT", translate, profile)
            val captured = requireNotNull(VoicePortuguesePlayback.capture(policy, "portuguese-f3", VoiceLanguageOutput.SPOKEN, profile, "en-US".takeIf { translate }))
            val attempt = SendAttemptTrace(record = {}, voiceResponsePolicy = policy, voicePortuguesePlayback = captured).queuedContinuation()
            val tools = ChatMcpToolConfig().withVoicePolicy(attempt.voiceResponsePolicy, attempt.voicePortuguesePlayback)
            val payload = PendingPromptPayload(profileUids = listOf("local-model"), tools = tools, requestId = attempt.requestId)
            val queued = PendingPrompt("queued", 42, "Vamos passear.", Json.encodeToString(PendingPromptPayload.serializer(), payload), 0)
            val dispatched = queued.details().tools
            val source = VoiceResponsePresentation.attach(MessageV2(chatId = 42, content = queued.text, platformType = null), dispatched.voiceResponsePolicy, dispatched.voicePortuguesePlayback)
            val restored = Json.decodeFromString<MessageV2>(Json.encodeToString(MessageV2.serializer(), source))
            assertEquals(policy, VoiceResponsePresentation.resolve(listOf(restored)))
            assertEquals(captured, restored.timeline.single().voicePortuguesePlayback)
            assertEquals(captured, dispatched.voicePortuguesePlayback)
            assertEquals(captured, VoiceResponsePresentation.resolvePortuguesePlayback(listOf(restored)))
            assertEquals(captured, VoiceResponsePresentation.resolvePortuguesePlayback(listOf(restored), policy, captured.copy(voiceId = "portuguese-m1")))
            if (translate) {
                assertTrue(dispatched.allToolsDisabled)
                assertFalse(dispatched.allowAllByDefault)
                assertEquals(0, dispatched.maxTools)
                assertEquals(0, dispatched.maxToolCalls)
                assertFalse(dispatched.isToolEnabled("anything"))
            }
        }
    }

    @Test fun legacyMessagesKeepUnknownVoiceAndUnrelatedTextRequestsClearCapturedSpeech() {
        val legacy = Json.decodeFromString<AssistantTimelineItem>("""{"type":"NOTICE","voiceResponsePolicy":"REPLY_AZOREAN_PORTUGUESE"}""")
        assertNull(legacy.voicePortuguesePlayback)
        val policy = VoiceResponsePolicy.REPLY_EUROPEAN_PORTUGUESE
        val accepted = requireNotNull(VoicePortuguesePlayback.capture(policy, "portuguese-m1", VoiceLanguageOutput.SPOKEN, VoicePortugueseProfile()))
        val tools = ChatMcpToolConfig().withVoicePolicy(policy, accepted)
        assertNull(tools.withVoicePolicy(null).voicePortuguesePlayback)
        assertNull(tools.withVoicePolicy(VoiceResponsePolicy.REPLY_BRAZILIAN_PORTUGUESE, accepted).voicePortuguesePlayback)
        val message = MessageV2(content = "Olá.", platformType = null, timeline = listOf(legacy))
        assertNull(VoiceResponsePresentation.resolvePortuguesePlayback(listOf(message), policy, accepted))
        val replaced = VoiceResponsePresentation.attach(message, policy, accepted)
        assertEquals(1, replaced.timeline.size)
        assertEquals(accepted, replaced.timeline.single().voicePortuguesePlayback)
        val rejected = VoiceResponsePresentation.attach(message, policy, accepted.copy(voiceId = "rafael"))
        assertNull(rejected.timeline.single().voicePortuguesePlayback)
    }
}
