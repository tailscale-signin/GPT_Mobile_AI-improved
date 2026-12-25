package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenAiPromptCacheTest {
    private var time = 0L
    private val cache = OpenAiPromptCache { time }
    private val optIn = RequestConstraints(publicSavedChatId = 4, openAiPromptCacheEpoch = dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.epoch)
    private fun key(url: String = "https://api.openai.com/v1", model: String = "gpt-4.1", chat: Int? = 4, allowed: Boolean = true, revision: String = "opaque-local-revision", request: RequestConstraints = optIn.copy(publicSavedChatId = chat)) =
        cache.routingKey(url, model, chat, allowed, revision, request)

    @Test fun onlyTheSameVerifiedConversationUsesTheSameOpaqueWireKey() {
        val token = requireNotNull(key())
        assertEquals(token, key())
        assertFalse(token.contains("opaque"))
        assertNotEquals(token, key(chat = 7))
        assertNotEquals(token, key(revision = "new-credential"))
        val wire = Json.encodeToJsonElement(ResponsesRequest.serializer(), ResponsesRequest("gpt-4.1", emptyList(), promptCacheKey = token)).jsonObject
        assertEquals(JsonPrimitive(token), wire["prompt_cache_key"])
        assertFalse("prompt_cache_retention" in wire)
        time += 600_001L
        assertNotEquals(token, key())
    }

    @Test fun privateCustomUnverifiedAndNonprimaryRequestsDoNotAddAWireKey() {
        assertNull(key(request = RequestConstraints(publicSavedChatId = 4)))
        assertNull(key(request = optIn.copy(openAiPromptCacheEpoch = -1L)))
        assertNull(key(request = optIn.copy(publicSavedChatId = null)))
        assertNull(key(request = optIn.copy(publicSavedChatId = 5)))
        assertNull(key(allowed = false))
        assertNull(key(chat = null))
        assertNull(key(chat = 0))
        assertNull(key(model = "unknown"))
        assertNull(key(url = "https://api.openai.com.example/v1"))
        assertNull(key(request = optIn.copy(requireGatewayConversation = true)))
        assertNull(key(request = optIn.copy(freshResponse = true)))
        assertNull(key(request = optIn.copy(requestRole = "benchmark")))
        val wire = Json.encodeToJsonElement(ResponsesRequest.serializer(), ResponsesRequest("custom", emptyList())).jsonObject
        assertFalse("prompt_cache_key" in wire)
    }
}
