package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkComparisonAnchorTest {
    private fun qualifiedRun(id: String, speed: Int): BenchmarkRun {
        val manifest = benchmarkSuiteForVersion(16, BenchmarkMode.FULL)
        val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
        val settings = BenchmarkProfileSettings("model-$id", 0f, 1f, null, 2048, false, true, "prompt", false, null, "route-$id")
        val firstText = 100_000L / speed
        val decode = 1_000_000L / speed
        return BenchmarkRun(
            id, id, id, "OPENROUTER", settings.model, "configuration-$id", false, BenchmarkMode.FULL, 1000,
            samples = manifest.map { test ->
                val invocation = "invocation-$id-${test.id}"
                val physical = "physical-$id-${test.id}"
                val response = benchmarkHash("response-$id-${test.id}")
                BenchmarkSample(
                    test.id, test.label, test.category, BenchmarkOutcome.PASSED, firstText + decode,
                    firstTextMs = firstText, lastTextMs = firstText + decode, chunks = 2,
                    outputTokens = 1000, outputCharacters = 4000, referenceTokens = 1001,
                    referenceDecodeTokens = 1000, tokenBasis = ReferenceTextTokenizer.VERSION,
                    warmup = test.warmup, workload = test.workload, canonicalAnswer = test.expected,
                    requestDispatched = true, terminalReceived = true, timingEligible = true,
                    cacheRegime = "provider_reported_uncached",
                    invocationIds = listOf(invocation), physicalRequestIds = listOf(physical),
                    rounds = listOf(
                        BenchmarkRoundMetrics(
                            1,
                            100,
                            1000,
                            false,
                            "stop",
                            true,
                            reportedModelIds = listOf("observed-model-$id"),
                            cacheObservations = listOf(BenchmarkCacheObservation("request-${test.id}", 0, "FINAL")),
                            providerTimingObservations = listOf(
                                BenchmarkProviderTimingReceipt(
                                    benchmarkHash(invocation),
                                    response,
                                    response,
                                    1,
                                    2,
                                    3,
                                    200,
                                    ProviderServingRouteEvidence(ProviderServingRouteStatus.OBSERVED, "observed-route-$id", response),
                                    benchmarkHash(physical)
                                )
                            )
                        )
                    ),
                    settingsReceipt = BenchmarkSettingsReceipt(
                        policy,
                        settings,
                        settings,
                        emptySet(),
                        test.responseSchemaJson?.let(::benchmarkHash),
                        observed = BenchmarkSettingsEvidence("test observation", mapOf("observedProviderRoute" to "observed-route-$id"), "fixture response")
                    )
                )
            },
            suiteVersion = 16, measurementVersion = 4, scoringVersion = 6, plannedTrials = manifest.size,
            appCommit = "a".repeat(40), runtimeVersion = "remote-stream-v1", backend = "remote",
            device = "test-device", cacheRegime = "provider_reported_uncached", loadRegime = "warm",
            fixtureManifestHash = benchmarkHash(manifest.joinToString("\n") { it.id + it.prompt + it.expected }),
            caseManifest = manifest, executionPolicy = policy, fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY,
            outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, deadlinePolicy = "fixed-deadline-v1",
            readiness = BenchmarkReadinessReceipt(
                800,
                900,
                listOf(BenchmarkReadinessCheck("initialization", BenchmarkReadinessStatus.PASSED)),
                setOf("initialization"),
                executionPolicy = policy
            )
        )
    }

    @Test fun suite16LeadersCompareDistinctModelsAndRoutesWithoutPoolingTheirRuns() {
        val slow = qualifiedRun("slow", 10)
        val fast = qualifiedRun("fast", 100)
        assertNotEquals(DynamicScoreEngine.cohort(slow), DynamicScoreEngine.cohort(fast))
        assertEquals(DynamicScoreEngine.comparisonCohort(slow), DynamicScoreEngine.comparisonCohort(fast))
        val rows = DynamicScoreEngine.snapshot(listOf(slow, fast), 1, 2000).rows.associateBy { it.profileUid }
        val slower = rows.getValue("slow")
        val faster = rows.getValue("fast")
        assertTrue(slower.verified && faster.verified)
        assertEquals(listOf("slow"), slower.sourceRunIds)
        assertEquals(listOf("fast"), faster.sourceRunIds)
        assertEquals(10.0, requireNotNull(slower.speed), 0.0001)
        assertEquals(100.0, requireNotNull(faster.speed), 0.0001)
        assertEquals(10.0, requireNotNull(slower.speedScore), 0.0001)
        assertEquals(100.0, requireNotNull(faster.speedScore), 0.0001)
        assertEquals(10.0, requireNotNull(slower.latencyScore), 0.0001)
        assertEquals(100.0, requireNotNull(faster.latencyScore), 0.0001)
        assertTrue(slower.explanation.contains("2 eligible profiles"))
        assertEquals(90.0, requireNotNull(benchmarkComparisonMetrics(slower, faster).single { it.label == "Speed score" }.difference), 0.0001)
    }

    @Test fun suite16RepeatedSubjectsKeepTheirObservedIdentityAndSamplePopulation() {
        val first = qualifiedRun("subject", 10)
        val repeat = first.copy(id = "repeat", startedAt = 1200)
        val shifted = first.copy(
            id = "changed-serving-model",
            startedAt = 1400,
            samples = first.samples.map { sample -> sample.copy(rounds = sample.rounds.map { it.copy(reportedModelIds = listOf("different-serving-model")) }) }
        )
        val rows = DynamicScoreEngine.snapshot(listOf(first, repeat, shifted), 1, 2000).rows
        assertEquals(2, rows.size)
        assertEquals(setOf("subject", "repeat"), rows.single { "subject" in it.sourceRunIds }.sourceRunIds.toSet())
        assertEquals(listOf("changed-serving-model"), rows.single { "changed-serving-model" in it.sourceRunIds }.sourceRunIds)
        assertEquals(rows.first().comparisonCohort, rows.last().comparisonCohort)
        assertTrue(rows.all { it.explanation.contains("1 eligible profile") })
    }

    @Test fun suite16AnchorsKeepSourceWorkloadAndExecutionPoliciesSeparate() {
        val base = qualifiedRun("slow", 10)
        val fast = qualifiedRun("fast", 100)
        val incompatible = listOf(
            fast.copy(appCommit = "b".repeat(40)),
            fast.copy(fixtureManifestHash = "different-fixtures"),
            fast.copy(outputBudgetPolicy = BENCHMARK_OUTPUT_FIXED_POLICY),
            fast.copy(executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1),
            fast.copy(fixtureExecutionPolicy = "fixture-execution-v2"),
            fast.copy(deadlinePolicy = "different-deadline"),
            fast.copy(local = true),
            fast.copy(provider = "OLLAMA"),
            fast.copy(networkPolicy = "different-network"),
            fast.copy(backend = "different-backend"),
            fast.copy(runtimeVersion = "different-runtime"),
            fast.copy(structuredOutputMode = BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1),
            fast.copy(samples = fast.samples.map { it.copy(adapterRequestSettings = mapOf("responseSchemaDigest" to "a".repeat(64), "responseSchemaContract" to "OPENAI_RESPONSES", "responseFormatMode" to "JSON_SCHEMA")) })
        )
        incompatible.forEach { other ->
            assertNotEquals(DynamicScoreEngine.comparisonCohort(base), DynamicScoreEngine.comparisonCohort(other))
            val rows = DynamicScoreEngine.snapshot(listOf(base, other), 1, 2000).rows
            assertEquals(100.0, requireNotNull(rows.single { it.profileUid == "slow" }.speedScore), 0.0001)
            assertTrue(benchmarkComparisonMetrics(rows.first(), rows.last()).all { it.difference == null })
        }
        val local = fast.copy(local = true)
        assertNotEquals(DynamicScoreEngine.comparisonCohort(local), DynamicScoreEngine.comparisonCohort(local.copy(device = "another-device")))
        assertNotEquals(DynamicScoreEngine.comparisonCohort(local), DynamicScoreEngine.comparisonCohort(local.copy(powerPolicy = "another-power-policy")))
    }

    private fun withoutServingReceipt(sample: BenchmarkSample): BenchmarkSample = sample.copy(
        rounds = sample.rounds.map { round ->
            round.copy(providerTimingObservations = round.providerTimingObservations.map { it.copy(servingRoute = null) })
        }
    )

    @Test fun suite16AnchorsDoNotReplaceMissingIdentityOrMixedCacheEvidence() {
        val base = qualifiedRun("slow", 10)
        val fast = qualifiedRun("fast", 100)
        val incompatible = listOf(
            fast.copy(samples = fast.samples.map { withoutServingReceipt(it).copy(settingsReceipt = it.settingsReceipt?.copy(observed = null)) }),
            // A retained flat label alone must not establish response ownership.
            fast.copy(samples = fast.samples.map(::withoutServingReceipt)),
            fast.copy(samples = fast.samples.map { it.copy(rounds = it.rounds.map { round -> round.copy(reportedModelIds = emptyList()) }) }),
            fast.copy(samples = fast.samples.mapIndexed { index, sample -> if (index == 1) withoutServingReceipt(sample).copy(settingsReceipt = sample.settingsReceipt?.copy(observed = null)) else sample }),
            fast.copy(samples = fast.samples.map { it.copy(rounds = it.rounds.map { round -> round.copy(reportedModelIds = listOf("first-serving-model", "second-serving-model")) }) }),
            fast.copy(samples = fast.samples.map { it.copy(rounds = it.rounds.map { round -> round.copy(cacheObservations = listOf(BenchmarkCacheObservation("request", 100, "FINAL"))) }) })
        )
        incompatible.forEach { other ->
            assertNotEquals(DynamicScoreEngine.comparisonCohort(base), DynamicScoreEngine.comparisonCohort(other))
            val rows = DynamicScoreEngine.snapshot(listOf(base, other), 1, 2000).rows
            assertEquals(100.0, requireNotNull(rows.single { it.profileUid == "slow" }.speedScore), 0.0001)
        }
        val unknown = incompatible.first()
        assertTrue(benchmarkComparisonBinding(incompatible[1]).observedRoutes.isEmpty())
        assertTrue(benchmarkComparisonBinding(unknown).observedRoutes.isEmpty())
        assertTrue(benchmarkComparisonBinding(unknown).samplesWithoutObservedRoute > 0)
    }

    @Test fun suite16AcknowledgedRouteDoesNotEstablishServingIdentity() {
        val run = qualifiedRun("subject", 10)
        val acknowledged = BenchmarkSettingsEvidence(
            "configuration acknowledgement",
            mapOf("observedProviderRoute" to "acknowledged-route", "servingProvider" to "acknowledged-provider"),
            "fixture configuration response"
        )
        val onlyAcknowledged = run.copy(
            samples = run.samples.map { sample ->
                withoutServingReceipt(sample).copy(settingsReceipt = sample.settingsReceipt?.copy(acknowledged = acknowledged, observed = null))
            }
        )
        val unknown = benchmarkComparisonBinding(onlyAcknowledged)
        assertTrue(unknown.observedRoutes.isEmpty())
        assertEquals(run.samples.count { !it.warmup && !it.dispositionOnly }, unknown.samplesWithoutObservedRoute)
        assertNotEquals(DynamicScoreEngine.comparisonCohort(run), DynamicScoreEngine.comparisonCohort(onlyAcknowledged))

        val both = run.copy(
            samples = run.samples.map { sample ->
                sample.copy(settingsReceipt = sample.settingsReceipt?.copy(acknowledged = acknowledged))
            }
        )
        assertEquals(benchmarkComparisonBinding(run), benchmarkComparisonBinding(both))
    }

    @Test fun remoteModelCoverageRequiresEveryRetainedGenerationRound() {
        val run = qualifiedRun("subject", 10)
        val sample = run.samples.first { !it.warmup }
        val round = sample.rounds.single()
        fun withModels(ids: List<String>) = run.copy(
            samples = run.samples.map {
                if (it.testId == sample.testId) {
                    it.copy(rounds = listOf(round, round.copy(reportedModelIds = ids)))
                } else {
                    it
                }
            }
        )

        val complete = withModels(round.reportedModelIds)
        val binding = benchmarkComparisonBinding(complete)
        assertEquals(0, binding.samplesWithoutObservedModel)
        assertEquals("benchmark-comparison-binding-v4", binding.policy)
        for (ids in listOf(emptyList(), listOf(""), listOf(" "), round.reportedModelIds + "")) {
            val incomplete = withModels(ids)
            val observed = benchmarkComparisonBinding(incomplete)
            assertEquals(binding.observedModels, observed.observedModels)
            assertEquals(1, observed.samplesWithoutObservedModel)
            assertNotEquals(binding.identity, observed.identity)
            assertNotEquals(DynamicScoreEngine.comparisonCohort(complete), DynamicScoreEngine.comparisonCohort(incomplete))
            assertEquals(0, benchmarkComparisonBinding(incomplete.copy(local = true)).samplesWithoutObservedModel)
        }
        assertFalse(benchmarkSampleHasCompleteModelObservation(sample.copy(rounds = emptyList()), false))
        assertTrue(benchmarkSampleHasCompleteModelObservation(sample, false))
    }

    @Test fun interimCacheRequiresFinalInvocationEvidence() {
        val sample = qualifiedRun("subject", 10).samples.first { !it.warmup }
        fun withReceipts(summary: Int?, vararg receipts: BenchmarkCacheObservation) = sample.copy(
            reportedCachedPromptTokens = summary,
            rounds = sample.rounds.map { it.copy(cacheObservations = receipts.toList()) }
        )
        val initial = BenchmarkCacheObservation("one", 100, "INITIAL")
        val final = BenchmarkCacheObservation("one", 0, "FINAL")
        val pending = withReceipts(100, initial)
        assertEquals("unknown", benchmarkSampleObservedCache(pending))
        assertEquals("unknown", benchmarkObservedCache(pending))
        assertEquals("uncached", benchmarkSampleObservedCache(withReceipts(100, initial, final)))
        assertEquals("provider_reported_uncached", benchmarkObservedCache(withReceipts(100, initial, final)))
        assertEquals("unknown", benchmarkSampleObservedCache(withReceipts(100, initial, final.copy(invocationIdHash = "two"))))
        assertEquals("unknown", benchmarkSampleObservedCache(withReceipts(100, initial.copy(invocationIdHash = null), final)))
        assertEquals("contradictory", benchmarkSampleObservedCache(withReceipts(null, final.copy(phase = "invalid"))))
        assertEquals("contradictory", benchmarkSampleObservedCache(withReceipts(null, final.copy(invocationIdHash = " "))))
        assertEquals("cached", benchmarkSampleObservedCache(withReceipts(100)))
        assertEquals("unknown", benchmarkSampleObservedCache(withReceipts(null)))
    }

    @Test fun suite16ContradictoryCacheEvidenceCannotQualifyTiming() {
        val run = qualifiedRun("subject", 10)
        val sample = run.samples.first { !it.warmup }
        fun withReceipts(vararg receipts: BenchmarkCacheObservation) = sample.copy(
            rounds = sample.rounds.map { it.copy(cacheObservations = receipts.toList()) }
        )
        val negative = sample.copy(reportedCachedPromptTokens = -1)
        val conflicting = withReceipts(
            BenchmarkCacheObservation("same", 0, "FINAL"),
            BenchmarkCacheObservation("same", 100, "FINAL")
        )
        val negativeReceipt = withReceipts(BenchmarkCacheObservation("negative", -1, "FINAL"))
        listOf(negative, conflicting, negativeReceipt).forEach { malformed ->
            assertEquals("contradictory", benchmarkSampleObservedCache(malformed))
            val changed = run.copy(samples = run.samples.map { if (it.testId == sample.testId) malformed else it })
            assertNotEquals(DynamicScoreEngine.comparisonCohort(run), DynamicScoreEngine.comparisonCohort(changed))
            val row = DynamicScoreEngine.snapshot(listOf(changed), 1, 2000).rows.single()
            assertFalse(row.verified)
            assertNull(row.overall)
        }
        assertEquals(
            "mixed",
            benchmarkSampleObservedCache(
                withReceipts(BenchmarkCacheObservation("one", 0, "FINAL"), BenchmarkCacheObservation("two", 100, "FINAL"))
            )
        )
        assertEquals(
            "uncached",
            benchmarkSampleObservedCache(
                withReceipts(BenchmarkCacheObservation("same", 0, "FINAL"), BenchmarkCacheObservation("same", 0, "FINAL"))
            )
        )
    }

    @Test fun suite16MissingSourceDoesNotAuthorizeCrossSubjectAnchors() {
        val first = qualifiedRun("first", 10).copy(appCommit = "unknown")
        val second = qualifiedRun("second", 100).copy(appCommit = "unknown")
        assertNull(benchmarkComparisonBinding(first).sourceFingerprint)
        assertNotEquals(DynamicScoreEngine.comparisonCohort(first), DynamicScoreEngine.comparisonCohort(second))
    }

    @Test fun suite16UnqualifiedRunsCannotSetLeaders() {
        val slow = qualifiedRun("slow", 10)
        val fast = qualifiedRun("fast", 100).copy(readiness = null)
        assertEquals(DynamicScoreEngine.comparisonCohort(slow), DynamicScoreEngine.comparisonCohort(fast))
        val rows = DynamicScoreEngine.snapshot(listOf(slow, fast), 1, 2000).rows.associateBy { it.profileUid }
        assertTrue(rows.getValue("slow").verified)
        assertFalse(rows.getValue("fast").verified)
        assertNull(rows.getValue("fast").overall)
        assertEquals(100.0, requireNotNull(rows.getValue("slow").speedScore), 0.0001)
    }

    @Test fun historicalAnchorKeyRemainsTheHistoricalCohort() {
        val run = qualifiedRun("historical", 10).copy(suiteVersion = 9)
        assertEquals(DynamicScoreEngine.cohort(run), DynamicScoreEngine.comparisonCohort(run))
        val other = run.copy(model = "other-model", configKey = "other-route", appCommit = "other-source")
        assertEquals(DynamicScoreEngine.cohort(run), DynamicScoreEngine.cohort(other))
        assertEquals(DynamicScoreEngine.comparisonCohort(run), DynamicScoreEngine.comparisonCohort(other))
    }
}
