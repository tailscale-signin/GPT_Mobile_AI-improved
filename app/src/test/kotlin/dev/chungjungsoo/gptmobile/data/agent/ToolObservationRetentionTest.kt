package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolObservationRetentionTest {
    @Test fun oversizedStructuredTextIsAnExplicitUnparsedExcerpt() {
        val original = ToolResultContent.Text("{\"data\":\"" + "🚀".repeat(200_000) + "\"}")
        for (budget in listOf(128, 256, 8192)) {
            val retained = ToolObservationRetention.content(original, budget) as ToolResultContent.Json
            val value = retained.value as JsonObject
            assertEquals(JsonPrimitive(true), value["observationTruncated"])
            assertEquals(JsonPrimitive(true), value["structuredTextUnparsed"])
            assertEquals(JsonPrimitive(false), value["evidence_complete"])
            assertTrue(value.toString().encodeToByteArray().size <= budget)
        }
    }

    @Test fun deeplyNestedStructuredTextDoesNotReachTheParser() {
        val original = ToolResultContent.Text("[".repeat(20_000) + "0" + "]".repeat(20_000))
        val retained = ToolObservationRetention.content(original, 256) as ToolResultContent.Json
        val value = retained.value as JsonObject
        assertEquals(JsonPrimitive(true), value["structuredTextUnparsed"])
        assertTrue(value.toString().encodeToByteArray().size <= 256)
    }

    @Test fun denseStructuredTextDoesNotHydrateAnUnboundedNumberOfNodes() {
        val original = ToolResultContent.Text("[" + "0,".repeat(20_000) + "0]")
        val retained = ToolObservationRetention.content(original, 256) as ToolResultContent.Json
        val value = retained.value as JsonObject
        assertEquals(JsonPrimitive(true), value["structuredTextUnparsed"])
        assertTrue(value.toString().encodeToByteArray().size <= 256)
    }

    @Test fun boundedStructuredTextStillUsesItsTypedProjection() {
        val original = ToolResultContent.Text("{\"data\":\"" + "[{\\\"}]".repeat(500) + "\"}")
        val retained = ToolObservationRetention.content(original, 512) as ToolResultContent.Json
        val value = retained.value as JsonObject
        assertEquals(JsonPrimitive(true), value["observationTruncated"])
        assertFalse(value.containsKey("structuredTextUnparsed"))
        assertTrue(value["excerpt"] is JsonObject)
    }

    /** A saved review said "C" where GitHub had answered "COMMENTED". */
    @Test fun aShortenedResultNeverKeepsHalfOfAStateLinkOrNumber() {
        val row = """{"body":"${"Newline expected before operand. ".repeat(8)}","state":"COMMENTED","id":6093854403,"html_url":"https://github.com/owner/repo/pull/2651#review","merged":false}"""
        val whole = Json.parseToJsonElement(row).jsonObject
        for (budget in 256..6000 step 37) {
            val retained = ToolObservationRetention.content(ToolResultContent.Json(JsonArray(List(12) { whole })), budget) as ToolResultContent.Json
            assertTrue("$budget", retained.value.toString().encodeToByteArray().size <= budget)
            val rows = (retained.value as? JsonObject)?.get("excerpt") as? JsonArray ?: continue
            for (kept in rows.filterIsInstance<JsonObject>()) {
                for ((key, value) in kept) {
                    if (key == "body") {
                        val text = (value as JsonPrimitive).content
                        assertTrue(text, value == whole[key] || text == "[omitted]" || text.endsWith(" [cut]") && whole.getValue(key).toString().contains(text.removeSuffix(" [cut]")))
                    } else {
                        assertTrue("$budget $key $value", value == whole[key] || value == JsonPrimitive("[omitted]"))
                    }
                }
            }
        }
    }

    @Test fun referenceScanDoesNotInventATerminalUrlAtTheScanBoundary() {
        val scanLimit = 256 * 1024
        val prefix = "https://example.test/first "
        val urlPrefix = "https://example.test/partial"
        val text = prefix + "x".repeat(scanLimit - prefix.length - urlPrefix.length - 1) + " " + urlPrefix + "-continued"
        val retained = ToolObservationRetention.content(ToolResultContent.Text(text), 1024) as ToolResultContent.Text
        val footer = retained.text.substringAfter("[Observation excerpt; remaining content omitted.]")
        assertTrue(footer.contains("https://example.test/first"))
        assertFalse(footer.contains("https://example.test/partial"))
        assertTrue(retained.text.encodeToByteArray().size <= 1024)
    }
}
