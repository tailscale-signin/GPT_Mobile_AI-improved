package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningDecisionEvidenceTest {
    private fun router() = ProviderRequestConfig("https://openrouter.ai/api/v1", null, providerType = "OPENROUTER", selectedModel = "route/model", configuredProfileReasoning = true, requestedIntelligenceEffort = IntelligenceEffort.DEEP)
    private fun catalog(supported: Boolean = true, age: Long = 0) {
        OpenRouterCatalogLimits.remember(
            listOf(OpenRouterModelItem("route/model", supportedParameters = if (supported) listOf("reasoning", "tools") else emptyList(), reasoning = OpenRouterReasoningCapabilities(supportedEfforts = listOf("medium")))),
            monotonicMillis = System.nanoTime() / 1_000_000 - age
        )
    }

    @Test fun savedOffAndExplicitOnRemainDistinctFromEffortAndEffectiveBehavior() {
        val off = router().copy(apiUrl = "https://user:credential@private.example/v1?api_key=secret", configuredProfileReasoning = false, allowReasoning = false, reasoningMode = ReasoningMode.OFF)
        val receipt = ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":false},"messages":[{"role":"user","content":"private prompt"}]}""", off)
        assertEquals(ResolvedReasoningPolicy.OFF, receipt.decision?.resolvedPolicy)
        assertEquals(true, receipt.decision?.savedOffApplied)
        assertEquals(ReasoningDecisionReason.SERIALIZED_DISABLE, receipt.decision?.reason)
        assertEquals(IntelligenceEffort.DEEP, receipt.requestedIntelligenceEffort)
        assertEquals(JsonNull, receipt.evidence()["effective_reasoning"])
        assertTrue(receipt.decision?.endpointDigest?.matches(Regex("[a-f0-9]{64}")) == true)
        for (secret in listOf("credential", "secret", "private", "api_key")) assertFalse(receipt.evidence().toString().contains(secret))
        val explicit = ReasoningControlReceipt.fromPayload("""{"reasoning":{"effort":"medium"}}""", off.copy(allowReasoning = true, reasoningMode = ReasoningMode.ON))
        assertEquals(ResolvedReasoningPolicy.ON, explicit.decision?.resolvedPolicy)
        assertEquals(false, explicit.decision?.savedOffApplied)
        assertFalse(explicit.disableRequested)
        assertEquals(JsonNull, explicit.evidence()["effective_reasoning"])
        val guardedOn = ReasoningControlReceipt.fromPayload("{}", off.copy(reasoningMode = ReasoningMode.ON))
        assertEquals(ResolvedReasoningPolicy.OFF, guardedOn.decision?.resolvedPolicy)
        assertEquals(false, guardedOn.decision?.savedOffApplied)
    }

    @Test fun omissionsRetainStaleUnsupportedFallbackAndIntentionalReasons() {
        catalog(false)
        assertEquals(ReasoningDecisionReason.CONTROL_UNSUPPORTED, ReasoningControlReceipt.fromPayload("{}", router()).decision?.reason)
        catalog(age = OpenRouterCatalogLimits.MAX_AGE_MILLIS + 1)
        assertEquals(ReasoningDecisionReason.CATALOG_STALE, ReasoningControlReceipt.fromPayload("{}", router()).decision?.reason)
        catalog()
        assertEquals(ReasoningDecisionReason.MODEL_CAPABILITY_UNKNOWN, ReasoningControlReceipt.fromPayload("{}", router().copy(selectedModel = "~deepseek/alias")).decision?.reason)
        assertEquals(ReasoningDecisionReason.FALLBACK_CAPABILITY_UNKNOWN, ReasoningControlReceipt.fromPayload("{}", router().copy(reasoningFallbackCandidatesPresent = true)).decision?.reason)
        assertEquals(ReasoningDecisionReason.ROUTING_CAPABILITY_UNKNOWN, ReasoningControlReceipt.fromPayload("{}", router().copy(reasoningCapabilityRouting = """{"provider":{"order":["other"]}}""")).decision?.reason)
        assertEquals(ReasoningDecisionReason.PROVIDER_DEFAULT_INTENTIONAL, ReasoningControlReceipt.fromPayload("{}", router().copy(reasoningControlIntentionallyOmitted = true)).decision?.reason)
        val native = ReasoningControlReceipt.fromPayload("{}", router().copy(providerType = "CUSTOM", apiUrl = "https://api.deepseek.com/v1"))
        assertEquals("NOT_OPENROUTER", native.decision?.catalogStatus)
        assertEquals(ReasoningDecisionReason.CONTROL_NOT_OBSERVED, native.decision?.reason)
    }

    @Test fun exactToolSchemaStructuredOutputAndReplayBelongToTheDecisionCohort() {
        catalog()
        val first = ReasoningControlReceipt.fromPayload("""{"tools":[{"name":"read","parameters":{"type":"object","properties":{}}}],"response_format":{"type":"json_schema","schema":{"type":"object"}},"messages":[{"role":"tool","content":"secret result"}]}""", router())
        val reordered = ReasoningControlReceipt.fromPayload("""{"tools":[{"parameters":{"properties":{},"type":"object"},"name":"read"}],"response_format":{"schema":{"type":"object"},"type":"json_schema"}}""", router())
        assertEquals(first.decision?.toolSchemaDigest, reordered.decision?.toolSchemaDigest)
        assertEquals(first.decision?.structuredOutputDigest, reordered.decision?.structuredOutputDigest)
        assertEquals(true, first.decision?.toolReplayPresent)
        assertEquals(false, reordered.decision?.toolReplayPresent)
        val changed = ReasoningControlReceipt.fromPayload("""{"tools":[{"name":"write","parameters":{"type":"object","properties":{}}}]}""", router())
        assertNotEquals(first.decision?.toolSchemaDigest, changed.decision?.toolSchemaDigest)
        assertFalse(first.evidence().toString().contains("secret result"))
        assertEquals("AVAILABLE", first.decision?.catalogStatus)
        val routed = ReasoningControlReceipt.fromPayload("""{"provider":{"order":["pinned-provider"]}}""", router())
        assertEquals("ROUTING_OVERRIDE", routed.decision?.catalogStatus)
        assertEquals(ReasoningDecisionReason.ROUTING_CAPABILITY_UNKNOWN, routed.decision?.reason)
        assertTrue(routed.decision?.serializedRoutingDigest?.matches(Regex("[a-f0-9]{64}")) == true)
    }
}
