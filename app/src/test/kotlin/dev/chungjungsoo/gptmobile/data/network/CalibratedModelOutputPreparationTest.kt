package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.ProviderTokenCalibration
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.ServingTokenMeasurement
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibratedModelOutputPreparationTest {
    private val runtime = RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")
    private val serializer = "provider-json-v1"
    private val capacity = CapacitySnapshot(runtime, 16_384, provenance = CapacityProvenance.DECLARED)

    private fun payload(tokens: Int): String {
        val wrapper = """{"model":"model","messages":[{"role":"user","content":""}],"tools":[],"max_tokens":4096}"""
        return wrapper.replace("\"content\":\"\"", "\"content\":\"${"a".repeat(tokens * 3 - wrapper.length)}\"")
    }

    @Test
    fun capturedShapesRetainFourThousandOutputTokensWithoutRaisingContextLimits() = runBlocking {
        val cache = ProviderTokenCalibration()
        repeat(6) { index ->
            val source = payload(if (index % 2 == 0) 11_939 else 12_159)
            val estimate = cache.estimator(runtime, serializer).estimate(source)
            val receipt = RequestAdmission.prepare(source, "primary", capacity.copy(contextTokens = 32_768), estimate, 4096, "policy").receipt.copy(physicalAttemptId = "observed-$index")
            assertTrue(cache.observeCompleted(listOf(receipt), if (index % 2 == 0) 7867 else 7975, "provider_reported", true, true, false))
        }
        listOf(11_939, 12_159).forEach { original ->
            val source = payload(original)
            assertEquals(original.toLong(), RequestAdmission.estimate(source).promptTokens)
            val estimator = cache.estimator(runtime, serializer)
            val root = Json.parseToJsonElement(source) as JsonObject
            val raw = prepareModelOutput(root, "OPENAI", 4096, capacity, CapacityAdmissionObservation(capacity), 1024)
            assertTrue(raw.allowance.tokens < 1500)
            val (prepared, tokenizer) = prepareMeasuredModelOutput(root, "OPENAI", 4096, capacity, CapacityAdmissionObservation(capacity), 1024, estimator::estimate) { null }
            assertNull(tokenizer)
            assertEquals(4096L, prepared.allowance.tokens)
            val final = prepared.root.toString()
            val measured = estimator.estimate(final)
            val admitted = RequestAdmission.prepare(final, "primary", capacity, measured, prepared.allowance.tokens, "policy")
            assertEquals(16_384L, admitted.receipt.contextTokens)
            assertTrue(admitted.receipt.promptTokens + admitted.receipt.safetyTokens + admitted.receipt.outputTokens!! <= 16_384)
            assertEquals(TokenMeasurementKind.UTF8_ESTIMATE, admitted.receipt.measurement)
        }
    }

    @Test
    fun verifiedServingTokenizerAlwaysOutranksProviderCalibration() = runBlocking {
        val root = Json.parseToJsonElement(payload(11_939)) as JsonObject
        val (prepared, tokenizer) = prepareMeasuredModelOutput(root, "LLAMA", 4096, capacity, CapacityAdmissionObservation(capacity), 1024, { error("A verified tokenizer cannot call the estimator") }) { candidate ->
            ServingTokenMeasurement(researchHash(candidate), "a".repeat(64), runtime, 7000)
        }
        assertNotNull(tokenizer)
        assertEquals(4096L, prepared.allowance.tokens)
        assertEquals(TokenMeasurementKind.SERVING_TOKENIZER, tokenizer!!.forRequest(prepared.root.toString(), runtime).kind)
    }
}
