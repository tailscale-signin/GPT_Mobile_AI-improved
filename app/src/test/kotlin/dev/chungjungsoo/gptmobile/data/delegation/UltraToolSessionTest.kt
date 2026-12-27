package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.repository.delegatedCapabilityIntersection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraToolSessionTest {
    private fun tool(
        uid: String? = null,
        operation: String = "web_search",
        aggregate: Boolean = false,
        owner: AgentToolExecutionOwner = AgentToolExecutionOwner.CLIENT,
        bound: Boolean = true,
        safe: String = "MODERATE",
        modes: Set<String>? = setOf("OFF", "MODERATE")
    ): ResolvedAgentTool {
        val alias = if (uid == null) operation else "${operation}_$uid"
        val tool = object : OwnedAgentTool {
            override val executionOwner = owner
            override val managesExecutionBudget = bound
            override val coordinatesChildWork = aggregate
            override val definition = AgentToolDefinition(
                alias,
                operation,
                buildJsonObject {},
                capabilities = if (operation == "web_search") setOf(AgentToolCapability.WEB_SEARCH) else emptySet(),
                searchSafeSearchPolicy = safe,
                nativeSearchSafeSearchModes = modes.takeUnless { aggregate }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Selection must never dispatch")
        }
        return ResolvedAgentTool(
            tool,
            uid,
            uid?.let { "Engine $it" },
            operation,
            alias,
            shareableReadOnly = !aggregate,
            operationEffect = ToolOperationEffect.READ_ONLY,
            searchPreflight = if (aggregate) null else ({ null })
        )
    }

    private fun policy(rules: WebTurnRules = WebTurnRules(), search: Boolean = true, pages: Boolean = true) =
        AdaptiveWebSearch(IntelligenceEffort.ULTRA, 1, 1, 5, 10_000, searchAllowed = search, pagesAllowed = pages, rules = rules)

    @Test fun researcherGetsOnlyOriginalBoundEnginesApprovedByBothProfiles() {
        val writer = tool(aggregate = true)
        val allowed = tool("a")
        val other = tool("b")
        val search = policy()
        val team = ultraSpecialistTools(listOf(writer, tool(operation = "delegate_to_model")), listOf(allowed, other), search, true)
        assertEquals(listOf(allowed, other), team)
        val role = UltraAgentDispatch("researcher", true)
        assertFalse(ultraToolAllowed(role, writer))
        assertFalse(ultraToolAllowed(UltraAgentDispatch("crawler", true), allowed))
        val helper = listOf(tool("a", bound = false), tool("c", bound = false)).filter { ultraToolAllowed(role, it) }
        assertSame(allowed, delegatedCapabilityIntersection(team, helper).single())
        assertTrue(delegatedCapabilityIntersection(team, listOf(tool("c"))).isEmpty())
        assertEquals(0, search.usedSearches)
        assertEquals(0, search.usedPages)
    }

    @Test fun disabledRestrictedAndSpentTurnsCannotGainWebTools() {
        val engines = listOf(tool("a"))
        val writer = listOf(tool(aggregate = true), tool(operation = "news"), tool(operation = "read_url"))
        val offline = policy(search = false, pages = false)
        assertTrue(ultraSpecialistTools(writer, engines, policy(), false).isEmpty())
        assertTrue(ultraSpecialistTools(writer, engines, null, true).isEmpty())
        assertTrue(ultraSpecialistTools(writer, engines, offline, true).isEmpty())
        val calculator = tool(operation = "calculate_expression")
        assertSame(calculator, ultraSpecialistTools(writer + calculator, engines, offline, true).single())
        assertTrue(ultraSpecialistTools(emptyList(), engines, policy(), true).isEmpty())
        val links = policy(WebTurnRules(allowedLinks = setOf("https://example.org")), search = false)
        assertEquals("read_url", ultraSpecialistTools(writer, engines, links, true).single().realToolName)
        val spent = policy()
        assertTrue(spent.reserveSearch())
        assertTrue(spent.reservePage())
        assertTrue(ultraSpecialistTools(writer, engines, spent, true).isEmpty())
        val expired = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 1, 1, 5, 0)
        assertTrue(ultraSpecialistTools(writer, engines, expired, true).isEmpty())
        val pinned = policy(WebTurnRules(publicQuery = "approved text"), pages = false)
        assertTrue(ultraSpecialistTools(writer, engines, pinned, true).isEmpty())
    }

    @Test fun deniedStaleUnboundAndGatewayEnginesAreNeverExposed() {
        val writer = listOf(tool(aggregate = true))
        val native = tool("a")
        val denied = listOf(
            native.copy(shareableReadOnly = false),
            native.copy(operationEffect = ToolOperationEffect.UNKNOWN),
            native.copy(requiresPrivateServiceConsent = true),
            native.copy(nativeMarketplace = true),
            native.copy(nativeGitHub = true),
            native.copy(dynamicTools = { emptyList() }),
            native.copy(searchPreflight = null),
            native.copy(searchPreflight = { "cooldown" }),
            native.copy(searchPreflight = { "authentication_failed" }),
            tool("b", owner = AgentToolExecutionOwner.GATEWAY),
            tool("c", bound = false),
            tool("d", modes = null),
            tool("e", safe = "OFF")
        )
        assertTrue(ultraSpecialistTools(writer, denied, policy(), true).isEmpty())
        val strict = listOf(tool(aggregate = true, safe = "STRICT"))
        assertTrue(ultraSpecialistTools(strict, listOf(tool("strict", safe = "STRICT")), policy(), true).isEmpty())
        for (name in listOf("A:web_search", "engine a", "WEB_SEARCH")) {
            val rules = WebTurnRules(avoid = listOf(name))
            assertTrue(ultraSpecialistTools(writer, listOf(native), policy(rules), true).isEmpty())
        }
    }

    @Test fun oneReadAndOneReauthorizedAnswerNeverChargeAThirdRound() = runTest {
        val tool = AgentToolDefinition("read_url", "Read", buildJsonObject {})
        val call = ProviderEvent.ToolCall("read", tool.name, buildJsonObject {})
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Read page"), false)
        val history = listOf(AgentToolExchange(listOf(call), listOf(result)))
        for (allowed in listOf(true, false)) {
            val counts = mutableListOf<Int>()
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                    counts += tools.size
                    return flowOf(ProviderEvent.Completed)
                }
            }
            val scope = UltraAgentDispatch("crawler", true)
            var checked = 0
            scope.reserveAnswer = {
                checked++
                allowed
            }
            val child = UltraToolSession(provider, scope)
            assertEquals(ProviderEvent.Completed, child.streamRound(listOf(tool), emptyList()).single())
            val second = child.streamRound(listOf(tool), history).single()
            assertEquals(allowed, second is ProviderEvent.Completed)
            assertTrue(child.streamRound(listOf(tool), history).single() is ProviderEvent.Failed)
            assertEquals(1, checked)
            assertEquals(if (allowed) listOf(1, 0) else listOf(1), counts)
        }
    }
}
