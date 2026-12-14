package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The exact round projection follows child dispatches without becoming a new authorization grant. */
internal class ToolContractRound(
    definitions: List<AgentToolDefinition>,
    val restored: Boolean = false
) : AbstractCoroutineContextElement(Key) {
    private val advertised = definitions.associateBy { it.name }
    fun definition(name: String): AgentToolDefinition? = advertised[name].takeUnless { restored }
    companion object Key : CoroutineContext.Key<ToolContractRound>
}

internal class ToolContractInvocation(private val callId: String, private val name: String, private val wire: JsonObject?) : AbstractCoroutineContextElement(Key) {
    fun evidence(expectedCallId: String, expectedName: String): JsonObject? = wire.takeIf { expectedCallId == callId && expectedName == name }
    companion object Key : CoroutineContext.Key<ToolContractInvocation>
}

/** Content-free host provenance from selection through normalization, validation and physical dispatch. */
internal class ToolContractIdentity(
    private val callId: String,
    private val selected: AgentToolDefinition,
    private val roundProjection: AgentToolDefinition?,
    private val validated: AgentToolDefinition,
    private val executor: AgentToolDefinition,
    private val submitted: JsonObject,
    private val normalized: JsonObject,
    private val presentation: String,
    private val wire: JsonObject? = null
) {
    private val executorDigest = ToolContractFingerprint.definition(executor)

    fun changed(current: AgentToolDefinition): Boolean = current.name != executor.name ||
        current.contractVersion != executor.contractVersion ||
        ToolContractFingerprint.definition(current) != executorDigest

    fun rejection(): AgentToolResult = attach(
        ToolResultEnvelope.error(callId, "TOOL_CONTRACT_CHANGED", "The selected tool contract changed while the call was waiting. Refresh this source and replan against its current schema; no tool was dispatched."),
        executed = false
    )

    fun attach(result: AgentToolResult, executed: Boolean = result.dispatched): AgentToolResult {
        val identity = buildJsonObject {
            put("schema", "gptmobile.tool-contract-chain.v1")
            put("call_id", callId)
            put("tool_name", executor.name)
            put("contract_version", executor.contractVersion.toString())
            put("selected_contract_sha256", ToolContractFingerprint.definition(selected))
            put("selected_schema_sha256", ToolContractFingerprint.exact(selected.contractSchema))
            put("presentation", presentation)
            roundProjection?.let { put("round_projection_schema_sha256", ToolContractFingerprint.exact(it.inputSchema)) }
            wire?.forEach { (key, value) -> put(key, value) }
            put("validation_schema_sha256", ToolContractFingerprint.exact(validated.inputSchema))
            put("validator_source_sha256", dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST)
            put("executor_contract_sha256", executorDigest)
            put("executor_schema_sha256", ToolContractFingerprint.exact(executor.contractSchema))
            put("submitted_arguments_sha256", ToolContractFingerprint.exact(submitted))
            put("normalized_arguments_sha256", ToolContractFingerprint.exact(normalized))
            put("normalization_applied", submitted != normalized)
            put("dispatched", executed)
            put(
                "outcome",
                when {
                    ToolFailureMetadata.waitingForUserChoice(result, executor.name) -> "WAITING_FOR_USER"
                    result.isError -> "FAILED"
                    else -> "SUCCEEDED"
                }
            )
            put("authority_granted_by_identity", false)
        }
        val receipt = result.executionReceipt.orEmpty()
        val previous = (receipt["tool_contract_chain"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return result.copy(executionReceipt = JsonObject(receipt + ToolFailureMetadata.completionMetadata(result, executor.name) + ("tool_contract_chain" to JsonArray((previous + identity).distinct().takeLast(8)))))
    }

    companion object {
        fun presentation(round: ToolContractRound?, wire: JsonObject?): String = when {
            wire != null && round?.restored == true -> "RESTORED_PROVIDER_WIRE"
            wire != null -> "PROVIDER_WIRE"
            round?.restored == true -> "RESTORED_QUEUE_ORIGINAL_PRESENTATION_UNOBSERVED"
            round != null -> "HOST_AUTOMATION_OR_UNOBSERVED"
            else -> "BOUND_DEFINITION_WIRE_UNOBSERVED"
        }
    }
}
