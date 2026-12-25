package dev.chungjungsoo.gptmobile.data.rag

import kotlinx.coroutines.CancellationException

/** Similarity is optional ranking evidence. Its failure never disables authorized local recall. */
internal suspend fun memorySimilarityOrEmpty(search: suspend () -> Map<String, Double>): Map<String, Double> =
    try {
        search().filterValues { it.isFinite() && it in 0.0..1.0 }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyMap()
    }
