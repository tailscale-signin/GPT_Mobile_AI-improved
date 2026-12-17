package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPageReadingIntegrityTest {
    private val calls = mapOf("page" to "a".repeat(64))
    private val digests = mapOf("page" to "b".repeat(64))

    @Test
    fun missingDigestChangedFingerprintDuplicateIdentityAndOversizedNoteHaveDistinctReasons() {
        val reading = SavedPageReading.append(null, source(), "A captured source finding.")
        assertEquals(SavedPageReadingIntegrityReason.MISSING_DELIVERY_DIGEST, failure(reading, calls, emptyMap()))
        assertEquals(SavedPageReadingIntegrityReason.CALL_FINGERPRINT_CHANGED, failure(reading, mapOf("page" to "c".repeat(64)), digests))
        assertEquals(SavedPageReadingIntegrityReason.BODY_DIGEST_CHANGED, failure(reading, calls, mapOf("page" to "d".repeat(64))))
        assertEquals(SavedPageReadingIntegrityReason.DUPLICATE_SOURCE_ID, failure(SavedPageReading.append(reading, source(), "Repeated notes."), calls, digests))
        assertEquals(SavedPageReadingIntegrityReason.NOTE_CAPACITY_EXCEEDED, failure(SavedPageReading.append(null, source(), "界".repeat(513)), calls, digests))
    }

    @Test
    fun invalidDerivedNotesRetainOnlyIndependentlyAuthorizedRawSourceIdentities() {
        val reading = SavedPageReading.append(null, source(), "x".repeat(1537))
        val recovered = SavedPageReading.recoverAuthorizedSources(reading, calls, digests)
        assertEquals(setOf("page"), recovered.authorizedSourceIds)
        assertEquals(SavedPageReadingIntegrityReason.NOTE_CAPACITY_EXCEEDED, recovered.failures.single().reason)
        assertFalse(recovered.notesAccepted)

        val missing = SavedPageReading.recoverAuthorizedSources(reading, calls, emptyMap())
        assertTrue(missing.authorizedSourceIds.isEmpty())
        assertTrue(missing.failures.any { it.reason == SavedPageReadingIntegrityReason.MISSING_DELIVERY_DIGEST })

        val changed = SavedPageReading.recoverAuthorizedSources(reading, mapOf("page" to "f".repeat(64)), digests)
        assertTrue(changed.authorizedSourceIds.isEmpty())
        assertTrue(changed.failures.any { it.reason == SavedPageReadingIntegrityReason.CALL_FINGERPRINT_CHANGED })
    }

    @Test
    fun duplicateNotesCannotDuplicateTheAuthorizedRawReadOrEraseItsOriginalReceipt() {
        val once = SavedPageReading.append(null, source(), "One source finding.")
        val duplicate = SavedPageReading.append(once, source(), "Another copy.")
        val recovered = SavedPageReading.recoverAuthorizedSources(duplicate, calls, digests)
        assertEquals(setOf("page"), recovered.authorizedSourceIds)
        assertEquals(SavedPageReadingIntegrityReason.DUPLICATE_SOURCE_ID, recovered.failures.single().reason)
        assertFalse(recovered.notesAccepted)
        SavedPageReading.validate(once, calls, digests)
    }

    @Test
    fun damagedReadingDoesNotDiscardIndependentVerifiedRows() {
        val other = buildJsonObject {
            put(
                "other",
                buildJsonObject {
                    put("invocation_sha256", "c".repeat(64))
                    put("body_sha256", "d".repeat(64))
                }
            )
        }
        val first = SavedPageReading.append(null, source(), "First finding.")
        val damaged = SavedPageReading.append(first, other, "Untrusted finding.")
        val recovered = requireNotNull(SavedPageReading.recoverValidReading(damaged, calls, digests))
        assertEquals(first, recovered)
        SavedPageReading.validate(recovered, calls, digests)
        assertNull(SavedPageReading.recoverValidReading(SavedPageReading.append(null, other, "Untrusted."), calls, digests))
        assertEquals(2, (damaged["reads"] as JsonArray).size)
    }

    private fun failure(reading: JsonObject, fingerprints: Map<String, String>, delivered: Map<String, String>): SavedPageReadingIntegrityReason {
        val failure = runCatching { SavedPageReading.validate(reading, fingerprints, delivered) }.exceptionOrNull()
        assertTrue(failure is SavedPageReadingIntegrityFailure)
        return (failure as SavedPageReadingIntegrityFailure).reason
    }

    private fun source() = buildJsonObject {
        put(
            "page",
            buildJsonObject {
                put("invocation_sha256", calls.getValue("page"))
                put("body_sha256", digests.getValue("page"))
            }
        )
    }
}
