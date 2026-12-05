package dev.chungjungsoo.gptmobile.data.localruntime

/** Only explicit comparison consent broadens the profile's selected processor. */
internal fun phoneOptimizationBackends(requested: String, declared: Set<String>, compareProcessors: Boolean): List<String> {
    require(requested in setOf("cpu", "gpu", "opencl", "npu", "auto")) { "Choose a supported processor in the profile." }
    val supported = declared.intersect(setOf("cpu", "gpu", "opencl", "npu"))
    require(requested != "auto" || compareProcessors) { "Choose a processor in the profile, or explicitly compare compatible processors." }
    if (!compareProcessors) {
        require(declared.isEmpty() || requested in supported) { "The installed package does not declare the selected processor." }
        return listOf(requested)
    }
    require(supported.isNotEmpty()) { "The installed package has no verified processor inventory. Choose one processor in the profile." }
    return supported.sortedWith(compareBy<String> { it != requested }.thenBy { it })
}

/** Include each reviewed processor before adding more tuning configurations for the first one. */
internal fun <T> boundedPhoneOptimizationCandidates(groups: List<List<T>>, limit: Int = 8): List<T> {
    require(limit in 1..8)
    val selected = mutableListOf<T>()
    var index = 0
    while (selected.size < limit && groups.any { index < it.size }) {
        for (group in groups) {
            group.getOrNull(index)?.let { if (selected.size < limit) selected += it }
        }
        index++
    }
    return selected
}

internal data class PhoneOptimizationSummary(
    val completed: Int,
    val failed: Int,
    val interrupted: Int,
    val measuredPlans: Int,
    val qualifiedPlans: Int,
    val energyMeasuredPlans: Int
) {
    val nextStep: String get() = when {
        qualifiedPlans > 0 -> "Matching device qualification is available. Review the execution policy before changing your saved processor choice."
        measuredPlans > 0 -> "Speed measurements are saved. Quality, cancellation, recovery and confirmed processor execution still need qualification."
        completed > 0 -> "Responses completed, but usable native counters are missing. Keep the selected profile and review the measurements."
        failed > 0 || interrupted > 0 -> "Review the failure, refresh setup and retry. Completed measurements remain saved."
        else -> "Check setup, review the comparison, then start. Your saved model and processor settings stay unchanged."
    }
}

/** Exact device/artifact/runtime/configuration cohorts; imports and unrelated runs never qualify. */
internal fun phoneOptimizationSummary(
    keys: Set<RuntimeQualificationKey>,
    trials: List<RuntimeTrial>,
    qualifications: List<RuntimeQualificationResult>
): PhoneOptimizationSummary {
    val matching = trials.filter { it.key in keys && !it.historical && !it.warmup }
    val byId = matching.associateBy { it.id }
    val retained = qualifications.filter { result ->
        result.key in keys && result.sourceRunIds.isNotEmpty() && result.sourceRunIds.all { id -> byId[id]?.let { it.key == result.key && it.finished } == true }
    }
    val qualified = retained.filter { it.status == QualificationStatus.QUALIFIED && it.actualBackendConfirmed && it.qualityEquivalent }
    return PhoneOptimizationSummary(
        completed = matching.count { it.finished && it.completed },
        failed = matching.count { it.finished && !it.completed },
        interrupted = matching.count { !it.finished },
        measuredPlans = retained.count { it.status in setOf(QualificationStatus.MEASURED, QualificationStatus.QUALIFIED) },
        qualifiedPlans = qualified.size,
        energyMeasuredPlans = qualified.count { it.energyPerToken?.let { value -> value.isFinite() && value > 0 } == true }
    )
}
