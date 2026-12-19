package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPayloadMetricsTest {
    @Test fun measuresTextAndJsonWithoutChangingWireAccounting() {
        val arguments = "漢🚀\\\n"
        val raw = "漢🚀\\\n\uD800".repeat(100_000)
        val data = JsonObject(mapOf("content" to JsonPrimitive(raw)))
        val cases = listOf(
            ToolResultContent.Text(raw) to raw,
            ToolResultContent.Json(data) to data.toString(),
            ToolResultContent.ResourceLinks(emptyList()) to "[]"
        )
        for ((content, rendered) in cases) {
            val metrics = ToolPayloadMetrics.measure(arguments, content, durationMs = 42, shared = true)
            assertEquals(arguments.length, metrics.argumentsCharacters)
            assertEquals(arguments.toByteArray(Charsets.UTF_8).size, metrics.argumentsBytes)
            assertEquals(rendered.toByteArray(Charsets.UTF_8).size, metrics.resultBytes)
            assertEquals((rendered.length + 3) / 4, metrics.estimatedResultTokens)
            assertEquals(42L, metrics.durationMs)
            assertEquals(true, metrics.shared)
        }
    }

    @Test fun excessivelyNestedTelemetryIsUnknownRatherThanSerialized() {
        var value: JsonElement = JsonPrimitive("leaf")
        repeat(1000) { value = JsonArray(listOf(value)) }
        val metrics = ToolPayloadMetrics.measure("{}", ToolResultContent.Json(value))
        assertNull(metrics.resultBytes)
        assertNull(metrics.estimatedResultTokens)
        assertEquals(2, metrics.argumentsBytes)
    }
}
