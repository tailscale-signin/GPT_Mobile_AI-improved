package dev.chungjungsoo.gptmobile.data.diagnostics

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CausalCrashEnvelopeTest {
    private fun envelope(episode: String = UUID.randomUUID().toString()): CausalCrashEnvelope {
        val cause = IllegalArgumentException("Bearer private-token-canary").apply {
            stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.Worker", "read", "/private/source-canary.kt", 12))
        }
        val failure = IllegalStateException("private-source-canary", cause).apply {
            stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.Controller", "run", "/private/source-canary.kt", 42))
        }
        val boundary = DurableCrashBoundary("a".repeat(64), "b".repeat(64), "c".repeat(64), "d".repeat(64), 7, 100, "INVOCATION_STARTED", "REASONING")
        return CausalCrashEnvelope.capture(episode, "process-session", 42, 101, "e".repeat(40), failure, "private-thread-canary", boundary)
    }

    @Test
    fun redactedCauseEnvelopeSurvivesRestartAndDuplicateSinksRetainOneEpisode() {
        val directory = Files.createTempDirectory("causal-crash-test").toFile()
        try {
            val crash = envelope()
            val store = CausalCrashEnvelopeStore(directory)
            store.write(crash)
            store.write(crash.copy(capturedAtMillis = 999))
            val retained = CausalCrashEnvelopeStore(directory).read().single()
            assertEquals(crash, retained)
            assertTrue(retained.stackSummary.contains("causesRetained=2"))
            assertTrue(retained.stackSummary.contains("Worker.read"))
            assertTrue(retained.stackSummary.contains("Controller.run"))
            assertEquals("LAST_DURABLE_EVENT_CAUSALITY_UNPROVEN", retained.lastDurableBoundary?.attribution)
            assertTrue(retained.fingerprint.matches(Regex("[a-f0-9]{64}")))
            val saved = directory.listFiles().orEmpty().joinToString { it.readText() }
            assertFalse(saved.contains("private-token-canary"))
            assertFalse(saved.contains("private-source-canary"))
            assertFalse(saved.contains("private-thread-canary"))
            assertFalse(saved.contains("source-canary.kt"))
            store.clear()
            assertTrue(store.read().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun retentionAndMalformedFilesStayBoundedWithoutClaimingFullCrashHistory() {
        val directory = Files.createTempDirectory("causal-crash-bound-test").toFile()
        try {
            val store = CausalCrashEnvelopeStore(directory)
            repeat(CausalCrashEnvelopeStore.MAX_ENVELOPES + 2) { store.write(envelope()) }
            assertEquals(CausalCrashEnvelopeStore.MAX_ENVELOPES, store.read().size)
            val target = directory.listFiles().orEmpty().first()
            target.writeText("corrupt")
            assertEquals(CausalCrashEnvelopeStore.MAX_ENVELOPES - 1, store.read().size)
            target.writeText("x".repeat(CausalCrashEnvelopeStore.MAX_ENVELOPE_BYTES + 1))
            assertEquals(CausalCrashEnvelopeStore.MAX_ENVELOPES - 1, store.read().size)
            assertTrue(runCatching { store.write(envelope("../../foreign")) }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun virtualMachineFailureDoesNotEnterTheAllocatingStackCapturePath() {
        assertTrue(
            runCatching {
                CausalCrashEnvelope.capture(UUID.randomUUID().toString(), "session", 42, 1, null, OutOfMemoryError(), "main", null)
            }.exceptionOrNull() is IllegalArgumentException
        )
    }
}
