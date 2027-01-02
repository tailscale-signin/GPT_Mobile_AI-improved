package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ReasoningConfig
import dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenAiResponsesReasoningTest {
    private val official = "https://api.openai.com/v1/"
    private val off = RequestConstraints(reasoningModeOverride = ReasoningMode.OFF, maximizeReasoning = true, intelligenceEffort = IntelligenceEffort.PRO)

    @Test fun instantEngineeringAndMechanicalRecoverySerializeOnlyTheQualifiedOffControl() {
        for (mode in listOf(ReasoningMode.AUTO, ReasoningMode.ON)) {
            for (model in listOf("gpt-5.6", "gpt-5.2-2025-12-11", "gpt-6.3-astra")) {
                for (mechanical in listOf(false, true)) {
                    val engineering = RequestConstraints(
                        intelligenceEffort = IntelligenceEffort.INSTANT,
                        reasoningModeOverride = mode,
                        gitHubIntelligenceLevel = GitHubIntelligenceLevel.INTELLIGENT,
                        gitHubEffort = GitHubReasoningEffort.HIGH,
                        maximizeReasoning = true
                    )
                    val control = requireNotNull(OpenAiResponsesReasoning.request(official, model, true, engineering, mechanical))
                    assertEquals(ReasoningConfig(effort = "none"), control)
                    assertEquals(JsonObject(mapOf("effort" to JsonPrimitive("none"))), Json.parseToJsonElement(Json.encodeToString(control)))
                }
            }
        }
    }

    @Test fun ordinaryInstantDisablesOptionalReasoningWithoutChangingOtherLevels() {
        val automatic = RequestConstraints(reasoningModeOverride = ReasoningMode.AUTO)
        assertEquals("none", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, automatic.copy(intelligenceEffort = IntelligenceEffort.INSTANT), false)?.effort)
        assertEquals("low", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, automatic.copy(intelligenceEffort = IntelligenceEffort.FAST), false)?.effort)
        assertEquals("high", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, automatic.copy(intelligenceEffort = IntelligenceEffort.DEEP), false)?.effort)
        assertEquals("xhigh", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, automatic.copy(intelligenceEffort = IntelligenceEffort.PRO), false)?.effort)
    }

    @Test fun instantDoesNotInventDisableSupportOnMandatoryCustomOrUnknownRoutes() {
        val engineering = RequestConstraints(
            intelligenceEffort = IntelligenceEffort.INSTANT,
            reasoningModeOverride = ReasoningMode.AUTO,
            gitHubEffort = GitHubReasoningEffort.HIGH,
            maximizeReasoning = true
        )
        val baseline = engineering.copy(intelligenceEffort = null)
        for ((url, model) in listOf(
            official to "gpt-5.2-pro",
            "https://proxy.example/v1" to "gpt-5.6",
            official to "gpt-5.6-unqualified",
            official to "gpt-6-unqualified"
        )) {
            val actual = OpenAiResponsesReasoning.request(url, model, true, engineering, false)
            assertEquals(OpenAiResponsesReasoning.request(url, model, true, baseline, false), actual)
            org.junit.Assert.assertFalse(actual?.effort == "none")
        }
    }

    @Test fun explicitOffWinsOnTheExactResponsesRoute() {
        for (model in listOf("gpt-5.6", "gpt-5.6-sol", "gpt-5.2-2025-12-11")) {
            val sent = OpenAiResponsesReasoning.request(official, model, true, off, true)
            assertEquals("none", sent?.effort)
            assertNull(sent?.summary)
        }
    }

    @Test fun customProxyUnknownVariantAndMandatoryReasoningDoNotAcquireADisableControl() {
        assertNull(OpenAiResponsesReasoning.disableSupport("https://proxy.example/v1", "gpt-5.6"))
        assertNull(OpenAiResponsesReasoning.disableSupport(official, "gpt-5.6-unqualified"))
        assertEquals(false, OpenAiResponsesReasoning.disableSupport(official, "gpt-5.2-pro"))
        assertNull(OpenAiResponsesReasoning.request(official, "gpt-5.2-pro", true, off, false))
    }

    @Test fun savedOffSurvivesAutomaticEscalationInOrdinaryChat() {
        val automatic = RequestConstraints(maximizeReasoning = true, intelligenceEffort = IntelligenceEffort.PRO)
        assertEquals("none", OpenAiResponsesReasoning.request(official, "gpt-5.6", false, automatic, false)?.effort)
        val on = automatic.copy(reasoningModeOverride = ReasoningMode.ON)
        org.junit.Assert.assertTrue(OpenAiResponsesReasoning.request(official, "gpt-5.6", false, on, false)?.effort in setOf("high", "xhigh"))
    }

    @Test fun assistedBenchmarkEffortReachesProviderPolicyOnlyWhenPermitted() {
        val deep = RequestConstraints(requestRole = "benchmark", intelligenceEffort = IntelligenceEffort.DEEP)
        assertEquals("high", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, deep, false)?.effort)
        assertEquals("none", OpenAiResponsesReasoning.request(official, "gpt-5.6", true, deep.copy(allowReasoning = false), false)?.effort)
    }
}
