package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.provider.withProviderGenerationAdmission
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails
import dev.chungjungsoo.gptmobile.data.network.resolveOutputAllowance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewWaveSessionTest {
    private val base = "b".repeat(40)
    private val head = "a".repeat(40)
    private val task = "Review this branch.\nBaseline: $base"
    private val tools = listOf("github_context", "github_read").map { GitHubOperationTool.definition(it).copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "feature") }

    private suspend fun book(incomplete: Boolean = false, request: String = task, additionalTools: List<AgentToolDefinition> = emptyList(), binding: String = "wave", fileCount: Int = 4): GitHubEvidenceBook {
        val definitions = tools + additionalTools
        val book = GitHubEvidenceBook(binding, "owner/repo", "feature", definitions.mapTo(mutableSetOf()) { it.name }, now = { 1000L })
        book.retainTaskContract(request, 1, definitions, 16)
        suspend fun observe(id: String, arguments: JsonObject, data: JsonObject) {
            book.observe(ProviderEvent.ToolCall(id, "github_context", arguments), AgentToolResult(id, ToolResultContent.Json(data), false, dispatched = true))
        }
        observe(
            "status",
            buildJsonObject { put("action", "status") },
            buildJsonObject {
                put("branch", "feature")
                put("default_branch", "main")
                put("commit_sha", head)
            }
        )
        observe(
            "compare",
            buildJsonObject {
                put("action", "changes")
                put("base_sha", base)
                put("commit_sha", head)
                put("page", 1)
                put("per_page", 100)
            },
            buildJsonObject {
                put("base_sha", base)
                put("head_sha", head)
                put("files_total", if (incomplete) 1100 else fileCount)
                put("page", 1)
                put("per_page", 100)
                put("has_more", incomplete)
                put(
                    "files",
                    JsonArray(
                        (1..fileCount).map {
                            buildJsonObject {
                                put("filename", "src/File$it.kt")
                                put("status", "modified")
                                put("patch", "@@ -400,4 +500,5 @@")
                            }
                        }
                    )
                )
            }
        )
        return book
    }

    private fun completedWave(calls: List<ProviderEvent.ToolCall>) = AgentToolExchange(
        calls,
        calls.map { call ->
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("commit_sha", call.arguments.getValue("commit_sha"))
                        put("items", JsonArray(emptyList()))
                    }
                ),
                false,
                dispatched = true
            )
        }
    )

    private fun failedWave(calls: List<ProviderEvent.ToolCall>) = AgentToolExchange(
        calls,
        calls.map { call ->
            AgentToolResult(
                call.callId,
                ToolResultContent.Text("Name resolution failed"),
                true,
                errorCode = "DNS_RESOLUTION_FAILED",
                dispatched = true,
                executionReceipt = buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "READ_FAILED")
                    put("requires_reconciliation", false)
                    put("mutation_requests", 0)
                    put("accepted_mutations", 0)
                    put("rejected_mutations", 0)
                    put("unknown_mutations", 0)
                }
            )
        }
    )

    @Test fun aPinnedWaveDispatchesBothRevisionsThenInvokesReasoningBeforeTheNextWave() = runTest {
        for (incomplete in listOf(false, true)) {
            val book = book(incomplete)
            var syntheses = 0
            val selected = ProviderEvent.ToolCall(
                "model-next-symbol",
                "github_read",
                buildJsonObject {
                    put("commit_sha", head)
                    put(
                        "ranges",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", "src/File4.kt")
                                    put("start_line", 1000)
                                    put("max_lines", 80)
                                }
                            )
                        )
                    )
                }
            )
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(selected, ProviderEvent.Completed)
            }
            val gate = GitHubVerifiedSession(
                model, book, task, { 8192 }, { error("A tool decision needs no claim extraction") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
                openExecutionContinuation = { prompt ->
                    syntheses++
                    assertTrue(prompt.contains(GitHubReviewWave.SYNTHESIS_INSTRUCTION))
                    model
                }
            )
            val first = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            assertEquals(2, first.size)
            assertEquals(setOf(JsonPrimitive(base), JsonPrimitive(head)), first.map { it.arguments["commit_sha"] }.toSet())
            assertTrue(first.all { (it.arguments["ranges"] as JsonArray).size == 1 })
            assertEquals(0, syntheses)
            val second = gate.streamRound(tools, listOf(completedWave(first))).toList()
            assertEquals(1, syntheses)
            assertEquals(listOf(selected), second.filterIsInstance<ProviderEvent.ToolCall>())
            assertFalse(second.any { it is ProviderEvent.Failed })
        }
    }

    @Test fun oneRemainingCallIsAdmittedAndExhaustionStillAllowsNoToolSynthesis() = runTest {
        val book = book()
        var remaining = 1
        var offered: List<AgentToolDefinition>? = null
        var textOnlyOpened = false
        val model = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.Failed("Observed the partial source wave", errorCode = "SYNTHESIS_OBSERVED")).also { offered = tools }
        }
        val gate = GitHubVerifiedSession(
            model, book, task, { 8192 }, { error("A failed round needs no claim extraction") }, {}, {},
            now = { 1000L }, authorizedTools = tools, remainingToolCalls = { remaining }, executionCallLimit = 16,
            openExecutionContinuation = { error("No-tool synthesis must not open the tool-enabled continuation") },
            reviewSynthesisBudget = { GitHubContinuationBudget(16384, 2048, "Interpret retained source", emptyList(), 0) },
            openReviewSynthesis = { prompt ->
                textOnlyOpened = true
                assertTrue(prompt.contains("No further tool calls are available"))
                model
            }
        )
        val first = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        assertEquals(1, first.size)
        remaining = 0
        val second = gate.streamRound(tools, listOf(completedWave(first))).toList()
        assertEquals(emptyList<AgentToolDefinition>(), offered)
        assertTrue(textOnlyOpened)
        assertTrue(second.none { it is ProviderEvent.ToolCall })
        assertEquals("SYNTHESIS_OBSERVED", (second.last() as ProviderEvent.Failed).errorCode)
    }

    @Test fun oversizedCatalogKeepsTheExactAuthorizedReaderAndItsNextRead() = runTest {
        val broad = listOf(tools.first().copy(description = "optional".repeat(6000)), tools.last())
        var opened = 0
        val model = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                exchanges.last().calls.first().copy(callId = "focused-read"),
                ProviderEvent.Completed
            ).also {
                assertEquals(listOf(broad.last()), tools)
                opened++
            }
        }
        val session = GitHubVerifiedSession(
            model, book(), task, { 8192 }, { error("A source call needs no extraction") }, {}, {},
            now = { 1000L }, authorizedTools = broad, remainingToolCalls = { 12 }, executionCallLimit = 16,
            continuationBudget = { GitHubContinuationBudget(16384, 3070, "Review", broad, 4096, nextToolResultReserveTokens = 2048) },
            openExecutionContinuation = { model },
            openReviewSynthesis = { error("A fitting source reader must keep its tool access") }
        )
        val first = session.streamRound(broad, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        val events = session.streamRound(broad, listOf(completedWave(first))).toList()
        assertEquals(1, opened)
        assertEquals("focused-read", events.filterIsInstance<ProviderEvent.ToolCall>().single().callId)
        assertTrue(events.none { it is ProviderEvent.Failed })
    }

    @Test fun projectedSourceAndNextResultAreBudgetedBeforeOpeningAReviewReader() = runTest {
        val book = book()
        val system = "s".repeat(4707 * 3)
        var opened = 0
        val supplied = mutableListOf<AgentToolExchange>()
        val observer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.ToolCall("ignored", "github_read", JsonObject(emptyMap())),
                ProviderEvent.Completed
            ).also {
                assertTrue(tools.isEmpty())
                supplied.addAll(exchanges)
            }
        }
        val session = GitHubVerifiedSession(
            observer, book, task, { 8192 }, { error("Unexpected verification") }, {}, {},
            now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
            continuationBudget = { GitHubContinuationBudget(16384, 3070, system, tools, 4096, nextToolResultReserveTokens = 2048) },
            openExecutionContinuation = { error("The review must be fitted before opening a tool-enabled session") },
            reviewSynthesisBudget = { GitHubContinuationBudget(16384, 3070, system, emptyList(), 4096) },
            openReviewSynthesis = { prompt ->
                opened++
                assertTrue(task in prompt && GitHubReviewWave.SYNTHESIS_INSTRUCTION in prompt)
                assertTrue("assessment has no tools" in prompt)
                observer
            }
        )
        val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        assertEquals(2, first.size)
        val wave = completedWave(first)
        val replay = listOf(wave.copy(results = wave.results.map { it.copy(content = ToolResultContent.Text("source".repeat(740))) }))
        val events = session.streamRound(tools, replay).toList()
        assertEquals(1, opened)
        assertEquals(replay, supplied)
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertEquals("GITHUB_OPERATION_BLOCKED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun finalWireRejectionReplansOnceOnlyForUnsentCapacityWithNoPartialOutput() = runTest {
        // Issue 4103. Replay alone (2,965 tokens) cannot correct the 4,209-token overage.
        val route = CapacitySnapshot(RuntimeFingerprint("profile", "route", "rev", "model", "model", "runtime", "template", "allocation"), 16384)
        fun body(evidence: String, schema: String?) = buildJsonObject {
            put("model", "model")
            put("max_tokens", 3070)
            put(
                "messages",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("role", "system")
                            put("content", "s".repeat(4707 * 3))
                        },
                        buildJsonObject {
                            put("role", "user")
                            put("content", "Review the pinned sources. Retained evidence: $evidence")
                        }
                    )
                )
            )
            if (schema != null) {
                put(
                    "tools",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("name", "github_read")
                                put("description", schema)
                            }
                        )
                    )
                )
            }
        }.toString()
        val evidence = "e".repeat((12380 - 2994) * 3 - body("", null).length)
        val wire = body(evidence, "t".repeat(12380 * 3 - body(evidence, "").length))
        val capacity = assertThrows(RequestCapacityException::class.java) {
            resolveOutputAllowance(wire, 3070, route, minimumTokens = 1024, toolResultReserveTokens = 2048)
        }
        assertEquals(12380L, capacity.promptTokens)
        assertEquals(5143L, capacity.safetyTokens)
        val evidenceOnly = body(evidence, null)
        val allowance = resolveOutputAllowance(evidenceOnly, 3070, route, minimumTokens = 1024)
        assertEquals(3070L, allowance.tokens)
        val prepared = RequestAdmission.prepare(evidenceOnly, "github-execution-continuation", route, RequestAdmission.estimate(evidenceOnly), allowance.tokens, "accepted")
        assertEquals(evidenceOnly, prepared.dispatchPayload(route.fingerprint, "accepted"))
        val failure = requireNotNull(providerExceptionDetails(capacity, false))
        val receipt = requireNotNull(failure.failureDetails)
        for (scenario in listOf("unsent", "sent", "partial", "forbidden", "uncertain")) {
            val details = when (scenario) {
                "sent" -> JsonObject(receipt + ("dispatched" to JsonPrimitive(true)))
                "forbidden" -> JsonObject(receipt + ("logical_continuation_allowed" to JsonPrimitive(false)))
                "uncertain" -> JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true)))
                else -> receipt
            }
            val seen = mutableListOf<List<AgentToolDefinition>>()
            val history = mutableListOf<List<AgentToolExchange>>()
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    seen += tools
                    history += exchanges
                    if (scenario == "partial") emit(ProviderEvent.TextDelta("Already started"))
                    emit(ProviderEvent.Failed("Rejected", errorCode = failure.code, failureDetails = details))
                }
            }
            val session = GitHubVerifiedSession(
                model, book(), task, { 8192 }, { error("Unexpected verification") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
                openExecutionContinuation = { model },
                openReviewSynthesis = { model }
            )
            val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            val replay = listOf(completedWave(first))
            val events = session.streamRound(tools, replay).toList()
            assertEquals(scenario, if (scenario == "unsent") listOf(tools, emptyList()) else listOf(tools), seen)
            if (scenario == "unsent") assertEquals(listOf(replay, replay), history)
            assertEquals(scenario, failure.code, events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertTrue(events.none { it is ProviderEvent.ToolCall })
        }
    }

    @Test fun attemptedCallsFromNoToolSynthesisCannotSpendTheReservedAllowance() = runTest {
        val book = book()
        var remaining = 1
        val model = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.ToolCall("invalid-extra-read", "github_context", buildJsonObject { put("action", "status") }), ProviderEvent.Completed)
        }
        val gate = GitHubVerifiedSession(model, book, task, { 8192 }, { error("Blocked tool calls cannot start extraction") }, {}, {}, now = { 1000L }, authorizedTools = tools, remainingToolCalls = { remaining }, executionCallLimit = 16)
        val first = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        remaining = 0
        val second = gate.streamRound(tools, listOf(completedWave(first))).toList()
        assertTrue(second.none { it is ProviderEvent.ToolCall })
        assertEquals("GITHUB_OPERATION_BLOCKED", (second.last() as ProviderEvent.Failed).errorCode)
    }

    @Test fun pendingSourceSynthesisPreservesTheReservedExactCommitVerificationRoute() = runTest {
        val request = "Review this branch and implement the change and run validation tests.\nBaseline: $base"
        val ci = GitHubOperationTool.definition("github_ci")
        val commit = GitHubOperationTool.definition("github_commit")
        val definitions = tools + listOf(ci, commit)
        val book = book(request = request, additionalTools = listOf(ci, commit))
        book.observe(
            ProviderEvent.ToolCall("published", commit.name, buildJsonObject { put("action", "commit") }),
            AgentToolResult(
                "published",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("sha", head)
                        put("committed", true)
                    }
                ),
                false,
                dispatched = true
            )
        )
        val wave = requireNotNull(GitHubReviewComparison.plan(request, definitions, book.snapshot().first)).nextCalls
        assertTrue(wave.isNotEmpty())
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The reserved verification read has priority")
        }
        val gate = GitHubVerifiedSession(forbidden, book, request, { 8192 }, { error("No claims require extraction before checking CI") }, {}, {}, now = { 1000L }, authorizedTools = definitions, remainingToolCalls = { 2 }, executionCallLimit = 16, openReviewSynthesis = { error("Synthesis must preserve usable proof calls") })
        val events = gate.streamRound(definitions, listOf(completedWave(wave))).toList()
        val next = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(ci.name, next.name)
        assertEquals(JsonPrimitive("runs"), next.arguments["action"])
        assertEquals(JsonPrimitive(head), next.arguments["head_sha"])
        assertTrue(next.callId.startsWith("verification-reserve-"))
    }

    @Test fun failedSourceWaveUsesIndependentReadsBeforeProviderQuotaAndThenRetainsTheWait() = runTest {
        for (restored in listOf(false, true)) {
            val binding = "d".repeat(64)
            val request = "Review this branch. Budget: 1 minute.\nBaseline: $base"
            val book = book(request = request, binding = binding, fileCount = 2)
            var providerChecks = 0
            var syntheses = 0
            val scheduled = mutableListOf<GitHubTransportWait.Plan>()
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("An unadmitted provider cannot generate")
            }.withProviderGenerationAdmission {
                providerChecks++
                ProviderEvent.Failed("Provider quota unavailable", errorCode = "BILLING_UNAVAILABLE")
            }
            fun session() = GitHubVerifiedSession(
                model, book, request, { 8192 }, { error("Failed source reads cannot start extraction") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
                openExecutionContinuation = {
                    syntheses++
                    model
                },
                openReviewSynthesis = {
                    syntheses++
                    model
                },
                deferTransportWait = { plan ->
                    scheduled += plan
                    ProviderEvent.Failed("Waiting for the saved source read", errorCode = plan.failureCode, taskOutcome = "WAITING_FOR_CONNECTION")
                }
            )
            val gate = session()
            val first = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            assertEquals(2, first.size)
            val failures = failedWave(first)
            if (restored) failures.results.forEach { result -> book.observe(first.single { it.callId == result.callId }, result) }
            val active = if (restored) session() else gate
            val second = active.streamRound(tools, if (restored) emptyList() else listOf(failures)).toList()
            val next = second.filterIsInstance<ProviderEvent.ToolCall>()
            assertEquals(2, next.size)
            assertTrue(next.all { call -> (call.arguments["ranges"] as JsonArray).all { (it as JsonObject)["path"] == JsonPrimitive("src/File2.kt") } })
            assertTrue(second.none { it is ProviderEvent.Failed })
            assertEquals(0, providerChecks)
            assertEquals(0, syntheses)
            assertTrue(scheduled.isEmpty())

            val exhausted = active.streamRound(tools, listOf(failures, failedWave(next))).toList()
            assertEquals("WAITING_FOR_CONNECTION", exhausted.filterIsInstance<ProviderEvent.Failed>().single().taskOutcome)
            assertTrue(exhausted.none { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta })
            assertEquals(first.first().arguments, scheduled.single().call.arguments)
            assertEquals(61_000L, scheduled.single().taskDeadlineMillis)
            assertEquals(0, providerChecks)
            assertEquals(0, syntheses)
        }
    }

    @Test fun aPartlySuccessfulWaveStillInvokesSynthesisBeforeMoreIndependentReads() = runTest {
        for (restored in listOf(false, true)) {
            val book = book(fileCount = 2)
            var providerChecks = 0
            var syntheses = 0
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The quota gate must retain its failure")
            }.withProviderGenerationAdmission {
                providerChecks++
                ProviderEvent.Failed("Provider quota unavailable", errorCode = "BILLING_UNAVAILABLE")
            }
            fun session() = GitHubVerifiedSession(
                model, book, task, { 8192 }, { error("A rejected generation cannot start extraction") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
                openExecutionContinuation = {
                    syntheses++
                    model
                },
                deferTransportWait = { error("A captured source wave must still reach synthesis") }
            )
            val gate = session()
            val first = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            val partial = AgentToolExchange(first, listOf(completedWave(first).results.first(), failedWave(first).results.last()))
            if (restored) partial.results.forEach { result -> book.observe(first.single { it.callId == result.callId }, result) }
            val active = if (restored) session() else gate
            val next = active.streamRound(tools, if (restored) emptyList() else listOf(partial)).toList()
            assertTrue(next.none { it is ProviderEvent.ToolCall })
            assertEquals("BILLING_UNAVAILABLE", next.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertEquals(1, providerChecks)
            assertEquals(1, syntheses)
        }
    }

    @Test fun exhaustedFailedSourceWaveRetainsItsTransportWaitBeforeSynthesisAndOnRestore() = runTest {
        val binding = "d".repeat(64)
        val request = "Review this branch. Budget: 1 minute.\nBaseline: $base"
        val book = book(request = request, binding = binding, fileCount = 1)
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("An unresolved transport wait must precede model generation")
        }
        val scheduled = mutableListOf<GitHubTransportWait.Plan>()
        var checkpoint: JsonObject? = null
        fun session(resume: JsonObject? = null, remaining: Int = 12) = GitHubVerifiedSession(
            forbidden, book, request, { 8192 }, { error("A waiting read has no claims to verify") }, {}, {},
            now = { 1000L }, authorizedTools = tools, remainingToolCalls = { remaining }, executionCallLimit = 16,
            transportResume = resume,
            deferTransportWait = { plan ->
                scheduled += plan
                checkpoint = GitHubTransportWait.checkpoint(plan, "source-wave", "e".repeat(64), "source-wave-run", 1)
                ProviderEvent.Failed("The saved source read is waiting for connectivity.", errorCode = plan.failureCode, taskOutcome = "WAITING_FOR_CONNECTION")
            },
            openExecutionContinuation = { error("A waiting read must not open a tool continuation") },
            openReviewSynthesis = { error("A waiting read must not open text-only synthesis") }
        )
        val gate = session()
        val wave = gate.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        assertEquals(2, wave.size)
        val failures = failedWave(wave)
        val events = gate.streamRound(tools, listOf(failures)).toList()
        val planned = requireNotNull(GitHubReviewComparison.plan(request, tools, book.snapshot().first))
        assertTrue(planned.nextCalls.isEmpty())
        assertTrue(GitHubReviewWave.needsSynthesis(listOf(failures), book.snapshot().first, planned.checkpoint))
        assertEquals("WAITING_FOR_CONNECTION", events.filterIsInstance<ProviderEvent.Failed>().single().taskOutcome)
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta })
        val wait = scheduled.single()
        assertEquals(wave.first().arguments, wait.call.arguments)
        assertEquals(61_000L, wait.taskDeadlineMillis)
        val saved = requireNotNull(checkpoint)
        assertEquals(GitHubTransportWait.Resume.Waiting(wait.retryAtMillis), GitHubTransportWait.resume(saved, binding, tools, book.snapshot().first, 1000L))

        val restored = session(saved).streamRound(tools, emptyList()).toList()
        assertEquals("WAITING_FOR_CONNECTION", restored.filterIsInstance<ProviderEvent.Failed>().single().taskOutcome)
        assertEquals(wait, scheduled.last())
        assertEquals(2, scheduled.size)
        val exhausted = session(saved, remaining = 0).streamRound(tools, emptyList()).toList()
        assertEquals("GITHUB_TRANSPORT_RESUME_BLOCKED", exhausted.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertEquals(2, scheduled.size)
    }

    @Test fun settledNoteLimitContinuesIndependentReadsButAnUnsettledFailureStops() = runTest {
        for (settled in listOf(true, false)) {
            val prompts = mutableListOf<String>()
            val failure = ProviderEvent.Failed("Output limit", errorCode = "OUTPUT_LIMIT", transportComplete = settled)
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(failure).also {
                    assertTrue(tools.isEmpty())
                }
            }
            val session = GitHubVerifiedSession(
                model, book(fileCount = 12), task, { 8192 }, { error("Notes need no claim extraction") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 12 }, executionCallLimit = 16,
                openExecutionContinuation = { error("The next wave is already planned") },
                openReviewSynthesis = { prompt ->
                    prompts += prompt
                    model
                },
                issueEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA
            )
            val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            val events = session.streamRound(tools, listOf(completedWave(first))).toList()
            val next = events.filterIsInstance<ProviderEvent.ToolCall>()
            if (settled) {
                assertTrue(next.isNotEmpty())
                assertTrue(next.all { it.callId.startsWith(GitHubReviewWave.CALL_PREFIX) })
                assertTrue(next.none { call -> first.any { it.arguments == call.arguments } })
                assertTrue(events.none { it is ProviderEvent.Failed || it is ProviderEvent.TextDelta })
                session.streamRound(tools, listOf(completedWave(first), completedWave(next))).toList()
                assertTrue(GitHubReviewWave.DEFERRED_NOTE in prompts.last())
            } else {
                assertTrue(next.isEmpty())
                assertEquals(failure, events.filterIsInstance<ProviderEvent.Failed>().single())
            }
        }
    }

    @Test fun plannedWaveNotesOmitToolSchemasAndPreserveTheNextReads() = runTest {
        for (effort in listOf(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA)) {
            val prompts = mutableListOf<String>()
            val model = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.TextDelta("Interim finding ${prompts.size}: src/File1.kt changes the retry limit."),
                    ProviderEvent.Completed
                ).also { assertTrue("Planned source notes must not advertise tools", tools.isEmpty()) }
            }
            val session = GitHubVerifiedSession(
                model, book(fileCount = 12), task, { 8192 }, { error("Notes need no claim extraction") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 40 }, executionCallLimit = 48,
                openExecutionContinuation = { error("An already planned wave does not need a model-selected tool") },
                openReviewSynthesis = { prompt ->
                    prompts += prompt
                    assertTrue("already selected the next pinned source reads" in prompt)
                    model
                },
                issueEffort = effort
            )
            val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            val events = session.streamRound(tools, listOf(completedWave(first))).toList()
            val next = events.filterIsInstance<ProviderEvent.ToolCall>()
            assertTrue(next.isNotEmpty() && next.all { it.callId.startsWith(GitHubReviewWave.CALL_PREFIX) })
            assertTrue(next.none { call -> first.any { it.arguments == call.arguments } })
            assertTrue("Notes are not shown as the answer", events.none { it is ProviderEvent.Failed || it is ProviderEvent.TextDelta })
            assertTrue(GitHubReviewWave.NOTES_INSTRUCTION in prompts.single())

            session.streamRound(tools, listOf(completedWave(first), completedWave(next))).toList()
            assertTrue("Interim finding 1" in prompts.last())
        }
    }

    @Test fun anInterimSummaryDoesNotEndAReviewWhileChangedFilesAreUnread() = runTest {
        val prompts = mutableListOf<String>()
        val model = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.TextDelta("Interim finding ${prompts.size}: src/File1.kt changes the retry limit."),
                ProviderEvent.Completed
            )
        }
        val session = GitHubVerifiedSession(
            model, book(fileCount = 12), task, { 8192 }, { error("Notes need no claim extraction") }, {}, {},
            now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 40 }, executionCallLimit = 48,
            openExecutionContinuation = { prompt ->
                prompts += prompt
                model
            },
            issueEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO
        )
        val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        val events = session.streamRound(tools, listOf(completedWave(first))).toList()
        val next = events.filterIsInstance<ProviderEvent.ToolCall>()
        assertTrue(next.isNotEmpty() && next.all { it.callId.startsWith(GitHubReviewWave.CALL_PREFIX) })
        assertTrue(next.none { call -> first.any { it.arguments == call.arguments } })
        assertTrue("Notes are not shown as the answer", events.none { it is ProviderEvent.Failed || it is ProviderEvent.TextDelta })
        assertTrue(GitHubReviewWave.NOTES_INSTRUCTION in prompts.single())

        session.streamRound(tools, listOf(completedWave(first), completedWave(next))).toList()
        assertTrue("Interim finding 1" in prompts.last())
    }
}
