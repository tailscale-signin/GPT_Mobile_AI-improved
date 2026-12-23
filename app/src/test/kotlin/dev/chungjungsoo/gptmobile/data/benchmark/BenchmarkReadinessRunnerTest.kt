package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.localruntime.GenerationConfigReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkReadinessRunnerTest {
    private val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val plan = listOf(BenchmarkIntelligenceFixtures.batches(0).first())
    private fun metadata(local: Boolean): BenchmarkReadinessReceipt {
        val required = if (local) setOf("configuration", "model_header", "initialization", "tokenizer", "memory") else setOf("configuration")
        val checks = listOf("configuration", "model_header", "initialization", "tokenizer", "memory").map { id ->
            BenchmarkReadinessCheck(
                id,
                when {
                    id !in required -> BenchmarkReadinessStatus.NOT_REQUIRED
                    id in setOf("configuration", "model_header") -> BenchmarkReadinessStatus.PASSED
                    else -> BenchmarkReadinessStatus.UNKNOWN
                }
            )
        }
        return BenchmarkReadinessReceipt(1, null, checks, required, policy)
    }
    private fun cleanup(safe: Boolean = true) = RuntimeCleanupReceipt("probe", requiredActions = setOf("close_conversation"), obligationsObserved = true, nativeClosureConfirmed = true.takeIf { safe }, conversationClosed = true, engineHealthy = true.takeIf { safe })
    private fun passed(test: BenchmarkCase, key: String?, local: Boolean = true): BenchmarkSample {
        val configuration = GenerationConfigReceipt(test.id, 1, "engine", null, 256, measuredPromptTokens = 10, structuredOutputCompatibilityKey = key, observedAtElapsedMs = 1)
        val execution = RuntimeExecutionReceipt(runtimeRequestId = test.id, nativeEntered = true, nativeReturned = true, terminalKind = "eos", promptTokens = 10, sampledTokens = 10, configuration = configuration)
        val answer = test.expected ?: "READY"
        return BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PASSED, outputCharacters = answer.length, canonicalAnswer = answer, terminalReceived = true, requestDispatched = true, runtimeExecutions = if (local) listOf(execution) else emptyList(), runtimeCleanup = cleanup().takeIf { local }, adapterRequestSettings = if (local || test.responseSchemaJson == null) emptyMap() else mapOf("responseFormatMode" to "JSON_SCHEMA_STRICT", "responseSchemaDigest" to benchmarkHash(test.responseSchemaJson), "responseSchemaContract" to "CHAT_COMPLETIONS", "responseFormatDigest" to benchmarkHash("wire:${test.responseSchemaJson}")))
    }
    private fun failed(test: BenchmarkCase, code: String, safe: Boolean = true) = BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.ERROR, canonicalAnswer = "{\"Math\":", failureCategory = code, failure = BenchmarkFailure(code, "generation", "Retained primary failure"), runtimeCleanup = cleanup(safe))

    private fun visibleBudget() = BenchmarkOutputBudgetDecision(BENCHMARK_VISIBLE_ANSWER_POLICY, "speed", 880, 880, 0, 2048, "bound-model-route-policy", "visible-envelope-requires-workload-canary")

    private fun visibleCutoff(test: BenchmarkCase): BenchmarkSample {
        val cause = requireNotNull(benchmarkOutputBudgetFailure("length", 0, 880, 880))
        return BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PARTIAL, outputTokens = 880, reasoningTokens = 880, reasoningTokenConfidence = "final_reported", finishReason = "length", failureCategory = cause.code, failure = cause, terminalReceived = true, requestDispatched = true, requestAdmitted = true, providerHttpStatus = 200, cleanupReceipt = "not_required")
    }

    @Test fun passingCanaryRequiresConsistentFinalTermination() = runTest {
        val plain = BenchmarkCase("plain", "Plain", "task", "Reply READY", "READY")
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val reasons = listOf(
            null, "stop", "response.completed", "content_filter", "refusal", "blocked", "safety",
            "error", "failed", "incomplete", "canceled", "cancelled", "length", " MAX_TOKENS ",
            "tool_calls", "function_call", "tool_use", " "
        )
        for (target in listOf("readiness-text", "readiness-visible-answer-0")) {
            for (reason in reasons) {
                val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                    val sample = passed(test, null, false).copy(
                        cleanupReceipt = "not_required",
                        providerHttpStatus = 200,
                        finishReason = reason.takeIf { test.id == target }
                    )
                    sample.also { retain(it) }
                }, {}).run(
                    listOf(plain, speed),
                    policy,
                    false,
                    false,
                    outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                    initialOutputBudgets = mapOf("speed" to visibleBudget())
                )
                val expected = reason in listOf(null, "stop", "response.completed")
                val probe = result.probes.single { it.id == target }
                assertEquals("$target: $reason", expected, result.ready)
                assertEquals("$target: $reason", expected, probe.passed)
                assertEquals(BenchmarkOutcome.PASSED, probe.sample?.outcome)
            }
        }
    }

    @Test fun readinessPassPreservesToolRequestCompatibilityAndRejectsContradictoryTransport() {
        for (id in listOf("readiness-text", "readiness-json-example", "readiness-tools", "readiness-engineering-chain")) {
            val sample = passed(BenchmarkCase(id, "Canary", "task", "Reply READY", "READY"), null, false)
            for (reason in listOf("tool_calls", "function_call", "tool_use")) {
                assertEquals(
                    id,
                    id in setOf("readiness-tools", "readiness-engineering-chain"),
                    sample.copy(finishReason = reason).readinessPassConsistent()
                )
            }
            assertTrue(sample.copy(finishReason = "stop", providerHttpStatus = 200).readinessPassConsistent())
            assertFalse(sample.copy(finishReason = "stop", providerHttpStatus = 429).readinessPassConsistent())
            assertFalse(sample.copy(finishReason = "stop", answerTruncated = true).readinessPassConsistent())
            val cutoff = BenchmarkRoundMetrics(0, 10, 10, false, "length", true)
            assertFalse(sample.copy(finishReason = "stop", rounds = listOf(cutoff)).readinessPassConsistent())
        }
    }

    @Test fun passingCanaryRejectsRetainedTerminalFailure() {
        for (id in listOf("readiness-text", "readiness-json-example", "readiness-tools", "readiness-engineering-chain")) {
            val sample = passed(BenchmarkCase(id, "Canary", "task", "Reply READY", "READY"), null, false)
            val failure = BenchmarkFailure("NETWORK_ERROR", "provider", "Request failed")
            assertTrue(sample.copy(failure = null, failureCategory = null).readinessPassConsistent())
            assertFalse(sample.copy(failure = failure).readinessPassConsistent())
            assertFalse(sample.copy(failureCategory = failure.code).readinessPassConsistent())
            assertFalse(sample.copy(failureCategory = "").readinessPassConsistent())
            assertFalse(sample.copy(failure = failure, failureCategory = failure.code).readinessPassConsistent())
            assertEquals(BenchmarkOutcome.PASSED, sample.outcome)
        }
    }

    @Test fun successfulReadyProbeDoesNotQualifyAVisibleAnswerWorkload() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val plain = BenchmarkCase("plain", "Plain", "task", "Reply READY", "READY")
        val calls = mutableListOf<BenchmarkCase>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
            calls += test
            val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
            (if (test.category == "speed") sample.copy(outcome = BenchmarkOutcome.FAILED, canonicalAnswer = "short answer", failureCategory = "MODEL_QUALITY", failure = BenchmarkFailure("MODEL_QUALITY", "validation", "Word count below the required range")) else sample).also { retain(it) }
        }, {}).run(listOf(speed, plain), policy, false, false, scopedCapabilities = true, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, initialOutputBudgets = mapOf("speed" to visibleBudget()))
        assertFalse(result.ready)
        assertTrue(result.independentCasesReady)
        assertEquals(setOf(BENCHMARK_VISIBLE_READINESS), result.scopedBlockedCheckIds)
        assertEquals(listOf("readiness-text", "readiness-visible-answer-0"), calls.map { it.id })
        assertTrue(calls.none { it.prompt == speed.prompt })
        assertTrue(calls.all { it.fixtureExecutionPolicy == "fixture-execution-v3" })
        assertEquals("visible_answer_canary_v1", calls.last().workload)
        assertEquals("SKIPPED_CAPABILITY_READINESS", benchmarkReadinessDisposition(speed, result)?.failureCategory)
        assertNull(benchmarkReadinessDisposition(plain, result))
        assertEquals(visibleBudget(), result.outputBudgets["speed"])
    }

    @Test fun retiredReasoningOnlyCanaryGetsOneSeparateRecordedBudgetProbe() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val requested = mutableListOf<Int?>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
            if (test.category == "speed") requested += context.outputBudget?.outputTokens
            (if (test.id == "readiness-visible-answer-0") visibleCutoff(test) else passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)).also { retain(it) }
        }, { saved += it }).run(listOf(speed), policy, false, false, scopedCapabilities = true, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, initialOutputBudgets = mapOf("speed" to visibleBudget()))
        assertTrue(result.ready)
        assertEquals(listOf(880, 1760), requested)
        assertEquals(3, result.probes.size)
        assertEquals(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, result.probes[1].sample?.failureCategory)
        assertEquals(880, result.probes[1].sample?.reasoningTokens)
        assertFalse(result.probes[1].passed)
        assertEquals("readiness-visible-answer-0", result.outputBudgets["speed"]?.sourceProbeId)
        assertTrue(saved.any { it.probes.size == 2 && it.outputBudgets["speed"]?.outputTokens == 1760 })
        assertEquals(BENCHMARK_WORKLOAD_READINESS_POLICY, result.workloadQualificationPolicy)
    }

    @Test fun successfulVisibleCanaryReservesObservedReasoningBeforeFreshQualification() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val requested = mutableListOf<Int>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
            val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
            val observed = if (test.category == "speed") {
                val allowance = requireNotNull(context.outputBudget).outputTokens
                requested += allowance
                sample.copy(
                    workload = test.workload,
                    attemptId = test.id,
                    physicalRequestIds = listOf("physical-${test.id}"),
                    requestAdmitted = true,
                    outputCharacters = 1201,
                    outputTokens = 542,
                    estimatedTokens = false,
                    reasoningTokens = 286,
                    reasoningTokenConfidence = "final_reported",
                    outputTokenConfidence = "final_reported",
                    finishReason = "response.completed",
                    effectiveRequestOutputTokens = allowance,
                    outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                    rounds = listOf(
                        BenchmarkRoundMetrics(
                            0, 122, 542, false, "response.completed", true,
                            reasoningTokens = 286,
                            reasoningTokenConfidence = "final_reported",
                            outputTokenConfidence = "final_reported"
                        )
                    )
                )
            } else {
                sample
            }
            observed.also { retain(it) }
        }, { saved += it }).run(
            listOf(speed),
            policy,
            false,
            false,
            scopedCapabilities = true,
            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
            initialOutputBudgets = mapOf("speed" to visibleBudget())
        )
        assertTrue(result.ready)
        assertEquals(listOf(880, 1452), requested)
        assertEquals(572, result.outputBudgets["speed"]?.reasoningReserveTokens)
        assertEquals("readiness-visible-answer-0", result.outputBudgets["speed"]?.sourceProbeId)
        assertTrue(saved.any { it.probes.size == 2 && it.outputBudgets["speed"]?.outputTokens == 1452 })
        assertEquals(3, result.probes.size)
        val initial = requireNotNull(result.probes[1].sample)
        val budget = visibleBudget()
        fun adjust(sample: BenchmarkSample, previous: Set<Pair<String, String>> = emptySet()) =
            benchmarkSuccessfulReadinessOutputBudget(budget, sample, 1, emptySet(), previous)
        assertEquals(1452, adjust(initial)?.outputTokens)
        assertNull(adjust(initial.copy(reasoningTokenConfidence = "estimated")))
        assertNull(adjust(initial.copy(effectiveRequestOutputTokens = 881)))
        assertNull(adjust(initial.copy(outputTokens = 285)))
        assertNull(adjust(initial.copy(rounds = emptyList())))
        assertNull(adjust(initial.copy(physicalRequestIds = emptyList())))
        assertNull(adjust(initial.copy(terminalReceived = false)))
        assertNull(adjust(initial.copy(workload = "speed")))
        val timing = BenchmarkProviderTimingReceipt("inv", "request", "generation", 1, 2, 3, 200)
        val round = initial.rounds.single().copy(providerTimingObservations = listOf(timing, timing))
        assertEquals(1452, adjust(initial.copy(rounds = listOf(round)))?.outputTokens)
        assertNull(adjust(initial.copy(providerRequestIdHash = "foreign", rounds = listOf(round))))
        val mixed = round.copy(providerTimingObservations = listOf(timing, timing.copy(generationIdHash = "other")))
        assertNull(adjust(initial.copy(rounds = listOf(mixed))))
        assertNull(adjust(initial.copy(rounds = listOf(round.copy(providerTimingTruncated = true)))))
        assertNull(adjust(initial, initial.readinessPhysicalIdentities()))
        assertNull(benchmarkSuccessfulReadinessOutputBudget(budget.copy(ceilingTokens = 1000), initial, 1, emptySet(), emptySet()))
    }

    @Test fun successfulCanaryCalibratesAgainstTheEarlierCutoffDebt() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val requested = mutableListOf<Int>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
            val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
            val observed = if (test.category != "speed") {
                sample
            } else {
                val allowance = requireNotNull(context.outputBudget).outputTokens
                requested += allowance
                if (test.seed == 0) {
                    visibleCutoff(test)
                } else {
                    sample.copy(
                        workload = test.workload,
                        attemptId = test.id,
                        physicalRequestIds = listOf("physical-${test.id}"),
                        requestAdmitted = true,
                        outputTokens = 542,
                        estimatedTokens = false,
                        reasoningTokens = 286,
                        reasoningTokenConfidence = "final_reported",
                        outputTokenConfidence = "final_reported",
                        finishReason = "stop",
                        effectiveRequestOutputTokens = allowance,
                        outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                        rounds = listOf(
                            BenchmarkRoundMetrics(
                                0, 122, 542, false, "stop", true,
                                reasoningTokens = 286,
                                reasoningTokenConfidence = "final_reported",
                                outputTokenConfidence = "final_reported"
                            )
                        )
                    )
                }
            }
            observed.also { retain(it) }
        }, {}).run(
            listOf(speed),
            policy,
            false,
            false,
            scopedCapabilities = true,
            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
            initialOutputBudgets = mapOf("speed" to visibleBudget())
        )
        assertTrue(result.ready)
        assertEquals(listOf(880, 1760, 2048), requested)
        assertEquals(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, result.probes[1].sample?.failureCategory)
        val budget = requireNotNull(result.outputBudgets["speed"])
        assertEquals(286, budget.minimumObservedReasoning)
        assertEquals(880, budget.maximumObservedReasoning)
        assertEquals(1168, budget.reasoningReserveTokens)
    }

    @Test fun successfulCanaryWithAmbiguousTransportDoesNotQualifyWorkload() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val timing = BenchmarkProviderTimingReceipt("inv", "request", "generation", 1, 2, 3, 200)
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
            val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
            val observed = if (test.category == "speed") {
                sample.copy(
                    providerRequestIdHash = "foreign",
                    rounds = listOf(
                        BenchmarkRoundMetrics(0, 10, 10, false, "response.completed", true, providerTimingObservations = listOf(timing))
                    )
                )
            } else {
                sample
            }
            observed.also { retain(it) }
        }, {}).run(
            listOf(speed),
            policy,
            false,
            false,
            scopedCapabilities = true,
            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
            initialOutputBudgets = mapOf("speed" to visibleBudget())
        )
        assertFalse(result.ready)
        assertFalse(result.independentCasesReady)
        assertTrue(result.probes.last().passed)
        assertEquals(BenchmarkReadinessStatus.FAILED, result.checks.single { it.id == BENCHMARK_VISIBLE_READINESS }.status)
        assertEquals(visibleBudget(), result.outputBudgets["speed"])
    }

    @Test fun passingVisibleCanaryRequiresUnambiguousRetiredGenerationEvidence() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val variants = listOf(
            "multiple-rounds", "unfinished", "truncated", "foreign-admission", "multiple-admissions", "blank-admission",
            "negative-round", "http-rejected", "http-mismatch", "http-conflicting", "http-summary-rejected",
            "matching", "missing", "http-matching", "http-unknown"
        )
        for (variant in variants) {
            val control = BenchmarkReasoningControlEvidence(
                invocationIdHash = null,
                physicalAttemptIdHash = benchmarkRequestIdentityHash("physical-one"),
                requestIdHash = null,
                generationIdHash = null,
                disableRequested = false,
                transmittedControl = null,
                transmitsDisable = false,
                providerSupport = "UNVERIFIED",
                requestedMode = null,
                configuredProfileReasoning = null,
                serializedControls = buildJsonObject {},
                profileRevision = null
            )
            val round = BenchmarkRoundMetrics(0, 10, 10, false, "response.completed", true, reasoningControls = listOf(control))
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
                val observed = if (test.category == "speed") {
                    val bound = sample.copy(physicalRequestIds = listOf("physical-one"), rounds = listOf(round))
                    when (variant) {
                        "multiple-rounds" -> bound.copy(rounds = listOf(round, round.copy(round = 1)))
                        "unfinished" -> bound.copy(rounds = listOf(round.copy(terminalReceived = false)))
                        "truncated" -> bound.copy(rounds = listOf(round.copy(reasoningControlsTruncated = true)))
                        "foreign-admission" -> bound.copy(physicalRequestIds = listOf("physical-two"))
                        "multiple-admissions" -> bound.copy(physicalRequestIds = listOf("physical-one", "physical-two"))
                        "blank-admission" -> bound.copy(physicalRequestIds = listOf(""))
                        "negative-round" -> bound.copy(rounds = listOf(round.copy(round = -1)))
                        "http-summary-rejected" -> bound.copy(providerHttpStatus = 429)
                        "http-rejected", "http-mismatch", "http-conflicting", "http-matching", "http-unknown" -> {
                            val timing = BenchmarkProviderTimingReceipt("inv", "request", "generation", 1, 2, 3, 200)
                            val observations = when (variant) {
                                "http-rejected" -> listOf(timing.copy(httpStatus = 429))
                                "http-mismatch" -> listOf(timing.copy(httpStatus = 201))
                                "http-conflicting" -> listOf(timing, timing.copy(httpStatus = 201))
                                "http-unknown" -> listOf(timing.copy(httpStatus = null))
                                else -> listOf(timing)
                            }
                            bound.copy(rounds = listOf(round.copy(providerTimingObservations = observations)))
                        }
                        "matching" -> bound
                        else -> sample
                    }
                } else {
                    sample
                }
                observed.also { retain(it) }
            }, {}).run(
                listOf(speed),
                policy,
                false,
                false,
                scopedCapabilities = true,
                outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                initialOutputBudgets = mapOf("speed" to visibleBudget())
            )
            val qualified = variant in setOf("matching", "missing", "http-matching", "http-unknown")
            assertEquals(variant, qualified, result.ready)
            assertEquals(variant, qualified, result.independentCasesReady)
            assertEquals(variant, if (qualified) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED, result.checks.single { it.id == BENCHMARK_VISIBLE_READINESS }.status)
        }
    }

    @Test fun replayedPassingCanaryCannotQualifyAnEnlargedBudgetEvenWithoutReasoningUsage() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        for (alias in listOf("attempt", "logical", "physical", "invocation", "request", "generation", "independent")) {
            val requested = mutableListOf<Int>()
            val firstTiming = BenchmarkProviderTimingReceipt("inv-one", "request-one", "generation-one", 1, 2, 3, 200)
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
                val observed = if (test.category != "speed") {
                    sample
                } else {
                    requested += requireNotNull(context.outputBudget).outputTokens
                    if (test.id == "readiness-visible-answer-0") {
                        visibleCutoff(test).copy(
                            attemptId = "attempt-one",
                            logicalRequestId = "logical-one",
                            physicalRequestIds = listOf("physical-one"),
                            providerRequestIdHash = "request-one",
                            rounds = listOf(
                                BenchmarkRoundMetrics(0, 10, 880, false, "length", true, providerTimingObservations = listOf(firstTiming))
                            )
                        )
                    } else {
                        val timing = firstTiming.copy(
                            invocationIdHash = if (alias == "invocation") "inv-one" else "inv-two",
                            requestIdHash = if (alias == "request") "request-one" else "request-two",
                            generationIdHash = if (alias == "generation") "generation-one" else "generation-two"
                        )
                        sample.copy(
                            attemptId = if (alias == "attempt") "attempt-one" else "attempt-two",
                            logicalRequestId = if (alias == "logical") "logical-one" else "logical-two",
                            physicalRequestIds = listOf(if (alias == "physical") "physical-one" else "physical-two"),
                            providerRequestIdHash = timing.requestIdHash,
                            rounds = listOf(
                                BenchmarkRoundMetrics(0, 10, 10, false, "response.completed", true, providerTimingObservations = listOf(timing))
                            )
                        )
                    }
                }
                observed.also { retain(it) }
            }, {}).run(
                listOf(speed),
                policy,
                false,
                false,
                scopedCapabilities = true,
                outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                initialOutputBudgets = mapOf("speed" to visibleBudget())
            )
            val independent = alias == "independent"
            assertEquals(alias, listOf(880, 1760), requested)
            assertEquals(alias, independent, result.ready)
            assertEquals(alias, independent, result.independentCasesReady)
            // A repeated execution identity is not a second passing probe.
            assertEquals(alias, independent, result.probes.last().passed)
            assertEquals(alias, 1760, result.outputBudgets["speed"]?.outputTokens)
            val check = result.checks.single { it.id == BENCHMARK_VISIBLE_READINESS }
            assertEquals(alias, if (independent) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED, check.status)
        }
    }

    @Test fun passingCanaryWithContradictoryEnvelopeCannotQualifyScoredWork() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        for (variant in listOf("effective", "requested", "policy", "undispatched", "unadmitted", "infeasible", "matching", "unknown")) {
            val budget = if (variant == "infeasible") visibleBudget().copy(ceilingTokens = 800) else visibleBudget()
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
                val observed = if (test.category != "speed") {
                    sample
                } else {
                    when (variant) {
                        "effective" -> sample.copy(effectiveRequestOutputTokens = 879)
                        "requested" -> sample.copy(requestedOutputTokens = 881)
                        "policy" -> sample.copy(outputBudgetPolicy = BENCHMARK_OUTPUT_FIXED_POLICY)
                        "undispatched" -> sample.copy(requestDispatched = false)
                        "unadmitted" -> sample.copy(requestAdmitted = false)
                        "matching" -> sample.copy(
                            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                            effectiveRequestOutputTokens = budget.outputTokens,
                            requestAdmitted = true
                        )
                        else -> sample
                    }
                }
                observed.also { retain(it) }
            }, {}).run(
                listOf(speed),
                policy,
                false,
                false,
                scopedCapabilities = true,
                outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                initialOutputBudgets = mapOf("speed" to budget)
            )
            val qualified = variant in setOf("matching", "unknown")
            assertEquals(variant, qualified, result.ready)
            assertEquals(variant, qualified, result.independentCasesReady)
            assertTrue(variant, result.probes.last().passed)
            assertEquals(variant, budget, result.outputBudgets["speed"])
            val check = result.checks.single { it.id == BENCHMARK_VISIBLE_READINESS }
            assertEquals(variant, if (qualified) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED, check.status)
        }
    }

    @Test fun passingCanaryWithContradictoryFinalUsageCannotQualifyScoredWork() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val budget = visibleBudget()
        for (variant in listOf("negative", "zero", "overflow", "all-reasoning", "round-output", "round-reasoning", "valid", "unknown")) {
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
                val measured = sample.copy(
                    outputTokens = 300,
                    outputTokenConfidence = "final_reported",
                    reasoningTokens = 0,
                    reasoningTokenConfidence = "final_reported",
                    rounds = listOf(
                        BenchmarkRoundMetrics(
                            0, 122, 300, false, "response.completed", true,
                            reasoningTokens = 0,
                            reasoningTokenConfidence = "final_reported",
                            outputTokenConfidence = "final_reported"
                        )
                    )
                )
                val observed = if (test.category != "speed") {
                    sample
                } else {
                    when (variant) {
                        "negative" -> measured.copy(reasoningTokens = -1, rounds = emptyList())
                        "zero" -> measured.copy(outputTokens = 0, rounds = emptyList())
                        "overflow" -> measured.copy(outputTokens = 881, rounds = emptyList())
                        "all-reasoning" -> measured.copy(reasoningTokens = 300, rounds = emptyList())
                        "round-output" -> measured.copy(outputTokens = 301)
                        "round-reasoning" -> measured.copy(reasoningTokens = 1)
                        "valid" -> measured
                        else -> sample
                    }
                }
                observed.also { retain(it) }
            }, {}).run(
                listOf(speed),
                policy,
                false,
                false,
                scopedCapabilities = true,
                outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                initialOutputBudgets = mapOf("speed" to budget)
            )
            val qualified = variant in setOf("valid", "unknown")
            assertEquals(variant, qualified, result.ready)
            assertEquals(variant, qualified, result.independentCasesReady)
            assertTrue(variant, result.probes.last().passed)
            assertEquals(variant, budget, result.outputBudgets["speed"])
        }
    }

    @Test fun partialFinalReasoningEvidenceCanDisproveVisibleReserveWithoutAuthorizingAdjustment() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val budget = visibleBudget().copy(outputTokens = 1000, reasoningReserveTokens = 120)
        for (variant in listOf("sample", "round", "both", "unretired", "equal", "estimated", "unknown")) {
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200)
                val measured = sample.copy(reasoningTokens = 121, reasoningTokenConfidence = "final_reported")
                val round = BenchmarkRoundMetrics(
                    0, 122, 300, false, "response.completed", true,
                    reasoningTokens = 121,
                    reasoningTokenConfidence = "final_reported",
                    outputTokenConfidence = "final_reported"
                )
                val observed = if (test.category != "speed") {
                    sample
                } else {
                    when (variant) {
                        "sample" -> measured
                        "round" -> sample.copy(rounds = listOf(round))
                        "both" -> measured.copy(rounds = listOf(round))
                        "unretired" -> measured.copy(cleanupReceipt = null)
                        "equal" -> measured.copy(reasoningTokens = 120)
                        "estimated" -> measured.copy(reasoningTokenConfidence = "estimated")
                        else -> sample
                    }
                }
                observed.also { retain(it) }
            }, {}).run(
                listOf(speed),
                policy,
                false,
                false,
                scopedCapabilities = true,
                outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
                initialOutputBudgets = mapOf("speed" to budget)
            )
            val qualified = variant in setOf("equal", "estimated", "unknown")
            assertEquals(variant, qualified, result.ready)
            assertEquals(variant, variant != "unretired", result.independentCasesReady)
            assertTrue(variant, result.probes.last().passed)
            assertEquals(variant, budget, result.outputBudgets["speed"])
            assertEquals(variant, 2, result.probes.size)
        }
    }

    @Test fun failedSecondBudgetProbeCannotLoopAndUnknownTransportCannotGrowAllowance() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        for (knownTerminal in listOf(true, false)) {
            var visibleCalls = 0
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                val sample = if (test.category == "speed") {
                    visibleCalls++
                    visibleCutoff(test).copy(terminalReceived = knownTerminal)
                } else {
                    passed(test, null, false).copy(cleanupReceipt = "not_required")
                }
                sample.also { retain(it) }
            }, {}).run(listOf(speed), policy, false, false, scopedCapabilities = true, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, initialOutputBudgets = mapOf("speed" to visibleBudget()))
            assertEquals(if (knownTerminal) 2 else 1, visibleCalls)
            assertFalse(result.ready)
            assertEquals(knownTerminal, result.independentCasesReady)
            assertEquals(if (knownTerminal) 1760 else 880, result.outputBudgets["speed"]?.outputTokens)
        }
    }

    @Test fun repeatedRetiredCutoffsReachTheCeilingWithoutOverwritingEarlierProbes() = runTest {
        val speed = BenchmarkCase("speed", "Speed", "speed", "Unseen scored workload")
        val requested = mutableListOf<Int>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
            val sample = if (test.category == "speed") {
                val amount = requireNotNull(context.outputBudget).outputTokens
                requested += amount
                val cause = requireNotNull(benchmarkOutputBudgetFailure("length", 0, amount, amount))
                visibleCutoff(test).copy(outputTokens = amount, reasoningTokens = amount, failure = cause)
            } else {
                passed(test, null, false).copy(cleanupReceipt = "not_required")
            }
            sample.also { retain(it) }
        }, { saved += it }).run(
            listOf(speed),
            policy,
            false,
            false,
            scopedCapabilities = true,
            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
            initialOutputBudgets = mapOf("speed" to visibleBudget().copy(ceilingTokens = 4096))
        )
        assertEquals(listOf(880, 1760, 2640, 4096), requested)
        assertEquals(5, result.probes.size)
        assertEquals(4, result.probes.count { it.sample?.failureCategory == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED })
        assertEquals(4096, result.outputBudgets["speed"]?.outputTokens)
        assertFalse(result.ready)
        assertTrue(result.independentCasesReady)
        assertEquals("SKIPPED_CAPABILITY_READINESS", benchmarkReadinessDisposition(speed, result)?.failureCategory)
        assertTrue(saved.any { it.probes.size == 3 && it.outputBudgets["speed"]?.outputTokens == 2640 })
    }

    @Test fun twoStepEngineeringCanaryAddsASeparateGateAfterSingleLookupReadiness() = runTest {
        val engineering = BenchmarkCase("engineering", "Engineering", "tools", "Hidden engineering task", workload = GitHubEngineeringBenchmarkSuite.WORKLOAD)
        val singleTool = BenchmarkCase("lookup", "Lookup", "tools", "Use the one-step fixture")
        val calls = mutableListOf<String>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
            calls += test.id
            val sample = passed(test, null, false).copy(cleanupReceipt = "not_required", providerHttpStatus = 200, fixtureRoundRetired = true)
            (if (test.id == "readiness-engineering-chain") sample.copy(outcome = BenchmarkOutcome.ERROR, failureCategory = "MODEL_TOOL_ORDER_INVALID", failure = BenchmarkFailure("MODEL_TOOL_ORDER_INVALID", "validation", "Read must follow search")) else sample).also { retain(it) }
        }, {}).run(listOf(engineering, singleTool), policy, false, true, scopedCapabilities = true, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY)
        assertEquals(listOf("readiness-text", "readiness-tools", "readiness-engineering-chain"), calls)
        assertEquals(BenchmarkReadinessStatus.PASSED, result.checks.single { it.id == "tools" }.status)
        assertFalse(result.ready)
        assertTrue(result.independentCasesReady)
        assertEquals(setOf(BENCHMARK_ENGINEERING_READINESS), result.scopedBlockedCheckIds)
        assertEquals("SKIPPED_CAPABILITY_READINESS", benchmarkReadinessDisposition(engineering, result)?.failureCategory)
        assertNull(benchmarkReadinessDisposition(singleTool, result))
        assertTrue(result.checks.single { it.id == BENCHMARK_ENGINEERING_READINESS }.detail!!.contains("No engineering workflow qualification"))
    }

    @Test fun legacyOutputPolicyDoesNotAddNewWorkloadProbesOrChangeItsBudget() = runTest {
        val speed = BenchmarkCase("scored-speed", "Scored speed", "speed", "Hidden scored prompt")
        val contexts = mutableListOf<BenchmarkRequestContext>()
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, context, retain ->
            contexts += context
            passed(test, null, false).also { retain(it) }
        }, {}).run(listOf(speed), policy, false, false)
        assertTrue(result.ready)
        assertEquals(listOf("readiness-text"), result.probes.map { it.id })
        assertTrue(contexts.all { it.outputBudget == null && it.outputBudgetPolicy == BENCHMARK_OUTPUT_FIXED_POLICY })
        assertTrue(result.outputBudgets.isEmpty())
        assertNull(result.workloadQualificationPolicy)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun stalledMetadataEndsWithItsOwnFailureWithoutDispatchingAnyProbe() = runTest {
        for (local in listOf(true, false)) {
            val saved = mutableListOf<BenchmarkReadinessReceipt>()
            val startedAt = testScheduler.currentTime
            var metadataCanceled = false
            val result = BenchmarkReadinessRunner(
                { _, _ ->
                    try {
                        awaitCancellation()
                    } finally {
                        metadataCanceled = true
                    }
                },
                { _, _, _ -> error("Unverified metadata must not dispatch a readiness probe") },
                { saved += it },
                now = { testScheduler.currentTime },
                failureEventId = "metadata-timeout"
            ).run(plan, policy, local, false, scopedCapabilities = true)

            assertTrue(metadataCanceled)
            assertEquals(startedAt + 60_000L, testScheduler.currentTime)
            assertEquals(startedAt, result.startedAt)
            assertEquals(startedAt + 60_000L, result.finishedAt)
            assertFalse(result.ready)
            assertFalse(result.independentCasesReady)
            assertTrue(result.probes.isEmpty())
            assertTrue(result.scopedBlockedCheckIds.isEmpty())
            assertEquals("READINESS_METADATA_DEADLINE_EXCEEDED", result.rootFailure?.code)
            assertEquals("The benchmark readiness metadata deadline expired.", result.rootFailure?.message)
            assertEquals("metadata-timeout", result.rootFailure?.eventId)
            assertEquals(BenchmarkReadinessStatus.FAILED, result.checks.single { it.id == "configuration" }.status)
            assertTrue(result.checks.filter { it.id.startsWith("json:") }.all { it.status == BenchmarkReadinessStatus.NOT_STARTED && it.causedByEventId == "metadata-timeout" })
            assertEquals(result, saved.last())
        }
    }

    @Test fun cancelingMetadataPropagatesWithoutManufacturingATimeoutReceipt() = runTest {
        val started = CompletableDeferred<Unit>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        var metadataCanceled = false
        val runner = BenchmarkReadinessRunner(
            { _, _ ->
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    metadataCanceled = true
                }
            },
            { _, _, _ -> error("Canceled preparation must not dispatch a readiness probe") },
            { saved += it }
        )
        val job = launch { runner.run(plan, policy, true, false) }
        started.await()
        job.cancelAndJoin()

        assertTrue(metadataCanceled)
        assertTrue(job.isCancelled)
        assertTrue(saved.isEmpty())
    }

    @Test fun threeNativeProbesRequireOneActualLoadedKeyAndCompletedReceipt() = runTest {
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        var calls = 0
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(true) }, { test, context, retained ->
            assertTrue(context.readinessProbe)
            assertEquals(BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1, context.structuredOutputMode)
            assertEquals(90_000L, context.requestDeadlineMs)
            calls++
            passed(test, "loaded-key").also { retained(it) }
        }, { saved += it }, now = { 10 }).run(plan, policy, true, false)
        assertEquals(3, calls)
        assertTrue(result.ready)
        assertFalse(result.nativePrimaryFailureRetained)
        assertTrue(saved.filter { it.finishedAt == null }.all { !it.ready })
        assertEquals(3, result.probes.size)
        val schema = requireNotNull(plan.single().responseSchemaJson)
        assertEquals((0..2).map { benchmarkSchemaCanary(schema, it) }, result.probes.map { it.sample?.canonicalAnswer })
        assertTrue(result.probes.none { it.sample?.canonicalAnswer == plan.single().expected })
    }

    @Test fun nativeUnsupportedRetainsFailureAndVerifiesThreeSeparatePromptProbesForEachSchema() = runTest {
        val second = BenchmarkCase("generic", "Generic JSON", "json", "Return ready", "{\"status\":\"ready\"}", responseSchemaJson = BenchmarkFixtureSchemas.basicJson)
        var calls = 0
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(true) }, { test, context, retained ->
            calls++
            val sample = if (context.structuredOutputMode == BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1) failed(test, "STRUCTURED_OUTPUT_MODE_UNSUPPORTED") else passed(test, "loaded-${benchmarkHash(test.responseSchemaJson!!)}")
            sample.also { retained(it) }
        }, {}).run(plan + second, policy, true, false)
        assertEquals(8, calls)
        assertTrue(result.ready)
        assertTrue(result.nativePrimaryFailureRetained)
        assertEquals(2, result.probes.count { it.sample?.outcome == BenchmarkOutcome.ERROR })
        assertEquals(6, result.probes.count { it.passed })
        assertEquals(2, result.verifiedStructuredCompatibilityKeys.size)
        assertTrue(result.schemaModes.values.all { it == BenchmarkStructuredOutputMode.PROMPT_JSON_VERIFIED_V1 })
        assertEquals(setOf(benchmarkHash(plan.single().responseSchemaJson!!), benchmarkHash(second.responseSchemaJson!!)), result.verifiedStructuredCompatibilityKeys.keys)
        assertEquals("{\"Math\":", result.probes.first().sample?.canonicalAnswer)
    }

    @Test fun unknownNativeFailureOrUnsafeCleanupDoesNotAuthorizeFallback() = runTest {
        for ((code, safe) in listOf("NATIVE_EXECUTION_FAILED" to true, "STRUCTURED_OUTPUT_MALFORMED" to false)) {
            var calls = 0
            val result = BenchmarkReadinessRunner({ _, _ -> metadata(true) }, { test, _, retained ->
                calls++
                failed(test, code, safe).also { retained(it) }
            }, {}).run(plan, policy, true, false)
            assertEquals(1, calls)
            assertFalse(result.ready)
            assertTrue(result.verifiedStructuredCompatibilityKeys.isEmpty())
        }
    }

    @Test fun changingLoadedIdentityCannotBecomeVerifiedThroughThreeIndividuallyPassingProbes() = runTest {
        var calls = 0
        val result = BenchmarkReadinessRunner({ _, _ -> metadata(true) }, { test, _, retained -> passed(test, "engine-${calls++}").also { retained(it) } }, {}).run(plan, policy, true, false)
        assertEquals(3, calls)
        assertFalse(result.ready)
        assertTrue(result.probes.all { it.passed })
        assertTrue(result.verifiedStructuredCompatibilityKeys.isEmpty())
    }

    @Test fun remoteMetadataDoesNotRequireALocalHeaderAndMalformedPrefixIsNeverRepaired() = runTest {
        val good = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retained -> passed(test, null, false).also { retained(it) } }, {}).run(plan, policy, false, false)
        assertTrue(good.ready)
        assertEquals(3, good.probes.size)
        val raw = "{\"{\"Math\":\"138\"}"
        var calls = 0
        val bad = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retained ->
            calls++
            passed(test, null, false).copy(canonicalAnswer = raw).also { retained(it) }
        }, {}).run(plan, policy, false, false)
        assertFalse(bad.ready)
        assertEquals(1, calls)
        assertEquals(raw, bad.probes.single().sample?.canonicalAnswer)
    }

    @Test fun interruptedProbeCommitsItsPartialAndCleanupBeforeCancellationEscapes() = runTest {
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val runner = BenchmarkReadinessRunner({ _, _ -> metadata(true) }, { test, _, retained ->
            retained(failed(test, "USER_STOP").copy(outcome = BenchmarkOutcome.CANCELED, canonicalAnswer = "{\"partial\":"))
            throw CancellationException("user stopped during probe")
        }, { saved += it })
        var canceled = false
        try {
            runner.run(plan, policy, true, false)
        } catch (_: CancellationException) {
            canceled = true
        }
        assertTrue(canceled)
        val last = saved.last()
        assertNull(last.finishedAt)
        assertFalse(last.ready)
        assertEquals("INTERRUPTED", last.probes.single().state)
        assertEquals("{\"partial\":", last.probes.single().sample?.canonicalAnswer)
        assertEquals(true, last.probes.single().sample?.runtimeCleanup?.safeForSuccessor)
    }

    @Test fun initializationAdmissionFailureStopsBeforeToolProbeAndPersistsFinalReceipt() = runTest {
        val calls = mutableListOf<String>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val plan = listOf(BenchmarkCase("tool", "tool", "tools", "use fixture"))
        val result = BenchmarkReadinessRunner(
            { _, _ -> metadata(false) },
            { test, _, retained ->
                calls += test.id
                failed(test, "REASONING_OFF_UNSUPPORTED").also { retained(it) }
            },
            { saved += it }
        ).run(plan, policy, false, true)
        assertFalse(result.ready)
        assertEquals(listOf("readiness-text"), calls)
        assertEquals(BenchmarkReadinessStatus.FAILED, result.checks.single { it.id == "initialization" }.status)
        assertEquals(result, saved.last())
        assertTrue(result.finishedAt != null)
    }

    @Test fun failedToolReadinessCannotPassUsingOnlyConfigurationMetadata() = runTest {
        val result = BenchmarkReadinessRunner(
            { _, _ -> metadata(false) },
            { test, _, retained ->
                (if (test.id == "readiness-tools") failed(test, "TOOL_UNSUPPORTED") else passed(test, null, false)).also { retained(it) }
            },
            {}
        ).run(listOf(BenchmarkCase("tool", "tool", "tools", "use fixture")), policy, false, true)
        assertFalse(result.ready)
        assertTrue("tools" in result.requiredCheckIds)
        assertEquals(BenchmarkReadinessStatus.FAILED, result.checks.single { it.id == "tools" }.status)
    }

    @Test fun retiredSchemaFailureBlocksOnlyItsExactSchemaAndToolsAreStillProbed() = runTest {
        val schema = requireNotNull(plan.single().responseSchemaJson)
        val second = BenchmarkCase("second-json", "Other JSON", "json", "Return ready", "{\"status\":\"ready\"}", responseSchemaJson = BenchmarkFixtureSchemas.basicJson)
        val tool = BenchmarkCase("tool", "Tool", "tools", "Call a fixture")
        val basic = BenchmarkCase("plain", "Plain", "task", "Reply READY", "READY")
        val calls = mutableListOf<String>()
        val receipt = BenchmarkReadinessRunner(
            { _, _ -> metadata(false) },
            { test, _, retained ->
                calls += test.id
                val sample = passed(test, null, false).copy(cleanupReceipt = "not_required")
                val result = if (test.responseSchemaJson == schema) {
                    sample.copy(outcome = BenchmarkOutcome.FAILED, failureCategory = "MODEL_QUALITY", canonicalAnswer = "wrong")
                } else {
                    sample
                }
                result.also { retained(it) }
            },
            {}
        ).run(plan + second + tool + basic, policy, false, true, scopedCapabilities = true)
        assertFalse(receipt.ready)
        assertTrue(receipt.independentCasesReady)
        assertEquals(setOf("json:${benchmarkHash(schema)}"), receipt.scopedBlockedCheckIds)
        assertEquals("readiness-text", calls.first())
        assertEquals("readiness-tools", calls.last())
        val skipped = requireNotNull(benchmarkReadinessDisposition(plan.single(), receipt))
        assertEquals("SKIPPED_CAPABILITY_READINESS", skipped.failureCategory)
        assertTrue(skipped.dispositionOnly)
        assertEquals(false, skipped.requestDispatched)
        assertNull(benchmarkReadinessDisposition(second, receipt))
        assertNull(benchmarkReadinessDisposition(tool, receipt))
        assertNull(benchmarkReadinessDisposition(basic, receipt))
    }

    @Test fun uncertainOrUnsafeReadinessNeverEnablesIndependentCases() = runTest {
        val tool = BenchmarkCase("tool", "Tool", "tools", "Call a fixture")
        for (failure in listOf("AUTHENTICATION_FAILED", "QUOTA_BLOCKED", "EXECUTION_FAILED")) {
            val receipt = BenchmarkReadinessRunner(
                { _, _ -> metadata(false) },
                { test, _, retained ->
                    val result = if (test.category == "tools") {
                        failed(test, failure).copy(runtimeCleanup = null, cleanupReceipt = "not_required")
                    } else {
                        passed(test, null, false)
                    }
                    result.also { retained(it) }
                },
                {}
            ).run(listOf(tool), policy, false, true, scopedCapabilities = true)
            assertFalse(receipt.ready)
            assertFalse(receipt.independentCasesReady)
            assertTrue(receipt.scopedBlockedCheckIds.isEmpty())
        }
    }

    private fun rejectedSchema(test: BenchmarkCase): BenchmarkSample {
        val details = buildJsonObject {
            put("http_status", 400)
            put("payload_contract", "CHAT_COMPLETIONS")
            put("provider_schema_rejection", true)
            put("provider_request_rejected", true)
        }
        val failure = benchmarkFailure(BenchmarkProviderFailureException("The provider rejected the benchmark response schema.", "HTTP_400", failureDetails = details, responseSchemaDigest = benchmarkHash(requireNotNull(test.responseSchemaJson))))
            .copy(eventId = "${test.id}:failure")
        return BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.ERROR, failureCategory = failure.code, failure = failure, providerHttpStatus = 400, requestDispatched = true, requestAdmitted = false, terminalReceived = false, cleanupReceipt = "not_required").withFailureScope(true)
    }

    @Test fun confirmedSchemaRejectionRetiresOnlyItsSchemaAndOtherReadinessContinues() = runTest {
        val rejected = plan.single()
        val other = BenchmarkCase("other", "Other schema", "json", "Return ready", "{\"status\":\"ready\"}", responseSchemaJson = BenchmarkFixtureSchemas.basicJson)
        val tool = BenchmarkCase("tool", "Tool", "tools", "Use fixture")
        val plain = BenchmarkCase("plain", "Plain", "task", "Reply READY", "READY")
        val calls = mutableListOf<String>()
        val receipt = BenchmarkReadinessRunner(
            { _, _ -> metadata(false).let { it.copy(checks = listOf(BenchmarkReadinessCheck("tools", BenchmarkReadinessStatus.UNKNOWN, "Awaiting the authorized offline fixture tool workflow")) + it.checks) } },
            { test, _, retain ->
                calls += test.id
                (if (test.responseSchemaJson == rejected.responseSchemaJson) rejectedSchema(test) else passed(test, null, false).copy(cleanupReceipt = "not_required")).also { retain(it) }
            },
            {},
            failureEventId = "run:readiness:failure"
        ).run(listOf(rejected, other, tool, plain), policy, false, true, scopedCapabilities = true)
        assertFalse(receipt.ready)
        assertTrue(receipt.independentCasesReady)
        assertEquals(6, calls.size)
        assertEquals("readiness-text", calls.first())
        assertEquals("readiness-tools", calls.last())
        assertEquals("BENCHMARK_RESPONSE_SCHEMA_REJECTED", receipt.rootFailure?.code)
        val disposition = requireNotNull(benchmarkReadinessDisposition(rejected, receipt))
        assertEquals(receipt.rootFailure?.eventId, disposition.causedByEventId)
        assertFalse(disposition.requestDispatched!!)
        assertNull(benchmarkReadinessDisposition(other, receipt))
        assertNull(benchmarkReadinessDisposition(tool, receipt))
        assertNull(benchmarkReadinessDisposition(plain, receipt))
        assertTrue(receipt.requiredCheckIds.all { id -> receipt.checks.count { it.id == id } == 1 })
    }

    @Test fun genericHttpRejectionStopsProfileButKeepsActualCauseAheadOfPendingTools() = runTest {
        val other = plan.single().copy(id = "other", responseSchemaJson = BenchmarkFixtureSchemas.basicJson)
        val tool = BenchmarkCase("tool", "Tool", "tools", "Use fixture")
        var calls = 0
        val receipt = BenchmarkReadinessRunner(
            { _, _ -> metadata(false).let { it.copy(checks = listOf(BenchmarkReadinessCheck("tools", BenchmarkReadinessStatus.UNKNOWN, "Awaiting tools")) + it.checks) } },
            { test, _, retain ->
                calls++
                (if (test.responseSchemaJson != null) rejectedSchema(test).copy(failureCategory = "HTTP_400", failure = BenchmarkFailure("HTTP_400", "provider_request", "Actual provider rejection", eventId = "actual-rejection")) else passed(test, null, false)).also { retain(it) }
            },
            {},
            failureEventId = "run:readiness:failure"
        ).run(plan + other + tool, policy, false, true, scopedCapabilities = true)
        assertEquals(2, calls)
        assertFalse(receipt.independentCasesReady)
        assertEquals("Actual provider rejection", receipt.primaryFailure()?.message)
        assertEquals("actual-rejection", receipt.rootFailure?.eventId)
        assertEquals(BenchmarkReadinessStatus.NOT_STARTED, receipt.checks.single { it.id == "tools" }.status)
        val unstarted = receipt.checks.filter { it.status == BenchmarkReadinessStatus.NOT_STARTED }
        assertEquals(2, unstarted.size)
        assertTrue(unstarted.all { it.causedByEventId == "actual-rejection" })
        assertTrue(receipt.requiredCheckIds.all { id -> receipt.checks.count { it.id == id } == 1 })
    }

    @Test fun schemaRejectionRequiresPositiveRetirementAndExactSchemaWithoutOtherExecution() {
        val test = plan.single()
        val rejected = rejectedSchema(test)
        val originalFailure = requireNotNull(rejected.failure)
        fun withDetail(key: String, value: JsonPrimitive) = rejected.copy(failure = originalFailure.copy(providerFailureDetails = kotlinx.serialization.json.JsonObject(requireNotNull(originalFailure.providerFailureDetails) + (key to value))))
        val checkId = "json:${benchmarkHash(test.responseSchemaJson!!)}"
        assertTrue(benchmarkCanScopeReadinessFailure(checkId, rejected))
        val unsafe = listOf(
            rejected.copy(requestDispatched = null),
            rejected.copy(requestAdmitted = true),
            rejected.copy(cleanupReceipt = null),
            rejected.copy(runtimeCleanup = cleanup()),
            rejected.copy(gatewayJobIdHash = "gateway-job"),
            rejected.copy(outputCharacters = 1),
            rejected.copy(chunks = 1),
            rejected.copy(toolCalls = 1),
            rejected.copy(runtimeExecutions = listOf(RuntimeExecutionReceipt(runtimeRequestId = "native", nativeEntered = true))),
            withDetail("provider_request_rejected", JsonPrimitive(false)),
            withDetail("requires_reconciliation", JsonPrimitive(true)),
            withDetail("remote_acceptance", JsonPrimitive("UNKNOWN")),
            withDetail("remote_acceptance", JsonPrimitive("YES")),
            withDetail("attempt_dispatch_state", JsonPrimitive("NOT_DISPATCHED"))
        )
        unsafe.forEach { assertFalse(benchmarkCanScopeReadinessFailure(checkId, it)) }
        assertFalse(benchmarkCanScopeReadinessFailure("json:wrong", rejected))
        assertFalse(benchmarkCanScopeReadinessFailure("tools", rejected))
    }

    @Test fun remoteStructuredQualificationRequiresMatchingObservedWireModeAndDigest() = runTest {
        for ((wire, expected) in listOf("JSON_SCHEMA_STRICT" to BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1, "JSON_OBJECT" to BenchmarkStructuredOutputMode.PROVIDER_JSON_OBJECT_V1, "PROMPT_ONLY" to BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1)) {
            val receipt = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                passed(test, null, false).let { it.copy(adapterRequestSettings = (if (wire == "PROMPT_ONLY") it.adapterRequestSettings - "responseFormatDigest" else it.adapterRequestSettings) + ("responseFormatMode" to wire)) }.also { retain(it) }
            }, {}).run(plan, policy, false, false)
            assertTrue(receipt.ready)
            assertEquals(expected, receipt.schemaModes.values.single())
            if (expected != BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1) {
                assertTrue(receipt.verifiedStructuredCompatibilityKeys.getValue(benchmarkHash(plan.single().responseSchemaJson!!)).matches(Regex("[a-f0-9]{64}")))
            }
        }
        for (changed in listOf(emptyMap(), mapOf("responseSchemaDigest" to "wrong"), mapOf("responseFormatMode" to "TEXT"))) {
            val receipt = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                passed(test, null, false).let { it.copy(adapterRequestSettings = if (changed.isEmpty()) emptyMap() else it.adapterRequestSettings + changed) }.also { retain(it) }
            }, {}).run(plan, policy, false, false)
            assertFalse(receipt.ready)
            assertTrue(receipt.schemaModes.isEmpty())
        }
    }

    @Test fun remoteProbesCannotCombineDifferentObservedContractsIntoOneQualification() = runTest {
        for ((field, changed) in listOf("responseFormatMode" to "JSON_OBJECT", "responseFormatMode" to "JSON_SCHEMA", "responseSchemaContract" to "OPENAI_RESPONSES", "responseFormatDigest" to benchmarkHash("different wire format"))) {
            var probe = 0
            val receipt = BenchmarkReadinessRunner({ _, _ -> metadata(false) }, { test, _, retain ->
                passed(test, null, false).let { sample ->
                    sample.copy(adapterRequestSettings = sample.adapterRequestSettings + if (probe++ == 1) mapOf(field to changed) else emptyMap())
                }.also { retain(it) }
            }, {}).run(plan, policy, false, false)
            assertEquals(3, probe)
            assertFalse(receipt.ready)
            assertTrue(receipt.schemaModes.isEmpty())
            assertTrue(receipt.verifiedStructuredCompatibilityKeys.isEmpty())
        }
    }
}
