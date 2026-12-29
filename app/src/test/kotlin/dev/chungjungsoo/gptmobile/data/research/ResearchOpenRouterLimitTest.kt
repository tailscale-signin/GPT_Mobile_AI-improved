package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterMaxPrice
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.pricing.ModelPrice
import dev.chungjungsoo.gptmobile.data.pricing.PriceSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchOpenRouterLimitTest {
    private val chat = PlatformV2(uid = "chat", name = "Test", compatibleType = ClientType.OPENROUTER, model = "example/flash", apiUrl = "https://openrouter.ai/api/v1")
    private val reference = ModelPrice(
        "OPENROUTER", chat.model, "0.1234567", "0.65",
        source = PriceSource.PROVIDER_API, sourceUrl = "https://openrouter.ai/api/v1/models", validatedAt = 1000,
        routingReference = true, extras = mapOf("Request / request" to "0", "Web search / search" to "0.01")
    )

    @Test fun requestCapsRoundUpOnlyForAccountingAndKeepStricterUserSettings() {
        val limit = requireNotNull(ResearchOpenRouterLimit.from(chat, reference, 1000))
        assertEquals(123457L, limit.price.inputMicrosPerMillion)
        assertEquals(650000L, limit.price.outputMicrosPerMillion)
        val base = OpenRouterProviderRouting(only = listOf("chosen"), zdr = true, maxPrice = OpenRouterMaxPrice(completion = JsonPrimitive(0.32)))
        val constrained = limit.constrain(base)
        assertEquals(base.only, constrained.only)
        assertEquals(true, constrained.zdr)
        val cap = requireNotNull(constrained.maxPrice)
        assertEquals("0.1234567", cap.prompt?.content)
        assertEquals("0.32", cap.completion?.content)
        assertEquals("0", cap.request?.content)
        val body = buildJsonObject {
            put("model", chat.model)
            put("messages", Json.parseToJsonElement("""[{"role":"user","content":[{"type":"text","text":"Task"}]}]"""))
            put("provider", Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), constrained))
        }
        limit.requireWire(chat.uid, body)
        assertTrue(limit.matches(chat, 1001))
        assertFalse(limit.matches(chat.copy(model = "other"), 1001))
        assertFalse(limit.matches(chat, 1001 + 72L * 3_600_000))
        val raised = constrained.copy(maxPrice = cap.copy(prompt = JsonPrimitive(1)))
        val uncapped = constrained.copy(maxPrice = null)
        for (bad in listOf(raised, uncapped, constrained.copy(maxPrice = cap.copy(request = null)))) {
            val changed = JsonObject(body + ("provider" to Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), bad)))
            assertTrue(runCatching { limit.requireWire(chat.uid, changed) }.isFailure)
        }
        val image = Json.parseToJsonElement("""[{"content":[{"type":"image_url"}]}]""")
        assertTrue(runCatching { limit.requireWire(chat.uid, JsonObject(body + ("messages" to image))) }.isFailure)
        for (key in listOf("models", "plugins", "tools", "model", "modalities")) {
            assertTrue(runCatching { limit.requireWire(chat.uid, JsonObject(body + (key to JsonPrimitive("unexpected")))) }.isFailure)
        }
        assertTrue(runCatching { limit.requireWire("other", body) }.isFailure)
    }

    @Test fun neverEstimateUnknownOrUnboundedCharges() {
        for (bad in listOf(
            reference.copy(conditionalPricing = true),
            reference.copy(model = "other"),
            reference.copy(currency = "CAD"),
            reference.copy(inputPerMillion = "-1"),
            reference.copy(outputPerMillion = "100000000000000"),
            reference.copy(extras = mapOf("Request / request" to "0.10")),
            reference.copy(extras = mapOf("Cache write / 1M tokens" to "1")),
            reference.copy(cachedInputPerMillion = "1")
        )) {
            assertNull(ResearchOpenRouterLimit.from(chat, bad, 1000))
        }
        assertNull(ResearchOpenRouterLimit.from(chat, reference, 1001 + 72L * 3_600_000))
        assertNull(ResearchOpenRouterLimit.from(chat.copy(apiUrl = "https://example.org"), reference, 1000))
        assertNull(ResearchOpenRouterLimit.from(chat.copy(batchMode = true), reference, 1000))
    }
}
