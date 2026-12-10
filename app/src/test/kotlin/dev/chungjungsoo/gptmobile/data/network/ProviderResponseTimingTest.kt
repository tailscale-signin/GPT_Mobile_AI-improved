package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayDeliveryTiming
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderResponseTimingTest {
    @Test fun delayedParsedEventsHaveIndependentImmutableTimestampsPerAttempt() {
        var now = 100L
        val observer = ProviderResponseObserver { now }
        now = 110L
        observer.headersReceived()
        assertEquals(ProviderResponseTiming(10L, null, null), observer.snapshot())
        now = 115L
        val heartbeat = observer.parsed(false)
        assertEquals(ProviderResponseTiming(10L, 15L, null), heartbeat)
        now = 350L
        val payload = observer.parsed(true)
        assertEquals(ProviderResponseTiming(10L, 15L, 250L), payload)
        assertEquals(null, heartbeat.firstParsedPayloadMs)
        now = 500L
        assertEquals(payload, observer.parsed(true))
        assertEquals(JsonNull, payload.evidence()["first_ui_paint_ms"])
        assertEquals(ProviderResponseTiming(null, 0L, 0L), ProviderResponseObserver { now }.parsed(true))
    }

    @Test fun responsesTimingExcludesEmptyScaffoldingAndTerminalMetadata() {
        var now = 100L
        val observer = ProviderResponseObserver { now }
        now = 110L
        observer.headersReceived(200)
        now = 120L
        val created = NetworkClient.openAIJson.decodeFromString<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent>(
            """{"type":"response.created","response":{"id":"response"}}"""
        )
        val first = requireNotNull(observer.observeResponsesEvent(created))
        assertEquals(20L, first.firstParsedEventMs)
        assertNull(first.firstParsedPayloadMs)
        now = 140L
        val empty = dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDeltaEvent("item", 0, 0, "")
        assertNull(observer.observeResponsesEvent(empty))
        assertNull(observer.observeResponsesEvent(dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent()))
        now = 175L
        val payload = requireNotNull(observer.observeResponsesEvent(empty.copy(delta = "actual")))
        assertEquals(20L, payload.firstParsedEventMs)
        assertEquals(75L, payload.firstParsedPayloadMs)
        assertEquals(200, payload.httpStatus)
        now = 200L
        assertNull(observer.observeResponsesEvent(empty.copy(delta = "later")))
        val completedOnly = ProviderResponseObserver { now }
        val completed = dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCompletedEvent(
            dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseObject("response")
        )
        assertNull(requireNotNull(completedOnly.observeResponsesEvent(completed)).firstParsedPayloadMs)
    }

    @Test fun asgiAcknowledgmentCannotBecomeSocketFlushOrUiPaintEvidence() {
        val timing = GatewayDeliveryTiming("gateway_asgi_stream", "completion_buffered", 10.0, 15.0, 100.0, 110.0, 120.0, 3)
        for (mode in listOf("completion_buffered", "incremental_final_answer")) {
            val evidence = timing.copy(deliveryMode = mode).evidence()
            assertEquals(JsonPrimitive(mode), evidence?.get("delivery_mode"))
            assertEquals(JsonNull, evidence?.get("socket_flush_confirmed"))
            assertEquals(JsonPrimitive(100.0), evidence?.get("first_content_submit_ms"))
        }
        assertNull(timing.copy(deliveryMode = "unverified_incremental").evidence())
        assertNull(timing.copy(deliveryMode = null).evidence())
        assertNull(timing.copy(measurementScope = "socket_flush").evidence())
        assertNull(timing.copy(firstEventSubmitMs = Double.NaN).evidence())
    }
}
