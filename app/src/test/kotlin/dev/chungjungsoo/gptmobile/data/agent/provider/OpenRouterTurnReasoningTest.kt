package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoning
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities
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

    @Test fun catalogAliasSerializesInstantAndShortReviewControlsAfterPrivacyPreferencesAreMerged() {
        val alias = "~fixture/flash-latest"
        val endpoint = "https://openrouter.ai/api/v1"
        OpenRouterCatalogLimits.remember(
            listOf(
                OpenRouterModelItem(
                    alias,
                    supportedParameters = listOf("reasoning"),
                    reasoning = OpenRouterReasoningCapabilities(mandatory = false, supportedEfforts = listOf("none", "low", "high", "max"))
                )
            )
        )
        val preferences = OpenRouterProviderRouting(allowFallbacks = false, zdr = true, dataCollection = "deny")
        for (effort in IntelligenceEffort.orderedLevels) {
            val primary = RequestConstraints(
                intelligenceEffort = effort,
                reasoningModeOverride = ReasoningMode.AUTO,
                profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.LEGACY_PROFILE),
                allowTools = false,
                maxOutputTokens = 4096
            )
            val constraints = if (effort == IntelligenceEffort.INSTANT) primary else primary.forRole("intelligence-review").copy(maxOutputTokens = 2048)
            val route = OpenRouterTurnRouting.resolve(preferences, alias, endpoint, constraints, emptyList(), null)
            val control = OpenRouterTurnReasoning.request(true, constraints, route.reasoningLimits(endpoint, alias, null), route.fallbackModels.isNotEmpty())
            val wire = Json.encodeToString(
                ChatCompletionRequest.serializer(),
                ChatCompletionRequest(alias, listOf(ChatMessage(Role.USER)), provider = route.provider, maxTokens = constraints.maxOutputTokens, reasoning = control)
            )
            val receipt = ReasoningControlReceipt.fromPayload(
                wire,
                ProviderRequestConfig(endpoint, null, providerType = "OPENROUTER", selectedModel = alias, requestedIntelligenceEffort = effort, requestRole = constraints.requestRole ?: "primary")
            )
            assertEquals(effort.name, "reasoning.effort=none", receipt.transmittedControl)
            assertEquals("AVAILABLE", receipt.decision?.catalogStatus)
            assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
            assertEquals(true, route.provider.zdr)
            assertEquals("deny", route.provider.dataCollection)
            assertEquals(false, route.provider.allowFallbacks)
            assertNull(route.provider.sort)
            assertEquals(JsonPrimitive(alias), (Json.parseToJsonElement(wire) as JsonObject)["model"])
        }
    }

    @Test fun sortedSingleModelSerializesSliderAtEveryLevelAndKeepsTheAcceptedPolicy() {
        val model = "fixture/slider"
        val endpoint = "https://openrouter.ai/api/v1"
        val profile = """{"stream":false,"provider":{"sort":"throughput","allow_fallbacks":false}}"""
        val (options, overrides) = OpenRouterPolicy.decodeProfile(profile)
        val connection = OpenRouterProviderRouting(zdr = true, dataCollection = "deny")
        val policy = OpenRouterPolicy.resolve(connection, overrides)
        val choices = listOf("minimal", "low", "medium", "high", "xhigh", "max")
        val expected = listOf("minimal", "low", "medium", "medium", "high", "xhigh", "max")
        val capability = OpenRouterReasoningCapabilities(supportedEfforts = choices, mandatory = true)
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("reasoning"), reasoning = capability)))
        for ((index, effort) in IntelligenceEffort.orderedLevels.withIndex()) {
            val constraints = RequestConstraints(
                intelligenceEffort = effort,
                maxOutputTokens = 4096,
                allowTools = false,
                reasoningModeOverride = ReasoningMode.AUTO,
                profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.LEGACY_PROFILE)
            )
            val route = OpenRouterTurnRouting.resolve(policy, model, endpoint, constraints, emptyList(), null)
            val limits = route.reasoningLimits(endpoint, model, profile)
            val request = ChatCompletionRequest(
                model,
                listOf(ChatMessage(Role.USER)),
                stream = requireNotNull(options?.stream),
                provider = route.provider,
                maxTokens = constraints.maxOutputTokens,
                reasoning = OpenRouterTurnReasoning.request(false, constraints, limits, route.fallbackModels.isNotEmpty())
            )
            val wire = Json.encodeToString(ChatCompletionRequest.serializer(), request)
            val config = ProviderRequestConfig(endpoint, null, providerType = "OPENROUTER", selectedModel = model, requestedIntelligenceEffort = effort, reasoningCapabilityRouting = profile)
            val receipt = ReasoningControlReceipt.fromPayload(wire, config)
            assertEquals(effort.name, "reasoning.effort=${expected[index]}", receipt.transmittedControl)
            assertEquals("AVAILABLE", receipt.decision?.catalogStatus)
            assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
            assertEquals(policy, route.provider)
            assertEquals(false, route.provider.allowFallbacks)
            assertEquals(false, request.stream)
            assertEquals(true, request.provider?.zdr)
            assertNull(request.models)
            assertEquals(false, OpenRouterTurnReasoning.request(false, constraints.copy(allowReasoning = false), limits, false)?.enabled)
        }
    }

    @Test fun sortingNeverRestoresHostSpecificLimitsOrUnverifiedCapabilities() {
        val model = "fixture/current"
        val options = """{"provider":{"sort":"throughput","allow_fallbacks":false}}"""
        val capability = OpenRouterReasoningCapabilities(supportedEfforts = listOf("high"), supportsMaxTokens = true)
        val entry = OpenRouterModelItem(
            model,
            topProvider = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterTopProvider(maxCompletionTokens = 8192),
            supportedParameters = listOf("reasoning", "temperature"),
            reasoning = capability
        )
        OpenRouterCatalogLimits.remember(listOf(entry))
        val policy = OpenRouterProviderRouting(allowFallbacks = false, sort = "throughput")
        val route = OpenRouterTurnRouting(policy, emptyList(), null)
        val sorted = requireNotNull(route.reasoningLimits(null, model, options))
        assertEquals(setOf("high"), sorted.reasoningEfforts)
        assertNull(sorted.output)
        assertNull(sorted.temperatureSupported)
        assertNull(sorted.reasoningMaxTokensSupported)
        assertNull(route.reasoningLimits("https://private.example", model, options))
        assertNull(route.reasoningLimits(null, "fixture/different", options))
        assertNull(route.copy(fallbackModels = listOf("fixture/other")).reasoningLimits(null, model, options))
        val pinned = route.copy(provider = policy.copy(order = listOf("pinned")))
        assertEquals(false, pinned.reasoningLimits(null, model, options)?.reasoningControlAdvertised)
        for (profile in listOf("invalid", """{"provider":{"only":["pinned"]}}""", """{"provider":{"sort":"unknown"}}""", """{"future_option":true}""")) {
            assertEquals(false, route.reasoningLimits(null, model, profile)?.reasoningControlAdvertised)
        }
        OpenRouterCatalogLimits.remember(listOf(entry.copy(supportedParameters = emptyList(), reasoning = null)))
        assertEquals(false, route.reasoningLimits(null, model, options)?.reasoningControlAdvertised)
        OpenRouterCatalogLimits.remember(listOf(entry), monotonicMillis = System.nanoTime() / 1_000_000 - OpenRouterCatalogLimits.MAX_AGE_MILLIS - 1)
        assertNull(route.reasoningLimits(null, model, options))
    }

    @Test fun shortAnswersAndReviewersProtectTheirVisibleOutputWithoutChangingExplicitControls() {
        val google = advertised.copy(reasoningEfforts = setOf("low", "high"), reasoningMandatory = true)
        val optional = advertised.copy(reasoningEfforts = setOf("none", "low", "high"), reasoningMandatory = false)
        val binary = advertised.copy(reasoningEfforts = emptySet(), reasoningObjectAdvertised = true, reasoningMandatory = false)
        for (effort in IntelligenceEffort.orderedLevels) {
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

    @Test fun explicitOnAndFollowSliderMapAllSevenLevelsEvenAfterLegacyOff() {
        for (mode in listOf(ReasoningMode.AUTO, ReasoningMode.ON)) {
            for (legacy in listOf(false, true)) {
                val controls = IntelligenceEffort.orderedLevels.map { effort ->
                    val constraints = RequestConstraints(
                        intelligenceEffort = effort,
                        reasoningModeOverride = mode,
                        profileReasoningPreference = ProfileReasoningPreference(mode, ReasoningPreferenceOrigin.USER)
                    )
                    OpenRouterTurnReasoning.request(legacy, constraints, advertised, false)?.effort
                }
                assertEquals(listOf("minimal", "low", "medium", "medium", "high", "xhigh", "xhigh"), controls)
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
        val repair = on.forRole("intelligence-repair")
        assertEquals("xhigh", OpenRouterTurnReasoning.request(false, repair, advertised, false)?.effort)
        assertEquals("xhigh", OpenRouterTurnReasoning.request(false, repair.copy(maxOutputTokens = 4096), advertised, false)?.effort)
        assertEquals("low", OpenRouterTurnReasoning.request(false, repair.copy(maxOutputTokens = 2048), advertised, false)?.effort)
    }

    @Test fun instantDisablesOptionalReasoningEvenWithAlwaysOn() {
        val instant = RequestConstraints(intelligenceEffort = IntelligenceEffort.INSTANT, reasoningModeOverride = ReasoningMode.ON)
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet(), reasoningMandatory = false)
        assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(true, instant, binary, false))
        val optional = advertised.copy(reasoningEfforts = setOf("none", "low"))
        assertEquals("none", OpenRouterTurnReasoning.request(true, instant, optional, false)?.effort)
    }

    @Test fun binaryOnlyRoutesEnableDeepAndProReviewWithoutInventingIntensity() {
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet())
        for (effort in IntelligenceEffort.orderedLevels) {
            val constraints = RequestConstraints(
                intelligenceEffort = effort,
                reasoningModeOverride = ReasoningMode.AUTO,
                profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
            )
            val review = constraints.forRole("intelligence-review")
            // A High or Fast check has a small allowance that hidden thinking can use up before its verdict.
            val expected = when (effort) {
                IntelligenceEffort.INSTANT -> null
                IntelligenceEffort.FAST, IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> OpenRouterReasoning(enabled = false)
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

    @Test fun explicitProfileOnIsPreservedBeforeTheDispatcherCopiesItIntoTheOverride() {
        val binary = advertised.copy(reasoningObjectAdvertised = true, reasoningEfforts = emptySet(), reasoningMandatory = false)
        val selected = RequestConstraints(
            intelligenceEffort = IntelligenceEffort.FAST,
            profileReasoningPreference = ProfileReasoningPreference(ReasoningMode.ON, ReasoningPreferenceOrigin.USER)
        )
        val review = selected.forRole("intelligence-review").copy(maxOutputTokens = 1024)
        val helper = selected.copy(intelligenceEffort = IntelligenceEffort.ULTRA).forRole("ultra-advisor-challenge")
        for (request in listOf(review, helper)) {
            assertEquals(OpenRouterReasoning(enabled = true), OpenRouterTurnReasoning.request(false, request, binary, false))
            assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(false, request.copy(reasoningModeOverride = ReasoningMode.OFF), binary, false))
            assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(false, request.copy(allowReasoning = false), binary, false))
            assertNull(OpenRouterTurnReasoning.request(false, request, binary, true))
        }
        assertEquals(OpenRouterReasoning(enabled = false), OpenRouterTurnReasoning.request(false, selected.copy(intelligenceEffort = IntelligenceEffort.INSTANT), binary, false))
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
