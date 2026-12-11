package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkReasoningEvidenceTest {
    private fun evidence(id: String = "physical-1") = requireNotNull(
        benchmarkReasoningControlEvidence(
            ProviderEvent.Usage(
                reasoningControlReceipt = ReasoningControlReceipt.fromPayload("{\"reasoning\":{\"enabled\":false},\"messages\":[{\"content\":\"private prompt\"}]}", false, ReasoningMode.OFF).copy(physicalAttemptId = id),
                providerResponseTiming = ProviderResponseTiming(serverRequestId = "request-1", generationId = "generation-1"),
                invocationId = "invocation-1"
            )
        )
    )

    @Test fun actualWireDisableAndObservedReasoningRemainIndependentFacts() {
        val receipt = evidence()
        assertTrue(receipt.disableRequested)
        assertTrue(receipt.transmitsDisable)
        assertEquals("reasoning.enabled=false", receipt.transmittedControl)
        assertEquals(JsonPrimitive(false), receipt.serializedControls["reasoning.enabled"])
        assertEquals("UNVERIFIED", receipt.effectiveReasoning)
        assertEquals("UNVERIFIED", receipt.providerSupport)
        assertEquals("OFF", receipt.requestedMode)
    }

    @Test fun identicalControlsOnDifferentPhysicalRetriesRetainDistinctOwnership() {
        val first = evidence()
        val retry = evidence("physical-2")
        assertEquals(first.serializedControls, retry.serializedControls)
        assertEquals(first.invocationIdHash, retry.invocationIdHash)
        assertNotEquals(first.physicalAttemptIdHash, retry.physicalAttemptIdHash)
        assertEquals(benchmarkHash("request-1"), first.requestIdHash)
        assertEquals(benchmarkHash("generation-1"), first.generationIdHash)
    }

    @Test fun arbitraryProviderStringsSourceRangesAndPromptsCannotEnterBenchmarkControls() {
        val receipt = ReasoningControlReceipt(
            true,
            "private raw payload",
            false,
            "private provider string",
            requestedMode = "private mode",
            profileRevision = "private revision",
            serializedControls = buildJsonObject {
                put("prompt", "private prompt")
                put("api_key", "private secret")
                put("reasoning.effort", "private secret")
                put("output_config.effort", "private effort")
                put("generationConfig.thinkingConfig.thinkingLevel", "private level")
                put("reasoning.enabled", "false")
                put("thinking.budget_tokens", -10)
                put("generationConfig.thinkingConfig.includeThoughts", false)
            }
        )
        val safe = requireNotNull(benchmarkReasoningControlEvidence(ProviderEvent.Usage(reasoningControlReceipt = receipt)))
        assertEquals(setOf("generationConfig.thinkingConfig.includeThoughts"), safe.serializedControls.keys)
        assertFalse(safe.toString().contains("private"))
        assertEquals("UNVERIFIED", safe.effectiveReasoning)
        assertNull(safe.profileRevision)
        assertNull(safe.requestedMode)
    }

    @Test fun nativeEffortControlsSurviveProjectionWithoutClaimingProviderCompliance() {
        val cases = listOf(
            Triple("""{"output_config":{"effort":"high"}}""", "output_config.effort", "high"),
            Triple("""{"generationConfig":{"thinkingConfig":{"thinkingLevel":"MINIMAL"}}}""", "generationConfig.thinkingConfig.thinkingLevel", "MINIMAL"),
            Triple("""{"generationConfig":{"thinkingConfig":{"thinkingLevel":"medium"}}}""", "generationConfig.thinkingConfig.thinkingLevel", "medium")
        )
        cases.forEach { (payload, key, value) ->
            val receipt = ReasoningControlReceipt.fromPayload(payload, false, ReasoningMode.OFF)
                .copy(requestedIntelligenceEffort = IntelligenceEffort.INSTANT)
            val projected = requireNotNull(benchmarkReasoningControlEvidence(ProviderEvent.Usage(reasoningControlReceipt = receipt)))
            assertEquals("INSTANT", projected.requestedIntelligenceEffort)
            assertEquals(JsonPrimitive(value), projected.serializedControls[key])
            assertEquals("$key=$value", projected.transmittedControl)
            assertEquals("EFFORT_ONLY", projected.providerSupport)
            assertTrue(projected.disableRequested)
            assertFalse(projected.transmitsDisable)
            assertEquals("UNVERIFIED", projected.effectiveReasoning)
        }
    }

    @Test fun benchmarkProjectionKeepsRecognizedUpperEffortAndJoinsAcknowledgementByAttempt() {
        val wire = ReasoningControlReceipt.fromPayload("""{"reasoning":{"effort":"ultra"}}""", true)
            .copy(physicalAttemptId = "physical")
        fun observed(receipt: ReasoningControlReceipt, request: String? = null) = requireNotNull(
            benchmarkReasoningControlEvidence(
                ProviderEvent.Usage(
                    reasoningControlReceipt = receipt,
                    providerResponseTiming = ProviderResponseTiming(serverRequestId = request),
                    invocationId = "invocation"
                )
            )
        )
        val collector = BenchmarkReasoningEvidenceCollector()
        collector.accept(observed(wire))
        collector.accept(observed(wire.copy(acknowledgedEffort = "max"), "request"))
        val joined = collector.observations.single()
        assertEquals("reasoning.effort=ultra", joined.transmittedControl)
        assertEquals("max", joined.acknowledgedEffort)
        assertEquals("UNVERIFIED", joined.effectiveReasoning)
        assertNull(observed(wire.copy(acknowledgedEffort = "private")).acknowledgedEffort)
        collector.accept(observed(wire.copy(acknowledgedEffort = "high"), "request"))
        assertEquals(2, collector.observations.size)
    }

    @Test fun reasoningDiscrepancyRequiresFinalUsageAndOnePhysicalIdentity() {
        val control = evidence()
        val round = BenchmarkRoundMetrics(
            0, 100, 80, false, "stop", true,
            reasoningTokens = 70,
            reasoningTokenSource = "provider_reported",
            reasoningTokenConfidence = "final_reported",
            reasoningControls = listOf(control)
        )
        assertEquals(true, round.reportedReasoningDespiteDisable())
        assertEquals(false, round.copy(reasoningTokens = 0).reportedReasoningDespiteDisable())
        val unknown = listOf(
            round.copy(terminalReceived = false),
            round.copy(reasoningTokens = null),
            round.copy(reasoningTokenConfidence = "estimated"),
            round.copy(reasoningTokenSource = "unknown"),
            round.copy(reasoningControlsTruncated = true),
            round.copy(providerTimingTruncated = true),
            round.copy(providerTimingObservations = listOf(BenchmarkProviderTimingReceipt(null, "foreign-request", null, null, null, null, 200))),
            round.copy(reasoningControls = emptyList()),
            round.copy(reasoningControls = listOf(control, evidence("physical-2"))),
            round.copy(reasoningControls = listOf(control.copy(transmitsDisable = false))),
            round.copy(reasoningControls = listOf(control.copy(disableRequested = false))),
            round.copy(reasoningControls = listOf(control.copy(generationIdHash = null)))
        )
        unknown.forEach { assertNull(it.reportedReasoningDespiteDisable()) }
        assertEquals("UNVERIFIED", control.effectiveReasoning)
    }

    @Test fun contradictoryUsageAndTransportCannotQualifyReasoningDiscrepancy() {
        val control = evidence()
        val timing = BenchmarkProviderTimingReceipt(control.invocationIdHash, control.requestIdHash, control.generationIdHash, 10, 11, 12, 200)
        val round = BenchmarkRoundMetrics(
            0, 100, 80, false, "stop", true,
            outputTokenConfidence = "final_reported",
            reasoningTokens = 70,
            reasoningTokenSource = "provider_reported",
            reasoningTokenConfidence = "final_reported",
            reasoningControls = listOf(control),
            providerTimingObservations = listOf(timing)
        )
        assertEquals(true, round.reportedReasoningDespiteDisable())
        assertEquals(false, round.copy(reasoningTokens = 0).reportedReasoningDespiteDisable())
        assertEquals(true, round.copy(providerTimingObservations = listOf(timing, timing)).reportedReasoningDespiteDisable())
        assertEquals(true, round.copy(outputTokens = 0, outputTokenConfidence = "unknown").reportedReasoningDespiteDisable())
        for (status in listOf(0, 302, 401, 429, 500)) {
            assertNull(round.copy(providerTimingObservations = listOf(timing.copy(httpStatus = status))).reportedReasoningDespiteDisable())
        }
        val invalid = listOf(
            round.copy(round = -1),
            round.copy(outputTokens = -1),
            round.copy(outputTokens = 69),
            round.copy(estimatedOutput = true),
            round.copy(providerTimingObservations = listOf(timing, timing.copy(httpStatus = 201))),
            round.copy(reasoningControls = listOf(control.copy(physicalAttemptIdHash = "not-a-hash"))),
            round.copy(reasoningControls = listOf(control.copy(providerSupport = "CONFLICTING"))),
            round.copy(reasoningControls = listOf(control.copy(transmittedControl = null))),
            round.copy(reasoningControls = listOf(control.copy(serializedControls = buildJsonObject {})))
        )
        invalid.forEach { assertNull(it.reportedReasoningDespiteDisable()) }
        assertEquals("UNVERIFIED", control.effectiveReasoning)
    }

    @Test fun absentReceiptOrOwnershipNeverInventsObservedControlsOrAcceptance() {
        assertNull(benchmarkReasoningControlEvidence(ProviderEvent.Usage(reasoningTokens = 768)))
        val missing = ReasoningControlReceipt.fromPayload("{}", false, ReasoningMode.OFF)
        val safe = requireNotNull(benchmarkReasoningControlEvidence(ProviderEvent.Usage(reasoningControlReceipt = missing)))
        assertTrue(safe.disableRequested)
        assertFalse(safe.transmitsDisable)
        assertTrue(safe.serializedControls.isEmpty())
        assertEquals("NOT_TRANSMITTED", safe.providerSupport)
        assertNull(safe.invocationIdHash)
        assertNull(safe.physicalAttemptIdHash)
        assertNull(safe.requestIdHash)
        assertNull(safe.generationIdHash)
    }
}
