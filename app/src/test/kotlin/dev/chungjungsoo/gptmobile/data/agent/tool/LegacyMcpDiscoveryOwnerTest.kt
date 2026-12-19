package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyMcpDiscoveryOwnerTest {
    @Test fun initializationAndCancelledListOwnersDoNotLeakIntoLaterSessionRequests() = runBlocking {
        var sends = 0
        val budget = ToolMetadataBudget(2, 10_000)
        val owner = McpDiscoveryRequestScope(budget)
        val declarations = LegacyMcpDeclarations(owner)
        val client = HttpClient(
            MockEngine {
                sends++
                respond("ok")
            }
        ) { install(McpDiscoveryRequestBudget) }
        try {
            client.post("https://legacy.example/mcp") {
                setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
                declarations.mark(this)
            }
            declarations.initializationComplete()
            val waiting = CompletableDeferred<Unit>()
            val listing = async {
                withContext(owner) {
                    declarations.list {
                        waiting.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
            withTimeout(2000) { waiting.await() }
            // The SDK's request coroutine has no ambient owner; the exact active
            // tools/list declaration carries it on the physical request instead.
            client.post("https://legacy.example/mcp") {
                setBody("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
                declarations.mark(this)
            }
            listing.cancelAndJoin()
            client.post("https://legacy.example/mcp") {
                setBody("""{"jsonrpc":"2.0","id":3,"method":"tools/call"}""")
                declarations.mark(this)
            }
            assertEquals(3, sends)
            assertEquals(2, budget.snapshot().used)
        } finally {
            declarations.initializationComplete()
            client.close()
        }
    }
}
