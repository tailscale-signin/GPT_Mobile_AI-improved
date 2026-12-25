package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.localruntime.EngineLoadReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.GenerationConfigReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferenceMetrics
import dev.chungjungsoo.gptmobile.data.localruntime.LocalSamplerConfig
import dev.chungjungsoo.gptmobile.data.localruntime.NativeInferenceMetrics
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkPerformanceEvidenceTest {
    private fun sample(index: Int, backend: String = "cpu", offload: Int = 0, first: Long = 100): BenchmarkSample {
        val test = BenchmarkPerformanceSuite.cases().first { it.performanceTrial?.dimension == BenchmarkPerformanceDimension.FIRST_VISIBLE_TEXT }.copy(repeatIndex = index)
        val load = EngineLoadReceipt("load", "artifact", "runtime", backend, backend, "engine", workerGenerationId = "worker", actualOffloadLayers = offload, contextTokens = 4096, templateIdentity = "template", startedAtElapsedMs = 0, completedAtElapsedMs = 5, outcome = "ready")
        val sampler = LocalSamplerConfig(40, .95f, 0f)
        val configuration = GenerationConfigReceipt("generation-$index", index.toLong(), "engine", sampler, 64, effectiveSampler = sampler, effectiveOutputTokens = 64, contextTokens = 4096, templateIdentity = "template", renderedPromptDigest = "same-rendered-prompt", reusedPromptTokens = 0, observedAtElapsedMs = 100, nativeAcknowledgedFields = setOf("sampler.temperature", "effectiveOutputTokens", "contextTokens", "renderedPromptDigest"))
        val receipt = RuntimeExecutionReceipt(runtimeRequestId = "request-$index", workerGenerationId = "worker", engineInstanceId = "engine", nativeOperationId = index.toLong(), nativeEntered = true, nativeReturned = true, terminalKind = "eos", promptTokens = 100, sampledTokens = 20, configuration = configuration, engineLoad = load)
        val cleanup = RuntimeCleanupReceipt("benchmark", workerGenerationId = "worker", engineInstanceId = "engine", requiredActions = setOf("close_conversation"), obligationsObserved = true, nativeClosureConfirmed = true, conversationClosed = true, engineHealthy = true)
        return BenchmarkSample("performance-$index", test.label, "performance", BenchmarkOutcome.PASSED, durationMs = first + 100, firstTextMs = first, outputCharacters = 11, requestDispatched = true, terminalReceived = true, fixtureContentHash = test.contentHash, repeatIndex = index, performanceTrial = test.performanceTrial, runtimeExecutions = listOf(receipt), runtimeCleanup = cleanup, cacheRegime = "observed_uncached", loadRegime = "ready", attemptId = "attempt-$index", validatorVersion = test.validatorVersion)
    }
    private fun run(id: String, backend: String = "cpu", first: Long = 100, repeats: Int = 3, at: Long = 1) = BenchmarkRun(
        id, "profile", "Friendly profile", "LITERT_LM", "model", "key", true, BenchmarkMode.PERFORMANCE, at, suiteVersion = 10, measurementVersion = 4,
        executionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, deviceBuild = "device-build", fixtureSetVersion = 4,
        requestedAccelerator = backend, deadlinePolicy = "benchmark-workload-deadlines-v2",
        readiness = BenchmarkReadinessReceipt(0, 1, listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED)), setOf("configuration")),
        samples = (0 until repeats).map { sample(it, backend, if (benchmarkBackendKind(backend) in setOf("gpu", "opencl")) 8 else 0, first) }, plannedTrials = repeats
    )

    @Test fun nativeTimingContextCannotAliasMissingOrDelimitedContext() {
        assertFalse(
            benchmarkNativeRuntimeContext("r:a", "b", null, null) ==
                benchmarkNativeRuntimeContext("r", "a:b", null, null)
        )
        assertFalse(
            benchmarkNativeRuntimeContext("r", "b", null, null) ==
                benchmarkNativeRuntimeContext("r", "b", "registry-unknown", "driver-unknown")
        )
        assertNull(benchmarkNativeRuntimeContext("r", "cpu", " ", null))
        assertNull(benchmarkNativeRuntimeContext("r", "cpu", null, ""))

        val original = run("runtime-context")
        val first = original.samples.first()
        val receipt = first.runtimeExecutions.single()
        val load = requireNotNull(receipt.engineLoad)
        fun withContext(registry: String?, driver: String?) = first.copy(
            runtimeExecutions = listOf(receipt.copy(engineLoad = load.copy(backendRegistry = registry, driverIdentity = driver)))
        )
        val absent = withContext(null, null)
        val literal = withContext("registry-unknown", "driver-unknown")
        val changed = withContext("registry-v2", null)
        val invalid = withContext(" ", null)
        val originalContext = benchmarkPerformanceContext(original, absent)
        assertNotNull(originalContext)
        assertFalse(originalContext == benchmarkPerformanceContext(original, literal))
        assertFalse(originalContext == benchmarkPerformanceContext(original, changed))
        assertNull(benchmarkPerformanceContext(original, invalid))

        fun speedRun(vararg samples: BenchmarkSample) = original.copy(
            samples = samples.map { it.copy(category = "speed") }
        )
        assertNull(benchmarkTimingExecutionExclusion(speedRun(absent, absent)))
        assertEquals("MIXED_ACTUAL_EXECUTION_CONTEXTS", benchmarkTimingExecutionExclusion(speedRun(absent, literal)))
        assertEquals("MIXED_ACTUAL_EXECUTION_CONTEXTS", benchmarkTimingExecutionExclusion(speedRun(absent, changed)))
        assertEquals("ACTUAL_EXECUTION_CONTEXT_UNKNOWN", benchmarkTimingExecutionExclusion(speedRun(absent, invalid)))
    }

    @Test fun repeatedClientHeapObservationsRemainSeparateFromPssAndUnknownLegacyHeap() {
        val original = run("heap")
        val resources = listOf(
            BenchmarkResourceSample("a", 1, 800, 1000, null, null, scope = "before_execution", clientNativeHeapAllocatedBytes = 2000),
            BenchmarkResourceSample("a", 2, 900, 3000, null, null, scope = "execution", clientNativeHeapAllocatedBytes = 1000),
            BenchmarkResourceSample("a", 3, 700, 2000, null, null, scope = "after_cleanup")
        )
        val summary = benchmarkPerformanceSummary(original.copy(resources = resources))
        assertEquals(3000L, summary.peakObservedClientJavaHeapBytes)
        assertEquals(2000L, summary.peakObservedClientNativeHeapAllocatedBytes)
        assertEquals(3, summary.clientHeapObservationCount)
        assertEquals(2, summary.clientNativeHeapObservationCount)
        val legacy = benchmarkPerformanceSummary(original.copy(resources = resources.map { it.copy(clientNativeHeapAllocatedBytes = null) }))
        assertNull(legacy.peakObservedClientNativeHeapAllocatedBytes)
        assertEquals(0, legacy.clientNativeHeapObservationCount)
        assertNull(benchmarkPerformanceSummary(original).peakObservedClientJavaHeapBytes)
    }

    @Test fun resourceCleanupDeltasPreferMonotonicEvidenceAndRejectInvalidPss() {
        val before = BenchmarkResourceSample(
            "case",
            1000,
            800,
            1000,
            null,
            null,
            scope = "before_execution",
            elapsedRealtimeMs = 10
        )
        val after = before.copy(recordedAt = 900, processPssKb = 700, scope = "after_cleanup", elapsedRealtimeMs = 20)
        fun changes(vararg samples: BenchmarkResourceSample) =
            benchmarkObservedConditions(run("clock").copy(resources = samples.toList())).cleanupPssChangesKb

        assertEquals(listOf(-100L), changes(before, after))
        assertTrue(changes(before, after.copy(recordedAt = 1100, elapsedRealtimeMs = 5)).isEmpty())
        assertTrue(changes(before, after.copy(elapsedRealtimeMs = null)).isEmpty())
        assertTrue(changes(before, after.copy(processPssKb = -1)).isEmpty())
        assertTrue(changes(before, before, after).isEmpty())
        assertEquals(
            listOf(-100L),
            changes(before.copy(elapsedRealtimeMs = null), after.copy(recordedAt = 1100, elapsedRealtimeMs = null))
        )
        val invalid = before.copy(processPssKb = -1, workerPssBytes = -1)
        val recorder = BenchmarkResourceRecorder { scope -> invalid.copy(scope = scope) }
        recorder.observe("execution")
        assertNull(recorder.peakClientPssKb)
        assertNull(recorder.peakExecutionClientPssKb)
        assertNull(recorder.peakExecutionWorkerPssBytes)
        assertNull(benchmarkObservedConditions(run("invalid").copy(resources = listOf(invalid))).peakPssKb)
        assertEquals(listOf(invalid.copy(scope = "execution")), recorder.snapshots())
    }

    @Test fun cleanupMemoryTrendRequiresIndependentOrderedResourceObservations() {
        val original = run("cleanup", repeats = 4)
        val resources = original.samples.mapIndexed { index, sample ->
            BenchmarkResourceSample(
                sample.testId,
                1000L - index,
                800,
                1000,
                null,
                null,
                workerPssBytes = (100L + 20L * index) * 1024 * 1024,
                scope = "after_cleanup",
                elapsedRealtimeMs = 10L + index
            )
        }
        fun trend(samples: List<BenchmarkSample>, rows: List<BenchmarkResourceSample>) =
            benchmarkCleanupMemoryTrend(original.copy(samples = samples, resources = rows)).single()

        val valid = trend(original.samples, resources)
        assertEquals("SUSTAINED_GROWTH_OBSERVED", valid.status)
        assertEquals(4, valid.observations)
        assertEquals(60L * 1024 * 1024, valid.growthBytes)

        val duplicate = trend(original.samples + original.samples.first(), resources)
        assertEquals("INSUFFICIENT_REPEATS", duplicate.status)
        assertEquals(3, duplicate.observations)
        val repeatedRow = trend(original.samples, resources + resources.first())
        assertEquals(3, repeatedRow.observations)
        val negative = trend(
            original.samples,
            resources.mapIndexed { index, row ->
                if (index == 0) row.copy(workerPssBytes = -1) else row
            }
        )
        assertEquals(3, negative.observations)

        val aliases = original.samples.mapIndexed { index, sample ->
            if (index < 2) sample.copy(logicalRequestId = "shared") else sample
        }
        assertEquals(2, trend(aliases, resources).observations)
        val mixedClock = resources.mapIndexed { index, row ->
            if (index == 0) row.copy(elapsedRealtimeMs = null) else row
        }
        val reversedClock = resources.mapIndexed { index, row ->
            if (index == 3) row.copy(elapsedRealtimeMs = 10) else row
        }
        for (invalid in listOf(mixedClock, reversedClock)) {
            val result = trend(original.samples, invalid)
            assertEquals("UNKNOWN", result.status)
            assertNull(result.growthBytes)
        }
        assertEquals(
            "SUSTAINED_GROWTH_OBSERVED",
            trend(original.samples, resources.map { it.copy(recordedAt = 1000 + requireNotNull(it.elapsedRealtimeMs), elapsedRealtimeMs = null) }).status
        )
        assertEquals(
            "UNKNOWN",
            trend(original.samples, resources.map { it.copy(elapsedRealtimeMs = null) }).status
        )
    }

    @Test fun uppercaseGpuAndRegistryAliasesCannotBypassOffloadProof() {
        val gpu = run("gpu", "GPU")
        val zero = sample(0, "GPU", 0)
        assertEquals("NOT_PROVEN", benchmarkAcceleratorEvidence(gpu, zero).status)
        assertEquals("NOT_PROVEN", benchmarkAcceleratorEvidence(gpu, zero.copy(runtimeExecutions = zero.runtimeExecutions.map { it.copy(engineLoad = it.engineLoad!!.copy(actualBackend = "Vulkan0")) })).status)
        val positive = benchmarkAcceleratorEvidence(gpu, sample(0, "Vulkan0", 8))
        assertEquals("EXECUTION_PROVEN", positive.status)
        assertEquals("NOT_QUALIFIED", positive.qualificationStatus)
        assertEquals("Vulkan0", positive.actualBackend)
        assertEquals("NOT_PROVEN", benchmarkAcceleratorEvidence(gpu, sample(0, "mystery-device", 8)).status)
    }

    @Test fun rawTimingSurvivesQualityFailureWithoutJoiningQualifiedComparison() {
        val original = run("failed")
        val failed = original.copy(samples = original.samples.map { it.copy(outcome = BenchmarkOutcome.FAILED, failureCategory = "MODEL_QUALITY") })
        val summary = benchmarkPerformanceSummary(failed).metrics.single()
        assertEquals(3, summary.raw.count)
        assertEquals(100.0, summary.raw.median!!, .01)
        assertEquals(0, summary.qualified.count)
        assertEquals(3, summary.exclusions.getValue("TASK_OR_EXECUTION_NOT_PASSED"))
        assertNull(benchmarkComparisonMatrix(listOf(failed)).single().cells.first { it.backend == "cpu" }.dimensionScore)
    }

    @Test fun mediansP95AndHistoryUseRepeatedExactCohortsAndKeepUnknownSettingsOut() {
        val old = run("old", first = 100, at = 1)
        val current = run("new", first = 80, at = 2)
        val summary = benchmarkPerformanceSummary(current, listOf(old)).metrics.single()
        assertEquals(3, summary.repeatCount)
        assertEquals(3, summary.qualified.count)
        assertEquals(80.0, summary.qualified.p95!!, .01)
        assertEquals("old", summary.previousRunId)
        assertEquals(-20.0, summary.changePercent!!, .01)
        val one = benchmarkPerformanceSummary(current.copy(samples = current.samples.take(1)), listOf(old)).metrics.single()
        assertNull(one.qualified.p95)
        assertNull(one.changePercent)
        val changed = current.copy(measurementVersion = 3)
        assertNull(benchmarkPerformanceSummary(changed, listOf(old)).metrics.single().previousRunId)
        val unknown = current.copy(samples = current.samples.map { sample -> sample.copy(runtimeExecutions = sample.runtimeExecutions.map { it.copy(configuration = it.configuration!!.copy(nativeAcknowledgedFields = emptySet())) }) })
        assertEquals(0, benchmarkPerformanceSummary(unknown).metrics.single().qualified.count)
        assertNotNull(benchmarkPerformanceSummary(unknown).metrics.single().raw.median)
    }

    @Test fun duplicateTrialIdentitiesStayRawButCannotQualifyRepeatedPerformance() {
        val original = run("cpu")
        val first = original.samples[0]
        val second = original.samples[1]
        val last = original.samples[2]
        val prior = run("prior", at = 0)
        val gpu = run("gpu", "GPU", first = 50)

        fun verify(duplicate: BenchmarkSample, reason: String) {
            val candidate = original.copy(samples = listOf(first, duplicate, last))
            val metric = benchmarkPerformanceSummary(candidate, listOf(prior)).metrics.single()
            assertEquals(3, metric.raw.count)
            assertEquals(3, metric.rawObservations.size)
            assertEquals(1, metric.qualified.count)
            assertEquals(2, metric.exclusions[reason])
            assertNull(metric.qualified.p95)
            assertNull(metric.changePercent)
            val row = benchmarkComparisonMatrix(listOf(candidate, gpu)).single()
            assertEquals(1, row.cells.first { it.backend == "cpu" }.qualifiedTrialCount)
            assertTrue(row.cells.all { it.dimensionScore == null })
        }

        verify(first, "DUPLICATE_BENCHMARK_ATTEMPT")
        verify(second.copy(attemptId = first.attemptId), "DUPLICATE_BENCHMARK_ATTEMPT")
        verify(second.copy(repeatIndex = first.repeatIndex), "DUPLICATE_PLANNED_REPEAT")
        verify(
            second.copy(runtimeExecutions = second.runtimeExecutions.map { it.copy(runtimeRequestId = first.runtimeExecutions.single().runtimeRequestId) }),
            "DUPLICATE_NATIVE_REQUEST"
        )

        val physical = "physical-shared"
        val candidate = original.copy(
            samples = listOf(first, second, last).mapIndexed { index, sample ->
                if (index == 2) sample else sample.copy(runtimeExecutions = sample.runtimeExecutions.map { it.copy(physicalAttemptId = physical) })
            }
        )
        val metric = benchmarkPerformanceSummary(candidate).metrics.single()
        assertEquals(3, metric.raw.count)
        assertEquals(1, metric.qualified.count)
        assertEquals(2, metric.exclusions["DUPLICATE_PHYSICAL_ATTEMPT"])
        assertEquals(3, benchmarkPerformanceSummary(original).metrics.single().qualified.count)
    }

    @Test fun logicalAndPhysicalAliasesAndWarmupCannotQualifyPerformanceRepeats() {
        val original = run("aliases")
        val first = original.samples[0]
        val second = original.samples[1]
        val last = original.samples[2]

        fun metric(vararg samples: BenchmarkSample) =
            benchmarkPerformanceSummary(original.copy(samples = samples.toList())).metrics.single()

        val logical = metric(
            first.copy(logicalRequestId = "shared-logical"),
            second.copy(logicalRequestId = "shared-logical"),
            last
        )
        assertEquals(3, logical.raw.count)
        assertEquals(1, logical.qualified.count)
        assertEquals(2, logical.exclusions["DUPLICATE_LOGICAL_REQUEST"])
        val physical = metric(
            first.copy(physicalRequestIds = listOf("shared-physical")),
            second.copy(runtimeExecutions = second.runtimeExecutions.map { it.copy(physicalAttemptId = "shared-physical") }),
            last
        )
        assertEquals(1, physical.qualified.count)
        assertEquals(2, physical.exclusions["DUPLICATE_PHYSICAL_ATTEMPT"])
        val warmup = metric(first.copy(warmup = true), second, last)
        assertEquals(3, warmup.raw.count)
        assertEquals(2, warmup.qualified.count)
        assertEquals(1, warmup.exclusions["WARMUP_NOT_SCORED"])
        assertNull(warmup.qualified.p95)
        val disposition = metric(first.copy(dispositionOnly = true), second, last)
        assertEquals(2, disposition.qualified.count)
        assertEquals(1, disposition.exclusions["DISPOSITION_ONLY_NOT_EXECUTED"])
        assertEquals(3, metric(first, second, last).qualified.count)
    }

    @Test fun matrixNeedsThreeTrialsAndTwoCompatibleBackendsAndNeverInfersModelFamily() {
        val cpu = run("cpu", "CPU", first = 100)
        val gpu = run("gpu", "GPU", first = 50)
        val row = benchmarkComparisonMatrix(listOf(cpu, gpu)).single()
        assertEquals("artifact", row.artifactDigest)
        assertNull(row.modelFamily)
        assertNull(row.quantization)
        assertEquals(3, row.cells.first { it.backend == "cpu" }.qualifiedTrialCount)
        assertEquals(1, row.cells.first { it.backend == "cpu" }.qualified.count)
        assertEquals(50.0, row.cells.first { it.backend == "cpu" }.dimensionScore!!, .01)
        assertEquals(100.0, row.cells.first { it.backend == "gpu" }.dimensionScore!!, .01)
        assertEquals(BenchmarkComparisonStatus.UNMEASURED, row.cells.first { it.backend == "npu" }.status)
        val single = benchmarkComparisonMatrix(listOf(cpu.copy(samples = cpu.samples.take(1)), gpu)).single()
        assertTrue(single.cells.all { it.dimensionScore == null })
        val otherPolicy = gpu.copy(executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1)
        assertEquals(2, benchmarkComparisonMatrix(listOf(cpu, otherPolicy)).size)
    }

    @Test fun matrixDoesNotCountRepeatedOrConflictingSnapshotsAsIndependentRuns() {
        val cpu = run("cpu", "CPU", first = 100)
        val gpu = run("gpu", "GPU", first = 50)
        val original = benchmarkComparisonMatrix(listOf(cpu, gpu)).single()
        val duplicated = benchmarkComparisonMatrix(listOf(cpu, gpu, cpu, gpu, cpu)).single()
        assertEquals(original, duplicated)

        val conflicting = cpu.copy(samples = cpu.samples.map { it.copy(firstTextMs = 1L) })
        for (history in listOf(listOf(cpu, gpu, conflicting), listOf(conflicting, gpu, cpu))) {
            val row = benchmarkComparisonMatrix(history).single()
            val cell = row.cells.first { it.backend == "cpu" }
            assertEquals(listOf("cpu"), cell.sourceRunIds)
            assertEquals(0, cell.raw.count)
            assertEquals(0, cell.qualified.count)
            assertEquals(0, cell.qualifiedTrialCount)
            assertFalse(cell.comparable)
            assertTrue("CONFLICTING_LOGICAL_RUN_SNAPSHOTS" in cell.reasons)
            assertTrue(row.cells.all { it.dimensionScore == null })
            assertEquals(3, row.cells.first { it.backend == "gpu" }.qualifiedTrialCount)
        }
        val missing = benchmarkComparisonMatrix(listOf(cpu.copy(id = ""), gpu)).single()
        assertFalse(missing.cells.first { it.backend == "cpu" }.comparable)
        assertTrue("MISSING_LOGICAL_RUN_ID" in missing.cells.first { it.backend == "cpu" }.reasons)
        assertTrue(missing.cells.all { it.dimensionScore == null })
        assertEquals(3, benchmarkPerformanceSummary(cpu).metrics.single().raw.count)
        assertEquals(3, benchmarkPerformanceSummary(conflicting).metrics.single().raw.count)
    }

    @Test fun changedRenderedSystemPromptAndUnknownCacheCannotJoinComparisonHistory() {
        val original = run("old", at = 1)
        val changedSystem = run("changed-system", at = 2).let { run ->
            run.copy(samples = run.samples.map { sample -> sample.copy(runtimeExecutions = sample.runtimeExecutions.map { execution -> execution.copy(configuration = execution.configuration!!.copy(renderedPromptDigest = "different-rendered-system-prompt")) }) })
        }
        assertNull(benchmarkPerformanceSummary(changedSystem, listOf(original)).metrics.single().previousRunId)
        assertEquals(2, benchmarkComparisonMatrix(listOf(original, changedSystem)).size)
        for (unknown in listOf(
            original.copy(samples = original.samples.map { it.copy(cacheRegime = "unknown") }),
            original.copy(samples = original.samples.map { sample -> sample.copy(runtimeExecutions = sample.runtimeExecutions.map { execution -> execution.copy(configuration = execution.configuration!!.copy(renderedPromptDigest = null)) }) })
        )) {
            val summary = benchmarkPerformanceSummary(unknown).metrics.single()
            assertEquals(3, summary.raw.count)
            assertEquals(0, summary.qualified.count)
            assertEquals(3, summary.exclusions["COMPARISON_IDENTITY_OR_EFFECTIVE_SETTINGS_UNKNOWN"])
        }
    }

    @Test fun nativePerformanceCacheCohortRequiresCompleteConsistentGenerationEvidence() {
        val original = run("cache")
        val baseline = benchmarkPerformanceSummary(original).metrics.single()
        assertEquals(3, baseline.qualified.count)
        fun withReuse(count: Long?, label: String = "observed_uncached") = original.copy(
            samples = original.samples.map { sample ->
                sample.copy(
                    cacheRegime = label,
                    runtimeExecutions = sample.runtimeExecutions.map { execution ->
                        execution.copy(configuration = execution.configuration!!.copy(reusedPromptTokens = count))
                    }
                )
            }
        )
        val cached = benchmarkPerformanceSummary(withReuse(12, "observed_cached_prefix")).metrics.single()
        assertEquals(3, cached.qualified.count)
        assertTrue(cached.comparisonContextId != baseline.comparisonContextId)
        val incomplete = original.copy(
            samples = original.samples.map { sample ->
                val additional = sample.runtimeExecutions.single().copy(runtimeRequestId = "other-${sample.testId}", configuration = null)
                sample.copy(runtimeExecutions = sample.runtimeExecutions + additional)
            }
        )
        for (invalid in listOf(withReuse(null), withReuse(-1), withReuse(12), withReuse(0, "observed_cached_prefix"), incomplete)) {
            val metric = benchmarkPerformanceSummary(invalid).metrics.single()
            assertEquals(3, metric.raw.count)
            assertEquals(0, metric.qualified.count)
            assertEquals(3, metric.exclusions["COMPARISON_IDENTITY_OR_EFFECTIVE_SETTINGS_UNKNOWN"])
            assertNull(metric.qualified.p95)
        }
        assertEquals(3, benchmarkPerformanceSummary(original).metrics.single().qualified.count)
    }

    @Test fun sdkReportedRatesRemainRawWithoutInventingDurationsOrProcessedCounts() {
        val metric = NativeInferenceMetrics(100, 20, 72.0, 36.0)
        val sample = sample(0).copy(localSegments = listOf(LocalInferenceMetrics(native = metric)))
        val prefill = benchmarkPerformanceObservation(sample, BenchmarkPerformanceDimension.PREFILL)
        val decode = benchmarkPerformanceObservation(sample, BenchmarkPerformanceDimension.DECODE)
        assertEquals(72.0, prefill.value!!, .01)
        assertEquals(36.0, decode.value!!, .01)
        assertEquals("native_reported_rate", prefill.source)
        assertTrue(prefill.scope.contains("processed_input_basis_unreported"))
        assertNull(sample.localSegments.single().native!!.prefillDurationMs)
        assertNull(sample.localSegments.single().native!!.processedPromptTokens)
        val multiple = sample.copy(localSegments = sample.localSegments + LocalInferenceMetrics(native = metric.copy(decodeTokensPerSecond = 48.0)))
        assertNull(benchmarkPerformanceObservation(multiple, BenchmarkPerformanceDimension.DECODE).value)
        val retained = benchmarkMetricResults(listOf(run("sdk").copy(samples = listOf(sample))))
        assertEquals(36.0, retained.single { it.id == "raw_reported_native_decode_rate" }.value!!, .01)
    }

    @Test fun remoteRunsCannotClaimOnDeviceNativeMetricsAndUnknownLocalRemainsDistinct() {
        val native = NativeInferenceMetrics(100, 20, 72.0, 36.0, decodeDurationMs = 50)
        val speed = sample(0).copy(category = "speed", localSegments = listOf(LocalInferenceMetrics(native = native)), providerDecodeTokensPerSecond = 25.0)
        val local = run("local").copy(samples = listOf(speed))
        val remote = local.copy(id = "remote", local = false, provider = "OPENROUTER")
        val ids = setOf("raw_native_decode_rate", "raw_reported_native_prefill_rate", "raw_reported_native_decode_rate")
        fun metrics(run: BenchmarkRun) = benchmarkMetricResults(listOf(run)).associateBy { it.id }
        val remoteMetrics = metrics(remote)
        for (id in ids) {
            val metric = requireNotNull(remoteMetrics[id])
            assertEquals(false, metric.applicable)
            assertNull(metric.value)
            assertEquals(0, metric.denominator)
            assertEquals(0, metric.runCount)
            assertEquals(1, metric.exclusions["REMOTE_DEVICE_NATIVE_NOT_APPLICABLE"])
        }
        assertEquals(25.0, requireNotNull(remoteMetrics["raw_reported_provider_decode_rate"]?.value), .01)
        assertEquals(native, remote.samples.single().localSegments.single().native)
        val localMetrics = metrics(local)
        assertEquals(true, localMetrics["raw_native_decode_rate"]?.applicable)
        assertEquals(400.0, requireNotNull(localMetrics["raw_native_decode_rate"]?.value), .01)
        assertEquals(36.0, requireNotNull(localMetrics["raw_reported_native_decode_rate"]?.value), .01)
        val unknown = metrics(local.copy(samples = listOf(speed.copy(localSegments = emptyList()))))
        assertEquals(true, unknown["raw_native_decode_rate"]?.applicable)
        assertNull(unknown["raw_native_decode_rate"]?.value)
        val huge = LocalInferenceMetrics(native = native.copy(decodeDurationMs = Long.MAX_VALUE))
        val overflow = metrics(local.copy(samples = listOf(speed.copy(localSegments = listOf(huge, huge)))))
        assertNull(overflow["raw_native_decode_rate"]?.value)
        assertEquals(1, overflow["raw_native_decode_rate"]?.exclusions?.get("NATIVE_ACCUMULATION_OVERFLOW"))
    }

    @Test fun contradictoryNativeDurationsAndOverflowCannotEstablishMeasuredThroughput() {
        val metric = NativeInferenceMetrics(
            100,
            20,
            72.0,
            36.0,
            processedPromptTokens = 100,
            prefillDurationMs = 100,
            decodeDurationMs = 50
        )
        fun observation(dimension: BenchmarkPerformanceDimension, vararg metrics: NativeInferenceMetrics) =
            benchmarkPerformanceObservation(
                sample(0).copy(localSegments = metrics.map { LocalInferenceMetrics(native = it) }),
                dimension
            )

        val decode = BenchmarkPerformanceDimension.DECODE
        val prefill = BenchmarkPerformanceDimension.PREFILL
        assertEquals(400.0, observation(decode, metric, metric).value!!, .01)
        assertEquals(1000.0, observation(prefill, metric, metric).value!!, .01)
        assertNull(observation(decode, metric.copy(decodeDurationMs = -1)).value)
        assertNull(observation(prefill, metric.copy(prefillDurationMs = 0)).value)
        assertNull(observation(prefill, metric.copy(processedPromptTokens = -1)).value)
        val extreme = metric.copy(decodeDurationMs = Long.MAX_VALUE, prefillDurationMs = Long.MAX_VALUE)
        assertNull(observation(decode, extreme, extreme, extreme).value)
        assertNull(observation(prefill, extreme, extreme, extreme).value)
        assertEquals("unknown", observation(decode, extreme, extreme, extreme).source)
    }

    @Test fun retainedNativeFailureOrUnfinishedReadinessKeepsNewRunsProvisional() {
        val original = run("ready")
        for (readiness in listOf(null, original.readiness!!.copy(finishedAt = null), requireNotNull(original.readiness).copy(nativePrimaryFailureRetained = true))) {
            val summary = benchmarkPerformanceSummary(original.copy(readiness = readiness)).metrics.single()
            assertEquals(3, summary.raw.count)
            assertEquals(0, summary.qualified.count)
            assertTrue(summary.exclusions.keys.any { it.contains("READINESS") || it == "PRIMARY_STRUCTURED_FAILURE_RETAINED" })
        }
        assertFalse(benchmarkPerformanceAnswerValid(BenchmarkPerformanceSuite.cases().first { it.performanceTrial?.dimension == BenchmarkPerformanceDimension.DECODE }, "1 2 9 4"))
    }
}
