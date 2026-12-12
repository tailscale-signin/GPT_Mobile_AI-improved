package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalToolHealthTest {
    @Test fun ordinaryEnvelopeMeasurementsRemainExact() {
        val data = JsonObject(mapOf("text" to JsonPrimitive("漢🚀\\\n")))
        for (content in listOf(ToolResultContent.Json(data), ToolResultContent.Text(data.toString()), ToolResultContent.Text("plain text"), ToolResultContent.ResourceLinks(emptyList()))) {
            val expected = ToolResultEnvelope.element(content).toString().toByteArray(Charsets.UTF_8).size
            val observed = LocalToolHealth.inspect(content)
            assertEquals(expected, observed.bytes)
            assertTrue(observed.supportsEvidence)
        }
    }

    @Test fun omissionFlagIsReadStructurallyWithoutRenderingTheResult() {
        val omitted = JsonObject(mapOf("evidenceOmitted" to JsonPrimitive(true)))
        val value = JsonArray(listOf(omitted))
        assertFalse(LocalToolHealth.inspect(ToolResultContent.Json(value)).supportsEvidence)
        val notOmitted = JsonObject(mapOf("evidenceOmitted" to JsonPrimitive("true")))
        assertTrue(LocalToolHealth.inspect(ToolResultContent.Json(notOmitted)).supportsEvidence)
    }

    @Test fun oversizedTextAndDeepJsonDoNotBecomePositiveHealthEvidence() {
        val oversized = ToolResultContent.Text("[" + "0,".repeat(150_000) + "0]")
        val text = LocalToolHealth.inspect(oversized)
        assertNull(text.bytes)
        assertFalse(text.supportsEvidence)

        var value: JsonElement = JsonPrimitive("leaf")
        repeat(1000) { value = JsonArray(listOf(value)) }
        val nested = LocalToolHealth.inspect(ToolResultContent.Json(value))
        assertNull(nested.bytes)
        assertFalse(nested.supportsEvidence)
    }

    @Test fun largeTypedTreesRetainExactByteCountButNotUnprovenEvidenceStatus() {
        val value = JsonArray(List(17_000) { JsonPrimitive(0) })
        val observed = LocalToolHealth.inspect(ToolResultContent.Json(value))
        assertEquals(34_001, observed.bytes)
        assertFalse(observed.supportsEvidence)
    }
}
