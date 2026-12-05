package dev.chungjungsoo.gptmobile.data.benchmark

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
