package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.withRunContext
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager
import dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity

/**
 * The one step between a resolved tool and its execution. Every connected tool needs an approval
 * decision, whichever model asked. A tool without a connection runs inside the app.
 */
internal class ToolAuthorizer(private val approvals: ToolApprovalManager) {
    fun bind(
        budget: ToolExecutionBudget,
        resolved: ResolvedAgentTool,
        runId: String,
        identity: ToolIdentity,
        approvalCallId: (String) -> String = { it }
    ): AgentTool = budget.bind(
        resolved.tool.withRunContext(runId),
        onFinished = { callId, success -> approvals.finish(runId, approvalCallId(callId), success) },
        statisticsIdentity = identity
    ) authorize@{ callId, arguments ->
        val executionAllowed = resolved.executionAdmission(arguments)
        if (!executionAllowed()) return@authorize false
        val connectionUid = resolved.connectionUid ?: return@authorize true
        approvals.authorizeOrThrow(
            connectionUid,
            runId,
            approvalCallId(callId),
            resolved.realToolName,
            arguments,
            resolved.tool.definition.inputSchema,
            nativeGitHub = resolved.nativeGitHub,
            executionAllowed = executionAllowed
        )
    }
}
