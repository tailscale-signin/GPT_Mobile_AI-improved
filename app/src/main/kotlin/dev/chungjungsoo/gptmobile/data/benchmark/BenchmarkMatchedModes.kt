package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Small projections retain receipt ownership without holding raw exports in memory. */
internal data class BenchmarkModeTrial(
    val runId: String,
    val population: String,
    val mode: BenchmarkExecutionPolicy,
    val observedConditions: String?,
    val physicalOwners: Set<Pair<String, String>>,
    val allInMs: Long?,
    val allInRequests: Int,
    val factor: String = "execution_policy",
    val variant: String = mode.name,
    val strictPassed: Int = 0,
    val strictTotal: Int = 0,
    val enrollmentIssues: Set<String> = emptySet()
)

internal fun benchmarkModeTrial(run: BenchmarkRun, effort: BenchmarkTaskEfficiency): BenchmarkModeTrial? =
    if (run.executionPolicy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 || run.effortTrial != null) null else benchmarkExecutionTrial(run, effort)

/** Shared receipt admission; the caller decides whether execution policy itself is the experimental factor. */
private fun benchmarkExecutionTrial(run: BenchmarkRun, effort: BenchmarkTaskEfficiency): BenchmarkModeTrial? {
    val mode = run.executionPolicy ?: return null
    if (run.mode != BenchmarkMode.STANDARD ||
        run.suiteVersion !in 17..BenchmarkSuiteRegistry.VERSION ||
        run.matchedProfileKey.isNullOrBlank() ||
        run.fixtureManifestHash.isNullOrBlank() ||
        run.fixtureRotationSeed == null
    ) {
        return null
    }
    val manifest = run.caseManifest.orEmpty()
    val manifestIds = manifest.map { it.id }
    val sampleIds = run.samples.map { it.testId }
    // The legacy manifest hash binds prompt and expected text, but not the
    // complete fixture contract. Keep the full retained case definition in
    // the comparison population, without changing the historical run hash.
    val fullManifestDigest = benchmarkHash(Json.encodeToString(manifest))
    val population = benchmarkHash(
        listOf(
            run.profileUid, run.matchedProfileKey, run.fixtureManifestHash, run.fixtureRotationSeed,
            run.installedApkSetSha256, run.appCommit, run.suiteVersion, run.fixtureSetVersion, run.measurementVersion, run.scoringVersion, run.fixtureExecutionPolicy,
            fullManifestDigest, run.fixtureContextTokens,
            run.outputBudgetPolicy, run.device, run.deviceBuild, run.thermalBefore, run.powerPolicy, run.networkPolicy, run.loadRegime
        ).joinToString("\u0000")
    )
    val generation = run.samples + run.readiness?.probes.orEmpty().mapNotNull { it.sample }
    val owners = generation.flatMap { it.readinessPhysicalIdentities() }.toMutableSet()
    val nativeOwners = generation.flatMap { it.runtimeExecutions }.filter { it.knownDispatched }
        .mapNotNull { it.physicalAttemptId?.takeIf(String::isNotBlank) }.distinct()
    nativeOwners.forEach { owners.add("request" to it) }
    val binding = benchmarkComparisonBinding(run)
    val measured = generation.isNotEmpty() &&
        generation.all {
            it.knownExecuted() &&
                it.terminalReceived == true &&
                !it.dispositionOnly &&
                (
                    it.physicalRequestIds.any(String::isNotBlank) ||
                        run.local &&
                        it.runtimeExecutions.any { e -> e.knownDispatched && !e.physicalAttemptId.isNullOrBlank() && e.nativeReturned == true }
                    )
        } &&
        run.samples.filter { it.category == "speed" && !it.warmup }.let { it.isNotEmpty() && it.all { s -> s.timingEligible == true } }
    val conditions = if (measured && run.local) {
        nativeModeConditions(run, generation)
    } else if (measured &&
        !run.local &&
        binding.observedModels.size == 1 &&
        binding.samplesWithoutObservedModel == 0 &&
        binding.observedRoutes.size == 1 &&
        binding.samplesWithoutObservedRoute == 0 &&
        binding.sampleCacheCounts.keys.all { it in setOf("cached", "uncached") } &&
        binding.sampleCacheCounts.isNotEmpty()
    ) {
        benchmarkHash(listOf(binding.observedModels.single(), binding.observedRoutes.single(), binding.sampleCacheDigest).joinToString("\u0000"))
    } else {
        null
    }
    val scored = run.samples.filterNot { it.warmup || it.dispositionOnly || it.isRunPreparationSample() }
    val issues = buildSet {
        if (!run.finished || run.canceled || run.stoppedReason != null || run.resumedFromCheckpoint) add("RUN_NOT_COMPLETE")
        if (run.targetedRetestOfRunId != null || run.setupMode != BenchmarkSetupMode.FULL_QUALIFICATION || run.readiness?.reuse != null) add("FULL_QUALIFICATION_REQUIRED")
        if (!run.appCommit.matches(Regex("[a-f0-9]{40}")) || run.installedApkSetSha256?.matches(Regex("[a-f0-9]{64}")) != true) add("SOURCE_OR_INSTALLED_ARTIFACT_UNKNOWN")
        if (manifest.isEmpty() || manifestIds.toSet() != sampleIds.toSet()) add("COMPLETE_MANIFEST_REQUIRED")
        if (manifestIds.any(String::isBlank) ||
            sampleIds.any(String::isBlank) ||
            manifestIds.distinct().size != manifestIds.size ||
            sampleIds.distinct().size != sampleIds.size ||
            sampleIds.any { it !in manifestIds }
        ) {
            add("AMBIGUOUS_FIXTURE_OR_SAMPLE_IDENTITY")
        }
        if (manifest.isNotEmpty() && run.fixtureManifestHash != benchmarkHash(manifest.joinToString("\n") { it.id + it.prompt + it.expected })) {
            add("FIXTURE_MANIFEST_HASH_MISMATCH")
        }
        if (!run.local && (binding.observedRoutes.isEmpty() || binding.samplesWithoutObservedRoute > 0)) add("SERVING_PROVIDER_NOT_OBSERVED_FOR_EVERY_RESPONSE")
        if (!run.local && binding.observedRoutes.size > 1) add("MIXED_OBSERVED_SERVING_PROVIDERS")
        if (!run.local && (binding.observedModels.isEmpty() || binding.samplesWithoutObservedModel > 0)) add("SERVED_MODEL_NOT_OBSERVED")
        if (!run.local && binding.sampleCacheCounts.keys.any { it !in setOf("cached", "uncached") }) add("PROMPT_CACHE_STATE_NOT_OBSERVED")
    }
    return BenchmarkModeTrial(
        run.id, population, mode, conditions, owners, effort.allInElapsedMs?.takeIf { it > 0 }, if (run.local) nativeOwners.size else effort.allInPhysicalRequests,
        strictPassed = scored.count { it.outcome == BenchmarkOutcome.PASSED }, strictTotal = scored.size, enrollmentIssues = issues
    )
}

