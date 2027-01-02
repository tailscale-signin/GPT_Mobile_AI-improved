package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StagedDiagnosticCaptureTest {
    @Test fun journalPressureRecoversInPlaceWithoutLosingRecordsOrParkingLaterStages() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var free = 34 * mib
            var releases = 0
            var entered = 0
            val options = DiagnosticCaptureOptions(
                reducedMemory = true,
                cooperativeHeapRecovery = true,
                minimumHeadroomBytes = 4 * mib,
                memorySampler = { DiagnosticExportMemory(1, 256 * mib, 256 * mib, 256 * mib - free, free) },
                releaseOptionalCaches = {
                    releases++
                    free = 40 * mib
                }
            )
            val journal = stage("run_journal") { sink ->
                entered++
                repeat(1200) { index ->
                    if (index == 806) free = 3 * mib
                    sink.record("""{"sequence":$index}""")
                }
            }
            val later = stage("timeline") { it.record("""{"kind":"tail"}""") }
            val result = StagedDiagnosticCapture.capture(directory, "journal-recovery", listOf(journal, later), options)
            assertTrue(result.complete)
            assertEquals(1, releases)
            assertEquals(1, entered)
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
            ZipFile(result.file).use { zip ->
                assertEquals(1200, zip.getInputStream(zip.getEntry("run_journal.jsonl")).bufferedReader().useLines { it.count() })
                assertTrue(zip.getEntry("timeline.jsonl").size > 0)
            }
        }
    }

    private val available = DiagnosticCaptureOptions(minimumHeadroomBytes = 0)

    @Test fun largeWorkspaceRowsStreamAsOneLogicalRecordAndReuseOnlyCompletePayloads() = temporary { directory ->
        runBlocking {
            val payload = JsonPrimitive("🌱\n".repeat(5000))
            val rows = (1..2).map { id ->
                JsonObject(mapOf("table" to JsonPrimitive("workspace_records"), "rowId" to JsonPrimitive(id), "fields" to JsonObject(mapOf("payload" to payload))))
            }
            val workspace = stage("workspace") { sink ->
                rows.forEachIndexed { index, row ->
                    sink.sourceRecord(DiagnosticSourceRecord("workspace_records", index + 1L, 128, 64 * 1024, hydratedBytes = 50_000))
                    sink.redactedRecord(row, 2048)
                    sink.sourceRecord(null)
                }
            }
            val result = StagedDiagnosticCapture.capture(directory, "stream-workspace", listOf(workspace), available)
            assertTrue(result.complete)
            ZipFile(result.file).use { zip ->
                val records = zip.getInputStream(zip.getEntry("workspace.jsonl")).bufferedReader().useLines { lines ->
                    lines.map { Json.parseToJsonElement(it).jsonObject }.toList()
                }
                val chunks = records.dropLast(1)
                assertEquals(rows.first().toString(), chunks.joinToString("") { it.getValue("content").jsonPrimitive.content })
                assertEquals(JsonPrimitive(DiagnosticRecordChunks.sha256(rows.first().toString())), chunks.first()["recordSha256"])
                assertEquals(JsonPrimitive(1), records.last().getValue("fields").jsonObject.getValue("payload_ref").jsonObject["rowId"])
            }
        }
    }

    @Test fun journalAndTimelinePrecedeWorkspaceAndShrinkPagesBeforeHeapDeferral() = temporary { directory ->
        runBlocking {
            val sampleOrder = mutableListOf<String>()
            val sizes = mutableListOf<Int>()
            val mib = 1024L * 1024
            var headroom = 40 * mib
            val stages = listOf("workspace", "timeline", "run_journal").map { id ->
                stage(id) { sink ->
                    sampleOrder += id
                    if (id == "workspace") {
                        sink.checkBudget()
                        sizes += sink.sourcePageSize
                        headroom = 20 * mib
                        sink.checkBudget()
                        sizes += sink.sourcePageSize
                    }
                    sink.record(id)
                }
            }
            val result = StagedDiagnosticCapture.capture(
                directory,
                "journal-before-history",
                stages,
                available.copy(minimumHeadroomBytes = 16 * mib, memorySampler = { memory(headroom) })
            )
            assertTrue(result.complete)
            assertEquals(listOf("run_journal", "timeline", "workspace"), sampleOrder)
            assertEquals(listOf(16, 1), sizes)
        }
    }

    @Test fun reducedMemoryUsesSingleRowPagesBeforeAnyCriticalSourceAllocation() = temporary { directory ->
        runBlocking {
            val observedPages = mutableListOf<Int>()
            val result = StagedDiagnosticCapture.capture(
                directory,
                "critical-reduced-memory",
                listOf(
                    stage("latest", critical = true) { sink ->
                        observedPages += sink.sourcePageSize
                        sink.record("retained terminal state")
                    },
                    stage("journal") { sink ->
                        observedPages += sink.sourcePageSize
                        sink.record("retained receipt")
                    }
                ),
                available.copy(reducedMemory = true, memorySampler = { memory(headroom = 3L * 1024 * 1024) })
            )
            assertEquals(listOf(1, 1), observedPages)
            assertEquals(2L, result.usefulRecords)
            assertTrue(result.complete)
        }
    }

    @Test fun earlyInFlightPressureStreamsOtherLargeRowsAndKeepsSourcePagesSmallAfterGc() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var headroom = 128 * mib
            val sizes = mutableListOf<Int>()
            val row = JsonObject(
                mapOf(
                    "table" to JsonPrimitive("messages"),
                    "rowId" to JsonPrimitive(1),
                    "fields" to JsonObject(mapOf("content" to JsonPrimitive("🌱\n".repeat(5000))))
                )
            )
            val result = StagedDiagnosticCapture.capture(
                directory,
                "adaptive-source-reads",
                listOf(
                    stage("messages") { sink ->
                        sizes += sink.sourcePageSize
                        headroom = 48 * mib
                        sink.sourceRecord(DiagnosticSourceRecord("messages", 1L, 64 * 1024L, 64 * 1024))
                        // No intervening budget call: the sink must sample before serializing.
                        sink.redactedRecord(row, 2048)
                        sizes += sink.sourcePageSize
                        sink.sourceRecord(null)
                        headroom = 128 * mib
                        sink.checkBudget()
                        sizes += sink.sourcePageSize
                    }
                ),
                available.copy(
                    minimumHeadroomBytes = 4 * mib,
                    memorySampler = { DiagnosticExportMemory(1, 256 * mib, 256 * mib, 256 * mib - headroom, headroom) }
                )
            )
            assertTrue(result.manifest.toString(), result.complete)
            assertEquals(listOf(16, 1, 1), sizes)
            val guard = receipt(result, "messages").getValue("memoryGuard").jsonObject
            assertEquals(JsonPrimitive(1), guard["sourceReadPageSize"])
            assertEquals(JsonPrimitive(1L), guard["streamingRedactedWritesCompleted"])
            assertEquals(JsonPrimitive(48 * mib), guard["minimumObservedHeadroomBytes"])
            ZipFile(result.file).use { zip ->
                val chunks = zip.getInputStream(zip.getEntry("messages.jsonl")).bufferedReader().useLines { lines ->
                    lines.map { Json.parseToJsonElement(it).jsonObject }.toList()
                }
                assertEquals(row.toString(), chunks.joinToString("") { it.getValue("content").jsonPrimitive.content })
                assertEquals(JsonPrimitive(DiagnosticRecordChunks.sha256(row.toString())), chunks.first()["recordSha256"])
            }
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun skippedHeapRetryRetainsItsOwnAdmissionSampleWithoutAnotherSourceAttempt() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var attempts = 0
            var pressure = false
            var pressureSamples = 0
            val result = StagedDiagnosticCapture.capture(
                directory,
                "retry-sample",
                listOf(
                    stage("workspace") { sink ->
                        attempts++
                        pressure = true
                        sink.checkBudget()
                        error("The rejecting guard must stop source collection")
                    }
                ),
                available.copy(
                    minimumHeadroomBytes = 16 * mib,
                    memorySampler = {
                        val headroom = if (!pressure) {
                            32 * mib
                        } else {
                            when (pressureSamples++) {
                                0 -> 8 * mib
                                1 -> 24 * mib
                                2 -> 12 * mib
                                else -> 32 * mib
                            }
                        }
                        memory(headroom)
                    }
                )
            )
            val observed = receipt(result, "workspace")
            assertEquals(1, attempts)
            assertEquals(4, pressureSamples)
            assertFalse(result.complete)
            assertEquals("JavaHeapWorkDeferred", observed.text("errorClass"))
            assertEquals(JsonPrimitive(8 * mib), observed.getValue("heapDeferral").jsonObject.getValue("memory").jsonObject["javaHeadroomBytes"])
            assertEquals(JsonPrimitive(24 * mib), observed.getValue("memoryAfter").jsonObject["javaHeadroomBytes"])
            assertEquals(JsonPrimitive(32 * mib), result.manifest.getValue("memoryAtCompletion").jsonObject["javaHeadroomBytes"])
            assertEquals(JsonPrimitive("HEADROOM_BELOW_REQUIRED"), observed["heapPressureRetrySkipped"])
            assertEquals(JsonPrimitive(12 * mib), observed["retryHeadroomBytes"])
            assertEquals(JsonPrimitive(16 * mib), observed["retryRequiredHeadroomBytes"])
            assertFalse(observed.containsKey("heapPressureRetry"))
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun configurationPrecedesHistoryWithTheSameGuardAndResumableStageIdentity() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var pressure = false
            var interrupt = true
            var configurationCaptures = 0
            val order = mutableListOf<String>()
            val stages = listOf(
                DiagnosticCaptureStage("workspace", "workspace.jsonl", resumableRecords = true) { sink ->
                    order += "workspace"
                    val after = sink.resumeCursor?.get("afterRowId")?.jsonPrimitive?.content?.toInt() ?: 0
                    for (row in after + 1..3) {
                        if (row == 2 && interrupt) pressure = true
                        sink.checkBudget()
                        sink.logicalRecord { sink.record("{\"row\":$row}") }
                        sink.checkpoint(JsonObject(mapOf("afterRowId" to JsonPrimitive(row))))
                    }
                },
                DiagnosticCaptureStage("feature_settings", "feature-settings.jsonl", content = DiagnosticStageContent.CONFIGURATION) { sink ->
                    configurationCaptures++
                    order += "feature_settings"
                    sink.note("{\"configuration\":true}")
                }
            )
            val options = available.copy(minimumHeadroomBytes = 16 * mib, memorySampler = { memory(if (pressure) 12 * mib else 32 * mib) })
            val first = StagedDiagnosticCapture.capture(directory, "configuration-priority", stages, options)
            assertEquals(listOf("feature_settings", "workspace"), order)
            assertFalse(first.complete)
            assertEquals("COMPLETED", receipt(first, "feature_settings").text("status"))
            assertEquals(JsonPrimitive(16 * mib), receipt(first, "feature_settings").getValue("memoryGuard").jsonObject["minimumRequiredHeadroomBytes"])
            assertEquals(JsonPrimitive(1), receipt(first, "workspace").getValue("cursor").jsonObject["afterRowId"])
            val session = File(directory, "diagnostic-capture-checkpoints/${first.sessionId}/session.json")
            // This is the pre-change plan identity for the unchanged caller declarations above.
            val originalPlan = JsonPrimitive("2a9985408eb917edb3c227d4f10a4fb2f3e8f7f6ca1038c8b4b1193385a1093d")
            assertEquals(originalPlan, Json.parseToJsonElement(session.readText()).jsonObject["stagePlanHash"])
            pressure = false
            interrupt = false
            val resumed = StagedDiagnosticCapture.capture(directory, "configuration-priority", stages, options, first.sessionId)
            assertTrue(resumed.complete)
            assertEquals(first.sessionId, resumed.sessionId)
            assertEquals(originalPlan, Json.parseToJsonElement(session.readText()).jsonObject["stagePlanHash"])
            assertEquals(listOf("feature_settings", "workspace", "workspace"), order)
            assertEquals(1, configurationCaptures)
            assertEquals(JsonPrimitive(3), receipt(resumed, "workspace").getValue("cursor").jsonObject["afterRowId"])
            assertEquals(receipt(first, "workspace")["sha256"], receipt(resumed, "workspace").getValue("continuedFrom").jsonObject["sha256"])
            assertEquals(JsonPrimitive(2L), resumed.manifest["archivePart"])
            ZipFile(resumed.file).use { zip ->
                val tail = zip.getInputStream(zip.getEntry("workspace.jsonl")).bufferedReader().use { it.readLines() }
                assertEquals(listOf("{\"row\":2}", "{\"row\":3}"), tail)
            }
            assertEquals(resumed.manifest, StagedDiagnosticCapture.verify(resumed.file))
            val blocked = StagedDiagnosticCapture.capture(
                File(directory, "still-constrained"),
                "same-guard",
                listOf(stages.last()),
                options.copy(memorySampler = { memory(12 * mib) })
            )
            assertFalse(blocked.complete)
            assertEquals("JAVA_HEAP_PRESSURE", receipt(blocked, "feature_settings").text("omissionReason"))
            assertEquals(1, configurationCaptures)
        }
    }

    @Test fun heapRecoveryResumesCommittedRowsAndRetainsTheActualDeferralSample() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var pressureSamplePending = false
            var interrupt = true
            val pageSizes = mutableListOf<Int>()
            val rows = DiagnosticCaptureStage("workspace", "workspace.jsonl", resumableRecords = true) { sink ->
                pageSizes += sink.sourcePageSize
                val after = sink.resumeCursor?.get("afterRowId")?.jsonPrimitive?.content?.toInt() ?: 0
                for (row in after + 1..3) {
                    sink.sourceRecord(DiagnosticSourceRecord("workspace_records", row.toLong(), 2048L, 4096))
                    sink.logicalRecord {
                        sink.record("row-$row-a")
                        if (row == 2 && interrupt) {
                            interrupt = false
                            pressureSamplePending = true
                            sink.checkBudget()
                        }
                        sink.record("row-$row-b")
                    }
                    sink.checkpoint(JsonObject(mapOf("afterRowId" to JsonPrimitive(row))))
                    sink.sourceRecord(null)
                }
            }
            val result = StagedDiagnosticCapture.capture(
                directory,
                "heap-row-recovery",
                listOf(rows, stage("small", lowMemorySafe = true) { it.record("other evidence") }),
                available.copy(
                    minimumHeadroomBytes = 16 * mib,
                    memorySampler = {
                        val headroom = if (pressureSamplePending) 8 * mib else 32 * mib
                        pressureSamplePending = false
                        memory(headroom)
                    }
                )
            )
            assertTrue(result.manifest.toString(), result.complete)
            assertEquals(listOf(16, 1), pageSizes)
            val observed = receipt(result, "workspace")
            val deferred = observed.getValue("priorHeapDeferral").jsonObject
            assertEquals(JsonPrimitive("AT_BUDGET_DEFERRAL"), deferred["measurement"])
            assertEquals(JsonPrimitive(8 * mib), deferred.getValue("memory").jsonObject["javaHeadroomBytes"])
            assertEquals(JsonPrimitive(16 * mib), deferred["requiredHeadroomBytes"])
            assertEquals(JsonPrimitive(2L), deferred.getValue("sourceRecord").jsonObject["rowId"])
            assertEquals(JsonPrimitive(2048L), deferred.getValue("sourceRecord").jsonObject["sourceBytes"])
            assertEquals(JsonPrimitive(4096), deferred.getValue("sourceRecord").jsonObject["maximumSourceBytes"])
            assertEquals(JsonPrimitive(32 * mib), observed["retryHeadroomBytes"])
            assertEquals(JsonPrimitive(16 * mib), observed["retryRequiredHeadroomBytes"])
            assertEquals(JsonPrimitive(8 * mib), observed.getValue("priorMemoryGuard").jsonObject["minimumObservedHeadroomBytes"])
            assertEquals(JsonPrimitive(true), observed["cooperativeHeapRecovery"])
            ZipFile(result.file).use { zip ->
                val exported = zip.getInputStream(zip.getEntry("workspace.jsonl")).bufferedReader().use { it.readLines() }
                assertEquals(listOf("row-1-a", "row-1-b", "row-2-a", "row-2-b", "row-3-a", "row-3-b"), exported)
            }
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun recoveryNeverRetriesBelowTheOriginalStageHeadroomGuard() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "heap-guard",
                listOf(stage("workspace") { error("Insufficient headroom must stop before source access") }),
                available.copy(minimumHeadroomBytes = 16L * 1024 * 1024, memorySampler = { memory(12L * 1024 * 1024) })
            )
            val observed = receipt(result, "workspace")
            assertEquals("JAVA_HEAP_PRESSURE", observed.text("omissionReason"))
            assertEquals(null, observed["heapPressureRetry"])
            assertEquals(JsonPrimitive(12L * 1024 * 1024), observed.getValue("heapDeferral").jsonObject.getValue("memory").jsonObject["javaHeadroomBytes"])
            assertFalse(result.complete)
        }
    }

    @Test fun partialHeadroomRecoveryDoesNotRetryACollectorBelowItsActualThreshold() = temporary { directory ->
        runBlocking {
            var pressure = false
            var sampledPressure = false
            val result = StagedDiagnosticCapture.capture(
                directory,
                "insufficient-heap-recovery",
                listOf(
                    DiagnosticCaptureStage("workspace", "workspace.jsonl") { sink ->
                        pressure = true
                        sink.record("not yet retained")
                    }
                ),
                DiagnosticCaptureOptions(
                    minimumHeadroomBytes = 16L * 1024 * 1024,
                    memorySampler = {
                        val headroom = if (!pressure) {
                            32L * 1024 * 1024
                        } else if (!sampledPressure) {
                            2L * 1024 * 1024
                        } else {
                            10L * 1024 * 1024
                        }
                        if (pressure) sampledPressure = true
                        DiagnosticExportMemory.sample().copy(javaHeadroomBytes = headroom)
                    }
                )
            )
            assertFalse(result.complete)
            val failed = receipt(result, "workspace")
            assertEquals(JsonPrimitive("JAVA_HEAP_PRESSURE"), failed["omissionReason"])
            assertFalse(failed.containsKey("heapPressureRetry"))
            assertEquals(JsonPrimitive(16L * 1024 * 1024), failed.getValue("memoryGuard").jsonObject["minimumRequiredHeadroomBytes"])
        }
    }

    @Test fun transientHeapPressureRetainsTheRejectingSampleAfterMemoryRecovers() = temporary { directory ->
        runBlocking {
            var failNextCheck = false
            var attempts = 0
            val stage = DiagnosticCaptureStage("workspace", "workspace.jsonl") { sink ->
                attempts++
                if (attempts == 1) failNextCheck = true
                sink.record("retained workspace row")
            }
            val result = StagedDiagnosticCapture.capture(
                directory,
                "heap-pressure-evidence",
                listOf(stage),
                DiagnosticCaptureOptions(
                    minimumHeadroomBytes = 4L * 1024 * 1024,
                    memorySampler = {
                        val headroom = if (failNextCheck) 2L * 1024 * 1024 else 32L * 1024 * 1024
                        failNextCheck = false
                        DiagnosticExportMemory.sample().copy(javaHeadroomBytes = headroom)
                    }
                )
            )
            assertTrue(result.complete)
            assertEquals(2, attempts)
            val evidence = receipt(result, "workspace")
            val prior = evidence.getValue("priorMemoryGuard").jsonObject
            assertEquals(JsonPrimitive(4L * 1024 * 1024), prior["minimumRequiredHeadroomBytes"])
            assertEquals(JsonPrimitive(2L * 1024 * 1024), prior["minimumObservedHeadroomBytes"])
            assertEquals(JsonPrimitive(2L), prior["budgetChecks"])
            assertEquals(JsonPrimitive(2L * 1024 * 1024), evidence.getValue("priorHeapDeferral").jsonObject.getValue("memory").jsonObject["javaHeadroomBytes"])
            assertEquals(kotlinx.serialization.json.JsonNull, evidence["heapDeferral"])
            assertFalse(prior.containsKey("memoryAtPressure"))
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file, available.maxArchiveBytes))
        }
    }

    @Test fun lowMemorySafeRecoveryUsesItsActualGuardAndEachAttemptKeepsItsOwnMeasurements() = temporary { directory ->
        runBlocking {
            val mib = 1024L * 1024
            var attempts = 0
            val stage = DiagnosticCaptureStage("receipts", "receipts.jsonl", lowMemorySafe = true) { sink ->
                attempts++
                if (attempts == 1) throw JavaHeapWorkDeferred()
                sink.record("retained receipt")
            }
            val result = StagedDiagnosticCapture.capture(
                directory,
                "safe-stage-guard",
                listOf(stage),
                available.copy(
                    minimumHeadroomBytes = 16 * mib,
                    memorySampler = { memory(if (attempts < 2) 2 * mib else 8 * mib) }
                )
            )
            assertTrue(result.complete)
            assertEquals(2, attempts)
            val observed = receipt(result, "receipts")
            assertEquals(JsonPrimitive(mib), observed["retryRequiredHeadroomBytes"])
            assertEquals(JsonPrimitive(2 * mib), observed["retryHeadroomBytes"])
            val prior = observed.getValue("priorMemoryGuard").jsonObject
            val current = observed.getValue("memoryGuard").jsonObject
            assertEquals(JsonPrimitive(1L), prior["budgetChecks"])
            assertEquals(JsonPrimitive(2L), current["budgetChecks"])
            assertEquals(JsonPrimitive(mib), current["minimumRequiredHeadroomBytes"])
            assertEquals(kotlinx.serialization.json.JsonNull, observed["priorHeapDeferral"])
            assertEquals(kotlinx.serialization.json.JsonNull, observed["heapDeferral"])
        }
    }

    @Test fun repeatedHeapPressureUsesOneMoreTurnOnlyAfterDurableProgress() = temporary { directory ->
        runBlocking {
            suspend fun capture(key: String, progress: Boolean, rows: Int): Pair<List<Int>, List<String>> {
                val starts = mutableListOf<Int>()
                val stage = DiagnosticCaptureStage("workspace", "workspace.jsonl", resumableRecords = true) { sink ->
                    val after = sink.resumeCursor?.get("row")?.jsonPrimitive?.content?.toInt() ?: 0
                    starts += after
                    if (progress || starts.size == 1) {
                        val row = after + 1
                        sink.record("row-$row")
                        sink.checkpoint(JsonObject(mapOf("row" to JsonPrimitive(row))))
                        if (row == rows) return@DiagnosticCaptureStage
                    }
                    throw JavaHeapWorkDeferred()
                }
                val capture = StagedDiagnosticCapture.capture(directory, key, listOf(stage), available)
                assertEquals(progress && rows == 3, capture.complete)
                assertEquals(capture.manifest, StagedDiagnosticCapture.verify(capture.file))
                return starts to ZipFile(capture.file).use { zip ->
                    zip.getInputStream(zip.getEntry("workspace.jsonl")).bufferedReader().use { it.readLines() }
                }
            }
            assertEquals(listOf(0, 1, 2) to listOf("row-1", "row-2", "row-3"), capture("recovered", true, 3))
            assertEquals(listOf(0, 1) to listOf("row-1"), capture("stalled", false, 3))
            assertEquals(listOf(0, 1, 2) to listOf("row-1", "row-2", "row-3"), capture("bounded", true, 4))
        }
    }

    @Test fun heapDeferredSectionIsRetriedOnceAfterMeasuredHeadroomReturns() = temporary { directory ->
        runBlocking {
            var attempts = 0
            val stage = DiagnosticCaptureStage("receipts", "receipts.jsonl", lowMemorySafe = true) { sink ->
                attempts++
                if (attempts == 1) throw JavaHeapWorkDeferred()
                sink.record("retained receipt")
            }
            val result = StagedDiagnosticCapture.capture(
                directory,
                "heap-retry",
                listOf(stage),
                available.copy(
                    memorySampler = { DiagnosticExportMemory.sample().copy(javaHeadroomBytes = 32L * 1024 * 1024) }
                )
            )
            assertTrue(result.complete)
            assertEquals(2, attempts)
            assertEquals(JsonPrimitive(true), receipt(result, "receipts")["heapPressureRetry"])
        }
    }

    @Test fun missingUnrecordedLogsRequireNewCaptureInsteadOfImpossibleResume() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(directory, "logs-disabled", listOf(stage("logs") { it.omit("TRACKING_DISABLED_NO_RETAINED_LOGS") }), available)
            assertEquals(JsonPrimitive(false), result.manifest["continuationAvailable"])
            assertEquals(JsonPrimitive(false), result.manifest["resumable"])
            assertEquals(JsonPrimitive("NEW_CAPTURE_REQUIRED"), result.manifest["recoveryAction"])
            assertTrue(result.manifest["recovery"].toString().contains("reproduce"))
        }
    }

    @Test fun protectedSourceLimitsDoNotRecommendRepeatingTheSameCaptureOrEnablingLogs() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "protected-source-limit",
                listOf(
                    stage("workspace") { sink ->
                        sink.record("retained summary")
                        sink.omit("PROTECTED_PAYLOAD_BYTE_LIMIT")
                    }
                ),
                available
            )
            assertFalse(result.complete)
            assertFalse(result.retryRecommended)
            assertEquals(JsonPrimitive(true), result.manifest["needsAttention"])
            assertTrue(result.file.name.startsWith("partial-diagnostics-"))
            assertEquals(JsonPrimitive(false), result.manifest["resumable"])
            assertEquals(JsonPrimitive(DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED), result.manifest["recoveryAction"])
            val guidance = result.manifest.getValue("recovery").jsonPrimitive.content
            assertTrue(guidance.contains("safe export limits"))
            assertFalse(guidance.contains("Enable the relevant recorder"))
            assertFalse(guidance.contains("start a new capture"))
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
            assertNull(StagedDiagnosticCapture.findResumableSession(directory, "protected-source-limit"))
        }
    }

    @Test fun protectedSourceOnlySessionRemainsAvailableForHandoffAndExplicitCapture() = temporary { directory ->
        runBlocking {
            val source = stage("workspace") { sink ->
                sink.record("retained summary")
                sink.omit("PROTECTED_PAYLOAD_BYTE_LIMIT")
            }
            val first = StagedDiagnosticCapture.capture(directory, "protected-handoff", listOf(source), available.copy(deferArchiveHandoff = true))
            assertFalse(first.retryRecommended)
            assertEquals(first.sessionId, StagedDiagnosticCapture.findResumableSession(directory, "protected-handoff"))
            assertNotNull(StagedDiagnosticCapture.pendingArchive(directory, "protected-handoff", first.sessionId))
            first.file.copyTo(File(directory, "delivered.zip"))
            StagedDiagnosticCapture.acknowledgeArchiveHandoff(directory, first)
            assertNull(StagedDiagnosticCapture.findResumableSession(directory, "protected-handoff"))
            val sessionFile = File(directory, "diagnostic-capture-checkpoints/${first.sessionId}/session.json")
            val saved = Json.parseToJsonElement(sessionFile.readText()).jsonObject
            val legacy = JsonObject(saved - setOf("resumable", "recoveryAction", "needsAttention") + ("retryRecommended" to JsonPrimitive(true)))
            sessionFile.writeText(legacy.toString())
            assertEquals(first.sessionId, StagedDiagnosticCapture.findResumableSession(directory, "protected-handoff"))
            sessionFile.writeText(saved.toString())

            val explicit = StagedDiagnosticCapture.capture(directory, "protected-handoff", listOf(source), available, first.sessionId)
            assertFalse(explicit.complete)
            assertFalse(explicit.retryRecommended)
            assertEquals(JsonPrimitive(DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED), explicit.manifest["recoveryAction"])
            assertEquals(explicit.manifest, StagedDiagnosticCapture.verify(explicit.file))
        }
    }

    @Test fun protectedOmissionsDoNotHideAnIndependentUnfinishedCollector() = temporary { directory ->
        runBlocking {
            var failed = false
            val stages = listOf(
                stage("workspace") { sink ->
                    sink.record("retained protected summary")
                    sink.omit("PROTECTED_PAYLOAD_BYTE_LIMIT")
                },
                stage("recent_logs") { sink ->
                    if (!failed) {
                        failed = true
                        throw IOException("retained log source temporarily unavailable")
                    }
                    sink.record("retained log")
                }
            )
            val first = StagedDiagnosticCapture.capture(directory, "mixed-recovery", stages, available)
            assertTrue(first.retryRecommended)
            assertEquals(JsonPrimitive(true), first.manifest["needsAttention"])
            assertEquals(JsonPrimitive(true), first.manifest["resumable"])
            assertEquals(first.sessionId, StagedDiagnosticCapture.findResumableSession(directory, "mixed-recovery"))
            val recovered = StagedDiagnosticCapture.capture(directory, "mixed-recovery", stages, available, first.sessionId)
            assertFalse(recovered.complete)
            assertFalse(recovered.retryRecommended)
            assertEquals(JsonPrimitive(DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED), recovered.manifest["recoveryAction"])
            assertNull(StagedDiagnosticCapture.findResumableSession(directory, "mixed-recovery"))
            assertEquals(recovered.manifest, StagedDiagnosticCapture.verify(recovered.file))
        }
    }

    @Test fun legacySourceLimitRetryFlagsRemainReadableButNewAttentionClaimsAreVerified() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "legacy-source-limit",
                listOf(
                    stage("workspace") { sink ->
                        sink.record("retained summary")
                        sink.omit("PROTECTED_PAYLOAD_BYTE_LIMIT")
                    }
                ),
                available
            )
            fun archive(name: String, manifest: JsonObject): File = File(directory, name).also { destination ->
                ZipFile(result.file).use { source ->
                    ZipOutputStream(destination.outputStream()).use { output ->
                        source.entries().asSequence().forEach { entry ->
                            output.putNextEntry(ZipEntry(entry.name))
                            if (entry.name == "manifest.json") output.write(manifest.toString().toByteArray()) else source.getInputStream(entry).use { it.copyTo(output) }
                            output.closeEntry()
                        }
                    }
                }
            }
            val legacy = JsonObject(result.manifest - "needsAttention" + ("retryRecommended" to JsonPrimitive(true)))
            assertEquals(legacy, StagedDiagnosticCapture.verify(archive("legacy.zip", legacy)))
            val misleading = JsonObject(result.manifest + ("needsAttention" to JsonPrimitive(false)))
            assertTrue(runCatching { StagedDiagnosticCapture.verify(archive("misleading.zip", misleading)) }.isFailure)
        }
    }

    @Test fun mixedSourceLimitsAndDisabledLogsKeepBothRecoveryRequirements() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "mixed-source-limits",
                listOf(
                    stage("workspace") { it.omit("PROTECTED_METADATA_LIMIT") },
                    stage("critical_logs", critical = true) { it.omit("TRACKING_DISABLED_NO_RETAINED_LOGS") }
                ),
                available
            )
            assertEquals(JsonPrimitive("NEW_CAPTURE_REQUIRED"), result.manifest["recoveryAction"])
            val guidance = result.manifest.getValue("recovery").jsonPrimitive.content
            assertTrue(guidance.contains("reproduce the issue"))
            assertTrue(guidance.contains("safe export limits"))
        }
    }

    @Test fun metadataOnlyInvocationSectionExplainsMissingHistoryWithoutInflatingCallCounts() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(directory, "empty-invocations", listOf(stage("invocations") { it.note("retained table has no rows") }), available)
            val coverage = result.manifest.getValue("invocationCoverage").jsonObject
            assertEquals(JsonPrimitive("NO_RETAINED_EVIDENCE"), coverage["availability"])
            assertEquals(JsonPrimitive(0L), coverage["exportEvidenceRecords"])
            assertEquals(kotlinx.serialization.json.JsonNull, coverage["totalModelCalls"])
            assertEquals(JsonPrimitive(0L), result.manifest["usefulRecords"])
        }
    }

    @Test fun mixedCriticalAvailabilityNamesTheMissingSourceInsteadOfImplyingAllEvidenceIsEmpty() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "mixed-critical",
                listOf(
                    stage("latest_state", critical = true) { it.record("retained failure") },
                    stage("critical_logs", critical = true) { it.omit("TRACKING_DISABLED_NO_RETAINED_LOGS") }
                ),
                available
            )
            val availability = result.manifest.getValue("evidenceAvailability").jsonObject
            assertEquals(JsonPrimitive(2), availability["criticalSectionCount"])
            assertEquals(JsonPrimitive(1), availability["criticalSectionsWithEvidence"])
            assertEquals(JsonPrimitive(1), availability["criticalSectionsWithoutEvidence"])
            assertEquals(JsonPrimitive(0L), availability["applicationLogRecords"])
            assertEquals(JsonArray(listOf(JsonPrimitive("critical_logs"))), availability["emptyCriticalSections"])
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun stageTraceClosesOnFailureAndIsNotReopenedForReusedEvidence() = temporary { directory ->
        runBlocking {
            val observations = mutableListOf<String>()
            val options = available.copy(traceStage = { stage ->
                observations += "start:$stage"
                val end: () -> Unit = { observations += "end:$stage" }
                end
            })
            var retry = false
            val stages = listOf(
                stage("retained") { it.record("valid") },
                stage("failed") {
                    if (!retry) throw IOException("interrupted")
                    it.record("recovered")
                }
            )
            val first = StagedDiagnosticCapture.capture(directory, "trace", stages, options)
            assertEquals(JsonPrimitive(false), first.manifest["continuationAvailable"])
            assertEquals(JsonPrimitive(true), first.manifest["resumable"])
            assertEquals(JsonPrimitive("RESUME_UNFINISHED_COLLECTION"), first.manifest["recoveryAction"])
            assertEquals(listOf("start:retained", "end:retained", "start:failed", "end:failed"), observations)
            observations.clear()
            retry = true
            StagedDiagnosticCapture.capture(directory, "trace", stages, options, first.sessionId)
            assertEquals(listOf("start:failed", "end:failed"), observations)
        }
    }

    @Test fun availabilityAndMissingEvidenceSeparateEmptyFromFailedCapture() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "availability",
                listOf(
                    stage("empty") { it.note("metadata") },
                    stage("failed") { throw IOException("private source") },
                    stage("partial") {
                        it.record("retained")
                        it.omit("EVIDENCE_MISSING")
                    },
                    stage("complete") { it.record("retained") }
                ),
                available
            )
            assertEquals("METADATA_ONLY", receipt(result, "empty").text("availability"))
            assertEquals("UNAVAILABLE", receipt(result, "failed").text("availability"))
            assertEquals("PARTIAL", receipt(result, "partial").text("availability"))
            assertEquals("AVAILABLE", receipt(result, "complete").text("availability"))
            assertEquals(JsonPrimitive(50), result.manifest["captureCompletionPercent"])
            val missing = result.manifest["missingEvidence"] as JsonArray
            assertEquals(setOf("failed", "partial"), missing.map { it.jsonObject.text("stage") }.toSet())
            assertFalse(result.manifest.toString().contains("private source"))
        }
    }

    @Test fun configurationAndAbsentRecordsHaveDifferentManifestLabels() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "configuration",
                listOf(
                    DiagnosticCaptureStage("settings", "settings.jsonl", content = DiagnosticStageContent.CONFIGURATION) { it.note("configuration") },
                    stage("empty") { }
                ),
                available
            )
            assertEquals("CONFIGURATION_ONLY", receipt(result, "settings").text("availability"))
            assertEquals(JsonPrimitive(1L), receipt(result, "settings")["metadataRecords"])
            assertEquals(JsonPrimitive(0L), receipt(result, "settings")["evidenceRecords"])
            assertEquals("EMPTY_RETAINED", receipt(result, "empty").text("availability"))
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun failedStageFileOpenStillPublishesOtherSections() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "damaged-working-file",
                listOf(
                    stage("logs", critical = true) { it.record("retained-critical-failure") },
                    stage("conversation") { error("The blocked file must fail before source capture") },
                    stage("profiles") { it.record("retained-profile") }
                ),
                available.copy(onSessionReady = { session ->
                    check(File(session, "conversation.jsonl.partial").mkdir())
                })
            )
            assertFalse(result.complete)
            assertEquals(2L, result.usefulRecords)
            assertEquals("FAILED", receipt(result, "conversation").text("status"))
            assertEquals("SOURCE_IO_FAILURE", receipt(result, "conversation").text("omissionReason"))
            ZipFile(result.file).use { zip ->
                assertEquals(0L, zip.getEntry("conversation.jsonl").size)
                assertEquals("retained-critical-failure\n", zip.getInputStream(zip.getEntry("logs.jsonl")).reader().readText())
                assertEquals("retained-profile\n", zip.getInputStream(zip.getEntry("profiles.jsonl")).reader().readText())
            }
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun failedConversationRetainsCriticalEvidenceAndIndependentStages() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "chat-6-revision-1",
                listOf(
                    stage("conversation") {
                        it.record("message-one")
                        throw IOException("private-error-canary")
                    },
                    stage("profiles") { it.record("redacted-profile") },
                    stage("logs", critical = true) { it.record("recorded-tool-failure") }
                ),
                available
            )
            assertFalse(result.complete)
            assertTrue(result.retryRecommended)
            assertEquals(3L, result.usefulRecords)
            assertEquals("PARTIAL", receipt(result, "conversation").text("status"))
            assertEquals("SOURCE_IO_FAILURE", receipt(result, "conversation").text("omissionReason"))
            assertFalse(result.manifest.toString().contains("private-error-canary"))
            ZipFile(result.file).use { zip ->
                assertEquals("logs.jsonl", zip.entries().nextElement().name)
                assertEquals("message-one\n", zip.getInputStream(zip.getEntry("conversation.jsonl")).reader().readText())
            }
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        }
    }

    @Test fun emptyLogsRemainEmptyEvenWhenAnExplanationWasWritten() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "empty",
                listOf(stage("logs", critical = true) { it.note("capture disabled; no retained log records") }),
                available
            )
            assertEquals(0L, result.usefulRecords)
            assertTrue(result.retryRecommended)
            assertEquals("EMPTY", receipt(result, "logs").text("status"))
            assertEquals("0", receipt(result, "logs").text("evidenceRecords"))
            assertEquals("1", receipt(result, "logs").text("records"))
            assertEquals(JsonPrimitive(false), result.manifest["criticalEvidenceAvailable"])
            assertEquals(JsonPrimitive(false), result.manifest["capturedFully"])
            assertEquals(result.sessionId, StagedDiagnosticCapture.findResumableSession(directory, "empty"))
            StagedDiagnosticCapture.verify(result.file)
        }
    }

    @Test fun emptyStageIsRetriedInsteadOfPermanentlyReusingEmptyEvidence() = temporary { directory ->
        runBlocking {
            var availableLog = false
            val stages = listOf(stage("logs", critical = true) { if (availableLog) it.record("newly-available-log") })
            val initial = StagedDiagnosticCapture.capture(directory, "same-source", stages, available)
            availableLog = true
            val retry = StagedDiagnosticCapture.capture(directory, "same-source", stages, available, initial.sessionId)
            assertEquals(1L, retry.usefulRecords)
            assertFalse(retry.retryRecommended)
            assertNotEquals(initial.file, retry.file)
        }
    }

    @Test fun omissionIsExplicitAndDoesNotStopLaterStages() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "omissions",
                listOf(
                    stage("tools") {
                        it.record("retained-receipt")
                        it.omit("OVERSIZED_SOURCE_ROW", 2)
                    },
                    stage("research") { it.record("retained-research") }
                ),
                available
            )
            assertFalse(result.complete)
            assertEquals("PARTIAL", receipt(result, "tools").text("status"))
            assertEquals(JsonPrimitive(2L), receipt(result, "tools")["omissions"]!!.jsonObject["OVERSIZED_SOURCE_ROW"])
            assertEquals("COMPLETED", receipt(result, "research").text("status"))
        }
    }

    @Test fun largeHistoryIsConsumedOneRecordAtATime() = temporary { directory ->
        runBlocking {
            var produced = 0
            val result = StagedDiagnosticCapture.capture(
                directory,
                "large",
                listOf(
                    stage("conversation") { sink ->
                        repeat(40_000) { index ->
                            sink.record("$index:" + "bounded record ".repeat(10))
                            produced++
                        }
                    }
                ),
                available
            )
            assertTrue(result.complete)
            assertEquals(40_000, produced)
            assertEquals(40_000L, result.usefulRecords)
            assertEquals("40000", receipt(result, "conversation").text("records"))
            StagedDiagnosticCapture.verify(result.file)
        }
    }

    @Test fun recordLimitRetainsCompletePrecedingRecords() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "record-limit",
                listOf(
                    stage("conversation") {
                        it.record("first")
                        it.record("x".repeat(300))
                    },
                    stage("profiles") { it.record("last") }
                ),
                available.copy(maxRecordBytes = 128)
            )
            assertEquals("RECORD_BYTE_LIMIT", receipt(result, "conversation").text("omissionReason"))
            assertEquals("1", receipt(result, "conversation").text("records"))
            assertEquals(2L, result.usefulRecords)
            StagedDiagnosticCapture.verify(result.file)
            assertFalse(directory.walk().any { it.isFile && it.name.endsWith(".partial") })
        }
    }

    @Test fun heapPressureDefersExpensiveStageAndStillCapturesSmallStages() = temporary { directory ->
        runBlocking {
            val constrained = DiagnosticCaptureOptions(memorySampler = { memory(headroom = 2L * 1024 * 1024) })
            var expensiveCalled = false
            val result = StagedDiagnosticCapture.capture(
                directory,
                "low-memory",
                listOf(
                    stage("logs", critical = true) { it.record("crash") },
                    stage("conversation") {
                        expensiveCalled = true
                        it.record("large")
                    },
                    stage("profiles", lowMemorySafe = true) { it.record("profile") }
                ),
                constrained
            )
            assertFalse(expensiveCalled)
            assertEquals("JAVA_HEAP_PRESSURE", receipt(result, "conversation").text("omissionReason"))
            assertEquals(2L, result.usefulRecords)
            assertTrue(result.retryRecommended)
        }
    }

    @Test fun allocationFailurePreservesEvidenceAndDoesNotSuppressNextStage() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "allocation-failure",
                listOf(
                    stage("tools") {
                        it.record("completed receipt")
                        throw OutOfMemoryError("sensitive-canary")
                    },
                    stage("profiles", lowMemorySafe = true) { it.record("profile") }
                ),
                available
            )
            assertEquals("PARTIAL", receipt(result, "tools").text("status"))
            assertEquals("JAVA_HEAP_PRESSURE", receipt(result, "tools").text("omissionReason"))
            assertEquals("COMPLETED", receipt(result, "profiles").text("status"))
            assertFalse(result.manifest.toString().contains("sensitive-canary"))
        }
    }

    @Test fun cancellationLeavesCheckpointAndResumeReusesVerifiedCompletedStage() = temporary { directory ->
        runBlocking {
            var firstCalls = 0
            var interrupted = true
            val stages = listOf(
                stage("logs", critical = true) {
                    firstCalls++
                    it.record("critical")
                },
                stage("conversation") {
                    if (interrupted) throw CancellationException("backgrounded")
                    it.record("resumed-message")
                }
            )
            val failure = runCatching { StagedDiagnosticCapture.capture(directory, "frozen-chat", stages, available) }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertTrue(directory.listFiles().orEmpty().none { it.extension == "zip" })
            val session = StagedDiagnosticCapture.findResumableSession(directory, "frozen-chat")
            assertNotNull(session)
            interrupted = false
            val resumed = StagedDiagnosticCapture.capture(directory, "frozen-chat", stages, available, session)
            assertTrue(resumed.complete)
            assertEquals(1, firstCalls)
            assertEquals(JsonPrimitive(true), receipt(resumed, "logs")["reusedCheckpoint"])
            assertEquals(null, StagedDiagnosticCapture.findResumableSession(directory, "frozen-chat"))
        }
    }

    @Test fun historyByteLimitCannotStarveLaterSmallSections() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(
                directory,
                "source",
                listOf(
                    DiagnosticCaptureStage("history", "history.jsonl") { sink -> repeat(2048) { sink.record("x".repeat(1024)) } },
                    DiagnosticCaptureStage("profiles", "profiles.jsonl", lowMemorySafe = true) { it.record("profile") },
                    DiagnosticCaptureStage("logs", "critical.log", critical = true) { it.record("critical-event") }
                ),
                available.copy(maxRecordBytes = 4096, maxStageBytes = 1024L * 1024, maxArchiveBytes = 1024L * 1024)
            )
            assertFalse(result.complete)
            assertEquals("PARTIAL", receipt(result, "history").text("status"))
            assertEquals("COMPLETED", receipt(result, "profiles").text("status"))
            ZipFile(result.file).use { zip -> assertEquals("critical.log", zip.entries().nextElement().name) }
            StagedDiagnosticCapture.verify(result.file, 1024L * 1024)
        }
    }

    @Test fun resumeRejectsChangedSourceAndPathTraversal() = temporary { directory ->
        runBlocking {
            val stages = listOf(stage("logs", critical = true) { it.record("log") })
            val result = StagedDiagnosticCapture.capture(directory, "chat-1", stages, available)
            assertTrue(runCatching { StagedDiagnosticCapture.capture(directory, "chat-2", stages, available, result.sessionId) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { StagedDiagnosticCapture.capture(directory, "chat-1", stages, available, "../outside") }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun corruptedCompletedCheckpointIsRecaptured() = temporary { directory ->
        runBlocking {
            var calls = 0
            val stages = listOf(
                stage("logs", critical = true) {
                    calls++
                    it.record("authentic-$calls")
                }
            )
            val first = StagedDiagnosticCapture.capture(directory, "same", stages, available)
            File(directory, "diagnostic-capture-checkpoints/${first.sessionId}/logs.jsonl").writeText("corrupt\n")
            val resumed = StagedDiagnosticCapture.capture(directory, "same", stages, available, first.sessionId)
            assertEquals(2, calls)
            assertEquals(JsonPrimitive(false), receipt(resumed, "logs")["reusedCheckpoint"])
            StagedDiagnosticCapture.verify(resumed.file)
        }
    }

    @Test fun concurrentBackgroundExportFailsBusyAndGateIsReleased() = temporary { directory ->
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val active = async(Dispatchers.IO) {
                StagedDiagnosticCapture.capture(
                    directory,
                    "background",
                    listOf(
                        stage("logs") {
                            entered.complete(Unit)
                            release.await()
                            it.record("background-record")
                        }
                    ),
                    available
                )
            }
            entered.await()
            val rejected = runCatching { StagedDiagnosticCapture.capture(directory, "second", listOf(stage("logs") { it.record("second") }), available) }.exceptionOrNull()
            assertTrue(rejected is DiagnosticExportBusy)
            release.complete(Unit)
            assertTrue(active.await().complete)
            assertTrue(StagedDiagnosticCapture.capture(directory, "third", listOf(stage("logs") { it.record("third") }), available).complete)
        }
    }

    @Test fun repeatedExportsKeepDistinctArchivesAndBoundCheckpointCount() = temporary { directory ->
        runBlocking {
            val outputs = hashSetOf<File>()
            repeat(8) {
                outputs += StagedDiagnosticCapture.capture(directory, "repeated", listOf(stage("logs") { it.record("retained") }), available).file
            }
            assertEquals(8, outputs.size)
            assertTrue(outputs.all(File::isFile))
            assertTrue(File(directory, "diagnostic-capture-checkpoints").listFiles().orEmpty().size <= 4)
        }
    }

    @Test fun verifierRejectsChangedPayloadEvenWhenZipIntegrityIsValid() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(directory, "verified", listOf(stage("logs") { it.record("valid") }), available)
            val tampered = File(directory, "tampered.zip")
            ZipFile(result.file).use { source ->
                ZipOutputStream(tampered.outputStream()).use { output ->
                    source.entries().asSequence().forEach { entry ->
                        output.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "logs.jsonl") output.write("other\n".toByteArray()) else source.getInputStream(entry).use { it.copyTo(output) }
                        output.closeEntry()
                    }
                }
            }
            assertTrue(runCatching { StagedDiagnosticCapture.verify(tampered) }.isFailure)
        }
    }

    @Test fun metadataOnlyCaptureDoesNotClaimUsefulLogRecords() = temporary { directory ->
        runBlocking {
            val result = StagedDiagnosticCapture.capture(directory, "metadata", listOf(stage("metadata") { it.note("version-only") }), available)
            assertEquals(0L, result.usefulRecords)
            assertTrue(result.retryRecommended)
            assertEquals("COMPLETED", receipt(result, "metadata").text("status"))
            StagedDiagnosticCapture.verify(result.file)
        }
    }

    @Test fun utf8CountsMatchNonAsciiAndMalformedSurrogateEncoding() = temporary { directory ->
        runBlocking {
            val line = "Canadian café 🇨🇦 尾 \uD800"
            val result = StagedDiagnosticCapture.capture(directory, "utf8", listOf(stage("logs") { it.record(line) }), available)
            assertEquals((line.toByteArray(Charsets.UTF_8).size + 1).toString(), receipt(result, "logs").text("bytes"))
            StagedDiagnosticCapture.verify(result.file)
        }
    }

    @Test fun reducedRetryRecapturesOversizedCompletedCheckpointWithinNewLimits() = temporary { directory ->
        runBlocking {
            var calls = 0
            val stages = listOf(
                stage("conversation") { sink ->
                    calls++
                    repeat(30) { sink.record("record-$it-" + "x".repeat(40)) }
                }
            )
            val full = StagedDiagnosticCapture.capture(directory, "budget", stages, available)
            val reduced = StagedDiagnosticCapture.capture(directory, "budget", stages, available.copy(maxRecordBytes = 64, maxStageBytes = 128), full.sessionId)
            assertEquals(2, calls)
            assertFalse(reduced.complete)
            assertTrue(receipt(reduced, "conversation").text("bytes").toLong() <= 128)
            assertEquals(JsonPrimitive(false), receipt(reduced, "conversation")["reusedCheckpoint"])
            StagedDiagnosticCapture.verify(reduced.file)
        }
    }

    @Test fun globalGateSpansPreparationAndNestedCapture() = temporary { directory ->
        runBlocking {
            DiagnosticExportGate.run {
                assertTrue(runCatching { DiagnosticExportGate.acquire() }.exceptionOrNull() is DiagnosticExportBusy)
                assertTrue(StagedDiagnosticCapture.capture(directory, "nested", listOf(stage("logs") { it.record("nested") }), available).complete)
            }
            DiagnosticExportGate.acquire().close()
        }
    }

    @Test fun invalidatedCaptureNeverPublishesEvenWhenRowsWereWritten() = temporary { directory ->
        runBlocking {
            var valid = true
            val options = available.copy(guard = { if (!valid) throw CancellationException("deleted") })
            val failure = runCatching {
                StagedDiagnosticCapture.capture(
                    directory,
                    "private",
                    listOf(
                        stage("conversation") {
                            it.record("retained")
                            valid = false
                        }
                    ),
                    options
                )
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertTrue(directory.listFiles().orEmpty().none { it.extension == "zip" })
            DiagnosticExportGate.acquire().close()
        }
    }

    @Test fun stageCannotOverwriteSessionCheckpoint() = temporary { directory ->
        runBlocking {
            val failure = runCatching {
                StagedDiagnosticCapture.capture(directory, "reserved", listOf(DiagnosticCaptureStage("evil", "session.json") { it.record("unexpected") }), available)
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }

    @Test fun aCleanCrashHistoryIsInformationalButAnUnreadableCollectorStillNeedsAttention() = temporary { directory ->
        runBlocking {
            var unreadable = false
            val stages = listOf(
                stage("latest_state", critical = true) { it.record("{}") },
                DiagnosticCaptureStage(
                    "causal_crashes",
                    "causal-crash-envelopes.jsonl",
                    critical = true,
                    emptyReason = "NO_RETAINED_CAUSAL_CRASH_ENVELOPES",
                    eventOnly = true
                ) { sink ->
                    if (unreadable) throw IOException("read failed")
                    sink.note("""{"retainedEpisodes":0}""")
                },
                DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true, eventOnly = true) { sink ->
                    sink.note("""{"kind":"log_capture_metadata","trackingEnabled":true,"failedSourceCount":0,"droppedCriticalRecords":0}""")
                }
            )
            val clean = StagedDiagnosticCapture.capture(directory, "clean", stages, available)
            assertEquals(clean.manifest, StagedDiagnosticCapture.verify(clean.file))
            assertTrue(clean.file.name.startsWith("diagnostics-"))
            assertEquals(JsonPrimitive(false), clean.manifest["emptyCriticalEvidence"])
            assertEquals(JsonPrimitive("NONE"), clean.manifest["recoveryAction"])
            assertEquals(JsonArray(emptyList()), clean.manifest["missingEvidence"])
            assertEquals(JsonPrimitive(true), receipt(clean, "causal_crashes")["expectedEmpty"])
            assertEquals(1L, clean.usefulRecords)
            assertFalse(clean.retryRecommended)
            unreadable = true
            val broken = StagedDiagnosticCapture.capture(directory, "broken", stages, available)
            assertEquals("SOURCE_IO_FAILURE", receipt(broken, "causal_crashes").text("omissionReason"))
            assertTrue(broken.file.name.startsWith("partial-diagnostics-"))
            assertTrue(broken.retryRecommended)
        }
    }

    @Test fun earlierCriticalEvidenceDoesNotTriggerFreshCaptureOrCountAsLocalEvidence() = temporary { directory ->
        runBlocking {
            val stages = listOf(
                DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true, resumableRecords = true) {
                    it.record("""{"line":"retained observation"}""")
                },
                stage("other") { it.note("{}") }
            )
            val first = StagedDiagnosticCapture.capture(directory, "linked", stages, available)
            val next = StagedDiagnosticCapture.capture(directory, "linked", stages, available, first.sessionId)
            assertEquals(0L, next.usefulRecords)
            assertEquals("REFERENCED", receipt(next, "critical_logs").text("availability"))
            assertFalse(next.retryRecommended)
            assertEquals(next.manifest, StagedDiagnosticCapture.verify(next.file))
            val linked = DiagnosticArchiveBundle.prepare(next, listOf(directory))
            assertTrue(linked.complete)
            assertFalse(linked.retryRecommended)
            assertTrue(first.file.delete())
            val missing = DiagnosticArchiveBundle.prepare(next, listOf(directory))
            assertFalse(missing.complete)
            assertTrue(missing.retryRecommended)
        }
    }

    @Test fun unavailableNativeAndGcStatisticsStayNull() {
        val data = memory(100).json()
        assertEquals("null", data.getValue("nativeAllocatedBytes").toString())
        assertEquals("null", data.getValue("gcCount").toString())
        assertEquals(JsonPrimitive(100L), data["javaHeadroomBytes"])
    }

    private fun stage(id: String, critical: Boolean = false, lowMemorySafe: Boolean = false, block: suspend (DiagnosticStageSink) -> Unit) =
        DiagnosticCaptureStage(id, "$id.jsonl", critical, lowMemorySafe, capture = block)

    private fun receipt(result: DiagnosticCaptureResult, id: String): JsonObject =
        (result.manifest.getValue("stages") as JsonArray).map { it.jsonObject }.single { it.text("id") == id }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
    private fun memory(headroom: Long) = DiagnosticExportMemory(1, 16L * 1024 * 1024, 8L * 1024 * 1024, 8L * 1024 * 1024, headroom)
    private fun temporary(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("staged-diagnostics-test").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
