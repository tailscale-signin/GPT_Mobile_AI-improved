package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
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
        (tool.operationEffect == ToolOperationEffect.READ_ONLY || tool.realToolName == "calculate_expression" && tool.connectionUid == null)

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
