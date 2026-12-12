package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.agent.ToolBatchOversizeException
import dev.chungjungsoo.gptmobile.data.agent.ToolRoundAdmission
import dev.chungjungsoo.gptmobile.data.agent.ToolStreamGuard
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MessageContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.RedactedThinkingContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.TextContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ThinkingContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolUseContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentBlockType
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentDeltaResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentStartResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentStopResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageDeltaResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageStartResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageStopResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.google.response.GenerateContentResponse
import dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItemAddedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ReasoningSummaryTextDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCompletedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

class OpenAIResponsesEventAssembler(private val schemas: Map<String, JsonObject> = emptyMap()) {
    private var reportedModelId: String? = null
    private var responseId: String? = null
    private var responsePayloadObserved = false
    private val toolGuard = ToolStreamGuard(ProviderToolBatchPolicy.PREFERRED_MAX_CALLS)
    private data class PendingCall(
        val callId: String,
        val name: String,
        val arguments: StringBuilder
    )

    private val pending = mutableMapOf<String, PendingCall>()

    fun accept(event: ResponsesStreamEvent): List<ProviderEvent> = when (event) {
        is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent ->
            listOfNotNull(
                event.metadata?.let { ProviderEvent.GatewayMetadataCaptured(it) },
                event.serializedOutputTokens?.let { ProviderEvent.RequestConfigured(effectiveOutputTokens = it) },
                event.providerResponseTiming?.let {
                    ProviderEvent.Usage(providerResponseTiming = it, reasoningControlReceipt = event.reasoningControlReceipt, phase = ProviderUsagePhase.INITIAL)
                }
            )

        is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCreatedEvent -> {
            reportedModelId = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(event.response.model)
            responseId = event.response.id
            emptyList()
        }
        is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseInProgressEvent -> {
            event.response.model?.let { reportedModelId = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(it) }
            responseId = event.response.id
            emptyList()
        }
        is ReasoningSummaryTextDeltaEvent -> {
            responsePayloadObserved = true
            listOf(ProviderEvent.ThinkingDelta(event.delta))
        }

        is OutputTextDeltaEvent -> {
            responsePayloadObserved = true
            listOf(ProviderEvent.TextDelta(event.delta, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, reportedModelId = reportedModelId)))
        }

        is OutputItemAddedEvent -> {
            responsePayloadObserved = true
            if (event.item.type != "function_call") {
                emptyList()
            } else {
                val callId = event.item.callId
                val name = event.item.name
                if (name.isNullOrBlank()) {
                    listOf(invalidToolFrame("OpenAI returned an incomplete function call.", "MISSING_FUNCTION_NAME"))
                } else if (callId.isNullOrBlank()) {
                    listOf(invalidToolFrame("OpenAI returned an incomplete function call.", "UNFINISHED_STREAM"))
                } else {
                    toolGuard.slot(event.item.id)
                    toolGuard.identifier(callId)
                    toolGuard.identifier(name)
                    toolGuard.append(event.item.arguments.orEmpty())
                    check(event.item.id !in pending) { "Duplicate provider tool item" }
                    pending[event.item.id] = PendingCall(
                        callId = callId,
                        name = name,
                        arguments = StringBuilder(event.item.arguments.orEmpty())
                    )
                    emptyList()
                }
            }
        }

        is FunctionCallArgumentsDeltaEvent -> {
            responsePayloadObserved = true
            toolGuard.append(event.delta)
            pending[event.itemId]?.arguments?.append(event.delta)
            emptyList()
        }

        is FunctionCallArgumentsDoneEvent -> {
            val call = pending.remove(event.itemId)
                ?: return listOf(invalidToolFrame("OpenAI returned arguments for an unknown function call.", "UNFINISHED_STREAM"))
            toolCall(call.callId, call.name, event.arguments, reportedModelId, schemas[call.name])
        }

