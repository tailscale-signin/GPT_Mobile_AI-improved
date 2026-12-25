package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.GitHubReplayRecovery
import dev.chungjungsoo.gptmobile.data.agent.SavedPageReading
import dev.chungjungsoo.gptmobile.data.agent.SavedViewRecoveryBatch
import dev.chungjungsoo.gptmobile.data.agent.ToolExchangeCompactor
import dev.chungjungsoo.gptmobile.data.agent.ToolReplayEnvelopeBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultDeliveryProof
import dev.chungjungsoo.gptmobile.data.agent.provider.modelCompatibleGitHubToolSchema
import dev.chungjungsoo.gptmobile.data.agent.provider.toChatMessages
import dev.chungjungsoo.gptmobile.data.agent.provider.toolRoundSystemPrompt
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.ContextBudgetService
import dev.chungjungsoo.gptmobile.data.context.ReplayAllowance
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.context.ToolResultReservation
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatFunctionTool
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import kotlinx.serialization.json.JsonPrimitive

/** Plan a fresh execution turn against the actual stage instructions, schemas, output and wire safety margin. */
internal class GitHubContinuationBudget(
    private val capacity: Int,
    private val output: Int,
    private val system: String,
    private val tools: List<AgentToolDefinition>,
    private val replay: Int,
    private val gatewayModel: String? = null,
    private val pendingReplayTokens: Int = 0,
    private val nextToolResultReserveTokens: Int = 0,
    private val projectedReviewTokens: Int? = null
) {
    // Measure the Gateway message/tool framing and escaped contract once. The provider still admits the final payload.
    private val fixedInput = if (gatewayModel == null) {
        ContextBudgetService.breakdown(emptyList(), system, tools).total.toLong() + 16
    } else {
        val functions = tools.map { tool ->
            val schema = if (GitHubOperationTool.operationName(tool.name) != null) modelCompatibleGitHubToolSchema(tool.inputSchema) else tool.inputSchema
            ChatFunctionTool(tool.name, tool.description, schema)
        }.takeIf { it.isNotEmpty() }
        val request = ChatCompletionRequest(
            model = gatewayModel,
            messages = listOf(ChatMessage(Role.SYSTEM, listOf(TextContent(system))), ChatMessage(Role.USER, listOf(TextContent("")))),
            tools = functions,
            toolChoice = functions?.let { "auto" },
            maxTokens = output
        )
        TextTokenEstimate.estimate(NetworkClient.openAIJson.encodeToString(request)).toLong()
    }

    // A tool call is useful only if its result and a final explanation can also
    // fit. A nominal replay ceiling of zero/small legacy value cannot waive that
    // obligation. These are per-turn context reserves, not extra charged tokens.
    private val finalOutput = if (tools.isEmpty()) output else maxOf(output, ReplayAllowance.MINIMUM_GITHUB_FINAL_REPLY)

    // The runner has already projected the review exchanges. Charge the *whole* projection as
    // current input and reserve one future result only when we actually offer another tool.
    private val nextResult = if (projectedReviewTokens == null || tools.isEmpty()) 0 else maxOf(nextToolResultReserveTokens, ToolResultReservation.MINIMUM_TOKENS)
    private val textAndReplay = RequestAdmission.maximumEstimatedPrompt(capacity.toLong() - finalOutput - nextResult) - fixedInput - (projectedReviewTokens ?: 0)
    private val minimumReplay = maxOf(pendingReplayTokens, if (tools.isEmpty() || projectedReviewTokens != null) 0 else ReplayAllowance.MINIMUM_GITHUB_CYCLE_REPLAY)
    private val plannedReplay = maxOf(replay, minimumReplay)

    /** Use the actual round catalog and escaped call/result messages, not the original catalog
     * and a compact preview of only the last result. The final provider admission remains authoritative.
     */
    fun forReviewWave(offered: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): GitHubContinuationBudget {
        val instructions = SavedPageReading.systemPrompt(toolRoundSystemPrompt(system, offered.isNotEmpty()), exchanges).orEmpty()
        val projected = TextTokenEstimate.estimate(NetworkClient.openAIJson.encodeToString(exchanges.flatMap { it.toChatMessages() }))
        // Generic providers still add model, routing, reasoning and message framing fields.
        val framing = 256
        return GitHubContinuationBudget(
            capacity,
            output,
            if (gatewayModel == null) JsonPrimitive(instructions).toString() else instructions,
            offered,
            0,
            gatewayModel,
            nextToolResultReserveTokens = nextToolResultReserveTokens,
            projectedReviewTokens = projected + framing
        )
    }

    /** Preserve the exact pending protocol; compact only its ordinary result previews. */
    fun withPendingExchanges(exchanges: List<AgentToolExchange>): GitHubContinuationBudget {
        if (exchanges.isEmpty()) return this
        val ids = ToolReplayEnvelopeBudget.pendingCallIds(exchanges)
        // Opaque IDs can recur in old completed batches. Only the latest native
        // handoff owns this protocol; history cannot enlarge or impersonate it.
        val start = exchanges.indexOfLast { !SavedViewRecoveryBatch.isComplete(it) }.takeIf { it >= 0 } ?: exchanges.lastIndex
        val pending = exchanges.drop(start).mapNotNull { exchange ->
            val calls = exchange.calls.filter { it.callId in ids }
            if (calls.isEmpty()) null else AgentToolExchange(calls, exchange.results.filter { it.callId in ids })
        }
        val calls = pending.flatMap { it.calls }.associateBy { it.callId }
        val pages = pending.flatMap { it.results }.filter { result ->
            calls[result.callId]?.let { GitHubReplayRecovery.checkpointPage(it, result) } != null
        }.associate { it.callId to ToolResultDeliveryProof.digest(it.content) }
        val projected = ToolExchangeCompactor.compact(pending, 262_144, 512, requiredSavedPageDigests = pages)
        val measured = SavedPageReading.projectionTokens(projected, ToolExchangeCompactor.RenderCache())
        return GitHubContinuationBudget(capacity, output, system, tools, replay, gatewayModel, maxOf(pendingReplayTokens, measured), nextToolResultReserveTokens)
    }

    fun textTokens(text: String) = TextTokenEstimate.estimate(JsonPrimitive(text).toString())

    fun fits(text: String) = textTokens(text) <= textAndReplay - minimumReplay

    fun fitsWithPlannedReplay(text: String) = textTokens(text) <= textAndReplay - plannedReplay

    /** The last turn's replay ceiling is a maximum. Share newly available space between saved rows and new tool evidence. */
    fun projectionTextLimit(required: String): Long {
        requireFits(required)
        val remaining = textAndReplay - textTokens(required)
        val reserved = minOf(plannedReplay.toLong(), maxOf(minimumReplay.toLong(), remaining / 2))
        return textAndReplay - reserved
    }

    fun requireFits(text: String) {
        if (fits(text)) return
        val prompt = fixedInput + textTokens(text) + (projectedReviewTokens ?: 0)
        throw RequestCapacityException(
            "CONTEXT_CAPACITY_EXCEEDED",
            "The accepted GitHub task, pending tool protocol and final-answer reserve exceed the remaining continuation context. Saved receipts are retained.",
            prompt,
            RequestAdmission.estimateSafety(prompt + minimumReplay),
            finalOutput.toLong(),
            capacity.toLong(),
            TokenMeasurementKind.UTF8_ESTIMATE,
            planningToolResultReserveTokens = minimumReplay + nextResult
        )
    }
}
