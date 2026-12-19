package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** A settings update is not a new round. Observe the collected session boundary instead. */
internal fun AgentProviderSession.withRoundStartObservation(onStart: () -> Unit): AgentProviderSession {
    val delegate = this
    return object : AgentProviderSession by delegate {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            onStart()
            emitAll(delegate.streamRound(tools, exchanges))
        }
    }
}
