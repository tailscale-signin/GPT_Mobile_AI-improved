package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectiveProfileSettingsTest {
    @Test fun archivedProProfileExplainsLegacyOffAndBufferedOverride() {
        val preference = ProfileReasoningPolicy.capture(false, null)
        val settings = EffectiveProfileSettings(
            IntelligenceEffort.PRO,
            ProfileReasoningPolicy.resolve(preference, null, true),
            ProfileStreamingPolicy.resolve(true, false),
            "OPENROUTER",
            "selected-model"
        )
        assertEquals(ReasoningMode.OFF, settings.reasoning.mode)
        assertFalse(requireNotNull(settings.streaming).enabled)
        assertTrue(settings.summary.contains("older saved preference"))
        assertTrue(settings.summary.contains("Streaming: off (provider override)"))
        assertTrue(settings.summary.contains("Selected model: selected-model"))
        assertFalse(settings.summary.contains("Gateway"))
    }

    @Test fun explicitReasoningOffSurvivesEveryEffortAndNoOverrideInheritsStreamSetting() {
        val preference = ProfileReasoningPreference(ReasoningMode.OFF)
        for (effort in IntelligenceEffort.entries) {
            val settings = EffectiveProfileSettings(effort, ProfileReasoningPolicy.resolve(preference, null, true), ProfileStreamingPolicy.resolve(false, null), "LLAMA", "local-model")
            assertEquals(ReasoningMode.OFF, settings.reasoning.mode)
            assertEquals("PROFILE", settings.streaming?.source)
            assertFalse(requireNotNull(settings.streaming).enabled)
        }
    }

    @Test fun invalidOverridesNeverDisplayAnAssumedStreamingValue() {
        val settings = EffectiveProfileSettings(null, ResolvedProfileReasoning(ReasoningMode.AUTO, "PROFILE_EXPLICIT"), null, "OPENROUTER", "", overridesValid = false)
        assertTrue(settings.summary.contains("unavailable until provider overrides are corrected"))
        assertFalse(settings.summary.contains("Streaming: on"))
        assertTrue(settings.summary.contains("not selected"))
    }

    @Test fun providerStreamingPrecedenceIsTheSameForBothBooleanOverrides() {
        for (saved in listOf(false, true)) {
            assertEquals(saved, ProfileStreamingPolicy.resolve(saved, null).enabled)
            for (override in listOf(false, true)) {
                assertEquals(override, ProfileStreamingPolicy.resolve(saved, override).enabled)
                assertEquals("PROVIDER_OVERRIDE", ProfileStreamingPolicy.resolve(saved, override).source)
            }
        }
    }

    @Test fun configuredRouteShowsTheOriginWithoutCredentialOrRequestPayload() {
        assertEquals("https://models.example:8443", ProfileRoutePreview.origin("https://user:PRIVATE_CANARY@models.example:8443/v1?token=PRIVATE_CANARY#PRIVATE_CANARY"))
        assertEquals("provider default", ProfileRoutePreview.origin(""))
        assertEquals("invalid configured route", ProfileRoutePreview.origin("PRIVATE_CANARY"))
        assertEquals("invalid configured route", ProfileRoutePreview.origin("file:///PRIVATE_CANARY"))
    }
}
