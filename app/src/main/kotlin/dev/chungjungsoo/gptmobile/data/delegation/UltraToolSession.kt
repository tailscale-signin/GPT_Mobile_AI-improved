package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.selectionId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** An additional narrowing filter. Normal capability intersection, caller budget and approvals apply. */
internal fun ultraToolAllowed(scope: UltraAgentDispatch, tool: ResolvedAgentTool): Boolean =
    scope.permits(tool.realToolName) &&
        tool.shareableReadOnly &&
        !tool.requiresPrivateServiceConsent &&
        !tool.nativeGitHub &&
        !tool.nativeMarketplace &&
        tool.dynamicTools == null &&
        (tool.realToolName != "web_search" || tool.nativeSearchAvailable()) &&
        (tool.operationEffect == ToolOperationEffect.READ_ONLY || tool.realToolName == "calculate_expression" && tool.connectionUid == null)

/** Require the native resolver's metadata on both sides of the helper intersection. */
private fun ResolvedAgentTool.nativeSearchAvailable(): Boolean {
    val preflight = searchPreflight ?: return false
    val definition = tool.definition
    val modes = definition.nativeSearchSafeSearchModes ?: return false
    return (tool as? OwnedAgentTool)?.executionOwner != AgentToolExecutionOwner.GATEWAY &&
        !tool.coordinatesChildWork &&
        AgentToolCapability.WEB_SEARCH in definition.capabilities &&
        (definition.searchSafeSearchPolicy != "STRICT" || "STRICT" in modes) &&
        preflight() == null
}

/**
 * The writer's aggregate can span several connections. Give the specialist only its original,
 * budget-bound native members so the helper's own catalog can intersect each connection separately.
 * The caller still checks live grants at dispatch. Listing candidates never spends an attempt.
 */
internal fun ultraSpecialistTools(
    aggregate: List<ResolvedAgentTool>,
    bounded: List<ResolvedAgentTool>,
    policy: AdaptiveWebSearch?,
    allowReads: Boolean
): List<ResolvedAgentTool> {
    if (!allowReads) return emptyList()
    val researcher = UltraAgentDispatch("researcher", true)
    val crawler = UltraAgentDispatch("crawler", true)
    val calculator = UltraAgentDispatch("tools", true)
    val timeLeft = policy != null && policy.remainingAcquisitionMillis(start = false) > 0
    val discovery = policy != null &&
        timeLeft &&
        policy.searchAllowed &&
        !policy.searchCoolingDown &&
        policy.usedSearches < policy.dispatches &&
        policy.rules.allowedLinks == null &&
        policy.rules.publicQuery == null
    val available = aggregate.filter { candidate ->
        when (candidate.realToolName) {
            "calculate_expression" -> ultraToolAllowed(calculator, candidate)
            "read_url" ->
                policy != null &&
                    timeLeft &&
                    policy.pagesAllowed &&
                    policy.usedPages < policy.pages &&
                    candidate.connectionUid == null &&
                    ultraToolAllowed(crawler, candidate)
            // News has no transport support for message-specific web filters.
            "news" -> discovery && policy?.rules?.custom == false && candidate.connectionUid == null && ultraToolAllowed(researcher, candidate)
            else -> false
        }
    }
    if (policy == null || !discovery) return available
    val writerSearch = aggregate.singleOrNull {
        it.realToolName == "web_search" &&
            it.modelToolName == "web_search" &&
            it.connectionUid == null &&
            it.tool.coordinatesChildWork &&
            (it.tool as? OwnedAgentTool)?.executionOwner != AgentToolExecutionOwner.GATEWAY
    } ?: return available
    val safeSearch = writerSearch.tool.definition.searchSafeSearchPolicy ?: return available
    val engines = bounded.filter { candidate ->
        candidate.realToolName == "web_search" &&
            candidate.tool.managesExecutionBudget &&
            !candidate.tool.ordinaryResultAllowanceSpent &&
            candidate.tool.definition.searchSafeSearchPolicy == safeSearch &&
            policy.rules.avoid.none { name ->
                name.equals(candidate.selectionId(), true) ||
                    name.equals(candidate.connectionName ?: "Built-in search", true) ||
                    name.equals(candidate.realToolName, true)
            } &&
            ultraToolAllowed(researcher, candidate)
    }
    return available + engines
}

/** One read and one separately reserved answer. Repair loops cannot start more generations. */
internal class UltraToolSession(private val child: AgentProviderSession, private val scope: UltraAgentDispatch) : AgentProviderSession by child {
    private val rounds = AtomicInteger()
    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val round = rounds.incrementAndGet()
        when {
            round == 1 && exchanges.isEmpty() -> emitAll(child.streamRound(tools, emptyList()))
            round == 2 && exchanges.singleOrNull()?.results?.size == 1 && scope.reserveAnswer() -> emitAll(child.streamRound(emptyList(), exchanges))
            else -> emit(ProviderEvent.Failed("Specialist allowance exhausted.", errorCode = "ULTRA_ROUND_LIMIT"))
        }
    }
}
