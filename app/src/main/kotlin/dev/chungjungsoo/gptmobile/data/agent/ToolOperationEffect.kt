package dev.chungjungsoo.gptmobile.data.agent

/** Local executor semantics. READ_ONLY does not assert zero billing or authorize a new destination. */
enum class ToolOperationEffect { UNKNOWN, READ_ONLY, VERIFIED_IDEMPOTENT_WRITE, MUTATION }

/** Implemented only by local resolvers/owners; remote declarations and tool names are not authority. */
interface TrustedToolOperation {
    val operationEffect: ToolOperationEffect
}

internal object ToolOperationEffects {
    fun of(tool: AgentTool?): ToolOperationEffect = (tool as? TrustedToolOperation)?.operationEffect
        ?: if ((tool as? ApprovedReadOnlyAgentTool)?.approvedReadOnly == true) ToolOperationEffect.READ_ONLY else ToolOperationEffect.UNKNOWN
}
