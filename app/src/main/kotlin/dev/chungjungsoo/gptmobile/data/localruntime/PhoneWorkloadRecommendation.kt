package dev.chungjungsoo.gptmobile.data.localruntime

internal data class PhoneWorkloadRecommendation(
    val workload: OptimizationWorkload,
    val selected: RuntimeQualificationResult?,
    val comparablePlans: Int,
    val exclusions: Map<String, String>
) {
    val explanation: String get() = when {
        selected != null -> "${workload.label}: ${selected.plan.languageBackend.uppercase()} is the strongest measured option in this qualified comparison. Review its configuration before changing your profile."
        comparablePlans == 1 -> "One configuration has the required measurements. A second comparable qualified configuration is needed to recommend a change."
        else -> "No qualified comparison for ${workload.label.lowercase()}. ${exclusions.values.distinct().joinToString("; ").ifEmpty { "Run the selected comparison first." }}"
    }
}

/** The reviewed candidate list is the authority. Evidence cannot broaden its processors or settings. */
internal fun phoneWorkloadRecommendation(
    workload: OptimizationWorkload,
    keys: List<RuntimeQualificationKey>,
    trials: List<RuntimeTrial>,
    qualifications: List<RuntimeQualificationResult>
): PhoneWorkloadRecommendation {
    val anchor = keys.firstOrNull() ?: return PhoneWorkloadRecommendation(workload, null, 0, emptyMap())
    val byId = trials.filter { !it.historical && !it.warmup && it.finished }.groupBy { it.id }
    val excluded = linkedMapOf<String, String>()
    val observed = mutableListOf<WorkloadPerformance<RuntimeQualificationResult>>()
    for (key in keys.distinct()) {
        val result = qualifications.filter { it.key == key }.maxByOrNull { it.measuredAt }
        val label = result?.plan?.id ?: "${key.backend}:${key.cpuThreads}:${key.ggufGpuLayers}"
        val source = result?.sourceRunIds.orEmpty().map { byId[it]?.singleOrNull() }
        val reason = when {
            key.comparisonCohort() != anchor.comparisonCohort() -> "Different sampler, model, device, runtime or workload"
            result == null || result.status != QualificationStatus.QUALIFIED -> "Quality, cancellation and recovery qualification required"
            !result.hasBackendEvidence || !result.qualityEquivalent -> "Processor execution or output quality is unverified"
            result.plan.mode != LocalExecutionMode.SINGLE -> "This execution mode requires a separate comparison"
            result.sourceRunIds.isEmpty() || result.sourceRunIds.distinct().size != result.sourceRunIds.size || source.any { it == null || it.key != key || it.plan != result.plan } -> "Matching source measurements are unavailable"
            key.backend == "npu" && source.any { it?.completed == true && it.npuDriverDigest != result.npuDriverDigest } -> "Matching native NPU execution evidence is unavailable"
            source.none { it?.completed == true } -> "No successful source measurement"
            result.plan.artifactDigest != key.artifactDigest || result.plan.contextTokens != key.contextTokens || result.plan.languageBackend != key.backend -> "Plan identity does not match its measurements"
            workload in setOf(OptimizationWorkload.LONG_REPLIES, OptimizationWorkload.BALANCED) && source.none { it?.sustained == true && it.completed } -> "Sustained source measurements required"
            else -> null
        }
        if (reason != null) {
            excluded[label] = reason
            continue
        }
        val measured = checkNotNull(result)
        val performance = WorkloadPerformance(measured, measured.p95FirstVisibleMs?.toDouble(), measured.sustainedMedianDecodeTokensPerSecond, measured.energyPerToken)
        val missing = performance.missing(workload)
        if (missing.isEmpty()) observed += performance else excluded[label] = "Measured ${missing.joinToString(" and ")} required"
    }
    if (observed.map { it.candidate.plan.runtimeFamily to it.candidate.plan.tokenizerTemplateIdentity }.distinct().size > 1) {
        for (performance in observed) excluded[performance.candidate.plan.id] = "Runtime family or conversation template differs"
        observed.clear()
    }
    val ranked = rankWorkloadPerformance(workload, observed)
    return PhoneWorkloadRecommendation(workload, ranked.firstOrNull()?.candidate?.takeIf { ranked.size >= 2 }, ranked.size, excluded)
}

/** Only explicitly reviewed tuning differences may vary; sampler and source identity remain exact. */
private fun RuntimeQualificationKey.comparisonCohort() = copy(
    backend = "reviewed",
    speculativeDecoding = null,
    cpuThreads = null,
    ggufBatchTokens = 256,
    ggufMicroBatchTokens = 128,
    ggufPromptThreads = null,
    cacheEnabled = true,
    ggufGpuLayers = null
)
