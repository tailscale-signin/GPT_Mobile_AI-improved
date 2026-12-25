package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.localruntime.GenerationConfigReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkQuickRetestTest {
    private val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val plan = listOf(BenchmarkIntelligenceFixtures.batches(0).first())
    private val schema = requireNotNull(plan.single().responseSchemaJson)
    private val digest = benchmarkHash(schema)
    private val format = mapOf("responseFormatMode" to "JSON_SCHEMA_STRICT", "responseSchemaDigest" to digest, "responseSchemaContract" to "CHAT_COMPLETIONS", "responseFormatDigest" to benchmarkHash("wire:$schema"))
    private fun sample(test: BenchmarkCase) = BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PASSED, canonicalAnswer = test.expected, requestDispatched = true, terminalReceived = true, cleanupReceipt = "not_required", adapterRequestSettings = if (test.responseSchemaJson != null) format else emptyMap())
    private fun metadata() = BenchmarkReadinessReceipt(100, null, listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED)), setOf("configuration"), policy)
    private fun source(): BenchmarkRun {
        val receipt = metadata().copy(
            finishedAt = 200,
            requiredCheckIds = setOf("configuration", "json:$digest"),
            checks = metadata().checks + BenchmarkReadinessCheck("json:$digest", BenchmarkReadinessStatus.PASSED),
            schemaModes = mapOf(digest to BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1),
            probes = (1..3).map { index -> BenchmarkReadinessProbe("probe-$index", BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1, sample(plan.single()).copy(testId = "probe-$index"), null, true, digest, "TERMINAL") }
        )
        return BenchmarkRun("qualified", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 100, suiteVersion = 15, appCommit = "a".repeat(40), executionPolicy = policy, caseManifest = plan, fixtureManifestHash = "fixtures", readiness = receipt, readinessBinding = "opaque-binding")
    }
    private fun current() = source().copy(id = "retest", startedAt = 300, finished = false, readiness = null, setupMode = BenchmarkSetupMode.QUICK_RETEST, samples = emptyList())
    private fun retained() = requireNotNull(benchmarkQuickRetestSource(listOf(source()), current(), plan, 300))

    @Test fun graderMeasurementAndFixturePolicyChangesCannotReusePriorQualification() {
        val previous = source()
        for (next in listOf(current().copy(measurementVersion = previous.measurementVersion + 1), current().copy(scoringVersion = previous.scoringVersion + 1), current().copy(fixtureSetVersion = 999), current().copy(fixtureExecutionPolicy = "future-contract"))) {
            assertNull(benchmarkQuickRetestSource(listOf(previous), next, plan, 300))
        }
    }

    @Test fun portableScoreboardDistinguishesReadinessBlockersWithoutAdmittingRuns() {
        val quick = current()
        val missing = source().copy(readiness = null)
        val fallback = source().copy(readiness = source().readiness!!.copy(nativePrimaryFailureRetained = true))
        assertEquals(
            "Quick Retest is provisional; run full qualification before submitting to the portable scoreboard.",
            benchmarkScoreboardIneligibility(quick)
        )
        assertEquals(
            "Finished positive readiness is not recorded; complete readiness qualification before submitting.",
            benchmarkScoreboardIneligibility(missing)
        )
        assertEquals(
            "Primary structured failure is retained; compatibility fallback does not qualify for the portable scoreboard.",
            benchmarkScoreboardIneligibility(fallback)
        )
        listOf(quick, missing, fallback).forEach { assertNull(BenchmarkScoreboard.fromRun(it)) }
    }

    @Test fun reuseRetainsOnlySetupContractAndNeverScoredAnswers() {
        val old = source().copy(samples = listOf(sample(plan.single()).copy(canonicalAnswer = "PRIVATE OLD ANSWER")))
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
        assertEquals("qualified", proof.reuse.sourceRunId)
        assertEquals(200L, proof.reuse.observedAt)
        assertEquals(200 + BENCHMARK_SETUP_REUSE_MAX_AGE_MS, proof.reuse.expiresAt)
        assertEquals(format, proof.schemas.getValue(digest).adapterFormat)
        assertFalse(proof.toString().contains("PRIVATE OLD ANSWER"))
        assertTrue(proof.reuse.reusedCheckIds.isEmpty())
    }

    @Test fun calibratedOutputBudgetIsRetainedOnlyWithinTheSameOutputPolicy() {
        val budget = BenchmarkOutputBudgetDecision(BENCHMARK_VISIBLE_ANSWER_POLICY, "speed", 1648, 880, 768, 2048, "model-route-binding", "reported-reasoning-plus-visible-envelope", previousOutputTokens = 880, sourceProbeId = "original-readiness-probe")
        val original = source().copy(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, readiness = source().readiness!!.copy(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudgets = mapOf("speed" to budget)))
        val next = current().copy(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY)
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(original), next, plan, 300))
        assertEquals(budget, proof.outputBudgets["speed"])
        assertNull(benchmarkQuickRetestSource(listOf(original), next.copy(outputBudgetPolicy = BENCHMARK_OUTPUT_FIXED_POLICY), plan, 300))
        assertNull(benchmarkQuickRetestSource(listOf(original), next.copy(outputBudgetPolicy = null), plan, 300))
    }

    @Test fun failedFreshVisibleCanaryInvalidatesQuickReuseWithoutAnAdaptiveRetry() = runTest {
        val speed = BenchmarkCase("speed", "Speed", "speed", "Unseen scored workload")
        val budget = BenchmarkOutputBudgetDecision(BENCHMARK_VISIBLE_ANSWER_POLICY, "speed", 880, 880, 0, 4096, "model-route-binding", "visible-envelope-requires-workload-canary")
        val proof = retained().copy(outputBudgets = mapOf("speed" to budget))
        var visibleCalls = 0
        val result = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, context, retain ->
            val attempt = if (test.category == "speed") {
                visibleCalls++
                assertEquals(budget, context.outputBudget)
                val cause = requireNotNull(benchmarkOutputBudgetFailure("length", 0, 880, 880))
                sample(test).copy(outcome = BenchmarkOutcome.PARTIAL, outputTokens = 880, reasoningTokens = 880, reasoningTokenConfidence = "final_reported", finishReason = "length", providerHttpStatus = 200, failureCategory = cause.code, failure = cause)
            } else {
                sample(test)
            }
            attempt.also { retain(it) }
        }, {}, now = { 300 }).run(plan + speed, policy, false, false, quickRetest = proof, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY)
        assertEquals(1, visibleCalls)
        assertFalse(result.independentCasesReady)
        assertEquals("INVALIDATED", result.reuse?.status)
        assertEquals(budget, result.outputBudgets["speed"])
        assertEquals(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, result.probes.last().sample?.failureCategory)
    }

    @Test fun expiredFutureImportedInterruptedAndChangedSourcesCannotBeReused() {
        val old = source()
        val invalid = listOf(
            old.copy(readinessBinding = null), old.copy(readinessBinding = "changed-credential-generation"),
            old.copy(appCommit = "b".repeat(40)), old.copy(configKey = "changed-settings"),
            old.copy(caseManifest = plan.map { it.copy(responseSchemaJson = "changed-schema") }),
            old.copy(fixtureManifestHash = "changed-manifest"), old.copy(finished = false), old.copy(canceled = true),
            old.copy(resumedFromCheckpoint = true), old.copy(stoppedReason = "interrupted"),
            old.copy(setupMode = BenchmarkSetupMode.QUICK_RETEST),
            old.copy(samples = listOf(sample(plan.single()).copy(category = "json", outcome = BenchmarkOutcome.FAILED)))
        )
        invalid.forEach { assertNull(benchmarkQuickRetestSource(listOf(it), current(), plan, 300)) }
        assertNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 199))
        assertNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 200 + BENCHMARK_SETUP_REUSE_MAX_AGE_MS))
        assertNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 199 + BENCHMARK_SETUP_REUSE_MAX_AGE_MS))
    }

    @Test fun contradictoryProviderModelAndRuntimeKindCannotBorrowSetupBinding() {
        val old = source()
        val mismatches = listOf(
            old.copy(provider = "ANTHROPIC"),
            old.copy(model = "other-model"),
            old.copy(local = true)
        )
        mismatches.forEach {
            assertEquals(old.readinessBinding, it.readinessBinding)
            assertNull(benchmarkQuickRetestSource(listOf(it), current(), plan, 300))
        }
        assertNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
    }

    @Test fun impossibleSetupTimestampsCannotGrantReuseAuthority() {
        val old = source()
        val receipt = requireNotNull(old.readiness)
        val invalid = listOf(
            old.copy(startedAt = -1),
            old.copy(startedAt = 201),
            old.copy(startedAt = 101),
            old.copy(readiness = receipt.copy(startedAt = -1)),
            old.copy(readiness = receipt.copy(startedAt = 201)),
            old.copy(readiness = receipt.copy(finishedAt = -1))
        )
        invalid.forEach { assertNull(benchmarkQuickRetestSource(listOf(it), current(), plan, 300)) }
        val overflow = old.copy(readiness = receipt.copy(finishedAt = Long.MAX_VALUE - 1))
        assertNull(benchmarkQuickRetestSource(listOf(overflow), current(), plan, Long.MAX_VALUE))
        val valid = old.copy(readiness = receipt.copy(finishedAt = Long.MAX_VALUE - BENCHMARK_SETUP_REUSE_MAX_AGE_MS))
        val proof = benchmarkQuickRetestSource(listOf(valid), current(), plan, Long.MAX_VALUE - 1)
        assertEquals(Long.MAX_VALUE, proof?.reuse?.expiresAt)
    }

    @Test fun laterSchemaFailureOrUnretiredRunInvalidatesOlderProofEvenAfterRestart() {
        val invalidators = listOf(
            current().copy(id = "prior-incomplete"),
            current().copy(id = "prior-failed", finished = true, samples = listOf(sample(plan.single()).copy(failureCategory = "STRUCTURED_OUTPUT_SCHEMA_MISMATCH"))),
            current().copy(id = "prior-canary", finished = true, readiness = metadata().copy(reuse = retained().reuse.copy(status = "INVALIDATED")))
        )
        invalidators.forEach { assertNull(benchmarkQuickRetestSource(listOf(source(), it), current().copy(startedAt = 400), plan, 400)) }
    }

    @Test fun scoredVisibleOutputExhaustionRevokesRetainedQualification() {
        val cutoff = sample(plan.single()).copy(
            category = "speed",
            outcome = BenchmarkOutcome.PARTIAL,
            failureCategory = BENCHMARK_OUTPUT_BUDGET_EXHAUSTED
        )
        val disqualified = source().copy(samples = listOf(cutoff))
        assertTrue(disqualified.invalidatesRetainedSetup())
        assertNull(benchmarkQuickRetestSource(listOf(disqualified), current(), plan, 300))
        val newer = current().copy(id = "cutoff", finished = true, samples = listOf(cutoff))
        assertNull(benchmarkQuickRetestSource(listOf(source(), newer), current().copy(startedAt = 400), plan, 400))
    }

    @Test fun contradictoryScoredGenerationRevokesRetainedSetup() {
        val original = source()
        val base = sample(plan.single())
        val speed = base.copy(testId = "plain-speed", category = "speed", adapterRequestSettings = emptyMap())
        val cutoff = BenchmarkRoundMetrics(1, 10, 10, false, "length", true)
        val invalid = listOf(
            speed.copy(finishReason = "length"),
            speed.copy(finishReason = "stop", rounds = listOf(cutoff)),
            speed.copy(answerTruncated = true),
            speed.copy(finishReason = " "),
            base.copy(finishReason = "refusal"),
            base.copy(providerHttpStatus = 429),
            base.copy(validation = BenchmarkValidationResult(plan.single().validatorVersion, gradePassed = false)),
            base.copy(finishReason = "stop", rounds = listOf(cutoff))
        )
        for (observation in invalid) {
            val newer = current().copy(id = "contradictory", finished = true, samples = listOf(observation))
            assertTrue(newer.invalidatesRetainedSetup())
            assertNull(benchmarkQuickRetestSource(listOf(original, newer), current().copy(startedAt = 400), plan, 400))
        }
        for (observation in listOf(base, speed.copy(finishReason = "stop"), speed.copy(outcome = BenchmarkOutcome.FAILED))) {
            val newer = current().copy(id = "compatible", finished = true, samples = listOf(observation))
            assertFalse(newer.invalidatesRetainedSetup())
            assertNotNull(benchmarkQuickRetestSource(listOf(original, newer), current().copy(startedAt = 400), plan, 400))
        }
    }

    @Test fun structuredScoredFixtureRevokesReuseWithoutDependingOnCategoryOrWireProjection() {
        val original = source()
        val base = sample(plan.single()).copy(adapterRequestSettings = emptyMap())
        val next = current().copy(startedAt = 400)
        assertNotEquals("json", base.category)
        for (observation in listOf(
            base.copy(outcome = BenchmarkOutcome.FAILED),
            base.copy(providerHttpStatus = 429),
            base.copy(finishReason = "refusal"),
            base.copy(answerTruncated = true)
        )) {
            val newer = current().copy(id = "structured", finished = true, samples = listOf(observation))
            assertTrue(newer.invalidatesRetainedSetup())
            assertNull(benchmarkQuickRetestSource(listOf(original, newer), next, plan, 400))
        }
        val plain = base.copy(testId = "plain-intelligence", outcome = BenchmarkOutcome.FAILED)
        val independent = current().copy(id = "plain", finished = true, samples = listOf(plain))
        assertFalse(independent.invalidatesRetainedSetup())
        assertNotNull(benchmarkQuickRetestSource(listOf(original, independent), next, plan, 400))
        val wireBound = independent.copy(samples = listOf(plain.copy(adapterRequestSettings = format)))
        assertTrue(wireBound.invalidatesRetainedSetup())
        assertNull(benchmarkQuickRetestSource(listOf(original, wireBound), next, plan, 400))
    }

    @Test fun legacyFlatServingLabelCannotReplaceTransportOwnedRouteEvidence() {
        val observed = serving(sample(plan.single()), "model-a", "route-a")
        assertTrue(benchmarkObservedSetupIdentity(listOf(observed)).containsKey("observedProviderRoute"))
        val flatOnly = observed.copy(
            rounds = observed.rounds.map { round ->
                round.copy(providerTimingObservations = round.providerTimingObservations.map { it.copy(servingRoute = null) })
            }
        )
        assertFalse(benchmarkObservedSetupIdentity(listOf(flatOnly)).containsKey("observedProviderRoute"))
        assertTrue(benchmarkObservedSetupIdentity(listOf(flatOnly)).containsKey("reportedModelId"))
    }

    @Test fun interruptedBeforeFirstReadinessReceiptRevokesOlderSetupProof() {
        val stopped = current().copy(id = "prior-interrupted", finished = true)
        val invalidators = listOf(
            stopped.copy(state = "INTERRUPTED"),
            stopped.copy(stoppedReason = "Android stopped before the first readiness receipt"),
            stopped.copy(canceled = true),
            stopped.copy(resumedFromCheckpoint = true)
        )
        invalidators.forEach {
            assertNull(it.readiness)
            assertTrue(it.invalidatesRetainedSetup())
            assertNull(benchmarkQuickRetestSource(listOf(source(), it), current().copy(startedAt = 400), plan, 400))
        }
    }

    @Test fun finishedQuickReceiptRequiresConsistentCanaryConfirmation() {
        val original = source()
        val next = current().copy(startedAt = 400)
        val proof = retained().reuse
        for (status in listOf("PENDING_CANARY", "SCHEMA_CANARIES_PENDING", "CANARIES_CONFIRMED", "INVALIDATED", "UNKNOWN")) {
            for (passed in listOf(false, true)) {
                val receipt = proof.copy(status = status, freshCanaryPassed = passed)
                val prior = current().copy(id = "prior", finished = true, readiness = metadata().copy(reuse = receipt))
                val confirmed = status == "CANARIES_CONFIRMED" && passed
                assertEquals(!confirmed, prior.invalidatesRetainedSetup())
                assertEquals(confirmed, benchmarkQuickRetestSource(listOf(original, prior), next, plan, 400) != null)
            }
        }
        val pending = current().copy(readiness = metadata().copy(reuse = proof))
        assertFalse(pending.invalidatesRetainedSetup())
    }

    @Test fun unfinishedBindingCheckpointRetainsProofUntilInterruptionOrDeletion() {
        assertFalse(current().invalidatesRetainedSetup())
        assertTrue(current().copy(stoppedReason = "An unfinished setup-reuse owner was deleted.").invalidatesRetainedSetup())
    }

    @Test fun freshFullQualificationAfterInterruptionCanSupplyNewSetupProof() {
        val interrupted = current().copy(id = "interrupted", finished = true, state = "INTERRUPTED")
        val refreshed = source().copy(id = "refreshed", startedAt = 400, readiness = source().readiness!!.copy(startedAt = 410, finishedAt = 450))
        val proof = benchmarkQuickRetestSource(listOf(source(), interrupted, refreshed), current().copy(startedAt = 500), plan, 500)
        assertEquals(refreshed.id, proof?.reuse?.sourceRunId)
        assertEquals(450L, proof?.reuse?.observedAt)
    }

    @Test fun unknownExecutionDuplicateProbesAndWireFormatChangesCannotSupplyProof() {
        val old = source()
        val receipt = requireNotNull(old.readiness)
        val first = receipt.probes.first()
        val changed = listOf(
            first.copy(sample = first.sample!!.copy(requestDispatched = null)),
            first.copy(sample = first.sample!!.copy(terminalReceived = false)),
            first.copy(sample = first.sample!!.copy(cleanupReceipt = null)),
            first.copy(sample = first.sample!!.copy(gatewayJobIdHash = "unretired-gateway")),
            first.copy(sample = first.sample!!.copy(adapterRequestSettings = format + ("responseFormatDigest" to benchmarkHash("changed")))),
            first.copy(id = receipt.probes[1].id)
        )
        changed.forEach { assertNull(benchmarkQuickRetestSource(listOf(old.copy(readiness = receipt.copy(probes = listOf(it) + receipt.probes.drop(1)))), current(), plan, 300)) }
    }

    @Test fun retainedSchemaPassRequiresConsistentSampleAndWireContract() {
        val original = source()
        val receipt = requireNotNull(original.readiness)
        val changed = listOf<(BenchmarkSample) -> BenchmarkSample>(
            { it.copy(outcome = BenchmarkOutcome.FAILED) },
            { it.copy(answerTruncated = true) },
            { it.copy(dispositionOnly = true) },
            { it.copy(validation = BenchmarkValidationResult(plan.single().validatorVersion, gradePassed = false)) },
            { it.copy(failureCategory = "STRUCTURED_OUTPUT_MALFORMED") },
            { it.copy(adapterRequestSettings = format + ("responseSchemaDigest" to benchmarkHash("different-schema"))) },
            { it.copy(adapterRequestSettings = format + ("responseFormatMode" to "JSON_OBJECT")) }
        )
        for (mutate in changed) {
            val contradicted = original.copy(
                readiness = receipt.copy(probes = receipt.probes.map { it.copy(sample = mutate(requireNotNull(it.sample))) })
            )
            assertNull(benchmarkQuickRetestSource(listOf(contradicted), current(), plan, 300))
        }
        val proof = retained()
        val first = receipt.probes.first()
        val sample = requireNotNull(first.sample)
        assertTrue(proof.schemas.getValue(digest).matches(first, false))
        assertFalse(proof.schemas.getValue(digest).matches(first.copy(sample = sample.copy(answerTruncated = true)), false))
        assertFalse(proof.schemas.getValue(digest).matches(first.copy(sample = sample.copy(outcome = BenchmarkOutcome.FAILED)), false))
    }

    @Test fun conflictingRunCopiesAndImpossibleEndBoundsCannotGrantSetupReuse() {
        val original = source()
        val next = current()
        assertNotNull(benchmarkQuickRetestSource(listOf(original, original), next, plan, 300))
        for (conflict in listOf(
            original.copy(canceled = true),
            original.copy(profileUid = "another-profile"),
            original.copy(readinessBinding = "another-binding")
        )) {
            assertNull(benchmarkQuickRetestSource(listOf(original, conflict), next, plan, 300))
            assertNull(benchmarkQuickRetestSource(listOf(conflict, original), next, plan, 300))
        }
        val unrelated = original.copy(id = "unrelated", profileUid = "another-profile")
        assertNotNull(benchmarkQuickRetestSource(listOf(original, unrelated, unrelated.copy(canceled = true)), next, plan, 300))
        val prior = next.copy(id = "prior", finished = true)
        assertNotNull(benchmarkQuickRetestSource(listOf(original, prior, prior), next, plan, 300))
        assertNull(benchmarkQuickRetestSource(listOf(original, prior, prior.copy(canceled = true)), next, plan, 300))
        assertNull(benchmarkQuickRetestSource(listOf(original.copy(id = "")), next, plan, 300))
        assertNull(benchmarkQuickRetestSource(listOf(original.copy(endedAt = 199)), next, plan, 300))
        assertNull(benchmarkQuickRetestSource(listOf(original.copy(endedAt = 301)), next, plan, 300))
        assertNotNull(benchmarkQuickRetestSource(listOf(original.copy(endedAt = 200)), next, plan, 300))
    }

    @Test fun distinctProbeLabelsCannotReuseTheSameObservedExecution() {
        val original = source()
        val receipt = requireNotNull(original.readiness)
        val probes = receipt.probes
        val conflicts = listOf<(BenchmarkSample) -> BenchmarkSample>(
            { it.copy(attemptId = "same-attempt") },
            { it.copy(logicalRequestId = "same-logical-request") },
            { it.copy(physicalRequestIds = listOf("same-physical-request")) }
        )
        conflicts.forEach { mutate ->
            val reused = original.copy(
                readiness = receipt.copy(probes = probes.map { it.copy(sample = mutate(requireNotNull(it.sample))) })
            )
            assertNull(benchmarkQuickRetestSource(listOf(reused), current(), plan, 300))
        }
        val independent = original.copy(
            readiness = receipt.copy(
                probes = probes.map { probe ->
                    probe.copy(
                        sample = requireNotNull(probe.sample).copy(
                            attemptId = probe.id,
                            logicalRequestId = probe.id,
                            physicalRequestIds = listOf(probe.id)
                        )
                    )
                }
            )
        )
        assertNotNull(benchmarkQuickRetestSource(listOf(independent), current(), plan, 300))
    }

    @Test fun replayedPhysicalRequestCannotQualifyFullOrQuickReadiness() = runTest {
        for (quick in listOf(null, retained())) {
            var calls = 0
            val result = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                calls++
                sample(test).copy(attemptId = test.id, physicalRequestIds = listOf("replayed-request")).also { retain(it) }
            }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = quick)
            assertEquals(2, calls)
            assertFalse(result.ready)
            assertFalse(result.independentCasesReady)
            assertEquals(2, result.probes.size)
            assertTrue(result.probes.first().passed)
            assertFalse(result.probes.last().passed)
            if (quick != null) assertEquals("INVALIDATED", result.reuse?.status)
        }
    }

    @Test fun quickCanaryCannotReplayExecutionFromOriginalQualificationOrScoredWork() = runTest {
        val original = source()
        val readiness = requireNotNull(original.readiness)
        val prior = sample(plan.single()).copy(
            attemptId = "prior-attempt",
            logicalRequestId = "prior-logical",
            physicalRequestIds = listOf("prior-physical"),
            invocationIds = listOf("prior-invocation"),
            providerRequestIdHash = benchmarkHash("prior-provider")
        )
        val replay = listOf<(BenchmarkSample) -> BenchmarkSample>(
            { it.copy(attemptId = prior.attemptId) },
            { it.copy(logicalRequestId = prior.logicalRequestId) },
            { it.copy(physicalRequestIds = prior.physicalRequestIds) },
            { it.copy(invocationIds = prior.invocationIds) },
            { it.copy(providerRequestIdHash = prior.providerRequestIdHash) }
        )
        val sources = listOf(
            original.copy(readiness = readiness.copy(probes = listOf(readiness.probes.first().copy(sample = prior)) + readiness.probes.drop(1))),
            original.copy(samples = listOf(prior))
        )
        for (old in sources) {
            val proof = requireNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
            for (mutate in replay) {
                var calls = 0
                val result = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                    calls++
                    mutate(sample(test)).also { retain(it) }
                }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = proof)
                assertEquals(1, calls)
                assertFalse(result.independentCasesReady)
                assertEquals("INVALIDATED", result.reuse?.status)
                assertFalse(result.probes.single().passed)
            }
            val independent = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                sample(test).copy(attemptId = test.id, physicalRequestIds = listOf(test.id)).also { retain(it) }
            }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = proof)
            assertTrue(independent.independentCasesReady)
            assertEquals("CANARIES_CONFIRMED", independent.reuse?.status)
        }
    }

    @Test fun scoredReplayOfFullQualificationProbeCannotSupplySetupProof() {
        val original = source()
        val receipt = requireNotNull(original.readiness)
        val probe = requireNotNull(receipt.probes.first().sample).copy(logicalRequestId = "probe-logical")
        val old = original.copy(
            readiness = receipt.copy(probes = listOf(receipt.probes.first().copy(sample = probe)) + receipt.probes.drop(1))
        )
        val scored = sample(plan.single()).copy(logicalRequestId = "probe-logical")
        assertNull(benchmarkQuickRetestSource(listOf(old.copy(samples = listOf(scored))), current(), plan, 300))
        assertNotNull(benchmarkQuickRetestSource(listOf(old.copy(samples = listOf(scored.copy(logicalRequestId = "fresh-scored")))), current(), plan, 300))
    }

    @Test fun duplicateScoredExecutionRevokesSetupProof() {
        val first = sample(plan.single()).copy(logicalRequestId = "shared-logical")
        val second = first.copy(testId = "different-fixture", attemptId = "different-attempt")
        val invalid = source().copy(samples = listOf(first, second))
        assertTrue(invalid.invalidatesRetainedSetup())
        assertNull(benchmarkQuickRetestSource(listOf(invalid), current(), plan, 300))
        val independent = invalid.copy(samples = listOf(first, second.copy(logicalRequestId = "fresh-logical")))
        assertFalse(independent.invalidatesRetainedSetup())
        assertNotNull(benchmarkQuickRetestSource(listOf(independent), current(), plan, 300))
    }

    @Test fun interveningRunsCannotReuseEarlierExecutionAsSetupEvidence() {
        val original = source().copy(samples = listOf(sample(plan.single()).copy(physicalRequestIds = listOf("original-request"))))
        val previous = current().copy(
            id = "previous",
            finished = true,
            samples = listOf(sample(plan.single()).copy(physicalRequestIds = listOf("previous-request")))
        )
        val next = current().copy(startedAt = 500)
        val replay = previous.copy(id = "replay", startedAt = 400, samples = original.samples)
        assertNull(benchmarkQuickRetestSource(listOf(original, replay), next, plan, 500))
        val secondReplay = previous.copy(id = "second-replay", startedAt = 400)
        assertNull(benchmarkQuickRetestSource(listOf(original, previous, secondReplay), next, plan, 500))
        val independent = secondReplay.copy(samples = listOf(sample(plan.single()).copy(physicalRequestIds = listOf("fresh-request"))))
        assertNotNull(benchmarkQuickRetestSource(listOf(original, previous, independent), next, plan, 500))
        assertNotNull(benchmarkQuickRetestSource(listOf(original, replay.copy(readinessBinding = "other")), next, plan, 500))
    }

    @Test fun interveningCompatibleRetestCannotSupplyReplayedCanaryEvidence() = runTest {
        val priorProbe = sample(plan.single()).copy(logicalRequestId = "previous-probe")
        val priorScored = sample(plan.single()).copy(physicalRequestIds = listOf("previous-scored"))
        val prior = current().copy(
            id = "previous-retest",
            finished = true,
            readiness = metadata().copy(
                probes = listOf(BenchmarkReadinessProbe("prior-probe", BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1, priorProbe, null, true, null, "TERMINAL"))
            ),
            samples = listOf(priorScored)
        )
        val next = current().copy(startedAt = 400)
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(source(), prior), next, plan, 400))
        val replays = listOf<(BenchmarkSample) -> BenchmarkSample>(
            { it.copy(logicalRequestId = priorProbe.logicalRequestId) },
            { it.copy(physicalRequestIds = priorScored.physicalRequestIds) }
        )
        for (replay in replays) {
            val result = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                replay(sample(test)).also { retain(it) }
            }, {}, now = { 400 }).run(plan, policy, false, false, quickRetest = proof)
            assertFalse(result.independentCasesReady)
            assertEquals("INVALIDATED", result.reuse?.status)
        }
        val independent = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            sample(test).copy(logicalRequestId = test.id).also { retain(it) }
        }, {}, now = { 400 }).run(plan, policy, false, false, quickRetest = proof)
        assertTrue(independent.independentCasesReady)
        val otherBinding = prior.copy(readinessBinding = "different-binding")
        val separate = requireNotNull(benchmarkQuickRetestSource(listOf(source(), otherBinding), next, plan, 400))
        assertFalse(separate.retainedExecutionIdentities.contains("logical" to "previous-probe"))
        assertFalse(separate.retainedExecutionIdentities.contains("request" to "previous-scored"))
    }

    @Test fun identityBindsAdapterSourceCredentialGenerationSchemaAndDeviceRuntime() {
        fun binding(configuration: String = "endpoint-model-settings", generation: String? = "vault-generation", revision: String = "a".repeat(40), manifest: String = "schema-fixture-digest", device: String? = null, local: Boolean = false) = benchmarkSetupBinding(configuration, generation, revision, manifest, device, local)
        val baseline = binding()
        assertNotNull(baseline)
        assertEquals(baseline, binding())
        assertNotEquals(baseline, binding(configuration = "other-endpoint-or-model"))
        assertNotEquals(baseline, binding(generation = "rotated-account"))
        assertNotEquals(baseline, binding(revision = "b".repeat(40)))
        assertNotEquals(baseline, binding(manifest = "new-schema"))
        assertNull(binding(generation = null))
        assertNull(binding(revision = "unknown"))
        assertNull(binding(local = true))
        assertNotEquals(binding(local = true, device = "native-runtime-device-A"), binding(local = true, device = "native-runtime-device-B"))
    }

    @Test fun freshTextAndOneSchemaCanaryAllowDiagnosticsWithoutFreshQualification() = runTest {
        val calls = mutableListOf<String>()
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            calls += test.id
            sample(test).also { retain(it) }
        }, { saved += it }, now = { 300 }).run(plan, policy, false, false, quickRetest = retained())
        assertEquals(2, calls.size)
        assertEquals("readiness-text", calls.first())
        assertEquals(2, receipt.probes.size)
        assertTrue(receipt.independentCasesReady)
        assertFalse(receipt.ready)
        assertEquals("UNKNOWN", receipt.reuse!!.servingRevision)
        assertEquals("CANARIES_CONFIRMED", receipt.reuse.status)
        assertEquals(setOf("json:$digest"), receipt.reuse.reusedCheckIds)
        assertTrue(receipt.reuse.freshCanaryPassed)
        assertEquals(receipt, saved.last())
        assertEquals("QUICK_RETEST_REQUIRES_FULL_QUALIFICATION", benchmarkReadinessExclusion(current().copy(readiness = receipt)))
        assertTrue(benchmarkTaskEfficiency(current().copy(finished = true, readiness = receipt)).provisional)
    }

    @Test fun changedOrFailedCanaryStopsAndInvalidatesInsteadOfReusingOrSilentlyRetrying() = runTest {
        for (mutate in listOf<(BenchmarkSample) -> BenchmarkSample>(
            { it.copy(outcome = BenchmarkOutcome.FAILED) },
            { it.copy(adapterRequestSettings = it.adapterRequestSettings + ("responseFormatDigest" to benchmarkHash("changed"))) },
            { it.copy(cleanupReceipt = null) }
        )) {
            var calls = 0
            val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                calls++
                sample(test).let { if (test.category == "json") mutate(it) else it }.also { retain(it) }
            }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = retained())
            assertEquals(2, calls)
            assertFalse(receipt.independentCasesReady)
            assertEquals("INVALIDATED", receipt.reuse!!.status)
            assertTrue(receipt.reuse.reusedCheckIds.isEmpty())
        }
    }

    private val servingProfile = BenchmarkProfileSettings(
        model = "configured-model",
        temperature = null,
        topP = null,
        topK = null,
        outputTokens = null,
        reasoning = false,
        streaming = true,
        systemPromptDigest = benchmarkHash(""),
        toolsDisabled = false,
        requestedAccelerator = null,
        providerOptionsDigest = benchmarkHash("")
    )

    private var servingSequence = 0

    private fun serving(sample: BenchmarkSample, model: String?, route: String?): BenchmarkSample {
        val sequence = ++servingSequence
        val physical = "fixture-physical-$sequence"
        val invocation = "fixture-invocation-$sequence"
        val response = benchmarkHash("fixture-response-$sequence")
        val timing = route?.let {
            BenchmarkProviderTimingReceipt(
                benchmarkHash(invocation),
                response,
                response,
                1,
                2,
                3,
                200,
                ProviderServingRouteEvidence(ProviderServingRouteStatus.OBSERVED, it, response),
                benchmarkHash(physical)
            )
        }
        return sample.copy(
            physicalRequestIds = listOf(physical),
            invocationIds = listOf(invocation),
            rounds = listOf(
                BenchmarkRoundMetrics(
                    1,
                    10,
                    10,
                    false,
                    "stop",
                    true,
                    reportedModelIds = listOfNotNull(model),
                    providerTimingObservations = listOfNotNull(timing)
                )
            ),
            settingsReceipt = BenchmarkSettingsReceipt(
                policy,
                servingProfile,
                servingProfile,
                emptySet(),
                null,
                observed = route?.let { BenchmarkSettingsEvidence("test observation", mapOf("observedProviderRoute" to it), "fixture response") }
            )
        )
    }

    @Test fun changedObservedServingModelOrRouteRevokesReuseBeforeSchemaDispatch() = runTest {
        val original = source()
        val old = original.copy(
            readiness = original.readiness!!.copy(
                probes = original.readiness.probes.map {
                    it.copy(sample = serving(requireNotNull(it.sample), "model-a", "route-a"))
                }
            )
        )
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
        for ((model, route) in listOf("model-b" to "route-a", "model-a" to "route-b")) {
            var calls = 0
            val result = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
                calls++
                serving(sample(test), model, route).also { retain(it) }
            }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = proof)
            assertEquals(1, calls)
            assertFalse(result.independentCasesReady)
            assertEquals("INVALIDATED", result.reuse!!.status)
            assertEquals("UNKNOWN", result.reuse.servingRevision)
        }
    }

    @Test fun missingServingMetadataStaysUnknownAndFreshCanariesCannotContradictEachOther() = runTest {
        val original = source()
        val old = original.copy(
            readiness = original.readiness!!.copy(
                probes = original.readiness.probes.map {
                    it.copy(sample = serving(requireNotNull(it.sample), "model-a", "route-a"))
                }
            )
        )
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
        val unknown = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            serving(sample(test), null, null).also { retain(it) }
        }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = proof)
        assertTrue(unknown.independentCasesReady)
        assertFalse(unknown.ready)
        assertEquals("UNKNOWN", unknown.reuse!!.servingRevision)
        val changed = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            serving(sample(test), if (test.category == "json") "model-b" else "model-a", null).also { retain(it) }
        }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = retained())
        assertFalse(changed.independentCasesReady)
        assertEquals("INVALIDATED", changed.reuse!!.status)
    }

    @Test fun conflictingOriginalServingObservationsCannotSupplySetupProof() {
        val original = source()
        val old = original.copy(
            readiness = original.readiness!!.copy(
                probes = original.readiness.probes.mapIndexed { index, probe ->
                    probe.copy(sample = serving(requireNotNull(probe.sample), "model-$index", "route-a"))
                }
            )
        )
        assertNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
    }

    @Test fun scoredServingDriftDisqualifiesTheOriginalFullSetup() {
        val original = source()
        val readiness = requireNotNull(original.readiness)
        val old = original.copy(
            readiness = readiness.copy(
                probes = readiness.probes.map { it.copy(sample = serving(requireNotNull(it.sample), "model-a", "route-a")) }
            ),
            samples = listOf(serving(sample(plan.single()), "model-a", "route-b"))
        )
        assertTrue(old.invalidatesRetainedSetup())
        assertNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
        val matching = old.copy(samples = listOf(serving(sample(plan.single()), "model-a", "route-a")))
        assertNotNull(benchmarkQuickRetestSource(listOf(matching), current(), plan, 300))
    }

    @Test fun scoredServingDriftRevokesReuseEvenWhenFreshCanariesOmitIdentity() {
        val original = source()
        val old = original.copy(samples = listOf(serving(sample(plan.single()), "model-a", "route-a")))
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(old), current(), plan, 300))
        val newer = current().copy(
            id = "scored-drift",
            finished = true,
            readiness = metadata().copy(reuse = proof.reuse.copy(status = "CANARIES_CONFIRMED", freshCanaryPassed = true)),
            samples = listOf(serving(sample(plan.single()), "model-b", "route-a"))
        )
        assertTrue(proof.reuse.observedServingIdentity.isNotEmpty())
        assertTrue(newer.invalidatesRetainedSetup())
        assertNull(benchmarkQuickRetestSource(listOf(old, newer), current().copy(startedAt = 400), plan, 400))
        val legacy = newer.copy(readiness = metadata().copy(reuse = proof.reuse.copy(observedServingIdentity = emptyMap())))
        assertNull(benchmarkQuickRetestSource(listOf(old, legacy), current().copy(startedAt = 400), plan, 400))
        val unknown = newer.copy(samples = listOf(serving(sample(plan.single()), null, null)))
        assertFalse(unknown.invalidatesRetainedSetup())
        assertNotNull(benchmarkQuickRetestSource(listOf(old, unknown), current().copy(startedAt = 400), plan, 400))
    }

    @Test fun interveningServingObservationsCannotHideDriftBehindUnknownSource() {
        val original = source()
        val next = current().copy(startedAt = 500)
        fun prior(id: String, startedAt: Long, model: String?, route: String?) = current().copy(
            id = id,
            startedAt = startedAt,
            finished = true,
            samples = listOf(serving(sample(plan.single()), model, route))
        )
        val first = prior("first", 300, "model-a", "route-a")
        val unknown = prior("unknown", 350, null, null)
        val matching = prior("matching", 400, "model-a", "route-a")
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(original, first, unknown, matching), next, plan, 500))
        assertEquals(benchmarkObservedSetupIdentity(first.samples), proof.observedServingIdentity)
        assertEquals(proof.observedServingIdentity, proof.reuse.observedServingIdentity)
        assertEquals(200L, proof.reuse.observedAt)
        assertEquals(200 + BENCHMARK_SETUP_REUSE_MAX_AGE_MS, proof.reuse.expiresAt)
        for (changed in listOf(prior("model-drift", 400, "model-b", "route-a"), prior("route-drift", 400, "model-a", "route-b"))) {
            assertNull(benchmarkQuickRetestSource(listOf(original, first, unknown, changed), next, plan, 500))
            assertNull(benchmarkQuickRetestSource(listOf(changed, unknown, first, original), next, plan, 500))
        }
    }

    @Test fun confirmedQuickReceiptPreservesServingIdentityAfterInterveningHistoryDeletion() {
        val original = source()
        val next = current().copy(startedAt = 500)
        val observed = benchmarkObservedSetupIdentity(listOf(serving(sample(plan.single()), "model-a", "route-a")))
        val receipt = retained().reuse.copy(status = "CANARIES_CONFIRMED", freshCanaryPassed = true, observedServingIdentity = observed)
        val previous = current().copy(
            id = "previous-quick",
            finished = true,
            readiness = metadata().copy(reuse = receipt)
        )
        val matching = current().copy(
            id = "matching",
            startedAt = 400,
            finished = true,
            samples = listOf(serving(sample(plan.single()), "model-a", "route-a"))
        )
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(original, previous), next, plan, 500))
        assertEquals(observed, proof.observedServingIdentity)
        assertEquals(receipt.expiresAt, proof.reuse.expiresAt)
        assertNotNull(benchmarkQuickRetestSource(listOf(original, previous, matching), next, plan, 500))
        for (drift in listOf(
            matching.copy(samples = listOf(serving(sample(plan.single()), "model-b", "route-a"))),
            matching.copy(samples = listOf(serving(sample(plan.single()), "model-a", "route-b")))
        )) {
            assertNull(benchmarkQuickRetestSource(listOf(original, previous, drift), next, plan, 500))
            assertNull(benchmarkQuickRetestSource(listOf(drift, previous, original), next, plan, 500))
            val foreign = previous.copy(readiness = metadata().copy(reuse = receipt.copy(sourceRunId = "other-source")))
            assertNotNull(benchmarkQuickRetestSource(listOf(original, foreign, drift), next, plan, 500))
        }
    }

    @Test fun earlierStartedOverlappingRunsCannotHideContradictions() {
        val original = source().copy(
            samples = listOf(serving(sample(plan.single()), "model-a", "route-a"))
        )
        val next = current().copy(startedAt = 500)
        val earlier = current().copy(
            id = "earlier",
            startedAt = 50,
            endedAt = 150,
            finished = true,
            samples = listOf(serving(sample(plan.single()), "model-b", "route-b"))
        )
        val failure = earlier.copy(samples = listOf(sample(plan.single()).copy(outcome = BenchmarkOutcome.FAILED)))
        val replay = earlier.copy(samples = original.samples)
        val lateReadiness = earlier.copy(endedAt = null, readiness = metadata().copy(finishedAt = 150))
        for (contradiction in listOf(earlier, failure, replay, lateReadiness, earlier.copy(endedAt = original.startedAt))) {
            assertNull(benchmarkQuickRetestSource(listOf(original, contradiction), next, plan, 500))
            assertNull(benchmarkQuickRetestSource(listOf(contradiction, original), next, plan, 500))
        }
        assertNotNull(benchmarkQuickRetestSource(listOf(original, earlier.copy(endedAt = 99)), next, plan, 500))
        assertNotNull(benchmarkQuickRetestSource(listOf(original, earlier.copy(profileUid = "other-profile")), next, plan, 500))
        val compatible = earlier.copy(samples = listOf(serving(sample(plan.single()), "model-a", "route-a")))
        assertNotNull(benchmarkQuickRetestSource(listOf(original, compatible), next, plan, 500))
    }

    @Test fun earlierUnretiredRunWithoutEndCannotGrantSetupReuse() {
        val original = source()
        val next = current().copy(startedAt = 500)
        val earlier = current().copy(id = "earlier-active", startedAt = 50)
        for (active in listOf(earlier, earlier.copy(readiness = metadata().copy(finishedAt = 90)))) {
            assertNull(benchmarkQuickRetestSource(listOf(original, active), next, plan, 500))
            assertNull(benchmarkQuickRetestSource(listOf(active, original), next, plan, 500))
        }
        val retired = earlier.copy(finished = true, endedAt = 99)
        assertNotNull(benchmarkQuickRetestSource(listOf(original, retired), next, plan, 500))
        assertNotNull(benchmarkQuickRetestSource(listOf(original, earlier.copy(profileUid = "other-profile")), next, plan, 500))
    }

    @Test fun failedTextCanaryStopsBeforeAnySchemaRequest() = runTest {
        var calls = 0
        val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            calls++
            sample(test).copy(outcome = BenchmarkOutcome.FAILED).also { retain(it) }
        }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = retained())
        assertEquals(1, calls)
        assertFalse(receipt.independentCasesReady)
        assertEquals("INVALIDATED", receipt.reuse!!.status)
    }

    @Test fun configurationChangesBeforeDispatchInvalidateWithoutARequest() = runTest {
        val saved = mutableListOf<BenchmarkReadinessReceipt>()
        val result = runCatching {
            BenchmarkReadinessRunner({ _, _ -> metadata() }, { _, _, _ -> error("Must not dispatch") }, { saved += it }, now = { 300 }).run(plan, policy, false, false, quickRetest = retained(), revalidateReuse = { false })
        }
        assertTrue(result.exceptionOrNull() is BenchmarkProviderFailureException)
        assertEquals("INVALIDATED", saved.last().reuse!!.status)
        assertTrue(saved.last().probes.isEmpty())
    }

    @Test fun configurationChangesDuringCanaryInvalidateItsResult() = runTest {
        var current = true
        var calls = 0
        val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            calls++
            current = false
            sample(test).also { retain(it) }
        }, {}, now = { 300 }).run(plan, policy, false, false, quickRetest = retained(), revalidateReuse = { current })
        assertEquals(1, calls)
        assertFalse(receipt.independentCasesReady)
        assertEquals("INVALIDATED", receipt.reuse!!.status)
    }

    @Test fun expiryDuringFreshCanaryCannotRenewRetainedSetup() = runTest {
        val proof = retained()
        var clock = 300L
        var calls = 0
        val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            calls++
            clock = proof.reuse.expiresAt
            sample(test).also { retain(it) }
        }, {}, now = { clock }).run(plan, policy, false, false, quickRetest = proof)
        assertEquals(1, calls)
        assertFalse(receipt.independentCasesReady)
        assertEquals("INVALIDATED", receipt.reuse!!.status)
        assertEquals(proof.reuse.expiresAt, receipt.reuse.expiresAt)
    }

    @Test fun localCanaryMustMatchActuallyDispatchedRetiredNativeConfiguration() = runTest {
        fun native(test: BenchmarkCase, key: String): BenchmarkSample {
            val configuration = GenerationConfigReceipt(test.id, 1, "engine", null, 256, measuredPromptTokens = 10, structuredOutputCompatibilityKey = key, observedAtElapsedMs = 1)
            val execution = RuntimeExecutionReceipt(runtimeRequestId = test.id, nativeEntered = true, nativeReturned = true, terminalKind = "eos", promptTokens = 10, sampledTokens = 10, configuration = configuration)
            val cleanup = RuntimeCleanupReceipt(test.id, requiredActions = setOf("close_conversation"), obligationsObserved = true, nativeClosureConfirmed = true, conversationClosed = true, engineHealthy = true)
            return sample(test).copy(runtimeExecutions = listOf(execution), runtimeCleanup = cleanup, cleanupReceipt = "confirmed", adapterRequestSettings = emptyMap())
        }
        val original = source()
        val observed = original.copy(local = true, readiness = original.readiness!!.copy(probes = original.readiness.probes.map { it.copy(compatibilityKey = "loaded", sample = native(plan.single().copy(id = it.id), "loaded")) }))
        val proof = requireNotNull(benchmarkQuickRetestSource(listOf(observed), current().copy(local = true), plan, 300))
        for (key in listOf("loaded", "changed-native-configuration")) {
            val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain -> native(test, key).also { retain(it) } }, {}, now = { 300 }).run(plan, policy, true, false, quickRetest = proof)
            assertEquals(key == "loaded", receipt.independentCasesReady)
            assertEquals(if (key == "loaded") "CANARIES_CONFIRMED" else "INVALIDATED", receipt.reuse!!.status)
            assertFalse(receipt.ready)
        }
    }

    @Test fun explicitFullQualificationAlwaysPerformsEveryProbeAndDoesNotRenewOldQuickProof() = runTest {
        var calls = 0
        val receipt = BenchmarkReadinessRunner({ _, _ -> metadata() }, { test, _, retain ->
            calls++
            sample(test).also { retain(it) }
        }, {}, now = { 300 }).run(plan, policy, false, false)
        assertEquals(3, calls)
        assertTrue(receipt.ready)
        assertNull(receipt.reuse)
        assertNull(benchmarkQuickRetestSource(listOf(source()), current().copy(setupMode = BenchmarkSetupMode.FULL_QUALIFICATION), plan, 300))
        val quickOnly = source().copy(setupMode = BenchmarkSetupMode.QUICK_RETEST, readiness = receipt)
        assertNull(benchmarkQuickRetestSource(listOf(quickOnly), current(), plan, 300))
    }

    @Test fun failedCanariesSchemaErrorsAndCancellationRevokeOriginalReuseAuthority() {
        val run = current().copy(readiness = metadata().copy(reuse = retained().reuse.copy(status = "CANARIES_CONFIRMED", freshCanaryPassed = true)))
        assertFalse(run.invalidatesRetainedSetup())
        assertTrue(run.copy(canceled = true).invalidatesRetainedSetup())
        assertTrue(run.copy(stoppedReason = "Interrupted").invalidatesRetainedSetup())
        assertTrue(run.copy(readiness = run.readiness!!.copy(reuse = run.readiness.reuse!!.copy(status = "INVALIDATED"))).invalidatesRetainedSetup())
        assertTrue(run.copy(samples = listOf(sample(plan.single()).copy(failureCategory = "STRUCTURED_OUTPUT_SCHEMA_MISMATCH"))).invalidatesRetainedSetup())
        assertFalse(source().invalidatesRetainedSetup())
        assertTrue(source().copy(samples = listOf(sample(plan.single()).copy(failureCategory = "STRUCTURED_OUTPUT_SCHEMA_MISMATCH"))).invalidatesRetainedSetup())
    }
}
