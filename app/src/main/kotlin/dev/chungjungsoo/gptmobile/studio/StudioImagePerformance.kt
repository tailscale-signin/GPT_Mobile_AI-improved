package dev.chungjungsoo.gptmobile.studio

/** Observations describe completed single-output jobs on this device, not a global benchmark. */
internal data class StudioImagePerformance(val samples: Int, val medianMillis: Long)

internal fun observedImagePerformance(
    jobs: List<StudioJob>,
    models: List<StudioModel>,
    operation: StudioOperation,
    quality: StudioQuality,
    resolution: String,
    now: Long = System.currentTimeMillis()
): Map<String, StudioImagePerformance> {
    val current = models.filter { it.unavailableReason.isBlank() }.associateBy { it.key }
    val durations = jobs.asSequence()
        .filter { it.stage == StudioStage.COMPLETE && it.request.count == 1 && it.images.size == 1 }
        .filter { it.request.operation == operation && it.request.quality == quality && it.request.resolution == resolution }
        .filter { it.created in (now - 30L * 24 * 60 * 60 * 1000)..now }
        .filter { job ->
            val model = current[job.request.model.key]
            model != null && model.authority == job.request.model.authority
        }
        .sortedByDescending { it.created }
        .take(500)
        .mapNotNull { job ->
            val duration = job.images.single().receipt.durationMs ?: return@mapNotNull null
            if (duration !in 1..3_600_000L) return@mapNotNull null
            job.request.model.key to duration
        }
        .groupBy({ it.first }, { it.second })
    return durations.mapNotNull { (key, values) ->
        val samples = values.take(30).sorted()
        if (samples.size < 3) return@mapNotNull null
        val middle = samples.size / 2
        val median = if (samples.size % 2 == 0) (samples[middle - 1] + samples[middle]) / 2 else samples[middle]
        key to StudioImagePerformance(samples.size, median)
    }.toMap()
}

internal fun List<StudioModel>.sortByObservedSpeed(performance: Map<String, StudioImagePerformance>): List<StudioModel> =
    sortedWith(compareBy<StudioModel> { performance[it.key] == null }.thenBy { performance[it.key]?.medianMillis })
