package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterReasoningBudgetTest {
    private val model = "anthropic/claude-budget"
    private val config = ProviderRequestConfig("https://openrouter.ai/api/v1", null, providerType = "OPENROUTER", selectedModel = model, requestedIntelligenceEffort = IntelligenceEffort.PRO)

    private fun remember(id: String = model, supportsBudget: Boolean? = true, efforts: List<String>? = null) {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(id, supportedParameters = listOf("reasoning"), reasoning = OpenRouterReasoningCapabilities(supportedEfforts = efforts, supportsMaxTokens = supportsBudget))))
    }

    private fun request(effort: String = "max", id: String = model): JsonObject = Json.parseToJsonElement(
        """{"model":"$id","messages":[{"role":"user","content":"Keep the complete answer"}],"max_tokens":16384,"reasoning":{"effort":"$effort","exclude":true},"provider":{"zdr":true,"only":["authorized"],"allow_fallbacks":false}}"""
    ).jsonObject

    @Test fun budgetUsesAdvertisedAnthropicSemanticsAndLeavesVisibleOutputAcrossReplans() {
        remember()
        val root = request()
        val plan = requireNotNull(OpenRouterReasoningBudget.forRequest(root, config))
        val first = applyOutputAllowance(root, "OPENROUTER", 8192, minimumVisibleTokens = 1024, openRouterReasoningBudget = plan)
        assertEquals(JsonPrimitive(6144), first.getValue("reasoning").jsonObject["max_tokens"])
        assertFalse("effort" in first.getValue("reasoning").jsonObject)
        val last = applyOutputAllowance(first, "OPENROUTER", 3072, minimumVisibleTokens = 2048, openRouterReasoningBudget = plan)
        assertEquals(JsonPrimitive(1024), last.getValue("reasoning").jsonObject["max_tokens"])
        assertEquals(last, applyOutputAllowance(last, "OPENROUTER", 3072, minimumVisibleTokens = 2048, openRouterReasoningBudget = plan))
        assertEquals(JsonPrimitive(1024), applyOutputAllowance(last, "OPENROUTER", 8192, openRouterReasoningBudget = plan).getValue("reasoning").jsonObject["max_tokens"])
        assertEquals(root["messages"], last["messages"])
        assertEquals(JsonPrimitive(true), last.getValue("reasoning").jsonObject["exclude"])
        assertEquals(root.getValue("provider").jsonObject + ("require_parameters" to JsonPrimitive(true)), last.getValue("provider").jsonObject)
        assertEquals(JsonPrimitive("max"), root.getValue("reasoning").jsonObject["effort"])
        val receipt = ReasoningControlReceipt.fromPayload(last.toString(), config)
        assertEquals("reasoning.max_tokens=1024", receipt.transmittedControl)
        assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
    }

    @Test fun effortProportionsRemainBoundedAndNeverOverflowForHugeOutputAllowances() {
        remember()
        val expected = listOf(1638L, 3276L, 8192L, 13107L, 14336L, 14336L)
        for ((index, effort) in listOf("minimal", "low", "medium", "high", "xhigh", "max").withIndex()) {
            val root = request(effort)
            val plan = requireNotNull(OpenRouterReasoningBudget.forRequest(root, config))
            val bounded = applyOutputAllowance(root, "OPENROUTER", 16384, openRouterReasoningBudget = plan)
            assertEquals(JsonPrimitive(expected[index]), bounded.getValue("reasoning").jsonObject["max_tokens"])
            assertEquals(JsonPrimitive(128000), applyOutputAllowance(root, "OPENROUTER", Long.MAX_VALUE, openRouterReasoningBudget = plan).getValue("reasoning").jsonObject["max_tokens"])
        }
    }

    @Test fun impossibleThinkingAndVisibleReserveRejectsWithoutDisablingOrIncreasingOutput() {
        remember()
        val root = request()
        val plan = requireNotNull(OpenRouterReasoningBudget.forRequest(root, config.copy(reasoningMode = ReasoningMode.ON)))
        for ((cap, visible) in listOf(1024L to 1L, 2048L to 1536L, 3072L to 3072L)) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                applyOutputAllowance(root, "OPENROUTER", cap, minimumVisibleTokens = visible, openRouterReasoningBudget = plan)
            }
            assertTrue(error.message.orEmpty().startsWith("OPENROUTER_REASONING_VISIBLE_RESERVE_UNAVAILABLE"))
        }
        assertEquals(JsonPrimitive(16384), root["max_tokens"])
        assertEquals(JsonPrimitive("max"), root.getValue("reasoning").jsonObject["effort"])
    }

    @Test fun unknownEffortOnlyAndMappedProvidersNeverAcquireANumericBudget() {
        for (id in listOf("openai/gpt-reasoning", "google/gemini-3-pro", "qwen/thinking", "~anthropic/claude-latest", "anthropic/claude-budget:floor")) {
            remember(id)
            assertNull(OpenRouterReasoningBudget.forRequest(request(id = id), config.copy(selectedModel = id)))
        }
        for (supported in listOf(null, false)) {
            remember(supportsBudget = supported)
            assertNull(OpenRouterReasoningBudget.forRequest(request(), config))
        }
        remember(efforts = listOf("low"))
        assertNull(OpenRouterReasoningBudget.forRequest(request("high"), config))
    }

    @Test fun savedRestrictionsFallbacksAndManualBudgetsRemainAuthoritative() {
        remember()
        val root = request()
        for (restricted in listOf(
            config.copy(apiUrl = "https://private.example/v1"),
            config.copy(providerType = "OPENAI"),
            config.copy(selectedModel = "anthropic/different"),
            config.copy(reasoningMode = ReasoningMode.OFF),
            config.copy(allowReasoning = false),
            config.copy(maximizeReasoning = true),
            config.copy(requestedIntelligenceEffort = null),
            config.copy(reasoningControlIntentionallyOmitted = true),
            config.copy(reasoningFallbackCandidatesPresent = true),
            config.copy(reasoningCapabilityRouting = "{\"provider\":{\"order\":[\"manual-host\"]}}"),
            config.copy(requestRole = "github-progress-summary")
        )) {
            assertNull(OpenRouterReasoningBudget.forRequest(root, restricted))
        }
        val disabledProvider = JsonObject(root + ("provider" to JsonObject(mapOf("require_parameters" to JsonPrimitive(false)))))
        assertNull(OpenRouterReasoningBudget.forRequest(disabledProvider, config))
        for (settings in listOf("{\"enabled\":false}", "{\"effort\":\"none\"}", "{\"max_tokens\":4096}", "{\"effort\":\"max\",\"unknown\":true}")) {
            assertNull(OpenRouterReasoningBudget.forRequest(JsonObject(root + ("reasoning" to Json.parseToJsonElement(settings))), config))
        }
        assertNull(OpenRouterReasoningBudget.forRequest(JsonObject(root + ("models" to Json.parseToJsonElement("[\"other/model\"]"))), config))
    }

    @Test fun advertisedBooleanOnlyReasoningKeepsItsDocumentedMediumDefault() {
        remember(efforts = emptyList())
        val root = JsonObject(request() + ("reasoning" to JsonObject(mapOf("enabled" to JsonPrimitive(true)))))
        val plan = requireNotNull(OpenRouterReasoningBudget.forRequest(root, config))
        val bounded = applyOutputAllowance(root, "OPENROUTER", 16384, openRouterReasoningBudget = plan)
        assertEquals(JsonPrimitive(8192), bounded.getValue("reasoning").jsonObject["max_tokens"])
        assertEquals(JsonPrimitive(true), bounded.getValue("reasoning").jsonObject["enabled"])
        assertFalse("effort" in bounded.getValue("reasoning").jsonObject)
    }
}
