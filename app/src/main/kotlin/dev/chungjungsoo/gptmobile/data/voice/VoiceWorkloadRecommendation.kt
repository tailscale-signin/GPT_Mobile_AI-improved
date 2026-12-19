package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload
import dev.chungjungsoo.gptmobile.data.localruntime.WorkloadPerformance
import dev.chungjungsoo.gptmobile.data.localruntime.rankWorkloadPerformance

internal data class VoiceWorkloadRecommendation(
    val workload: OptimizationWorkload,
    val backend: VoiceSpeechBackend?,
    val comparableRoutes: Int,
    val exclusions: Map<VoiceSpeechBackend, String>,
    val firstAudioMs: Double? = null,
    val sustainedProductionRealTimeFactor: Double? = null,
    val deviceNanowattHoursPerAudioMinute: Double? = null
) {
    val explanation: String get() = when {
        backend != null -> "${workload.label}: ${backend.label} has the strongest matching measurements. This is a recommendation for the tested voice and output device."
        comparableRoutes == 1 -> "Only one route has the required qualified measurements. A second comparable route is needed to recommend a change."
        else -> "No qualified ${workload.label.lowercase()} comparison. ${exclusions.values.distinct().joinToString("; ").ifEmpty { "Complete a controlled playback comparison first." }}"
    }
}

/** One frozen report owns all compared routes; saved reports and other voices cannot supply gaps. */
internal fun VoiceSpeechBenchmarkReport.workloadRecommendation(workload: OptimizationWorkload): VoiceWorkloadRecommendation {
    val excluded = linkedMapOf<VoiceSpeechBackend, String>()
    if (!configuration.playback || state != VoiceSpeechBenchmarkRunState.COMPLETE || issue != null || !configuration.currentProtocol) {
        return VoiceWorkloadRecommendation(workload, null, 0, configuration.backends.associateWith { "Complete a current controlled playback comparison" })
    }
    val native = configuration.engine == VoiceSpeechBenchmarkEngine.NATIVE_KOKORO
    val qualified = if (native) qualifiedPlaybackBackends().toSet() else streamingComparisons().filter { it.qualifiedForAutomaticSelection }.map { it.backend }.toSet()
    val candidates = mutableListOf<WorkloadPerformance<VoiceSpeechBackend>>()
    for (backend in configuration.backends) {
        if (backend !in qualified) {
            excluded[backend] = if (native) "Playback, cancellation and matching audio qualification required" else "Matched playback and independent speech quality required"
            continue
        }
        val rows = playbackResults.filter { it.requestedBackend == backend && it.cancellationTarget == null && !it.warmup }
        val identities = rows.map { it.outputRouteIdentity }.distinct()
        if (identities.size != 1 || identities.single()?.let(::isVoiceOutputRouteIdentity) != true || rows.any { it.outputRouteIdentityChanges != 0 }) {
            excluded[backend] = "One unchanged observed output device is required"
            continue
        }
        val ordinary = rows.filter { it.scenario != VoiceSpeechPlaybackScenario.SUSTAINED }
        val first = ordinary.mapNotNull { it.firstPresentedAudioMs?.takeIf { value -> value > 0 } }
            .takeIf { it.size == ordinary.size && it.size >= 5 }
            ?.let { VoiceSpeechBenchmarkBackendResult.median(it.map(Long::toDouble)) }
        val sustained = playbackResults.filter { it.requestedBackend == backend && it.scenario == VoiceSpeechPlaybackScenario.SUSTAINED }
        val sustainedQualified = configuration.sustainedTargetAudioMs >= 300_000 && VoiceSpeechSustainedSeries.qualified(sustained, configuration.sustainedTargetAudioMs)
        val sustainedRate = if (sustainedQualified && sustained.all { it.totalSynthesisMs > 0 && it.totalAudioMs > 0 && it.activePlaybackUnderruns == 0 && it.thermalBefore in 0..1 && it.thermalAfter in 0..1 }) {
            sustained.sumOf { it.totalAudioMs }.toDouble() / sustained.sumOf { it.totalSynthesisMs }
        } else {
            null
        }
        val energy = if (sustainedQualified) qualifiedDeviceEnergyPerAudioMinute(backend) else null
        val measured = WorkloadPerformance(backend, first, sustainedRate, energy)
        val missing = measured.missing(workload)
        if (missing.isEmpty()) candidates += measured else excluded[backend] = "Measured ${missing.joinToString(" and ")} required${if ("sustained performance" in missing || "energy" in missing) " from a completed five-minute or longer run" else ""}"
    }
    // The same report can contain a route change between processor runs. Each route being
    // individually valid is insufficient to establish that this was the same output device.
    val comparedRoutes = candidates.flatMap { candidate -> playbackResults.filter { it.requestedBackend == candidate.candidate && it.cancellationTarget == null }.map { it.outputRouteIdentity } }.toSet()
    if (comparedRoutes.size > 1) {
        for (candidate in candidates) excluded[candidate.candidate] = "Output devices differ between compared routes"
        candidates.clear()
    }
    val ranked = rankWorkloadPerformance(workload, candidates)
    val selected = ranked.firstOrNull()?.takeIf { ranked.size >= 2 }
    return VoiceWorkloadRecommendation(workload, selected?.candidate, ranked.size, excluded, selected?.firstResponseMs, selected?.sustainedUnitsPerSecond?.let { 1.0 / it }, selected?.energyPerUnit)
}

/** Whole-device campaign energy, including preparation. It is never labelled speech-only energy. */
private fun VoiceSpeechBenchmarkReport.qualifiedDeviceEnergyPerAudioMinute(backend: VoiceSpeechBackend): Double? {
    val observations = energyObservations.filter { it.requestedBackend == backend }
    val requiredWindows = if (configuration.comparesColdStartsFirst) setOf(1, 2) else setOf(1)
    if (observations.map { it.window }.toSet() != requiredWindows || observations.size != requiredWindows.size || observations.any { it.status != VoiceSpeechEnergyStatus.COUNTER_DECREASE_OBSERVED }) return null
    val speech = playbackResults.filter { it.requestedBackend == backend && it.cancellationTarget == null }
    if (speech.isEmpty() || speech.any { it.state != VoiceSpeechPlaybackState.COMPLETE || it.totalAudioMs <= 0 || it.cleanupState != "RETIRED" }) return null
    if (observations.sumOf { it.elapsedMs ?: 0 } < playbackResults.filter { it.requestedBackend == backend }.sumOf { it.elapsedMs }) return null
    val energy = observations.sumOf { checkNotNull(it.observedCounterDecreaseNanowattHours).toDouble() }
    val minutes = speech.sumOf { it.totalAudioMs }.toDouble() / 60_000
    return (energy / minutes).takeIf { it.isFinite() && it > 0 }
}
