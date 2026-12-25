package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.dto.openai.response.ContentPartAddedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ContentPartDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItemAddedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItemDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ReasoningSummaryPartAddedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ReasoningSummaryPartDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ReasoningSummaryTextDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ReasoningSummaryTextDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.UnknownEvent
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Monotonic Android observations for one physical HTTP attempt; these are not UI paint timestamps. */
data class ProviderResponseTiming(
    val responseHeadersMs: Long? = null,
    val firstParsedEventMs: Long? = null,
    val firstParsedPayloadMs: Long? = null,
    val httpStatus: Int? = null,
    val serverRequestId: String? = null,
    val generationId: String? = null,
    val servingRoute: ProviderServingRouteEvidence? = null,
    val physicalAttemptIdHash: String? = null
) {
    fun evidence(): JsonObject = buildJsonObject {
        put("measurement_scope", "android_http_attempt")
        put("response_headers_ms", responseHeadersMs?.let(::JsonPrimitive) ?: JsonNull)
        put("first_parsed_event_ms", firstParsedEventMs?.let(::JsonPrimitive) ?: JsonNull)
        put("first_parsed_payload_ms", firstParsedPayloadMs?.let(::JsonPrimitive) ?: JsonNull)
        put("http_status", httpStatus?.let(::JsonPrimitive) ?: JsonNull)
        put(
            "remote_acceptance",
            when (httpStatus) {
                in 200..299 -> "YES"
                in 400..499 -> "NO"
                else -> "UNKNOWN"
            }
        )
        serverRequestId?.let { put("server_request_id", it) }
        generationId?.let { put("generation_id", it) }
        physicalAttemptIdHash?.let { put("physical_attempt_id_hash", it) }
        servingRoute?.let { route ->
            put(
                "serving_route",
                buildJsonObject {
                    put("source", route.source)
                    put("status", route.status.name)
                    route.servingProvider?.let { put("provider", it) }
                    route.responseIdHash?.let { put("response_id_hash", it) }
                }
            )
        }
        put("first_ui_paint_ms", JsonNull)
    }
}

internal class ProviderResponseObserver(physicalAttemptId: String? = null, private val now: () -> Long = ProviderElapsedClock::now) {
    private val started = now()
    private val physicalAttemptIdHash = safeProviderRequestIdentity(physicalAttemptId)?.let(::providerObservationHash)
    private var headers: Long? = null
    private var firstEvent: Long? = null
    private var firstPayload: Long? = null
    private var status: Int? = null
    private var requestId: String? = null
    private var generationId: String? = null
    private val servingRoute = ProviderServingRouteCollector()

    fun headersReceived(httpStatus: Int? = null, header: (String) -> String? = { null }) {
        if (headers == null) headers = elapsed()
        status = httpStatus?.takeIf { it in 100..599 } ?: status
        requestId = providerRequestIdentity(header).takeUnless { it == "unavailable" } ?: requestId
        generationId = safeProviderRequestIdentity(header("X-Generation-ID")) ?: generationId
    }

    fun parsed(hasAssistantPayload: Boolean): ProviderResponseTiming {
        if (firstEvent == null) firstEvent = elapsed()
        if (hasAssistantPayload && firstPayload == null) firstPayload = elapsed()
        return snapshot()
    }

    fun observeChatRoute(responseUrl: String, responseId: String?, provider: String?) {
        servingRoute.observe(responseUrl, status, responseId, provider)
    }

    fun snapshot(): ProviderResponseTiming = ProviderResponseTiming(headers, firstEvent, firstPayload, status, requestId, generationId, servingRoute.snapshot(), physicalAttemptIdHash)

    private fun elapsed(): Long = (now() - started).coerceAtLeast(0L)
}

/**
 * Observe only parser-owned transport events. Header/metadata, empty scaffolding,
 * terminal status and error frames are not assistant output. Emit a new snapshot
 * at most twice per attempt, on the first known event and first actual payload.
 */
internal fun ProviderResponseObserver.observeResponsesEvent(event: ResponsesStreamEvent): ProviderResponseTiming? {
    if (event is ResponseGatewayMetadataEvent || event is UnknownEvent) return null
    val hasPayload = when (event) {
        is OutputTextDeltaEvent -> event.delta.isNotEmpty()
        is OutputTextDoneEvent -> event.text.isNotEmpty()
        is ReasoningSummaryTextDeltaEvent -> event.delta.isNotEmpty()
        is ReasoningSummaryTextDoneEvent -> event.text.isNotEmpty()
        is ContentPartAddedEvent -> !event.part.text.isNullOrEmpty()
        is ContentPartDoneEvent -> !event.part.text.isNullOrEmpty()
        is ReasoningSummaryPartAddedEvent -> !event.part.text.isNullOrEmpty()
        is ReasoningSummaryPartDoneEvent -> !event.part.text.isNullOrEmpty()
        is FunctionCallArgumentsDeltaEvent -> event.delta.isNotEmpty()
        is FunctionCallArgumentsDoneEvent -> event.arguments.isNotEmpty()
        is OutputItemAddedEvent -> event.item.type == "function_call" && !event.item.name.isNullOrBlank() && !event.item.callId.isNullOrBlank()
        is OutputItemDoneEvent -> event.item.type == "function_call" && !event.item.name.isNullOrBlank() && !event.item.callId.isNullOrBlank()
        else -> false
    }
    val previous = snapshot()
    return parsed(hasPayload).takeIf { it != previous }
}
