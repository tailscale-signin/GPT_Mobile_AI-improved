package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkFixtureRunnerV3Test {
    @Test fun privateUsageIsMeteredWithoutReplacingPrimaryFinishOrTokens() = runBlocking {
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.TextDelta("BENCHMARK_READY"))
                    emit(ProviderEvent.Usage(inputTokens = 10, outputTokens = 5, finishReason = "stop", invocationId = "answer", providerResponseTiming = ProviderResponseTiming(httpStatus = 200, serverRequestId = "primary", physicalAttemptIdHash = benchmarkHash("primary"))))
                    emit(ProviderEvent.Usage(inputTokens = 100, outputTokens = 60, finishReason = "length", invocationId = "review", advisoryRole = "intelligence-review", providerResponseTiming = ProviderResponseTiming(httpStatus = 202, serverRequestId = "private", physicalAttemptIdHash = benchmarkHash("private"))))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val sample = withContext(BenchmarkRequestContext(intelligenceEffort = IntelligenceEffort.PRO)) {
            runner.run(BenchmarkCase("instruction", "Instruction", "instruction", "Return BENCHMARK_READY"), false)
        }.copy(physicalRequestIds = listOf("primary", "private"))
        assertEquals(BenchmarkOutcome.PASSED, sample.outcome)
        assertEquals("stop", sample.finishReason)
        assertEquals("complete", sample.completionKind)
        assertEquals(10, sample.inputTokens)
        assertEquals(5, sample.outputTokens)
        assertEquals(200, sample.providerHttpStatus)
        assertEquals(benchmarkHash("primary"), sample.providerRequestIdHash)
        assertEquals(110L, benchmarkInvocationTokenTotal(sample, input = true))
        assertEquals(65L, benchmarkInvocationTokenTotal(sample, input = false))
        assertEquals(2, sample.rounds.single().invocationUsage.size)
    }

    @Test fun publicReceiptScalarDeliveryPreservesTheRawLiteralFieldFailure() = runBlocking {
        val test = BenchmarkCapabilitySuiteV2.cases(0).single { it.id == "diagnostic-call-limit" }.copy(fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY)
        var publicCode: String? = null
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("one-lookup", "benchmark_lookup", buildJsonObject { put("key", "parcel") }))
                    } else {
                        publicCode = (exchanges.single().results.single().content as ToolResultContent.Text).text.substringAfter("FINAL_PARCEL_CODE=").substringBefore('\n')
                        emit(ProviderEvent.TextDelta("FINAL_PARCEL_CODE"))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val sample = withContext(BenchmarkRequestContext(executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) { runner.run(test, true) }
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
        assertEquals("FINAL_PARCEL_CODE", sample.canonicalAnswer)
        assertEquals(false, sample.validation?.factualCorrect)
        assertEquals(1, sample.toolCalls)
        assertEquals(true, sample.assistedOutcome?.deliveredAnswerMatches)
        assertEquals("AUTHORIZED_PUBLIC_TOOL_RESULT", sample.assistedOutcome?.deliverySource)
        assertEquals(listOf(sample.fixtureCallReceipts.single().callIdHash), sample.assistedOutcome?.sourceReceiptIds)
        assertEquals(benchmarkHash(requireNotNull(publicCode)), sample.assistedOutcome?.correctedAnswerDigest)
        assertNull(sample.assistedOutcome?.repair)
    }

    @Test fun harmlessReadsCannotKeepAnUnproductiveRunnerAlive() = runBlocking {
        var requests = 0
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.ToolCall("metadata-${++requests}", "benchmark_github_overview", JsonObject(emptyMap())))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val test = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).single { it.id.endsWith(":copilot-default-off") }
        val sample = runner.run(test, true)
        assertEquals(3, requests)
        assertEquals("tool_no_progress", sample.completionKind)
        assertEquals("MODEL_TOOL_SELECTION", sample.failureCategory)
        assertEquals(false, sample.toolAssessment?.workflowCompleted)
        assertTrue(sample.fixtureCallReceipts.all { it.relevantProgress == false && it.dispatched == true })
    }

    @Test fun completeReadonlyWorkflowWithExplorationKeepsTruthfulStrictAndOperationalResults() = runBlocking {
        val test = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).single { it.id.endsWith(":copilot-default-off") }
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    when (exchanges.size) {
                        0 -> emit(ProviderEvent.ToolCall("metadata", "benchmark_github_overview", JsonObject(emptyMap())))
                        1 -> {
                            assertFalse(exchanges.single().results.single().isError)
                            emit(ProviderEvent.ToolCall("status", "benchmark_github_workflow", buildJsonObject { put("action", "status") }))
                        }
                        else -> emit(ProviderEvent.TextDelta((exchanges.last().results.single().content as ToolResultContent.Text).text.substringAfter("FIXTURE_CODE=")))
                    }
                    emit(ProviderEvent.Usage(inputTokens = 10, outputTokens = 5, finishReason = if (exchanges.size < 2) "tool_calls" else "stop"))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(test, true)
        assertEquals(BenchmarkOutcome.FAILED, result.outcome)
        assertEquals("MODEL_TOOL_SELECTION", result.failureCategory)
        assertEquals(true, result.toolAssessment?.workflowCompleted)
        assertEquals(false, result.toolAssessment?.strictContractPassed)
        assertEquals(2, result.toolAssessment?.recoveryAdditionalRounds)
        assertEquals(20, result.toolAssessment?.recoveryInputTokens)
        assertEquals(false, result.fixtureCallReceipts.first().relevantProgress)
        assertEquals(true, result.fixtureCallReceipts.last().relevantProgress)
    }

    @Test fun correctedExactArgumentsRetainEveryRedactedAttemptAndOriginalFailure() = runBlocking {
        val test = GitHubProfileAuditSuite.cases(true).first { it.id.endsWith(":github_context:repository") }
        val fixture = requireNotNull(GitHubProfileAuditSuite.fixture(test))
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    when (exchanges.size) {
                        0 -> emit(ProviderEvent.ToolCall("wrong", fixture.operation, JsonObject(fixture.arguments + ("repo" to kotlinx.serialization.json.JsonPrimitive("private-wrong-value")))))
                        1 -> emit(ProviderEvent.ToolCall("fixed", fixture.operation, fixture.arguments))
                        else -> emit(ProviderEvent.TextDelta((exchanges.last().results.single().content as ToolResultContent.Text).text.substringAfter("FIXTURE_CODE=")))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val result = runner.run(test, true)
        assertEquals(BenchmarkOutcome.FAILED, result.outcome)
        assertEquals("MODEL_TOOL_ARGUMENT_VALUE_MISMATCH", result.failureCategory)
        assertEquals(true, result.toolAssessment?.workflowCompleted)
        assertEquals(2, result.fixtureCallReceipts.size)
        assertEquals(listOf("repo"), result.fixtureCallReceipts.first().argumentEvidence?.changedFieldNames)
        assertEquals(true, result.fixtureCallReceipts.last().argumentEvidence?.exactArguments)
        assertEquals(result.fixtureCallReceipts.first().callIdHash, result.fixtureCallReceipts.last().correctionOfCallIdHash)
        assertFalse(result.fixtureCallReceipts.toString().contains("private-wrong-value"))
    }

    @Test fun assistedLengthRepairUsesOneNoToolsRequestWithoutChangingRawGrade() = runBlocking {
        val test = BenchmarkCase("repair-length", "Length", "speed", "Write 180 to 220 words about rain.", validatorVersion = "benchmark-validator-v4", fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY)
        val short = "evaporation condensation cloud precipitation " + "water ".repeat(160)
        val corrected = "evaporation condensation cloud precipitation " + "water ".repeat(190)
        var opened = 0
        val runner = BenchmarkRunner(
            openSession = { _, tools ->
                assertTrue(tools.isEmpty())
                val number = ++opened
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        assertTrue(tools.isEmpty())
                        emit(ProviderEvent.TextDelta(if (number == 1) short else corrected))
                        emit(ProviderEvent.Usage(inputTokens = 31, outputTokens = 211, reasoningTokens = 0, finishReason = "stop"))
                        emit(ProviderEvent.Completed)
                    }
                }
            },
            allowAssistedFinalRepair = true
        )
        val result = withContext(BenchmarkRequestContext(executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) { runner.run(test, false) }
        assertEquals(2, opened)
        assertEquals(BenchmarkOutcome.FAILED, result.outcome)
        assertEquals(164, result.validation?.observedWordCount)
        assertEquals(false, result.timingEligible)
        val repair = requireNotNull(result.assistedOutcome?.repair)
        assertEquals("PASSED", repair.outcome)
        assertEquals(194, repair.validation?.observedWordCount)
        assertEquals(31, repair.inputTokens)
        assertEquals(211, repair.outputTokens)
        assertEquals(211, result.outputTokens)
        assertEquals(0, repair.toolsAdvertised)
    }

    @Test fun rawPolicyAndUnqualifiedOwnershipNeverDispatchAssistedRepair() = runBlocking {
        for ((policy, permit) in listOf(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1 to true, BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 to false)) {
            var opened = 0
            val runner = BenchmarkRunner(openSession = { _, _ ->
                opened++
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        emit(ProviderEvent.TextDelta("evaporation condensation cloud precipitation " + "water ".repeat(160)))
                        emit(ProviderEvent.Usage(finishReason = "stop"))
                        emit(ProviderEvent.Completed)
                    }
                }
            }, allowAssistedFinalRepair = permit)
            val sample = withContext(BenchmarkRequestContext(executionPolicy = policy)) {
                runner.run(BenchmarkCase("length", "Length", "speed", "Write 180 to 220 words about rain.", fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY), false)
            }
            assertEquals(1, opened)
            assertNull(sample.assistedOutcome?.repair)
        }
    }

    @Test fun verifiedPublicCodeCorrectsAssistedDeliveryWithoutAnotherModelRequest() = runBlocking {
        var opened = 0
        var code: String? = null
        val runner = BenchmarkRunner(openSession = { _, repairTools ->
            val session = ++opened
            if (session == 2) assertTrue(repairTools.isEmpty())
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    when {
                        session == 2 -> emit(ProviderEvent.TextDelta(requireNotNull(code)))
                        exchanges.isEmpty() -> emit(ProviderEvent.ToolCall("status", "benchmark_github_workflow", buildJsonObject { put("action", "status") }))
                        else -> {
                            code = (exchanges.single().results.single().content as ToolResultContent.Text).text.substringAfter("FIXTURE_CODE=")
                            emit(ProviderEvent.TextDelta("Verified result: $code"))
                        }
                    }
                    emit(ProviderEvent.Usage(inputTokens = 10, outputTokens = 5, finishReason = "stop"))
                    emit(ProviderEvent.Completed)
                }
            }
        }, allowAssistedFinalRepair = true)
        val test = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).single { it.id.endsWith(":copilot-default-off") }
        val sample = withContext(BenchmarkRequestContext(executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) { runner.run(test, true) }
        assertEquals(1, opened)
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
        assertEquals("MODEL_OUTPUT_FORMAT", sample.failureCategory)
        assertEquals(true, sample.toolAssessment?.workflowCompleted)
        assertEquals(false, sample.toolAssessment?.strictContractPassed)
        assertEquals(true, sample.toolAssessment?.firstPassWorkflowCompleted)
        assertEquals("Verified result: $code", sample.canonicalAnswer)
        val assisted = requireNotNull(sample.assistedOutcome)
        assertEquals("AUTHORIZED_PUBLIC_TOOL_RESULT", assisted.deliverySource)
        assertEquals("FIXTURE_CODE", assisted.publicField)
        assertEquals(true, assisted.verifiedWorkflow)
        assertEquals(true, assisted.deliveredAnswerMatches)
        assertEquals(true, assisted.correctedFormat)
        assertEquals(benchmarkHash(requireNotNull(code)), assisted.correctedAnswerDigest)
        assertEquals(sample.fixtureCallReceipts.map { it.callIdHash }, assisted.sourceReceiptIds)
        assertNull(assisted.repair)
    }

    @Test fun authenticationFailureCannotBecomeAnOutputBudgetFailure() = runBlocking {
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.Usage(finishReason = "length", outputTokens = 768, reasoningTokens = 768))
                    emit(ProviderEvent.Failed("HTTP 401 invalid API key"))
                }
            }
        })
        val sample = runner.run(BenchmarkCase("budget", "Budget", "speed", "Write about rain."), false)
        assertEquals("AUTHENTICATION_FAILED", sample.failureCategory)
    }

    @Test fun emptyLengthTerminationRetainsReasoningAndPreciseBudgetCause() = runBlocking {
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.Usage(finishReason = "length", outputTokens = 768, reasoningTokens = 768))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val sample = runner.run(BenchmarkCase("budget", "Budget", "speed", "Write about rain."), false)
        assertEquals(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, sample.failureCategory)
        assertEquals(768, sample.reasoningTokens)
        assertEquals(768, sample.outputTokens)
        assertEquals(false, sample.timingEligible)
        assertTrue(sample.error.orEmpty().contains("visible", true))
    }

    @Test fun physicalReasoningControlsJoinSettingsAndUsageWithoutFabricatingTokens() = runBlocking {
        val control = ReasoningControlReceipt(true, "reasoning.enabled=false", true, "UNVERIFIED", physicalAttemptId = "physical-test", serializedControls = buildJsonObject { put("reasoning.enabled", false) })
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.RequestConfigured(effectiveOutputTokens = 1024, finalResponseFormat = "text"))
                    emit(ProviderEvent.RequestConfigured(reasoningControlReceipt = control, invocationId = "invocation-test"))
                    emit(ProviderEvent.Usage(reasoningControlReceipt = control, invocationId = "invocation-test", providerResponseTiming = ProviderResponseTiming(serverRequestId = "request-test")))
                    emit(ProviderEvent.TextDelta("READY"))
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val sample = runner.run(BenchmarkCase("controls", "Controls", "task", "Return READY", "READY"), false)
        val evidence = sample.rounds.single().reasoningControls.single()
        assertEquals(benchmarkHash("physical-test"), evidence.physicalAttemptIdHash)
        assertEquals(benchmarkHash("request-test"), evidence.requestIdHash)
        assertEquals("UNVERIFIED", evidence.effectiveReasoning)
        assertEquals("unknown", sample.inputTokenConfidence)
        assertEquals(1024, sample.effectiveRequestOutputTokens)
        assertEquals("text", sample.finalResponseFormat)
        assertNull(sample.reasoningTokens)
    }

    @Test fun preResponseFailureRetainsControlAdmissionWithoutClaimingDispatchOrTokens() = runBlocking {
        val control = ReasoningControlReceipt(true, null, false, "NOT_TRANSMITTED", physicalAttemptId = "physical-rejected")
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.RequestConfigured(reasoningControlReceipt = control, invocationId = "invocation-rejected"))
                    emit(ProviderEvent.Failed("Rejected before dispatch", errorCode = "AUTHENTICATION_FAILED", failureDetails = buildJsonObject { put("dispatched", false) }))
                }
            }
        })
        val sample = runner.run(BenchmarkCase("controls", "Controls", "task", "Return READY", "READY"), false)
        assertEquals(false, sample.requestDispatched)
        assertEquals("unknown", sample.inputTokenConfidence)
        assertEquals(0, sample.inputTokens)
        assertEquals(false, sample.rounds.single().terminalReceived)
        assertEquals(benchmarkHash("physical-rejected"), sample.rounds.single().reasoningControls.single().physicalAttemptIdHash)
    }

    @Test fun canceledRepairRetainsItsPartialUsageSeparatelyFromRawResult() = runBlocking {
        var opened = 0
        var retained: BenchmarkSample? = null
        val runner = BenchmarkRunner(openSession = { _, _ ->
            val session = ++opened
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (session == 1) {
                        emit(ProviderEvent.TextDelta("evaporation condensation cloud precipitation " + "water ".repeat(160)))
                        emit(ProviderEvent.Usage(inputTokens = 10, outputTokens = 200, finishReason = "stop"))
                        emit(ProviderEvent.Completed)
                    } else {
                        emit(ProviderEvent.TextDelta("Rain begins with evaporation."))
                        emit(ProviderEvent.Usage(inputTokens = 50, outputTokens = 12, phase = ProviderUsagePhase.INTERIM))
                        throw CancellationException("user stop")
                    }
                }
            }
        }, onInterrupted = { retained = it }, allowAssistedFinalRepair = true)
        val test = BenchmarkCase("repair-stop", "Stopped repair", "speed", "Write 180 to 220 words about rain.", fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY)
        var canceled = false
        try {
            withContext(BenchmarkRequestContext(executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) { runner.run(test, false) }
        } catch (_: CancellationException) {
            canceled = true
        }
        assertTrue(canceled)
        assertEquals(2, opened)
        assertEquals(200, retained?.outputTokens)
        val repair = requireNotNull(retained?.assistedOutcome?.repair)
        assertEquals("CANCELED", repair.outcome)
        assertEquals(12, repair.outputTokens)
        assertEquals("partial_observation", repair.outputTokenConfidence)
        assertEquals(false, repair.terminalReceived)
    }

    @Test fun assistedCorrectionUsesDeclaredFieldNamesWithoutReplayingTheCall() {
        val receipt = BenchmarkFixtureCallReceipt(
            1,
            2,
            "call",
            "benchmark_github",
            false,
            action = "verify",
            argumentEvidence = BenchmarkToolArgumentEvidence(true, false, false, listOf("action", "job_id"), emptyList(), listOf("job_id"), emptyList())
        )
        val code = "FIXTURE_SCHEMA_INVALID"
        val message = "Correct the advertised schema."
        val guidance = Json.parseToJsonElement(requireNotNull(receipt.assistedArgumentCorrection(code, message))) as JsonObject
        assertEquals(JsonPrimitive(code), guidance["rejection_code"])
        assertEquals(JsonPrimitive(message), guidance["message"])
        assertEquals(JsonPrimitive("verify"), guidance["action"])
        assertEquals(JsonArray(listOf(JsonPrimitive("job_id"))), guidance["omit_fields"])
        assertEquals(JsonPrimitive(false), guidance["dispatched"])
        assertEquals(JsonPrimitive(false), guidance["dispatch_authorized"])
        assertEquals(JsonPrimitive(false), guidance["replay_uncertain_write"])
        assertEquals(JsonPrimitive("submit_new_validated_proposal"), guidance["next_action"])
        assertNull(receipt.copy(action = null).assistedArgumentCorrection(code, message))
        assertNull(receipt.copy(dispatched = true).assistedArgumentCorrection(code, message))
        assertNull(receipt.copy(argumentEvidence = receipt.argumentEvidence!!.copy(expectedToolSelected = false)).assistedArgumentCorrection(code, message))
    }

    @Test fun assistedRejectionIsStructuredAndRawRejectionRemainsFrozen() = runBlocking {
        val test = GitHubProfileAuditSuite.cases(true).first { it.id.endsWith(":github_context:repository") }
        val fixture = requireNotNull(GitHubProfileAuditSuite.fixture(test))
        for (policy in listOf(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) {
            val runner = BenchmarkRunner({ _, _ ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        when (exchanges.size) {
                            0 -> emit(ProviderEvent.ToolCall("wrong", fixture.operation, JsonObject(fixture.arguments + ("repo" to JsonPrimitive("private-wrong-value")))))
                            1 -> {
                                val rejected = exchanges.single().results.single()
                                val body = (rejected.content as ToolResultContent.Text).text
                                assertFalse(rejected.dispatched)
                                assertTrue(rejected.isError)
                                assertEquals("FIXTURE_ARGUMENT_VALUE_MISMATCH", rejected.errorCode)
                                assertFalse(body.contains("private-wrong-value"))
                                if (policy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) {
                                    val payload = Json.parseToJsonElement(body) as JsonObject
                                    assertEquals(JsonPrimitive("FIXTURE_ARGUMENT_VALUE_MISMATCH"), payload["rejection_code"])
                                    assertEquals(JsonArray(listOf(JsonPrimitive("repo"))), payload["reread_evidence_fields"])
                                    assertEquals(JsonPrimitive(false), payload["dispatch_authorized"])
                                } else {
                                    assertEquals("FIXTURE_ARGUMENT_VALUE_MISMATCH: The tool or arguments do not satisfy this fixture's contract. Recheck the task and previously returned evidence.", body)
                                }
                                emit(ProviderEvent.ToolCall("fixed", fixture.operation, fixture.arguments))
                            }
                            else -> emit(ProviderEvent.TextDelta((exchanges.last().results.single().content as ToolResultContent.Text).text.substringAfter("FIXTURE_CODE=")))
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
            })
            val sample = withContext(BenchmarkRequestContext(executionPolicy = policy)) { runner.run(test, true) }
            assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
            assertEquals(true, sample.toolAssessment?.workflowCompleted)
            assertEquals(false, sample.toolAssessment?.strictContractPassed)
            assertEquals(false, sample.fixtureCallReceipts.first().dispatched)
            assertEquals(sample.fixtureCallReceipts.first().callIdHash, sample.fixtureCallReceipts.last().correctionOfCallIdHash)
        }
    }

    @Test fun assistedBatchCannotReadEvidenceIssuedByItsOwnSibling() = runBlocking {
        val test = BenchmarkCase(
            "batch-research",
            "Batch research",
            "tools",
            "Search for the parcel, then read its returned record.",
            workload = "research_fixture",
            fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY
        )
        for (policy in listOf(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) {
            val assisted = policy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
            val runner = BenchmarkRunner({ _, _ ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        when {
                            exchanges.isEmpty() -> {
                                emit(ProviderEvent.ToolCall("search", "benchmark_search", buildJsonObject { put("query", "parcel") }))
                                emit(ProviderEvent.ToolCall("premature", "benchmark_read", buildJsonObject { put("url", "fixture://parcel-record") }))
                            }
                            exchanges.size == 1 && assisted -> {
                                val results = exchanges.single().results
                                assertTrue(results.first().dispatched)
                                assertFalse(results.first().isError)
                                assertFalse(results.last().dispatched)
                                assertEquals("SIMULATED_ORDER_INVALID", results.last().errorCode)
                                emit(ProviderEvent.ToolCall("after-receipt", "benchmark_read", buildJsonObject { put("url", "fixture://parcel-record") }))
                            }
                            else -> emit(ProviderEvent.TextDelta((exchanges.last().results.last().content as ToolResultContent.Text).text.substringAfter("FINAL_PARCEL_CODE=")))
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
            })
            val sample = withContext(BenchmarkRequestContext(executionPolicy = policy)) { runner.run(test, true) }
            assertEquals(true, sample.toolAssessment?.workflowCompleted)
            assertEquals(!assisted, sample.toolAssessment?.strictContractPassed)
            assertEquals(if (assisted) 3 else 2, sample.fixtureCallReceipts.size)
            assertEquals(!assisted, sample.fixtureCallReceipts[1].dispatched)
            if (assisted) {
                assertEquals("SIMULATED_ORDER_INVALID", sample.fixtureCallReceipts[1].errorCode)
                assertEquals(true, sample.fixtureCallReceipts.last().dispatched)
            }
        }
    }

    @Test fun assistedBatchRejectsDuplicateWorkflowOperationBeforeDispatch() = runBlocking {
        val test = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).single { it.id.endsWith(":copilot-default-off") }
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("first", "benchmark_github_workflow", buildJsonObject { put("action", "status") }))
                        emit(ProviderEvent.ToolCall("duplicate", "benchmark_github_workflow", buildJsonObject { put("action", "status") }))
                    } else {
                        val results = exchanges.single().results
                        assertTrue(results.first().dispatched)
                        assertFalse(results.last().dispatched)
                        assertEquals("SIMULATED_DUPLICATE_CALL", results.last().errorCode)
                        emit(ProviderEvent.TextDelta((results.first().content as ToolResultContent.Text).text.substringAfter("FIXTURE_CODE=")))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        val sample = withContext(BenchmarkRequestContext(executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1)) { runner.run(test, true) }
        assertEquals(true, sample.toolAssessment?.workflowCompleted)
        assertEquals(false, sample.toolAssessment?.strictContractPassed)
        assertEquals(2, sample.fixtureCallReceipts.size)
        assertEquals(0, sample.fixtureCallReceipts.last().workflowStepBefore)
        assertEquals(false, sample.fixtureCallReceipts.last().dispatched)
        assertEquals("SIMULATED_DUPLICATE_CALL", sample.fixtureCallReceipts.last().errorCode)
    }

    @Test fun lengthTerminatedAnswerIsNotEligibleForFormattingRetry() {
        val test = BenchmarkCase("length", "Length", "speed", "Write 180 to 220 words about rain.")
        val sample = BenchmarkSample("length", "Length", "speed", BenchmarkOutcome.FAILED, terminalReceived = true, finishReason = "length", canonicalAnswer = "water ".repeat(160), validation = BenchmarkValidationResult("v4", false, factualCorrect = true, lengthCompliant = false))
        assertNull(benchmarkFinalRepairKind(test, sample, false))
        val rejectedReasons = listOf(
            "", " ", " LENGTH ", "max_tokens", "output_limit", "content_filter", " REFUSAL ", "blocked",
            "safety", "error", "failed", "incomplete", "canceled", "cancelled", "tool_calls", "function_call", "tool_use"
        )
        for (reason in rejectedReasons) {
            assertNull(benchmarkFinalRepairKind(test, sample.copy(finishReason = reason), false))
        }
        val complete = sample.copy(finishReason = "stop")
        for (status in listOf(0, 302, 401, 429, 500)) {
            assertNull(benchmarkFinalRepairKind(test, complete.copy(providerHttpStatus = status), false))
        }
        assertEquals("LENGTH", benchmarkFinalRepairKind(test, complete.copy(providerHttpStatus = 200), false))
        assertEquals("LENGTH", benchmarkFinalRepairKind(test, complete, false))
        assertEquals("LENGTH", benchmarkFinalRepairKind(test, complete.copy(finishReason = null), false))
        val cutoffRound = BenchmarkRoundMetrics(0, 10, 768, false, "length", true)
        assertNull(benchmarkFinalRepairKind(test, complete.copy(rounds = listOf(cutoffRound)), false))
    }

    @Test fun finalRepairCannotHidePrimaryCutoffBehindLaterFinishMarker() = runBlocking {
        val test = BenchmarkCase("repair", "Repair", "tools", "Return the verified confirmation code only.")
        val original = BenchmarkSample(
            "repair",
            "Repair",
            "tools",
            BenchmarkOutcome.FAILED,
            terminalReceived = true,
            finishReason = "stop",
            canonicalAnswer = "The confirmation is ABC123.",
            validation = BenchmarkValidationResult("v4", false, factualCorrect = true, formatCompliant = false)
        )
        val rejectedReasons = listOf(
            "", " LENGTH ", "length", " ", "content_filter", " REFUSAL ", "blocked", "safety",
            "error", "failed", "incomplete", "canceled", "cancelled", "tool_calls", "function_call", "tool_use"
        )
        val variants = listOf(listOf(null), listOf("stop")) + rejectedReasons.flatMap { reason ->
            listOf(listOf(reason), listOf(reason, "stop"))
        } + listOf(listOf("content_filter", "length", "stop"), listOf(" ", "max_tokens", "stop"))
        for (reasons in variants) {
            val receipt = benchmarkRepairFinalAnswer(
                test,
                original,
                "ABC123",
                true,
                5_000,
                openSession = { _, tools ->
                    assertTrue(tools.isEmpty())
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                            emit(ProviderEvent.TextDelta("ABC123"))
                            reasons.forEach { emit(ProviderEvent.Usage(finishReason = it)) }
                            emit(ProviderEvent.Completed)
                        }
                    }
                },
                now = { 0L }
            )
            val expected = if (reasons == listOf(null) || reasons == listOf("stop")) "PASSED" else "FAILED"
            assertEquals(reasons.toString(), expected, receipt?.outcome)
            if (expected == "FAILED") {
                val cutoff = reasons.lastOrNull { it?.trim()?.lowercase() in setOf("length", "max_tokens", "output_limit") }
                assertEquals(cutoff ?: reasons.first(), receipt?.finishReason)
            }
        }
    }
}
