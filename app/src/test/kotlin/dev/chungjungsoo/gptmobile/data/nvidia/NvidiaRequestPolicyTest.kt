package dev.chungjungsoo.gptmobile.data.nvidia

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NvidiaRequestPolicyTest {
    private fun request(model: String) = ChatCompletionRequest(
        model = model,
        messages = emptyList(),
        temperature = 0.6f,
        topK = 30
    )

    @Test
    fun gptOssUsesDocumentedMinimumEffortWhenThinkingIsOff() {
        val before = request("openai/gpt-oss-20b")
        val after = NvidiaRequestPolicy.prepare(before, reasoningRequested = false, reasoningAllowed = false)
        assertEquals("low", after.reasoningEffort)
        assertNull(after.topK)
        assertEquals(30, before.topK)
        assertNull(after.chatTemplateKwargs)
        assertTrue(NvidiaRequestPolicy.effectiveControl(before.model, false, false)!!.contains("mandatory"))
    }

    @Test
    fun gptOssCanSelectMediumEffort() {
        assertEquals("medium", NvidiaRequestPolicy.prepare(request("openai/gpt-oss-120b"), true, true).reasoningEffort)
        assertEquals("low", NvidiaRequestPolicy.prepare(request("openai/gpt-oss-120b"), true, false).reasoningEffort)
    }

    @Test
    fun nemotronThinkingSwitchIsSerializedOnlyWhenModelIsKnown() {
        val on = NvidiaRequestPolicy.prepare(request("nvidia/nemotron-3-super-120b-a12b"), true, true)
        assertEquals("true", on.chatTemplateKwargs?.get("enable_thinking").toString())
        assertNull(on.reasoningEffort)
        val off = NvidiaRequestPolicy.prepare(request("nvidia/nemotron-3-nano-30b-a3b"), true, false)
        assertEquals("false", off.chatTemplateKwargs?.get("enable_thinking").toString())
    }

    @Test
    fun hostedGptOssMapsSevenStopsWithoutChangingHardCaps() {
        val expected = listOf("low", "low", "medium", "medium", "high", "high", "high")
        assertEquals(expected.size, IntelligenceEffort.orderedLevels.size)
        for (model in listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b")) {
            val before = request(model).copy(maxTokens = 4096, toolChoice = "none")
            for ((effort, wire) in IntelligenceEffort.orderedLevels.zip(expected)) {
                val after = NvidiaRequestPolicy.prepareForTurn(
                    before,
                    "https://integrate.api.nvidia.com/v1",
                    true,
                    RequestConstraints(intelligenceEffort = effort)
                )
                assertEquals(wire, after.reasoningEffort)
                assertEquals(before.copy(reasoningEffort = wire, topK = null), after)
            }
        }
    }

    @Test
    fun explicitRestrictionsAndEngineeringWinOverSoftEffort() {
        val url = "https://integrate.api.nvidia.com/v1"
        val before = request("openai/gpt-oss-120b")
        val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)
        assertEquals("low", NvidiaRequestPolicy.prepareForTurn(before, url, true, pro.copy(allowReasoning = false)).reasoningEffort)
        assertEquals("low", NvidiaRequestPolicy.prepareForTurn(before, url, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF)).reasoningEffort)
        assertEquals("low", NvidiaRequestPolicy.prepareForTurn(before, url, false, pro).reasoningEffort)
        for (restricted in listOf(
            pro.copy(maximizeReasoning = true),
            pro.copy(gitHubEffort = GitHubReasoningEffort.MAXIMUM),
            pro.copy(requestRole = "github-claim-extraction"),
            pro.copy(sourceTranslation = true, allowTools = false)
        )) {
            assertEquals("medium", NvidiaRequestPolicy.prepareForTurn(before, url, true, restricted).reasoningEffort)
        }
        val binary = request("nvidia/nemotron-3-super-120b-a12b")
        assertEquals("false", NvidiaRequestPolicy.prepareForTurn(binary, url, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF)).chatTemplateKwargs?.get("enable_thinking").toString())
        assertNull(NvidiaRequestPolicy.prepareForTurn(binary, url, true, pro).reasoningEffort)
        val unknown = request("unknown/unknown")
        assertSame(unknown, NvidiaRequestPolicy.prepareForTurn(unknown, url, true, pro))
    }

    @Test
    fun alternateEndpointsRetainLegacyBehaviorAndReceiptDoesNotClaimOffCompliance() {
        val before = request("openai/gpt-oss-20b")
        val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)
        for (url in listOf(
            "https://proxy.example/v1",
            "http://integrate.api.nvidia.com/v1",
            "https://integrate.api.nvidia.com:444/v1",
            "https://integrate.api.nvidia.com/other",
            "https://integrate.api.nvidia.com/v1?override=true"
        )) {
            assertEquals("medium", NvidiaRequestPolicy.prepareForTurn(before, url, true, pro).reasoningEffort)
        }
        val url = "https://integrate.api.nvidia.com/v1"
        val off = NvidiaRequestPolicy.prepareForTurn(before, url, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF))
        val receipt = ReasoningControlReceipt.fromPayload(
            Json.encodeToString(off),
            ProviderRequestConfig(url, null, reasoningMode = ReasoningMode.OFF, requestedIntelligenceEffort = IntelligenceEffort.PRO)
        )
        assertTrue(receipt.disableRequested)
        assertFalse(receipt.transmitsDisable)
        assertEquals("reasoning_effort=low", receipt.transmittedControl)
        assertEquals(JsonPrimitive("PRO"), receipt.evidence()["requested_intelligence_effort"])
        assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
    }

    @Test
    fun unknownModelsDoNotReceiveGuessedParameters() {
        val before = request("acme/unknown")
        assertSame(before, NvidiaRequestPolicy.prepare(before, true, false))
        assertNull(NvidiaRequestPolicy.effectiveControl(before.model, true, false))
        assertNull(NvidiaModelCapabilities.forModel(before.model).supportsTools)
        assertFalse(NvidiaModelCapabilities.suggestedModelIds.isEmpty())
    }
}
