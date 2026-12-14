package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticResourcePressureTest {
    @Test fun directRedactionOmitsOversizedInputsBeforeParsingOrMatching() {
        val secret = "Bearer private-canary"
        val boundaryCrossing = "x".repeat(16 * 1024 - 8) + "Authorization: $secret"
        val oversizedJson = """{"receipt":"${"x".repeat(20 * 1024)}","token":"$secret"}"""
        listOf(boundaryCrossing, oversizedJson).forEach { raw ->
            val outputs = listOf(
                redactLogMessage(raw),
                redactDiagnosticPayload(raw),
                dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(raw)
            )
            outputs.forEach { safe ->
                assertEquals("[oversized diagnostic message omitted]", safe)
                assertFalse(safe.contains("private-canary"))
            }
        }
    }

    @Test fun oversizedStorageStillKeepsCompleteSafeLinesAndReportsOmission() {
        val raw = "durationMs=42\nAuthorization: Bearer " + "private-canary".repeat(2000)
        val safe = diagnosticMessageForStorage(raw)
        assertTrue(safe.startsWith("durationMs=42"))
        assertTrue(safe.contains("truncatedAtSource=true"))
        assertFalse(safe.contains("private-canary"))
    }

    @Test fun ordinaryStructuredEvidenceRetainsMetadataAndHidesNestedCredentials() {
        val source = """{"phase":"FAILED","http_status":403,"headers":{"Authorization":"Bearer private-canary","x-request-id":"req-1"},"arguments":{"query":"private-canary"}}"""
        val safe = diagnosticMessageForStorage(source)
        assertFalse(safe.contains("private-canary"))
        val result = Json.parseToJsonElement(safe).jsonObject
        assertEquals("FAILED", result.getValue("phase").jsonPrimitive.content)
        assertEquals("403", result.getValue("http_status").jsonPrimitive.content)
        assertEquals("req-1", result.getValue("headers").jsonObject.getValue("x-request-id").jsonPrimitive.content)
        assertEquals(safe, redactLogMessage(safe))
    }

    @Test fun malformedPayloadRemainsPrivateWithoutLosingSafePrefix() {
        val safe = redactLogMessage("phase=FAILED · receipt={\"arguments\":{\"query\":\"private-canary")
        assertTrue(safe.startsWith("phase=FAILED"))
        assertFalse(safe.contains("private-canary"))
    }
}
