package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Setup policy is independent of the scored fixture suite and generation policy. */
@Serializable
enum class BenchmarkSetupMode { FULL_QUALIFICATION, QUICK_RETEST }

@Serializable
data class BenchmarkSetupReuse(
    val sourceRunId: String,
    val observedAt: Long,
    val expiresAt: Long,
    val bindingDigest: String,
    val reusedCheckIds: Set<String> = emptySet(),
    val freshCanaryPassed: Boolean = false,
    val servingRevision: String = "UNKNOWN",
    val status: String = "PENDING_CANARY",
    /** Hashed positive observations only; retain the source identity through scored execution and deletion. */
    val observedServingIdentity: Map<String, Set<String>> = emptyMap()
)

internal data class BenchmarkSchemaCompatibility(
    val mode: BenchmarkStructuredOutputMode,
    val nativeKey: String?,
    val adapterFormat: Map<String, String>
)

internal data class BenchmarkQuickRetestSource(
    val reuse: BenchmarkSetupReuse,
    val schemas: Map<String, BenchmarkSchemaCompatibility>,
    val outputBudgets: Map<String, BenchmarkOutputBudgetDecision> = emptyMap(),
    val observedServingIdentity: Map<String, Set<String>> = emptyMap(),
    val retainedExecutionIdentities: Set<Pair<String, String>> = emptySet()
)

/** Only positively observed identities are comparable; configured aliases and acknowledgements are not serving proof. */
internal fun benchmarkObservedSetupIdentity(samples: List<BenchmarkSample>): Map<String, Set<String>> =
    samples.flatMap { sample ->
        val models = sample.rounds.flatMap { it.reportedModelIds }.map { "reportedModelId" to it }
        val serving = benchmarkServingRoutes(sample)
        val routes = serving.identities.map { "observedProviderRoute" to it } +
            if (serving.contradictory) listOf("servingRouteConflict" to "CONTRADICTORY_RESPONSE_METADATA") else emptyList()
        models + routes
    }.filter { it.second.isNotBlank() }.distinct()
        .groupBy({ it.first }, { benchmarkHash(it.second) })
        .mapValues { (_, values) -> values.toSet() }

private fun BenchmarkRun.observedSetupIdentity(): Map<String, Set<String>> =
    if (local) emptyMap() else benchmarkObservedSetupIdentity(readiness?.probes.orEmpty().mapNotNull { it.sample } + samples)

/** Missing metadata is unknown, not a match. Conflicting positive observations invalidate reuse. */
internal fun benchmarkSetupIdentityChanged(
    retained: Map<String, Set<String>>,
    fresh: Map<String, Set<String>>
): Boolean = "servingRouteConflict" in retained ||
    "servingRouteConflict" in fresh ||
    (retained.keys + fresh.keys).any { key ->
        (retained[key].orEmpty() + fresh[key].orEmpty()).size > 1
    }

internal const val BENCHMARK_SETUP_REUSE_MAX_AGE_MS = 30 * 60_000L
internal const val BENCHMARK_QUICK_READINESS_POLICY = "benchmark-readiness-quick-retest-v1"

/** Only opaque configuration and authority digests persist; credentials and answers never enter this identity. */
internal fun benchmarkSetupBinding(
    profileConfiguration: String,
    credentialGeneration: String?,
    appRevision: String,
    manifestDigest: String,
    deviceRuntime: String?,
    local: Boolean
): String? {
    if (profileConfiguration.isBlank() || manifestDigest.isBlank() || !appRevision.matches(Regex("[a-f0-9]{40}"))) return null
    if (!local && credentialGeneration.isNullOrBlank() || local && deviceRuntime.isNullOrBlank()) return null
    return benchmarkHash(listOf("benchmark-setup-binding-v1", profileConfiguration, credentialGeneration.orEmpty(), appRevision, manifestDigest, deviceRuntime.orEmpty(), local).joinToString("\u0000"))
}

internal fun BenchmarkSample.setupSchemaFormat(): Map<String, String> =
    adapterRequestSettings.filterKeys { it in setOf("responseFormatMode", "responseSchemaDigest", "responseSchemaContract", "responseFormatDigest") }

