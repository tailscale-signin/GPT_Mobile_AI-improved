package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterMaxPrice
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterTurnRoutingTest {
    private val selected = "vendor/chosen"
    private val backups = listOf("vendor/different")
    private val instant = RequestConstraints(intelligenceEffort = IntelligenceEffort.INSTANT)
    private val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)
    private val original = OpenRouterProviderRouting(
        only = listOf("alpha", "beta"),
        ignore = listOf("gamma"),
        quantizations = listOf("fp16"),
        dataCollection = "deny",
        zdr = true,
        maxPrice = OpenRouterMaxPrice(prompt = JsonPrimitive(0.5), completion = JsonPrimitive(2)),
        requireParameters = true
    )

    private fun route(
        request: RequestConstraints,
        policy: OpenRouterProviderRouting = original,
        model: String = selected,
        url: String? = "https://openrouter.ai/api/v1"
    ) = OpenRouterTurnRouting.resolve(policy, model, url, request, backups, "opaque")

    @Test fun automaticPerformanceHintsRespectAllSevenModesAndHardConstraints() {
        val policy = OpenRouterProviderRouting(zdr = true, dataCollection = "deny", maxPrice = original.maxPrice)
        for ((index, level) in IntelligenceEffort.orderedLevels.withIndex()) {
            val request = RequestConstraints(intelligenceEffort = level)
            val routed = route(request, policy)
            val wire = Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), routed.provider).jsonObject
            assertEquals(JsonPrimitive(listOf(1, 2, 4, 4, 5, 3, 3)[index]), wire["preferred_max_latency"]?.jsonObject?.get("p90"))
            val floor = listOf(null, null, 15, 20, 25, 30, 40)[index]
            assertEquals(floor?.let { JsonPrimitive(it) }, wire["preferred_min_throughput"]?.jsonObject?.get("p50"))
            assertEquals(policy.maxPrice, routed.provider.maxPrice)
            assertEquals(policy.zdr, routed.provider.zdr)
            assertEquals(policy.dataCollection, routed.provider.dataCollection)
            assertEquals(if (level == IntelligenceEffort.INSTANT || level.isProOrUltra) emptyList<String>() else backups, routed.fallbackModels)
            val custom = policy.copy(preferredMaxLatency = JsonPrimitive(8))
            assertEquals(custom.preferredMaxLatency, route(request, custom).provider.preferredMaxLatency)
            assertNull(route(request, custom).provider.preferredMinThroughput)
            assertNull(route(request, policy, url = "https://proxy.invalid/api/v1").provider.preferredMaxLatency)
            assertNull(route(request.copy(lockSelectedRoute = true), policy).provider.preferredMaxLatency)
        }
    }

    @Test fun pinnedInstantPairSortsBothFirstDispatchesWithoutPermittingRetriesOrMixingSessions() {
        val roles = listOf("primary", "instant-reader", "instant-definition")
        val sessions = roles.map { role ->
            val request = instant.pinWorkerRoute(role, lockCorrectionRoute = true).forRole(role)
            val decision = route(request)
            assertTrue(request.lockSelectedRoute)
            assertEquals(original.copy(sort = "latency", allowFallbacks = false), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            assertEquals(decision, route(request))
            val envelope = ChatCompletionRequest(
                selected,
                listOf(ChatMessage(Role.USER)),
                provider = decision.provider,
                models = decision.fallbackModels.ifEmpty { null },
                sessionId = decision.sessionId
            )
            val wire = Json.encodeToJsonElement(ChatCompletionRequest.serializer(), envelope).jsonObject
            assertEquals(JsonPrimitive(selected), wire["model"])
            assertFalse("models" in wire)
            assertEquals(JsonPrimitive("latency"), wire.getValue("provider").jsonObject["sort"])
            assertEquals(JsonPrimitive(false), wire.getValue("provider").jsonObject["allow_fallbacks"])
            assertEquals(JsonPrimitive(true), wire.getValue("provider").jsonObject["zdr"])
            assertEquals("latency", route(request.withoutTools()).provider.sort)
            assertEquals(null, route(request.forRole("github-claim-extraction")).provider.sort)
            assertNotEquals("opaque", decision.sessionId)
            requireNotNull(decision.sessionId)
        }
        assertEquals(roles.size, sessions.distinct().size)
    }

    @Test fun pinnedUltraAdvisorsUsePriceWithinTheExistingProviderPolicy() {
        val ultra = RequestConstraints(intelligenceEffort = IntelligenceEffort.ULTRA)
        for (role in listOf("ultra-advisor-approach", "ultra-advisor-challenge", "ultra-advisor-community")) {
            val request = ultra.pinWorkerRoute(role, lockCorrectionRoute = false).forRole(role)
            val decision = route(request)
            assertEquals(original.copy(sort = "price", allowFallbacks = false), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            assertEquals(null, route(request, url = "https://proxy.invalid/api/v1").provider.sort)
            assertEquals(null, route(request, model = "openrouter/auto").provider.sort)
            assertEquals(null, route(request, model = "vendor/chosen:nitro").provider.sort)
            assertEquals(null, route(request.copy(requireGatewayConversation = true)).provider.sort)
            assertEquals(null, route(request.copy(gitHubIntelligenceLevel = dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE)).provider.sort)
        }
    }

    @Test fun pinnedWorkersRespectInheritedLocksExplicitOrderAndCorrections() {
        val inherited = instant.copy(lockSelectedRoute = true).pinWorkerRoute("primary", true).forRole("primary")
        assertEquals(original.copy(allowFallbacks = false), route(inherited).provider)
        val correction = instant.pinWorkerRoute("answer_contract_rewrite", true).forRole("answer_contract_rewrite")
        assertEquals(original.copy(allowFallbacks = false), route(correction).provider)
        val pair = instant.pinWorkerRoute("primary", true).forRole("primary")
        for (fixed in listOf(original.copy(sort = "throughput"), original.copy(order = listOf("alpha")))) {
            assertEquals(fixed.copy(allowFallbacks = false), route(pair, fixed).provider)
            assertEquals("opaque", route(pair, fixed).sessionId)
        }
        assertEquals(instant, instant.pinWorkerRoute("primary", false))
    }

    @Test fun githubHostFailoverNeedsConsentAndKeepsTheModelAndPrivacyPolicy() {
        val locked = pro.copy(
            lockSelectedRoute = true,
            gitHubIntelligenceLevel = dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE
        )
        val request = locked.copy(allowSameModelHostFallback = true).forRole("primary")
        assertEquals(false, route(locked).provider.allowFallbacks)
        assertEquals(original.copy(allowFallbacks = true), route(request).provider)
        assertTrue(route(request).fallbackModels.isEmpty())
        val restricted = OpenRouterPolicy.resolve(original.copy(allowFallbacks = false), OpenRouterProviderRouting(allowFallbacks = true))
        assertEquals(false, route(request, restricted).provider.allowFallbacks)
        assertEquals(false, route(request, model = "openrouter/auto").provider.allowFallbacks)
        assertEquals(false, route(request, url = "https://proxy.invalid/api/v1").provider.allowFallbacks)
        assertEquals(false, route(request.forRole("github-claim-extraction")).provider.allowFallbacks)
        assertEquals(false, route(request.copy(gitHubIntelligenceLevel = null)).provider.allowFallbacks)
    }

    @Test fun automaticSortingWithoutToolsDoesNotTurnOptionalSamplingIntoAHostRequirement() {
        val policy = OpenRouterProviderRouting(only = listOf("selected"), dataCollection = "deny", zdr = true, allowFallbacks = false)
        for (level in IntelligenceEffort.entries) {
            val plain = RequestConstraints(allowTools = false, intelligenceEffort = level)
            val expectedSort = when (level) {
                IntelligenceEffort.INSTANT -> "latency"
                IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> "price"
                else -> null
            }
            val decision = route(plain, policy)
            assertEquals(policy.copy(sort = expectedSort), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            val wire = Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), decision.provider).jsonObject
            assertFalse("require_parameters" in wire)
            for (explicit in listOf(true, false)) {
                assertEquals(explicit, route(plain, policy.copy(requireParameters = explicit)).provider.requireParameters)
            }
            val strict = plain.copy(requestRole = "intelligence-review", finalResponseSchemaJson = """{"type":"object"}""")
            assertEquals(true, route(strict, policy).provider.requireParameters)
            if (expectedSort != null) {
                assertEquals(true, route(plain.copy(allowTools = true), policy).provider.requireParameters)
            }
        }
    }

    @Test fun automaticRoutesRequireTheirSerializedParametersByDefault() {
        for (request in listOf(instant, pro, RequestConstraints(voiceLatencyRouting = true))) {
            val policy = OpenRouterProviderRouting(only = listOf("selected-host"), zdr = true, allowFallbacks = false)
            val decision = route(request, policy)
            assertEquals(true, decision.provider.requireParameters)
            assertEquals(policy.only, decision.provider.only)
            assertEquals(policy.zdr, decision.provider.zdr)
            assertEquals(false, decision.provider.allowFallbacks)
            val wire = Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), decision.provider).jsonObject
            assertEquals(JsonPrimitive(true), wire["require_parameters"])
            assertTrue(decision.fallbackModels.isEmpty())
            assertNull(policy.requireParameters)
        }
    }

    @Test fun automaticParameterDefaultPreservesExplicitOptOutAndManualRouting() {
        for (request in listOf(instant, pro, RequestConstraints(voiceLatencyRouting = true))) {
            val disabled = OpenRouterProviderRouting(requireParameters = false)
            assertEquals(false, route(request, disabled).provider.requireParameters)
            for (policy in listOf(OpenRouterProviderRouting(order = listOf("selected-host")), OpenRouterProviderRouting(sort = "throughput"))) {
                assertEquals(policy, route(request, policy).provider)
            }
            assertNull(route(request.copy(lockSelectedRoute = true), OpenRouterProviderRouting()).provider.requireParameters)
            assertNull(route(request, OpenRouterProviderRouting(), url = "https://private.example/api/v1").provider.requireParameters)
        }
        assertNull(route(RequestConstraints(intelligenceEffort = IntelligenceEffort.BALANCED), OpenRouterProviderRouting()).provider.requireParameters)
    }

    @Test fun oneModelWithOrderedHostFallbackAndObjectiveScopedSessionOnTheWire() {
        for ((request, sort) in listOf(instant to "latency", pro to "price")) {
            val decision = route(request)
            assertEquals(original.copy(sort = sort, allowFallbacks = true), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            val envelope = ChatCompletionRequest(
                selected,
                listOf(ChatMessage(Role.USER)),
                provider = decision.provider,
                models = decision.fallbackModels.ifEmpty { null },
                sessionId = decision.sessionId
            )
            val wire = Json.encodeToJsonElement(ChatCompletionRequest.serializer(), envelope).jsonObject
            assertEquals(JsonPrimitive(selected), wire["model"])
            assertEquals(JsonPrimitive(sort), wire.getValue("provider").jsonObject["sort"])
            assertEquals(JsonPrimitive(true), wire.getValue("provider").jsonObject["allow_fallbacks"])
            assertFalse("models" in wire)
            assertTrue(requireNotNull(decision.sessionId).matches(Regex("gptmobile-objective-v1-[0-9a-f]{64}")))
            assertEquals(JsonPrimitive(decision.sessionId), wire["session_id"])
        }
        assertNull(original.sort)
        assertNull(original.allowFallbacks)
    }

    @Test fun automaticAffinityChangesWithObjectiveRouteAndRequirementsWithoutCreatingANewPermission() {
        val fast = route(instant)
        val cheap = route(pro)
        assertNotEquals(fast.sessionId, cheap.sessionId)
        assertEquals(fast.sessionId, route(instant).sessionId)
        assertEquals(cheap.sessionId, route(pro).sessionId)
        assertNotEquals(fast.sessionId, route(instant, original.copy(only = listOf("beta"))).sessionId)
        assertNotEquals(fast.sessionId, route(instant, model = "vendor/other").sessionId)
        assertNotEquals(fast.sessionId, route(instant, url = "https://eu.openrouter.ai/api/v1").sessionId)
        assertNotEquals(fast.sessionId, route(instant.copy(requestRole = "intelligence-review", allowTools = false)).sessionId)
        assertNotEquals(fast.sessionId, route(instant.copy(maxOutputTokens = 1024)).sessionId)
        assertEquals(fast.sessionId, route(instant, url = null).sessionId)
        assertEquals(fast.sessionId, route(instant, url = "https://openrouter.ai/api/v1/").sessionId)
        for (suppressed in listOf(null, "")) {
            assertNull(OpenRouterTurnRouting.resolve(original, selected, null, instant, backups, suppressed).sessionId)
            assertNull(OpenRouterTurnRouting.resolve(original, selected, null, pro, backups, suppressed).sessionId)
        }
    }

    @Test fun privateSchemaRequiresCompatibleHostsAndKeepsSelectedModelAndRestrictions() {
        val restricted = original.copy(requireParameters = false, allowFallbacks = false, order = listOf("beta", "alpha"))
        for (role in listOf("intelligence-plan", "intelligence-review")) {
            val request = RequestConstraints(intelligenceEffort = IntelligenceEffort.BALANCED, requestRole = role, allowTools = false, finalResponseSchemaJson = """{"type":"object"}""")
            val decision = route(request, restricted)
            assertEquals(restricted.copy(requireParameters = true), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            assertEquals("opaque", decision.sessionId)
            assertEquals(restricted, route(request.copy(finalResponseSchemaJson = null), restricted).provider)
        }
    }

    @Test fun directRegionalHostsUseTheSameSortWithoutOpeningGlobalModelFallback() {
        for (region in listOf("us", "eu")) {
            val endpoint = "https://$region.openrouter.ai/api/v1/"
            assertEquals("latency", route(instant, url = endpoint).provider.sort)
            assertEquals("price", route(pro, url = endpoint).provider.sort)
            assertTrue(route(RequestConstraints(intelligenceEffort = IntelligenceEffort.FAST), url = endpoint).fallbackModels.isEmpty())
            assertEquals(original, route(pro, url = "https://$region.openrouter.ai.example/api/v1").provider)
        }
    }

    @Test fun mergedProfileCanNarrowTheHostListButCannotRelaxConnectionRestrictions() {
        val (options, overrides) = OpenRouterPolicy.decodeProfile(
            """{"provider":{"only":["beta","other"],"max_price":{"prompt":2},"allow_fallbacks":true,"data_collection":"allow"},"fallback_models":["vendor/different"]}"""
        )
        val inherited = OpenRouterPolicy.resolve(original.copy(allowFallbacks = false), overrides)
        val decision = OpenRouterTurnRouting.resolve(inherited, selected, null, pro, options?.fallbackModels.orEmpty(), "opaque")
        assertEquals(original.copy(only = listOf("beta"), allowFallbacks = false, sort = "price"), decision.provider)
        assertTrue(decision.fallbackModels.isEmpty())
        assertTrue(requireNotNull(decision.sessionId).startsWith("gptmobile-objective-v1-"))
    }

    @Test fun disabledFailoverAndRouteLocksStayInForce() {
        val disabled = original.copy(allowFallbacks = false)
        assertEquals(disabled.copy(sort = "price"), route(pro, disabled).provider)
        assertTrue(route(RequestConstraints(), disabled).fallbackModels.isEmpty())
        assertTrue(route(RequestConstraints(sourceTranslation = true, allowTools = false)).fallbackModels.isEmpty())
        assertTrue(route(RequestConstraints(requireGatewayConversation = true)).fallbackModels.isEmpty())
        val locked = route(instant.copy(lockSelectedRoute = true), original.copy(allowFallbacks = true))
        assertEquals(disabled, locked.provider)
        assertTrue(locked.fallbackModels.isEmpty())
        assertEquals("opaque", locked.sessionId)
    }

    @Test fun intermediateEffortsKeepTheExistingSessionAndModelFallbackPolicy() {
        for (level in listOf(null, IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP)) {
            val decision = route(RequestConstraints(intelligenceEffort = level))
            assertEquals(original, decision.provider)
            assertEquals(backups, decision.fallbackModels)
            assertEquals("opaque", decision.sessionId)
        }
    }

    @Test fun explicitPreferencesTakePrecedenceButCannotSwitchModels() {
        for (policy in listOf(original.copy(order = listOf("beta", "alpha")), original.copy(sort = "throughput"))) {
            val decision = route(pro, policy)
            assertEquals(policy, decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            assertEquals("opaque", decision.sessionId)
        }
    }

    @Test fun privateEndpointsAliasesAndTranslationRetainTheirRoutingRules() {
        for (model in listOf("openrouter/free", "openrouter/auto", "~preset", "vendor/chosen:nitro", "vendor/chosen:floor")) {
            assertEquals(original, route(pro, model = model).provider)
        }
        assertEquals(original, route(pro, url = "https://openrouter.ai.example/v1").provider)
        assertEquals(original, route(pro.copy(sourceTranslation = true, allowTools = false)).provider)
        assertEquals("latency", route(instant, url = null).provider.sort)
    }

    @Test fun voiceUsesLatencyRegardlessOfChatEffortAndSerializesOneModel() {
        for (effort in listOf<IntelligenceEffort?>(null) + IntelligenceEffort.entries) {
            val decision = route(RequestConstraints(intelligenceEffort = effort, voiceLatencyRouting = true))
            assertEquals(original.copy(sort = "latency", allowFallbacks = true), decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
            assertTrue(requireNotNull(decision.sessionId).startsWith("gptmobile-objective-v1-"))
            val wire = Json.encodeToJsonElement(
                ChatCompletionRequest.serializer(),
                ChatCompletionRequest(selected, listOf(ChatMessage(Role.USER)), provider = decision.provider, models = decision.fallbackModels.ifEmpty { null }, sessionId = decision.sessionId)
            ).jsonObject
            assertEquals(JsonPrimitive(selected), wire["model"])
            assertEquals(JsonPrimitive("latency"), wire.getValue("provider").jsonObject["sort"])
            assertFalse("models" in wire)
            assertEquals(JsonPrimitive(decision.sessionId), wire["session_id"])
        }
    }

    @Test fun voiceTranslationKeepsToolsDisabledAndPrefersLatency() {
        val request = RequestConstraints(allowTools = false, sourceTranslation = true, voiceLatencyRouting = true)
        val decision = route(request)
        assertFalse(request.allowTools)
        assertTrue(request.sourceTranslation)
        assertEquals(original.copy(sort = "latency", allowFallbacks = true), decision.provider)
        assertTrue(decision.fallbackModels.isEmpty())
        assertTrue(requireNotNull(decision.sessionId).startsWith("gptmobile-objective-v1-"))
    }

    @Test fun voicePreservesExplicitRestrictionsAndRouteIdentity() {
        val voice = pro.copy(voiceLatencyRouting = true)
        val disabled = original.copy(allowFallbacks = false)
        assertEquals(disabled.copy(sort = "latency"), route(voice, disabled).provider)
        assertEquals(disabled, route(voice.copy(lockSelectedRoute = true), disabled).provider)
        val ordered = original.copy(order = listOf("beta", "alpha"))
        assertEquals(ordered, route(voice, ordered).provider)
        val sorted = original.copy(sort = "price")
        assertEquals(sorted, route(voice, sorted).provider)
        assertEquals(original, route(voice, url = "https://openrouter.ai.example/api/v1").provider)
        for (region in listOf("us", "eu")) {
            assertEquals("latency", route(voice, url = "https://$region.openrouter.ai/api/v1").provider.sort)
        }
        for (model in listOf("openrouter/auto", "openrouter/free", "~preset", "vendor/chosen:nitro", "vendor/chosen:floor")) {
            val decision = route(voice, model = model)
            assertEquals(original, decision.provider)
            assertTrue(decision.fallbackModels.isEmpty())
        }
        assertEquals("latency", route(voice.forRole("synthesis")).provider.sort)
        assertEquals("latency", route(voice.withoutTools()).provider.sort)
        assertEquals("price", route(pro).provider.sort)
    }

    @Test fun researchAndReviewUseSameModelAndBenchmarkSchemaRemainsRequired() {
        for (role in listOf("primary", "intelligence-plan", "intelligence-review", "intelligence-repair", "synthesis")) {
            val decision = route(pro.copy(requestRole = role))
            assertEquals("price", decision.provider.sort)
            assertTrue(decision.fallbackModels.isEmpty())
        }
        val strict = route(pro.copy(finalResponseSchemaJson = """{"type":"object"}""", requestRole = "benchmark"), OpenRouterProviderRouting())
        assertEquals(OpenRouterProviderRouting(sort = "price", allowFallbacks = true, requireParameters = true), strict.provider)
    }
}