/** The saved setting is the experimental factor; a provider's effective hidden mode remains unverified. */
internal fun benchmarkReasoningTrial(run: BenchmarkRun, effort: BenchmarkTaskEfficiency): BenchmarkModeTrial? {
    val key = run.reasoningComparisonKey?.takeIf(String::isNotBlank) ?: return null
    val setting = run.savedReasoningSetting ?: return null
    if (run.local || run.effortTrial != null) return null
    val trial = benchmarkExecutionTrial(run.copy(matchedProfileKey = key), effort) ?: return null
    val scored = run.samples.filterNot { it.warmup || it.dispositionOnly }
    val controlsObserved = scored.isNotEmpty() &&
        scored.all { sample ->
            val request = sample.settingsReceipt
            val controls = sample.rounds.flatMap { it.reasoningControls }
            request != null &&
                request.profile.reasoning == setting &&
                controls.isNotEmpty() &&
                sample.rounds.all { it.reasoningControls.isNotEmpty() && !it.reasoningControlsTruncated } &&
                controls.all { control ->
                    control.configuredProfileReasoning == request.requested.reasoning &&
                        control.decision != null &&
                        if (request.requested.reasoning) !control.disableRequested && !control.transmitsDisable && control.serializedControls.isNotEmpty() else control.disableRequested && control.transmitsDisable
                }
        }
    val shapes = scored.map(::benchmarkReasoningRequestShape)
    val shapeDigest = shapes.takeIf { it.isNotEmpty() && it.none { shape -> shape == null } }?.let { benchmarkHash(it.sortedBy { shape -> shape }.joinToString("\u0000")) }
    return trial.copy(
        population = benchmarkHash("saved_reasoning_setting\u0000${trial.population}\u0000${run.executionPolicy}"),
        factor = "saved_reasoning_setting",
        variant = if (setting) "SAVED_ENABLED" else "SAVED_OFF",
        observedConditions = trial.observedConditions?.takeIf { shapeDigest != null }?.let { benchmarkHash("$it\u0000$shapeDigest") },
        enrollmentIssues = trial.enrollmentIssues + buildSet {
            if (!controlsObserved) add("RESOLVED_REASONING_CONTROL_NOT_OBSERVED")
            if (shapeDigest == null) add("INITIAL_WIRE_OUTPUT_AND_TOOL_SCHEMA_UNKNOWN")
        }
    )
}

