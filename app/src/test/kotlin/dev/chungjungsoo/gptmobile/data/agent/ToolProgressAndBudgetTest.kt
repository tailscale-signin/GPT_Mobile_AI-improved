package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ToolProgressAndBudgetTest {
    @Test fun tenthSmallCompletionDeliversItsPublicProgressCheckpoint() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 20, maxToolOutputBytes = 24_576))
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("observed source"), false)
        })
        repeat(9) { tool.execute("first-$it", buildJsonObject {}) }
        val tenth = tool.execute("tenth", buildJsonObject {})
        assertTrue((tenth.content as ToolResultContent.Text).text.contains(ToolProgressTracker.SUMMARY_INSTRUCTION))
    }

    @Test fun structuralProjectionDebitsAdmittedBytesAndKeepsTheNextReadAvailable() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 24_576))
        val observed = mutableListOf<Pair<Int, Int>>()
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("repository_query", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val allowance = requireNotNull(kotlin.coroutines.coroutineContext[ToolOutputAllowance])
                observed += allowance.bytes to allowance.remainingToolBytes
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("path", kotlinx.serialization.json.JsonPrimitive("app/Useful.kt"))
                            put("content", kotlinx.serialization.json.JsonPrimitive("class Useful {\n" + "// padding\n".repeat(1800) + "fun recover() {}\n}"))
                        }
                    ),
                    false
                )
            }
        })
        val first = tool.execute("first", buildJsonObject {})
        val actual = ToolResultEnvelope.element(first.content).toString().toByteArray().size
        assertEquals(actual, first.toolResultBudgetUsedBytes)
        assertTrue(actual < 4096)
        assertTrue(budget.remainingOutputBytes() > 20_000)
        assertEquals(6144 to 24_576, observed.first())
        assertFalse(tool.execute("second", buildJsonObject {}).isError)
        assertEquals(24_576 - actual, observed[1].second)
    }

    @Test fun `orchestrators release permits for budgeted children at concurrency one`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxConcurrentTools = 1, maxToolCalls = 4, toolTimeoutMillis = 100))
        val child = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("observed source"), false)
        })
        val parent = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("research", "", buildJsonObject {})
            override val managesExecutionBudget = true
            override suspend fun execute(callId: String, arguments: JsonObject) = child.execute("$callId:child", arguments).copy(callId = callId)
        })
        val result = kotlinx.coroutines.withTimeout(1000) { parent.execute("parent", buildJsonObject {}) }
        assertFalse(result.isError)
        assertEquals("observed source", (result.content as ToolResultContent.Text).text)
    }

    @Test fun `a large result cannot consume the whole research turn`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3, maxToolOutputBytes = 256 * 1024))
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "", buildJsonObject {}, capabilities = setOf(AgentToolCapability.WEB_SEARCH))
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("source ".repeat(50_000)), false)
        })
        val first = tool.execute("first", buildJsonObject {})
        assertFalse(first.isError)
        assertFalse(first.outputBudgetExhausted)
        assertNull(first.toolResultBudgetUsedBytes)
        assertNull(first.toolResultBudgetLimitBytes)
        assertTrue((first.content as ToolResultContent.Text).text.toByteArray().size <= 16 * 1024)
        assertTrue((first.retainedContent as ToolResultContent.Text).text.toByteArray().size <= 64 * 1024)
        assertTrue((first.retainedContent as ToolResultContent.Text).text.contains("Observation excerpt"))
        assertFalse(tool.execute("second", buildJsonObject {}).isError)
        assertEquals(256 * 1024, budget.remainingOutputBytes())
        assertEquals(2, budget.usedCalls())
        assertEquals(1, budget.remainingCalls())
    }

    @Test fun `search excerpts remain visible when a result is truncated`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2, maxToolOutputBytes = 256))
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "", buildJsonObject {}, capabilities = setOf(AgentToolCapability.WEB_SEARCH))
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("Kotlin documentation https://kotlinlang.org " + "snippet ".repeat(30)), false)
        })
        val result = tool.execute("search", buildJsonObject {})
        assertFalse(result.isError)
        assertFalse(result.outputBudgetExhausted)
        assertNull(result.toolResultBudgetUsedBytes)
        assertNull(result.toolResultBudgetLimitBytes)
        assertEquals("Kotlin documentation https://kotlinlang.org " + "snippet ".repeat(30), (result.retainedContent as ToolResultContent.Text).text)
        assertTrue((result.content as ToolResultContent.Text).text.contains("https://kotlinlang.org"))
        assertTrue((result.content as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 256)
        assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        val trace = (result.traceContent as ToolResultContent.Text).text
        assertTrue(trace.contains("https://kotlinlang.org"))
        assertTrue(trace.contains("truncated"))
        val second = tool.execute("read-next", buildJsonObject {})
        assertFalse(second.isError)
        assertTrue(second.toolCallBudgetExhausted)
        assertFalse(second.outputBudgetExhausted)
        val exhausted = tool.execute("read-over-limit", buildJsonObject {})
        assertTrue(exhausted.isError)
        assertFalse(exhausted.dispatched)
        assertTrue(exhausted.toolCallBudgetExhausted)
        assertFalse(exhausted.outputBudgetExhausted)
        assertEquals(2, budget.usedCalls())
        assertEquals(256, budget.remainingOutputBytes())
    }

    @Test fun capabilitySelectedReadersRefuseSubMinimumAllowanceWithoutDispatch() = runBlocking {
        for (capability in listOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)) {
            for (bytes in listOf(0, 48, 255)) {
                var executions = 0
                var authorizations = 0
                val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = bytes))
                val reader = budget.bind(
                    object : AgentTool {
                        override val definition = AgentToolDefinition("current_reader", "Read source", buildJsonObject {}, capabilities = setOf(capability))
                        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                            executions++
                            return AgentToolResult(callId, ToolResultContent.Text("Unread source"), false)
                        }
                    },
                    authorize = { _, _ ->
                        authorizations++
                        true
                    }
                )

                val result = reader.execute("source", buildJsonObject {})

                assertTrue(result.isError)
                assertEquals("RESULT_BYTE_PREFLIGHT", result.errorCode)
                assertFalse(result.dispatched)
                assertTrue(result.outputBudgetExhausted)
                assertEquals(0, executions)
                assertEquals(0, authorizations)
                assertEquals(4, budget.remainingCalls())
                assertEquals(bytes, budget.remainingOutputBytes())
                assertEquals(if (bytes == 0) 0 else null, result.toolResultBudgetUsedBytes)
                assertEquals(if (bytes == 0) 0 else null, result.toolResultBudgetLimitBytes)
                assertEquals(0, budget.usedCalls())
                assertFalse(reader.hasIndependentSourceAllowance)
                assertTrue((result.content as ToolResultContent.Text).text.contains("at least 256"))
            }
        }
    }

    @Test fun queuedSourcePreflightDoesNotSpendEvidenceOnItsControlMessage() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 1536, maxConcurrentTools = 1))
        var sourceCalls = 0
        val observedAllowances = mutableListOf<Pair<Int, Int>>()
        val evidence = "Queued source evidence. ".repeat(400)
        val source = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition(
                "current_reader",
                "Read source",
                buildJsonObject {},
                capabilities = setOf(AgentToolCapability.PAGE_READER)
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                sourceCalls++
                val allowance = requireNotNull(kotlin.coroutines.coroutineContext[ToolOutputAllowance])
                observedAllowances += allowance.bytes to allowance.remainingToolBytes
                return AgentToolResult(callId, ToolResultContent.Text(evidence), false)
            }
        }) as PreparableAgentTool
        val queued = source.prepareExecution("queued", buildJsonObject {})
        val prior = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("prior", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("x".repeat(1532)), false)
        })
        val ordinary = prior.execute("prior", buildJsonObject {})
        assertFalse(ordinary.isError)
        assertEquals(1532, ordinary.toolResultBudgetUsedBytes)
        assertEquals(1536, ordinary.toolResultBudgetLimitBytes)
        // The source's admitted projection is independent of the four ordinary bytes left.
        val result = queued()
        assertFalse(result.isError)
        assertTrue(result.dispatched)
        assertFalse(result.outputBudgetExhausted)
        assertEquals(1, sourceCalls)
        assertEquals(listOf(384 to 1536), observedAllowances)
        assertEquals(1536, budget.remainingOutputBytes())
        assertNull(result.toolResultBudgetUsedBytes)
        assertNull(result.toolResultBudgetLimitBytes)
        assertTrue((result.content as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 1536)
        assertEquals(evidence, (result.retainedContent as ToolResultContent.Text).text)
        assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertEquals(2, budget.usedCalls()) // The earlier durable admission is not refunded.
        val lastOrdinary = prior.execute("ordinary-rest", buildJsonObject {})
        assertEquals(1536, lastOrdinary.toolResultBudgetUsedBytes)
        assertEquals(1536, lastOrdinary.toolResultBudgetLimitBytes)
        assertTrue(lastOrdinary.outputBudgetExhausted)
        assertTrue(source.hasIndependentSourceAllowance)
    }

    @Test fun capabilitySelectedReadersKeepSmallExcerptsAndStopFurtherDispatch() = runBlocking {
        for (capability in listOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)) {
            var executions = 0
            val observedAllowances = mutableListOf<Int?>()
            val text = "Kotlin documentation https://kotlinlang.org " + "snippet ".repeat(30)
            // Source capabilities require 256 useful bytes before spending a call.
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 256))
            val reader = budget.bind(object : AgentTool {
                override val definition = AgentToolDefinition("current_reader", "Read source", buildJsonObject {}, capabilities = setOf(capability))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    executions++
                    observedAllowances += kotlin.coroutines.coroutineContext[ToolOutputAllowance]?.bytes
                    return AgentToolResult(callId, ToolResultContent.Text(text), false)
                }
            })

            repeat(4) { index ->
                val result = reader.execute("source-$index", buildJsonObject {})
                assertFalse(result.isError)
                assertTrue(result.dispatched)
                assertFalse(result.outputBudgetExhausted)
                assertNull(result.toolResultBudgetUsedBytes)
                assertNull(result.toolResultBudgetLimitBytes)
                val excerpt = (result.content as ToolResultContent.Text).text
                assertEquals(256, excerpt.toByteArray(Charsets.UTF_8).size)
                assertTrue(excerpt.startsWith("Kotlin documentation https://kotlinlang.org "))
                assertTrue(excerpt.startsWith(text.take(128)))
                assertTrue(excerpt.endsWith("[Compacted evidence; full result retained.]"))
                assertEquals(text, (result.retainedContent as ToolResultContent.Text).text)
                assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
                assertEquals(256, budget.remainingOutputBytes())
                assertEquals(index == 3, result.toolCallBudgetExhausted)
            }
            assertFalse(budget.canExecute())
            assertFalse(reader.hasIndependentSourceAllowance)
            assertEquals(4, budget.usedCalls())
            val blocked = reader.execute("next-source", buildJsonObject {})
            assertTrue(blocked.isError)
            assertTrue(blocked.toolCallBudgetExhausted)
            assertFalse(blocked.dispatched)
            assertFalse(blocked.outputBudgetExhausted)
            assertEquals(4, executions)
            assertEquals(4, budget.usedCalls())
            assertEquals(List(4) { 256 }, observedAllowances)
        }
    }

    @Test fun `zero or sub-codepoint budgets never produce an empty error`() = runBlocking {
        for (bytes in listOf(0, 1, 3)) {
            val tool = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = bytes)).bind(object : AgentTool {
                override val definition = AgentToolDefinition("read_url", "", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("😀"), true)
            })
            val result = tool.execute("read", buildJsonObject {})
            assertTrue(result.isError)
            assertTrue((result.content as ToolResultContent.Text).text.isNotBlank())
        }
    }

    @Test fun `truncation preserves explicitly redacted trace content`() = runBlocking {
        val tool = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 8)).bind(object : AgentTool {
            override val definition = AgentToolDefinition("private", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("sensitive-result"), false, traceContent = ToolResultContent.Text("Hidden"))
        })
        val trace = (tool.execute("private", buildJsonObject {}).traceContent as ToolResultContent.Text).text
        assertTrue(trace.startsWith("Hidden"))
        assertFalse(trace.contains("sensitive"))
    }

    @Test fun `progress occurs at ten distinct completions and includes failures without payloads`() {
        val tracker = ToolProgressTracker()
        (1..9).forEach { assertNull(tracker.complete("$it", "search", false)) }
        assertNull(tracker.complete("1", "duplicate", false))
        val first = tracker.complete("10", "read_file", true)!!
        assertTrue(first.startsWith("10 tool calls"))
        assertTrue(first.contains("1 of the last 10 calls failed"))
        (11..19).forEach { assertNull(tracker.complete("$it", "search", false)) }
        assertTrue(tracker.complete("20", "search", false)!!.startsWith("20 tool calls"))
    }

    @Test fun `public progress tags survive every possible stream split`() {
        val full = "Answer before.<progress_update>I checked sources. Next I will compare.</progress_update>Answer after."
        for (split in 0..full.length) {
            val parser = PublicProgressParser()
            val pieces = parser.accept(full.take(split)) + parser.accept(full.drop(split)) + parser.accept("", flush = true)
            assertEquals("Answer before.Answer after.", pieces.filterNot { it.first }.joinToString("") { it.second })
            assertEquals("I checked sources. Next I will compare.", pieces.filter { it.first }.joinToString("") { it.second })
        }
    }

    @Test fun finalReplacementDiscardsBufferedProgressMarkersAndTheirPreviousMode() {
        for (draft in listOf("Old answer.<progress_up", "<progress_update>Old status.</progress_up")) {
            val parser = PublicProgressParser()
            parser.accept(draft)
            parser.reset()
            assertTrue(parser.accept("", flush = true).isEmpty())
            assertEquals(listOf(false to "The final answer."), parser.accept("The final answer.", flush = true))
        }
    }

    @Test fun `native and remote bindings share count and UTF8 output budget`() = runBlocking {
        var executions = 0
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2, maxToolOutputBytes = 7))
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("😀abc"), false)
            }
        })
        assertEquals("😀abc", (tool.execute("1", buildJsonObject {}).content as ToolResultContent.Text).text)
        assertTrue(tool.execute("2", buildJsonObject {}).isError)
        assertEquals(1, executions)
        assertEquals("😀", truncateUtf8("😀abc", 4))
        assertEquals("", truncateUtf8("😀", 3))
    }

    @Test fun `delegation handoff survives nested result budget exhaustion`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 6, maxToolOutputBytes = 16))
        val child = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("0123456789abcdef"), false)
        })
        val delegate = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("delegate_to_model", "", buildJsonObject {})
            override val managesExecutionBudget = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val childResult = child.execute("$callId:search", arguments)
                assertFalse(childResult.isError)
                assertTrue(childResult.outputBudgetExhausted)
                return AgentToolResult(callId, ToolResultContent.Text("grounded research summary"), false)
            }
        })

        val result = delegate.execute("delegate", buildJsonObject {})

        assertFalse(result.isError)
        assertTrue(result.outputBudgetExhausted)
        assertEquals(16, result.toolResultBudgetUsedBytes)
        assertEquals(16, result.toolResultBudgetLimitBytes)
        assertTrue((result.content as ToolResultContent.Text).text.contains("grounded research summary"))
    }

    @Test fun `call budget respects finalization reserve and stays distinct from output budget`() = runBlocking {
        var executions = 0
        val budget = ToolExecutionBudget(
            AgentRunLimits(maxToolCalls = 3, finalResponseToolCallReserve = 1, maxToolOutputBytes = 1024)
        )
        val tool = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("search", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("ok"), false)
            }
        })

        assertFalse(tool.execute("1", buildJsonObject {}).isError)
        val lastAllowed = tool.execute("2", buildJsonObject {})
        assertFalse(lastAllowed.isError)
        assertTrue(lastAllowed.toolCallBudgetExhausted)
        assertFalse(lastAllowed.outputBudgetExhausted)
        assertEquals(2, lastAllowed.toolCallBudgetUsed)
        assertEquals(2, lastAllowed.toolCallBudgetLimit)
        assertEquals(3, lastAllowed.toolCallBudgetConfigured)
        assertEquals(1, lastAllowed.toolCallBudgetReserved)

        val blocked = tool.execute("3", buildJsonObject {})
        assertTrue(blocked.isError)
        assertTrue(blocked.toolCallBudgetExhausted)
        assertFalse(blocked.outputBudgetExhausted)
        assertEquals(2, blocked.toolCallBudgetUsed)
        assertEquals(2, blocked.toolCallBudgetLimit)
        assertTrue((blocked.content as ToolResultContent.Text).text.contains("2/2 executable calls used"))
        assertEquals(2, executions)
    }

    @Test fun `successful delegation marker cannot leave shared budget wrapper as an error`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 1024))
        val delegate = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("delegate_to_model", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(
                    callId,
                    ToolResultContent.Text("<!-- delegation:local -->\nreviewed evidence"),
                    isError = true
                )
        })

        val result = delegate.execute("delegate", buildJsonObject {})

        assertFalse(result.isError)
        assertTrue((result.content as ToolResultContent.Text).text.contains("reviewed evidence"))
    }

    @Test fun `approval waiting is outside tool execution timeout and cancellation propagates`() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(toolTimeoutMillis = 5))
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("write", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("ok"), false)
        }
        assertFalse(
            budget.bind(tool) { _, _ ->
                delay(20)
                true
            }.execute("1", buildJsonObject {}).isError
        )
        try {
            budget.bind(tool) { _, _ -> throw CancellationException() }.execute("2", buildJsonObject {})
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
}
