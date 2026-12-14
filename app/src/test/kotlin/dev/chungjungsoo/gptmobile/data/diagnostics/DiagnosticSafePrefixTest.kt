package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSafePrefixTest {
    private val secret = "private-canary".repeat(2000)

    @Test
    fun closedNumericAndBooleanMetadataIsReconstructedBeforeOversizedOmission() {
        val duration = diagnosticMessageForStorage("durationMs=00042\nAuthorization: Bearer $secret")
        assertTrue(duration.startsWith("durationMs=42\n"))
        assertFalse(duration.contains("00042"))
        assertFalse(duration.contains("private-canary"))
        assertTrue(diagnosticMessageForStorage("dispatched=false\n$secret").startsWith("dispatched=false\n"))
        assertTrue(diagnosticMessageForStorage("httpStatus=503\n$secret").startsWith("httpStatus=503\n"))
    }

    @Test
    fun unknownNamesCredentialsAndOutOfRangeNumbersNeverSurviveAsMetadata() {
        for (line in listOf(
            "accountId=1234",
            "api_key=1234",
            "Authorization=1234",
            "durationMs=600001",
            "attempt=10001",
            "httpStatus=999",
            "retryable=private-canary",
            "DurationMs=42"
        )) {
            val value = diagnosticMessageForStorage("$line\n$secret")
            assertTrue(value.startsWith("[oversized diagnostic message omitted]"))
            assertFalse(value.contains(line))
            assertFalse(value.contains("private-canary"))
        }
    }

    @Test
    fun metadataInsideIncompleteJsonOrSecretContinuationCannotAuthorizeARawPrefix() {
        for (prefix in listOf(
            "{\"message\":\"private-canary\ndurationMs=42\n",
            "Authorization: Bearer private-canary\ndurationMs=42\n",
            "prompt=private-canary\ndurationMs=42\n",
            "x".repeat(129) + "\ndurationMs=42\n"
        )) {
            val value = diagnosticMessageForStorage(prefix + secret)
            assertTrue(value.startsWith("[oversized diagnostic message omitted]"))
            assertFalse(value.contains("durationMs=42"))
            assertFalse(value.contains("private-canary"))
        }
        assertEquals("[oversized diagnostic message omitted]", redactLogMessage(secret))
    }
}