/** A fresh canary must still match the exact previously observed native/adapter contract. */
internal fun BenchmarkSchemaCompatibility.matches(probe: BenchmarkReadinessProbe, local: Boolean): Boolean =
    probe.passed &&
        probe.state == "TERMINAL" &&
        probe.structuredOutputMode == mode &&
        probe.sample?.positiveSetupSchemaObservation(local) == true &&
        if (local) nativeKey != null && probe.compatibilityKey == nativeKey else probe.sample?.setupSchemaFormat() == adapterFormat

/** A retained pass flag cannot override contradictory sample-level evidence. */
private fun BenchmarkSample.positiveSetupSchemaObservation(local: Boolean): Boolean =
    readinessPassConsistent() &&
        !dispositionOnly &&
        failure == null &&
        failureCategory == null &&
        setupExecutionRetired(local)

internal fun BenchmarkSample.setupExecutionRetired(local: Boolean): Boolean =
    requestDispatched == true &&
        terminalReceived == true &&
        if (local) {
            runtimeCleanup?.safeForSuccessor == true && runtimeExecutions.isNotEmpty() && runtimeExecutions.all { it.knownDispatched && it.hasNativeTerminal }
        } else {
            cleanupReceipt == "not_required" && runtimeExecutions.isEmpty() && gatewayJobIdHash == null
        }

private fun BenchmarkSample.setupExecutionIdentities(): Set<Pair<String, String>> = buildSet {
    attemptId?.takeIf { it.isNotBlank() }?.let { add("attempt" to it) }
    addAll(readinessPhysicalIdentities())
}

/** Separate probe labels or runs cannot turn one execution into fresh qualification evidence. */
internal fun benchmarkReadinessExecutionConflict(
    samples: List<BenchmarkSample>,
    retained: Set<Pair<String, String>> = emptySet()
): Boolean {
    val seen = HashSet(retained)
    return samples.any { sample -> sample.setupExecutionIdentities().any { !seen.add(it) } }
}

/** An earlier run without a recorded terminal boundary can still overlap the setup. */
private fun BenchmarkRun.overlapsOrFollowsSetup(sourceStartedAt: Long): Boolean =
    startedAt >= sourceStartedAt ||
        (!finished && endedAt == null) ||
        endedAt?.let { it >= sourceStartedAt } == true ||
        readiness?.finishedAt?.let { it >= sourceStartedAt } == true

/**
 * Read the existing canonical run ledger. Imported, old, interrupted, incompatible or
 * subsequently failing records cannot supply setup evidence. A quick run never renews TTL.
 */
