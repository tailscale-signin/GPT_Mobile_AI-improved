package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** A retained tool continuation may prepare this session without admitting generation. */
internal fun AgentProviderSession.withProviderGenerationAdmission(admit: suspend () -> ProviderEvent.Failed?): AgentProviderSession {
    val delegate = this
    return object : AgentProviderSession by delegate {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            val blocked = admit()
            if (blocked != null) emit(blocked) else emitAll(delegate.streamRound(tools, exchanges))
        }
    }
}
