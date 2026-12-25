package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic shape only: no uploaded message, repository name, credential or prompt is reproduced. */
class DiagnosticIntelligenceCoverageTest {
    private fun objectOf(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject
    private fun gate(pressure: DiagnosticCaptureMemoryPolicy.Pressure = DiagnosticCaptureMemoryPolicy.Pressure.NORMAL) =
        DiagnosticProcessingBudget.Admission({ pressure }, {})

    @Test fun pressureOmissionRetainsIdentitySourceAndKnownFailureWithoutCopyingPrivateContent() {
        val line = "2026-12-14T12:00:00Z I/ToolCatalog: eventId=event-a · runId=run-a · TOOLS_OMITTED · connection=search · discoveryState=FAILED · errorCode=CONNECT_TIMEOUT · message=PRIVATE_CANARY"
        val row = objectOf(structuredDiagnosticLine(line, "current.log", captureIdentity = "event-a", incidentId = "catalog-a", sourceLine = 8, processing = gate(DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)))
        assertEquals(JsonPrimitive("omitted_event"), row["kind"])
        assertEquals(JsonPrimitive("event-a"), row["eventId"])
        assertEquals(JsonPrimitive("run-a"), row["runId"])
        assertEquals(JsonPrimitive(8), row["sourceLine"])
        assertEquals(JsonPrimitive("PRESSURE_CONSTRAINED"), row["omissionReason"])
        assertEquals(JsonPrimitive(true), row["observedFailure"])
        assertFalse(row.toString().contains("PRIVATE_CANARY"))
    }

    @Test fun typedTerminalIdentitySurvivesExportRefusalBeforeOptionalTreeParsing() {
        val typed = """{"schema":"gptmobile.diagnostic-event.v1","event":"INVOCATION_FAILED","fields":{"runId":"run-a","invocationId":"invoke-a","status":"FAILED","dispatched":false,"errorCode":"CAPABILITY_UNAVAILABLE","prompt":"PRIVATE_CANARY","details":{"invocationId":"foreign"}}}"""
        val row = objectOf(structuredDiagnosticLine("2026-12-14T12:00:00Z E/Model: eventId=event-a · $typed", "current.log", sourceLine = 1, processing = gate(DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)))
        assertEquals(JsonPrimitive("INVOCATION_FAILED"), row["eventName"])
        assertEquals(JsonPrimitive("run-a"), row["runId"])
        assertEquals(JsonPrimitive("invoke-a"), row["invocationId"])
        assertEquals(JsonPrimitive(false), row["dispatched"])
        assertEquals(JsonPrimitive(true), row["observedFailure"])
        assertFalse(row.toString().contains("PRIVATE_CANARY"))
        assertFalse(row.toString().contains("foreign"))
    }

    @Test fun captureShapeReconcilesAllOccurrencesWhileUnknownOutcomesStayUnknown() {
        val summary = DiagnosticExportSummary()
        val constrained = gate(DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)
        repeat(2634) { index ->
            summary.accept(structuredDiagnosticLine("2026-12-14T12:00:00Z I/Agent: eventId=omitted-$index · phase=PREPARATION", "current.log", sourceLine = index + 1L, processing = constrained))
        }
        repeat(279) { index ->
            val row = structuredDiagnosticLine(DiagnosticProcessingBudget.OMITTED, "current.log", parentEventId = "parent", sequence = index + 1, captureIdentity = "continuation-$index", sourceLine = 2635 + index.toLong())
            val parsed = objectOf(row)
            assertEquals(JsonNull, parsed["originalLength"])
            assertEquals(JsonPrimitive(false), parsed["originalLengthKnown"])
            assertEquals(JsonPrimitive("BEFORE_EXPORT"), parsed["omissionStage"])
            summary.accept(row)
        }
        repeat(5) { index ->
            summary.accept(structuredDiagnosticLine("2026-12-14T12:00:00Z I/Tool: eventId=source-omitted-$index · ${DiagnosticProcessingBudget.OMITTED}", "current.log", sourceLine = 2914 + index.toLong()))
        }
        repeat(270) { index ->
            summary.accept(structuredDiagnosticLine("2026-12-14T12:00:00Z I/Agent: eventId=retained-$index · RUN_STARTED · runId=run-a", "current.log", sourceLine = 2919 + index.toLong()))
        }
        val result = objectOf(summary.line(3188))
        assertEquals(JsonPrimitive(3188), result["representedSourceOccurrences"])
        assertEquals(JsonPrimitive(true), result["sourceCountsReconcile"])
        assertEquals(JsonPrimitive(2918), result["omittedRecords"])
        assertEquals(JsonPrimitive(2639), result["omittedEventRecords"])
        assertEquals(JsonPrimitive(279), result["omittedContinuationRecords"])
        assertEquals(JsonPrimitive(2918), result["unknownOutcomeRecords"])
        assertEquals(JsonPrimitive("PARTIAL_EXPORT_LOWER_BOUND"), result["countCoverage"])
        assertEquals(JsonNull, result["wholeSessionFailureCount"])
        assertEquals(JsonPrimitive("INCOMPLETE_EVIDENCE"), result["retainedExportAssessment"])
    }

    @Test fun processingReasonsDistinguishPressureCapacityInputAndTraversalWithoutExceptionText() {
        var reason: DiagnosticProcessingBudget.Reason? = null
        fun observe(admission: DiagnosticProcessingBudget.Admission, action: (DiagnosticProcessingBudget.Allowance) -> String?) {
            assertNull(admission.observed({ value, _ -> reason = value }, action))
        }
        observe(gate(DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY)) { error("PRIVATE_CANARY") }
        assertEquals(DiagnosticProcessingBudget.Reason.PRESSURE_EMERGENCY, reason)
        observe(gate()) { allowance -> if (allowance.text("x".repeat(16385))) "unexpected" else null }
        assertEquals(DiagnosticProcessingBudget.Reason.INPUT_CHARACTERS, reason)
        observe(gate()) { allowance -> if (allowance.text("私".repeat(12000))) "unexpected" else null }
        assertEquals(DiagnosticProcessingBudget.Reason.INPUT_BYTES, reason)
        observe(gate()) { allowance ->
            repeat(257) { allowance.node(0) }
            null
        }
        assertEquals(DiagnosticProcessingBudget.Reason.NODE_LIMIT, reason)
        observe(gate()) { allowance ->
            allowance.node(33)
            null
        }
        assertEquals(DiagnosticProcessingBudget.Reason.DEPTH_LIMIT, reason)
        observe(gate()) { error("PRIVATE_CANARY") }
        assertEquals(DiagnosticProcessingBudget.Reason.PROCESSING_EXCEPTION, reason)
        observe(gate()) { throw NoClassDefFoundError("PRIVATE_CANARY") }
        assertEquals(DiagnosticProcessingBudget.Reason.LINKAGE_UNAVAILABLE, reason)
    }

    @Test fun producerRefusalIsReportedAndFatalOrCancellationNeverProduceFallbacks() {
        val admission = gate()
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val tasks = List(2) {
                pool.submit {
                    admission.optional {
                        ready.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            var reason: DiagnosticProcessingBudget.Reason? = null
            assertNull(admission.observed({ value, _ -> reason = value }) { "not entered" })
            assertEquals(DiagnosticProcessingBudget.Reason.PRODUCER_BUSY, reason)
            assertEquals(1L, admission.rejectionCounts()["PRODUCER_BUSY"])
            release.countDown()
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            var fallback = false
            val fatal = OutOfMemoryError("synthetic")
            assertSame(fatal, runCatching { admission.observed<Nothing>({ _, _ -> fallback = true }) { throw fatal } }.exceptionOrNull())
            val cancelled = java.util.concurrent.CancellationException("synthetic")
            assertSame(cancelled, runCatching { admission.observed<Nothing>({ _, _ -> fallback = true }) { throw cancelled } }.exceptionOrNull())
            assertFalse(fallback)
            assertEquals(mapOf("PRODUCER_BUSY" to 1L), admission.rejectionCounts())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun sevenIncompleteReceiptsBecomeTypedUnknownObjectsAndNeverHalfJson() {
        repeat(7) { index ->
            val broken = "{\"schema\":\"github.execution.v1\",\"call_id\":\"call-$index\",\"resource_context\":{\"domain\":\"NOT_MEASURED\"},\"message\":\"PRIVATE_CANARY"
            val stored = diagnosticMessageForStorage("Finished · callId=call-$index · executionReceipt=$broken", "Tool")
            val row = objectOf(structuredDiagnosticLine("2026-12-14T12:00:00Z I/Tool: $stored", "current.log", sourceLine = index + 1L))
            val receipt = row.getValue("fields").jsonObject.getValue("executionReceipt").jsonObject
            assertEquals(JsonPrimitive("UNAVAILABLE"), receipt["diagnostic_projection"])
            assertEquals(JsonPrimitive("UNKNOWN"), receipt["outcome"])
            assertEquals(JsonPrimitive("JSON_INCOMPLETE"), receipt["omissionReason"])
            assertTrue(row["contentOmitted"] == JsonPrimitive(true))
            assertFalse(row.toString().contains("PRIVATE_CANARY"))
        }
    }

    @Test fun projectionRetainsSafeBooleanWhilePrivateResultsAndPayloadStringsAreOmitted() {
        val original = objectOf("""{"schema":"github.execution.v1","call_id":"call-a","checkpoint_shared_result":true,"dispatched":false,"execution_state":"LOCAL_COMPLETED","message":"PRIVATE_CANARY","result":{"prompt":"PRIVATE_CANARY"},"task_completion":"NOT_MEASURED"}""")
        val projection = diagnosticReceiptProjection(original)
        assertEquals(JsonPrimitive(true), projection["checkpoint_shared_result"])
        assertEquals(JsonPrimitive(false), projection["dispatched"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), projection["task_completion"])
        assertFalse(projection.toString().contains("PRIVATE_CANARY"))
        val stored = requireNotNull(diagnosticTreeForStorage(projection, 8192, 16384))
        assertEquals(JsonPrimitive(true), objectOf(stored)["checkpoint_shared_result"])
        assertTrue(original.toString().contains("PRIVATE_CANARY"))
    }

    @Test fun receiptProjectionVisitsOnlyABoundedKeyPrefixOfLargeCanonicalReceipts() {
        val values = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("schema" to JsonPrimitive("github.execution.v1"), "call_id" to JsonPrimitive("call-a"))
        repeat(2000) { values["unused_$it"] = JsonPrimitive("PRIVATE_CANARY") }
        var visits = 0
        val guarded = object : Map<String, kotlinx.serialization.json.JsonElement> by values {
            override val keys: Set<String> get() = object : Set<String> by values.keys {
                override fun iterator(): Iterator<String> {
                    val iterator = values.keys.iterator()
                    return object : Iterator<String> {
                        override fun hasNext(): Boolean = iterator.hasNext()
                        override fun next(): String {
                            check(++visits <= 128)
                            return iterator.next()
                        }
                    }
                }
            }
        }
        val projected = diagnosticReceiptProjection(JsonObject(guarded))
        assertEquals(JsonPrimitive("call-a"), projected["call_id"])
        assertEquals(JsonPrimitive(2000), projected["omittedFieldCount"])
        assertTrue(visits <= 128)
        assertFalse(projected.toString().contains("PRIVATE_CANARY"))
    }

    @Test fun informationalCatalogFailureAndRecoveryRemainSeparateFromTaskOutcome() {
        val failed = "2026-12-14T12:00:00Z I/ToolCatalog: TOOLS_OMITTED · connection=search · discoveryState=FAILED · errorCode=CONNECT_TIMEOUT · count=6"
        val restored = "2026-12-14T12:00:02Z I/ToolCatalog: TOOLS_RESTORED · connection=search · discoveryState=READY · count=0"
        val tracker = DiagnosticIncidentTracker()
        listOf(failed, restored).forEachIndexed { index, line -> tracker.index(line, "row-$index", null) }
        tracker.finishIndex()
        val summary = DiagnosticExportSummary()
        listOf(failed, restored).forEachIndexed { index, line ->
            val association = tracker.accept(line, "row-$index", null)
            summary.accept(structuredDiagnosticLine(line, "current.log", captureIdentity = "row-$index", incidentId = association.id, incidentRoot = association.first, incidentOutcome = association.outcome))
        }
        val row = objectOf(summary.line(2))
        assertEquals(JsonPrimitive(1), row["observedFailureRecords"])
        assertEquals(JsonPrimitive(1), row["recoveredIncidents"])
        assertEquals(JsonPrimitive(0), row["unresolvedIncidents"])
        assertEquals(JsonPrimitive(0), row["failedRunAttempts"])
        assertEquals(JsonPrimitive(1), row["observedCatalogFailureRecords"])
        assertEquals(JsonPrimitive(1), row["recoveredCatalogDependencies"])
        assertEquals(JsonPrimitive(0), row["unresolvedCatalogDependencies"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), row["catalogFailureTaskImpact"])
        assertFalse(classifyDiagnostic("I", "ToolCatalog", "TOOLS_OMITTED · discoveryState=PENDING · errorCode=RESOLVING").actionable)
    }

    @Test fun phaseAggregationCountsHealthyObservationsAndKeepsEverySlowOrFailedTransition() {
        var now = 0L
        val coalescer = DiagnosticCoalescer { now }
        fun phase(duration: Long, completed: Boolean = true) = """{"schema":"github.evidence-phase.v1","phase":"PROTECTED_LOAD","started_monotonic_ns":$now,"duration_ns":$duration,"completed":$completed,"cache_hit":false,"authority":"OBSERVATION_ONLY"}"""
        val output = mutableListOf<Triple<String, String, String>>()
        repeat(100) { index ->
            now = index.toLong()
            output += coalescer.accept("ProtectedCheckpointPhase", phase((index % 4 + 1) * 1_000_000L), "I", 1)
        }
        output += coalescer.accept("ProtectedCheckpointPhase", phase(100_000_000), "I", 1)
        output += coalescer.accept("ProtectedCheckpointPhase", phase(1_000_000, false), "I", 1)
        output += coalescer.drain(1)
        assertEquals(4, output.size) // First sample, one aggregate, slow and unsuccessful.
        val aggregate = output.single { it.first == "DiagnosticPhase" }
        val fields = requireNotNull(parseStructuredDiagnosticEvent(aggregate.second)).fields
        assertEquals(JsonPrimitive(99), fields["aggregatedOccurrences"])
        assertEquals(JsonPrimitive(249_000_000L), fields["durationTotalNs"])
        assertEquals(JsonPrimitive(4_000_098L), fields["durationUnionNs"])
        assertEquals(JsonPrimitive(244_999_902L), fields["durationOverlapNs"])
        assertEquals(JsonPrimitive(true), fields["intervalCoverageComplete"])
        assertEquals(JsonPrimitive("SUPPRESSED_SAME_PHASE_INTERVALS_ONLY"), fields["timingScope"])
        val histogram = fields.getValue("durationHistogram").jsonObject
        assertEquals(99, histogram.values.sumOf { (it as JsonPrimitive).content.toInt() })
        assertTrue(output.any { it.second.contains("\"duration_ns\":100000000") })
        assertTrue(output.any { it.second.contains("\"completed\":false") })
        val summary = DiagnosticExportSummary()
        output.forEachIndexed { index, (tag, message, level) -> summary.accept(structuredDiagnosticLine("2026-12-14T12:00:00Z $level/$tag: $message", "current.log", captureIdentity = "phase-$index")) }
        val count = objectOf(summary.line(4))
        assertEquals(JsonPrimitive(true), count["sourceCountsReconcile"])
        assertEquals(JsonPrimitive(99), count["aggregatedPhaseOccurrences"])
        assertEquals(JsonPrimitive(102), count["observedPhaseOccurrences"])
        assertTrue(coalescer.drain(1).isEmpty())
    }

    @Test fun phaseCountsCannotCrossCaptureEpochOrPrivacyClear() {
        val coalescer = DiagnosticCoalescer { 1L }
        val phase = """{"schema":"github.evidence-phase.v1","phase":"PROTECTED_LOAD","started_monotonic_ns":1,"duration_ns":1000,"completed":true,"cache_hit":true,"authority":"OBSERVATION_ONLY"}"""
        repeat(2) { coalescer.accept("ProtectedCheckpointPhase", phase, "I", 1) }
        assertEquals(1, coalescer.accept("ProtectedCheckpointPhase", phase, "I", 2).size)
        assertTrue(coalescer.drain(1).isEmpty())
        coalescer.accept("ProtectedCheckpointPhase", phase, "I", 2)
        coalescer.clear()
        assertTrue(coalescer.drain().isEmpty())
    }

    @Test fun snapshotManifestBindsCounterBoundaryAndSourceHashWithoutTreatingLaterLossAsCorruption() {
        val folder = java.nio.file.Files.createTempDirectory("diagnostic-snapshot").toFile()
        try {
            val file = java.io.File(folder, "current.log").also { it.writeText("safe-one\nsafe-two\n") }
            val snapshot = DiagnosticLogSnapshot(listOf(DiagnosticLogSource("current.log", file, 2, file.length())), 1000, true, 147, droppedCriticalRecords = 1, captureEpoch = 8)
            val metadata = diagnosticSnapshotMetadata(snapshot, 1900, 8, 149, 1)
            assertEquals(JsonPrimitive(147), metadata["captureDroppedRecords"])
            assertEquals(JsonPrimitive(149), metadata["exportDroppedRecords"])
            assertEquals(JsonPrimitive(2), metadata["droppedAfterCapture"])
            val sources = metadata.getValue("sources") as kotlinx.serialization.json.JsonArray
            val source = sources.single().jsonObject
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(JsonPrimitive(hash), source["sha256"])
            assertEquals(JsonPrimitive(1), source["firstSourceLine"])
            assertEquals(JsonPrimitive(2), source["lastSourceLine"])
            val successor = diagnosticSnapshotMetadata(snapshot, 2000, 9, 0, 0)
            assertEquals(JsonNull, successor["droppedAfterCapture"])
            assertEquals(JsonPrimitive(false), successor["counterEpochsMatch"])
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun criticalTerminalMetadataSurvivesOrdinaryQueueFloodAndRejectsPrivatePayloads() {
        var ordinaryDropped = 0
        var criticalDropped = 0
        val queue = BoundedDiagnosticPendingQueue<Triple<String, String, String>>(4096, 2048, 8, 2) { if (it) criticalDropped++ else ordinaryDropped++ }
        repeat(50) { queue.offer(Triple("Debug", "ordinary-$it", "I"), 100, false) }
        val message = DiagnosticEventEnvelope.criticalEvent("PROVIDER_TRANSPORT_TERMINAL", mapOf("runId" to "run-a", "invocationId" to "invoke-a", "physicalAttemptId" to "attempt-a", "transport_outcome" to "FAILED", "http_request_body_completed" to true, "http_request_body_bytes" to 4096L, "http_tls_version" to "TLSv1.3", "http_protocol" to "h2", "inference_success" to "NOT_MEASURED", "prompt" to "PRIVATE_CANARY"), DiagnosticProcessingBudget.Reason.PRODUCER_BUSY)
        assertFalse(message.contains("PRIVATE_CANARY"))
        assertTrue(criticalDiagnosticRecord("Agent", message, "W"))
        assertTrue(queue.offer(Triple("Agent", message, "W"), message.length, true))
        val terminal = requireNotNull(queue.poll())
        val row = objectOf(structuredDiagnosticLine("2026-12-14T12:00:00Z W/Agent: ${terminal.second}", "critical.log", sourceLine = 1))
        assertEquals(JsonPrimitive("attempt-a"), row.getValue("fields").jsonObject["physicalAttemptId"])
        assertEquals(JsonPrimitive("TLSv1.3"), row.getValue("fields").jsonObject["http_tls_version"])
        assertEquals(JsonPrimitive(true), row["observedFailure"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), row.getValue("fields").jsonObject["inference_success"])
        assertTrue(ordinaryDropped > 0)
        assertEquals(0, criticalDropped)
    }

    @Test fun safeTransportProtocolLabelsAreRetainedAndUnknownLabelsAreNotCopied() {
        val projection = diagnosticReceiptProjection(objectOf("""{"http_tls_version":"TLSv1.3","http_protocol":"h2","http_request_body_completed":true,"http_last_observed_phase":"REQUEST_BODY_END"}"""))
        assertEquals(JsonPrimitive("TLSv1.3"), projection["http_tls_version"])
        assertEquals(JsonPrimitive("h2"), projection["http_protocol"])
        assertFalse(diagnosticReceiptProjection(objectOf("""{"http_protocol":"PRIVATE_CANARY"}""")).containsKey("http_protocol"))
        assertEquals(projection, diagnosticReceiptProjection(projection))
    }

    @Test fun reservedAndOmittedMetadataRejectCredentialAndPrivateAddressIdentifiers() {
        val canaries = listOf("sk-AAAAAAAAAAAA", "ghp_BBBBBBBBBBBB", "github_pat_CCCCCCCCCCCC", "10.12.13.14", "192.168.5.6", "100.70.1.2", "fd12:3456:7890::1", "call_10.12.13.14", "call_fd12:3456:7890::1", "fe90::1", "call_febf::1", "call_::1")
        for (canary in canaries) {
            val message = "Finished · callId=$canary · error=true"
            val compact = DiagnosticEventEnvelope.criticalMetadata("Tool", message, DiagnosticProcessingBudget.Reason.PRODUCER_BUSY)
            val typed = DiagnosticEventEnvelope.criticalEvent("INVOCATION_FAILED", mapOf("runId" to canary, "invocationId" to canary, "errorCode" to canary, "status" to "FAILED"), DiagnosticProcessingBudget.Reason.PRODUCER_BUSY)
            val omitted = structuredDiagnosticLine("2026-12-14T12:00:00Z E/Tool: $message", "critical.log", captureIdentity = canary, incidentId = canary, parentEventId = canary, sourceLine = 1, processing = gate(DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED))
            val receipt = diagnosticReceiptProjection(objectOf("""{"call_id":"$canary","tool_trace":{"call_id":"$canary"}}"""))
            for (safe in listOf(compact, typed, omitted, receipt.toString())) assertFalse(safe.contains(canary))
        }
    }

    @Test fun truncationWithoutAnOmissionMarkerStillMakesCoveragePartialAndOutcomeUnknown() {
        for (marker in listOf("truncatedAtSource=true", "truncatedAtSnapshot=true", "truncatedAtRing=true")) {
            val summary = DiagnosticExportSummary()
            val line = structuredDiagnosticLine("2026-12-14T12:00:00Z I/Agent: RUN_PROGRESS · runId=run-a · $marker", "current.log", sourceLine = 1)
            val event = objectOf(line)
            assertEquals(JsonPrimitive(false), event["contentOmitted"])
            assertEquals(JsonPrimitive(true), event["truncatedAtSource"])
            summary.accept(line)
            val counts = objectOf(summary.line(1))
            assertEquals(JsonPrimitive("PARTIAL_EXPORT_LOWER_BOUND"), counts["countCoverage"])
            assertEquals(JsonPrimitive("INCOMPLETE_EVIDENCE"), counts["retainedExportAssessment"])
            assertEquals(JsonPrimitive(1), counts["truncatedRecords"])
            assertEquals(JsonPrimitive(1), counts["unknownOutcomeRecords"])
            assertEquals(JsonPrimitive(true), counts["observedFailureRecordsAreLowerBound"])
        }
        val summary = DiagnosticExportSummary()
        val long = structuredDiagnosticLine("2026-12-14T12:00:00Z I/Checks: " + "A".repeat(8020), "current.log", sourceLine = 1)
        summary.accept(long)
        assertEquals(JsonPrimitive("PARTIAL_EXPORT_LOWER_BOUND"), objectOf(summary.line(1))["countCoverage"])
    }

    @Test fun theReservedMetadataProducerIsSingleAndStillHonorsEmergencyAndFatalSemantics() {
        var pressure = DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED
        val admission = DiagnosticProcessingBudget.Admission({ pressure }, { pressure = DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY }, maximumProducers = 1)
        val ready = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val task = pool.submit {
                admission.optional {
                    ready.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            var reason: DiagnosticProcessingBudget.Reason? = null
            assertNull(admission.observed({ rejected, _ -> reason = rejected }) { "not admitted" })
            assertEquals(DiagnosticProcessingBudget.Reason.PRODUCER_BUSY, reason)
            release.countDown()
            task.get(5, TimeUnit.SECONDS)
            assertEquals("minimal metadata", admission.optional { "minimal metadata" })
            val fatal = OutOfMemoryError("synthetic")
            assertSame(fatal, runCatching { admission.optional<Nothing> { throw fatal } }.exceptionOrNull())
            assertNull(admission.optional { "no emergency fallback" })
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun writerUsesReservedCriticalMetadataWhileProducersAreBusyAndDoesNotRetryFailedIo() {
        val primary = gate()
        val reserved = DiagnosticProcessingBudget.Admission({ DiagnosticCaptureMemoryPolicy.Pressure.NORMAL }, {}, maximumProducers = 1)
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val entry = AppLogEntry(1, "I", "Agent", "RUN_TERMINAL · runId=run-a · status=FAILED · details=PRIVATE_CANARY", eventId = "critical-a")
        try {
            val tasks = List(2) {
                pool.submit {
                    primary.optional {
                        ready.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            var written: AppLogEntry? = null
            val retained = persistDiagnosticEntry(entry, primary, reserved, { true }) { written = it }
            assertEquals("critical-a", retained?.eventId)
            assertSame(retained, written)
            assertTrue(requireNotNull(written).message.contains("status=FAILED"))
            assertTrue(requireNotNull(written).message.contains("diagnosticOmissionReason=PRODUCER_BUSY"))
            assertFalse(requireNotNull(written).message.contains("PRIVATE_CANARY"))
            assertNull(persistDiagnosticEntry(entry, primary, reserved, { false }) { error("No recording reserve") })
            assertNull(persistDiagnosticEntry(entry.copy(tag = "Debug", message = "ordinary"), primary, reserved, { true }) { error("Ordinary content cannot use reserve") })
            release.countDown()
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            var writes = 0
            assertNull(
                persistDiagnosticEntry(entry, primary, reserved, { true }) {
                    writes++
                    throw java.io.IOException("Synthetic write failure")
                }
            )
            assertEquals(1, writes)
            val fatal = OutOfMemoryError("synthetic")
            assertSame(fatal, runCatching { persistDiagnosticEntry(entry, primary, reserved, { true }) { throw fatal } }.exceptionOrNull())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
