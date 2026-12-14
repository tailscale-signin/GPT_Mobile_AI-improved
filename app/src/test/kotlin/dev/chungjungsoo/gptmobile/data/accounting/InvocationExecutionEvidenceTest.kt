package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InvocationExecutionEvidenceTest {
    private val config = ProviderRequestConfig("http://100.64.0.2:8090/v1", "secret", profileUid = "selected", providerType = "LLAMA", selectedModel = "", requestRole = "github-final-explanation")
    private val receipt = ProviderCallReceipt("invocation", visibleBytes = 8, upstreamInferenceDispatched = true, httpRequestDispatched = true, generationCompleted = true, runtime = "llama.cpp", reportedModelId = "server/default").json()
    private fun record(route: JsonObject = ProviderInvocationIdentity.capture(config), proof: JsonObject = receipt): ModelInvocation = ModelInvocation(
        id = "invocation", parentRunId = "run", turnKey = "turn", provider = "LLAMA", model = "", kind = "github-final-explanation", inputTokens = 32, outputTokens = 8, status = "COMPLETED", profileUid = "selected",
        usageEvidenceJson = buildJsonObject {
            put("prepared_route", route)
            put("provider_receipt", proof)
        }.toString()
    )

    @Test fun gatewayDefaultStaysUnresolvedUntilTheBoundInvocationReportsItsRuntime() {
        val pending = record(proof = ProviderCallReceipt("invocation", httpRequestDispatched = false, upstreamInferenceDispatched = false, generationCompleted = false).json())
        val lines = InvocationExecutionEvidence.presentation(pending).toMap()
        assertTrue(requireNotNull(lines["Requested model"]).contains("Gateway default"))
        assertEquals("Unresolved", lines["Reported model"])
        assertEquals("Not dispatched", lines["Inference dispatch"])
        assertNull(InvocationExecutionEvidence.participation(pending, "run", "selected", ""))
        val observed = InvocationExecutionEvidence.presentation(record()).toMap()
        assertEquals("server/default", observed["Reported model"])
        assertEquals("llama.cpp", observed["Reported runtime"])
        assertNotNull(InvocationExecutionEvidence.participation(record(), "run", "selected", ""))
    }

    @Test fun mismatchedRunProfileModelInvocationPurposeAndIncompleteReceiptCannotQualify() {
        val original = record()
        for (changed in listOf(original.copy(parentRunId = "other"), original.copy(profileUid = "other"), original.copy(model = "other"), original.copy(status = "CANCELED"), original.copy(kind = "primary"), original.copy(id = "other"))) {
            assertNull(InvocationExecutionEvidence.participation(changed, "run", "selected", ""))
        }
        for (key in listOf("upstreamInferenceDispatched", "generationCompleted")) {
            assertNull(InvocationExecutionEvidence.participation(record(proof = JsonObject(receipt + (key to JsonPrimitive(false)))), "run", "selected", ""))
        }
        assertNull(InvocationExecutionEvidence.participation(record(route = buildJsonObject { put("profile_digest", "wrong") }), "run", "selected", ""))
        assertNull(InvocationExecutionEvidence.participation(record(route = ProviderInvocationIdentity.capture(config.copy(requestRole = "primary"))), "run", "selected", ""))
    }

    @Test fun localInferenceCanQualifyWithoutInventingAnHttpRequest() {
        val local = record(route = ProviderInvocationIdentity.onDevice("selected", "", "github-final-explanation"), proof = JsonObject(receipt + ("httpRequestDispatched" to JsonPrimitive(false)))).copy(provider = "LITERT_LM")
        assertNotNull(InvocationExecutionEvidence.participation(local, "run", "selected", ""))
        assertEquals("Not dispatched", InvocationExecutionEvidence.presentation(local).toMap()["HTTP dispatch"])
    }

    @Test fun modelReceiptRejectsUrlsAndControlTextAsReportedModelIdentity() {
        for (untrusted in listOf("https://private.example/model", "model\nsecret")) {
            val value = ProviderCallReceipt("invocation", reportedModelId = untrusted).json()
            assertEquals(kotlinx.serialization.json.JsonNull, value["reportedModelId"])
        }
    }
}
