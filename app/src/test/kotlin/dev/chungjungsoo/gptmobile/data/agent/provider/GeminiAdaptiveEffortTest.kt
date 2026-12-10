package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.network.applyOutputAllowance
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAdaptiveEffortTest {
    private val endpoint = "https://generativelanguage.googleapis.com/"
    private val model = "gemini-2.5-flash-lite"
    private val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)

    @Test fun targetsAreCapabilityBoundAndDoNotOverrideExplicitPolicies() {
        val expected = listOf(512, 1024, null, 4096, 8192)
        assertEquals(
            expected,
            IntelligenceEffort.entries.map { GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(intelligenceEffort = it)) }
        )
        assertNull(GeminiAdaptiveEffort.target("https://proxy.example", model, true, pro))
        assertNull(GeminiAdaptiveEffort.target(endpoint, "gemini-3-flash-preview", true, pro))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, false, pro))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(reasoningModeOverride = ReasoningMode.ON)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(allowReasoning = false)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(maximizeReasoning = true)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(requestRole = "title")))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(sourceTranslation = true, allowTools = false)))
    }

    @Test fun actualOutputCapReboundsOptionalThinkingWithoutRemovingSchemaOrTools() {
        val source = Json.parseToJsonElement(
            """{"generationConfig":{"maxOutputTokens":16000,"thinkingConfig":{"includeThoughts":true},"responseMimeType":"application/json","responseJsonSchema":{"type":"object"}},"tools":[]}"""
        ) as JsonObject
        fun budget(root: JsonObject) = ((root["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject)["thinkingBudget"]
        val capped = applyOutputAllowance(source, "GOOGLE", 4096, 8192, 1024)
        assertEquals(JsonPrimitive(2048), budget(capped))
        val shrunk = applyOutputAllowance(capped, "GOOGLE", 1800, 8192, 1024)
        assertEquals(JsonPrimitive(776), budget(shrunk))
        val low = applyOutputAllowance(shrunk, "GOOGLE", 1400, 8192, 1024)
        assertEquals(JsonPrimitive(0), budget(low))
        assertEquals(JsonPrimitive(1400), (low["generationConfig"] as JsonObject)["maxOutputTokens"])
        assertEquals((source["generationConfig"] as JsonObject)["responseJsonSchema"], (low["generationConfig"] as JsonObject)["responseJsonSchema"])
        assertEquals(source["tools"], low["tools"])
        assertEquals(JsonPrimitive(0), budget(applyOutputAllowance(low, "GOOGLE", 4096, 8192, 1024)))
        assertNull(budget(applyOutputAllowance(source, "GOOGLE", 4096)))
    }

    @Test fun explicitOffUsesOnlyKnownDisableCapableNativeRoutes() {
        val off = pro.copy(reasoningModeOverride = ReasoningMode.OFF)
        assertTrue(GeminiAdaptiveEffort.explicitOff(endpoint, model, off))
        assertTrue(GeminiAdaptiveEffort.explicitOff(endpoint, model, pro.copy(allowReasoning = false)))
        assertFalse(GeminiAdaptiveEffort.explicitOff(endpoint, "gemini-2.5-pro", off))
        assertFalse(GeminiAdaptiveEffort.explicitOff("https://proxy.example", model, off))
        assertFalse(GeminiAdaptiveEffort.explicitOff(endpoint, model, pro))
    }
}
