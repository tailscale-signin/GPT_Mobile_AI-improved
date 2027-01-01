package dev.chungjungsoo.gptmobile.studio

/** Observations describe completed single-output jobs on this device, not a global benchmark. */
internal data class StudioImagePerformance(val samples: Int, val medianMillis: Long, val medianCostUsd: Double? = null, val costSamples: Int = 0)

internal fun observedImagePerformance(
    jobs: List<StudioJob>,
    models: List<StudioModel>,
    operation: StudioOperation,
    quality: StudioQuality,
    resolution: String,
    now: Long = System.currentTimeMillis(),
    ratio: String = "",
    referenceCount: Int = 0,
    outputCount: Int = 1,
    steps: Int? = null,
    guidance: Float? = null,
    hasParent: Boolean = false,
    hasMask: Boolean = false
): Map<String, StudioImagePerformance> {
    if (outputCount != 1) return emptyMap()
    val current = models.filter { it.unavailableReason.isBlank() }.associateBy { it.key }
    val durations = jobs.asSequence()
        .filter { it.stage == StudioStage.COMPLETE && it.request.count == 1 && it.images.size == 1 }
        .filter { it.request.operation == operation && it.request.quality == quality }
        .filter { it.request.ratio == ratio && it.request.references.size == referenceCount }
        .filter { (it.request.parentId != null) == hasParent && (it.request.mask != null) == hasMask }
        .filter { it.request.guidance == guidance }
        .filter { it.created in (now - 30L * 24 * 60 * 60 * 1000)..now }
        .filter { job ->
            val model = current[job.request.model.key]
            val saved = job.request.model
            model != null &&
                model.authority == saved.authority &&
                saved.renderResolution(job.request.resolution, quality) == model.renderResolution(resolution, quality) &&
                saved.renderSteps(job.request.steps, quality) == model.renderSteps(steps, quality)
        }
        .sortedByDescending { it.created }
        .take(500)
        .mapNotNull { job ->
            val duration = job.images.single().receipt.renderElapsedMs ?: return@mapNotNull null
            if (duration !in 1..3_600_000L) return@mapNotNull null
            val cost = (job.requestCostUsd ?: job.images.single().receipt.costUsd)?.takeIf { it.isFinite() && it >= 0 }
            job.request.model.key to (duration to cost)
        }
        .groupBy({ it.first }, { it.second })
    return durations.mapNotNull { (key, values) ->
        val recent = values.take(30)
        val samples = recent.map { it.first }.sorted()
        if (samples.size < 3) return@mapNotNull null
        val middle = samples.size / 2
        val median = if (samples.size % 2 == 0) (samples[middle - 1] + samples[middle]) / 2 else samples[middle]
        val costs = recent.mapNotNull { it.second }.sorted()
        val costMedian = when {
            costs.size < 3 -> null
            costs.size % 2 == 0 -> costs[costs.size / 2 - 1] / 2 + costs[costs.size / 2] / 2
            else -> costs[costs.size / 2]
        }
        key to StudioImagePerformance(samples.size, median, costMedian, costs.size)
    }.toMap()
}

internal fun List<StudioModel>.sortByObservedSpeed(performance: Map<String, StudioImagePerformance>): List<StudioModel> =
    sortedWith(compareBy<StudioModel> { performance[it.key] == null }.thenBy { performance[it.key]?.medianMillis })

internal fun List<StudioModel>.sortByObservedCost(performance: Map<String, StudioImagePerformance>): List<StudioModel> =
    sortedWith(compareBy<StudioModel> { performance[it.key]?.medianCostUsd == null }.thenBy { performance[it.key]?.medianCostUsd })
