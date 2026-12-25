package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SharedToolCallBrokerTest {
    @Test fun sharedReadRechecksCurrentPermissionBeforeReturning() = runTest {
        val broker = SharedToolCallBroker()
        var allowed = true
        var reads = 0
        val tool = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("fixture", "Read fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                reads++
                return AgentToolResult(callId, ToolResultContent.Text("saved"), false)
            }
        }
        val wrapped = broker.wrap("turn", "fixture", true, tool) { allowed }
        wrapped.execute("first", buildJsonObject {})
        allowed = false
        val denied = runCatching { wrapped.execute("second", buildJsonObject {}) }.exceptionOrNull()
        assertTrue(denied is SecurityException)
        assertEquals(1, reads)
    }

    @Test fun pageResponsesWithoutReusableHttpPolicyAreNotRetained() = runTest {
        val broker = SharedToolCallBroker(wallMillis = { 100_000L })
        var reads = 0
        suspend fun read(id: String) = broker.executeShared("turn", "builtin:read_url", id, buildJsonObject {}) {
            reads++
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "read")
                        put("url", "https://example.com/page")
                        put("truncated", false)
                        put("httpCache", dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(mapOf("cache-control" to "no-store"), 100_000L))
                    }
                ),
                false
            )
        }
        read("first")
        read("second")
        assertEquals(2, reads)
        assertEquals(0, broker.retention().entries)
    }

    @Test fun freshPageResponsesReuseWithinTheirHttpLifetime() = runTest {
        val broker = SharedToolCallBroker(wallMillis = { 100_000L })
        var reads = 0
        suspend fun read(id: String) = broker.executeShared("turn", "builtin:read_url", id, buildJsonObject {}) {
            reads++
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "read")
                        put("url", "https://example.com/page")
                        put("truncated", false)
                        put("httpCache", dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(mapOf("cache-control" to "max-age=60"), 100_000L))
                    }
                ),
                false
            )
        }
        read("first")
        assertTrue(read("second").sharedResult)
        assertEquals(1, reads)
    }

    @Test fun coordinatedPressureEvictsIdleResultsWithoutCancelingTheSharedPhysicalRead() = runTest {
        val broker = SharedToolCallBroker()
        var reads = 0
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        broker.executeShared("turn", "idle", "idle", buildJsonObject {}) { AgentToolResult("idle", ToolResultContent.Text("cached"), false) }
        val first = async {
            broker.executeShared("turn", "active", "first", buildJsonObject {}) {
                reads++
                started.complete(Unit)
                finish.await()
                AgentToolResult("first", ToolResultContent.Text("retained result"), false)
            }
        }
        started.await()
        val second = async { broker.executeShared("turn", "active", "second", buildJsonObject {}) { error("one physical read") } }
        runCurrent()
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("regression_test", force = true)
        assertEquals(0, broker.retention().entries)
        finish.complete(Unit)
        assertEquals(ToolResultContent.Text("retained result"), first.await().content)
        assertEquals(ToolResultContent.Text("retained result"), second.await().content)
        assertEquals(1, reads)
    }

    private class HeldDispatcher : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pending.addLast(block)
        }

        fun runNext() {
            checkNotNull(pending.pollFirst()).run()
        }

        fun drain() {
            while (pending.isNotEmpty()) runNext()
        }
    }

    @Test
    fun `completed result expires before delayed subscribers resume without losing their delivery`() = runBlocking {
        var clock = 0L
        var executions = 0
        val broker = SharedToolCallBroker(ttlMillis = 10, nowMillis = { clock })
        val dispatcher = HeldDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val owner = scope.async {
            broker.executeShared("turn", "read", "owner", buildJsonObject {}) {
                executions++
                AgentToolResult("owner", ToolResultContent.Text("original"), false)
            }
        }
        try {
            dispatcher.runNext() // Subscribe, then suspend while the physical producer is queued.
            dispatcher.runNext() // Complete the producer while keeping its first subscriber's delivery queued.
            assertFalse(owner.isCompleted)
            clock = 11
            val late = broker.executeShared("turn", "read", "late", buildJsonObject {}) {
                executions++
                AgentToolResult("late", ToolResultContent.Text("fresh"), false)
            }
            assertEquals(ToolResultContent.Text("fresh"), late.content)
            assertFalse(late.sharedResult)
            assertEquals(2, executions)
        } finally {
            dispatcher.drain()
            scope.cancel()
            assertEquals(ToolResultContent.Text("original"), owner.await().content)
        }
    }

    @Test
    fun `aggregate byte bound evicts least recently used idle result`() = runTest {
        val broker = SharedToolCallBroker(maxResultBytes = 4096, maxRetainedBytes = 6200)
        val calls = mutableMapOf<String, Int>()
        suspend fun read(id: String) = broker.executeShared("scope", id, id, buildJsonObject {}) {
            calls[id] = (calls[id] ?: 0) + 1
            AgentToolResult(id, ToolResultContent.Text("x".repeat(1000)), false)
        }
        read("one")
        read("two")
        read("one")
        read("tri")
        assertEquals(2, broker.retention().entries)
        assertTrue(broker.retention().bytes <= 6200)
        read("one")
        assertEquals(1, calls["one"])
        read("two")
        assertEquals(2, calls["two"])
    }

    @Test
    fun `large retained body or metadata is delivered but never cached`() = runTest {
        val broker = SharedToolCallBroker(maxResultBytes = 2048, maxRetainedBytes = 4096)
        val bodies = listOf(
            AgentToolResult("id", ToolResultContent.Text("small"), false, retainedContent = ToolResultContent.Text("x".repeat(2000))),
            AgentToolResult("id", ToolResultContent.Text("small"), false, executionReceipt = buildJsonObject { put("receipt", "x".repeat(2000)) }),
            AgentToolResult("id", ToolResultContent.Text("small"), false, assistMetadata = listOf(buildJsonObject { put("metadata", "x".repeat(2000)) }))
        )
        var executions = 0
        for ((index, body) in bodies.withIndex()) {
            repeat(2) {
                val actual = broker.executeShared("scope", "$index", "id", buildJsonObject {}) {
                    executions++
                    body
                }
                assertEquals(body.content, actual.content)
                assertEquals(body.retainedContent, actual.retainedContent)
                assertEquals(body.executionReceipt, actual.executionReceipt)
            }
        }
        assertEquals(6, executions)
        assertEquals(0L, broker.retention().bytes)
    }

    @Test
    fun `memory pressure evicts idle data but preserves in flight sharing and retirement`() = runTest {
        val broker = SharedToolCallBroker()
        val released = CompletableDeferred<Unit>()
        var executions = 0
        suspend fun read(id: String) = broker.executeShared("scope", id, id, buildJsonObject {}) {
            executions++
            if (id == "active") released.await()
            AgentToolResult(id, ToolResultContent.Text("result"), false)
        }
        read("idle")
        val first = async { read("active") }
        runCurrent()
        broker.trimMemory()
        val second = async { read("active") }
        runCurrent()
        assertEquals(2, executions)
        assertEquals(0L, broker.retention().bytes)
        released.complete(Unit)
        assertEquals(first.await().content, second.await().content)
        assertEquals(0, broker.retention().entries)
        read("active")
        assertEquals(3, executions)
    }

    @Test
    fun `expired results release accounting without new requests`() = runTest {
        var clock = 0L
        val broker = SharedToolCallBroker(ttlMillis = 10, nowMillis = { clock })
        broker.executeShared("scope", "read", "id", buildJsonObject {}) { AgentToolResult("id", ToolResultContent.Text("result"), false) }
        assertTrue(broker.retention().bytes > 0)
        clock = 10
        assertEquals(0L, broker.retention().bytes)
        assertEquals(0, broker.retention().entries)
    }

    @Test
    fun `identical concurrent calls execute once and preserve each model call id`() = runBlocking {
        val broker = SharedToolCallBroker()
        val executions = AtomicInteger()

        val results = coroutineScope {
            listOf("call-a", "call-b", "call-c").map { callId ->
                async {
                    broker.executeShared(
                        scopeId = "chat:7:turn:42",
                        toolIdentity = "builtin:device_location",
                        callId = callId,
                        arguments = buildJsonObject {}
                    ) {
                        executions.incrementAndGet()
                        delay(30)
                        AgentToolResult(
                            callId = callId,
                            content = ToolResultContent.Text("43.67,-79.30"),
                            isError = false
                        )
                    }
                }
            }.map { it.await() }
        }

        assertEquals(1, executions.get())
        assertEquals(listOf("call-a", "call-b", "call-c"), results.map { it.callId })
        assertEquals(1, results.map { it.content }.distinct().size)
    }

    @Test
    fun `canonical argument ordering shares the same read request`() = runBlocking {
        val broker = SharedToolCallBroker()
        val executions = AtomicInteger()

        val firstArguments = buildJsonObject {
            put("query", "restaurants nearby")
            put("radius", 1500)
        }
        val reorderedArguments = buildJsonObject {
            put("radius", 1500)
            put("query", "restaurants nearby")
        }

        broker.executeShared("scope", "builtin:web_search", "first", firstArguments) {
            executions.incrementAndGet()
            AgentToolResult("first", ToolResultContent.Text("result"), false)
        }
        broker.executeShared("scope", "builtin:web_search", "second", reorderedArguments) {
            executions.incrementAndGet()
            AgentToolResult("second", ToolResultContent.Text("duplicate"), false)
        }

        assertEquals(1, executions.get())
    }

    @Test
    fun `different arguments or turns execute independently`() = runBlocking {
        val broker = SharedToolCallBroker()
        val executions = AtomicInteger()

        suspend fun execute(scope: String, radius: Int, callId: String) {
            broker.executeShared(
                scopeId = scope,
                toolIdentity = "builtin:web_search",
                callId = callId,
                arguments = buildJsonObject { put("radius", radius) }
            ) {
                executions.incrementAndGet()
                AgentToolResult(callId, ToolResultContent.Text("radius=$radius"), false)
            }
        }

        execute("chat:7:turn:42", 1000, "one")
        execute("chat:7:turn:42", 2000, "two")
        execute("chat:7:turn:43", 1000, "three")

        assertEquals(3, executions.get())
    }

    @Test
    fun `nested objects and escaped keys share without changing array order`() = runTest {
        val broker = SharedToolCallBroker()
        val arguments = Json.parseToJsonElement(
            """{"quote\"\n\u0000\\": {"b": 2, "a": 1}, "items": [{"y": 2, "x": 1}, 3]}"""
        ) as kotlinx.serialization.json.JsonObject
        val reordered = Json.parseToJsonElement(
            """{"items": [{"x": 1, "y": 2}, 3], "quote\"\n\u0000\\": {"a": 1, "b": 2}}"""
        ) as kotlinx.serialization.json.JsonObject
        val executions = AtomicInteger()

        for ((index, value) in listOf(arguments, reordered).withIndex()) {
            broker.executeShared("scope", "tool", "$index", value) {
                executions.incrementAndGet()
                AgentToolResult("$index", ToolResultContent.Text("result"), false)
            }
        }
        assertEquals(1, executions.get())

        val reversedArray = Json.parseToJsonElement(
            """{"items": [3, {"x": 1, "y": 2}], "quote\"\n\u0000\\": {"a": 1, "b": 2}}"""
        ) as kotlinx.serialization.json.JsonObject
        broker.executeShared("scope", "tool", "different", reversedArray) {
            executions.incrementAndGet()
            AgentToolResult("different", ToolResultContent.Text("different"), false)
        }
        assertEquals(2, executions.get())
    }

    @Test
    fun `long running call stays shared and ttl starts when its result arrives`() = runTest {
        var now = 0L
        val broker = SharedToolCallBroker(ttlMillis = 30_000, nowMillis = { now })
        val release = CompletableDeferred<Unit>()
        val executions = AtomicInteger()
        val owner = async {
            broker.executeShared("scope", "tool", "owner", buildJsonObject {}) {
                executions.incrementAndGet()
                release.await()
                AgentToolResult("owner", ToolResultContent.Text("fresh"), false)
            }
        }
        runCurrent()
        now = 40_000
        val follower = async {
            broker.executeShared("scope", "tool", "follower", buildJsonObject {}) {
                executions.incrementAndGet()
                AgentToolResult("follower", ToolResultContent.Text("duplicate"), false)
            }
        }
        runCurrent()
        assertEquals(1, executions.get())
        release.complete(Unit)
        assertEquals(owner.await().content, follower.await().content)
        assertEquals("follower", follower.await().callId)

        now = 69_999
        val cached = broker.executeShared("scope", "tool", "cached", buildJsonObject {}) {
            error("Result should remain cached for 30 seconds after completion")
        }
        assertEquals("cached", cached.callId)
        now = 70_000
        broker.executeShared("scope", "tool", "fresh", buildJsonObject {}) {
            executions.incrementAndGet()
            AgentToolResult("fresh", ToolResultContent.Text("updated"), false)
        }
        assertEquals(2, executions.get())
    }

    @Test
    fun `canceling first subscriber preserves one producer for surviving follower`() = runTest {
        val broker = SharedToolCallBroker()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val owner = async {
            broker.executeShared("scope", "tool", "owner", buildJsonObject {}) {
                calls++
                release.await()
                AgentToolResult("owner", ToolResultContent.Text("survived"), false)
            }
        }
        runCurrent()
        val follower = async {
            broker.executeShared("scope", "tool", "follower", buildJsonObject {}) { error("Do not repeat the physical request") }
        }
        runCurrent()
        owner.cancelAndJoin()
        assertTrue(follower.isActive)
        release.complete(Unit)
        assertEquals(ToolResultContent.Text("survived"), follower.await().content)
        assertEquals("follower", follower.await().callId)
        assertEquals(1, calls)
    }

    @Test
    fun `last subscriber cancellation joins physical cleanup and permits fresh execution`() = runTest {
        val broker = SharedToolCallBroker()
        var cleaned = false
        val owner = async {
            broker.executeShared("scope", "tool", "owner", buildJsonObject {}) {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    cleaned = true
                }
            }
        }
        runCurrent()
        owner.cancelAndJoin()
        assertTrue(cleaned)
        assertEquals(
            "next",
            broker.executeShared("scope", "tool", "next", buildJsonObject {}) {
                AgentToolResult("next", ToolResultContent.Text("fresh"), false)
            }.callId
        )
    }

    @Test
    fun `canceling a follower does not cancel the shared execution`() = runTest {
        val broker = SharedToolCallBroker()
        val release = CompletableDeferred<Unit>()
        val owner = async {
            broker.executeShared("scope", "tool", "owner", buildJsonObject {}) {
                release.await()
                AgentToolResult("owner", ToolResultContent.Text("result"), false)
            }
        }
        runCurrent()
        val follower = async {
            broker.executeShared("scope", "tool", "follower", buildJsonObject {}) {
                error("Follower must share the running execution")
            }
        }
        runCurrent()
        follower.cancelAndJoin()
        assertTrue(owner.isActive)
        release.complete(Unit)
        assertEquals("owner", owner.await().callId)
    }

    @Test
    fun `completed cache pressure evicts old results without duplicating an active read`() = runTest {
        var now = 0L
        val broker = SharedToolCallBroker(nowMillis = { now })
        val release = CompletableDeferred<Unit>()
        val pending = async {
            broker.executeShared("scope", "tool", "owner", buildJsonObject { put("key", -1) }) {
                release.await()
                AgentToolResult("owner", ToolResultContent.Text("pending"), false)
            }
        }
        runCurrent()
        var calls = 0
        suspend fun read(key: Int, id: String): AgentToolResult =
            broker.executeShared("scope", "tool", id, buildJsonObject { put("key", key) }) {
                calls++
                AgentToolResult(id, ToolResultContent.Text("result-$key"), false)
            }

        repeat(40) { key ->
            now++
            read(key, "first-$key")
        }
        val follower = async {
            broker.executeShared("scope", "tool", "follower", buildJsonObject { put("key", -1) }) {
                error("Cache pressure must not duplicate the active request")
            }
        }
        runCurrent()
        assertTrue(pending.isActive)
        release.complete(Unit)
        assertEquals(pending.await().content, follower.await().content)
        assertEquals("follower", follower.await().callId)
        assertEquals("recent", read(39, "recent").callId)
        assertEquals(40, calls)
        read(0, "evicted")
        assertEquals(41, calls)
    }

    @Test
    fun `a backward clock does not extend cached result validity`() = runTest {
        var now = 1000L
        val broker = SharedToolCallBroker(nowMillis = { now })
        broker.executeShared("scope", "tool", "first", buildJsonObject {}) {
            AgentToolResult("first", ToolResultContent.Text("old"), false)
        }
        now = 999L
        val fresh = broker.executeShared("scope", "tool", "second", buildJsonObject {}) {
            AgentToolResult("second", ToolResultContent.Text("fresh"), false)
        }
        assertEquals(ToolResultContent.Text("fresh"), fresh.content)
    }

    @Test
    fun `failed results are retried instead of cached`() = runTest {
        val broker = SharedToolCallBroker()
        val first = broker.executeShared("scope", "tool", "first", buildJsonObject {}) {
            AgentToolResult("first", ToolResultContent.Text("temporary failure"), true)
        }
        val retry = broker.executeShared("scope", "tool", "retry", buildJsonObject {}) {
            AgentToolResult("retry", ToolResultContent.Text("recovered"), false)
        }
        assertTrue(first.isError)
        assertEquals(ToolResultContent.Text("recovered"), retry.content)
    }
}
