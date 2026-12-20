package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge
import dev.chungjungsoo.gptmobile.data.network.providerObservationHash
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InvocationProviderChargesTest {
    @Test fun liveAndPersistedOrdinaryChargesRemainSeparateFromTokenPriceEstimates() = runTest {
        val fixture = fixture(listOf("physical-a"))
        fixture.round.observe(ProviderEvent.TextDelta("answer"))
        repeat(3) { fixture.round.observe(ProviderEvent.Usage(inputTokens = 10, outputTokens = 5, invocationId = "logical", reportedCharge = charge("physical-a", "0.123456789"))) }
        fixture.round.observe(ProviderEvent.Completed)
        val live = requireNotNull(fixture.live.value["logical"])
        val liveEvidence = Json.parseToJsonElement(requireNotNull(live.usageEvidenceJson)).jsonObject
        assertEquals(JsonPrimitive(false), liveEvidence["cost_confirmed"])
        assertEquals(JsonPrimitive("token_price_estimate"), liveEvidence["cost_basis"])
        assertEquals(JsonPrimitive(true), liveEvidence["provider_reported_cost_confirmed"])
        val charges = liveEvidence.getValue("provider_reported_charges").jsonObject
        assertEquals(JsonPrimitive("0.123456789"), charges["completeTotal"])
        assertEquals(1, charges.getValue("receipts").jsonArray.size)
        fixture.round.finish()
        val saved = fixture.saved.single()
        val retained = Json.parseToJsonElement(requireNotNull(saved.usageEvidenceJson)).jsonObject
        assertEquals(charges, retained["provider_reported_charges"])
        assertEquals(20L, saved.costMicros)
        assertEquals("fixture-token-price", saved.priceSource)
    }

    @Test fun anUnreportedFailedAttemptPreventsACompleteRetryCharge() = runTest {
        val fixture = fixture(listOf("physical-a", "physical-b"))
        fixture.round.observe(ProviderEvent.Usage(invocationId = "logical", reportedCharge = charge("physical-b", "0.3")))
        fixture.round.observe(ProviderEvent.Failed("Interrupted", errorCode = "STREAM_DEGRADED", invocationId = "logical"))
        fixture.round.finish()
        val evidence = Json.parseToJsonElement(requireNotNull(fixture.saved.single().usageEvidenceJson)).jsonObject
        assertEquals(JsonPrimitive(false), evidence["provider_reported_cost_confirmed"])
        val charges = evidence.getValue("provider_reported_charges").jsonObject
        assertEquals(JsonPrimitive("PARTIAL"), charges["status"])
        assertEquals(JsonPrimitive("0.3"), charges["observedSubtotal"])
        assertEquals(JsonNull, charges["completeTotal"])
        assertEquals(JsonPrimitive(2), charges["expectedPhysicalRequests"])
    }

    @Test fun unrelatedInvocationChargeCannotBePersistedByThisOwner() = runTest {
        val fixture = fixture(listOf("physical-a"))
        fixture.round.observe(ProviderEvent.Usage(invocationId = "another-invocation", reportedCharge = charge("physical-a", "1")))
        fixture.round.finish()
        val evidence = Json.parseToJsonElement(requireNotNull(fixture.saved.single().usageEvidenceJson)).jsonObject
        val charges = evidence.getValue("provider_reported_charges").jsonObject
        assertEquals(JsonPrimitive("NOT_OBSERVED"), charges["status"])
        assertEquals(JsonNull, charges["completeTotal"])
        assertEquals(0, charges.getValue("receipts").jsonArray.size)
        assertNull(fixture.saved.single().observedInputTokens)
    }

    @Test fun finalTokenCountsDoNotConfirmTheCatalogPriceEstimate() = runTest {
        val fixture = fixture(listOf("physical-a"))
        fixture.round.observe(ProviderEvent.TextDelta("answer"))
        fixture.round.observe(ProviderEvent.Usage(inputTokens = 10, outputTokens = 5, invocationId = "logical"))
        fixture.round.observe(ProviderEvent.Completed)
        fixture.round.finish()
        val saved = fixture.saved.single()
        val evidence = Json.parseToJsonElement(requireNotNull(saved.usageEvidenceJson)).jsonObject
        assertEquals(20L, saved.costMicros)
        assertEquals(JsonPrimitive(true), evidence["final_usage_complete"])
        assertEquals(JsonPrimitive(false), evidence["cost_confirmed"])
        assertEquals(JsonPrimitive(false), evidence["provider_reported_cost_confirmed"])
    }

    @Test fun provenUnsentZeroIsConfirmedOnlyAfterTheReservationIsReleased() = runTest {
        val fixture = fixture(emptyList())
        fixture.dispatch.rejectedBeforeInference(dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_CAPABILITY_UNAVAILABLE)
        fixture.round.observe(ProviderEvent.Failed("Unavailable", errorCode = "REASONING_CAPABILITY_UNAVAILABLE", invocationId = "logical"))
        val live = requireNotNull(fixture.live.value["logical"])
        assertEquals(50L, live.costMicros)
        assertEquals(JsonPrimitive(false), Json.parseToJsonElement(requireNotNull(live.usageEvidenceJson)).jsonObject["cost_confirmed"])
        fixture.round.finish()
        val saved = fixture.saved.single()
        assertEquals(0L, saved.costMicros)
        assertEquals(JsonPrimitive(true), Json.parseToJsonElement(requireNotNull(saved.usageEvidenceJson)).jsonObject["cost_confirmed"])
    }

    private fun charge(attempt: String, amount: String) = ProviderReportedCharge(amount, providerObservationHash(attempt), providerObservationHash("generation-$attempt"), "Provider A", "model", true)

    private fun fixture(attempts: List<String?>): Fixture {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val dispatch = RequestDispatchContext(emptySet(), "run", "logical")
        attempts.forEach { attempt ->
            dispatch.receipts += RequestAdmissionReceipt("primary", "fixture", RuntimeFingerprint("connection", "route", "credential", "model", "model", "runtime", "template", "allocation"), "permission", 10, 20, 5, 1000, CapacityProvenance.DECLARED, TokenMeasurementKind.UTF8_ESTIMATE, true, physicalAttemptId = attempt)
        }
        val price = ModelPrice("model", 1_000_000, 2_000_000, "fixture-token-price", 0)
        val record = ModelInvocation("logical", "run", "turn", "OPENROUTER", "model", "primary", 10, 20, costMicros = 50, currency = "USD", priceSource = price.source)
        val live = MutableStateFlow<Map<String, ModelInvocation>>(emptyMap())
        return Fixture(InvocationRoundAccounting(record, price, dispatch, null, dao, true, live, null, "turn"), live, saved, dispatch)
    }

    private data class Fixture(val round: InvocationRoundAccounting, val live: MutableStateFlow<Map<String, ModelInvocation>>, val saved: MutableList<ModelInvocation>, val dispatch: RequestDispatchContext)
}
