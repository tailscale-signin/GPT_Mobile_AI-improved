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
    fun marketplaceSelectionIsBoundToTheCommandAndOmittedByDefault() {
        val grants = Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"]}}""").jsonObject
        val plain = gatewayConversationRequest(payload, config)
        val selected = gatewayConversationRequest(payload, config.copy(gatewayMarketplace = grants))
        fun intent(request: GatewayConversationRequest) =
            Json.parseToJsonElement(request.payload).jsonObject.getValue("gateway").jsonObject.getValue("exclusive_execution").jsonObject
        val limited = gatewayConversationRequest(payload, config.copy(gatewayMarketplace = grants, gatewayMarketplaceCallLimit = 1))
        assertNotEquals(plain.commandId, selected.commandId)
        assertNotEquals(selected.commandId, limited.commandId)
        assertEquals(JsonPrimitive(1), intent(limited)["max_calls"])
        assertTrue("marketplace" !in intent(plain))
        assertEquals(grants, intent(selected)["marketplace"])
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
    fun signedChatBindsBodyAndRejectsOtherInferencePaths() {
        val nonce = "1".repeat(32)
        val path = "/chat/completions"
        fun signed(method: String, target: String, body: String) = gatewayControlSigningText("pc", method, target, 123L, nonce, body)
        assertNotEquals(signed("POST", path, payload), signed("POST", path, payload + " "))
        assertTrue(runCatching { signed("GET", path, "") }.isFailure)
        assertTrue(runCatching { signed("POST", "/responses", payload) }.isFailure)
    }

    @Test
    fun retainedOwnerCannotMoveOrUseAnUnsignedFallback() = kotlinx.coroutines.test.runTest {
        val owner = "paired:" + "a".repeat(32)
        val selection = dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection(
            "profile",
            "model",
            config.apiUrl,
            "LLAMA",
            "revision",
            gatewayId = "pc",
            principalId = owner
        )
        val pinned = config.withExclusiveOwner(selection)
        assertTrue(pinned.requiresPairedGateway)
        val absent: GatewayPairedRequestSource? = null
        assertTrue(runCatching { absent.ownerRequest(pinned, "POST", "/chat/completions", payload) }.isFailure)
        assertTrue(runCatching { config.copy(profileUid = "other").withExclusiveOwner(selection) }.isFailure)
        val headers = mapOf(
            "X-Gateway-Execution-Mode" to "GATEWAY_EXCLUSIVE",
            "X-Gateway-Detach-Safe" to "true",
            "X-Gateway-Job-ID" to "job",
            "X-Gateway-Policy-Hash" to "sha256:" + "a".repeat(64),
            "X-Gateway-ID" to "pc",
            "X-Gateway-Principal-ID" to owner
        )
        requireGatewayExclusiveReceipt(pinned, 200, headers::get)
        assertTrue(runCatching { requireGatewayExclusiveReceipt(pinned, 200, (headers - "X-Gateway-ID")::get) }.isFailure)
        assertTrue(runCatching { requireGatewayExclusiveReceipt(pinned, 200, (headers + ("X-Gateway-Principal-ID" to "network:shared"))::get) }.isFailure)
    }

    @Test
    fun savedConnectionIsCheckedBeforeAcceptingAnotherQueuedTurn() {
        val selection = dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection("profile", "model", config.apiUrl, "LLAMA", "revision")
        val pinned = gatewayExclusiveConnectionKey(selection.profileUid, selection.endpoint + "/")
        assertEquals(null, selection.exclusiveRouteBlocker(null))
        assertEquals(null, selection.exclusiveRouteBlocker(pinned))
        for (changed in listOf(selection.copy(profileUid = "other"), selection.copy(endpoint = "https://different.example/v1"))) {
            val blocker = requireNotNull(changed.exclusiveRouteBlocker(pinned))
            assertTrue(blocker.contains("original Gateway"))
            assertTrue(!blocker.contains(changed.endpoint))
        }
    }

    @Test
    fun effortAndConnectionIdentityAreStable() {
        assertEquals(listOf("instant", "fast", "medium", "high", "extra_high", "pro", "ultra"), IntelligenceEffort.orderedLevels.map { it.gatewayExclusiveLevel() })
        assertEquals(gatewayExclusiveConnectionKey("p", "https://host/"), gatewayExclusiveConnectionKey("p", "https://host"))
        assertNotEquals(gatewayExclusiveConnectionKey("p", "https://host"), gatewayExclusiveConnectionKey("p", "https://other"))
    }
}
