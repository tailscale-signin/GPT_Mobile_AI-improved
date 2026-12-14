package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BenchmarkRunnerTest {
    @Test fun planningNoticesRemainVisibleWithoutBecomingAnAnswerOrTimingSuccess() = runTest {
        val notices = mutableListOf<String>()
        val runner = BenchmarkRunner(
            openSession = { _, _ -> session(flowOf(ProviderEvent.Notice("Preparing a brief plan"), ProviderEvent.Completed)) },
            now = { testScheduler.currentTime },
            onProgress = notices::add
        )
        val sample = runner.run(BenchmarkCase("instruction", "Instruction", "task", "Reply with exactly READY and nothing else.", "READY"), false)
        assertEquals(listOf("Preparing a brief plan"), notices)
        assertEquals(BenchmarkOutcome.ERROR, sample.outcome)
        assertNull(sample.firstTextMs)
        assertEquals(0, sample.outputCharacters)
        assertFalse(sample.completed)
    }

    @Test fun remoteCutoffRetiresTheCurrentRoundOnlyWhenTheProviderConfirmsTermination() = runTest {
        for (transportComplete in listOf(true, false)) {
            val runner = BenchmarkRunner({ _, _ ->
                session(
                    flowOf(
                        ProviderEvent.TextDelta("Retained partial answer"),
                        ProviderEvent.Usage(inputTokens = 570, outputTokens = 880, finishReason = "max_tokens", reasoningTokens = 772),
                        ProviderEvent.Failed("Output cap reached", errorCode = "OUTPUT_LIMIT", transportComplete = transportComplete)
                    )
                )
            })
            val sample = runner.run(BenchmarkCase("readiness-visible-answer-0", "Visible answer", "speed", "Reply READY", "READY"), false)
            val round = sample.rounds.single()
            assertEquals(transportComplete, sample.terminalReceived)
            assertEquals(transportComplete, round.terminalReceived)
            assertEquals(772, round.reasoningTokens)
            assertEquals("Retained partial answer", sample.canonicalAnswer)
            assertFalse(sample.completed)
        }
    }

    @Test fun aCurrentNativeOutputLimitRetainsPartialTextWithoutMaskingOtherFailures() = runTest {
        for ((matchingTerminal, failureCode, expected) in listOf(
            Triple(true, null, BENCHMARK_OUTPUT_BUDGET_EXHAUSTED),
            Triple(false, null, "EXECUTION_FAILED"),
            Triple(true, "AUTHENTICATION_FAILED", "AUTHENTICATION_FAILED"),
            Triple(true, "TRANSPORT_ERROR", "TRANSPORT_ERROR")
        )) {
            var receipt: RuntimeExecutionReceipt? = null
            val runner = BenchmarkRunner(
                openSession = { _, _ ->
                    session(
                        flow {
                            emit(ProviderEvent.PhaseChanged(LocalInferencePhase.PREFILL, GgufNativeProgress(17, "NATIVE_ENTRY")))
                            emit(ProviderEvent.TextDelta("Retained partial answer"))
                            receipt = RuntimeExecutionReceipt(
                                runtimeRequestId = "request", physicalAttemptId = "physical", workerGenerationId = "worker", engineInstanceId = "engine",
                                nativeOperationId = if (matchingTerminal) 17 else 18, nativeEntered = true, nativeReturned = true,
                                terminalKind = "output_limit", observedAtElapsedMs = testScheduler.currentTime
                            )
                            emit(ProviderEvent.Usage(finishReason = "length"))
                            emit(ProviderEvent.Failed("Output cap reached", errorCode = failureCode))
                        }
                    )
                },
                now = { testScheduler.currentTime },
                observeRuntime = { receipt }
            )
            val result = runner.run(BenchmarkCase("native-limit", "Native limit", "task", "Reply READY", "READY"), false)
            assertEquals(expected, result.failureCategory)
            assertEquals(if (expected == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED) BenchmarkOutcome.PARTIAL else BenchmarkOutcome.ERROR, result.outcome)
            assertEquals("Retained partial answer", result.canonicalAnswer)
            assertFalse(result.completed)
            assertEquals(matchingTerminal, result.runtimeExecutions.isNotEmpty())
        }
    }

    @Test fun policyDenialAfterAToolRoundRetainsEarlierDispatchAndStopsFurtherCases() = runTest {
        var rounds = 0
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("lookup", "benchmark_lookup", buildJsonObject { put("key", "parcel") }))
                        emit(ProviderEvent.Completed)
                    } else {
                        emit(ProviderEvent.Failed("Configured spending ceiling reached.", errorCode = "POLICY_BLOCKED"))
                    }
                }
            }
        })
        val sample = runner.run(BenchmarkCase("tool", "Tool", "tools", "Look up the parcel"), true)
        assertEquals(BenchmarkOutcome.POLICY_BLOCKED, sample.outcome)
        assertEquals(true, sample.requestDispatched)
        assertEquals(1, sample.rounds.size)
        assertEquals(2, rounds)
        assertTrue(sample.executionFailure())
        assertFalse(sample.completed)
        assertEquals(0, sample.outputCharacters)
    }

    @Test
    fun offlineSearchReadAndRecoveryRequireTheCompleteToolSequence() = runTest {
        for (workload in listOf("research_fixture", "tool_error_recovery")) {
            val test = BenchmarkCapabilitySuite.cases.single { it.workload == workload }
            val runner = BenchmarkRunner({ _, _ ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        when (exchanges.size) {
                            0 -> emit(ProviderEvent.ToolCall("first", if (workload == "research_fixture") "benchmark_search" else "benchmark_lookup", buildJsonObject { put(if (workload == "research_fixture") "query" else "key", "parcel") }))
                            1 -> {
                                assertEquals(workload == "tool_error_recovery", exchanges.single().results.single().isError)
                                emit(ProviderEvent.ToolCall("second", if (workload == "research_fixture") "benchmark_read" else "benchmark_lookup", buildJsonObject { put(if (workload == "research_fixture") "url" else "key", if (workload == "research_fixture") "fixture://parcel-record" else "parcel") }))
                            }
                            else -> {
                                val body = (exchanges.last().results.single().content as ToolResultContent.Text).text
                                emit(ProviderEvent.TextDelta(body.substringAfter("FINAL_PARCEL_CODE=")))
                            }
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
            })
            val result = runner.run(test, true)
            assertEquals(result.error, BenchmarkOutcome.PASSED, result.outcome)
            assertEquals(2, result.toolCalls)
            assertEquals(3, result.rounds.size)
        }
    }

    @Test
    fun absentImageFixtureNeverDispatchesAndTypedArgumentsRejectStringNumbers() = runTest {
        var dispatched = false
        val absent = BenchmarkRunner({ _, _ ->
            dispatched = true
            session(flowOf(ProviderEvent.Completed))
        }).run(BenchmarkCapabilitySuite.cases.single { it.imageCode != null }, false)
        assertFalse(dispatched)
        assertEquals("FIXTURE_INPUT", absent.failureCategory)
        val typed = BenchmarkCapabilitySuite.cases.single { it.workload == "typed_arguments" }
        val scenario = BenchmarkToolScenario(typed, "code")
        val wrong = ProviderEvent.ToolCall(
            "id",
            "benchmark_lookup",
            buildJsonObject {
                put("key", "parcel")
                put("count", "2")
                put("includeArchived", false)
            }
        )
        assertFalse(scenario.valid(wrong))
        assertTrue(scenario.tools.single().execute("id", wrong.arguments).isError)
    }

    @Test
    fun assistedArithmeticExecutesTheDeterministicCalculatorAndRecordsSeparateRounds() = runTest {
        val test = BenchmarkCapabilitySuite.cases.first { it.calculatorExpression != null }
        val runner = BenchmarkRunner({ _, supplied ->
            assertEquals(listOf("calculate_expression"), supplied.map { it.definition.name })
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("calculate", "calculate_expression", buildJsonObject { put("expression", test.calculatorExpression) }))
                    } else {
                        val result = exchanges.single().results.single()
                        assertFalse(result.isError)
                        val body = (result.content as ToolResultContent.Json).value as kotlinx.serialization.json.JsonObject
                        emit(ProviderEvent.TextDelta((body.getValue("formatted") as kotlinx.serialization.json.JsonPrimitive).content))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(test, true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals("400", result.preview)
        assertEquals("calculator_assisted", result.workload)
        assertEquals(2, result.rounds.size)
        assertTrue(result.rounds.all { it.terminalReceived })
    }

    @Test
    fun imageDiagnosticRequiresAnAttachmentAndIndividualQuestionsDoNotRequestBatchSchemas() {
        val suite = benchmarkSuite(BenchmarkMode.DIAGNOSTIC)
        assertEquals(48, suite.count { it.category == IntelligenceBenchmark.CATEGORY })
        val historical = benchmarkSuiteForVersion(9, BenchmarkMode.DIAGNOSTIC)
        assertEquals(36, historical.count { it.category == IntelligenceBenchmark.CATEGORY })
        assertEquals(10, historical.count { it.category != IntelligenceBenchmark.CATEGORY })
        assertEquals(14, suite.count { it.category != IntelligenceBenchmark.CATEGORY })
        assertTrue(suite.map { it.id }.containsAll(historical.filter { it.category != IntelligenceBenchmark.CATEGORY }.map { it.id }))
        assertTrue(suite.filter { it.category == IntelligenceBenchmark.CATEGORY }.all { it.requestCategory == "intelligence_individual" })
        val image = suite.single { it.imageCode != null }
        assertFalse(image.prompt.contains(image.expected!!))
        assertEquals("image_reading", image.workload)
    }

    @Test
    fun `native failures stop full suites even when quality failures may continue`() = runTest {
        for (reason in listOf("Native inference worker stopped", "GPU initialize: interrupted inside native code", "Unsupported backend", "MEMORY_ADMISSION_REJECTED")) {
            var dispatched = 0
            val samples = mutableListOf<BenchmarkSample>()
            val suite = benchmarkSuite(BenchmarkMode.QUICK)
            runBenchmarkSuite(suite, { _, test ->
                dispatched++
                BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.ERROR, error = reason)
            }, { samples += it }, stopOnError = false)
            assertEquals(1, dispatched)
            assertEquals(suite.size, samples.size)
            assertTrue(samples.drop(1).all { it.outcome == BenchmarkOutcome.SKIPPED })
        }
    }

    private val instruction = benchmarkSuite(BenchmarkMode.QUICK).first { it.id == "instruction" }
    private val toolTest = benchmarkSuite(BenchmarkMode.QUICK).first { it.id == "tool" }

    @Test
    fun `standard delivery cannot pass with an undersized response`() = runTest {
        val runner = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta("rain ".repeat(30)), ProviderEvent.Completed)) })
        val test = benchmarkSuite(BenchmarkMode.FULL).first { it.id == "speed-short-1" }
        assertEquals(BenchmarkOutcome.FAILED, runner.run(test, false).outcome)
    }

    @Test
    fun `QNN startup failures are infrastructure failures with a stage`() = runTest {
        val runner = BenchmarkRunner({ _, _ ->
            throw dev.chungjungsoo.gptmobile.data.localruntime.QnnRuntimeFailure(
                dev.chungjungsoo.gptmobile.data.localruntime.QnnRuntimeStage.ENGINE_INIT,
                dev.chungjungsoo.gptmobile.data.localruntime.QnnFailureCode.UNKNOWN_NATIVE_ERROR,
                "QNN could not start"
            )
        })

        val result = runner.run(instruction, false)

        assertEquals(BenchmarkOutcome.ERROR, result.outcome)
        assertEquals("NATIVE_EXECUTION_FAILED", result.failureCategory)
        assertEquals("engine_init", result.runtimeStage)
        assertNull(result.decodeTokensPerSecond)
    }

    @Test
    fun `unsupported benchmark fixtures do not lower model quality scores`() = runTest {
        val result = BenchmarkRunner({ _, _ -> error("must not open a session") })
            .run(toolTest, supportsTools = false)

        assertEquals(BenchmarkOutcome.UNSUPPORTED, result.outcome)
        assertEquals("UNSUPPORTED", result.failureCategory)
        assertEquals(toolTest.workload, result.workload)
        assertEquals(ReferenceTextTokenizer.VERSION, result.tokenBasis)
    }

    @Test
    fun `infrastructure outage stops remaining cases even when quality failures should continue`() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val saved = mutableListOf<BenchmarkSample>()
        val reason = runBenchmarkSuite(
            benchmarkSuite(BenchmarkMode.FULL),
            { _, test ->
                calls++
                BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.ERROR, error = "Network error: Unable to resolve host.")
            },
            { saved += it },
            stopOnError = false
        )
        org.junit.Assert.assertEquals(1, calls)
        org.junit.Assert.assertEquals(benchmarkSuite(BenchmarkMode.FULL).size, saved.size)
        org.junit.Assert.assertTrue(reason.orEmpty().contains("remaining cases were skipped"))
    }

    @Test
    fun `context failure does not prevent later correctness scores`() = runTest {
        val suite = benchmarkSuite(BenchmarkMode.FULL)
        val saved = mutableListOf<BenchmarkSample>()
        val reason = runBenchmarkSuite(suite, { _, test ->
            BenchmarkSample(test.id, test.label, test.category, if (test.category == "speed") BenchmarkOutcome.UNSUPPORTED else BenchmarkOutcome.PASSED, failureCategory = if (test.category == "speed") "UNSUPPORTED_INPUT_BAND" else null)
        }, { saved += it })
        assertNull(reason)
        assertEquals(suite.size, saved.size)
        assertEquals(32, saved.count { it.outcome == BenchmarkOutcome.PASSED })
    }

    @Test
    fun `chat only exports are unsupported instead of errors`() = runTest {
        val runner = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.Failed("This export reports chat-only support. Select a tool-capable artifact."))) })
        assertEquals(BenchmarkOutcome.UNSUPPORTED, runner.run(toolTest, true).outcome)
    }

    @Test
    fun `connection abort is not automatically replayed despite no visible output`() = runTest {
        var opened = 0
        val runner = BenchmarkRunner({ _, _ ->
            opened++
            if (opened == 1) {
                session(flowOf(ProviderEvent.Usage(inputTokens = 10, outputTokens = 0), ProviderEvent.Failed("Software caused connection abort")))
            } else {
                session(flowOf(ProviderEvent.TextDelta("BENCHMARK_READY"), ProviderEvent.Usage(inputTokens = 20, outputTokens = 3), ProviderEvent.Completed))
            }
        })
        val result = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.ERROR, result.outcome)
        assertEquals(1, opened)
        assertEquals(0, result.reconnectAttempts)
        assertEquals(10, result.inputTokens)
    }

    @Test
    fun `connection failure after text is never replayed`() = runTest {
        var opened = 0
        val runner = BenchmarkRunner({ _, _ ->
            opened++
            session(flowOf(ProviderEvent.TextDelta("partial"), ProviderEvent.Failed("connection reset")))
        })
        assertEquals(BenchmarkOutcome.ERROR, runner.run(instruction, true).outcome)
        assertEquals(1, opened)
    }

    @Test
    fun `persistent connection abort makes one request`() = runTest {
        var opened = 0
        val runner = BenchmarkRunner({ _, _ ->
            opened++
            session(flowOf(ProviderEvent.Failed("connection reset")))
        })
        assertEquals(BenchmarkOutcome.ERROR, runner.run(instruction, true).outcome)
        assertEquals(1, opened)
    }

    @Test
    fun `delegation execution failure skips this profile remaining cases`() = runTest {
        val saved = mutableListOf<BenchmarkSample>()
        val suite = delegationBenchmarkSuite()
        val reason = runBenchmarkSuite(suite, { _, test ->
            BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.ERROR, error = "Worker failed")
        }, { saved.add(it) }, stopOnError = false)
        assertTrue(reason != null)
        assertEquals(suite.size, saved.size)
        assertEquals(1, saved.count { it.outcome == BenchmarkOutcome.ERROR })
        assertTrue(saved.drop(1).all { it.outcome == BenchmarkOutcome.SKIPPED })
    }

    @Test
    fun `provider failure preserves cleanup usage without flow transparency errors`() = runTest {
        var cleanupFinished = false
        val runner = BenchmarkRunner({ _, _ ->
            session(
                flow {
                    emit(ProviderEvent.Failed("Model unavailable"))
                    emit(ProviderEvent.Usage(inputTokens = 77, outputTokens = 9))
                    cleanupFinished = true
                    emit(ProviderEvent.Completed)
                }
            )
        })
        val result = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.ERROR, result.outcome)
        assertEquals("Model unavailable", result.error)
        assertEquals(77, result.inputTokens)
        assertEquals(9, result.outputTokens)
        assertTrue(cleanupFinished)
    }

    @Test
    fun `native segment counters are preserved without replacing whole response usage`() = runTest {
        val native = dev.chungjungsoo.gptmobile.data.localruntime.NativeInferenceMetrics(50, 4, 200.0, 40.0)
        val runner = BenchmarkRunner({ _, _ ->
            session(
                flowOf(
                    ProviderEvent.TextDelta("BENCHMARK_READY"),
                    ProviderEvent.Usage(outputTokens = 12),
                    ProviderEvent.LocalMetrics(dev.chungjungsoo.gptmobile.data.localruntime.LocalInferenceMetrics(native = native)),
                    ProviderEvent.Completed
                )
            )
        }, now = { testScheduler.currentTime })
        val result = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(12, result.outputTokens)
        assertFalse(result.estimatedTokens)
        assertEquals(native, result.nativeMetrics)
        assertNull(result.decodeTokensPerSecond)
    }

    @Test
    fun `suite stops after provider error and saves the failed sample`() = runTest {
        for (outcome in listOf(BenchmarkOutcome.ERROR, BenchmarkOutcome.TIMED_OUT)) {
            val attempted = mutableListOf<String>()
            val saved = mutableListOf<BenchmarkSample>()
            val reason = runBenchmarkSuite(benchmarkSuite(BenchmarkMode.FULL), { _, test ->
                attempted += test.id
                BenchmarkSample(test.id, test.label, test.category, outcome, error = "Provider unavailable")
            }, { saved.add(it) })
            assertEquals("Provider unavailable", reason)
            assertEquals(1, attempted.size)
            assertEquals(benchmarkSuite(BenchmarkMode.FULL).size, saved.size)
            assertEquals(outcome, saved.first().outcome)
            assertTrue(saved.drop(1).all { it.outcome == BenchmarkOutcome.SKIPPED })
        }
    }

    @Test
    fun `wrong answers and unsupported tools do not stop the suite`() = runTest {
        val suite = benchmarkSuite(BenchmarkMode.QUICK)
        val saved = mutableListOf<BenchmarkSample>()
        val reason = runBenchmarkSuite(suite, { _, test ->
            BenchmarkSample(test.id, test.label, test.category, if (test.category == "tools") BenchmarkOutcome.UNSUPPORTED else BenchmarkOutcome.FAILED)
        }, { saved.add(it) })
        assertNull(reason)
        assertEquals(suite.size, saved.size)
    }

    @Test
    fun `latency ignores thinking and token usage is not double counted`() = runTest {
        val runner = BenchmarkRunner({ _, tools ->
            assertTrue(tools.isEmpty())
            session(
                flow {
                    emit(ProviderEvent.ThinkingDelta("thinking"))
                    delay(100)
                    emit(ProviderEvent.TextDelta("BENCHMARK_"))
                    emit(ProviderEvent.Usage(outputTokens = 5))
                    delay(200)
                    emit(ProviderEvent.TextDelta("READY"))
                    emit(ProviderEvent.Usage(outputTokens = 10))
                    emit(ProviderEvent.Completed)
                }
            )
        }, now = { testScheduler.currentTime })
        val result = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(100L, result.firstTextMs)
        assertEquals(300L, result.durationMs)
        assertEquals(200L, result.longestGapMs)
        assertEquals(10, result.outputTokens)
        assertEquals(50.0, result.decodeTokensPerSecond!!, .001)
        assertFalse(result.estimatedTokens)
    }

    @Test
    fun `remote tools execute only the fixture and send its result back`() = runTest {
        var rounds = 0
        val runner = BenchmarkRunner({ _, tools ->
            assertEquals(listOf("benchmark_lookup"), tools.map { it.definition.name })
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("call-1", "benchmark_lookup", buildJsonObject { put("key", "parcel") }))
                    } else {
                        val result = exchanges.single().results.single()
                        assertFalse(result.isError)
                        emit(ProviderEvent.TextDelta((result.content as ToolResultContent.Text).text))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(toolTest, true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(2, rounds)
        assertEquals(1, result.toolCalls)
        assertEquals(1, result.successfulToolCalls)
        assertTrue(result.estimatedTokens)
        assertTrue(result.preview.startsWith("PKG-"))
    }

    @Test
    fun `local internally executed tools are not executed a second time`() = runTest {
        var rounds = 0
        val runner = BenchmarkRunner({ _, bound ->
            object : AgentProviderSession {
                override val handlesToolsInternally = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    assertTrue(exchanges.isEmpty())
                    val call = ProviderEvent.ToolCall("local-1", "benchmark_lookup", buildJsonObject { put("key", "parcel") })
                    emit(call)
                    val result = bound.single().execute(call.callId, call.arguments)
                    emit(ProviderEvent.ToolResult(call, result))
                    emit(ProviderEvent.TextDelta((result.content as ToolResultContent.Text).text))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        assertEquals(BenchmarkOutcome.PASSED, runner.run(toolTest, true).outcome)
        assertEquals(1, rounds)
    }

    @Test
    fun `claiming a tool result without calling it fails the task`() = runTest {
        val runner = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta("PKG-guess"), ProviderEvent.Completed)) })
        assertEquals(BenchmarkOutcome.FAILED, runner.run(toolTest, true).outcome)
        assertEquals(BenchmarkOutcome.UNSUPPORTED, runner.run(toolTest, false).outcome)
    }

    @Test
    fun `timeouts are recorded but caller cancellation propagates`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val runner = BenchmarkRunner({ _, _ ->
            session(
                flow {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            )
        }, timeoutMs = 500)
        val timeout = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.TIMED_OUT, timeout.outcome)
        var returned = false
        val cancelRunner = BenchmarkRunner({ _, _ -> session(flow { awaitCancellation() }) })
        val job = launch {
            cancelRunner.run(instruction, true)
            returned = true
        }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertFalse(returned)
    }

    @Test
    fun `empty and abruptly ended streams never count as successful completions`() = runTest {
        val empty = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.Completed)) }).run(instruction, true)
        val abrupt = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta("BENCHMARK_READY"))) }).run(instruction, true)
        assertEquals(BenchmarkOutcome.ERROR, empty.outcome)
        assertEquals(BenchmarkOutcome.ERROR, abrupt.outcome)
    }

    @Test
    fun `one chunk output has no fabricated decode speed`() = runTest {
        val runner = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta("BENCHMARK_READY"), ProviderEvent.Completed)) })
        val result = runner.run(instruction, true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertTrue(result.estimatedTokens)
        assertNull(result.decodeTokensPerSecond)
    }

    @Test
    fun `partial failed responses retain estimated token observations`() = runTest {
        val result = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta("partial text"), ProviderEvent.Failed("Server failed"))) }).run(instruction, true)
        assertEquals(BenchmarkOutcome.ERROR, result.outcome)
        assertEquals(3, result.outputTokens)
        assertTrue(result.estimatedTokens)
    }

    @Test
    fun `a parent timeout is not mistaken for the per-test limit`() = runTest {
        val runner = BenchmarkRunner({ _, _ -> session(flow { awaitCancellation() }) }, timeoutMs = 10_000)
        var parentCanceled = false
        try {
            withTimeout(100) { runner.run(instruction, true) }
        } catch (_: TimeoutCancellationException) {
            parentCanceled = true
        }
        assertTrue(parentCanceled)
    }

    @Test
    fun `provider rejection without an answer is not graded`() = runTest {
        val failure = ProviderEvent.Failed(
            "Rejected",
            errorCode = "400",
            failureDetails = kotlinx.serialization.json.buildJsonObject {
                put("http_status", kotlinx.serialization.json.JsonPrimitive(400))
            }
        )
        val sample = BenchmarkRunner({ _, _ -> session(flowOf(failure)) }).run(instruction, true)
        assertEquals(400, sample.providerHttpStatus)
        assertEquals("HTTP_400", sample.failure?.code)
        assertEquals(false, sample.failure?.retryable)
        assertNull(sample.validation)
    }

    @Test
    fun `typed HTTP rejection records dispatch without admission or generation`() = runTest {
        val failure = ProviderEvent.Failed(
            "Rejected",
            errorCode = "PROVIDER_PAYLOAD_ERROR",
            failureDetails = kotlinx.serialization.json.buildJsonObject {
                put("http_status", kotlinx.serialization.json.JsonPrimitive(400))
            }
        )
        val sample = BenchmarkRunner({ _, _ -> session(flowOf(failure)) }).run(instruction, true)
        assertEquals(400, sample.providerHttpStatus)
        assertEquals(true, sample.requestDispatched)
        assertEquals(false, sample.requestAdmitted)
        assertFalse(sample.knownExecuted())
        assertNull(sample.validation)
    }

    @Test
    fun `strict JSON rejects code fences and wrong values`() = runTest {
        val test = benchmarkSuite(BenchmarkMode.QUICK).first { it.id == "json" }
        suspend fun grade(text: String) = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)) }).run(test, true).outcome
        assertEquals(BenchmarkOutcome.PASSED, grade("{\"items\":[\"red\",\"green\",\"blue\"],\"count\":3,\"status\":\"ready\"}"))
        assertEquals(BenchmarkOutcome.FAILED, grade("```json\n{\"count\":3}\n```"))
        assertEquals(BenchmarkOutcome.FAILED, grade("{\"items\":[\"red\",\"green\",\"blue\"],\"count\":4,\"status\":\"ready\"}"))
    }

    @Test
    fun `full suite supplies recall history without user conversation content`() = runTest {
        val test = benchmarkSuiteForVersion(7, BenchmarkMode.FULL).first { it.id == "context" }
        val runner = BenchmarkRunner({ turns, tools ->
            assertEquals(2, turns.size)
            assertTrue(turns.first().userMessage.content.contains("ORCHID-742"))
            assertFalse(turns.first().isCurrentTurn)
            assertTrue(turns.last().isCurrentTurn)
            assertTrue(tools.isEmpty())
            session(flowOf(ProviderEvent.TextDelta("ORCHID-742"), ProviderEvent.Completed))
        })
        assertEquals(BenchmarkOutcome.PASSED, runner.run(test, true).outcome)
    }

    private fun session(events: Flow<ProviderEvent>) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = events
    }

    @Test
    fun `batched intelligence retains per domain grades rather than all or nothing`() = runTest {
        val test = IntelligenceBenchmark.batches.first()
        val answer = test.expected!!.replace("138", "999")
        val runner = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta(answer), ProviderEvent.Completed)) })
        val sample = runner.run(test, true)
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
        assertEquals(6, sample.intelligenceAnswers.size)
        assertEquals(5, sample.intelligenceAnswers.values.count { it })
        assertEquals(6, IntelligenceBenchmark.scoreBatches(listOf(sample), true).answered)
    }

    @Test fun malformedExpectedJsonIsAHarnessFailureWithoutDispatch() = runTest {
        var opened = false
        val result = BenchmarkRunner({ _, _ ->
            opened = true
            error("must not dispatch")
        }).run(BenchmarkCase("broken-json", "Broken", "json", "Return JSON", "{broken"), true)
        assertFalse(opened)
        assertEquals("FIXTURE_INVALID", result.failureCategory)
        assertEquals(false, result.requestDispatched)
    }

    @Test fun transportEnvelopesAndHtmlAreRejectedButFixtureJsonIsAccepted() = runTest {
        for (answer in listOf("<html><body>Gateway unavailable</body></html>", "{\"object\":\"chat.completion\",\"choices\":[]}", "{\"role\":\"assistant\",\"reasoning\":\"thinking\",\"content\":null}")) {
            val result = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta(answer), ProviderEvent.Completed)) }).run(instruction, true)
            assertEquals("OUTPUT_PROTOCOL_INVALID", result.failureCategory)
            assertEquals(BenchmarkOutcome.ERROR, result.outcome)
            assertNull(result.referenceSpeed)
        }
        assertFalse(invalidBenchmarkEnvelope("{\"status\":\"ready\",\"count\":3}"))
    }

    @Test fun aValidBufferedAnswerCompletesWithoutInventedDecodeRate() = runTest {
        val test = benchmarkSuite(BenchmarkMode.FULL).first { it.id == "speed-short-1" }
        val answer = "Water evaporation condensation clouds precipitation. ".repeat(38).trim()
        val result = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta(answer), ProviderEvent.Completed)) }).run(test, false)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertNull(result.referenceSpeed)
        assertEquals("NO_MEASURABLE_DECODE_INTERVAL", result.throughputExclusion)
        assertEquals("buffered", result.deliveryMode)
        assertEquals(answer, result.canonicalAnswer)
        assertEquals(benchmarkHash(answer), result.answerHash)
        assertEquals("unknown", result.inputTokenSource)
        assertEquals("estimated_characters", result.outputTokenSource)
    }

    @Test fun cappedEvidenceDeclaresItsTruncationAndOriginalObservedSize() = runTest {
        val answer = "a".repeat(20_000)
        val result = BenchmarkRunner({ _, _ -> session(flowOf(ProviderEvent.TextDelta(answer), ProviderEvent.Completed)) }).run(instruction, false)
        assertTrue(result.answerTruncated)
        assertEquals(20_000, result.answerLength)
        assertEquals(16_384, result.canonicalAnswer?.length)
        assertEquals(benchmarkHash(answer), result.answerHash)
        assertFalse(result.completed)
    }

    @Test
    fun overBudgetFixtureRoundRetainsTerminalAndRejectsWithoutDispatch() = runTest {
        val fixture = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).first()
        var rounds = 0
        val result = BenchmarkRunner({ _, supplied ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    repeat(11) { index ->
                        emit(ProviderEvent.ToolCall("over-$index", supplied.single { it.definition.name == "benchmark_github_workflow" }.definition.name, buildJsonObject { put("action", "read") }))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        }).run(fixture, true)
        assertEquals(1, rounds)
        assertEquals(11, result.toolCalls)
        assertEquals(0, result.successfulToolCalls)
        assertEquals(1, result.rounds.size)
        assertEquals(true, result.terminalReceived)
        assertEquals(true, result.fixtureRoundRetired)
        assertEquals(BENCHMARK_TOOL_CALL_LIMIT, result.failureCategory)
        assertTrue(result.fixtureCallReceipts.all { it.disposition == "REJECTED_BUDGET" })
        assertEquals(BenchmarkRecoveryAction.STOP_PROFILE, result.recoveryAction())
        assertEquals(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, result.copy(cleanupReceipt = "not_required").recoveryAction())
        assertEquals(BenchmarkRecoveryAction.QUARANTINE_RUNTIME, result.copy(cleanupReceipt = "cleanup_unconfirmed_local_blocked").recoveryAction())
    }

    @Test
    fun assistedFormattingNeedsVerifiedWorkflowAndExactLabel() {
        val fixture = BenchmarkCapabilitySuiteV2.cases(0).single { it.id == "diagnostic-call-limit" }
        val expected = "PKG-test"
        val prefixed = "FINAL_PARCEL_CODE=$expected"
        val result = benchmarkAssistedOutcome(fixture, prefixed, expected, true, true, true)!!
        assertTrue(result.correctedFormat)
        assertTrue(result.deliveredAnswerMatches)
        assertFalse(benchmarkAssistedOutcome(fixture, prefixed, expected, false, true, true)!!.deliveredAnswerMatches)
        assertFalse(benchmarkAssistedOutcome(fixture, "$prefixed extra", expected, true, true, true)!!.deliveredAnswerMatches)
        assertNull(benchmarkAssistedOutcome(fixture, prefixed, expected, true, false, true))
        assertNull(benchmarkAssistedOutcome(fixture, prefixed, expected, true, true, false))
    }

    @Test
    fun assistedReplayOnlyProjectsRepeatedUnexecutedErrors() {
        val body = "FIXTURE_SCHEMA_INVALID: " + "correct the exact declared fields. ".repeat(12)
        fun exchange(id: String, dispatched: Boolean) = AgentToolExchange(
            listOf(ProviderEvent.ToolCall(id, "benchmark_lookup", buildJsonObject {})),
            listOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(id, ToolResultContent.Text(body), true, errorCode = "FIXTURE_SCHEMA_INVALID", dispatched = dispatched))
        )
        val original = listOf(exchange("a", false), exchange("b", true), exchange("c", false))
        val replay = benchmarkFixtureReplay(original, 3)
        assertEquals(1, replay.receipt?.projectedResults)
        assertEquals(original.map { it.calls }, replay.exchanges.map { it.calls })
        assertEquals(original[1], replay.exchanges[1])
        assertEquals(original[2], replay.exchanges[2])
        assertEquals(body, (original.first().results.single().content as ToolResultContent.Text).text)
        assertTrue((replay.exchanges.first().results.single().content as ToolResultContent.Text).text.length < body.length)
    }

    @Test
    fun engineeringProgressGuardCanonicalizesArgumentsAndAllowsExpectedProgress() {
        val guard = BenchmarkFixtureProgressGuard(2)
        val first = buildJsonObject {
            put("action", "read")
            put("path", "missing")
        }
        val reordered = buildJsonObject {
            put("path", "missing")
            put("action", "read")
        }
        guard.recordFailure("benchmark_github_workflow", first)
        assertTrue(guard.repeatedFailure("benchmark_github_workflow", reordered))
        assertFalse(guard.finishRound(false))
        assertFalse(guard.finishRound(false))
        assertTrue(guard.finishRound(false))
        assertFalse(guard.finishRound(true))
        assertFalse(guard.repeatedFailure("benchmark_github_workflow", reordered))
    }

    @Test
    fun exhaustedEngineeringCaseSkipsOnlyItsDependentAndRetainsIndependentCase() = runTest {
        val first = BenchmarkCase("engineering", "Engineering", "tools", "fixture")
        val dependent = BenchmarkCase("dependent", "Dependent", "task", "fixture", dependsOn = setOf(first.id))
        val independent = BenchmarkCase("speed", "Speed", "speed", "fixture")
        val invoked = mutableListOf<String>()
        val retained = mutableListOf<BenchmarkSample>()
        val reason = runBenchmarkSuite(
            listOf(first, dependent, independent),
            { _, fixture ->
                invoked.add(fixture.id)
                if (fixture.id == first.id) {
                    BenchmarkSample(fixture.id, fixture.label, fixture.category, BenchmarkOutcome.ERROR, failureCategory = BENCHMARK_TOOL_NO_PROGRESS, terminalReceived = true, fixtureRoundRetired = true, cleanupReceipt = "not_required", failure = BenchmarkFailure(BENCHMARK_TOOL_NO_PROGRESS, "fixture_tools", "No progress", eventId = "root"))
                } else {
                    BenchmarkSample(fixture.id, fixture.label, fixture.category, BenchmarkOutcome.PASSED, terminalReceived = true)
                }
            },
            { retained.add(it) }
        )
        assertNull(reason)
        assertEquals(listOf(first.id, independent.id), invoked)
        assertTrue(retained[1].dispositionOnly)
        assertEquals(false, retained[1].requestDispatched)
        assertEquals("root", retained[1].causedByEventId)
        assertEquals(BenchmarkOutcome.PASSED, retained.last().outcome)
    }

    @Test
    fun fixtureDispatchFenceDoesNotAdmitDuplicateOrOverBudgetCalls() {
        val fence = BenchmarkFixtureDispatchGate(2)
        assertTrue(fence.reserve("first"))
        assertFalse(fence.reserve("first"))
        assertTrue(fence.reserve("second"))
        assertFalse(fence.reserve("third"))
        assertTrue(fence.wasAdmitted("first"))
        assertFalse(fence.wasAdmitted("third"))
        assertTrue(fence.wasDenied("third"))
    }

    @Test
    fun githubFixtureToolRoundExhaustionIsGradedAsModelFailureNotGatewayFailure() = runTest {
        val test = GitHubProfileAuditSuite.cases(allActions = false).first()
        val fixture = requireNotNull(GitHubProfileAuditSuite.fixture(test))
        var attempts = 0
        val runner = BenchmarkRunner({ _, supplied ->
            assertEquals(listOf(fixture.operation), supplied.map { it.definition.name })
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    attempts++
                    emit(ProviderEvent.ToolCall("wrong-$attempts", fixture.operation, buildJsonObject {}))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(test, true)
        assertEquals(3, attempts)
        assertEquals(3, result.toolCalls)
        assertEquals(0, result.successfulToolCalls)
        assertEquals(BenchmarkOutcome.FAILED, result.outcome)
        assertEquals("MODEL_TOOL_SCHEMA_INVALID", result.failureCategory)
        assertEquals("tool_round_limit", result.completionKind)
        assertEquals(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, result.recoveryAction())
    }

    @Test
    fun channelArrivalDistinguishesProgressFromFinalAnswerAndMissingEvidence() {
        val raw = "<progress_update>Working</progress_update>READY"
        val output = benchmarkOutputView(raw)
        val split = raw.indexOf("READY")
        val arrivals = listOf(BenchmarkTextArrival(0, split, 100), BenchmarkTextArrival(split, raw.length, 500))
        assertEquals(100L, benchmarkChannelArrival(raw, output.parts, arrivals, BenchmarkOutputChannel.PUBLIC_PROGRESS))
        assertEquals(500L, benchmarkChannelArrival(raw, output.parts, arrivals, BenchmarkOutputChannel.FINAL_ANSWER, split))
        assertNull(benchmarkChannelArrival(raw, output.parts, arrivals.take(1), BenchmarkOutputChannel.FINAL_ANSWER, split))
    }

    @Test fun malformedDependenciesFailBeforeAnyDispatch() = runTest {
        val first = BenchmarkCase("first", "First", "task", "Reply READY", "READY")
        val second = BenchmarkCase("second", "Second", "task", "Reply OK", "OK", dependsOn = setOf("first"))
        val malformed = listOf(
            listOf(first, first),
            listOf(second),
            listOf(second, first),
            listOf(first.copy(dependsOn = setOf("second")), second)
        )
        malformed.forEach { suite ->
            var dispatches = 0
            val reason = runBenchmarkSuite(
                suite,
                { _, test ->
                    dispatches++
                    BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PASSED)
                },
                {}
            )
            assertTrue(reason.orEmpty().startsWith("FIXTURE_INVALID:"))
            assertEquals(0, dispatches)
        }
        assertNull(benchmarkManifestIssue(listOf(first, second)))
        assertNull(benchmarkManifestIssue(UnifiedProfileBenchmarkSuite.cases(0)))
        assertNull(benchmarkManifestIssue(BenchmarkSuiteRegistry.full))
    }

    @Test fun wholeCaseConfirmationRequiresOneMatchingOwnerForEveryRetiredRequest() {
        fun round(index: Int) = BenchmarkRoundMetrics(
            index,
            1,
            1,
            false,
            "stop",
            true,
            settingsConfirmedByProvider = true,
            settingsConfirmationOwner = BenchmarkSettingsConfirmationOwner(benchmarkHash("invocation-$index"), benchmarkHash("physical-$index"))
        )
        val first = round(1)
        val second = round(2)
        val sample = BenchmarkSample(
            "settings",
            "Settings",
            "tools",
            BenchmarkOutcome.PASSED,
            rounds = listOf(first, second),
            physicalRequestIds = listOf("physical-1", "physical-2"),
            invocationIds = listOf("invocation-1", "invocation-2")
        )
        assertTrue(sample.withVerifiedRoundSettings().effectiveSettingsConfirmed)
        assertFalse(sample.copy(rounds = listOf(first, second.copy(settingsConfirmationOwner = null))).withVerifiedRoundSettings().effectiveSettingsConfirmed)
        assertFalse(sample.copy(rounds = listOf(first, second.copy(terminalReceived = false))).withVerifiedRoundSettings().effectiveSettingsConfirmed)
        assertFalse(sample.copy(rounds = listOf(first, second.copy(settingsConfirmationOwner = first.settingsConfirmationOwner))).withVerifiedRoundSettings().effectiveSettingsConfirmed)
        assertFalse(sample.copy(physicalRequestIds = sample.physicalRequestIds + "physical-retry").withVerifiedRoundSettings().effectiveSettingsConfirmed)
        assertFalse(sample.copy(invocationIds = listOf("invocation-1", "unrelated")).withVerifiedRoundSettings().effectiveSettingsConfirmed)
    }

    @Test fun providerConfirmationKeepsItsPhysicalOwnerAndRejectsConflictingOwners() = runTest {
        fun confirmation(attempt: String, advisory: String? = null) = ProviderEvent.Usage(
            effectiveSettingsConfirmed = true,
            invocationId = "invocation",
            reasoningControlReceipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt(
                false,
                null,
                false,
                "UNVERIFIED",
                physicalAttemptId = attempt
            ),
            advisoryRole = advisory
        )
        val expected = BenchmarkSettingsConfirmationOwner(benchmarkHash("invocation"), benchmarkHash("physical"))
        for ((frames, owner) in listOf(
            listOf(confirmation("physical"), confirmation("advisory", "reviewer")) to expected,
            listOf(confirmation("physical"), confirmation("other")) to null
        )) {
            val runner = BenchmarkRunner({ _, _ ->
                session(
                    flow {
                        frames.forEach { emit(it) }
                        emit(ProviderEvent.TextDelta("READY"))
                        emit(ProviderEvent.Completed)
                    }
                )
            })
            val sample = runner.run(BenchmarkCase("settings", "Settings", "task", "Return READY", "READY"), false)
            assertEquals(true, sample.rounds.single().settingsConfirmedByProvider)
            assertEquals(owner, sample.rounds.single().settingsConfirmationOwner)
            val retained = sample.copy(physicalRequestIds = listOf("physical"), invocationIds = listOf("invocation"))
            assertEquals(owner != null, retained.withVerifiedRoundSettings().effectiveSettingsConfirmed)
        }
    }

    @Test fun adapterSettingsAreRetainedPerRoundWithoutClaimingProviderConfirmation() = runTest {
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.RequestConfigured(requestedOutputTokens = 2048, effectiveOutputTokens = 1024, advertisedToolCount = tools.size))
                    emit(ProviderEvent.RequestConfigured(serializedOutputTokens = 512))
                    emit(ProviderEvent.Usage(inputTokens = 17, outputTokens = 2, cachedPromptTokens = 0))
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("first", "benchmark_lookup", buildJsonObject { put("key", "parcel") }))
                    } else {
                        val result = exchanges.last().results.single().content as ToolResultContent.Text
                        emit(ProviderEvent.TextDelta(result.text))
                        emit(ProviderEvent.Usage(effectiveSettingsConfirmed = true, cachedPromptTokens = 7))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(BenchmarkCase("tool", "Tool", "tools", "Look up parcel"), true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(2, result.rounds.size)
        assertEquals(2, result.rounds[0].requestSettings.size)
        assertEquals("1024", result.rounds[0].requestSettings.first().fields["effectiveOutputTokens"])
        assertEquals("512", result.rounds[0].requestSettings.last().fields["serializedOutputTokens"])
        assertNull(result.rounds[0].settingsConfirmedByProvider)
        assertEquals(true, result.rounds[1].settingsConfirmedByProvider)
        assertNull(result.rounds[1].settingsConfirmationOwner)
        assertFalse(result.effectiveSettingsConfirmed)
        assertEquals(listOf(0, 7), result.rounds[1].cacheObservations.map { it.cachedPromptTokens })
    }
}
