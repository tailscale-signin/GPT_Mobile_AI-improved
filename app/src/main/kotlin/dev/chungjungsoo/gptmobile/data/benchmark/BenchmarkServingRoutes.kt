package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.network.OPENROUTER_SERVING_ROUTE_SOURCE
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import dev.chungjungsoo.gptmobile.data.network.validServingProvider

internal data class BenchmarkServingRoutes(
    val identities: Set<String>,
    val providers: Set<String>,
    val observedRounds: Int,
    val totalRounds: Int,
    val observedAttempts: Int,
    val totalAttempts: Int,
    val complete: Boolean,
    val contradictory: Boolean
)

/** Only transport-owned response metadata can establish serving identity. Flat imported labels cannot. */
internal fun benchmarkServingRoutes(sample: BenchmarkSample): BenchmarkServingRoutes {
    val identities = linkedSetOf<String>()
    val providers = linkedSetOf<String>()
    var observedRounds = 0
    var contradictory = false
    val expectedPhysical = sample.physicalRequestIds.mapNotNull(::benchmarkRequestIdentityHash).toSet()
    val observedPhysical = linkedSetOf<String>()
    val expectedInvocations = sample.invocationIds.mapNotNull(::benchmarkRequestIdentityHash).toSet()
    val observedInvocations = linkedSetOf<String>()
    val generationOwners = mutableMapOf<String, Pair<String?, String?>>()
    val physicalOwners = mutableMapOf<String, String>()
    fun String?.boundHash() = this?.matches(Regex("[a-f0-9]{64}")) == true
    for (round in sample.rounds) {
        val observations = round.providerTimingObservations
        var conflictingGeneration = false
        for (timing in observations) {
            val owner = timing.physicalAttemptIdHash to timing.invocationIdHash
            val physical = timing.physicalAttemptIdHash
            val invocation = timing.invocationIdHash
            if (physical != null && invocation != null && physicalOwners.getOrPut(physical) { invocation } != invocation) {
                conflictingGeneration = true
            }
            val generations = listOfNotNull(timing.generationIdHash, timing.servingRoute?.responseIdHash)
            for (generation in generations) {
                if (generationOwners.getOrPut(generation) { owner } != owner) {
                    conflictingGeneration = true
                }
            }
        }
        val invalid =
            conflictingGeneration ||
                observations.any { timing ->
                    val route = timing.servingRoute ?: return@any false
                    route.status in setOf(ProviderServingRouteStatus.CONFLICTING, ProviderServingRouteStatus.INVALID) ||
                        route.source != OPENROUTER_SERVING_ROUTE_SOURCE ||
                        route.status == ProviderServingRouteStatus.OBSERVED &&
                        (
                            !validServingProvider(route.servingProvider) ||
                                !route.responseIdHash.boundHash() ||
                                timing.physicalAttemptIdHash?.let { it !in expectedPhysical } == true ||
                                timing.invocationIdHash?.let { it !in expectedInvocations } == true ||
                                timing.generationIdHash?.let { it != route.responseIdHash } == true
                            )
                }
        contradictory = contradictory || invalid
        val positive = observations.filter { timing ->
            val route = timing.servingRoute ?: return@filter false
            timing.invocationIdHash.boundHash() &&
                timing.invocationIdHash in expectedInvocations &&
                timing.physicalAttemptIdHash in expectedPhysical &&
                timing.httpStatus in 200..299 &&
                route.source == OPENROUTER_SERVING_ROUTE_SOURCE &&
                route.status == ProviderServingRouteStatus.OBSERVED &&
                validServingProvider(route.servingProvider) &&
                route.responseIdHash.boundHash() &&
                (timing.generationIdHash == null || timing.generationIdHash == route.responseIdHash)
        }
        positive.forEach { timing ->
            val route = requireNotNull(timing.servingRoute)
            val provider = requireNotNull(route.servingProvider)
            identities += "${route.source}:$provider"
            providers += provider
            observedPhysical += requireNotNull(timing.physicalAttemptIdHash)
            observedInvocations += requireNotNull(timing.invocationIdHash)
        }
        // Headers may precede the body ID, but every physical/invocation owner
        // and every identified response must have its own positive route receipt.
        fun owner(timing: BenchmarkProviderTimingReceipt) = timing.physicalAttemptIdHash to timing.invocationIdHash
        fun attempt(timing: BenchmarkProviderTimingReceipt): Triple<String?, String?, String?> = Triple(
            timing.physicalAttemptIdHash,
            timing.invocationIdHash,
            timing.requestIdHash ?: timing.generationIdHash ?: timing.servingRoute?.responseIdHash
        )
        val expected = observations.filter { attempt(it).third != null }.map(::attempt).toSet()
        val observed = positive.map(::attempt).toSet()
        val owners = observations.map(::owner).toSet()
        val complete = !round.providerTimingTruncated &&
            !invalid &&
            positive.isNotEmpty() &&
            observations.all { it.invocationIdHash.boundHash() && it.physicalAttemptIdHash.boundHash() && (it.httpStatus == null || it.httpStatus in 200..299) } &&
            owners == positive.map(::owner).toSet() &&
            observed.containsAll(expected)
        if (complete) observedRounds++
    }
    val physicalComplete = expectedPhysical.isNotEmpty() && expectedPhysical.size == sample.physicalRequestIds.size && expectedPhysical == observedPhysical
    val invocationsComplete = expectedInvocations.isNotEmpty() && expectedInvocations.size == sample.invocationIds.size && expectedInvocations == observedInvocations
    return BenchmarkServingRoutes(identities, providers, observedRounds, sample.rounds.size, observedPhysical.size, sample.physicalRequestIds.size, physicalComplete && invocationsComplete && sample.rounds.isNotEmpty() && observedRounds == sample.rounds.size && !contradictory, contradictory)
}

/** A display projection of complete typed evidence, not an alternate source for comparison enrollment. */
internal fun benchmarkServingRouteFields(sample: BenchmarkSample): Map<String, String> {
    val routes = benchmarkServingRoutes(sample)
    return buildMap {
        put(
            "servingRouteEvidence",
            if (routes.contradictory) {
                "CONTRADICTORY"
            } else if (routes.identities.size > 1) {
                "MIXED_OBSERVED_PROVIDERS"
            } else if (routes.complete) {
                "OBSERVED"
            } else {
                "UNKNOWN_OR_INCOMPLETE"
            }
        )
        put("roundsWithObservedServingRoute", routes.observedRounds.toString())
        put("servingRouteTotalRounds", routes.totalRounds.toString())
        put("physicalRequestsWithObservedServingRoute", routes.observedAttempts.toString())
        put("servingRouteTotalPhysicalRequests", routes.totalAttempts.toString())
        if (routes.complete && routes.identities.size == 1) {
            put("observedProviderRoute", routes.identities.single())
            put("servingProvider", routes.providers.single())
            put("servingRouteSource", OPENROUTER_SERVING_ROUTE_SOURCE)
        }
    }
}
