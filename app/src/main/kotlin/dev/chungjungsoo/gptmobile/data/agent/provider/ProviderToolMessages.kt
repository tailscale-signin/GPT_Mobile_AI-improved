package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ModelCredentialProjection
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.providerInvocation
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MessageContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MessageRole
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolResultContent as AnthropicToolResultContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolUseContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.request.InputMessage
import dev.chungjungsoo.gptmobile.data.dto.google.common.Content
import dev.chungjungsoo.gptmobile.data.dto.google.common.FunctionCall
import dev.chungjungsoo.gptmobile.data.dto.google.common.FunctionResponse
import dev.chungjungsoo.gptmobile.data.dto.google.common.Part
import dev.chungjungsoo.gptmobile.data.dto.google.common.Role as GoogleRole
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role as OpenAIRole
import dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent as OpenAITextContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatFunction
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatToolCall
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Provider history replays the original call; normalized execution arguments stay local. */
internal fun AgentToolExchange.toChatMessages(): List<ChatMessage> = listOf(
    ChatMessage(
        role = OpenAIRole.ASSISTANT,
        toolCalls = calls.map { call ->
            call.providerInvocation().let { original -> ChatToolCall(call.callId, ChatFunction(original.name, original.arguments.toString())) }
        }
    )
) + results.map { result ->
    ChatMessage(
        role = OpenAIRole.TOOL,
        content = listOf(OpenAITextContent(result.modelText())),
        toolCallId = result.callId
    )
}

internal fun AgentToolExchange.toAnthropicMessages(assistantContent: List<MessageContent>?): List<InputMessage> = listOf(
    InputMessage(
        MessageRole.ASSISTANT,
        assistantContent ?: calls.map { call -> call.providerInvocation().let { ToolUseContent(call.callId, it.name, it.arguments) } }
    ),
    InputMessage(
        MessageRole.USER,
        results.map { result ->
            AnthropicToolResultContent(result.callId, result.modelText(), result.isError)
        }
    )
)

internal fun AgentToolExchange.toGeminiContents(modelParts: List<Part>?): List<Content> {
    val callsById = calls.associateBy { it.callId }
    val originalCalls = modelParts.orEmpty().mapNotNull { it.functionCall }
    return listOf(
        Content(
            GoogleRole.MODEL,
            modelParts ?: calls.map { call -> call.providerInvocation().let { Part(functionCall = FunctionCall(call.callId, it.name, it.arguments)) } }
        ),
        Content(
            GoogleRole.USER,
            results.mapNotNull { result ->
                val call = callsById[result.callId] ?: return@mapNotNull null
                val providerCallId = if (modelParts == null) result.callId else originalCalls.getOrNull(calls.indexOf(call))?.id
                Part(
                    functionResponse = FunctionResponse(
                        id = providerCallId,
                        name = call.providerInvocation().name,
                        response = result.modelJson()
                    )
                )
            }
        )
    )
}

/** Restored or shared tools have no parent on this Responses session. Carry their results as source data. */
internal fun restoredResponsesEvidence(exchanges: List<AgentToolExchange>): ResponseInputMessage {
    val rows = exchanges.flatMap { exchange ->
        val calls = exchange.calls.associateBy { it.callId }
        exchange.results.map { result ->
            val call = calls.getValue(result.callId)
            buildJsonObject {
                put("call_id", call.callId)
                put("name", call.providerInvocation().name)
                put("is_error", result.isError)
                put("dispatched", result.dispatched)
                put("output", result.modelText())
            }
        }
    }
    val evidence = buildJsonObject { put("historical_tool_results", JsonArray(rows)) }
    return ResponseInputMessage("user", ResponseInputContent.text(evidence.toString()))
}

private fun AgentToolResult.withMetadata(): JsonObject = ModelCredentialProjection.document(
    buildJsonObject {
        put("data", dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(content))
        if (assistMetadata.isNotEmpty()) put("assist", JsonArray(assistMetadata))
        savedPageReading?.let { put("saved_page_reading", it) }
    }
)

internal fun AgentToolResult.modelText(): String = if (assistMetadata.isNotEmpty() || savedPageReading != null) {
    withMetadata().toString()
} else {
    when (val value = content) {
        is ToolResultContent.Text -> ModelCredentialProjection.text(value.text)
        is ToolResultContent.Json -> ModelCredentialProjection.project(value.value).toString()
        is ToolResultContent.ResourceLinks -> value.links.joinToString("\n") { link -> ModelCredentialProjection.text(link.uri) }
    }.ifBlank { if (isError) "Tool failed without error details." else "Tool returned no content." }
}

private fun AgentToolResult.modelJson(): JsonObject = if (assistMetadata.isNotEmpty() || savedPageReading != null) {
    withMetadata()
} else {
    when (val value = content) {
        is ToolResultContent.Json -> ModelCredentialProjection.project(value.value).asResponseObject()

        is ToolResultContent.Text -> buildJsonObject {
            put("result", ModelCredentialProjection.text(value.text))
            if (isError) put("isError", true)
        }

        is ToolResultContent.ResourceLinks -> buildJsonObject {
            put("resources", JsonArray(value.links.map { link -> JsonPrimitive(ModelCredentialProjection.text(link.uri)) }))
            if (isError) put("isError", true)
        }
    }
}

private fun JsonElement.asResponseObject(): JsonObject = this as? JsonObject ?: buildJsonObject { put("result", this@asResponseObject) }
