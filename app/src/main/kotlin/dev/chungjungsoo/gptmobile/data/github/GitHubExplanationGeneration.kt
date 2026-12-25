package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile

/** Bounded no-tools analysis. Completion must drain through the ledger before its receipt is read. */
internal object GitHubExplanationGeneration {
    data class Result(val raw: String, val completed: Boolean, val lineage: OutputLineage, val observations: List<ProviderEvent>, val failureCode: String? = null)

    suspend fun collect(session: AgentProviderSession, maximumBytes: Int): Result {
        require(maximumBytes > 0)
        var lineage = OutputLineage(OutputOrigin.MODEL_TEXT)
        if (session.handlesToolsInternally) return Result("", false, lineage, emptyList(), "MODEL_OWNS_TOOLS")
        val raw = StringBuilder()
        val observations = mutableListOf<ProviderEvent>()
        var completed = false
        var invalid = false
        var bytes = 0
        var failureCode: String? = null
        fun invocation(id: String?) {
            if (id == null) return
            if (lineage.invocationId != null && lineage.invocationId != id) invalid = true else lineage = lineage.copy(invocationId = id)
        }
        session.streamRound(emptyList(), emptyList()).transformWhile { event ->
            when (event) {
                is ProviderEvent.TextDelta -> {
                    invocation(event.lineage.invocationId)
                    if (completed || event.lineage.origin != OutputOrigin.MODEL_TEXT || event.text.length > maximumBytes - bytes) {
                        invalid = true
                    } else {
                        bytes += event.text.toByteArray(Charsets.UTF_8).size
                        if (bytes > maximumBytes) invalid = true else raw.append(event.text)
                        if (event.lineage.reportedModelId != null) lineage = lineage.copy(reportedModelId = event.lineage.reportedModelId)
                    }
                }
                is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> invalid = true
                is ProviderEvent.Failed -> {
                    invocation(event.invocationId)
                    failureCode = event.errorCode?.takeIf { it.matches(Regex("[A-Z0-9_]{1,100}")) }
                    invalid = true
                }
                is ProviderEvent.Completed -> completed = true
                is ProviderEvent.Usage -> {
                    invocation(event.invocationId)
                    if (event.finishReason in setOf("length", "max_tokens", "tool_calls")) invalid = true
                    emit(event)
                }
                is ProviderEvent.RequestConfigured, is ProviderEvent.LocalMetrics -> emit(event)
                is ProviderEvent.Notice -> event.executionRequest?.let { emit(ProviderEvent.Notice("", executionRequest = it)) }
                is ProviderEvent.GatewayMetadataCaptured -> emit(
                    ProviderEvent.GatewayMetadataCaptured(dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(transportVerified = event.metadata.transportVerified))
                )
                else -> Unit
            }
            // Completed is a value, not cancellation. The enclosing ledger persists
            // generation/accounting in finally after its producer completes normally.
            !invalid
        }.collect { event ->
            if (observations.size >= 128) observations.removeAt(observations.indexOfFirst { it::class == event::class }.coerceAtLeast(0))
            observations += event
        }
        return Result(raw.toString(), completed && !invalid, lineage, observations, failureCode)
    }
}
