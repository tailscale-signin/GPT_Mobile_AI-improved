package dev.chungjungsoo.gptmobile.data.localruntime

/** A review objective, never permission to change the selected model or processor. */
enum class OptimizationWorkload(val label: String, val description: String) {
    FAST_CONVERSATION("Fast conversation", "Prefer the shortest measured wait for the first response."),
    LONG_REPLIES("Long replies", "Prefer sustained throughput after the device has warmed up."),
    BATTERY("Battery saving", "Prefer lower measured energy for the same completed workload."),
    BALANCED("Balanced", "Balance first response, sustained throughput and measured energy.")
}

internal data class WorkloadPerformance<T>(
    val candidate: T,
    val firstResponseMs: Double? = null,
    val sustainedUnitsPerSecond: Double? = null,
    val energyPerUnit: Double? = null
) {
    fun missing(workload: OptimizationWorkload): List<String> = buildList {
        if (workload in setOf(OptimizationWorkload.FAST_CONVERSATION, OptimizationWorkload.BALANCED) && !firstResponseMs.usable()) add("first response")
        if (workload in setOf(OptimizationWorkload.LONG_REPLIES, OptimizationWorkload.BALANCED) && !sustainedUnitsPerSecond.usable()) add("sustained performance")
        if (workload in setOf(OptimizationWorkload.BATTERY, OptimizationWorkload.BALANCED) && !energyPerUnit.usable()) add("energy")
    }
}

/** Callers first bind every candidate to the same qualified source and measurement cohort. */
internal fun <T> rankWorkloadPerformance(workload: OptimizationWorkload, candidates: List<WorkloadPerformance<T>>): List<WorkloadPerformance<T>> {
    val eligible = candidates.filter { it.missing(workload).isEmpty() }
    if (eligible.isEmpty()) return emptyList()
    val first = eligible.mapNotNull { it.firstResponseMs?.takeIf(Double::usable) }.minOrNull()
    val sustained = eligible.mapNotNull { it.sustainedUnitsPerSecond?.takeIf(Double::usable) }.maxOrNull()
    val energy = eligible.mapNotNull { it.energyPerUnit?.takeIf(Double::usable) }.minOrNull()
    return eligible.sortedBy {
        when (workload) {
            OptimizationWorkload.FAST_CONVERSATION -> checkNotNull(it.firstResponseMs)
            OptimizationWorkload.LONG_REPLIES -> 1.0 / checkNotNull(it.sustainedUnitsPerSecond)
            OptimizationWorkload.BATTERY -> checkNotNull(it.energyPerUnit)
            OptimizationWorkload.BALANCED -> checkNotNull(it.firstResponseMs) / checkNotNull(first) + checkNotNull(sustained) / checkNotNull(it.sustainedUnitsPerSecond) + checkNotNull(it.energyPerUnit) / checkNotNull(energy)
        }
    }
}

private fun Double?.usable(): Boolean = this != null && isFinite() && this > 0
