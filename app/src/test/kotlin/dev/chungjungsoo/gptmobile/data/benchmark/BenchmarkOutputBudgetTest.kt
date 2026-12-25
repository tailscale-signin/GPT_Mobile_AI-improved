package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterTopProvider
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkOutputBudgetTest {
    private val profile = PlatformV2(name = "Budget fixture", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "audit/visible-budget", openRouterRouting = "{}")

    private fun decision(profile: PlatformV2 = this.profile) = requireNotNull(benchmarkOutputBudget(profile, "speed", BENCHMARK_VISIBLE_ANSWER_POLICY))

    private fun cutoff(visible: Int = 0): BenchmarkSample {
        val failure = requireNotNull(benchmarkOutputBudgetFailure("length", visible, 768, 768))
        return BenchmarkSample("probe", "Visible answer", "speed", BenchmarkOutcome.PARTIAL, outputCharacters = visible, outputTokens = 768, estimatedTokens = false, outputTokenConfidence = "final_reported", reasoningTokens = 768, reasoningTokenConfidence = "final_reported", finishReason = "length", failureCategory = failure.code, failure = failure, terminalReceived = true, requestDispatched = true, requestAdmitted = true, providerHttpStatus = 200, cleanupReceipt = "not_required")
    }

    @Test fun historicalPoliciesAndSavedProfileCapsRemainSeparateFromTheNewPlan() {
        assertEquals(BENCHMARK_OUTPUT_FIXED_POLICY, benchmarkOutputBudgetPolicy(15))
        assertEquals(BENCHMARK_VISIBLE_ANSWER_POLICY, benchmarkOutputBudgetPolicy(16))
        assertNull(benchmarkOutputBudget(profile, "speed", BENCHMARK_OUTPUT_FIXED_POLICY))
        assertEquals(768, benchmarkProfile(profile, false).maxTokens)
        assertEquals(4096, benchmarkProfile(profile.copy(model = "openai/gpt-oss"), false).maxTokens)
        val saved = profile.copy(maxTokens = 1234, temperature = 0.6f, reasoning = true)
        assertNull(benchmarkRequestOutputBudget(saved, "speed", BenchmarkRequestContext(BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY)))
        assertEquals(saved.maxTokens, benchmarkProfile(saved, false, executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1, outputBudget = decision()).maxTokens)
        assertTrue(benchmarkProfile(saved, false, executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1).reasoning)
    }

    @Test fun mandatoryReasoningReservesVisibleSpaceWithinExactCatalogAndProfileCeilings() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(profile.model, contextLength = 8192, topProvider = OpenRouterTopProvider(maxCompletionTokens = 1800), supportedParameters = listOf("reasoning"), reasoning = OpenRouterReasoningCapabilities(mandatory = true, supportedEfforts = listOf("low", "high")))))
        val budget = decision(profile.copy(maxTokens = 1900, openRouterRouting = "{\"temperature\":0,\"stream\":true}"))
        assertEquals(880, budget.visibleAnswerReserveTokens)
        assertEquals(880, budget.reasoningReserveTokens)
        assertEquals(1760, budget.outputTokens)
        assertEquals(1800, budget.ceilingTokens)
        assertEquals(true, budget.reasoningMandatory)
        assertEquals(listOf("high", "low"), budget.advertisedReasoningEfforts)
        assertTrue(budget.feasible)
        val applied = benchmarkProfile(profile, false, outputBudget = budget)
        assertEquals(1760, applied.maxTokens)
        assertFalse(applied.reasoning)
        assertTrue(applied.openRouterRouting!!.contains("\"max_tokens\":1760"))
    }

    @Test fun unknownOrChangedProviderRouteDoesNotBorrowMandatoryReasoningHints() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(profile.model, topProvider = OpenRouterTopProvider(maxCompletionTokens = 1800), reasoning = OpenRouterReasoningCapabilities(mandatory = true))))
        val pinned = decision(profile.copy(openRouterRouting = "{\"provider\":{\"order\":[\"other\"]}}"))
        assertNull(pinned.reasoningMandatory)
        assertEquals(0, pinned.reasoningReserveTokens)
        assertEquals(4096, pinned.ceilingTokens)
        assertEquals(880, pinned.outputTokens)
        assertTrue(pinned.estimateBasis.contains("not measured"))
    }

    @Test fun configuredCeilingIsNeverRaisedAndRetainedBudgetIsReboundBeforeDispatch() {
        OpenRouterCatalogLimits.remember(emptyList())
        val restricted = profile.copy(maxTokens = 512)
        val plan = decision(restricted)
        assertEquals(512, plan.outputTokens)
        assertFalse(plan.feasible)
        assertEquals(512, decision(profile.copy(openRouterRouting = "{\"max_tokens\":512}")).ceilingTokens)
        assertThrows(BenchmarkUnsupportedConfigurationException::class.java) {
            benchmarkRequestOutputBudget(restricted, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = plan))
        }
        val valid = decision(profile.copy(maxTokens = 2048))
        val request = BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = valid)
        assertEquals(valid, benchmarkRequestOutputBudget(profile.copy(maxTokens = 2048), "speed", request))
        for (changed in listOf(profile.copy(maxTokens = 1024), profile.copy(maxTokens = 2048, model = "other/model"), profile.copy(maxTokens = 2048, openRouterRouting = "{\"provider\":{\"order\":[\"other\"]}}"))) {
            val failure = assertThrows(BenchmarkProviderFailureException::class.java) { benchmarkRequestOutputBudget(changed, "speed", request) }
            assertEquals("BENCHMARK_OUTPUT_BUDGET_IDENTITY_CHANGED", failure.errorCode)
        }
    }

    @Test fun retainedBudgetMustReserveBothVisibleAndReasoningTokensBeforeDispatch() {
        OpenRouterCatalogLimits.remember(emptyList())
        val configured = profile.copy(maxTokens = 2048)
        val plan = decision(configured)
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(plan, cutoff()))
        assertEquals(adjusted, benchmarkRequestOutputBudget(configured, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = adjusted)))
        for (invalid in listOf(plan.copy(reasoningReserveTokens = -1), plan.copy(reasoningReserveTokens = 1), plan.copy(reasoningReserveTokens = Int.MAX_VALUE))) {
            assertFalse(invalid.feasible)
            val error = assertThrows(BenchmarkProviderFailureException::class.java) {
                benchmarkRequestOutputBudget(configured, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = invalid))
            }
            assertEquals("BENCHMARK_OUTPUT_BUDGET_IDENTITY_CHANGED", error.errorCode)
            assertNull(benchmarkObservedOutputBudget(invalid, cutoff()))
        }
    }

    @Test fun retainedBudgetCannotDropAdvertisedMandatoryReasoningReserve() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(profile.model, topProvider = OpenRouterTopProvider(maxCompletionTokens = 1800), reasoning = OpenRouterReasoningCapabilities(mandatory = true))))
        val plan = decision()
        assertTrue(plan.reasoningReserveTokens > 0)
        val reduced = plan.copy(reasoningReserveTokens = 0)
        assertFalse(reduced.feasible)
        val error = assertThrows(BenchmarkProviderFailureException::class.java) {
            benchmarkRequestOutputBudget(profile, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = reduced))
        }
        assertEquals("BENCHMARK_OUTPUT_BUDGET_IDENTITY_CHANGED", error.errorCode)
    }

    @Test fun mandatoryReasoningCannotQualifyAVisibleOnlyCeiling() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(profile.model, topProvider = OpenRouterTopProvider(maxCompletionTokens = 1800), reasoning = OpenRouterReasoningCapabilities(mandatory = true))))
        val restricted = profile.copy(maxTokens = 880)
        val plan = decision(restricted)
        assertEquals(true, plan.reasoningMandatory)
        assertEquals(880, plan.visibleAnswerReserveTokens)
        assertEquals(0, plan.reasoningReserveTokens)
        assertFalse(plan.feasible)
        assertThrows(BenchmarkUnsupportedConfigurationException::class.java) {
            benchmarkRequestOutputBudget(restricted, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = plan))
        }
        assertTrue(decision(profile.copy(maxTokens = 881)).feasible)
        OpenRouterCatalogLimits.remember(emptyList())
        assertTrue(decision(restricted).feasible)
    }

    @Test fun retainedPlanCannotChangeAdvertisedReasoningClassification() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(profile.model, topProvider = OpenRouterTopProvider(maxCompletionTokens = 1800), reasoning = OpenRouterReasoningCapabilities(mandatory = true))))
        val plan = decision()
        for (classification in listOf(null, false)) {
            val altered = plan.copy(reasoningMandatory = classification)
            val error = assertThrows(BenchmarkProviderFailureException::class.java) {
                benchmarkRequestOutputBudget(profile, "speed", BenchmarkRequestContext(outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY, outputBudget = altered))
            }
            assertEquals("BENCHMARK_OUTPUT_BUDGET_IDENTITY_CHANGED", error.errorCode)
        }
    }

    @Test fun oneReadinessAdjustmentUsesFinalReportedReasoningAndRetainsOriginalIdentity() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision(profile.copy(maxTokens = 1800))
        val original = cutoff().copy(attemptId = "original-attempt")
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(plan, original))
        assertEquals(1648, adjusted.outputTokens)
        assertEquals(880, adjusted.previousOutputTokens)
        assertEquals(768, adjusted.reasoningReserveTokens)
        assertEquals("original-attempt", adjusted.sourceProbeId)
        assertEquals(plan.binding, adjusted.binding)
        assertEquals(768, original.outputTokens)
        assertNull(benchmarkObservedOutputBudget(adjusted, original))
        assertNull(benchmarkObservedOutputBudget(plan, original.copy(reasoningTokenConfidence = "estimated")))
        assertNull(benchmarkObservedOutputBudget(plan, original.copy(reasoningTokens = null)))
        assertNull(benchmarkObservedOutputBudget(plan.copy(ceilingTokens = plan.outputTokens), original))
        assertNull(benchmarkObservedOutputBudget(plan.copy(ceilingTokens = 1600), original))
    }

    @Test fun subsequentAdjustmentsRequireNewRetiredEvidenceAndNeverExceedTheCap() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val first = cutoff().copy(attemptId = "one", reasoningTokens = 880, outputTokens = 880)
        val second = first.copy(attemptId = "two", reasoningTokens = 1760, outputTokens = 1760)
        val third = first.copy(attemptId = "three", reasoningTokens = 2640, outputTokens = 2640)
        val a = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        assertEquals(1760, a.outputTokens)
        assertNull(benchmarkObservedOutputBudget(a, first, 2))
        assertNull(benchmarkObservedOutputBudget(a, second.copy(terminalReceived = false), 2))
        assertNull(benchmarkObservedOutputBudget(a.copy(ceilingTokens = 2048), second, 2))
        val b = requireNotNull(benchmarkObservedOutputBudget(a, second, 2))
        assertEquals(2640, b.outputTokens)
        val c = requireNotNull(benchmarkObservedOutputBudget(b, third, 3))
        assertEquals(4096, c.outputTokens)
        assertEquals(2640, c.reasoningReserveTokens)
        assertNull(benchmarkObservedOutputBudget(c, third.copy(attemptId = "four"), 4))
    }

    @Test fun nonAdjacentReplayedProbeCannotAuthorizeAnotherAdjustment() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val first = cutoff().copy(attemptId = "one", reasoningTokens = 880, outputTokens = 880)
        val second = first.copy(attemptId = "two", reasoningTokens = 1760, outputTokens = 1760)
        val a = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        val b = requireNotNull(benchmarkObservedOutputBudget(a, second, 2))
        val replay = first.copy(reasoningTokens = 2640, outputTokens = 2640)
        assertNull(benchmarkObservedOutputBudget(b, replay, 3, setOf("one", "two")))
        assertNotNull(benchmarkObservedOutputBudget(b, replay.copy(attemptId = "three"), 3, setOf("one", "two")))
    }

    @Test fun reusedPhysicalEvidenceCannotQualifyAnotherReadinessStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val first = cutoff().copy(
            attemptId = "first",
            physicalRequestIds = listOf("request-one"),
            reasoningTokens = 880,
            outputTokens = 880
        )
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        val fresh = first.copy(attemptId = "second", reasoningTokens = 1760, outputTokens = 1760)
        val prior = first.readinessPhysicalIdentities()
        assertNull(benchmarkObservedOutputBudget(adjusted, fresh, 2, priorPhysicalIdentities = prior))
        assertNotNull(
            benchmarkObservedOutputBudget(adjusted, fresh.copy(physicalRequestIds = listOf("request-two")), 2, priorPhysicalIdentities = prior)
        )
        assertNull(benchmarkObservedOutputBudget(initial, first.copy(physicalRequestIds = listOf("request-one", "request-two"))))
        assertNull(benchmarkObservedOutputBudget(initial, first.copy(physicalRequestIds = listOf(""))))
        assertNotNull(benchmarkObservedOutputBudget(initial, first.copy(physicalRequestIds = listOf("request-one", "request-one"))))
        assertNotNull(benchmarkObservedOutputBudget(initial, first.copy(physicalRequestIds = emptyList())))

        val control = BenchmarkReasoningControlEvidence(
            invocationIdHash = "invocation",
            physicalAttemptIdHash = "admission-one",
            requestIdHash = null,
            generationIdHash = null,
            disableRequested = false,
            transmittedControl = null,
            transmitsDisable = false,
            providerSupport = "UNVERIFIED",
            requestedMode = null,
            configuredProfileReasoning = null,
            serializedControls = buildJsonObject {},
            profileRevision = null
        )
        val round = BenchmarkRoundMetrics(1, 10, 880, false, "length", true, reasoningControls = listOf(control))
        val admitted = first.copy(physicalRequestIds = emptyList(), rounds = listOf(round))
        val next = fresh.copy(
            physicalRequestIds = listOf("request-two"),
            rounds = listOf(round.copy(outputTokens = 1760))
        )
        val earlier = admitted.readinessPhysicalIdentities()
        assertNull(benchmarkObservedOutputBudget(adjusted, next, 2, priorPhysicalIdentities = earlier))
        val distinct = next.copy(rounds = listOf(round.copy(outputTokens = 1760, reasoningControls = listOf(control.copy(physicalAttemptIdHash = benchmarkRequestIdentityHash("request-two"), invocationIdHash = "invocation-two")))))
        assertNotNull(benchmarkObservedOutputBudget(adjusted, distinct, 2, priorPhysicalIdentities = earlier))
        assertTrue(("request" to "request-one") in prior)
        assertTrue(("admission" to requireNotNull(benchmarkRequestIdentityHash("request-one"))) in prior)
        assertEquals(setOf("admission" to "admission-one", "invocation" to "invocation"), earlier)
    }

    @Test fun cacheInvocationAliasesCannotAuthorizeIndependentReadinessCalibration() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val shared = requireNotNull(benchmarkRequestIdentityHash("cache-one"))
        val distinct = requireNotNull(benchmarkRequestIdentityHash("cache-two"))
        val first = cutoff().copy(
            attemptId = "first-cache",
            physicalRequestIds = listOf("physical-one"),
            reasoningTokens = 880,
            outputTokens = 880,
            rounds = listOf(
                BenchmarkRoundMetrics(
                    0,
                    10,
                    880,
                    false,
                    "length",
                    true,
                    cacheObservations = listOf(
                        BenchmarkCacheObservation(shared, 10, "intermediate"),
                        BenchmarkCacheObservation(shared, 10, "final")
                    )
                )
            )
        )
        val prior = first.readinessPhysicalIdentities()
        assertTrue(("invocation" to shared) in prior)
        assertFalse(first.readinessTransportAmbiguous())
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        val next = first.copy(
            attemptId = "second-cache",
            physicalRequestIds = listOf("physical-two"),
            reasoningTokens = 1760,
            outputTokens = 1760,
            rounds = listOf(first.rounds.single().copy(outputTokens = 1760))
        )
        assertNull(benchmarkObservedOutputBudget(adjusted, next, 2, priorPhysicalIdentities = prior))
        fun withCache(vararg identities: String?) = next.copy(
            rounds = listOf(
                next.rounds.single().copy(
                    cacheObservations = identities.map { BenchmarkCacheObservation(it, 10, "final") }
                )
            )
        )
        assertNotNull(benchmarkObservedOutputBudget(adjusted, withCache(distinct), 2, priorPhysicalIdentities = prior))
        assertTrue(withCache(shared, distinct).readinessTransportAmbiguous())
        assertNull(benchmarkObservedOutputBudget(adjusted, withCache(shared, distinct), 2, priorPhysicalIdentities = prior))
        assertNull(
            benchmarkObservedOutputBudget(adjusted, withCache(null).copy(invocationIds = listOf("cache-one")), 2, priorPhysicalIdentities = prior)
        )
        assertFalse(withCache(null, "").readinessPhysicalIdentities().any { it.first == "invocation" })
        assertFalse(withCache(distinct).copy(invocationIds = listOf("cache-two")).readinessTransportAmbiguous())
        assertTrue(withCache(distinct).copy(invocationIds = listOf("cache-one")).readinessTransportAmbiguous())
    }

    @Test fun logicalAndCrossProjectionIdentitiesCannotQualifyAnotherReadinessStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val first = cutoff().copy(
            attemptId = "first",
            logicalRequestId = "logical-one",
            physicalRequestIds = listOf("physical-one"),
            invocationIds = listOf("invocation-one"),
            reasoningTokens = 880,
            outputTokens = 880
        )
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        val prior = first.readinessPhysicalIdentities()
        val second = first.copy(
            attemptId = "second",
            logicalRequestId = "logical-two",
            physicalRequestIds = listOf("physical-two"),
            invocationIds = listOf("invocation-two"),
            reasoningTokens = 1760,
            outputTokens = 1760
        )
        assertNotNull(benchmarkObservedOutputBudget(adjusted, second, 2, priorPhysicalIdentities = prior))
        assertNull(benchmarkObservedOutputBudget(adjusted, second.copy(logicalRequestId = "logical-one"), 2, priorPhysicalIdentities = prior))
        assertNull(benchmarkObservedOutputBudget(adjusted, second.copy(invocationIds = first.invocationIds), 2, priorPhysicalIdentities = prior))
        val control = BenchmarkReasoningControlEvidence(
            invocationIdHash = benchmarkRequestIdentityHash("invocation-two"),
            physicalAttemptIdHash = benchmarkRequestIdentityHash("physical-one"),
            requestIdHash = "provider-request",
            generationIdHash = "provider-generation",
            disableRequested = false,
            transmittedControl = null,
            transmitsDisable = false,
            providerSupport = "UNVERIFIED",
            requestedMode = null,
            configuredProfileReasoning = null,
            serializedControls = buildJsonObject {},
            profileRevision = null
        )
        val round = BenchmarkRoundMetrics(1, 10, 1760, false, "length", true, reasoningControls = listOf(control))
        val projected = second.copy(physicalRequestIds = emptyList(), rounds = listOf(round))
        assertNull(benchmarkObservedOutputBudget(adjusted, projected, 2, priorPhysicalIdentities = prior))
        val distinctControl = control.copy(
            physicalAttemptIdHash = benchmarkRequestIdentityHash("physical-two"),
            invocationIdHash = benchmarkRequestIdentityHash("invocation-one")
        )
        val replayedInvocation = projected.copy(
            invocationIds = emptyList(),
            rounds = listOf(round.copy(reasoningControls = listOf(distinctControl)))
        )
        assertNull(benchmarkObservedOutputBudget(adjusted, replayedInvocation, 2, priorPhysicalIdentities = prior))
        val thirdControl = control.copy(
            physicalAttemptIdHash = benchmarkRequestIdentityHash("physical-two"),
            invocationIdHash = benchmarkRequestIdentityHash("invocation-two")
        )
        val thirdStage = projected.copy(
            rounds = listOf(round.copy(reasoningControls = listOf(thirdControl)))
        )
        assertNotNull(benchmarkObservedOutputBudget(adjusted, thirdStage, 2, priorPhysicalIdentities = prior))
    }

    @Test fun transportReceiptAliasesCannotQualifyAnotherReadinessStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val initial = decision()
        val timing = BenchmarkProviderTimingReceipt("inv-one", "provider-one", "gen-one", 1, 2, 3, 200)
        val first = cutoff().copy(
            attemptId = "first",
            physicalRequestIds = listOf("physical-one"),
            reasoningTokens = 880,
            outputTokens = 880,
            providerRequestIdHash = "provider-one",
            rounds = listOf(
                BenchmarkRoundMetrics(0, 10, 880, false, "length", true, providerTimingObservations = listOf(timing, timing))
            )
        )
        val adjusted = requireNotNull(benchmarkObservedOutputBudget(initial, first))
        val prior = first.readinessPhysicalIdentities()
        val second = cutoff().copy(
            attemptId = "second",
            physicalRequestIds = listOf("physical-two"),
            reasoningTokens = 1760,
            outputTokens = 1760
        )
        assertTrue(("provider-request" to "provider-one") in prior)
        assertTrue(("provider-generation" to "gen-one") in prior)
        assertTrue(("invocation" to "inv-one") in prior)
        assertNull(
            benchmarkObservedOutputBudget(adjusted, second.copy(providerRequestIdHash = "provider-one"), 2, priorPhysicalIdentities = prior)
        )
        val independent = timing.copy(invocationIdHash = "inv-two", requestIdHash = "provider-two", generationIdHash = "gen-two")
        val aliases = listOf(
            independent.copy(invocationIdHash = "inv-one"),
            independent.copy(requestIdHash = "provider-one"),
            independent.copy(generationIdHash = "gen-one")
        )
        fun withTiming(receipt: BenchmarkProviderTimingReceipt) = second.copy(
            rounds = listOf(
                BenchmarkRoundMetrics(0, 10, 1760, false, "length", true, providerTimingObservations = listOf(receipt))
            )
        )
        aliases.forEach { receipt ->
            assertNull(benchmarkObservedOutputBudget(adjusted, withTiming(receipt), 2, priorPhysicalIdentities = prior))
        }
        assertNotNull(benchmarkObservedOutputBudget(adjusted, withTiming(independent), 2, priorPhysicalIdentities = prior))
        assertNotNull(benchmarkObservedOutputBudget(adjusted, second, 2, priorPhysicalIdentities = prior))
    }

    @Test fun conflictingTransportWithinOneRoundCannotCalibrateReasoningDebt() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val timing = BenchmarkProviderTimingReceipt("inv", "request", "generation", 1, 2, 3, 200)
        val round = BenchmarkRoundMetrics(
            0,
            10,
            768,
            false,
            "length",
            true,
            providerTimingObservations = listOf(timing, timing)
        )
        val sample = cutoff().copy(providerRequestIdHash = "request", rounds = listOf(round))
        assertNotNull(benchmarkObservedOutputBudget(plan, sample))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(providerRequestIdHash = "foreign")))
        val conflicts = listOf(
            timing.copy(invocationIdHash = "other"),
            timing.copy(requestIdHash = "other"),
            timing.copy(generationIdHash = "other")
        )
        for (conflict in conflicts) {
            val mixed = round.copy(providerTimingObservations = listOf(timing, conflict))
            assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(mixed))))
        }
        assertNull(
            benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(providerTimingTruncated = true))))
        )
        val absent = round.copy(providerTimingObservations = emptyList())
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(absent))))
    }

    @Test fun contradictoryTransportStatusCannotCalibrateReasoningDebt() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val timing = BenchmarkProviderTimingReceipt("inv", "request", "generation", 1, 2, 3, 200)
        val round = BenchmarkRoundMetrics(0, 10, 768, false, "length", true, providerTimingObservations = listOf(timing))
        val sample = cutoff().copy(providerRequestIdHash = "request", rounds = listOf(round))
        assertNotNull(benchmarkObservedOutputBudget(plan, sample))
        for (status in listOf(0, 201, 302, 401, 429, 500)) {
            val conflicting = round.copy(providerTimingObservations = listOf(timing.copy(httpStatus = status)))
            assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(conflicting))))
        }
        val mixed = round.copy(providerTimingObservations = listOf(timing, timing.copy(httpStatus = 201)))
        assertTrue(sample.copy(providerHttpStatus = null, rounds = listOf(mixed)).readinessTransportAmbiguous())
        val rejected = round.copy(providerTimingObservations = listOf(timing.copy(httpStatus = 429)))
        assertTrue(sample.copy(providerHttpStatus = null, rounds = listOf(rejected)).readinessTransportAmbiguous())
        val missing = round.copy(providerTimingObservations = listOf(timing.copy(httpStatus = null)))
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(missing))))
        assertFalse(sample.copy(providerHttpStatus = null).readinessTransportAmbiguous())
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(round = -1)))))
    }

    @Test fun contradictoryAdmissionProjectionCannotCalibrateAReadinessBudget() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val control = BenchmarkReasoningControlEvidence(
            invocationIdHash = null,
            physicalAttemptIdHash = benchmarkRequestIdentityHash("physical-one"),
            requestIdHash = null,
            generationIdHash = null,
            disableRequested = false,
            transmittedControl = null,
            transmitsDisable = false,
            providerSupport = "UNVERIFIED",
            requestedMode = null,
            configuredProfileReasoning = null,
            serializedControls = buildJsonObject {},
            profileRevision = null
        )
        val round = BenchmarkRoundMetrics(0, 10, 768, false, "length", true, reasoningControls = listOf(control))
        val sample = cutoff().copy(physicalRequestIds = listOf("physical-one"), rounds = listOf(round))
        assertNotNull(benchmarkObservedOutputBudget(plan, sample))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(physicalRequestIds = listOf("physical-two"))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(physicalRequestIds = listOf("x".repeat(257)))))
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(physicalRequestIds = emptyList())))
    }

    @Test fun multiRoundOrUnfinishedReasoningUsageCannotQualifyASingleGenerationBudget() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val sample = cutoff()
        val round = BenchmarkRoundMetrics(1, 10, 768, false, "length", true)
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round, round.copy(round = 2)))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(terminalReceived = false)))))
    }

    @Test fun emptyAndPartialTerminationsHaveTypedCauseAndNeverPromiseAutomaticContinuation() {
        for (visible in listOf(0, 400)) {
            val sample = cutoff(visible)
            val failure = requireNotNull(sample.failure)
            assertEquals(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, failure.code)
            assertEquals(BenchmarkFailureScope.REQUEST, failure.failureScope)
            assertEquals(JsonPrimitive(false), failure.providerFailureDetails?.get("continuation_scheduled"))
            assertEquals(JsonPrimitive(visible > 0), failure.providerFailureDetails?.get("visible_output"))
            assertTrue(failure.message.contains("no automatic continuation is scheduled"))
            assertFalse(failure.retryable)
            assertEquals(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, sample.recoveryAction())
            assertEquals(BenchmarkRecoveryAction.STOP_PROFILE, sample.recoveryAction(false))
        }
        assertNull(benchmarkOutputBudgetFailure("stop", 0, 768, 768))
        assertNull(benchmarkOutputBudgetFailure(null, 400, null, null))
    }

    @Test fun unknownOwnershipAdmissionRejectionAndUserStopsNeverAuthorizeAReadinessRetry() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val original = cutoff()
        val negatives = listOf(
            original.copy(terminalReceived = false), original.copy(terminalReceived = null),
            original.copy(requestDispatched = false), original.copy(requestAdmitted = false),
            original.copy(providerHttpStatus = null), original.copy(providerHttpStatus = 401),
            original.copy(failure = BenchmarkFailure("AUTHENTICATION_FAILED", "provider_request", "Authentication failed")),
            original.copy(reconnectAttempts = 1),
            original.copy(runtimeExecutions = listOf(RuntimeExecutionReceipt(runtimeRequestId = "native", nativeEntered = true, nativeReturned = true, terminalKind = "length"))),
            original.copy(cleanupReceipt = "cleanup_unconfirmed_local_blocked"),
            original.copy(gatewayJobIdHash = "pending-job"), original.copy(toolCalls = 1),
            original.copy(failure = original.failure!!.copy(providerFailureDetails = buildJsonObject { put("requires_reconciliation", true) })),
            original.copy(failure = original.failure!!.copy(providerFailureDetails = buildJsonObject { put("remote_acceptance", "UNKNOWN") }))
        )
        assertNotNull(benchmarkObservedOutputBudget(plan, original))
        for (sample in negatives) {
            assertFalse(sample.remoteOutputBudgetRetired())
            assertNull(benchmarkObservedOutputBudget(plan, sample))
            assertTrue(sample.recoveryAction() in setOf(BenchmarkRecoveryAction.STOP_PROFILE, BenchmarkRecoveryAction.STOP_BATCH, BenchmarkRecoveryAction.QUARANTINE_RUNTIME))
        }
        assertEquals(BenchmarkRecoveryAction.HONOR_USER_STOP, original.copy(outcome = BenchmarkOutcome.CANCELED).recoveryAction())
        assertEquals(BenchmarkRecoveryAction.STOP_PROFILE, original.copy(outcome = BenchmarkOutcome.QUOTA_BLOCKED).recoveryAction())
        assertNull(benchmarkObservedOutputBudget(plan, original.copy(outcome = BenchmarkOutcome.CANCELED)))
        assertNull(benchmarkObservedOutputBudget(plan, original.copy(outcome = BenchmarkOutcome.QUOTA_BLOCKED)))
    }

    @Test fun contradictoryOutputEnvelopeAndNonCutoffTerminalCannotQualifyAnotherStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val sample = cutoff().copy(
            outputBudgetPolicy = plan.policy,
            requestedOutputTokens = plan.outputTokens,
            effectiveRequestOutputTokens = plan.outputTokens
        )
        assertNotNull(benchmarkObservedOutputBudget(plan, sample))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(outputBudgetPolicy = BENCHMARK_OUTPUT_FIXED_POLICY)))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(effectiveRequestOutputTokens = plan.outputTokens - 1)))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(effectiveRequestOutputTokens = plan.outputTokens + 1)))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(effectiveRequestOutputTokens = null, requestedOutputTokens = plan.outputTokens - 1)))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(finishReason = "stop")))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(finishReason = null)))
    }

    @Test fun contradictorySingleRoundReasoningCannotQualifyAnotherStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val sample = cutoff()
        val round = BenchmarkRoundMetrics(
            1,
            10,
            768,
            false,
            "length",
            true,
            reasoningTokens = 768,
            reasoningTokenConfidence = "final_reported"
        )
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(reasoningTokens = plan.outputTokens + 1)))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(reasoningTokens = 767)))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(reasoningTokens = null)))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(finishReason = "stop")))))
    }

    @Test fun contradictoryFinalUsageAndBlankProbeIdentityCannotQualifyAnotherStage() {
        OpenRouterCatalogLimits.remember(emptyList())
        val plan = decision()
        val sample = cutoff()
        assertNotNull(benchmarkObservedOutputBudget(plan, sample))
        val missing = sample.copy(
            outputTokens = 0,
            estimatedTokens = true,
            outputTokenConfidence = "unknown",
            outputTokenSource = "unknown",
            failure = benchmarkOutputBudgetFailure("length", 0, 768, null)
        )
        assertNotNull(benchmarkObservedOutputBudget(plan, missing))
        for (invalid in listOf(-1, 0, 767, plan.outputTokens + 1)) {
            assertNull(benchmarkObservedOutputBudget(plan, sample.copy(outputTokens = invalid)))
        }
        assertNull(benchmarkObservedOutputBudget(plan, missing.copy(outputTokenConfidence = "final_reported")))
        assertNull(benchmarkObservedOutputBudget(plan, missing.copy(estimatedTokens = false)))
        val round = BenchmarkRoundMetrics(1, 10, 768, false, "length", true, outputTokenConfidence = "final_reported")
        assertNotNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round))))
        assertNotNull(benchmarkObservedOutputBudget(plan, missing.copy(rounds = listOf(round))))
        for (invalid in listOf(-1, 0, 767, plan.outputTokens + 1)) {
            val rounds = listOf(round.copy(outputTokens = invalid))
            assertNull(benchmarkObservedOutputBudget(plan, missing.copy(rounds = rounds)))
        }
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(rounds = listOf(round.copy(outputTokens = 769)))))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(attemptId = "")))
        assertNull(benchmarkObservedOutputBudget(plan, sample.copy(attemptId = " ")))
    }

    @Test fun ordinaryWordCountFailureCannotIncreaseTheBudget() {
        val shortButComplete = cutoff(900).copy(outcome = BenchmarkOutcome.FAILED, failureCategory = "MODEL_QUALITY", failure = BenchmarkFailure("MODEL_QUALITY", "validation", "165 words; requires 180–220"), finishReason = "stop")
        assertNull(benchmarkObservedOutputBudget(decision(), shortButComplete))
        assertEquals(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, shortButComplete.recoveryAction())
    }
}
