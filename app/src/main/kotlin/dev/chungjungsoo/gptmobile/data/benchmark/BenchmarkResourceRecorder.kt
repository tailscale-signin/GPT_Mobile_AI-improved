package dev.chungjungsoo.gptmobile.data.benchmark

/** A peak and its stored observation always come from the same capture. */
internal class BenchmarkResourceRecorder(private val capture: (String) -> BenchmarkResourceSample) {
    private val observations = mutableListOf<BenchmarkResourceSample>()
    fun observe(scope: String): BenchmarkResourceSample = capture(scope).also { synchronized(observations) { observations += it } }
    fun snapshots(): List<BenchmarkResourceSample> = synchronized(observations) { observations.toList() }
    val peakClientPssKb: Long? get() = snapshots().map { it.processPssKb }.filter { it >= 0 }.maxOrNull()
    val peakExecutionWorkerPssBytes: Long? get() = snapshots().filter { it.scope in setOf("execution", "before_cleanup") }.mapNotNull { it.workerPssBytes }.filter { it >= 0 }.maxOrNull()
    val peakExecutionClientPssKb: Long? get() = snapshots().filter { it.scope in setOf("execution", "before_cleanup") }.map { it.processPssKb }.filter { it >= 0 }.maxOrNull()
}

/** Sampled device conditions; a PSS change is not a diagnosis of leaked memory. */
internal data class BenchmarkObservedConditions(
    val minimumBatteryPercent: Int?,
    val maximumThermalStatus: Int?,
    val peakPssKb: Long?,
    val cleanupPssChangesKb: List<Long>
)

internal fun benchmarkObservedConditions(run: BenchmarkRun): BenchmarkObservedConditions {
    val battery = (listOfNotNull(run.batteryBefore, run.batteryAfter) + run.resources.mapNotNull { it.batteryPercent }).filter { it in 0..100 }
    val thermal = (listOfNotNull(run.thermalBefore, run.thermalAfter) + run.resources.mapNotNull { it.thermalStatus }).filter { it in 0..6 }
    val changes = run.resources.groupBy { it.testId }.values.mapNotNull { samples ->
        val before = samples.filter { it.scope == "before_execution" }.singleOrNull()
        val after = samples.filter { it.scope == "after_cleanup" }.singleOrNull()
        if (before == null || after == null || before.processPssKb < 0 || after.processPssKb < 0) return@mapNotNull null
        val beforeElapsed = before.elapsedRealtimeMs
        val afterElapsed = after.elapsedRealtimeMs
        // Prefer a single monotonic clock; mixed clock evidence cannot establish ordering.
        val ordered = when {
            beforeElapsed != null && afterElapsed != null -> beforeElapsed >= 0 && afterElapsed >= beforeElapsed
            beforeElapsed == null && afterElapsed == null -> after.recordedAt >= before.recordedAt
            else -> false
        }
        if (ordered) after.processPssKb - before.processPssKb else null
    }
    val peak = run.resources.map { it.processPssKb }.filter { it >= 0 }.maxOrNull()
    return BenchmarkObservedConditions(battery.minOrNull(), thermal.maxOrNull(), peak, changes)
}
