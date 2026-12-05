package dev.chungjungsoo.gptmobile.data.agent.provider

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderStructuredOutputReceiptTest {
    private val schema = """{"type":"object","properties":{"ok":{"type":"boolean"}},"required":["ok"],"additionalProperties":false}"""

    @Test fun receiptBindsRequestedSchemaAndActualSerializedFormat() {
        val format = Json.parseToJsonElement("""{"type":"json_schema","json_schema":{"name":"final_response","schema":$schema,"strict":true}}""").jsonObject
        val receipt = requireNotNull(providerStructuredOutputReceipt(schema, "CHAT_COMPLETIONS", format))
        assertEquals("JSON_SCHEMA_STRICT", receipt.responseFormatMode)
        assertEquals("CHAT_COMPLETIONS", receipt.responseSchemaContract)
        assertEquals(hash(schema), receipt.responseSchemaDigest)
        assertEquals(hash(format.toString()), receipt.responseFormatDigest)
        assertNotEquals(receipt.responseSchemaDigest, receipt.responseFormatDigest)
    }

    @Test fun jsonModeAndPromptOnlyDoNotClaimNativeSchemaEnforcement() {
        val jsonMode = Json.parseToJsonElement("""{"type":"json_object"}""").jsonObject
        assertEquals("JSON_OBJECT", providerStructuredOutputReceipt(schema, "CHAT_COMPLETIONS", jsonMode)?.responseFormatMode)
        val prompt = requireNotNull(providerStructuredOutputReceipt(schema, "CHAT_COMPLETIONS", null))
        assertEquals("PROMPT_ONLY", prompt.responseFormatMode)
        assertNull(prompt.responseFormatDigest)
        assertEquals(hash(schema), prompt.responseSchemaDigest)
        assertNull(providerStructuredOutputReceipt(null, "CHAT_COMPLETIONS", null))
    }

    @Test fun nativeProviderDialectsDescribeTheirActualConfiguration() {
        val formats = listOf(
            "OPENAI_RESPONSES" to """{"type":"json_schema","name":"final_response","schema":$schema,"strict":true}""",
            "ANTHROPIC_MESSAGES" to """{"type":"json_schema","schema":$schema}""",
            "GOOGLE_CONTENT" to """{"responseMimeType":"application/json","responseJsonSchema":$schema}""",
            "CHAT_COMPLETIONS" to """{"type":"json_object","schema":$schema}"""
        )
        for ((contract, raw) in formats) {
            val receipt = requireNotNull(providerStructuredOutputReceipt(schema, contract, Json.parseToJsonElement(raw).jsonObject))
            assertEquals(if (contract == "OPENAI_RESPONSES") "JSON_SCHEMA_STRICT" else "JSON_SCHEMA", receipt.responseFormatMode)
            assertEquals(contract, receipt.responseSchemaContract)
        }
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
