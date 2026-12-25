package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkServingRoutesTest {
    private fun timing(provider: String = "DeepInfra") = BenchmarkProviderTimingReceipt(
        benchmarkHash("invocation-one"),
        "b".repeat(64),
        "c".repeat(64),
        1,
        2,
        3,
        200,
        ProviderServingRouteEvidence(ProviderServingRouteStatus.OBSERVED, provider, "c".repeat(64)), benchmarkHash("physical-one")
    )
    private fun round(receipt: BenchmarkProviderTimingReceipt = timing()) = BenchmarkRoundMetrics(0, 4, 8, false, "stop", true, providerTimingObservations = listOf(receipt.copy(servingRoute = null), receipt))
    private fun sample(rounds: List<BenchmarkRoundMetrics> = listOf(round())) = BenchmarkSample("speed", "Speed", "speed", BenchmarkOutcome.PASSED, rounds = rounds, physicalRequestIds = listOf("physical-one"), invocationIds = listOf("invocation-one"))

    @Test fun typedResponseRoutesProduceSettingsAndComparisonCoverageWithoutDoubleCountingAliases() {
        val sample = sample()
        val fields = benchmarkServingRouteFields(sample)
        assertEquals("DeepInfra", fields["servingProvider"])
        assertEquals("OBSERVED", fields["servingRouteEvidence"])
        assertTrue(benchmarkServingRoutes(sample).complete)
        val run = BenchmarkRun("run", "profile", "Profile", "OPENROUTER", "model", "config", false, BenchmarkMode.STANDARD, 0, samples = listOf(sample))
        val binding = benchmarkComparisonBinding(run)
        assertEquals(1, binding.observedRoutes.size)
        assertEquals(0, binding.samplesWithoutObservedRoute)
        val profile = BenchmarkProfileSettings("configured-alias", null, null, null, null, false, true, "system", true, null, "options")
        val incomplete = sample.copy(
            rounds = sample.rounds + round(timing().copy(servingRoute = null)),
            settingsReceipt = BenchmarkSettingsReceipt(
                BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1,
                profile,
                profile,
                emptySet(),
                null,
                observed = BenchmarkSettingsEvidence("MEASURED_RESPONSE", fields, "Retained earlier labels cannot fill a later response gap")
            )
        )
        assertEquals(1, benchmarkComparisonBinding(run.copy(samples = listOf(incomplete))).samplesWithoutObservedRoute)
        assertFalse(benchmarkServingRouteFields(incomplete).containsKey("observedProviderRoute"))
    }

    @Test fun wrongOwnersContradictionsAndTruncationCannotEstablishACompleteRoute() {
        for (value in listOf(
            round(timing().copy(invocationIdHash = null)),
            round(timing().copy(invocationIdHash = benchmarkHash("foreign-invocation"))),
            round(timing().copy(physicalAttemptIdHash = null)),
            round(timing().copy(generationIdHash = "d".repeat(64))),
            round(timing().copy(servingRoute = timing().servingRoute?.copy(status = ProviderServingRouteStatus.CONFLICTING))),
            round().copy(providerTimingTruncated = true)
        )) {
            assertFalse(benchmarkServingRoutes(sample(listOf(value))).complete)
        }
        val earlier = timing()
        val contradiction = earlier.copy(servingRoute = earlier.servingRoute?.copy(status = ProviderServingRouteStatus.INVALID))
        assertTrue(benchmarkServingRoutes(sample(listOf(round().copy(providerTimingObservations = listOf(earlier, contradiction))))).contradictory)
        val missingAttempt = benchmarkServingRoutes(sample().copy(physicalRequestIds = listOf("physical-one", "failed-before-headers")))
        assertFalse(missingAttempt.complete)
        assertEquals(1, missingAttempt.observedAttempts)
        assertEquals(2, missingAttempt.totalAttempts)
        val unknown = timing().copy(requestIdHash = null, generationIdHash = null, httpStatus = null, servingRoute = null, physicalAttemptIdHash = benchmarkHash("failed-before-headers"))
        val sameInvocation = sample(listOf(round().copy(providerTimingObservations = listOf(unknown, timing()))))
            .copy(physicalRequestIds = listOf("physical-one", "failed-before-headers"))
        assertFalse(benchmarkServingRoutes(sameInvocation).complete)
        assertEquals(0, benchmarkServingRoutes(sameInvocation).observedRounds)
    }

    @Test fun pairedPhysicalAndInvocationOwnersRequireTheirOwnPositiveResponse() {
        val first = timing()
        val second = timing().copy(
            physicalAttemptIdHash = benchmarkHash("physical-two"),
            invocationIdHash = benchmarkHash("invocation-two"),
            requestIdHash = "d".repeat(64),
            generationIdHash = "e".repeat(64),
            servingRoute = first.servingRoute?.copy(responseIdHash = "e".repeat(64))
        )
        val positive = listOf(first, second)
        val base = sample(listOf(round().copy(providerTimingObservations = positive))).copy(
            physicalRequestIds = listOf("physical-one", "physical-two"),
            invocationIds = listOf("invocation-one", "invocation-two")
        )
        assertTrue(benchmarkServingRoutes(base).complete)
        for (physical in positive) {
            for (invocation in positive) {
                for (identified in listOf(false, true)) {
                    val header = physical.copy(
                        invocationIdHash = invocation.invocationIdHash,
                        requestIdHash = if (identified) physical.requestIdHash else null,
                        generationIdHash = if (identified) physical.generationIdHash else null,
                        servingRoute = null
                    )
                    val changed = base.copy(rounds = listOf(round().copy(providerTimingObservations = listOf(header) + positive)))
                    val expected = physical.invocationIdHash == invocation.invocationIdHash
                    assertEquals(expected, benchmarkServingRoutes(changed).complete)
                    assertEquals(expected, benchmarkServingRouteFields(changed).containsKey("observedProviderRoute"))
                }
            }
        }
    }

    @Test fun sharedGenerationCannotCertifyDistinctPhysicalInvocationOwners() {
        val first = timing()
        for (separate in listOf(false, true)) {
            for (generation in listOf("c".repeat(64), "e".repeat(64))) {
                val second = first.copy(
                    physicalAttemptIdHash = benchmarkHash("physical-two"),
                    invocationIdHash = benchmarkHash("invocation-two"),
                    requestIdHash = "d".repeat(64),
                    generationIdHash = generation,
                    servingRoute = first.servingRoute?.copy(responseIdHash = generation)
                )
                val rounds = if (separate) {
                    listOf(
                        round().copy(providerTimingObservations = listOf(first, first)),
                        round().copy(providerTimingObservations = listOf(second))
                    )
                } else {
                    listOf(round().copy(providerTimingObservations = listOf(first, first, second)))
                }
                val value = sample(rounds).copy(
                    physicalRequestIds = listOf("physical-one", "physical-two"),
                    invocationIds = listOf("invocation-one", "invocation-two")
                )
                val expected = generation != first.generationIdHash
                assertEquals(expected, benchmarkServingRoutes(value).complete)
                assertEquals(!expected, benchmarkServingRoutes(value).contradictory)
                assertEquals(expected, benchmarkServingRouteFields(value).containsKey("observedProviderRoute"))
            }
        }
    }

    @Test fun physicalAttemptCannotBelongToTwoInvocationsEvenWithDistinctGenerations() {
        val first = timing()
        for (separate in listOf(false, true)) {
            for (samePhysical in listOf(false, true)) {
                for (sameInvocation in listOf(false, true)) {
                    val second = first.copy(
                        physicalAttemptIdHash = benchmarkHash(if (samePhysical) "physical-one" else "physical-two"),
                        invocationIdHash = benchmarkHash(if (sameInvocation) "invocation-one" else "invocation-two"),
                        requestIdHash = "d".repeat(64),
                        generationIdHash = "e".repeat(64),
                        servingRoute = first.servingRoute?.copy(responseIdHash = "e".repeat(64))
                    )
                    val rounds = if (separate) {
                        listOf(round(first), round(second))
                    } else {
                        listOf(round().copy(providerTimingObservations = listOf(first, second)))
                    }
                    val value = sample(rounds).copy(
                        physicalRequestIds = if (samePhysical) listOf("physical-one") else listOf("physical-one", "physical-two"),
                        invocationIds = if (sameInvocation) listOf("invocation-one") else listOf("invocation-one", "invocation-two")
                    )
                    val expected = !samePhysical || sameInvocation
                    assertEquals(expected, benchmarkServingRoutes(value).complete)
                    assertEquals(!expected, benchmarkServingRoutes(value).contradictory)
                    assertEquals(expected, benchmarkServingRouteFields(value).containsKey("observedProviderRoute"))
                }
            }
        }
    }

    @Test fun freshCanaryRouteChangesAndContradictionsInvalidateSetupReuse() {
        val original = benchmarkObservedSetupIdentity(listOf(sample()))
        val same = benchmarkObservedSetupIdentity(listOf(sample()))
        val different = benchmarkObservedSetupIdentity(listOf(sample(listOf(round(timing("OtherProvider"))))))
        assertFalse(benchmarkSetupIdentityChanged(original, same))
        assertTrue(benchmarkSetupIdentityChanged(original, different))
        val conflicting = benchmarkObservedSetupIdentity(listOf(sample(listOf(round(timing().copy(servingRoute = timing().servingRoute?.copy(status = ProviderServingRouteStatus.CONFLICTING)))))))
        assertTrue(benchmarkSetupIdentityChanged(emptyMap(), conflicting))
        assertFalse(benchmarkServingRoutes(sample(listOf(round(timing().copy(servingRoute = null))))).complete)
    }
}
