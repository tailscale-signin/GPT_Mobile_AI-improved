package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Requested routing is an identity constraint, never evidence of the serving backend. */
@Serializable
data class BenchmarkComparisonBinding(
    val sourceFingerprint: String?,
    val configuredModel: String,
    val observedModels: List<String>,
    val samplesWithoutObservedModel: Int,
    val configuredRouteDigest: String,
    val observedRoutes: List<String>,
    val samplesWithoutObservedRoute: Int,
    val observedCacheRegime: String,
    val sampleCacheCounts: Map<String, Int>,
    val sampleCacheDigest: String,
    val outputBudgetPolicy: String,
    val policy: String = "benchmark-comparison-binding-v3",
    val contractIdentity: String? = null
) {
    val identity: String get() = benchmarkHash(
        listOf(
            policy, sourceFingerprint ?: "source_unknown", configuredModel, observedModels, samplesWithoutObservedModel > 0,
            configuredRouteDigest, observedRoutes, samplesWithoutObservedRoute > 0, observedCacheRegime,
            sampleCacheDigest, outputBudgetPolicy, contractIdentity
        ).joinToString("\u0000")
    )

    /** Subject identities remain in [identity]; leaders compare the same measured workload. */
    internal val workloadIdentity: String get() = benchmarkHash(
        listOf(
            "benchmark-anchor-workload-v1", policy,
            // An unknown implementation cannot establish compatibility with another subject.
            sourceFingerprint ?: "source_unknown:$identity",
            // Preserve observed/missing/mixed identity coverage without equating serving identities.
            observedModels.size, samplesWithoutObservedModel > 0,
            observedRoutes.size, samplesWithoutObservedRoute > 0,
            observedCacheRegime, sampleCacheDigest, outputBudgetPolicy, contractIdentity
        ).joinToString("\u0000")
    )
}

/** Interim usage is not final cache evidence; resolve each observed invocation independently. */
internal fun benchmarkProviderCacheObservation(sample: BenchmarkSample): String {
    val summary = sample.reportedCachedPromptTokens
    if (summary != null && summary < 0) return "contradictory"
    val counts = mutableListOf<Int>()
    val finals = mutableMapOf<String, Int>()
    val pending = mutableSetOf<String?>()
    for (receipt in sample.rounds.flatMap { it.cacheObservations }) {
        val count = receipt.cachedPromptTokens
        val identity = receipt.invocationIdHash
        val invalidPhase = receipt.phase !in setOf("INITIAL", "INTERIM", "PARTIAL", "FINAL")
        val invalidIdentity = identity != null && (identity.isBlank() || identity != identity.trim())
        if (count < 0 || invalidPhase || invalidIdentity) return "contradictory"
        if (receipt.phase == "FINAL") {
            counts += count
            if (identity != null) {
                val previous = finals.putIfAbsent(identity, count)
                if (previous != null && previous != count) return "contradictory"
            }
        } else {
            pending += identity
        }
    }
    if (pending.any { it == null || it !in finals }) return "unknown"
    if (pending.isEmpty() && summary != null) counts += summary
    val states = counts.map { if (it > 0) "cached" else "uncached" }.toSet()
    return when (states.size) {
        0 -> "unknown"
        1 -> states.single()
        else -> "mixed"
    }
}

internal fun benchmarkSampleObservedCache(sample: BenchmarkSample): String {
    val provider = benchmarkProviderCacheObservation(sample)
    if (provider == "contradictory") return provider
    // Prefer the full native generation population over a retained aggregate label.
    return when (val native = benchmarkNativeCacheRegime(sample)) {
        "observed_cached_prefix" -> "cached"
        "observed_uncached" -> "uncached"
        "mixed_observed_reuse" -> "mixed"
        "unknown", "contradictory" -> native
        else -> provider
    }
}

/**
 * Every observed remote generation round must retain a model observation.
 * Native runs retain their existing artifact-based comparison semantics.
 */
internal fun benchmarkSampleHasCompleteModelObservation(sample: BenchmarkSample, local: Boolean): Boolean {
    if (local) return sample.rounds.any { round -> round.reportedModelIds.any { it.isNotBlank() } }
    return sample.rounds.isNotEmpty() &&
        sample.rounds.all { round ->
            round.reportedModelIds.isNotEmpty() && round.reportedModelIds.all { it.isNotBlank() }
        }
}

internal fun benchmarkComparisonBinding(run: BenchmarkRun): BenchmarkComparisonBinding {
    val samples = run.samples.filterNot { it.warmup || it.dispositionOnly }
    fun models(sample: BenchmarkSample) = sample.rounds.flatMap { it.reportedModelIds }.filter { it.isNotBlank() }.distinct()

    val serving = samples.map(::benchmarkServingRoutes)
    val cache = samples.map { it to benchmarkSampleObservedCache(it) }
    val cacheStates = cache.map { it.second }.toSet()
    return BenchmarkComparisonBinding(
        sourceFingerprint = run.appCommit.takeUnless { it.isBlank() || it in setOf("unknown", "legacy") },
        configuredModel = run.model,
        observedModels = samples.flatMap(::models).distinct().sorted(),
        samplesWithoutObservedModel = samples.count { !benchmarkSampleHasCompleteModelObservation(it, run.local) },
        configuredRouteDigest = benchmarkHash(listOf(run.provider, run.configKey, run.model).joinToString("\u0000")),
        observedRoutes = serving.flatMap { it.identities }.map(::benchmarkHash).distinct().sorted(),
        samplesWithoutObservedRoute = serving.count { !it.complete },
        observedCacheRegime = cacheStates.singleOrNull() ?: if (cacheStates.isEmpty()) "unknown" else "mixed",
        sampleCacheCounts = cache.groupingBy { it.second }.eachCount().toSortedMap(),
        sampleCacheDigest = benchmarkHash(cache.map { (sample, state) -> "${sample.testId}:${sample.repeatIndex}:$state" }.sorted().joinToString("\u0000")),
        outputBudgetPolicy = run.outputBudgetPolicy ?: "benchmark-output-fixed-v1",
        policy = "benchmark-comparison-binding-v4",
        contractIdentity = benchmarkHash(listOf(run.suiteVersion, run.fixtureSetVersion, run.fixtureRotationSeed, run.fixtureManifestHash, run.caseManifest?.map { it.id to it.validatorVersion }, run.executionPolicy, run.fixtureExecutionPolicy, run.measurementVersion, run.scoringVersion, run.installedApkSetSha256).joinToString("\u0000"))
    )
}

/** One logical run remains one population when two exported snapshots overlap. */
internal fun benchmarkUniqueRuns(runs: List<BenchmarkRun>): List<BenchmarkRun> = runs.groupBy { it.id }.values.map { versions ->
    versions.maxWith(compareBy<BenchmarkRun> { it.endedAt ?: 0 }.thenBy { it.samples.size }.thenBy { it.finished })
}