internal fun benchmarkQuickRetestSource(
    history: List<BenchmarkRun>,
    current: BenchmarkRun,
    plan: List<BenchmarkCase>,
    now: Long
): BenchmarkQuickRetestSource? {
    val binding = current.readinessBinding ?: return null
    if (current.mode != BenchmarkMode.STANDARD || current.setupMode != BenchmarkSetupMode.QUICK_RETEST || current.targetedRetestOfRunId != null) return null
    // Identical copies do not establish independent observations. Conflicting
    // copies of a relevant run cannot be resolved by choosing either copy.
    val relevantRunIds = history.asSequence()
        .filter { it.profileUid == current.profileUid }
        .map { it.id }
        .toSet()
    if (relevantRunIds.any { it.isBlank() }) return null
    val relevantHistory = history.filter { it.id in relevantRunIds }.groupBy { it.id }
    if (relevantHistory.values.any { copies -> copies.any { it != copies.first() } }) return null
    val uniqueHistory = relevantHistory.values.map { it.first() }
    val source = uniqueHistory.filter { run ->
        run.id != current.id &&
            run.profileUid == current.profileUid &&
            run.provider == current.provider &&
            run.model == current.model &&
            run.local == current.local &&
            run.readinessBinding == binding &&
            run.mode == current.mode &&
            run.configKey == current.configKey &&
            run.appCommit == current.appCommit &&
            (current.suiteVersion < 17 || current.installedApkSetSha256?.matches(Regex("[a-f0-9]{64}")) == true && current.installedApkSetSha256 == run.installedApkSetSha256) &&
            run.executionPolicy == current.executionPolicy &&
            run.outputBudgetPolicy == current.outputBudgetPolicy &&
            run.suiteVersion == current.suiteVersion &&
            run.measurementVersion == current.measurementVersion &&
            run.scoringVersion == current.scoringVersion &&
            run.fixtureSetVersion == current.fixtureSetVersion &&
            run.fixtureExecutionPolicy == current.fixtureExecutionPolicy &&
            run.fixtureManifestHash == current.fixtureManifestHash &&
            run.caseManifest == plan &&
            run.setupMode == BenchmarkSetupMode.FULL_QUALIFICATION &&
            run.targetedRetestOfRunId == null &&
            run.finished &&
            !run.canceled &&
            !run.resumedFromCheckpoint &&
            run.stoppedReason == null &&
            run.readiness?.ready == true &&
            run.readiness.nativePrimaryFailureRetained.not() &&
            run.readiness.reuse == null &&
            !run.invalidatesRetainedSetup()
    }.maxByOrNull { it.startedAt } ?: return null
    val receipt = requireNotNull(source.readiness)
    val sourceExecutions = receipt.probes.mapNotNull { it.sample } + source.samples
    if (benchmarkReadinessExecutionConflict(sourceExecutions)) return null
    // Distinct fixture labels and intervening runs must not conceal shared execution.
    val retainedIdentities = sourceExecutions.flatMap { it.setupExecutionIdentities() }.toMutableSet()
    val subsequentProfileHistory = uniqueHistory.filter { run ->
        run.id != current.id &&
            run.id != source.id &&
            run.profileUid == source.profileUid &&
            run.overlapsOrFollowsSetup(source.startedAt)
    }
    val intervening = subsequentProfileHistory.filter { run ->
        run.provider == source.provider &&
            run.model == source.model &&
            run.local == source.local &&
            run.readinessBinding == binding
    }
    for (run in intervening) {
        val executions = run.readiness?.probes.orEmpty().mapNotNull { it.sample } + run.samples
        if (benchmarkReadinessExecutionConflict(executions, retainedIdentities)) return null
        executions.forEach { retainedIdentities.addAll(it.setupExecutionIdentities()) }
    }
    val captured = receipt.finishedAt ?: return null
    // Inconsistent wall-clock bounds cannot create fresh setup authority
    // through subtraction or expiry overflow.
    if (source.startedAt < 0 ||
        receipt.startedAt < source.startedAt ||
        captured < maxOf(source.startedAt, receipt.startedAt) ||
        source.endedAt?.let { it < captured || it > now } == true ||
        now < captured ||
        captured > Long.MAX_VALUE - BENCHMARK_SETUP_REUSE_MAX_AGE_MS
    ) {
        return null
    }
    if (now - captured >= BENCHMARK_SETUP_REUSE_MAX_AGE_MS) return null
    var observed = source.observedSetupIdentity()
    if (benchmarkSetupIdentityChanged(observed, emptyMap())) return null
    // A failed canary/schema or an unretired newer run invalidates the older observation.
    // Accumulate positive same-binding observations, even when the original source
    // omitted metadata. Comparing each run against only the source misses A -> B drift.
    for (run in subsequentProfileHistory) {
        if (!run.finished || run.invalidatesRetainedSetup()) return null
        if (run.readinessBinding == binding) {
            // A confirmed Quick receipt may be the only surviving record of an
            // intervening positive identity after that run is deleted. Only inherit
            // observations bound to this exact original setup and its unchanged TTL.
            val retained = run.readiness?.reuse?.takeIf {
                !source.local &&
                    it.sourceRunId == source.id &&
                    it.bindingDigest == binding &&
                    it.observedAt == captured &&
                    it.expiresAt == captured + BENCHMARK_SETUP_REUSE_MAX_AGE_MS &&
                    it.status == "CANARIES_CONFIRMED"
            }?.observedServingIdentity.orEmpty()
            for (identity in listOf(retained, run.observedSetupIdentity())) {
                if (benchmarkSetupIdentityChanged(observed, identity)) return null
                observed = (observed.keys + identity.keys).associateWith { key ->
                    observed[key].orEmpty() + identity[key].orEmpty()
                }
            }
        }
    }
    val schemas = linkedMapOf<String, BenchmarkSchemaCompatibility>()
    for (schema in plan.mapNotNull { it.responseSchemaJson }.distinct()) {
        val digest = benchmarkHash(schema)
        val mode = receipt.schemaModes[digest] ?: return null
        val probes = receipt.probes.filter { it.schemaDigest == digest && it.structuredOutputMode == mode }
        if (probes.size != 3 ||
            probes.map { it.id }.distinct().size != 3 ||
            probes.any { !it.passed || it.state != "TERMINAL" || it.sample?.positiveSetupSchemaObservation(current.local) != true }
        ) {
            return null
        }
        val keys = probes.map { it.compatibilityKey }.distinct()
        val formats = probes.map { it.sample?.setupSchemaFormat() }.distinct()
        if (current.local) {
            if (keys.size != 1 || keys.single().isNullOrBlank() || probes.any { it.sample?.runtimeCleanup?.safeForSuccessor != true }) return null
        } else {
            if (formats.size != 1 || formats.single().isNullOrEmpty() || probes.any { it.sample?.let { sample -> benchmarkRemoteStructuredMode(sample, digest) } != mode }) return null
        }
        schemas[digest] = BenchmarkSchemaCompatibility(mode, keys.singleOrNull(), formats.singleOrNull().orEmpty())
    }
    if (schemas.isEmpty()) return null
    return BenchmarkQuickRetestSource(
        BenchmarkSetupReuse(source.id, captured, captured + BENCHMARK_SETUP_REUSE_MAX_AGE_MS, binding, observedServingIdentity = observed),
        schemas,
        receipt.outputBudgets,
        observed,
        retainedIdentities
    )
}

