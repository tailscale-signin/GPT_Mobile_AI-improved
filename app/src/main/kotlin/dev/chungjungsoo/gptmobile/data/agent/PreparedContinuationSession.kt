package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The planner and the wire share the same schemas and exact verified pending tool batch. */
internal class PreparedContinuationSession(
    private val delegate: AgentProviderSession,
    plannedTools: List<AgentToolDefinition>,
    protocolExchanges: List<AgentToolExchange>
) : AgentProviderSession by delegate {
    private val prepared = PreparedTurn.freeze(plannedTools, protocolExchanges)

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
        check(exchanges.isEmpty() || prepared.exchanges.isEmpty() || exchanges == prepared.exchanges) {
            "CLIENT_TOOL_RESULT_IDENTITY_MISMATCH: A prepared continuation cannot replace its verified pending batch."
        }
        val turn = if (prepared.exchanges.isEmpty() && exchanges.isNotEmpty()) PreparedTurn.freeze(prepared.tools, exchanges) else prepared
        return turn.stream(delegate).map { event ->
            if (event is ProviderEvent.RequestConfigured) event.copy(advertisedToolCount = turn.plan.advertisedTools) else event
        }
    }
}
