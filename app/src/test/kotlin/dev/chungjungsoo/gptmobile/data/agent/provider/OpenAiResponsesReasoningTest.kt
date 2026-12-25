package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenAiResponsesReasoningTest {
    private val official = "https://api.openai.com/v1/"
    private val off = RequestConstraints(reasoningModeOverride = ReasoningMode.OFF, maximizeReasoning = true, intelligenceEffort = IntelligenceEffort.PRO)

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