/** Compare the initial admitted workload, keeping subsequent model-chosen tool rounds as outcomes. */
internal fun benchmarkReasoningRequestShape(sample: BenchmarkSample): String? {
    val first = sample.rounds.firstOrNull() ?: return null
    val output = first.requestSettings.mapNotNull { it.fields["serializedOutputTokens"]?.toIntOrNull()?.takeIf { count -> count > 0 } }.distinct().singleOrNull() ?: return null
    val mode = first.requestSettings.mapNotNull { it.toolExecutionMode?.name }.distinct().singleOrNull() ?: return null
    val decision = first.reasoningControls.mapNotNull { it.decision }.distinct().singleOrNull() ?: return null
    if (decision.endpointDigest == null || decision.configuredModel == null || decision.toolsAdvertised && decision.toolSchemaDigest == null) return null
    return benchmarkHash(listOf(sample.testId, output, mode, decision.endpointDigest, decision.configuredModel, decision.serializedRoutingDigest, decision.toolsAdvertised, decision.toolSchemaDigest, decision.structuredOutputDigest).joinToString("\u0000"))
}

/** Require one acknowledged local artifact, runtime and backend across the observed work. */
private fun nativeModeConditions(run: BenchmarkRun, samples: List<BenchmarkSample>): String? {
    val identities = samples.flatMap { sample ->
        val receipts = sample.runtimeExecutions.filter { it.knownDispatched }
        if (receipts.isEmpty() || sample.cacheRegime !in setOf("observed_uncached", "observed_cached_prefix")) return null
        receipts.map { receipt ->
            val load = receipt.engineLoad ?: return null
            val config = receipt.configuration ?: return null
            val context = config.contextTokens ?: load.contextTokens ?: return null
            if (load.artifactDigest.isBlank() ||
                load.runtimeRevision.isBlank() ||
                receipt.nativeReturned != true ||
                receipt.physicalAttemptId.isNullOrBlank() ||
                "effectiveOutputTokens" !in config.nativeAcknowledgedFields
            ) {
                return null
            }
            val backend = benchmarkBackendKind(load.actualBackend) ?: return null
            listOf(load.artifactDigest, load.runtimeRevision, backend, context, config.templateIdentity ?: load.templateIdentity ?: return null)
        }
    }.distinct().singleOrNull() ?: return null
    val build = run.deviceBuild?.takeIf(String::isNotBlank) ?: return null
    val cache = run.samples.sortedBy { it.testId }.map { it.testId to it.cacheRegime }
    return benchmarkHash(listOf("local", identities, build, cache).joinToString("\u0000"))
}

