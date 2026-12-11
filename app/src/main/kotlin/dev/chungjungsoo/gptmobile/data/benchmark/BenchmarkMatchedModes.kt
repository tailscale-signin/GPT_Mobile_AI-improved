package dev.chungjungsoo.gptmobile.data.benchmark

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
    val allInRequests: Int
)

internal fun benchmarkModeTrial(run: BenchmarkRun, effort: BenchmarkTaskEfficiency): BenchmarkModeTrial? {
    val mode = run.executionPolicy ?: return null
    if (run.mode != BenchmarkMode.STANDARD ||
        run.suiteVersion != 17 ||
        mode == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 ||
        run.matchedProfileKey.isNullOrBlank() ||
        run.fixtureManifestHash.isNullOrBlank() ||
        run.fixtureRotationSeed == null
    ) {
        return null
    }
    val population = benchmarkHash(
        listOf(
            run.profileUid, run.matchedProfileKey, run.fixtureManifestHash, run.fixtureRotationSeed,
            run.installedApkSetSha256, run.appCommit, run.measurementVersion, run.scoringVersion, run.fixtureExecutionPolicy,
            run.outputBudgetPolicy, run.device, run.thermalBefore, run.powerPolicy, run.networkPolicy, run.loadRegime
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
    return BenchmarkModeTrial(run.id, population, mode, conditions, owners, effort.allInElapsedMs?.takeIf { it > 0 }, if (run.local) nativeOwners.size else effort.allInPhysicalRequests)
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
    val duplicateRuns = trials.groupingBy { it.runId }.eachCount().filterValues { it > 1 }.keys
    val owners = mutableSetOf<Pair<String, String>>()
    val shared = mutableSetOf<Pair<String, String>>()
    for (trial in trials) for (identity in trial.physicalOwners) if (!owners.add(identity)) shared.add(identity)
    for ((key, variants) in trials.groupBy { it.population }) {
        if (variants.map { it.mode }.distinct().size != 2) continue
        val eligible = variants.filter {
            it.runId !in duplicateRuns &&
                it.physicalOwners.isNotEmpty() &&
                it.physicalOwners.none(shared::contains) &&
                it.observedConditions != null &&
                it.allInMs != null &&
                it.allInRequests > 0
        }
        add(
            buildJsonObject {
                put("matchedFixtureGroup", key)
                put("enrolledRuns", JsonArray(variants.map { JsonPrimitive(it.runId) }))
                put("measurement", "all-in elapsed milliseconds across independent completed runs")
                put("eligibleRuns", eligible.size)
                put("minimumRepeatsPerMode", 3)
                put("excludedRuns", JsonArray(variants.filterNot { it in eligible }.map { JsonPrimitive(it.runId) }))
                put(
                    "strata",
                    buildJsonArray {
                        for ((conditions, same) in eligible.groupBy { it.observedConditions }) {
                            val modes = same.groupBy { it.mode }
                            if (modes.size != 2) continue
                            add(
                                buildJsonObject {
                                    put("observedConditions", conditions)
                                    for ((mode, observations) in modes) {
                                        val times = benchmarkDistribution(observations.mapNotNull { it.allInMs?.toDouble() })
                                        put(
                                            mode.name,
                                            buildJsonObject {
                                                put("runIds", JsonArray(observations.map { JsonPrimitive(it.runId) }))
                                                put("count", times.count)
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
