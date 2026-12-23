package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticCaptureLogSnapshotTest {
    @Test fun frozenLogCursorResumesAtAnExactUtf8RecordBoundary() = temporary { root ->
        runBlocking {
            val source = File(root, "frozen.log").apply { writeText("first\n界🙂\nlast\n") }
            val rows = mutableListOf<Pair<String, Long>>()
            DiagnosticCaptureLogSnapshot.frozenLines(source, 0, {}) { line, next -> rows += line to next }
            val tail = mutableListOf<String>()
            DiagnosticCaptureLogSnapshot.frozenLines(source, rows[1].second, {}) { line, _ -> tail += line }
            assertEquals(listOf("last"), tail)
            assertEquals(source.length(), rows.last().second)
            assertTrue(runCatching { DiagnosticCaptureLogSnapshot.frozenLines(source, rows[1].second - 1, {}) { _, _ -> } }.isFailure)
        }
    }

    @Test fun frozenRowsRejectOversizeAndMalformedUtf8BeforeAdvancingCursor() = temporary { root ->
        runBlocking {
            val valid = "界".repeat(64 * 1024)
            val source = File(root, "frozen.log").apply { writeText("$valid\n") }
            val rows = mutableListOf<String>()
            DiagnosticCaptureLogSnapshot.frozenLines(source, 0, {}) { line, _ -> rows += line }
            assertEquals(listOf(valid), rows)

            val invalidRows = listOf(
                ("a".repeat(64 * 1024 + 1) + "\n").toByteArray(),
                ("a".repeat(64 * 1024 * 4 + 1) + "\n").toByteArray(),
                byteArrayOf(0xc3.toByte(), 0x28, 0x0a)
            )
            for (invalid in invalidRows) {
                source.writeBytes("first\n".toByteArray() + invalid)
                val offsets = mutableListOf<Long>()
                val result = runCatching {
                    DiagnosticCaptureLogSnapshot.frozenLines(source, 0, {}) { _, next -> offsets += next }
                }
                assertTrue(result.isFailure)
                assertEquals(listOf(6L), offsets)
            }
        }
    }

    @Test fun frozenChatFragmentsAreRedactedBeforeCallerSpecificCredentialFiltering() = temporary { root ->
        runBlocking {
            val snapshot = DiagnosticCaptureLogSnapshot.open(root, {}, { text, _ ->
                assertFalse(text.contains("middle-private-canary"))
                text
            }, { directory ->
                directory.mkdirs()
                val source = File(directory, "critical.log").apply {
                    writeText("2026-11-09T03:37:41Z E/Android: D/chats(42): middle-private-canary\n")
                }
                DiagnosticLogSnapshot(listOf(DiagnosticLogSource("critical.log", source, 1, source.length())), 123, true, 0, snapshotDirectory = directory)
            })
            assertEquals(1L, snapshot.recordCount)
            assertTrue(root.walkTopDown().filter(File::isFile).none { "middle-private-canary" in it.readText() })
            val resumed = DiagnosticCaptureLogSnapshot.open(root, {}, { _, _ -> error("Do not recapture") }, { error("Do not recapture") })
            val lines = mutableListOf<String>()
            DiagnosticCaptureLogSnapshot.lines(resumed.sources.single().file, {}, lines::add)
            assertEquals(1, lines.size)
            assertFalse(lines.single().contains("middle-private-canary"))
        }
    }

    @Test fun bufferedFrozenLogCountsUtf8BytesAndKeepsItsOriginalByteLimit() = temporary { root ->
        runBlocking {
            suspend fun capture(session: File, rows: Int): DiagnosticLogSnapshot = DiagnosticCaptureLogSnapshot.open(session, {}, { text, _ -> text }, { directory ->
                directory.mkdirs()
                val source = File(directory, "critical.log").apply {
                    bufferedWriter().use { writer -> repeat(rows) { writer.appendLine("界".repeat(ROW_CHARACTERS)) } }
                }
                DiagnosticLogSnapshot(listOf(DiagnosticLogSource("critical.log", source, rows.toLong(), source.length())), 1, true, 0, snapshotDirectory = directory)
            })
            val retained = capture(File(root, "bounded"), 4)
            assertEquals(4L * (3 * ROW_CHARACTERS + 1), retained.byteCount)
            assertEquals(retained.byteCount, retained.sources.single().file.length())
            val exceeded = capture(File(root, "exceeded"), 4 * 1024 * 1024 / (3 * ROW_CHARACTERS) + 1)
            assertEquals(0L, exceeded.recordCount)
            assertEquals("SOURCE_READ_FAILED", exceeded.sourceFailures["critical.log"])
            assertTrue(File(root, "exceeded").walkTopDown().none { it.isFile && it.length() > 4L * 1024 * 1024 })
        }
    }

    @Test fun frozenSnapshotIsRedactedAndSurvivesOriginalRingRemoval() = temporary { root ->
        runBlocking {
            var captures = 0
            fun capture(directory: File): DiagnosticLogSnapshot {
                captures++
                directory.mkdirs()
                val source = File(directory, "critical.log").apply { writeText("failure private-secret\nlifecycle\n") }
                return DiagnosticLogSnapshot(listOf(DiagnosticLogSource("critical.log", source, 2, source.length())), 123, false, 5, snapshotDirectory = directory, droppedCriticalRecords = 2)
            }
            val snapshot = DiagnosticCaptureLogSnapshot.open(root, {}, { text, _ -> text.replace("private-secret", "[redacted]") }, ::capture)
            assertFalse(File(root, "frozen-critical-logs/source-copies").exists())
            snapshot.close()
            val restored = DiagnosticCaptureLogSnapshot.open(root, {}, { _, _ -> error("Retained bytes are already redacted") }, { error("Do not replace retained logs with a later ring") })
            assertEquals(1, captures)
            assertEquals(2L, restored.recordCount)
            assertEquals(2L, restored.droppedCriticalRecords)
            assertEquals(123L, restored.capturedAtMillis)
            assertEquals("failure [redacted]\nlifecycle\n", restored.sources.single().file.readText())
            assertTrue(root.walkTopDown().filter(File::isFile).none { "private-secret" in it.readText() })
        }
    }

    @Test fun cancelledPartialLogStageReplaysItsFrozenEvidence() = temporary { root ->
        runBlocking {
            var session: File? = null
            var captured = 0
            var interrupt = true
            val options = DiagnosticCaptureOptions(minimumHeadroomBytes = 0, onSessionReady = { session = it })
            val stages = listOf(
                DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true) { sink ->
                    val logs = DiagnosticCaptureLogSnapshot.open(checkNotNull(session), { sink.checkBudget() }, { value, _ -> value }, { directory ->
                        captured++
                        directory.mkdirs()
                        val source = File(directory, "critical.log").apply { writeText("first failure\nsecond failure\n") }
                        DiagnosticLogSnapshot(listOf(DiagnosticLogSource("critical.log", source, 2, source.length())), 1, true, 0, snapshotDirectory = directory)
                    })
                    DiagnosticCaptureLogSnapshot.lines(logs.sources.single().file, { sink.checkBudget() }) { line ->
                        sink.record(line)
                        if (interrupt) throw CancellationException("Interrupted after the first retained record")
                    }
                }
            )
            assertTrue(runCatching { StagedDiagnosticCapture.capture(root, "chat", stages, options) }.exceptionOrNull() is CancellationException)
            val retained = checkNotNull(StagedDiagnosticCapture.findResumableSession(root, "chat"))
            interrupt = false
            val result = StagedDiagnosticCapture.capture(root, "chat", stages, options, retained)
            assertEquals(1, captured)
            assertEquals(2L, result.usefulRecords)
            ZipFile(result.file).use { zip ->
                assertEquals("first failure\nsecond failure\n", zip.getInputStream(zip.getEntry("critical-app-logs.jsonl")).reader().readText())
            }
        }
    }

    @Test fun recentFileFailureCannotDiscardFrozenCriticalEvidence() = temporary { root ->
        runBlocking {
            fun capture(directory: File): DiagnosticLogSnapshot {
                directory.mkdirs()
                val critical = File(directory, "critical.log").apply { writeText("critical evidence\n") }
                val missingRecent = File(directory, "current.log")
                return DiagnosticLogSnapshot(
                    listOf(
                        DiagnosticLogSource("critical.log", critical, 1, critical.length()),
                        DiagnosticLogSource("current.log", missingRecent, 1, 10)
                    ),
                    1,
                    true,
                    0,
                    snapshotDirectory = directory
                )
            }
            val critical = DiagnosticCaptureLogSnapshot.open(root, {}, { value, _ -> value }, ::capture)
            assertEquals(1L, critical.recordCount)
            val recent = DiagnosticCaptureLogSnapshot.open(root, {}, { value, _ -> value }, ::capture, critical = false)
            assertEquals(0L, recent.recordCount)
            assertEquals("SOURCE_READ_FAILED", recent.sourceFailures["current.log"])
            assertEquals("critical evidence\n", critical.sources.single().file.readText())
        }
    }

    @Test fun budgetAndCancellationCallbacksAreNotSourceIoOmissions() = temporary { root ->
        runBlocking {
            for (failure in listOf(java.io.IOException("sink budget"), CancellationException("authorization changed"))) {
                var checks = 0
                val actual = runCatching {
                    DiagnosticCaptureLogSnapshot.open(root, {
                        if (++checks >= 3) throw failure
                    }, { value, _ -> value }, { directory ->
                        directory.mkdirs()
                        val source = File(directory, "critical.log").apply { writeText("failure evidence\n") }
                        DiagnosticLogSnapshot(listOf(DiagnosticLogSource("critical.log", source, 1, source.length())), 1, true, 0, snapshotDirectory = directory)
                    })
                }.exceptionOrNull()
                assertSame(failure, actual)
            }
        }
    }

    private fun temporary(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("frozen-diagnostic-logs").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    private companion object {
        // Three-byte characters within one record's 8,192-character, 16 KiB output allowance.
        const val ROW_CHARACTERS = 4 * 1024
    }
}
