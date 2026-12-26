package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryRequest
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

/** Session-only projection. Server form values, tool arguments and callbacks never enter history. */
internal data class RunQuestion(
    val key: String,
    val runId: String,
    val question: String,
    val options: List<String>,
    val answer: String? = null
)

internal fun McpInputRequest.previewQuestion() = RunQuestion(
    "form:$id",
    runId.orEmpty(),
    message.ifBlank { "Input requested by $server" },
    listOf("Submit", "Decline")
)

internal fun ToolApproval.previewQuestion() = RunQuestion(
    "tool:$id",
    runId,
    "Allow $connection to run $tool?",
    listOf("Allow once", "Denied")
)

internal fun DelegationRecoveryRequest.previewQuestion() = RunQuestion(
    "agent:$id",
    runId,
    "$failedProfileName could not continue. Which agent should finish?",
    options.map { it.profileName } + "Use main profile"
)

internal fun runQuestions(
    chatId: Int,
    runs: Map<String, AgentRun>,
    pending: ChatPendingInteractions,
    recoveries: List<DelegationRecoveryRequest>,
    answers: List<RunQuestion>
): Map<Int, List<RunQuestion>> = (
    pending.inputRequests.map { it.previewQuestion() } + pending.approvals.map { it.previewQuestion() } +
        recoveries.filter { it.chatId == chatId }.map { it.previewQuestion() } + answers
    ).associateBy { it.runId to it.key }.values
    .filter { runs[it.runId]?.chatId == chatId }
    .groupBy { runs.getValue(it.runId).userMessageId }
