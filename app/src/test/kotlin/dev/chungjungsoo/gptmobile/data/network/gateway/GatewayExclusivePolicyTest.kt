package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayExclusivePolicyTest {
    private val config = ProviderRequestConfig(
        "https://gateway.example/v1", null, queueScope = "turn", queuePersistent = true,
        gatewayConversationKey = "conversation", gatewayConversationSync = true,
        requireGatewayConversation = true, profileUid = "profile", gatewayExclusiveLevel = "pro",
        onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
    )
    private val payload = """{"model":"selected","messages":[{"role":"user","content":"hello"}]}"""

    @Test
    fun exclusiveIntentIsBoundToCommandAndRejectsClientTools() {
        val request = gatewayConversationRequest(payload, config)
        val metadata = Json.parseToJsonElement(request.payload).jsonObject.getValue("gateway").jsonObject
        val exclusive = metadata.getValue("exclusive_execution").jsonObject
        assertEquals(JsonPrimitive(3), exclusive["version"])
        assertEquals(JsonPrimitive("pro"), exclusive["level"])
        assertNotEquals(request.commandId, gatewayConversationRequest(payload, config.copy(gatewayExclusiveLevel = "high")).commandId)
        assertTrue(runCatching { gatewayConversationRequest(payload, config.copy(gatewayConversationSync = false)) }.isFailure)
        assertTrue(runCatching { gatewayConversationRequest("""{"tools":[{"function":{"name":"write"}}]}""", config) }.isFailure)
    }

    @Test
    fun responseRequiresDurableExclusiveReceipt() {
        val headers = mapOf(
            "X-Gateway-Execution-Mode" to "GATEWAY_EXCLUSIVE",
            "X-Gateway-Detach-Safe" to "true",
            "X-Gateway-Job-ID" to "job",
            "X-Gateway-Policy-Hash" to "sha256:" + "a".repeat(64)
        )
        requireGatewayExclusiveReceipt(config, 200, headers::get)
        assertTrue(runCatching { requireGatewayExclusiveReceipt(config, 200) { null } }.isFailure)
        requireGatewayExclusiveReceipt(config, 503) { null }
    }

    @Test
    fun effortAndConnectionIdentityAreStable() {
        assertEquals(listOf("instant", "medium", "high", "extra_high", "pro"), IntelligenceEffort.entries.map { it.gatewayExclusiveLevel() })
        assertEquals(gatewayExclusiveConnectionKey("p", "https://host/"), gatewayExclusiveConnectionKey("p", "https://host"))
        assertNotEquals(gatewayExclusiveConnectionKey("p", "https://host"), gatewayExclusiveConnectionKey("p", "https://other"))
    }
}
