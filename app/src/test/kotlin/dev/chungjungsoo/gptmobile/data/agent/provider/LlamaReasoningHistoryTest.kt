package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ContextBuilder
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LlamaReasoningHistoryTest {
    private val profile = PlatformV2(uid = "p", name = "Llama", compatibleType = ClientType.LLAMA, model = "model")
    private val constraints = RequestConstraints(
        publicSavedChatId = 12,
        requestRole = "primary",
        profileReasoningPreference = ProfileReasoningPreference(llama = LlamaReasoningOptions(preserve = true))
    )
    private val source = ResponseSource(profileUid = "p", modelId = "model")
    private val user = MessageV2(id = 1, chatId = 12, content = "question", platformType = null)
    private val assistant = MessageV2(
        id = 2,
        chatId = 12,
        content = "answer",
        linkedMessageId = 1,
        platformType = "p",
        thoughts = "trace",
        timeline = timeline("answer", "trace")
    )
    private val wire = """{"model":"model","chat_template_kwargs":{"preserve_reasoning":true},"messages":[{"role":"user","content":"question"},{"role":"assistant","content":[{"type":"text","text":"answer"}]},{"role":"user","content":"next"}]}"""

    private fun timeline(answer: String, trace: String, origin: ResponseSource? = source) = listOf(
        AssistantTimelineItem(AssistantTimelineItemType.THINKING, trace),
        AssistantTimelineItem(AssistantTimelineItemType.TEXT, answer, responseSource = origin)
    )

    private fun capture(
        message: MessageV2 = assistant,
        settings: RequestConstraints = constraints,
        selected: PlatformV2 = profile
    ) = LlamaReasoningHistory.capture(listOf(ConversationTurn(user, message, false)), selected, settings)

    private fun payload(value: String = wire) = Json.parseToJsonElement(value).jsonObject

    private fun unprotected(block: () -> Unit) = ConversationPrivacyContext.withCaptured(ConversationPrivacyContext(12, false), block)

    @Test fun selectedRevisionSuppliesItsOwnReasoningEvenWhenTheAnswerMatchesTheLatest() = unprotected {
        val prior = AssistantRevision(content = "answer", thoughts = "earlier", createdAt = 1, timeline = timeline("answer", "earlier"))
        val revised = assistant.copy(revisions = listOf(prior), activeRevisionIndex = 0)
        val turns = ContextBuilder().build(listOf(user, user.copy(id = 3, content = "next")), listOf(listOf(revised), emptyList()), profile)
        val history = requireNotNull(LlamaReasoningHistory.capture(turns, profile, constraints))
        val original = payload()
        val applied = history.applyTo(original)
        val assistantRow = applied.getValue("messages").jsonArray[1].jsonObject
        assertEquals(JsonPrimitive("earlier"), assistantRow["reasoning_content"])
        assertEquals(JsonObject(assistantRow - "reasoning_content"), original.getValue("messages").jsonArray[1])
        assertFalse(applied.toString().contains("trace"))
        assertFalse(history.toString().contains("earlier"))
        assertFalse(original.toString().contains("reasoning_content"))
        assertSame(applied, history.applyTo(applied))
    }

    @Test fun explicitPermissionAndLivePublicAuthorityAreRequiredAtBothBoundaries() {
        ConversationPrivacyContext.withCaptured(null) { assertNull(capture()) }
        unprotected {
            val history = requireNotNull(capture())
            val root = payload()
            for (privacy in listOf(ConversationPrivacyContext(12, true), ConversationPrivacyContext(24, false), null)) {
                ConversationPrivacyContext.withCaptured(privacy) {
                    assertNull(capture())
                    assertSame(root, history.applyTo(root))
                }
            }
            for (settings in listOf(
                constraints.copy(publicSavedChatId = null),
                constraints.copy(allowReasoning = false),
                constraints.copy(reasoningModeOverride = ReasoningMode.OFF),
                constraints.copy(profileReasoningPreference = null),
                constraints.copy(profileReasoningPreference = ProfileReasoningPreference(llama = LlamaReasoningOptions(preserve = false))),
                constraints.copy(requestRole = "reviewer"),
                constraints.copy(sourceTranslation = true, allowTools = false),
                constraints.copy(gatewayExclusiveLevel = "PRO"),
                constraints.copy(requireGatewayConversation = true)
            )) {
                assertNull(capture(settings = settings))
            }
            assertNull(capture(selected = profile.copy(compatibleType = ClientType.OPENAI)))
        }
    }

    @Test fun mismatchedOrAmbiguousOwnershipAndPrivateHistoryAreSkipped() = unprotected {
        val other = source.copy(modelId = "other")
        for (message in listOf(
            assistant.copy(chatId = 24),
            assistant.copy(linkedMessageId = 3),
            assistant.copy(platformType = "foreign"),
            assistant.copy(thoughts = "unrelated"),
            assistant.copy(content = "changed"),
            assistant.copy(currentRunId = "combined-synthesis:other"),
            assistant.copy(timeline = timeline("answer", "trace", null)),
            assistant.copy(timeline = timeline("answer", "trace", other)),
            assistant.copy(timeline = timeline("answer", "trace", source.copy(profileUid = "foreign"))),
            assistant.copy(timeline = timeline("ans", "trace") + AssistantTimelineItem(AssistantTimelineItemType.TEXT, "wer", responseSource = other))
        )) {
            assertNull(capture(message))
        }
        val turn = ConversationTurn(user, assistant, false)
        assertNull(LlamaReasoningHistory.capture(listOf(turn, turn), profile, constraints))
        assertNull(LlamaReasoningHistory.capture(listOf(turn.copy(isCurrentTurn = true)), profile, constraints))
    }

    @Test fun noWireReplayForDifferentModelPromptRolePrefillToolOrDuplicate() = unprotected {
        val history = requireNotNull(capture())
        val row = """{"role":"assistant","content":[{"type":"text","text":"answer"}]}"""
        for (value in listOf(
            wire.replace("true", "false"),
            wire.replace("model", "other"),
            wire.replace("question", "another"),
            wire.replace("answer", "altered"),
            wire.replace("assistant", "tool"),
            wire.replace(row, "${row.dropLast(1)},\"tool_calls\":[]}"),
            wire.replace(row, "$row,$row"),
            wire.replace(""",{"role":"user","content":"next"}""", "")
        )) {
            val request = payload(value)
            assertSame(request, history.applyTo(request))
        }
    }
}
