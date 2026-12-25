package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ApprovedReadOnlyAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence
import dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects
import dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics
import dev.chungjungsoo.gptmobile.data.agent.ToolReplaySafety
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Measures each call independently, including local-runtime and shared-result delivery. */
class MeasuredAgentTool(
    private val delegate: AgentTool,
    private val nanoTime: () -> Long = System::nanoTime,
    private val onMeasured: (AgentToolResult) -> Unit = {},
    override val approvedReadOnly: Boolean = ToolOperationEffects.of(delegate) == ToolOperationEffect.READ_ONLY,
    // Legacy approval cannot promote an explicit modern unknown/write effect.
    // Revocation blocks inherited read permission; resolvers may still supply
    // a separate effect when sharing/legacy approval is disabled.
    override val operationEffect: ToolOperationEffect = if (delegate is TrustedToolOperation && delegate.operationEffect != ToolOperationEffect.READ_ONLY) {
        delegate.operationEffect
    } else if (approvedReadOnly) {
        ToolOperationEffect.READ_ONLY
    } else {
        ToolOperationEffect.UNKNOWN
    }
) : AgentTool,
    OwnedAgentTool,
    ApprovedReadOnlyAgentTool,
    TrustedToolOperation {
    init {
        dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport.inherit(this, delegate)
    }

    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = MeasuredAgentTool(delegate.withChildBudget(bind), nanoTime, onMeasured, approvedReadOnly, operationEffect)
    override val definition = delegate.definition
    override val searchValidationOwner get() = delegate.searchValidationOwner
    override val hasIndependentSourceAllowance get() = delegate.hasIndependentSourceAllowance
    override val ordinaryResultAllowanceSpent get() = delegate.ordinaryResultAllowanceSpent
    override val managesExecutionBudget = delegate.managesExecutionBudget
    override val coordinatesChildWork = delegate.coordinatesChildWork
    override val executionOwner: AgentToolExecutionOwner =
        (delegate as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence]?.dispatched()
        val replaySafe = ToolReplaySafety.isReplayableRead(definition.name, arguments, this)
        val started = nanoTime()
        val result = try {
            delegate.execute(callId, arguments)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            if (error is dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected && ToolFailureMetadata.authorityCode(error) == null) {
                AgentToolResult(callId, ToolResultContent.Text(error.message.orEmpty()), isError = true, errorCode = error.code, dispatched = false)
            } else {
                // The delegate was invoked. An authority change cannot establish
                // that a mutation had no effect, even when carried by a refusal type.
                val cause = ToolFailureMetadata.authorityCode(error) ?: ToolFailureMetadata.classify(error)
                val failure = AgentToolResult(callId, ToolResultContent.Text(error.message ?: "Tool execution failed."), isError = true, errorCode = if (replaySafe) cause else "DISPATCH_OUTCOME_UNKNOWN")
                ToolFailureMetadata.receipt(
                    ToolExceptionEvidence.attach(ToolFailureMetadata.withAuthorityFailure(failure, error, "tool_execution") ?: failure, error, "tool_execution"),
                    definition.name,
                    diagnosticCode = cause,
                    replaySafe = replaySafe
                )
            }
        }
        // Record the locally bound read effect before generic error metadata
        // assigns reconciliation to a missing transport response.
        val effect = ToolReplaySafety.observedEffect(definition.name, arguments, operationEffect)
        val measuredResult = if (effect == ToolOperationEffect.READ_ONLY &&
            result.callId == callId &&
            result.isError &&
            ObservedExecutionOutcome.isReadTransportCode(result.errorCode) &&
            result.executionReceipt?.containsKey(ObservedExecutionOutcome.FIELD) != true
        ) {
            ObservedExecutionOutcome.attach(result, effect, executionOwner.name)
        } else {
            result
        }
        val observed = ObservedExecutionOutcome.attach(ToolFailureMetadata.receipt(measuredResult, definition.name, replaySafe = replaySafe), effect, executionOwner.name)
        val normalized = if (observed.isError) {
            val selected = ObservedExecutionOutcome.tool(observed, effect, executionOwner.name).recovery
            val legacy = if (!approvedReadOnly && effect == ToolOperationEffect.READ_ONLY && selected == ObservedExecutionOutcome.Recovery.RETRY_READ_ELIGIBLE) ObservedExecutionOutcome.Recovery.BLOCKED else selected
            val digest = dev.chungjungsoo.gptmobile.data.diagnostics.captureIssueReport { dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("call", callId) }
            if (digest == null) observed else observed.copy(executionReceipt = JsonObject(observed.executionReceipt.orEmpty() + ("recovery_policy_shadow" to dev.chungjungsoo.gptmobile.data.agent.PolicyShadowObservation.recovery(digest, selected, legacy))))
        } else {
            observed
        }
        val measured = normalized.copy(
            measurement = ToolPayloadMetrics.measure(
                arguments = arguments.toString(),
                content = normalized.content,
                durationMs = ((nanoTime() - started) / 1_000_000).coerceAtLeast(0),
                shared = normalized.sharedResult
            )
        )
        // Observational telemetry must never make an otherwise successful tool fail.
        runCatching { onMeasured(measured) }
        return measured
    }
}
