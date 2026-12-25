package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderTokenCalibrationTest {
    private val runtime = RuntimeFingerprint("profile", "route", "credential", "model", "resolved", "runtime", "template", "allocation")
    private val serializer = "provider-json-v1"
    private fun payload(text: String = "A readable explanation of the requested source. ".repeat(200), schema: String = "[]"): String =
        """{"model":"model","messages":[{"role":"user","content":${kotlinx.serialization.json.JsonPrimitive(text)}}],"tools":$schema,"max_tokens":4096}"""

    private fun receipt(cache: ProviderTokenCalibration, payload: String, id: String, fingerprint: RuntimeFingerprint = runtime): RequestAdmissionReceipt {
        val measurement = cache.estimator(fingerprint, serializer).estimate(payload)
        return RequestAdmission.prepare(payload, "primary", CapacitySnapshot(fingerprint, 100_000), measurement, 4096, "policy", serializerRevision = serializer).receipt.copy(physicalAttemptId = id)
    }

    private fun train(cache: ProviderTokenCalibration, body: String = payload(), start: Int = 0, count: Int = ProviderTokenCalibration.MIN_OBSERVATIONS, ratio: Double = 0.66) {
        repeat(count) { ordinal ->
            assertTrue(cache.observeCompleted(listOf(receipt(cache, body, "attempt-${start + ordinal}")), (RequestAdmission.estimate(body).promptTokens * ratio).toLong(), "provider_reported", finalUsage = true, completed = true, reusedOrMixed = false))
        }
    }

    @Test
    fun sixUniqueFinalRequestsCalibrateWithoutClaimingMeasuredUsage() {
        val cache = ProviderTokenCalibration()
        val body = payload()
        val raw = RequestAdmission.estimate(body)
        train(cache, count = 5)
        val sparse = cache.estimator(runtime, serializer).estimate(body)
        assertEquals(raw.promptTokens, sparse.promptTokens)
        assertFalse(sparse.calibration!!.applied)
        train(cache, start = 5, count = 1)
        val calibrated = cache.estimator(runtime, serializer).estimate(body)
        assertTrue(calibrated.promptTokens < raw.promptTokens)
        assertTrue(calibrated.promptTokens >= (raw.promptTokens * 3 + 3) / 4)
        assertTrue(calibrated.uncertaintyTokens >= RequestAdmission.estimateSafety(calibrated.promptTokens))
        assertEquals(TokenMeasurementKind.UTF8_ESTIMATE, calibrated.kind)
        assertEquals(6, calibrated.calibration!!.observations)
        assertEquals(raw.promptTokens, calibrated.calibration.uncalibratedPromptTokens)
        val budget = PromptBudgets.capture(body, calibrated, 4096, 16_384, runtime.templateRevision)
        assertEquals("provider_residual_v1:estimate", budget.tokenizerIdentity)
        assertEquals(calibrated.calibration, budget.tokenEstimateCalibration)
    }

    @Test
    fun incompleteEstimatedReplayedMixedOrDuplicateUsageCannotTrain() {
        val cache = ProviderTokenCalibration()
        val item = receipt(cache, payload(), "one-attempt")
        assertFalse(cache.observeCompleted(listOf(item), 2000, "provider_reported", false, true, false))
        assertFalse(cache.observeCompleted(listOf(item), 2000, "estimated", true, true, false))
        assertFalse(cache.observeCompleted(listOf(item), 2000, "mixed_reported", true, true, false))
        assertFalse(cache.observeCompleted(listOf(item), 2000, "provider_reported", true, false, false))
        assertFalse(cache.observeCompleted(listOf(item), 2000, "provider_reported", true, true, true))
        assertFalse(cache.observeCompleted(listOf(item, item.copy(physicalAttemptId = "retry")), 2000, "provider_reported", true, true, false))
        assertFalse(cache.observeCompleted(listOf(item.copy(physicalAttemptId = null)), 2000, "provider_reported", true, true, false))
        assertFalse(cache.observeCompleted(listOf(item), -1, "provider_reported", true, true, false))
        assertTrue(cache.observeCompleted(listOf(item), 2000, "provider_reported", true, true, false))
        assertFalse(cache.observeCompleted(listOf(item), 2000, "provider_reported", true, true, false))
        assertEquals(1, cache.estimator(runtime, serializer).estimate(payload()).calibration!!.observations)
    }

    @Test
    fun everyRuntimeSerializerTemplateAndSchemaChangeInvalidatesCalibration() {
        val cache = ProviderTokenCalibration()
        train(cache)
        val changed = listOf(
            runtime.copy(connectionId = "other"),
            runtime.copy(route = "other"),
            runtime.copy(credentialRevision = "other"),
            runtime.copy(requestedModel = "other"),
            runtime.copy(resolvedModel = "other"),
            runtime.copy(runtimeRevision = "other"),
            runtime.copy(templateRevision = "other"),
            runtime.copy(allocationRevision = "other")
        )
        changed.forEach { assertFalse(cache.estimator(it, serializer).estimate(payload()).calibration!!.applied) }
        assertFalse(cache.estimator(runtime, "provider-json-v2").estimate(payload()).calibration!!.applied)
        assertFalse(cache.estimator(runtime, serializer).estimate(payload(schema = """[{"type":"function","function":{"name":"read"}}]""")).calibration!!.applied)
        assertFalse(ProviderTokenCalibration().estimator(runtime, serializer).estimate(payload()).calibration!!.applied)
    }

    @Test
    fun nonEnglishCodeJsonAndToolFramingHaveSeparateConservativeObservations() {
        val cache = ProviderTokenCalibration()
        val bodies = listOf(
            payload(),
            payload("日本語の説明と検証を保持します。中文來源。 العربية. ".repeat(180)),
            payload("fun verify(x: Int) = if (x > 0) { x + 1 } else { 0 };\n".repeat(180)),
            payload("""{"source":{"line":17,"verified":false},"rows":[1,2,3]}""".repeat(180)),
            payload(schema = """[{"type":"function","function":{"name":"read","parameters":{"type":"object","properties":{"path":{"type":"string"}}}}}]""")
        )
        val keys = bodies.map { cache.estimator(runtime, serializer).estimate(it).calibration!!.keySha256 }
        assertEquals(bodies.size, keys.toSet().size)
        bodies.forEachIndexed { index, body ->
            train(cache, body, start = index * 10)
            val measured = cache.estimator(runtime, serializer).estimate(body)
            assertEquals(6, measured.calibration!!.observations)
            assertTrue(measured.promptTokens + measured.uncertaintyTokens > RequestAdmission.estimate(body).promptTokens * 0.66)
        }
        assertNotEquals(keys[0], keys[1])
    }

    @Test
    fun outlierUnderestimatesRaiseReserveImmediatelyAndFrozenPreparationDoesNotChange() {
        val cache = ProviderTokenCalibration()
        val body = payload()
        train(cache)
        val frozen = cache.estimator(runtime, serializer)
        val original = frozen.estimate(body)
        train(cache, start = 6, count = 1, ratio = 1.5)
        assertEquals(original, frozen.estimate(body))
        assertTrue(cache.estimator(runtime, serializer).estimate(body).promptTokens > RequestAdmission.estimate(body).promptTokens * 1.5)
        assertTrue(cache.estimator(runtime, serializer).estimate(body).calibration!!.maximumResidualTokens > 0)
    }

    @Test
    fun unsafeDiscountRollsBackUntilCleanEvidenceAndCanBeDisabled() {
        val cache = ProviderTokenCalibration()
        val body = payload()
        val baseline = RequestAdmission.estimate(body).promptTokens
        train(cache)
        assertTrue(cache.estimator(runtime, serializer).estimate(body).promptTokens < baseline)
        assertEquals(baseline, cache.estimator(runtime, serializer, allowReductions = false).estimate(body).promptTokens)
        train(cache, start = 10, count = 1, ratio = 0.95)
        assertFalse(cache.estimator(runtime, serializer).estimate(body).calibration!!.applied)
        train(cache, start = 20)
        assertTrue(cache.estimator(runtime, serializer).estimate(body).calibration!!.applied)
    }

    @Test
    fun timeExpiryBackwardClockAndBoundedEvictionUseTheFallback() {
        var at = 0L
        val cache = ProviderTokenCalibration { at }
        train(cache)
        at += ProviderTokenCalibration.MAX_AGE_MILLIS + 1
        assertFalse(cache.estimator(runtime, serializer).estimate(payload()).calibration!!.applied)
        train(cache, start = 20, count = 30)
        assertEquals(24, cache.estimator(runtime, serializer).estimate(payload()).calibration!!.observations)
        at--
        assertFalse(cache.estimator(runtime, serializer).estimate(payload()).calibration!!.applied)
        train(cache, start = 100)
        repeat(ProviderTokenCalibration.MAX_KEYS) { index ->
            val other = receipt(cache, payload(), "other-$index", runtime.copy(connectionId = "other-$index"))
            assertTrue(cache.observeCompleted(listOf(other), 2000, "provider_reported", true, true, false))
        }
        assertFalse(cache.estimator(runtime, serializer).estimate(payload()).calibration!!.applied)
    }

    @Test
    fun multimodalSmallMalformedAndChangedWireCannotBorrowTextCalibration() {
        val cache = ProviderTokenCalibration()
        train(cache)
        assertNull(cache.estimator(runtime, serializer).estimate("broken").calibration)
        assertNull(cache.estimator(runtime, serializer).estimate(payload("short")).calibration)
        val image = payload().replace("\"tools\":[]", "\"tools\":[],\"image_url\":\"https://example.invalid/image\"")
        assertNull(cache.estimator(runtime, serializer).estimate(image).calibration)
        val measured = cache.estimator(runtime, serializer).estimate(payload())
        assertThrows(IllegalArgumentException::class.java) {
            RequestAdmission.prepare(payload() + " ", "primary", CapacitySnapshot(runtime, 16_384), measured, 4096, "policy")
        }
        val admitted = receipt(cache, payload(), "wrong-wire")
        assertFalse(cache.observeCompleted(listOf(admitted.copy(preparedTurn = admitted.preparedTurn!!.copy(wireSha256 = "f".repeat(64)))), 2000, "provider_reported", true, true, false))
        assertFalse(cache.observeCompleted(listOf(admitted.copy(measurement = TokenMeasurementKind.SERVING_TOKENIZER)), 2000, "provider_reported", true, true, false))
    }
}
