package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** Tool execution and retained task waits occur outside the actual provider round's lease. */
internal fun AgentProviderSession.withRemoteInferenceAdmission(
    endpointKey: String,
    queueTimeoutMillis: Long? = null,
    opportunistic: Boolean = false
): AgentProviderSession {
    val delegate = this
    return object : AgentProviderSession by delegate {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> =
            InferenceAdmission.remoteFlow(flow { emitAll(delegate.streamRound(tools, exchanges)) }, endpointKey, queueTimeoutMillis, opportunistic)
    }
}