        is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseIncompleteEvent -> buildList {
            val usage = event.response.usage
            if (usage != null || event.response.reasoningControlReceipt != null) {
                add(
                    ProviderEvent.Usage(
                        usage?.inputTokens,
                        usage?.outputTokens,
                        usage?.totalTokens,
                        reasoningTokens = (usage?.outputTokensDetails?.get("reasoning_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 },
                        reasoningControlReceipt = event.response.reasoningControlReceipt,
                        providerResponseTiming = event.response.providerResponseTiming
                    )
                )
            }
            val reason = (event.response.incompleteDetails?.get("reason") as? JsonPrimitive)?.content
            val details = buildJsonObject {
                put("failed_stage", "response_stream")
                if (reason == "content_filter") {
                    put("retryable", false)
                    put("request_replay_allowed", false)
                }
            }
            when (reason) {
                "max_output_tokens" -> {
                    add(ProviderEvent.Usage(finishReason = "max_tokens"))
                    add(ProviderEvent.Failed("The response reached its output limit. Saved output and tool results are retained for bounded continuation.", errorCode = "OUTPUT_LIMIT", transportComplete = true, failureDetails = details))
                }
                "content_filter" -> add(ProviderEvent.Failed("The provider stopped this response under its content policy. Saved output is retained.", errorCode = "PROVIDER_CONTENT_POLICY", failureDetails = details))
                else -> add(ProviderEvent.Failed("The response was incomplete. Saved output and tool results are retained.", errorCode = "INCOMPLETE_PROVIDER_STREAM", failureDetails = details))
            }
        }

        is ResponseFailedEvent -> buildList {
            val error = event.response.error
            val failure = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(error?.code, error?.message ?: "Response failed", error?.type, responsePayloadObserved = responsePayloadObserved, streamEventType = "response.failed", providerResponseId = event.response.id)
            event.response.usage?.let { add(ProviderEvent.Usage(it.inputTokens, it.outputTokens, it.totalTokens, reasoningTokens = (it.outputTokensDetails?.get("reasoning_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { count -> count >= 0 })) }
            add(ProviderEvent.Failed(failure.message, errorCode = failure.code, failureDetails = failure.failureDetails))
        }

        is ResponseErrorEvent -> buildList {
            val failure = if (event.failureDetails != null || event.providerLimit != null) event else dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(event.code, event.message, responsePayloadObserved = responsePayloadObserved, streamEventType = "error", providerResponseId = responseId)
            event.providerUsage?.let { add(ProviderEvent.Usage(it.inputTokens, it.outputTokens, it.totalTokens, reasoningTokens = (it.outputTokensDetails?.get("reasoning_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { count -> count >= 0 })) }
            add(ProviderEvent.Failed(failure.message, errorCode = failure.code, providerLimit = failure.providerLimit, failureDetails = failure.failureDetails))
        }

        is ResponseCompletedEvent -> buildList {
            val usage = event.response.usage
            // Responses reports an explicit completed event rather than a Chat Completions
            // stop reason. Retain that distinction without inventing token counts or "stop".
            add(
                ProviderEvent.Usage(
                    usage?.inputTokens,
                    usage?.outputTokens,
                    usage?.totalTokens,
                    finishReason = "response.completed",
                    reasoningTokens = (usage?.outputTokensDetails?.get("reasoning_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { count -> count >= 0 },
                    reasoningControlReceipt = event.response.reasoningControlReceipt,
                    providerResponseTiming = event.response.providerResponseTiming
                )
            )
            add(ProviderEvent.Completed)
        }

        else -> emptyList()
    }
}

class AnthropicEventAssembler(private val schemas: Map<String, JsonObject> = emptyMap()) {
    private var reportedModelId: String? = null
    private val toolGuard = ToolStreamGuard(ProviderToolBatchPolicy.PREFERRED_MAX_CALLS)
    private data class PendingCall(
        val callId: String,
        val name: String,
        val arguments: StringBuilder = StringBuilder(),
        val initialObjectObserved: Boolean = false
    )

    private val pending = mutableMapOf<Int, PendingCall>()
    private val pendingText = mutableMapOf<Int, StringBuilder>()
    private val pendingThinking = mutableMapOf<Int, Pair<StringBuilder, StringBuilder>>()
    private val pendingRedactedThinking = mutableMapOf<Int, String>()
    private val completed = sortedMapOf<Int, MessageContent>()

    private var inputTokens: Int? = null
    private var outputTokens: Int? = null
    private var outputLimited = false

    fun accept(event: MessageResponseChunk): List<ProviderEvent> = when (event) {
        is MessageStartResponseChunk -> {
            reportedModelId = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(event.message.model)
            val usage = event.message.usage
            inputTokens = usage.inputTokens + (usage.cacheReadInputTokens ?: 0) + (usage.cacheCreationInputTokens ?: 0)
            listOf(ProviderEvent.Usage(inputTokens, usage.outputTokens, inputTokens!! + usage.outputTokens, phase = ProviderUsagePhase.INITIAL))
        }
        is MessageDeltaResponseChunk -> buildList {
            outputTokens = event.usage.outputTokens
            add(ProviderEvent.Usage(inputTokens, event.usage.outputTokens, inputTokens?.plus(event.usage.outputTokens), phase = ProviderUsagePhase.INTERIM))
            if (event.delta.stopReason == dev.chungjungsoo.gptmobile.data.dto.anthropic.response.StopReason.MAX_TOKENS) {
                outputLimited = true
                add(ProviderEvent.Failed("The response reached its output limit. Saved output and tool results will be used to continue on the next request."))
            }
        }
        is ContentStartResponseChunk -> {
            when (event.contentBlock.type) {
                ContentBlockType.TEXT -> pendingText[event.index] = StringBuilder(event.contentBlock.text.orEmpty())

                ContentBlockType.THINKING -> pendingThinking[event.index] =
                    StringBuilder(event.contentBlock.thinking.orEmpty()) to StringBuilder(event.contentBlock.signature.orEmpty())

                // Anthropic rejects a replayed redacted_thinking block without its encrypted payload.
                ContentBlockType.REDACTED_THINKING ->
                    event.contentBlock.data
                        ?.takeIf(String::isNotBlank)
                        ?.let { pendingRedactedThinking[event.index] = it }

                ContentBlockType.TOOL_USE -> {
                    val callId = event.contentBlock.id
                    val name = event.contentBlock.name
                    if (callId == null || name == null) {
                        return listOf(ProviderEvent.Failed("Anthropic returned an incomplete tool use block."))
                    }
                    event.contentBlock.input?.let {
                        if (dev.chungjungsoo.gptmobile.data.agent.boundedJsonBytes(it, 16 * 1024) > 16 * 1024) throw ToolBatchOversizeException("ARGUMENT_BYTES_LOWER_BOUND", 16 * 1024 + 1, 16 * 1024)
                    }
                    val initialInput = event.contentBlock.input
                        ?.takeIf { it.isNotEmpty() }
                        ?.toString()
                        .orEmpty()
                    toolGuard.slot(event.index.toString())
                    toolGuard.identifier(callId)
                    toolGuard.identifier(name)
                    toolGuard.append(initialInput)
                    check(event.index !in pending && event.index !in completed) { "Duplicate provider tool block" }
                    pending[event.index] = PendingCall(callId, name, StringBuilder(initialInput), event.contentBlock.input != null)
                }

                else -> Unit
            }
            when (event.contentBlock.type) {
                ContentBlockType.TEXT -> event.contentBlock.text?.takeIf(String::isNotEmpty)?.let { listOf(ProviderEvent.TextDelta(it, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, reportedModelId = reportedModelId))) }.orEmpty()
                ContentBlockType.THINKING -> event.contentBlock.thinking?.takeIf(String::isNotEmpty)?.let { listOf(ProviderEvent.ThinkingDelta(it)) }.orEmpty()
                else -> emptyList()
            }
        }

        is ContentDeltaResponseChunk -> when (event.delta.type) {
            ContentBlockType.TEXT, ContentBlockType.DELTA -> event.delta.text?.let {
                pendingText.getOrPut(event.index) { StringBuilder() }.append(it)
                listOf(ProviderEvent.TextDelta(it, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, reportedModelId = reportedModelId)))
            }.orEmpty()

            ContentBlockType.THINKING, ContentBlockType.THINKING_DELTA -> event.delta.thinking?.let {
                pendingThinking.getOrPut(event.index) { StringBuilder() to StringBuilder() }.first.append(it)
                listOf(ProviderEvent.ThinkingDelta(it))
            }.orEmpty()

            ContentBlockType.SIGNATURE, ContentBlockType.SIGNATURE_DELTA -> {
                pendingThinking.getOrPut(event.index) { StringBuilder() to StringBuilder() }.second.append(event.delta.signature.orEmpty())
                emptyList()
            }

            ContentBlockType.INPUT_JSON_DELTA -> {
                toolGuard.append(event.delta.partialJson.orEmpty())
                pending[event.index]?.arguments?.append(event.delta.partialJson.orEmpty())
                emptyList()
            }

            else -> emptyList()
        }

        is ContentStopResponseChunk -> {
            pendingText.remove(event.index)?.let { completed[event.index] = TextContent(it.toString()) }
            pendingThinking.remove(event.index)?.let { (thinking, signature) ->
                completed[event.index] = ThinkingContent(thinking.toString(), signature.toString())
            }
            pendingRedactedThinking.remove(event.index)?.let { data ->
                completed[event.index] = RedactedThinkingContent(data)
            }
            val call = pending.remove(event.index) ?: return emptyList()
            val events = toolCall(call.callId, call.name, call.arguments.toString().ifEmpty { if (call.initialObjectObserved) "{}" else "" }, reportedModelId, schemas[call.name])
            if (events.singleOrNull() is ProviderEvent.ToolCall) {
                completed[event.index] = ToolUseContent(
                    call.callId,
                    call.name,
                    Json.parseToJsonElement(call.arguments.toString().ifBlank { "{}" }) as JsonObject
                )
            }
            events
        }

        is ErrorResponseChunk -> listOf(ProviderEvent.Failed(event.error.message, errorCode = event.error.code, failureDetails = event.error.failureDetails))

        MessageStopResponseChunk -> buildList {
            outputTokens?.let { add(ProviderEvent.Usage(inputTokens, it, inputTokens?.plus(it), phase = ProviderUsagePhase.FINAL)) }
            if (outputLimited) add(ProviderEvent.Failed("The response reached its output limit. Saved output and tool results will be used to continue on the next request.", transportComplete = true)) else add(ProviderEvent.Completed)
        }

        else -> emptyList()
    }

    fun replayContent(): List<MessageContent> = completed.values.toList()
}

object GeminiEventMapper {
    fun accept(response: GenerateContentResponse, schemas: Map<String, JsonObject> = emptyMap()): List<ProviderEvent> {
        response.error?.let { return listOf(ProviderEvent.Failed(it.message, errorCode = it.code?.toString(), failureDetails = it.failureDetails)) }
        val events = mutableListOf<ProviderEvent>()
        response.usageMetadata?.let { usage ->
            val output = if (usage.candidateTokens != null || usage.thoughtTokens != null) (usage.candidateTokens ?: 0) + (usage.thoughtTokens ?: 0) else null
            events += ProviderEvent.Usage(usage.promptTokens, output, usage.totalTokens, reasoningTokens = usage.thoughtTokens?.takeIf { it >= 0 }, phase = if (response.candidates.orEmpty().any { it.finishReason != null }) ProviderUsagePhase.FINAL else ProviderUsagePhase.INTERIM)
        }
        val admission = ToolRoundAdmission()
        response.candidates.orEmpty().asSequence().flatMap { it.content?.parts.orEmpty().asSequence() }.forEach { part ->
            part.text?.let { text ->
                events += if (part.thought == true) ProviderEvent.ThinkingDelta(text) else ProviderEvent.TextDelta(text, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, reportedModelId = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(response.modelVersion)))
            }
            part.functionCall?.let { call ->
                val event = ProviderEvent.ToolCall(call.id ?: java.util.UUID.randomUUID().toString(), call.name, call.args, reportedModelId = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(response.modelVersion))
                if (!admission.admit(event)) throw requireNotNull(admission.rejection)
                events += dev.chungjungsoo.gptmobile.data.agent.ProviderWireEvidence.capture(event, schemas[call.name])
            }
        }
        response.candidates.orEmpty().mapNotNull { it.finishReason }.firstOrNull()?.let { events += ProviderEvent.Usage(finishReason = it) }
        if (response.candidates.orEmpty().any { it.finishReason == "MAX_TOKENS" }) {
            events += ProviderEvent.Failed("The response reached its output limit. Saved output and tool results will be used to continue on the next request.", transportComplete = true)
        }
        return events
    }
}
