package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureTimings
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentRedactor
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDiagnosticReuseTest {
    @Test fun sameAuthorizedCiphertextReusesOnlyContentRedactedOutputWithoutAnotherDecrypt() = runBlocking {
        val fixture = Fixture()
        val first = fixture.capture()
        val second = fixture.capture()
        assertNull(first.omissionReason)
        assertNull(second.omissionReason)
        assertEquals(1, fixture.reads)
        assertTrue(fixture.authorizations >= 7)
        assertEquals(JsonPrimitive(1L), fixture.timings.json()["protectedHydrationReuseHits"])
        assertFalse(second.payload.toString().contains("private-request-canary"))
        assertFalse(second.payload.toString().contains("secret-canary"))
        assertTrue(fixture.issued.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test fun changedCiphertextWithTheSamePlaintextMetadataCannotReuseOldOutput() = runBlocking {
        val fixture = Fixture()
        fixture.capture()
        fixture.revision = "b".repeat(64)
        fixture.text = fixture.text.replace("BLOCKED", "CHANGED")
        val changed = fixture.capture()
        assertEquals("PROTECTED_DIGEST_MISMATCH", changed.omissionReason)
        assertNull(changed.payload)
        assertEquals(2, fixture.reads)
    }

    @Test fun authorityRevocationOrRevisionChangeDuringAHitDiscardsTheCachedResult() = runBlocking {
        val revoked = Fixture()
        revoked.capture()
        val checks = revoked.authorizations
        val result = revoked.capture(authorized = { revoked.authorizations <= checks + 1 })
        assertEquals("PROTECTED_SOURCE_CHANGED", result.omissionReason)
        assertEquals(0L, revoked.reuse.retainedBytes)

        val changed = Fixture()
        changed.capture()
        var revisions = 0
        val hit = changed.capture(currentRevision = { if (++revisions == 1) "a".repeat(64) else "b".repeat(64) })
        assertEquals("PROTECTED_SOURCE_CHANGED", hit.omissionReason)
        assertNull(hit.payload)
        assertEquals(0L, changed.reuse.retainedBytes)
    }

    @Test fun missingRevisionNewCapturePolicyOrChangedAuthorityIdentityRequiresFreshHydration() = runBlocking {
        val fixture = Fixture()
        fixture.capture(currentRevision = { null })
        fixture.capture(currentRevision = { null })
        assertEquals(2, fixture.reads)
        fixture.capture()
        fixture.capture(identity = "different-authority-generation")
        fixture.capture(cache = WorkspaceDiagnosticReuse(DiagnosticContentRedactor()::redact))
        assertEquals(5, fixture.reads)
    }

    @Test fun reuseStillConsumesTheCurrentRowsProjectionBudgetAndHasABoundedLifetime() = runBlocking {
        val fixture = Fixture()
        fixture.capture()
        val omissions = mutableListOf<String>()
        val projector = DiagnosticValueProjector(1024, omissions::add).also { it.text("x".repeat(1015)) }
        val hit = fixture.capture(projector = projector)
        assertEquals(1, fixture.reads)
        assertTrue(omissions.isNotEmpty())
        assertFalse(projector.complete)
        assertNull(hit.omissionReason)
        fixture.reuse.clear()
        assertEquals(0L, fixture.reuse.retainedBytes)
        fixture.capture()
        assertEquals(2, fixture.reads)
    }

    @Test fun capacityDeferralIsNotConvertedIntoStorageFailureOrCachedEvidence() {
        val fixture = Fixture()
        assertThrows(JavaHeapWorkDeferred::class.java) {
            runBlocking { fixture.capture(currentRevision = { throw JavaHeapWorkDeferred() }) }
        }
        assertEquals(0, fixture.reads)
        assertEquals(0L, fixture.reuse.retainedBytes)
    }

    private class Fixture {
        var text = """{"status":"BLOCKED","prompt":"private-request-canary","token":"secret-canary"}"""
        private val digest = DiagnosticRecordChunks.sha256(text)
        var revision = "a".repeat(64)
        var reads = 0
        var authorizations = 0
        val issued = mutableListOf<ByteArray>()
        val reuse = WorkspaceDiagnosticReuse(DiagnosticContentRedactor()::redact)
        val timings = DiagnosticCaptureTimings()

        suspend fun capture(
            authorized: () -> Boolean = { true },
            currentRevision: suspend () -> String? = { revision },
            identity: String = "owned-row-policy-generation",
            cache: WorkspaceDiagnosticReuse = reuse,
            projector: DiagnosticValueProjector? = null
        ) = readWorkspaceDiagnosticPayload(
            7,
            buildJsonObject {
                put("protectedChunks", JsonArray(listOf(JsonPrimitive("workspace-memory-7-chunk"))))
                put("digest", digest)
            },
            1024,
            {},
            {
                authorizations++
                authorized()
            },
            { text.length + 38L },
            {
                reads++
                text.toByteArray().also(issued::add)
            },
            {},
            projector = projector,
            timings = timings,
            reuse = cache,
            sourceIdentity = identity,
            revision = { currentRevision() }
        )
    }
}
