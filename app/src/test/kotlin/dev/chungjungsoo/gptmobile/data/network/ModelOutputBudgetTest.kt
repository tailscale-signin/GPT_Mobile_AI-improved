package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.LocalOutputAllocation
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.context.ReasoningTemplateControl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelOutputBudgetTest {
    private val automatic = ProviderRequestConfig(
        apiUrl = "https://openrouter.ai/api/v1",
        token = null,
        providerType = "OPENROUTER",
        selectedModel = "fixture/reasoning",
        reasoningMode = ReasoningMode.AUTO,
        requestedIntelligenceEffort = IntelligenceEffort.INSTANT
    )

    @Test fun serializedDisableAvoidsAnUnnecessaryReasoningReserveForAutomaticInstant() {
        for (control in listOf("""{"effort":"none"}""", """{"enabled":false}""")) {
            val root = Json.parseToJsonElement("""{"model":"fixture/reasoning","max_tokens":4096,"reasoning":$control}""").jsonObject
            val minimum = minimumModelOutput(root, automatic, 4096, null, false)
            assertEquals(512L, minimum)
            assertEquals(600, LocalOutputAllocation.reserve(2048, 1192, 256, 4096, minimum = minimum.toInt()))
            assertEquals(256L, minimumModelOutput(root, automatic.copy(requestRole = "intelligence-review"), 2048, null, false))
        }
    }

    @Test fun missingOrConflictingDisableKeepsReasoningHeadroomAndCannotShrinkItToFit() {
        for (body in listOf(
            """{}""",
            """{"reasoning":{"enabled":true}}""",
            """{"reasoning":{"enabled":false,"effort":"high"}}""",
            """{"reasoning":{"effort":"none","max_tokens":512}}"""
        )) {
            val minimum = minimumModelOutput(Json.parseToJsonElement(body).jsonObject, automatic, 4096, null, false)
            assertEquals(1024L, minimum)
            assertThrows(IllegalArgumentException::class.java) {
                LocalOutputAllocation.reserve(2048, 1192, 256, 4096, minimum = minimum.toInt())
            }
        }
    }

    @Test fun cachedLlamaOffUsesItsPreparedToggleWhileStrictOnAndUnknownAutoKeepTheirReserve() {
        val original = Json.parseToJsonElement("""{}""").jsonObject
        val config = automatic.copy(providerType = "LLAMA", apiUrl = "https://runtime.example")
        for (mode in ReasoningMode.entries) {
            val decision = ReasoningPolicy.forRequest(mode, true, false, true, ReasoningTemplateControl.ENABLE_THINKING)
            val root = ReasoningPolicy.apply(original, decision)
            assertEquals(if (mode == ReasoningMode.ON) 1024L else 512L, minimumModelOutput(root, config, 4096, null, false, decision.effective))
        }
        val unknown = ReasoningPolicy.forRequest(ReasoningMode.AUTO, true, false, true, null)
        assertEquals(1024L, minimumModelOutput(ReasoningPolicy.apply(original, unknown), config, 4096, null, false, unknown.effective))
    }

    @Test fun contextRepairPreservesTheUsefulFloorWithoutRaisingAnExplicitCap() {
        val minimum = minimumModelOutput(Json.parseToJsonElement("""{}""").jsonObject, automatic, 4096, null, false)
        val repaired = contextRepairOutputTokens(4096, 512, minimum)
        assertEquals(1024, repaired)
        assertThrows(IllegalArgumentException::class.java) {
            LocalOutputAllocation.reserve(512, 128, 64, repaired, minimum = minimum.toInt())
        }
        assertEquals(128, contextRepairOutputTokens(128, 512, 1024))
        assertEquals(256, contextRepairOutputTokens(4096, 512, 1))
        assertEquals(1024, contextRepairOutputTokens(4096, 8192, 1024))
    }

    @Test fun explicitCapsAndPreparedReasoningOffRemainAuthoritative() {
        val root = Json.parseToJsonElement("""{}""").jsonObject
        assertEquals(128L, minimumModelOutput(root, automatic, 128, null, false))
        assertEquals(256L, minimumModelOutput(root, automatic, 4096, 256, false))
        assertEquals(512L, minimumModelOutput(root, automatic, 4096, null, false, ReasoningMode.OFF))
        assertEquals(512L, minimumModelOutput(root, automatic.copy(allowReasoning = false), 4096, null, false))
        assertEquals(1L, minimumModelOutput(root, automatic.copy(requestedIntelligenceEffort = null), 4096, null, false))
    }
}
