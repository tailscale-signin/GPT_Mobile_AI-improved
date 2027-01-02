package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringStrategy
import dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskComplexity
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoning
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterGitHubEffortTest {
    private val model = "fixture/six-levels"
    private val choices = listOf("minimal", "low", "medium", "high", "xhigh", "max")
    private val limits = OpenRouterCatalogLimits.Limits(1_050_000, 16_384, reasoningControlAdvertised = true, reasoningEfforts = choices.toSet())

    private fun task(level: IntelligenceEffort, complexity: GitHubTaskComplexity): RequestConstraints {
        val effective = GitHubIntelligenceLevel.INTELLIGENT.forEffort(level, complexity)
        val plan = GitHubEngineeringStrategy(effective, complexity, level)
        return RequestConstraints(
            intelligenceEffort = level,
            gitHubIntelligenceLevel = plan.level,
            gitHubEffort = plan.effort,
            maximizeReasoning = plan.effort in setOf(GitHubReasoningEffort.HIGH, GitHubReasoningEffort.MAXIMUM),
            allowTools = true,
            lockSelectedRoute = true,
            nextToolResultReserveTokens = 640,
            maxOutputTokens = 8192
        )
    }

    @Test fun toolAndAnswerRoundsUseAllSixSupportedValuesAndKeepTheEditingFloor() {
        val profile = """{"provider":{"sort":"throughput","allow_fallbacks":false}}"""
        val policy = OpenRouterProviderRouting(sort = "throughput", allowFallbacks = false, zdr = true, dataCollection = "deny")
        val capability = OpenRouterReasoningCapabilities(supportedEfforts = choices, mandatory = true)
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("tools", "reasoning"), reasoning = capability)))
        val edits = listOf("high", "high", "high", "high", "xhigh", "max", "high")
        for ((index, level) in IntelligenceEffort.entries.withIndex()) {
            for (complexity in GitHubTaskComplexity.entries) {
                val task = task(level, complexity).forRole("primary")
                for (request in listOf(task, task.withoutTools())) {
                    val route = OpenRouterTurnRouting.resolve(policy, model, null, request, listOf("another/model"), null)
                    assertEquals(policy, route.provider)
                    assertTrue(route.fallbackModels.isEmpty())
                    val advertised = route.reasoningLimits(null, model, profile)
                    val chosen = requireNotNull(OpenRouterTurnReasoning.request(true, request, advertised, false))
                    val wire = Json.encodeToJsonElement(OpenRouterReasoning.serializer(), chosen).jsonObject
                    val expected = if (complexity == GitHubTaskComplexity.ENGINEERING) edits[index] else choices[if (level == IntelligenceEffort.MEDIUM) 2 else index]
                    assertEquals("$level / $complexity", JsonPrimitive(expected), wire["effort"])
                    assertFalse("max_tokens" in wire)
                    assertEquals(if (request.allowTools) 640 else 0, request.nextToolResultReserveTokens)
                }
            }
        }
    }

    @Test fun unsupportedWireValuesNeverEscalateOrOverrideExplicitOff() {
        for (level in IntelligenceEffort.entries) {
            val request = task(level, GitHubTaskComplexity.INVESTIGATION)
            assertNull(OpenRouterTurnReasoning.request(true, request, null, false))
            assertNull(OpenRouterTurnReasoning.request(true, request, limits.copy(reasoningControlAdvertised = false), false))
            assertNull(OpenRouterTurnReasoning.request(true, request, limits, true))
            assertNull(OpenRouterTurnReasoning.request(true, request, limits.copy(reasoningEfforts = emptySet()), false))
            assertEquals(false, OpenRouterTurnReasoning.request(true, request.copy(reasoningModeOverride = ReasoningMode.OFF), limits, false)?.enabled)
            val high = OpenRouterTurnReasoning.request(true, request, limits.copy(reasoningEfforts = setOf("high")), false)
            assertEquals(if (level == IntelligenceEffort.DEEP || level.isProOrUltra) "high" else null, high?.effort)
        }
    }

    @Test fun repairAndMechanicalReadsRecheckCapabilitiesThenRestoreTheOriginalEffort() {
        for (level in IntelligenceEffort.entries) {
            val request = task(level, GitHubTaskComplexity.ENGINEERING)
            val claims = request.withoutTools().forRole("github-claim-extraction")
            assertEquals("minimal", OpenRouterTurnReasoning.request(true, claims, limits, false, visibleOutput = true)?.effort)
            assertEquals("low", OpenRouterTurnReasoning.request(true, request, limits, false, mechanical = true)?.effort)
            val changed = limits.copy(reasoningEfforts = setOf("high"))
            assertNull(OpenRouterTurnReasoning.request(true, claims, changed, false, visibleOutput = true, visibleOutputEffort = "low"))
            assertNull(OpenRouterTurnReasoning.request(true, request, changed, false, mechanical = true))
            val continuation = request.forRole("github-execution-continuation")
            val expected = when (level) {
                IntelligenceEffort.PRO -> "xhigh"
                IntelligenceEffort.ULTRA -> "max"
                else -> "high"
            }
            // AUTO reserves visible output at the 8K continuation boundary.
            assertEquals("medium", OpenRouterTurnReasoning.request(true, continuation, limits, false)?.effort)
            val larger = continuation.copy(maxOutputTokens = 8193)
            assertEquals(expected, OpenRouterTurnReasoning.request(true, larger, limits, false)?.effort)
            assertEquals("medium", OpenRouterTurnReasoning.request(true, larger, limits.copy(output = 8192), false)?.effort)
            assertEquals(expected, OpenRouterTurnReasoning.request(true, request.forRole("primary"), limits, false)?.effort)
            assertEquals(request.nextToolResultReserveTokens, continuation.nextToolResultReserveTokens)
        }
    }

    @Test fun omitOnlyAnUnadvertisedParallelHintForTheCurrentExactModel() {
        val tools = OpenRouterModelItem(model, supportedParameters = listOf("tools", "tool_choice"))
        val supported = tools.copy(id = "fixture/parallel", supportedParameters = listOf("tools", "parallel_tool_calls"))
        val alias = tools.copy(id = "~fixture/latest")
        val unknown = tools.copy(id = "fixture/unknown", supportedParameters = null)
        OpenRouterCatalogLimits.remember(listOf(tools, supported, alias, unknown))
        val route = OpenRouterTurnRouting(OpenRouterProviderRouting(allowFallbacks = false), emptyList(), null)
        fun control(id: String, current: OpenRouterTurnRouting = route, endpoint: String? = null): Boolean? =
            ProviderToolBatchPolicy.parallelToolCalls(ClientType.OPENROUTER, true, current.reasoningLimits(endpoint, id, null)?.parallelToolCallsSupported)
        assertNull(control(model))
        assertEquals(false, control(supported.id))
        assertEquals(false, control(unknown.id))
        assertEquals(false, control(alias.id))
        assertEquals(false, control(model, endpoint = "https://proxy.invalid/v1"))
        assertEquals(false, control(model, route.copy(fallbackModels = listOf(supported.id))))
        assertEquals(false, control(model, route.copy(provider = route.provider.copy(only = listOf("pinned")))))
        assertNull(ProviderToolBatchPolicy.parallelToolCalls(ClientType.OPENROUTER, false, true))
        assertEquals(false, ProviderToolBatchPolicy.parallelToolCalls(ClientType.OPENAI, true, false))
        OpenRouterCatalogLimits.remember(listOf(tools), monotonicMillis = System.nanoTime() / 1_000_000 - OpenRouterCatalogLimits.MAX_AGE_MILLIS - 1)
        assertEquals(false, control(model))
    }

    @Test fun booleanOnlyRouteUsesARealSwitchAndRespectsQuickHelpers() {
        val binary = limits.copy(reasoningEfforts = emptySet(), reasoningObjectAdvertised = true)
        val quick = task(IntelligenceEffort.FAST, GitHubTaskComplexity.LOOKUP)
        assertNull(OpenRouterTurnReasoning.request(true, quick, binary, false))
        assertEquals(true, OpenRouterTurnReasoning.request(true, quick.copy(reasoningModeOverride = ReasoningMode.ON), binary, false)?.enabled)
        val heavy = task(IntelligenceEffort.PRO, GitHubTaskComplexity.ENGINEERING)
        assertEquals(OpenRouterReasoning(enabled = true), OpenRouterTurnReasoning.request(true, heavy, binary, false))
        assertNull(OpenRouterTurnReasoning.request(true, heavy.forRole("github-claim-extraction"), binary, false))
    }
}
