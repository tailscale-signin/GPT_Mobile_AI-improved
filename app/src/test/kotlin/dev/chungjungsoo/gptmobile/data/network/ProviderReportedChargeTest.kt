package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderReportedChargeTest {
    private val physical = providerObservationHash("physical-a")
    private val nextPhysical = providerObservationHash("physical-b")
    private fun route(id: String = "gen-a", provider: String = "Provider A") = requireNotNull(
        ProviderServingRouteCollector().apply {
            observe("https://openrouter.ai/api/v1/chat/completions", 200, id, provider)
        }.snapshot()
    )
    private fun value(amount: String) = JsonPrimitive(amount)

    @Test fun headerDoesNotInventAModelOrOverrideTheServingModel() {
        val header = openRouterHeaderChunk("gen-a", "MISS")
        assertNull(header.model)
        assertEquals("MISS", header.cacheStatus)
        val observer = ProviderReportedChargeObserver()
        assertNull(observer.observe(physical, null, header.id, header.model, false, null))
        val charge = requireNotNull(observer.observe(physical, route(), "gen-a", "vendor/model-v2", true, value("0.0001")))
        assertNull(charge.validationProblem(physical))
        assertEquals("vendor/model-v2", charge.reportedModel)
        assertEquals("reported_model_conflict", observer.observe(physical, route(), "gen-a", "vendor/different", true, value("0.0001"))?.issue)
    }

    @Test fun exactDecimalAndZeroAreRetainedWithoutAddingUpstreamComponents() {
        val receipt = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0.000000012345678901"), value("0.000000003")))
        assertEquals("0.000000012345678901", receipt.amount)
        assertEquals("0.000000003", receipt.upstreamInferenceCost)
        assertEquals("USD", receipt.currency)
        assertEquals(OPENROUTER_REPORTED_CHARGE_SOURCE, receipt.source)
        assertEquals(physical, receipt.physicalAttemptIdHash)
        assertEquals(providerObservationHash("gen-a"), receipt.generationIdHash)
        assertTrue(receipt.finalObservation)
        assertNull(receipt.issue)
        assertEquals("0", providerChargeDecimal("0.000000"))
        assertEquals("0", providerChargeDecimal("0e-24"))
    }

    @Test fun canonicalMoneyRoundTripsAtMagnitudeAndScaleBounds() {
        for (input in listOf("1234567890123456789012345678901234567891e18", "1e-24", "1e18", "100.000", "0.0000012300", "0")) {
            val canonical = requireNotNull(providerChargeDecimal(input))
            assertEquals(canonical, providerChargeDecimal(canonical))
        }
        for (input in listOf("1e-25", "1e19", "12345678901234567890123456789012345678901", "-0.01", "NaN", "Infinity", "1e999999999", " 0.1", "0.1 ")) {
            assertNull(input, providerChargeDecimal(input))
        }
    }

    @Test fun configuredCompatibleServersCannotSupplyOpenRouterChargeAuthority() {
        for (endpoint in listOf("https://gateway.example/api/v1/chat/completions", "https://openrouter.ai.evil.example/api/v1/chat/completions", "http://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai:444/api/v1/chat/completions", "https://openrouter.ai/api/v1/other")) {
            val collector = ProviderServingRouteCollector().apply { observe(endpoint, 200, "gen-a", "Provider A") }
            assertNull(collector.snapshot())
            assertNull(ProviderReportedChargeObserver().observe(physical, collector.snapshot(), "gen-a", "vendor/model", true, value("1")))
        }
        val foreign = route().copy(source = "configured-provider-name")
        assertNull(ProviderReportedChargeObserver().observe(physical, foreign, "gen-a", "vendor/model", true, value("1")))
    }

    @Test fun aMissingPhysicalIdentityCannotBorrowEarlierAuthorityOrFinality() {
        val observer = ProviderReportedChargeObserver()
        assertNotNull(observer.observe(physical, route(), "gen-a", "vendor/model", true, value("1")))
        assertNull(observer.observe(null, null, null, null, true, value("9")))
        assertNull(observer.observe(physical, null, null, null, false, value("9")))
        val rebound = requireNotNull(observer.observe(physical, route(), "gen-a", "vendor/model", false, value("2")))
        assertFalse(rebound.finalObservation)
        assertEquals("2", rebound.amount)
    }

    @Test fun invalidPhysicalIdentityAlsoClearsUnboundAttemptState() {
        val observer = ProviderReportedChargeObserver()
        observer.observe(physical, route(), "gen-a", "vendor/model", true, value("1"))
        assertNull(observer.observe("untrusted-id", null, null, null, true, value("9")))
        assertNull(observer.observe(physical, null, null, null, true, value("9")))
    }

    @Test fun aForeignRouteSourceTaintsTheAttemptAndCannotBeClearedByMissingMetadata() {
        val observer = ProviderReportedChargeObserver()
        val initial = requireNotNull(observer.observe(physical, route(), "gen-a", "vendor/model", true, value("1")))
        val conflict = requireNotNull(observer.observe(physical, route().copy(source = "gateway-field"), null, null, false, null))
        assertEquals("serving_route_source_conflict", conflict.issue)
        assertEquals(initial.amount, conflict.amount)
        val retained = requireNotNull(observer.observe(physical, null, null, null, true, value("999")))
        assertEquals("serving_route_source_conflict", retained.issue)
        assertEquals("1", retained.amount)
        val fresh = requireNotNull(observer.observe(nextPhysical, route("gen-b"), "gen-b", "vendor/other", true, value("2")))
        assertNull(fresh.issue)
        assertEquals("2", fresh.amount)
    }

    @Test fun aNewPhysicalAttemptCannotInheritThePreviousFinishOrModel() {
        val observer = ProviderReportedChargeObserver()
        observer.observe(physical, route(), "gen-a", "vendor/model", true, value("1"))
        assertNull(observer.observe(nextPhysical, null, null, null, false, value("2")))
        val partial = requireNotNull(observer.observe(nextPhysical, route("gen-b"), "gen-b", null, false, value("2")))
        assertFalse(partial.finalObservation)
        assertEquals("reported_model_missing", partial.issue)
        val complete = requireNotNull(observer.observe(nextPhysical, null, null, "vendor/other", true, value("2")))
        assertTrue(complete.finalObservation)
        assertNull(complete.issue)
        assertEquals(nextPhysical, complete.physicalAttemptIdHash)
        assertEquals("vendor/other", complete.reportedModel)
    }

    @Test fun aLaterFinishDoesNotPromoteAnEarlierInterimAmount() {
        val observer = ProviderReportedChargeObserver()
        val interim = requireNotNull(observer.observe(physical, route(), "gen-a", "vendor/model", false, value("0.1")))
        assertFalse(interim.finalObservation)
        val finishOnly = requireNotNull(observer.observe(physical, null, null, null, true, null))
        assertFalse(finishOnly.finalObservation)
        assertEquals(interim, finishOnly)
        val finalUsage = requireNotNull(observer.observe(physical, null, null, null, false, value("0.2")))
        assertTrue(finalUsage.finalObservation)
        assertEquals("0.2", finalUsage.amount)
        assertEquals(finalUsage, observer.observe(physical, null, null, null, false, value("0.200")))
    }

    @Test fun lateModelGenerationAndRouteContradictionsInvalidateExistingReceipts() {
        val modelObserver = ProviderReportedChargeObserver()
        modelObserver.observe(physical, route(), "gen-a", "vendor/model", true, value("1"))
        assertEquals("reported_model_conflict", modelObserver.observe(physical, null, null, "vendor/different", false, null)?.issue)
        assertEquals("reported_model_conflict", modelObserver.observe(physical, null, null, null, false, null)?.issue)
        val generationObserver = ProviderReportedChargeObserver()
        generationObserver.observe(physical, route(), "gen-a", "vendor/model", true, value("1"))
        assertEquals("generation_identity_conflict", generationObserver.observe(physical, null, "gen-b", null, false, null)?.issue)
        val routeObserver = ProviderReportedChargeObserver()
        routeObserver.observe(physical, route(), "gen-a", "vendor/model", true, value("1"))
        assertEquals("serving_route_conflict", routeObserver.observe(physical, route(provider = "Provider B"), null, null, false, null)?.issue)
    }

    @Test fun missingOrInvalidAmountsDoNotBecomeZeroCharges() {
        val observer = ProviderReportedChargeObserver()
        assertNull(observer.observe(physical, route(), "gen-a", "vendor/model", true, null))
        val malformed = requireNotNull(observer.observe(physical, null, null, null, true, JsonNull))
        assertNull(malformed.amount)
        assertEquals("charge_amount_invalid", malformed.issue)
    }

    @Test fun invocationCaptureKeepsExactMoneyAndDeduplicatesFinalFrames() {
        val ledger = ProviderReportedChargeLedger()
        val receipt = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0.000000012345678901"), value("0.8")))
        repeat(3) { ledger.accept(receipt, true, setOf(physical)) }
        val evidence = ledger.evidence(listOf("physical-a"))
        assertEquals("COMPLETE", evidence.status)
        assertEquals(1, evidence.finalReportedRequests)
        assertEquals("0.000000012345678901", evidence.completeTotal)
        assertEquals("0.8", evidence.receipts.single().upstreamInferenceCost)
        val restored = Json.decodeFromString<ProviderReportedChargeEvidence>(Json.encodeToString(evidence))
        assertEquals(evidence, restored)
        assertEquals("not_observed", restored.invoiceEvidence)
    }

    @Test fun invocationRetriesRequireEveryAttemptWithoutPromotingInterimOrMissingMoney() {
        val ledger = ProviderReportedChargeLedger()
        val first = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0.1")))
        ledger.accept(first, true)
        assertEquals("PARTIAL", ledger.evidence(listOf("physical-a", "physical-b")).status)
        assertNull(ledger.evidence(listOf("physical-a", "physical-b")).completeTotal)
        val second = first.copy(physicalAttemptIdHash = nextPhysical, generationIdHash = providerObservationHash("gen-b"), amount = "0.3", finalObservation = false)
        ledger.accept(second, false)
        assertEquals("0.1", ledger.evidence(listOf("physical-a", "physical-b")).observedSubtotal)
        ledger.accept(second.copy(finalObservation = true), true)
        assertEquals("0.4", ledger.evidence(listOf("physical-a", "physical-b")).completeTotal)
        assertNull(ledger.evidence(listOf("physical-a", "physical-b", null)).completeTotal)
    }

    @Test fun invocationCaptureRejectsGenerationReplaysAndContradictoryFinalReceipts() {
        val first = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0.1")))
        val conflicting = ProviderReportedChargeLedger()
        conflicting.accept(first, true)
        conflicting.accept(first.copy(amount = "0.2"), true)
        assertEquals("CONFLICTING", conflicting.evidence(listOf("physical-a")).status)
        assertNull(conflicting.evidence(listOf("physical-a")).observedSubtotal)
        val replayed = ProviderReportedChargeLedger()
        replayed.accept(first, true)
        replayed.accept(first.copy(physicalAttemptIdHash = nextPhysical), true)
        val evidence = replayed.evidence(listOf("physical-a", "physical-b"))
        assertEquals("CONFLICTING", evidence.status)
        assertEquals(2, evidence.exclusions["generation_replayed_across_attempts"])
        assertNull(evidence.completeTotal)
    }

    @Test fun invocationCaptureRequiresDispatchOwnershipAndCompatibleUsagePhase() {
        val first = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0")))
        val wrongOwner = ProviderReportedChargeLedger()
        wrongOwner.accept(first, true, setOf(nextPhysical))
        assertNull(wrongOwner.evidence(listOf("physical-a")).completeTotal)
        assertEquals("charge_response_evidence_conflict", wrongOwner.evidence(listOf("physical-a")).receipts.single().issue)
        val wrongPhase = ProviderReportedChargeLedger()
        wrongPhase.accept(first, false)
        assertNull(wrongPhase.evidence(listOf("physical-a")).completeTotal)
        val unbound = ProviderReportedChargeLedger()
        unbound.accept(first, true)
        assertNull(unbound.evidence(emptyList()).completeTotal)
        val contradictory = unbound.evidence(listOf("physical-a"), setOf("physical-a"))
        assertEquals("CONFLICTING", contradictory.status)
        assertNull(contradictory.completeTotal)
        val unsentRetry = unbound.evidence(listOf("physical-a", "physical-b"), setOf("physical-b"))
        assertEquals("0", unsentRetry.completeTotal)
    }

    @Test fun invocationCaptureIsBoundedAndUnknownOrMalformedAmountsNeverBecomeZero() {
        val ledger = ProviderReportedChargeLedger()
        assertNull(ledger.evidence(emptyList()).completeTotal)
        val first = requireNotNull(ProviderReportedChargeObserver().observe(physical, route(), "gen-a", "vendor/model", true, value("0.1")))
        ledger.accept(first.copy(amount = "private invalid value", issue = "private invalid reason"), true)
        assertNull(ledger.evidence(listOf("physical-a")).completeTotal)
        assertFalse(Json.encodeToString(ledger.evidence(listOf("physical-a"))).contains("private invalid"))
        val bounded = ProviderReportedChargeLedger()
        val attempts = (0..64).map { "attempt-$it" }
        attempts.forEach { attempt ->
            bounded.accept(first.copy(physicalAttemptIdHash = providerObservationHash(attempt), generationIdHash = providerObservationHash("generation-$attempt")), true)
        }
        val evidence = bounded.evidence(attempts)
        assertTrue(evidence.captureTruncated)
        assertEquals(64, evidence.receipts.size)
        assertNull(evidence.completeTotal)
    }
}
