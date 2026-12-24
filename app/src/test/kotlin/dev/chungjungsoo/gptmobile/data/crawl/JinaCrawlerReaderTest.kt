package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.PublicSearchPage
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JinaCrawlerReaderTest {
    private val sent = mutableListOf<String>()
    private val remote = object : AgentTool {
        override val definition = AgentToolDefinition("read_url", "Reader", JsonObject(emptyMap()))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            val target = (arguments.getValue("url") as JsonPrimitive).content
            sent += target
            val page = target.removePrefix("https://r.jina.ai/")
            return AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("content", "Title: Orion\n\nURL Source: $page\n\nOrion Example report.") }), false)
        }
    }

    private suspend fun read(url: String, mark: CoroutineContext, resolve: (String) -> List<InetAddress>) = runCatching {
        withContext(mark) { JinaCrawlerReader(remote, resolve).execute("read", buildJsonObject { put("url", url) }) }
    }

    @Test fun onlyAPageFromThisSearchContinuesWithoutALocalAddress() = runBlocking {
        val url = "https://news.example.org/orion"
        val unresolved: (String) -> List<InetAddress> = { throw UnknownHostException(it) }
        assertTrue(read(url, EmptyCoroutineContext, unresolved).isFailure)
        assertTrue(read(url, PublicSearchPage("https://news.example.org/other"), unresolved).isFailure)
        assertTrue(sent.isEmpty())
        assertFalse(read(url, PublicSearchPage(url), unresolved).getOrThrow().isError)
        assertEquals(listOf("https://r.jina.ai/$url"), sent)
    }

    @Test fun aPrivateAddressIsRefusedEvenForASearchResult() = runBlocking {
        val url = "https://news.example.org/orion"
        val attempt = read(url, PublicSearchPage(url)) { listOf(InetAddress.getByName("192.168.1.10")) }
        assertTrue(attempt.isFailure)
        assertTrue(sent.isEmpty())
    }
}
