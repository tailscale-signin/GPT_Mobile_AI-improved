package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
sealed interface ProviderEvent {
    data class Failed(val message: String, val errorCode: String? = null, val transportComplete: Boolean = false, val providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null, val taskOutcome: String? = null, val failureDetails: JsonObject? = null, val invocationId: String? = null) : ProviderEvent
    data class TextDelta(val text: String, val lineage: OutputLineage = OutputLineage()) : ProviderEvent
    data class CombinedAnswer(val text: String) : ProviderEvent
    data class ToolCall(val callId: String) : ProviderEvent
    data class ToolResult(val call: ToolCall, val result: AgentToolResult) : ProviderEvent
    data object Completed : ProviderEvent
    data object Usage : ProviderEvent
}
class AgentToolDefinition
class AgentToolExchange
class AgentToolResult
interface AgentProviderSession {
    fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent>
    fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent>
}
sealed interface AgentRunEvent {
    data class Provider(val event: ProviderEvent) : AgentRunEvent
    data class ToolResultsRestored(val count: Int) : AgentRunEvent
    data object ToolStarted : AgentRunEvent
    data class ToolFinished(val call: ProviderEvent.ToolCall, val result: AgentToolResult) : AgentRunEvent
}
fun memoryDeferred(error: Throwable): Exception? = null
class SavedEvidenceAccessDenied : RuntimeException()
class ProviderRecoveryFailure : RuntimeException() {
    companion object {
        val CODES = emptySet<String>()
    }
}
object ToolFailureMetadata {
    val authorityStopCodes = setOf("DISPATCH_POLICY_CHANGED")
}
object ToolResultEnvelope {
    val unknownOutcomeCodes = setOf("RECONCILIATION_REQUIRED")
    fun isAuthorizationRejection(code: String?) = code in setOf("AUTH_REQUIRED", "FORBIDDEN")
}
object GatewayOutcomeRecovery {
    const val ERROR_CODE = "GATEWAY_OUTCOME_UNKNOWN"
    fun requiresReconciliation(message: String, errorCode: String?) = errorCode == ERROR_CODE
}
class ProfileFailureRecord(val category: String) {
    companion object {
        fun fromProvider(message: String, errorCode: String?, details: JsonObject?) = ProfileFailureRecord("UNKNOWN")
    }
}
