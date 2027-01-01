package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoning
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekAdaptiveEffortTest {
    private val endpoint = "https://api.deepseek.com"
    private val request = ChatCompletionRequest("deepseek-flash", listOf(ChatMessage(Role.USER)), maxTokens = 4096)
    private val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)

    @Test fun nativeEffortsPreserveAllOtherRequestFields() {
        for (model in listOf("deepseek-flash", "deepseek-v4-pro")) {
            val original = request.copy(model = model)
            val expected = listOf("low", "low", null, "high", "high", "high", null)
            assertEquals(
                expected,
                IntelligenceEffort.entries.map {
                    val updated = DeepSeekAdaptiveEffort.apply(original, endpoint, true, pro.copy(intelligenceEffort = it))
                    assertEquals(original, updated.copy(reasoningEffort = null))
                    updated.reasoningEffort
                }
            )
        }
    }

    @Test fun explicitOffSurvivesHighEffortAndActualWireReceiptDoesNotClaimCompliance() {
        val disabled = DeepSeekAdaptiveEffort.apply(
            request.copy(reasoningEffort = "high"),
            endpoint,
            true,
            pro.copy(reasoningModeOverride = ReasoningMode.OFF, maximizeReasoning = true)
        )
        assertEquals("none", disabled.reasoningEffort)
        assertEquals("none", DeepSeekAdaptiveEffort.apply(request, endpoint, true, pro.copy(allowReasoning = false)).reasoningEffort)
        assertEquals("none", DeepSeekAdaptiveEffort.apply(request, endpoint, false, pro).reasoningEffort)
        val payload = Json.encodeToString(ChatCompletionRequest.serializer(), disabled)
        val config = ProviderRequestConfig(
            apiUrl = endpoint,
            token = null,
            reasoningMode = ReasoningMode.OFF,
            requestedIntelligenceEffort = IntelligenceEffort.PRO
        )
        val receipt = ReasoningControlReceipt.fromPayload(payload, config)
        assertTrue(receipt.disableRequested)
        assertTrue(receipt.transmitsDisable)
        assertEquals("reasoning_effort=none", receipt.transmittedControl)
        assertEquals(JsonPrimitive("PRO"), receipt.evidence()["requested_intelligence_effort"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
    }

    @Test fun nativeOffRemovesCompetingReasoningControlsWithoutChangingOtherSettings() {
        val original = request.copy(
            reasoningEffort = "high",
            reasoning = OpenRouterReasoning(enabled = true, effort = "high"),
            chatTemplateKwargs = JsonObject(
                mapOf("enable_thinking" to JsonPrimitive(true), "thinking" to JsonPrimitive(true), "unrelated" to JsonPrimitive("keep"))
            ),
            toolChoice = "required"
        )
        val expected = original.copy(
            reasoningEffort = "none",
            reasoning = null,
            chatTemplateKwargs = JsonObject(mapOf("unrelated" to JsonPrimitive("keep")))
        )
        val disabled = listOf(
            DeepSeekAdaptiveEffort.apply(original, endpoint, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF, maximizeReasoning = true)),
            DeepSeekAdaptiveEffort.apply(original, endpoint, true, pro.copy(allowReasoning = false)),
            DeepSeekAdaptiveEffort.apply(original, endpoint, false, pro)
        )
        for (result in disabled) {
            assertEquals(expected, result)
            val receipt = ReasoningControlReceipt.fromPayload(
                Json.encodeToString(ChatCompletionRequest.serializer(), result),
                ProviderRequestConfig(endpoint, null, reasoningMode = ReasoningMode.OFF)
            )
            assertTrue(receipt.disableRequested)
            assertTrue(receipt.transmitsDisable)
            assertEquals("reasoning_effort=none", receipt.transmittedControl)
            assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
        }
        val onlyThinking = original.copy(chatTemplateKwargs = JsonObject(mapOf("thinking" to JsonPrimitive(true))))
        assertEquals(null, DeepSeekAdaptiveEffort.apply(onlyThinking, endpoint, true, pro.copy(allowReasoning = false)).chatTemplateKwargs)
        assertSame(original, DeepSeekAdaptiveEffort.apply(original, "https://proxy.example", true, pro.copy(allowReasoning = false)))
        val unknownModel = original.copy(model = "custom-deepseek")
        assertSame(unknownModel, DeepSeekAdaptiveEffort.apply(unknownModel, endpoint, true, pro.copy(allowReasoning = false)))
        assertSame(original, DeepSeekAdaptiveEffort.apply(original, endpoint, true, pro))
    }

    @Test fun unknownRoutesAndModelsAreNeverAdjusted() {
        for (url in listOf(
            "http://api.deepseek.com",
            "https://api.deepseek.com.evil.example",
            "https://api.deepseek.com:8443",
            "https://api.deepseek.com/anthropic",
            "https://api.deepseek.com/%2F",
            "https://api.deepseek.com%2F",
            "https://api.deepseek.com/#fragment",
            "https://api.deepseek.com?proxy=true",
            "https://proxy.example"
        )) {
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, url, true, pro))
            assertFalse(DeepSeekAdaptiveEffort.supports(url, request.model))
        }
        val unknown = request.copy(model = "custom-deepseek-flash")
        assertSame(unknown, DeepSeekAdaptiveEffort.apply(unknown, endpoint, true, pro))
    }

    @Test fun explicitOnUsesSliderIntensityWithoutExpandingCaps() {
        for (effort in IntelligenceEffort.entries) {
            val on = pro.copy(intelligenceEffort = effort, reasoningModeOverride = ReasoningMode.ON)
            for (profileReasoning in listOf(false, true)) {
                for (original in listOf(request, request.copy(reasoningEffort = "none"))) {
                    val updated = DeepSeekAdaptiveEffort.apply(original, endpoint, profileReasoning, on)
                    val expected = if (effort in setOf(IntelligenceEffort.INSTANT, IntelligenceEffort.FAST)) "low" else "high"
                    assertEquals(original.copy(reasoningEffort = expected), updated)
                    val receipt = ReasoningControlReceipt.fromPayload(
                        Json.encodeToString(ChatCompletionRequest.serializer(), updated),
                        ProviderRequestConfig(endpoint, null, reasoningMode = ReasoningMode.ON, requestedIntelligenceEffort = effort)
                    )
                    assertFalse(receipt.disableRequested)
                    assertEquals("reasoning_effort=$expected", receipt.transmittedControl)
                    assertEquals(JsonPrimitive(effort.name), receipt.evidence()["requested_intelligence_effort"])
                    assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
                }
            }
            assertEquals("none", DeepSeekAdaptiveEffort.apply(request, endpoint, true, on.copy(allowReasoning = false)).reasoningEffort)
            assertEquals("none", DeepSeekAdaptiveEffort.apply(request, endpoint, true, on.copy(reasoningModeOverride = ReasoningMode.OFF)).reasoningEffort)
            val unchanged = listOf(
                request.copy(reasoningEffort = "max"),
                request.copy(toolChoice = "required"),
                request.copy(messages = listOf(ChatMessage(Role.TOOL, toolCallId = "call-1")))
            )
            for (original in unchanged) {
                assertSame(original, DeepSeekAdaptiveEffort.apply(original, endpoint, true, on))
            }
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, endpoint, true, on.copy(requestRole = "title")))
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, endpoint, true, on.copy(sourceTranslation = true, allowTools = false)))
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, endpoint, true, on.copy(maximizeReasoning = true)))
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, "https://proxy.example", true, on))
        }
    }

    @Test fun existingEngineeringAndToolReplayControlsAreNotReplaced() {
        for (constraints in listOf(
            pro.copy(maximizeReasoning = true),
            pro.copy(gitHubEffort = GitHubReasoningEffort.MAXIMUM),
            pro.copy(requestRole = "title"),
            pro.copy(sourceTranslation = true, allowTools = false)
        )) {
            assertSame(request, DeepSeekAdaptiveEffort.apply(request, endpoint, true, constraints))
        }
        val replay = request.copy(messages = listOf(ChatMessage(Role.TOOL, toolCallId = "call-1")))
        assertSame(replay, DeepSeekAdaptiveEffort.apply(replay, endpoint, true, pro))
        val forced = request.copy(toolChoice = "required")
        assertSame(forced, DeepSeekAdaptiveEffort.apply(forced, endpoint, true, pro))
        val configured = request.copy(reasoningEffort = "high")
        assertSame(configured, DeepSeekAdaptiveEffort.apply(configured, endpoint, true, pro))
    }
}