internal fun benchmarkMatchedModes(trials: List<BenchmarkModeTrial>): JsonArray = buildJsonArray {
    val unique = trials.distinct()
    val duplicateRuns = unique.groupingBy { it.runId }.eachCount().filterValues { it > 1 }.keys
    val owners = mutableSetOf<Pair<String, String>>()
    val shared = mutableSetOf<Pair<String, String>>()
    for (trial in unique) for (identity in trial.physicalOwners) if (!owners.add(identity)) shared.add(identity)
    for ((key, variants) in unique.groupBy { it.population }) {
        if (variants.map { it.factor }.distinct().size != 1) continue
        val paired = variants.map { it.variant }.distinct().size == 2
        fun exclusions(trial: BenchmarkModeTrial): Set<String> = trial.enrollmentIssues + buildSet {
            if (trial.runId.isBlank() || trial.runId in duplicateRuns) add("CONFLICTING_OR_MISSING_RUN_IDENTITY")
            if (trial.physicalOwners.isEmpty()) add("PHYSICAL_EXECUTION_IDENTITY_MISSING")
            if (trial.physicalOwners.any(shared::contains)) add("SHARED_PHYSICAL_EXECUTION")
            if (trial.observedConditions == null) add("SERVING_CONDITIONS_OR_QUALIFIED_TIMING_UNKNOWN")
            if (trial.allInMs == null || trial.allInRequests <= 0) add("ALL_IN_MEASUREMENT_MISSING")
            if (!paired) add(if (trial.factor == "saved_reasoning_setting") "PAIRED_REASONING_SETTING_NOT_OBSERVED" else "PAIRED_EXECUTION_POLICY_NOT_OBSERVED")
        }
        val eligible = variants.filter {
            exclusions(it).isEmpty()
        }
        add(
            buildJsonObject {
                put("comparisonPolicy", "benchmark-matched-modes-v2")
                put("matchedFixtureGroup", key)
                put("declaredFactor", variants.first().factor)
                put("enrolledRuns", JsonArray(variants.map { JsonPrimitive(it.runId) }))
                put("measurement", "all-in elapsed milliseconds across independent completed runs")
                put("eligibleRuns", eligible.size)
                put("minimumRepeatsPerMode", 3)
                put("inferenceScope", "Descriptive matched fixture observations; no statistical certainty or general provider ranking. Saved enabled is not a verified effective On setting.")
                put("excludedRuns", JsonArray(variants.filterNot { it in eligible }.map { JsonPrimitive(it.runId) }))
                put("exclusionReasons", buildJsonObject { variants.filterNot { it in eligible }.forEach { put(it.runId, JsonArray(exclusions(it).sorted().map(::JsonPrimitive))) } })
                put(
                    "allEnrolledOutcomes",
                    buildJsonObject {
                        variants.groupBy { it.variant }.forEach { (variant, observations) ->
                            val independent = observations.filter {
                                it.runId.isNotBlank() &&
                                    it.runId !in duplicateRuns &&
                                    it.physicalOwners.isNotEmpty() &&
                                    it.physicalOwners.none(shared::contains) &&
                                    "AMBIGUOUS_FIXTURE_OR_SAMPLE_IDENTITY" !in it.enrollmentIssues &&
                                    "FIXTURE_MANIFEST_HASH_MISMATCH" !in it.enrollmentIssues
                            }
                            put(
                                variant,
                                buildJsonObject {
                                    put("runs", independent.size)
                                    put("strictPassed", independent.sumOf { it.strictPassed })
                                    put("strictTotal", independent.sumOf { it.strictTotal })
                                    put("strictFailed", independent.sumOf { it.strictTotal - it.strictPassed })
                                    put("excludedIdentityRunIds", JsonArray(observations.filterNot { it in independent }.map { it.runId }.distinct().map(::JsonPrimitive)))
                                }
                            )
                        }
                    }
                )
                put(
                    "strata",
                    buildJsonArray {
                        for ((conditions, same) in eligible.groupBy { it.observedConditions }) {
                            val modes = same.groupBy { it.variant }
                            if (modes.size != 2) continue
                            add(
                                buildJsonObject {
                                    put("observedConditions", conditions)
                                    for ((mode, observations) in modes) {
                                        val times = benchmarkDistribution(observations.mapNotNull { it.allInMs?.toDouble() })
                                        put(
                                            mode,
                                            buildJsonObject {
                                                put("runIds", JsonArray(observations.map { JsonPrimitive(it.runId) }))
                                                put("count", times.count)
                                                put("strictPassed", observations.sumOf { it.strictPassed })
                                                put("strictTotal", observations.sumOf { it.strictTotal })
                                                put("medianMs", times.median?.takeIf { times.count >= 3 }?.let(::JsonPrimitive) ?: JsonNull)
                                                put("p95Ms", times.p95?.takeIf { times.count >= 3 }?.let(::JsonPrimitive) ?: JsonNull)
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    }
                )
            }
        )
    }
}
