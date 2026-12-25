package dev.chungjungsoo.gptmobile.data.diagnostics

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticExportScopeTest {
    private val owner = DiagnosticExportScope(27, 123456789, temporary = false, privacyEnabled = false, privacyLocked = true)

    @Test fun restrictedWhenEitherPrivacyFlagOrTemporaryIsSet() {
        for (mask in 0..7) {
            val subject = owner.copy(temporary = mask and 1 != 0, privacyEnabled = mask and 2 != 0, privacyLocked = mask and 4 != 0)
            assertEquals(mask != 0, subject.restricted)
            val receipt = subject.privacyReceipt(153, true, false)
            assertEquals(JsonPrimitive(mask != 0), receipt["metadataOnly"])
            assertEquals(JsonPrimitive(false), receipt["forensicConsentConfirmed"])
            assertEquals(JsonPrimitive("UNKNOWN"), receipt["providerDispatch"])
            assertEquals(
                setOf("schema", "appBuild", "isTemporary", "privacyModeEnabled", "privacyModeLocked", "recorderSuppressed", "metadataOnly", "diagnosticContentMode", "forensicConsentConfirmed", "scope", "providerDispatch"),
                receipt.keys
            )
            assertFalse(receipt.toString().contains(owner.createdAt.toString()))
        }
    }

    @Test fun restrictedZipHasOnlyTheReceiptAndNeverOpensContentProducers() = runBlocking {
        val directory = Files.createTempDirectory("privacy-status-test").toFile()
        try {
            val content = DiagnosticCaptureStage("unknown", "unknown.jsonl") { sink ->
                sink.record("unapproved-content")
            }
            val stages = owner.captureStages(listOf(content), 153, forensicConfirmed = false) { true }
            val capture = StagedDiagnosticCapture.capture(
                directory,
                owner.captureKey,
                stages,
                DiagnosticCaptureOptions(minimumHeadroomBytes = 0, resumable = false)
            )
            assertTrue(capture.complete)
            assertFalse(capture.retryRecommended)
            assertEquals(capture.manifest, StagedDiagnosticCapture.verify(capture.file))
            ZipFile(capture.file).use { archive ->
                assertEquals(setOf("privacy-state.jsonl", "manifest.json"), archive.entries().asSequence().map { it.name }.toSet())
                val receipt = archive.getInputStream(archive.getEntry("privacy-state.jsonl")).bufferedReader().use { it.readText() }
                assertEquals(owner.privacyReceipt(153, true, false).toString(), receipt.trim())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun mismatchedConversationCreationPolicyAndResumeNeverAuthorizeOriginalContent() {
        for (other in listOf(owner.copy(chatId = 1), owner.copy(createdAt = 4), owner.copy(temporary = true), owner.copy(privacyLocked = false))) {
            val consent = ForensicExportConsent.confirmed(owner)
            assertFalse(owner.captureKey == other.captureKey)
            assertTrue(runCatching { consent.consume(other, null) }.isFailure)
            assertTrue(runCatching { consent.consume(owner, null) }.isFailure)
        }
        val legacy = owner.copy(privacyLocked = false, privacyEnabled = true)
        assertFalse(legacy.sameAuthority(legacy.copy(privacyEnabled = false)))
        assertTrue(runCatching { ForensicExportConsent.confirmed(owner).consume(owner, "session") }.isFailure)
        assertTrue(runCatching { ForensicExportConsent.confirmed(owner, "session").consume(owner, null) }.isFailure)
        assertTrue(runCatching { ForensicExportConsent.confirmed(owner, "old").consume(owner, "new") }.isFailure)
        val temporary = owner.copy(temporary = true)
        assertTrue(runCatching { ForensicExportConsent.confirmed(temporary, "old").consume(temporary, "old") }.isFailure)
    }

    @Test fun approvedResumeIsSingleUseAndExpiresEvenWhenNoWorkHasStarted() {
        val consent = ForensicExportConsent.confirmed(owner, "reviewed", 100)
        consent.consume(owner.copy(privacyEnabled = true), "reviewed", 200)
        assertTrue(runCatching { consent.consume(owner, "reviewed", 300) }.isFailure)
        assertTrue(runCatching { ForensicExportConsent.confirmed(owner, nowNanos = 100).consume(owner, null, 99) }.isFailure)
        assertTrue(runCatching { ForensicExportConsent.confirmed(owner, nowNanos = 0).consume(owner, null, 60_000_000_001L) }.isFailure)
    }

    @Test fun simultaneousConfirmationsCannotReuseAuthority() {
        val consent = ForensicExportConsent.confirmed(owner)
        val start = CountDownLatch(1)
        val successes = AtomicInteger()
        val attempts = List(8) {
            thread {
                start.await()
                if (runCatching { consent.consume(owner, null) }.isSuccess) successes.incrementAndGet()
            }
        }
        start.countDown()
        attempts.forEach { it.join() }
        assertEquals(1, successes.get())
    }
}
