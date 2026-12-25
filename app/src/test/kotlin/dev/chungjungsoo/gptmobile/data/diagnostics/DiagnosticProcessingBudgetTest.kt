package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticProcessingBudgetTest {
    @Test fun oversizedUnbrokenAndBoundarySplitSecretsAreOmittedWhole() {
        val secret = "BOUNDARY_PRIVATE_CANARY"
        for (value in listOf("x".repeat(100_000) + secret, "x".repeat(16_380) + " Authorization: Bearer $secret", "password=$secret\n" + "x".repeat(20_000))) {
            val safe = diagnosticMessageForStorage(value)
            assertFalse(safe.contains(secret))
            assertTrue(safe.length < 200)
            assertFalse(DiagnosticRedactor.redact(value).contains(secret))
        }
        val argument = buildJsonObject { put("url", "https://example.test/?key=" + secret.repeat(10_000)) }
        assertFalse(DiagnosticRedactor.arguments(argument).contains(secret))
    }

    @Test fun aggregateTreeAndParserLimitsApplyBeforeReconstruction() {
        val leaf = JsonObject(mapOf("count" to JsonPrimitive(1)))
        val tree = JsonObject(mapOf("groups" to JsonArray(List(64) { JsonArray(List(64) { leaf }) })))
        assertEquals(DiagnosticProcessingBudget.OMITTED, DiagnosticRedactor.arguments(tree))
        assertNull(parseDiagnosticJson("[" + List(300) { "0" }.joinToString(",") + "]"))
        assertNull(parseDiagnosticJson("[".repeat(40) + "0" + "]".repeat(40)))
        assertNull(parseDiagnosticJson(" \n\t" + "[".repeat(40) + "0" + "]".repeat(40) + " \r\n"))
        assertNull(parseDiagnosticJson(" \t[" + List(300) { "0" }.joinToString(",") + "]\n"))
        assertEquals("1", parseDiagnosticJson(" \r\n {\"count\":1} \t\n")?.jsonObject?.getValue("count")?.jsonPrimitive?.content)
        val allowance = DiagnosticProcessingBudget.Allowance(false)
        repeat(4) { assertTrue(allowance.text("a".repeat(16_384))) }
        assertFalse(allowance.text("a"))
        assertTrue(allowance.exhausted)
    }

    @Test fun utf8AndEscapedOutputAreBoundedWithoutPartialJson() {
        val value = "é🙂\n\"\\\u0001"
        assertEquals(value.toByteArray(Charsets.UTF_8).size, diagnosticUtf8Length(value, 100))
        assertEquals(-1, diagnosticUtf8Length(value, 3))
        val sink = DiagnosticTextSink(200, 200)
        assertTrue(sink.quoted(value))
        assertEquals(value, Json.parseToJsonElement(requireNotNull(sink.finish())).jsonPrimitive.content)
        val small = DiagnosticTextSink(8, 8)
        assertFalse(small.quoted("🙂🙂"))
        assertNull(small.finish())
        val expanded = boundedDiagnosticReplace("x".repeat(1000), Regex("x"), "[redacted]")
        assertEquals(DiagnosticProcessingBudget.OMITTED, expanded)
    }

    @Test fun onlyTwoConcurrentNormalProducersAreAdmittedAndNestedWorkSharesAllowance() {
        val gate = DiagnosticProcessingBudget.Admission({ DiagnosticCaptureMemoryPolicy.Pressure.NORMAL }, {})
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val jobs = List(2) {
                executor.submit<Boolean> {
                    gate.optional { first ->
                        gate.optional { second -> assertSame(first, second) }
                        ready.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        true
                    } ?: false
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            var called = false
            assertNull(gate.optional { called = true })
            assertFalse(called)
            release.countDown()
            jobs.forEach { assertTrue(it.get(5, TimeUnit.SECONDS)) }
            assertEquals("available", gate.optional { "available" })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun constrainedAndEmergencyAdmissionSkipOptionalWorkAndReleaseCapacityAfterFailure() {
        var pressure = DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED
        val gate = DiagnosticProcessingBudget.Admission({ pressure }, {})
        assertTrue(gate.optional { it.constrained } == true)
        pressure = DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY
        var formatted = false
        assertNull(gate.optional { formatted = true })
        assertFalse(formatted)
        pressure = DiagnosticCaptureMemoryPolicy.Pressure.NORMAL
        assertNull(gate.optional<Nothing> { error("Injected optional diagnostic failure") })
        assertEquals("still available", gate.optional { "still available" })
        val cancelled = CancellationException("owner cancelled")
        assertSame(cancelled, runCatching { gate.optional<Nothing> { throw cancelled } }.exceptionOrNull())
    }

    @Test fun saturatedProducersCannotTriggerCacheSheddingBeforeAdmission() {
        val pressure = java.util.concurrent.atomic.AtomicReference(DiagnosticCaptureMemoryPolicy.Pressure.NORMAL)
        val callbacks = java.util.concurrent.atomic.AtomicInteger()
        val gate = DiagnosticProcessingBudget.Admission(pressure::get, {}, { callbacks.incrementAndGet() })
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val jobs = List(2) {
                executor.submit<Boolean> {
                    gate.optional {
                        ready.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        true
                    } ?: false
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            assertEquals(2, callbacks.get())
            pressure.set(DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)
            assertNull(gate.optional { error("must not format") })
            assertEquals(2, callbacks.get())
            release.countDown()
            jobs.forEach { assertTrue(it.get(5, TimeUnit.SECONDS)) }
            assertTrue(gate.optional { it.constrained } == true)
            assertEquals(3, callbacks.get())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun probeAndSheddingFailuresStayInsideTheOptionalBoundaryAndReleaseTheirSlot() {
        var probeFails = true
        var sheddingFails = false
        val gate = DiagnosticProcessingBudget.Admission({
            check(!probeFails) { "injected memory probe failure" }
            DiagnosticCaptureMemoryPolicy.Pressure.NORMAL
        }, {}, { check(!sheddingFails) { "injected cache callback failure" } })
        assertNull(gate.optional { "not entered" })
        probeFails = false
        sheddingFails = true
        assertNull(gate.optional { "not entered" })
        sheddingFails = false
        assertEquals("capacity restored", gate.optional { "capacity restored" })

        var callbacks = 0
        lateinit var nested: DiagnosticProcessingBudget.Admission
        nested = DiagnosticProcessingBudget.Admission({ DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED }, {}, {
            callbacks++
            if (callbacks == 1) assertTrue(nested.optional { allowance -> allowance.constrained } == true)
        })
        assertEquals("admitted", nested.optional { "admitted" })
        assertEquals(1, callbacks)
    }

    @Test fun allocationFailureClosesAdmissionAndPreservesOriginalFatalCause() {
        var pressure = DiagnosticCaptureMemoryPolicy.Pressure.NORMAL
        val gate = DiagnosticProcessingBudget.Admission({ pressure }, { pressure = DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY })
        val fatal = OutOfMemoryError("synthetic allocator fault")
        assertSame(fatal, runCatching { gate.optional<Nothing> { throw fatal } }.exceptionOrNull())
        var retried = false
        assertNull(gate.optional { retried = true })
        assertFalse(retried)
    }

    @Test fun largeUnicodeStructuredFieldsRetainTypedMetadataAndValidEnvelope() {
        val fields = linkedMapOf<String, Any?>("dispatched" to false, "attempt" to 2, "elapsedMs" to 17L)
        repeat(200) { fields["label$it"] = "私🙂".repeat(2000) }
        val value = structuredDiagnosticEventMessage("ATTEMPT_COMPLETED", fields)
        assertTrue(value.length <= 6000)
        assertTrue(value.toByteArray(Charsets.UTF_8).size <= 6000)
        val record = Json.parseToJsonElement(value).jsonObject
        assertEquals("ATTEMPT_COMPLETED", record.getValue("event").jsonPrimitive.content)
        val metadata = record.getValue("fields").jsonObject
        assertEquals("false", metadata.getValue("dispatched").jsonPrimitive.content)
        assertEquals("2", metadata.getValue("attempt").jsonPrimitive.content)
        assertFalse(value.contains("私"))
    }

    @Test fun exportChecksEscapedOutputAndOversizedIdentityBeforeSerialization() {
        val controls = structuredDiagnosticLine("2026-12-13T12:00:00Z W/Test: " + "\u0001".repeat(7000))
        assertTrue(controls.length <= 16 * 1024)
        assertTrue(controls.toByteArray(Charsets.UTF_8).size <= 32 * 1024)
        assertEquals("true", Json.parseToJsonElement(controls).jsonObject.getValue("contentOmitted").jsonPrimitive.content)
        val identity = structuredDiagnosticLine("2026-12-13T12:00:00Z W/Test: phase=FAILED", captureIdentity = "PRIVATE_CANARY".repeat(10_000))
        assertFalse(identity.contains("PRIVATE_CANARY"))
        assertEquals("false", Json.parseToJsonElement(identity).jsonObject.getValue("countAsIssue").jsonPrimitive.content)
    }

    @Test fun historicalAndProviderExportsAdmitSourceWorkBeforeFormatting() {
        val huge = "PRIVATE_CANARY".repeat(10_000)
        val history = buildJsonObject {
            put("event", "WORKER_EXIT_OBSERVED")
            put("time", 1_000)
            put("detail", huge)
            put("fields", buildJsonObject { put("exitConfirmed", true) })
        }
        val retained = runtimeIncidentLine(history)
        assertFalse(retained.contains("PRIVATE_CANARY"))
        assertTrue(retained.contains("exitConfirmed=true"))
        val record = dev.chungjungsoo.gptmobile.data.free.FreeProviderFailureRecord(
            time = 1_000, failureId = "failure-1", provider = "fixture", endpoint = "https://example.test",
            model = "model", profileUid = null, chatId = 41, stage = "transport", message = huge
        )
        assertEquals(DiagnosticProcessingBudget.OMITTED, providerFailureLine(record))
        assertTrue(providerFailureLine(record.copy(message = "bounded failure", status = 503)).contains("failure-1"))
    }
}
