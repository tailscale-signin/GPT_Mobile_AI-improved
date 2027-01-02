package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileReasoningPreferenceTest {
    @Test fun llamaOptionsTravelWithTheAcceptedTurnAndKeepOlderProfilesUnchanged() {
        val prior = Json.decodeFromString<ProfileReasoningPreference>("""{"mode":"AUTO","origin":"USER"}""")
        assertEquals(null, prior.llama)
        val options = LlamaReasoningOptions("slider", 0, "Finish with the answer.", false)
        val accepted = prior.copy(llama = options)
        assertEquals(accepted, Json.decodeFromString<ProfileReasoningPreference>(Json.encodeToString(accepted)))
        assertFalse(accepted.toString().contains("Finish with the answer."))
        assertEquals(options, ProfileReasoningPolicy.forSlider(accepted, IntelligenceEffort.PRO).llama)
        for (invalid in listOf(options.copy(effort = "unknown"), options.copy(budgetTokens = -2), options.copy(budgetTokens = 16_777_217), options.copy(budgetMessage = "x".repeat(513)), options.copy(budgetMessage = "a\nb"))) {
            assertFalse(invalid.isValid())
        }
    }

    @Test fun llamaSliderScalesWithinTheSelectedTemplateAndExplicitOffWins() {
        val slider = LlamaReasoningOptions(effort = "slider", preserve = true)
        val ramp = IntelligenceEffort.orderedLevels.map { slider.resolve(ReasoningMode.AUTO, it) }
        assertEquals(listOf(null, "low", "medium", "medium", "high", "xhigh", "xhigh"), ramp.map { it.effort })
        assertEquals(listOf(0, 256, 1024, 1024, 3072, 8192, 8192), ramp.map { it.budgetTokens })
        assertEquals(0, slider.resolve(ReasoningMode.ON, IntelligenceEffort.INSTANT).budgetTokens)
        assertEquals(LlamaReasoningOptions(), slider.resolve(ReasoningMode.OFF, IntelligenceEffort.PRO))
        val bounded = slider.resolve(ReasoningMode.AUTO, IntelligenceEffort.PRO, listOf("low", "medium", "high"), listOf("high"), false)
        assertEquals(LlamaReasoningOptions("medium", 8192), bounded)
        assertEquals(null, slider.resolve(ReasoningMode.ON, IntelligenceEffort.FAST, listOf("high")).effort)
        assertEquals(null, slider.resolve(ReasoningMode.ON, IntelligenceEffort.FAST, rejected = listOf("low")).effort)
        assertEquals(-1, slider.copy(budgetTokens = -1).resolve(ReasoningMode.ON, IntelligenceEffort.FAST).budgetTokens)
    }

    @Test fun llamaSliderUsesTheHighestAdvertisedUltraControlWithoutChangingExplicitTemplateOptions() {
        val slider = LlamaReasoningOptions(effort = "slider")
        val available = listOf("minimal", "low", "medium", "high", "xhigh", "max")
        val expected = listOf(null, "low", "medium", "medium", "high", "xhigh", "max")
        for ((index, level) in IntelligenceEffort.orderedLevels.withIndex()) {
            val resolved = slider.resolve(ReasoningMode.ON, level, available)
            assertEquals(expected[index], resolved.effort)
            if (level == IntelligenceEffort.INSTANT) {
                val zero = LlamaReasoningOptions(budgetTokens = 0)
                assertEquals(zero, resolved)
                assertEquals(zero, slider.resolve(ReasoningMode.OFF, level, available))
                assertEquals(zero, LlamaReasoningOptions("high", 256).resolve(ReasoningMode.AUTO, level, available))
                continue
            }
            assertEquals(LlamaReasoningOptions(), slider.resolve(ReasoningMode.OFF, level, available))
            val explicit = LlamaReasoningOptions(effort = "low", budgetTokens = 256)
            assertEquals(explicit, explicit.resolve(ReasoningMode.AUTO, level, available))
        }
        val rejected = slider.resolve(ReasoningMode.AUTO, IntelligenceEffort.ULTRA, available, rejected = listOf("max"))
        assertEquals(LlamaReasoningOptions("xhigh", 8192), rejected)
    }

    @Test fun legacyOffIsPreservedAndDistinguishedFromUserChoice() {
        val legacy = ProfileReasoningPolicy.capture(false, null)
        assertEquals(ReasoningMode.OFF, legacy.mode)
        assertEquals(ReasoningPreferenceOrigin.LEGACY_PROFILE, legacy.origin)
        assertEquals(legacy, ProfileReasoningPolicy.forSlider(legacy, null))
        val pro = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO
        assertEquals(ReasoningMode.AUTO, ProfileReasoningPolicy.forSlider(legacy, pro).mode)
        val pinned = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER)
        assertEquals(pinned, ProfileReasoningPolicy.forSlider(pinned, pro))
        assertTrue(legacy.explanation.contains("older saved setting"))
        val user = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER)
        assertEquals(user, ProfileReasoningPolicy.capture(true, user, ReasoningMode.ON))
        assertFalse(user.explanation.contains("older saved setting"))
        assertEquals(ReasoningPreferenceOrigin.LEGACY_LLAMA, ProfileReasoningPolicy.capture(false, null, ReasoningMode.AUTO).origin)
    }

    @Test fun followSliderAndAlwaysOnHaveIntensityWhileOffAlwaysWins() {
        for (mode in ReasoningMode.entries) {
            val preference = ProfileReasoningPreference(mode, ReasoningPreferenceOrigin.USER)
            for (effort in IntelligenceEffort.orderedLevels) {
                val selected = RequestConstraints(intelligenceEffort = effort, profileReasoningPreference = preference)
                assertEquals(mode != ReasoningMode.OFF, selected.reasoningEnabled(false))
                assertEquals(mode != ReasoningMode.OFF, selected.reasoningEnabled(true))
                assertFalse(selected.copy(allowReasoning = false, maximizeReasoning = true).reasoningEnabled(true))
                assertFalse(selected.copy(reasoningModeOverride = ReasoningMode.OFF).reasoningEnabled(true))
                assertTrue(selected.copy(reasoningModeOverride = ReasoningMode.ON).reasoningEnabled(false))
            }
        }
        assertFalse(RequestConstraints(maximizeReasoning = true).reasoningEnabled(false))
    }

    @Test fun previewAndFinalDispatchResolveTheSameFrozenPreference() {
        val follow = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
        assertEquals(ReasoningMode.AUTO, ProfileReasoningPolicy.forRequest(false, follow, ReasoningMode.OFF))
        assertEquals(ReasoningMode.OFF, ProfileReasoningPolicy.forRequest(true, follow, ReasoningMode.ON, false))
        assertEquals(ReasoningMode.ON, ProfileReasoningPolicy.forRequest(false, null, ReasoningMode.OFF, true))
        assertEquals(ReasoningMode.OFF, ProfileReasoningPolicy.forRequest(false, null))
        assertEquals(ReasoningMode.AUTO, ProfileReasoningPolicy.forRequest(false, null, ReasoningMode.AUTO))
    }

    @Test fun conversationOverrideAndHardRestrictionHaveDistinctSources() {
        val off = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER)
        assertEquals(ResolvedProfileReasoning(ReasoningMode.OFF, "PROFILE_USER"), ProfileReasoningPolicy.resolve(off, null, true))
        assertEquals(ResolvedProfileReasoning(ReasoningMode.ON, "CONVERSATION_ON"), ProfileReasoningPolicy.resolve(off, ReasoningMode.ON, true))
        assertEquals(ResolvedProfileReasoning(ReasoningMode.OFF, "CONVERSATION_OFF"), ProfileReasoningPolicy.resolve(off, ReasoningMode.OFF, true))
        assertEquals(ResolvedProfileReasoning(ReasoningMode.OFF, "REQUEST_RESTRICTION"), ProfileReasoningPolicy.resolve(off, ReasoningMode.ON, false))
    }

    @Test fun acceptedPreferencesRoundTripAndScopeCannotFollowSubsequentChanges() {
        val chosen = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
        assertEquals(chosen, Json.decodeFromString(ProfileReasoningPreference.serializer(), Json.encodeToString(ProfileReasoningPreference.serializer(), chosen)))
        val saved = mutableMapOf("profile" to chosen)
        val accepted = AcceptedIntelligenceEffortScope(IntelligenceEffort.PRO, saved)
        saved["profile"] = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER)
        assertEquals(chosen, accepted.profileReasoningPreferences?.get("profile"))
        assertEquals(IntelligenceEffort.PRO, accepted.effort)
    }
}
