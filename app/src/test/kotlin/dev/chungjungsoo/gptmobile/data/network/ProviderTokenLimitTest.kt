package dev.chungjungsoo.gptmobile.data.network

import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.dto.groq.request.GroqChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind
import io.ktor.client.engine.cio.CIO
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One profile was told to wait for a rate limit, although its request could never fit. */
class ProviderTokenLimitTest {
    private fun body(limit: Int, requested: Int) =
        """{"error":{"message":"Request too large for model `gpt-oss-120b` in organization `org` service tier `on_demand` on tokens per minute (TPM): Limit $limit, Requested $requested, please reduce your message size and try again.","type":"tokens","code":"rate_limit_exceeded"}}"""

    @Test fun anOversizedRequestIsNoRateLimit() {
        val failure = ProviderFailure.parse(413, body(8000, 9500))
        assertEquals(ProviderFailureKind.REQUEST_SIZE, failure.kind)
        assertFalse(failure.retryable)
        assertTrue(failure.message(), failure.message().startsWith("HTTP 413: this request is larger"))
        assertFalse(failure.message(), failure.message().contains("cooldown"))
        assertEquals(ProviderFailureKind.RATE_LIMIT, ProviderFailure.parse(429, body(8000, 9500)).kind)
        assertEquals(ProviderFailureKind.BUDGET, ProviderFailure.parse(413, """{"error":{"code":"insufficient_quota"}}""").kind)
    }

    @Test fun theMeasuredExcessDecidesWhetherAShorterAnswerFits() {
        val limit = requireNotNull(ProviderTokenLimit.parse(413, body(8000, 9500)))
        assertEquals(4096 - 1500 - 128, limit.answerTokens(4096))
        assertNull("The prompt alone is too large", limit.answerTokens(2048))
        assertNull(limit.answerTokens(null))
        assertNull(ProviderTokenLimit.parse(429, body(8000, 9500)))
        assertNull(ProviderTokenLimit.parse(413, body(8000, 7000)))
        assertNull(ProviderTokenLimit.parse(413, "<html>Payload too large</html>"))
    }

    /** Replies with [bodies] in turn; an empty body stands for a finished answer. */
    private fun replies(vararg bodies: String): Pair<List<Int>, List<String?>> {
        val caps = mutableListOf<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val request = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
            val rejection = bodies.getOrElse(caps.size) { "" }
            caps += request.getValue("max_completion_tokens").jsonPrimitive.int
            val content = rejection.ifEmpty { "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"answer\"}}]}\n\ndata: [DONE]\n\n" }.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", if (rejection.isEmpty()) "text/event-stream" else "application/json")
            exchange.sendResponseHeaders(if (rejection.isEmpty()) 200 else 413, content.size.toLong())
            exchange.responseBody.use { it.write(content) }
        }
        server.start()
        try {
            val chunks = runBlocking {
                GroqAPIImpl(NetworkClient(CIO)).streamChatCompletion(
                    GroqChatCompletionRequest(model = "model", messages = listOf(ChatMessage(Role.USER, listOf(TextContent("hello")))), maxCompletionTokens = 4096, stream = true),
                    5,
                    ProviderRequestConfig("http://127.0.0.1:${server.address.port}/", "token")
                ).toList()
            }
            return caps to chunks.mapNotNull { it.error?.message ?: it.choices?.firstOrNull()?.delta?.content }
        } finally {
            server.stop(0)
        }
    }

    @Test fun oneShorterAnswerIsRequestedAndNeverASecondOne() {
        assertEquals(listOf(4096, 2468) to listOf<String?>("answer"), replies(body(8000, 9500)))
        val (caps, texts) = replies(body(8000, 9500), body(8000, 9500))
        assertEquals(listOf(4096, 2468), caps)
        assertTrue(texts.toString(), texts.single().orEmpty().startsWith("HTTP 413: this request is larger"))
        assertEquals("Nothing is sent again when the prompt alone is too large", listOf(4096), replies(body(8000, 12_000)).first)
    }
}
