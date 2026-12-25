package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolBatchCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolCallBudgetCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolOutputBudgetScope
import dev.chungjungsoo.gptmobile.data.agent.ToolReplaySafety
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.exhaustsRunOutputBudget
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TrustedSearchRecoveryTest {
    private val arguments = buildJsonObject {
        put("query", "distributed storage consistency sources")
        put("maxResults", 1)
    }
    private fun engine(name: String, effect: ToolOperationEffect = ToolOperationEffect.READ_ONLY, action: suspend (String) -> AgentToolResult): ResolvedAgentTool {
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition(
                name,
                "Search",
                buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                    put("required", JsonArray(listOf(JsonPrimitive("query"))))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId)
        }
        return ResolvedAgentTool(MeasuredAgentTool(backend, operationEffect = effect), name, name, "web_search", name, operationEffect = effect)
    }
    private fun success(id: String, suffix: String) = AgentToolResult(id, ToolResultContent.Text("Title: Reliable source $suffix\nURL: https://example.org/$suffix\nDescription: Source evidence for consistency."), false)
    private fun unavailable(id: String) = AgentToolResult(id, ToolResultContent.Text("temporary resolver failure"), true, errorCode = "DNS_FAILED")
    private fun payload(result: AgentToolResult) = (result.content as ToolResultContent.Json).value as JsonObject

    @Test fun aggregatedOutputScopePreservesOrdinaryLimitsAndRunStopsDominate() = runBlocking {
        for (runStop in listOf(false, true)) {
            val ordinary = engine("ordinary-$runStop") {
                success(it, "ordinary-$runStop").copy(outputBudgetExhausted = true, outputBudgetScope = ToolOutputBudgetScope.ORDINARY_RESULTS)
            }
            val sibling = engine("sibling-$runStop") {
                success(it, "sibling-$runStop").copy(outputBudgetExhausted = runStop)
            }
            val result = MultiEngineSearchTool(listOf(ordinary, sibling)).execute("scope-$runStop", arguments)
            assertTrue(result.outputBudgetExhausted)
            assertEquals(if (runStop) ToolOutputBudgetScope.RUN else ToolOutputBudgetScope.ORDINARY_RESULTS, result.outputBudgetScope)
            assertEquals(runStop, result.exhaustsRunOutputBudget(independentSourceAvailable = true))
            assertTrue(result.exhaustsRunOutputBudget(independentSourceAvailable = false))
            assertTrue(payload(result).toString().contains("ordinary-$runStop"))
            assertTrue(payload(result).toString().contains("sibling-$runStop"))
        }
    }

    @Test fun trustedReadClassificationSurvivesSharingDisabledAndChildBudgetBinding() = runBlocking {
        val child = engine("local") { throw IOException("request unavailable", UnknownHostException("secret.invalid")) }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val first = aggregateWebSearch(listOf(child.copy(tool = budget.bind(child.tool))))
        val aggregate = aggregateWebSearch(first).single()
        assertEquals(ToolOperationEffect.READ_ONLY, aggregate.operationEffect)
        assertFalse(aggregate.shareableReadOnly)
        val bound = budget.bind(aggregate.tool)
        assertTrue(ToolReplaySafety.isReplayableRead(bound.definition.name, arguments, bound))
        val result = aggregate.tool.execute("read", arguments)
        assertNotEquals("DISPATCH_OUTCOME_UNKNOWN", result.errorCode)
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
        assertEquals(2, budget.usedCalls())
    }

    @Test fun onlyFailedReadMemberRetriesAndAllThreeAttemptsRemainCharged() = runBlocking {
        val good = AtomicInteger()
        val flaky = AtomicInteger()
        var saved: JsonObject? = null
        val durable = ToolCallBudgetCheckpoint("search-debt", { saved }, { saved = it })
        durable.initialize(3)
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3), durableCalls = durable)
        val tools = listOf(
            engine("good") {
                good.incrementAndGet()
                success(it, "stable")
            },
            engine("flaky") { if (flaky.incrementAndGet() == 1) unavailable(it) else success(it, "recovered") }
        )
        val result = aggregateWebSearch(tools.map { it.copy(tool = budget.bind(it.tool)) }, canExecute = budget::canExecute, remainingBytes = budget::remainingOutputBytes, budgetSnapshot = budget::snapshot).single().tool.execute("search", arguments)
        assertFalse(result.isError)
        assertEquals(1, good.get())
        assertEquals(2, flaky.get())
        assertEquals(3, budget.usedCalls())
        assertEquals(JsonPrimitive(3), result.executionReceipt?.get("attemptCount"))
        val raw = payload(result).toString()
        assertTrue(raw, "stable" in raw && "recovered" in raw && "originalErrorCode" in raw && "DNS_FAILED" in raw)
        assertEquals(3, ToolCallBudgetCheckpoint("search-debt", { saved }, { saved = it }).initialize(100))
        assertNull(durable.acquire(100))
    }

    @Test fun originalDeadlineAndCallCeilingPreventRecoveryWithoutLosingSuccess() = runBlocking {
        for (expired in listOf(false, true)) {
            var now = 0L
            val good = AtomicInteger()
            val failed = AtomicInteger()
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = if (expired) 3 else 2))
            val selected = listOf(
                engine("good-$expired") {
                    good.incrementAndGet()
                    success(it, "retained")
                },
                engine("bad-$expired") {
                    failed.incrementAndGet()
                    if (expired) now = 50_000_000L
                    unavailable(it)
                }
            )
            val aggregate = MultiEngineSearchTool(selected.map { it.copy(tool = budget.bind(it.tool)) }, canExecute = budget::canExecute, remainingBytes = budget::remainingOutputBytes, searchTimeoutMillis = 20, nanoTime = { now })
            val result = aggregate.execute("cap-$expired", arguments)
            assertEquals(1, good.get())
            assertEquals(1, failed.get())
            assertEquals(2, budget.usedCalls())
            assertFalse(result.isError)
            assertTrue(payload(result).toString().contains("retained"))
        }
    }

    @Test fun strongerChildReceiptsVetoTransientRecoveryAndRetainPartialSourcesAndDebt() = runBlocking {
        val cases = listOf(
            Triple("explicit-no-retry", buildJsonObject { put("retryable", false) }, false),
            Triple("request-replay-refused", buildJsonObject { put("request_replay_allowed", false) }, false),
            Triple("reconciliation", buildJsonObject { put("requires_reconciliation", true) }, true),
            Triple("domain-unknown", buildJsonObject { put("phase", "UNKNOWN_OUTCOME") }, true),
            Triple(
                "http2-body-complete-without-response",
                buildJsonObject {
                    put("phase", "UNKNOWN_OUTCOME")
                    put("request_body_completed", true)
                    put("response_started", false)
                    put("requires_reconciliation", true)
                    put("physical_attempt_id", "original-read-attempt")
                },
                true
            ),
            Triple("original-unknown", buildJsonObject { put("reconciliation_original_code", "DISPATCH_OUTCOME_UNKNOWN") }, true),
            Triple("domain-mutation", buildJsonObject { put("mutation", true) }, true),
            Triple("mutation-request-only", buildJsonObject { put("mutation_requests", 1) }, true),
            Triple(
                "accepted-mutation",
                buildJsonObject {
                    put("mutation_requests", 1)
                    put("accepted_mutations", 1)
                },
                true
            ),
            Triple(
                "future-observation",
                buildJsonObject {
                    put(
                        ObservedExecutionOutcome.FIELD,
                        buildJsonObject {
                            put("schema", ObservedExecutionOutcome.SCHEMA)
                            put("version", ObservedExecutionOutcome.VERSION + 1)
                            put("future_debt", "must-retain")
                        }
                    )
                },
                true
            )
        )
        for ((name, receipt, unresolved) in cases) {
            val goodCalls = AtomicInteger()
            val blockedCalls = AtomicInteger()
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
            val children = listOf(
                engine("saved-$name") {
                    goodCalls.incrementAndGet()
                    success(it, "kept-$name")
                },
                engine("blocked-$name") {
                    blockedCalls.incrementAndGet()
                    unavailable(it).copy(executionReceipt = receipt)
                }
            )
            val aggregate = aggregateWebSearch(children.map { it.copy(tool = budget.bind(it.tool)) }, canExecute = budget::canExecute, remainingBytes = budget::remainingOutputBytes, budgetSnapshot = budget::snapshot).single().tool
            val result = aggregate.execute("receipt-veto-$name", arguments)
            assertFalse(name, result.isError)
            assertEquals(name, 1, goodCalls.get())
            assertEquals(name, 1, blockedCalls.get())
            assertEquals(name, 2, budget.usedCalls())
            assertEquals(name, JsonPrimitive(2), result.executionReceipt?.get("attemptCount"))
            assertEquals(name, JsonPrimitive(false), result.executionReceipt?.get("retryable"))
            assertEquals(name, unresolved, result.executionReceipt?.get("requires_reconciliation") == JsonPrimitive(true))
            val body = payload(result)
            assertTrue(name, body.toString().contains("kept-$name"))
            assertEquals(name, JsonPrimitive(true), (body["merge"] as JsonObject)["partial"])
            val blocked = (body["engines"] as JsonArray).map { it as JsonObject }.single { it["callId"] == JsonPrimitive("receipt-veto-$name:engine:1") }
            val retained = blocked["receipt"] as JsonObject
            for ((key, value) in receipt) assertEquals("$name:$key", value, retained[key])
            assertNull(name, blocked["recovery"])
            val checkpoint = ToolBatchCheckpoint(null, "veto-$name")
            val call = ProviderEvent.ToolCall(result.callId, "web_search", arguments)
            checkpoint.enqueue(listOf(call))
            // Receipt settlement must survive a smaller presentation projection.
            // Full aggregate/child content retention is asserted immediately above.
            checkpoint.execute(call, replayableRead = true) { result.copy(content = ToolResultContent.Text("Retained partial source: kept-$name"), retainedContent = null) }
            assertEquals(name, !unresolved, checkpoint.tryReserveAnswerSynthesis("accepted-run"))
        }
    }

    @Test fun unknownMemberOrCallbackNeverAuthorizesAutomaticReadRecovery() = runBlocking {
        for (unknownCallback in listOf(false, true)) {
            var calls = 0
            val engines = listOf(
                engine("ambiguous-$unknownCallback", if (unknownCallback) ToolOperationEffect.READ_ONLY else ToolOperationEffect.UNKNOWN) {
                    calls++
                    unavailable(it)
                }
            )
            val tool = MultiEngineSearchTool(engines.map { it.copy(shareableReadOnly = true) }, afterSearch = if (unknownCallback) { _, _ -> JsonObject(emptyMap()) } else null)
            assertEquals(ToolOperationEffect.UNKNOWN, tool.operationEffect)
            tool.execute("ambiguous-$unknownCallback", arguments)
            assertEquals(1, calls)
        }
    }

    @Test fun typedCallbackEffectRejectsLegacyReadApprovalWhenUnknownOrMutating() = runBlocking {
        for (effect in listOf(ToolOperationEffect.UNKNOWN, ToolOperationEffect.MUTATION, ToolOperationEffect.VERIFIED_IDEMPOTENT_WRITE)) {
            var calls = 0
            val tool = MultiEngineSearchTool(
                listOf(
                    engine("callback-$effect") {
                        calls++
                        unavailable(it)
                    }
                ),
                afterSearch = { _, _ -> JsonObject(emptyMap()) },
                afterSearchReadOnly = true,
                afterSearchEffect = effect
            )
            assertEquals(ToolOperationEffect.UNKNOWN, tool.operationEffect)
            tool.execute("typed-callback-$effect", arguments)
            assertEquals(1, calls)
        }
    }

    @Test fun trustedReadCallbackRunsOnceAfterOnlyItsFailedChildRecovers() = runBlocking {
        var attempts = 0
        var callbacks = 0
        val tool = MultiEngineSearchTool(
            listOf(engine("callback-read") { if (++attempts == 1) unavailable(it) else success(it, "recovered") }),
            afterSearch = { _, _ ->
                callbacks++
                JsonObject(emptyMap())
            },
            afterSearchEffect = ToolOperationEffect.READ_ONLY
        )
        assertEquals(ToolOperationEffect.READ_ONLY, tool.operationEffect)
        assertFalse(tool.execute("callback-read", arguments).isError)
        assertEquals(2, attempts)
        assertEquals(1, callbacks)
    }

    @Test fun mixedTrustedAndUnknownChildrenRetainSuccessWithoutRetryingUnknownMember() = runBlocking {
        var unknownCalls = 0
        val tool = MultiEngineSearchTool(
            listOf(
                engine("mixed-good") { success(it, "kept") },
                engine("mixed-unknown", ToolOperationEffect.UNKNOWN) {
                    unknownCalls++
                    unavailable(it)
                }
            )
        )
        assertEquals(ToolOperationEffect.UNKNOWN, tool.operationEffect)
        val result = tool.execute("mixed", arguments)
        assertFalse(result.isError)
        assertEquals(1, unknownCalls)
        assertTrue(payload(result).toString().contains("kept"))
    }

    @Test fun capturedRollbackPolicyDeclinesRecoveryWithoutDiscardingSiblingEvidence() = runBlocking {
        var failures = 0
        val policy = SearchMergePolicy(recoverTransientReadMembers = false)
        val tool = MultiEngineSearchTool(
            listOf(
                engine("rollback-good") { success(it, "saved") },
                engine("rollback-failed") {
                    failures++
                    unavailable(it)
                }
            ),
            policy = policy
        )
        val result = tool.execute("rollback", arguments)
        assertFalse(result.isError)
        assertEquals(1, failures)
        assertTrue(payload(result).toString().contains("saved"))
        assertEquals(JsonPrimitive(2), result.executionReceipt?.get("attemptCount"))
    }

    @Test fun cancellationDoesNotBecomeRecoveryOrAnUnknownMutation() = runBlocking {
        var calls = 0
        val tool = MultiEngineSearchTool(
            listOf(
                engine("cancel") {
                    calls++
                    throw CancellationException("cancel")
                }
            )
        )
        try {
            tool.execute("cancel", arguments)
            fail("cancellation should propagate")
        } catch (_: CancellationException) { }
        assertEquals(1, calls)
    }

    @Test fun typedReadTimeoutKeepsSuccessfulSiblingWithoutGrantingReplay() = runBlocking {
        for (effect in ToolOperationEffect.entries) {
            val calls = AtomicInteger()
            val timedOut = engine("timeout", effect) { id ->
                calls.incrementAndGet()
                val failed = AgentToolResult(id, ToolResultContent.Text("timed out"), true, dispatched = true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN")
                if (effect == ToolOperationEffect.READ_ONLY) failed else ObservedExecutionOutcome.attach(failed, ToolOperationEffect.READ_ONLY)
            }
            val good = engine("healthy") { success(it, "retained") }
            val merged = MultiEngineSearchTool(listOf(timedOut, good)).execute("search", arguments)
            assertEquals(1, calls.get())
            assertTrue(payload(merged).toString().contains("https://example.org/retained"))
            assertEquals(effect.name, effect != ToolOperationEffect.READ_ONLY, SearchFailureRecovery.requiresReconciliation(merged))
        }
    }
}