private fun BenchmarkSample.responseSchemaFailure(structuredFixture: Boolean): Boolean =
    (category == "json" || structuredFixture || adapterRequestSettings["responseSchemaDigest"]?.isNotBlank() == true) &&
        (
            outcome !in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.SKIPPED) ||
                outcome == BenchmarkOutcome.PASSED &&
                !readinessPassConsistent()
            ) ||
        failureCategory in setOf("CONSTRAINED_DECODING_FAILURE", "STRUCTURED_OUTPUT_MALFORMED", "STRUCTURED_OUTPUT_SCHEMA_MISMATCH", "STRUCTURED_OUTPUT_MODE_UNSUPPORTED", "BENCHMARK_SETUP_IDENTITY_CHANGED")

/** Schema-bearing intelligence batches need the same conservative reuse guard as JSON canaries. */
private fun BenchmarkRun.hasStructuredFailure(): Boolean {
    val structuredCaseIds = caseManifest.orEmpty().filter { it.responseSchemaJson != null }.mapTo(hashSetOf()) { it.id }
    return samples.any { it.responseSchemaFailure(it.testId in structuredCaseIds) }
}

/** Confirmed or ambiguous retained cutoff evidence prevents reuse of visible-answer qualification. */
private fun BenchmarkSample.visibleBudgetQualificationFailed(): Boolean =
    category == "speed" && benchmarkAcceptanceOutputCutoff(this) != false

/** Revocation lives on the original observation so deleting a failed retest cannot resurrect it. */
internal fun BenchmarkRun.invalidatesRetainedSetup(): Boolean =
    canceled ||
        stoppedReason != null ||
        resumedFromCheckpoint ||
        state == "INTERRUPTED" ||
        hasStructuredFailure() ||
        samples.any { it.visibleBudgetQualificationFailed() } ||
        readiness?.nativePrimaryFailureRetained == true ||
        readiness?.rootFailure != null ||
        readiness?.reuse?.status == "INVALIDATED" ||
        (
            finished &&
                readiness?.reuse?.let { it.status != "CANARIES_CONFIRMED" || !it.freshCanaryPassed } == true
            ) ||
        (
            finished &&
                mode == BenchmarkMode.STANDARD &&
                benchmarkReadinessExecutionConflict(readiness?.probes.orEmpty().mapNotNull { it.sample } + samples)
            ) ||
        // Evaluate the accumulated scored observations at completion; interrupted runs
        // already revoke setup. This avoids rehashing the growing ledger at every checkpoint.
        (
            finished &&
                !local &&
                mode == BenchmarkMode.STANDARD &&
                benchmarkSetupIdentityChanged(readiness?.reuse?.observedServingIdentity.orEmpty(), observedSetupIdentity())
            )
