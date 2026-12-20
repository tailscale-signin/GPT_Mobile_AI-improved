package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDebugRedactorTest {
    @Test fun llamaTransitionMessagesArePrivateButTokenLimitsRemainVisible() {
        val fields = buildJsonObject {
            put("budgetMessage", "private profile instruction")
            put("reasoning_budget_message", "private wire instruction")
            put("reasoning_budget_tokens", 128)
        }
        val nested = buildJsonObject { put("savedPolicy", fields.toString()) }
        for (safe in listOf(redactChatDebugData(nested).toString(), diagnosticMessageForStorage(fields.toString()))) {
            assertFalse(safe.contains("private profile instruction"))
            assertFalse(safe.contains("private wire instruction"))
            assertTrue(safe.contains("128"))
        }
    }

    @Test fun installationTokensAreFullyRedactedInExportsAndStoredLogsWithoutASecretField() {
        val stateless = "ghs_" + "12345_" + "header_a-".repeat(16) + "." + "payload_b-".repeat(20) + "." + "signature_c-".repeat(16)
        val legacy = "ghs_" + "A".repeat(36)
        val opaque = "ghs_" + "opaque_-..".repeat(12) + "suffix"
        val oversized = "ghs_" + "a_B-".repeat(2500)
        assertTrue(stateless.length > 512)
        for (token in listOf(stateless, legacy, opaque, oversized)) {
            val embedded = buildJsonObject {
                put("echo", "prefix $token suffix")
                put("count", 7)
            }
            val source = buildJsonObject {
                put("raw", "handle=$token; status=ready")
                put("embedded", embedded.toString())
            }
            val clean = redactChatDebugData(source).jsonObject
            assertEquals("handle=[redacted]; status=ready", clean.getValue("raw").jsonPrimitive.content)
            val nested = Json.parseToJsonElement(clean.getValue("embedded").jsonPrimitive.content).jsonObject
            assertEquals("prefix [redacted] suffix", nested.getValue("echo").jsonPrimitive.content)
            assertEquals("7", nested.getValue("count").jsonPrimitive.content)
            assertEquals("handle=[redacted]; status=ready", diagnosticMessageForStorage("handle=$token; status=ready"))
            val stored = Json.parseToJsonElement(diagnosticMessageForStorage(embedded.toString())).jsonObject
            assertEquals("prefix [redacted] suffix", stored.getValue("echo").jsonPrimitive.content)
            assertEquals("7", stored.getValue("count").jsonPrimitive.content)
        }
        assertEquals("ghs_reference", redactChatDebugData(JsonPrimitive("ghs_reference")).jsonPrimitive.content)
        assertEquals("ghs_reference", diagnosticMessageForStorage("ghs_reference"))
    }

    @Test fun captureScopedRedactorAppliesTheSameCredentialPolicyToEveryRecordWithoutRetainingRecords() {
        val credentials = mutableListOf("configured-secret-value", "configured-secret-value")
        val redactor = ChatDebugRedactor(credentials)
        credentials.clear()
        for (sequence in 1..3) {
            val source = buildJsonObject {
                put("sequence", sequence)
                put("embedded", """{"result":"configured-secret-value","token":"other-secret"}""")
            }
            assertEquals(redactChatDebugData(source, listOf("configured-secret-value")), redactor.redact(source))
            assertFalse(redactor.redact(source).toString().contains("configured-secret-value"))
        }
    }

    @Test fun historicalBareLiteralsBecomeStringsWithoutChangingJsonScalars() {
        val retained = Json.parseToJsonElement("""{"profiles":[builtin-free-ovhcloud,builtin-free-kilo],"usage":[123,true,false,null,1.25,1e3],"authorization":"Bearer old-private-key"}""")
        val clean = redactChatDebugData(retained)
        assertEquals(Json.parseToJsonElement("""["builtin-free-ovhcloud","builtin-free-kilo"]"""), clean.jsonObject.getValue("profiles"))
        assertEquals(retained.jsonObject.getValue("usage"), clean.jsonObject.getValue("usage"))
        assertFalse(clean.toString().contains("old-private-key"))
        assertEquals("""["[redacted]"]""", redactChatDebugData(Json.parseToJsonElement("[configured-secret-value]"), listOf("configured-secret-value")).toString())
    }

    @Test fun largeConversationAndAccountingRemainCompleteWhileEmbeddedSecretsAreRemoved() {
        val text = "evidence ".repeat(10000)
        val payload = buildJsonObject {
            put("outputTokens", 131072)
            put("content", text)
            put("arguments", """{"authorization":"Bearer private-value","x-api-key":"another-secret","items":[1,2,3]}""")
            put("result", "See https://example.com/article?id=5&api_key=private-key and Bearer other-private-value")
            put("profileEcho", "configured-secret-value")
        }
        val clean = redactChatDebugData(payload, listOf("configured-secret-value")).jsonObject
        assertEquals(text, clean.getValue("content").jsonPrimitive.content)
        assertEquals("131072", clean.getValue("outputTokens").jsonPrimitive.content)
        val nested = Json.parseToJsonElement(clean.getValue("arguments").jsonPrimitive.content).jsonObject
        assertEquals("[redacted]", nested.getValue("authorization").jsonPrimitive.content)
        assertEquals("[redacted]", nested.getValue("x-api-key").jsonPrimitive.content)
        assertEquals(3, nested.getValue("items").jsonArray.size)
        assertFalse(clean.toString().contains("private-value"))
        assertFalse(clean.toString().contains("configured-secret-value"))
        assertTrue(clean.getValue("result").jsonPrimitive.content.contains("id=5"))
    }

    @Test fun longArraysAreNotCappedAtDiagnosticPreviewLimits() {
        val clean = redactChatDebugData(Json.parseToJsonElement((0..100).joinToString(",", "[", "]")))
        assertEquals(101, clean.jsonArray.size)
        assertEquals("plain", (redactChatDebugData(JsonPrimitive("plain")) as JsonPrimitive).content)
    }

    @Test fun redactionReusesSafeSubtreesWhenAnotherBranchContainsCredentials() {
        val source = Json.parseToJsonElement("""{"evidence":[{"count":1,"result":"safe"},null,true],"authorization":"Bearer private-value"}""").jsonObject
        val clean = redactChatDebugData(source).jsonObject
        assertSame(source.getValue("evidence"), clean.getValue("evidence"))
        assertEquals("[redacted]", clean.getValue("authorization").jsonPrimitive.content)
        assertFalse(clean.toString().contains("private-value"))
        assertSame(source.getValue("evidence"), redactChatDebugData(source.getValue("evidence")))
    }
}
