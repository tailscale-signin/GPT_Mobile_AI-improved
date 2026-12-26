package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoning
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OpenRouterTurnReasoningTest {
    private val advertised = OpenRouterCatalogLimits.Limits(32768, 8192, reasoningControlAdvertised = true, reasoningEfforts = setOf("minimal", "low", "medium", "high", "xhigh"))

    @Test fun shortAnswersAndReviewersProtectTheirVisibleOutputWithoutChangingExplicitControls() {
        val google = advertised.copy(reasoningEfforts = setOf("low", "high"), reasoningMandatory = true)
        val optional = advertised.copy(reasoningEfforts = setOf("none", "low", "high"), reasoningMandatory = false)
        val binary = advertised.copy(reasoningEfforts = emptySet(), reasoningObjectAdvertised = true, reasoningMandatory = false)
        for (effort in IntelligenceEffort.entries) {
            val selected = RequestConstraints(intelligenceEffort = effort, reasoningModeOverride = ReasoningMode.AUTO)
            val primary = selected.copy(maxOutputTokens = 1024)
            val review = selected.forRole("intelligence-review").copy(maxOutputTokens = 2048)
            val recovery = selected.withoutTools().forRole("provider_output_limit_continuation").copy(maxOutputTokens = 4096)
            for (request in listOf(primary, review, recovery)) {
                assertEquals("low", OpenRouterTurnReasoning.request(true, request, google, false)?.effort)
                assertEquals("minimal", OpenRouterTurnReasoning.request(true, request, advertised, false)?.effort)
                assertEquals("none", OpenRouterTurnReasoning.request(true, request, optional, false)?.effort)
                assertEquals(false, OpenRouterTurnReasoning.request(true, request, binary, false)?.enabled)
                assertNull(OpenRouterTurnReasoning.request(true, request, binary.copy(reasoningMandatory = true), false))
                assertNull(OpenRouterTurnReasoning.request(true, request, advertised, true))
                assertEquals(false, OpenRouterTurnReasoning.request(true, request.copy(reasoningModeOverride = ReasoningMode.OFF), advertised, false)?.enabled)
            }
            assertEquals("minimal", OpenRouterTurnReasoning.request(true, selected.copy(maxOutputTokens = 8192), advertised, false, outputAllowance = 512)?.effort)
            val on = selected.copy(reasoningModeOverride = ReasoningMode.ON)
            assertEquals(OpenRouterTurnReasoning.request(true, on, advertised, false), OpenRouterTurnReasoning.request(true, on, advertised, false, outputAllowance = 512))
        }
    }

    @Test fun explicitOnAndFollowSliderSelectFiveSupportedIntensitiesEvenAfterLegacyOff() {
        for (mode in listOf(ReasoningMode.AUTO, ReasoningMode.ON)) {
            for (legacy in listOf(false, true)) {
                val controls = IntelligenceEffort.entries.map { effort ->
                    val constraints = RequestConstraints(
                        intelligenceEffort = effort,
                        reasoningModeOverride = mode,
                        profileReasoningPreference = ProfileReasoningPreference(mode, ReasoningPreferenceOrigin.USER)
                    )
                    OpenRouterTurnReasoning.request(legacy, constraints, advertised, false)?.effort
                }
                assertEquals(listOf("minimal", "low", "medium", "high", "xhigh", "xhigh"), controls)
            }
        }
    }

    @Test fun noUnknownOrFallbackRouteAcquiresAnOptionalControl() {
        val selected = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO, reasoningModeOverride = ReasoningMode.ON)
        assertNull(OpenRouterTurnReasoning.request(false, selected, null, false))
        assertNull(OpenRouterTurnReasoning.request(false, selected, advertised, true))
        assertNull(OpenRouterTurnReasoning.request(false, selected, advertised.copy(reasoningControlAdvertised = false), false))
        assertNull(OpenRouterTurnReasoning.request(false, selected, advertised.copy(reasoningEfforts = setOf("medium")), false))
        assertEquals("max", OpenRouterTurnReasoning.request(false, selected, advertised.copy(reasoningEfforts = setOf("max", "high")), false)?.effort)
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet())
        assertEquals(true, OpenRouterTurnReasoning.request(false, selected, binary, false)?.enabled)
        assertNull(OpenRouterTurnReasoning.request(false, selected, binary, true))
        assertEquals("high", OpenRouterTurnReasoning.request(false, selected, advertised.copy(reasoningEfforts = setOf("high")), false)?.effort)
    }

    @Test fun deliberateOffIsNeverEscalatedAndHelpersAreBounded() {
        val selected = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO, profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER))
        assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(true, selected.copy(maximizeReasoning = true), advertised, false))
        val on = selected.copy(reasoningModeOverride = ReasoningMode.ON)
        assertEquals("low", OpenRouterTurnReasoning.request(false, on.forRole("intelligence-plan"), advertised, false)?.effort)
        assertEquals("xhigh", OpenRouterTurnReasoning.request(false, on.forRole("intelligence-review"), advertised, false)?.effort)
        assertEquals("high", OpenRouterTurnReasoning.request(false, on.copy(intelligenceEffort = IntelligenceEffort.DEEP).forRole("intelligence-review"), advertised, false)?.effort)
        assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(true, selected.forRole("intelligence-review"), advertised, false))
        assertEquals("xhigh", OpenRouterTurnReasoning.request(false, on.forRole("intelligence-repair"), advertised, false)?.effort)
    }

    @Test fun binaryOnlyRoutesEnableDeepAndProReviewWithoutInventingIntensity() {
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet())
        for (effort in IntelligenceEffort.entries) {
            val constraints = RequestConstraints(
                intelligenceEffort = effort,
                reasoningModeOverride = ReasoningMode.AUTO,
                profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
            )
            val review = constraints.forRole("intelligence-review")
            // A High or Fast check has a small allowance that hidden thinking can use up before its verdict.
            val expected = when (effort) {
                IntelligenceEffort.INSTANT -> null
                IntelligenceEffort.FAST, IntelligenceEffort.BALANCED -> OpenRouterReasoning(enabled = false)
                else -> OpenRouterReasoning(enabled = true)
            }
            assertEquals(expected, OpenRouterTurnReasoning.request(false, review, binary, false))
            assertNull(OpenRouterTurnReasoning.request(false, review, binary, true))
            assertNull(OpenRouterTurnReasoning.request(false, constraints.forRole("intelligence-plan"), binary, false))
            if (effort == IntelligenceEffort.BALANCED) {
                assertNull(OpenRouterTurnReasoning.request(false, review, binary.copy(reasoningMandatory = true), false))
            }
            assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(false, review.copy(reasoningModeOverride = ReasoningMode.OFF), binary, false))
        }
    }

    @Test fun ultraHelpersThinkBrieflySoTheWriterCanStart() {
        val automatic = RequestConstraints(
            intelligenceEffort = IntelligenceEffort.ULTRA,
            reasoningModeOverride = ReasoningMode.AUTO,
            profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
        )
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet())
        val helper = automatic.forRole("ultra-advisor-challenge")
        assertEquals("low", OpenRouterTurnReasoning.request(false, helper, advertised, false)?.effort)
        assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(false, helper, binary, false))
        // The writer keeps its full setting, and an explicit choice by the user always wins.
        assertEquals("xhigh", OpenRouterTurnReasoning.request(false, automatic.forRole("primary"), advertised, false)?.effort)
        assertEquals(OpenRouterReasoning(enabled = true), OpenRouterTurnReasoning.request(false, helper.copy(reasoningModeOverride = ReasoningMode.ON), binary, false))
    }

    @Test fun serializedReceiptsRetainPermissionSourceAndNeverClaimEffectiveReasoning() {
        val constraints = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO, reasoningModeOverride = ReasoningMode.ON)
        val control = OpenRouterTurnReasoning.request(false, constraints, advertised, false)!!
        val payload = JsonObject(mapOf("reasoning" to Json.encodeToJsonElement(OpenRouterReasoning.serializer(), control)))
        val receipt = ReasoningControlReceipt.fromPayload(
            payload.toString(),
            ProviderRequestConfig(
                "https://openrouter.ai/api/v1",
                null,
                providerType = "OPENROUTER",
                selectedModel = "test/model",
                configuredProfileReasoning = false,
                reasoningMode = ReasoningMode.ON,
                requestedIntelligenceEffort = IntelligenceEffort.PRO,
                reasoningPreferenceSource = "CONVERSATION_ON"
            )
        )
        assertFalse(receipt.disableRequested)
        assertEquals("reasoning.effort=xhigh", receipt.transmittedControl)
        assertEquals(JsonPrimitive("CONVERSATION_ON"), receipt.evidence()["reasoning_preference_source"])
        assertEquals(false, receipt.decision?.savedOffApplied)
        assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
    }
}
