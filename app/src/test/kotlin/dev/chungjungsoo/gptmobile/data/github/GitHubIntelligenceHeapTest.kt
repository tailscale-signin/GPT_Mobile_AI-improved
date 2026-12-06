package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureOptions
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStage
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate
import dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCapture
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Constrained host evidence, separate from physical-device or live-provider qualification. */
class GitHubIntelligenceHeapTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun retainedReceiptsSurvivePressureAndDiagnosticContinuationWithoutRehashOrReplay() = runBlocking {
        assumeTrue("Requires the constrained 256 MiB heap gate", java.lang.Boolean.getBoolean("gptmobile.heapStress"))
        val heap = Runtime.getRuntime().maxMemory()
        assertTrue("The gate must constrain the test process", heap <= 256L * 1024 * 1024)
        val ledger = GitHubReceiptLedger()
        repeat(114) { index ->
            ledger["receipt-$index"] = buildJsonObject {
                put("receipt_id", "receipt-$index")
                put("trusted", true)
                put("verification_eligible", true)
                put("result", "$index:" + "bounded retained source ".repeat(4096))
            }
        }
        val snapshot = ledger.snapshot()
        val digest = snapshot.digest
        repeat(200) {
            assertSame(snapshot, ledger.snapshot())
            assertEquals(digest, GitHubReceiptLedger.digest(snapshot))
            assertEquals(114, snapshot.trusted.size)
        }
        assertEquals(114L, ledger.hashedReceipts)
        var optional: ByteArray? = ByteArray(4 * 1024 * 1024)
        var releases = 0
        val owner = IntelligenceMemoryOwner {
            releases++
            val size = optional?.size?.toLong() ?: 0L
            optional = null
            size
        }
        IntelligenceMemoryPressure.register(owner)
        val deferral = runCatching {
            JavaHeapWorkGate.run("tool_replay", minimumHeadroomBytes = heap + 1, estimatedAllocationBytes = 1024 * 1024) {
                error("An impossible memory reservation must not dispatch work")
            }
        }.exceptionOrNull()
        assertTrue(deferral is JavaHeapWorkDeferred)
        assertEquals("tool_replay", (deferral as JavaHeapWorkDeferred).operation)
        assertTrue(releases > 0)
        assertEquals(null, optional)
        assertEquals(0L, JavaHeapWorkGate.reservedBytes)
        assertEquals(digest, snapshot.digest)
        var recovered = false
        var capturePressure = false
        var laterCollections = 0
        val directory = temporary.newFolder("capture")
        val stages = listOf(
            DiagnosticCaptureStage("incident", "incident.jsonl", critical = true) { sink ->
                sink.record(
                    buildJsonObject {
                        put("phase", deferral.operation)
                        put("receipt_digest", digest)
                        put("receipt_count", snapshot.size)
                    }.toString()
                )
            },
            DiagnosticCaptureStage("history", "history.jsonl") { sink ->
                if (!recovered) {
                    capturePressure = true
                    throw deferral
                }
                sink.record("{\"history_resumed\":true}")
            },
            DiagnosticCaptureStage("ordinary", "ordinary.jsonl") { sink ->
                laterCollections++
                sink.record("{\"ordinary_resumed\":true}")
            }
        )
        val options = DiagnosticCaptureOptions(
            minimumHeadroomBytes = 16L * 1024 * 1024,
            memorySampler = {
                val headroom = (if (capturePressure && !recovered) 8L else 32L) * 1024 * 1024
                DiagnosticExportMemory(1, heap, heap, heap - headroom, headroom)
            }
        )
        val first = StagedDiagnosticCapture.capture(directory, "intelligence-heap-fixture", stages, options)
        assertFalse(first.complete)
        assertEquals(1L, first.usefulRecords)
        assertEquals(0, laterCollections)
        recovered = true
        val resumed = StagedDiagnosticCapture.capture(directory, "intelligence-heap-fixture", stages, options, first.sessionId)
        assertTrue(resumed.complete)
        assertEquals(3L, resumed.usefulRecords)
        assertEquals(1, laterCollections)
        assertEquals(resumed.manifest, StagedDiagnosticCapture.verify(resumed.file, options.maxArchiveBytes))
        assertEquals(114L, ledger.hashedReceipts)
        assertEquals(JsonPrimitive(true), snapshot.getValue("receipt-113")["trusted"])
        println("Intelligence heap qualification: maxHeap=$heap receipts=${snapshot.size} repeatedSnapshots=200 hashes=${ledger.hashedReceipts} diagnosticResume=true")
    }
}
