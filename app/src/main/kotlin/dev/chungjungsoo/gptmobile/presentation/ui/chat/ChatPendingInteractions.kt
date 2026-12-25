package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.tool.McpInputRequest
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.permissions.ToolApproval

/** One chat-scoped projection supplies both inline GitHub choices and ordinary chat dialogs. */
internal data class ChatPendingInteractions(
    val approvals: List<ToolApproval>,
    val inputRequests: List<McpInputRequest>
)

internal fun chatPendingInteractions(
    chatId: Int,
    agentRunsById: Map<String, AgentRun>,
    approvals: List<ToolApproval>,
    inputRequests: List<McpInputRequest>
): ChatPendingInteractions = ChatPendingInteractions(
    approvals = approvals.filter { approval -> agentRunsById[approval.runId]?.chatId == chatId },
    inputRequests = inputRequests.filter { request -> request.runId?.let { agentRunsById[it]?.chatId } == chatId }
)
