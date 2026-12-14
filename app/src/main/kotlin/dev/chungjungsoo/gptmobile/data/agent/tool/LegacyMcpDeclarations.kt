package dev.chungjungsoo.gptmobile.data.agent.tool

import io.ktor.client.HttpClient
import io.ktor.client.plugins.observer.ResponseObserver
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.content.TextContent
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readUTF8Line
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Observe only the active SDK tools/list response, before the SDK narrows its JSON schemas. */
internal class LegacyMcpDeclarations(initialOwner: McpDiscoveryRequestScope? = null) {
    private class Page(val owner: McpDiscoveryRequestScope?) {
        val result = CompletableDeferred<JsonObject>()
    }
    private data class Request(val id: JsonElement, val page: Page)

    @Volatile private var active: Page? = null

    @Volatile private var initializingOwner: McpDiscoveryRequestScope? = initialOwner

    fun initializationComplete() {
        initializingOwner = null
    }

    fun mark(builder: HttpRequestBuilder) {
        markMcpDiscoveryRequest(builder, initializingOwner)
        val page = active ?: return
        val text = when (val body = builder.body) {
            is String -> body
            is TextContent -> body.text
            else -> return
        }
        val request = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        if (request["method"] != JsonPrimitive("tools/list")) return
        markMcpDiscoveryRequest(builder, page.owner)
        val id = request["id"] ?: return
        builder.attributes.put(key, Request(id, page))
    }

    suspend fun list(load: suspend () -> ListToolsResult): Pair<ListToolsResult, List<JsonObject>> {
        val page = Page(kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryRequestScope])
        active = page
        try {
            val decoded = load()
            val wire = withTimeoutOrNull(10_000L) { page.result.await() }
                ?: error("Incomplete MCP tools/list response observation")
            val tools = requireNotNull(wire["tools"] as? JsonArray).map { it as JsonObject }
            require(tools.map { it["name"] } == decoded.tools.map { JsonPrimitive(it.name) })
            return decoded to tools
        } finally {
            active = null
            page.result.cancel()
        }
    }

    companion object {
        private val key = AttributeKey<Request>("legacy-mcp-tool-declarations")
        private const val MAX_BYTES = 4 * 1024 * 1024

        fun observing(client: HttpClient): HttpClient = client.config {
            install(McpDiscoveryRequestBudget)
            install(ResponseObserver) {
                filter { it.request.attributes.contains(key) }
                onResponse { response ->
                    val request = response.call.request.attributes[key]
                    try {
                        val streaming = response.headers["Content-Type"].orEmpty().startsWith("text/event-stream", ignoreCase = true)
                        request.page.result.complete(read(response.bodyAsChannel(), streaming, request.id))
                    } catch (failure: Exception) {
                        request.page.result.completeExceptionally(failure)
                    }
                }
            }
        }.also { observer -> client.coroutineContext[Job]?.invokeOnCompletion { observer.close() } }

        internal suspend fun read(channel: ByteReadChannel, streaming: Boolean, id: JsonElement): JsonObject {
            var bytes = 0
            val frame = StringBuilder()
            while (true) {
                val line = channel.readUTF8Line(MAX_BYTES)
                if (line != null) {
                    bytes += line.toByteArray().size + 1
                    require(bytes <= MAX_BYTES) { "MCP catalogue response exceeds metadata bounds" }
                }
                if (line == null || streaming && line.isEmpty()) {
                    if (frame.isNotEmpty()) {
                        val message = Json.parseToJsonElement(frame.toString()) as? JsonObject
                        if (message?.get("id") == id && message["result"] is JsonObject) return message.getValue("result") as JsonObject
                        frame.clear()
                    }
                    require(line != null) { "Missing matching MCP catalogue response" }
                } else if (!streaming || line.startsWith("data:")) {
                    frame.appendLine(if (streaming) line.removePrefix("data:").removePrefix(" ") else line)
                }
            }
        }
    }
}
