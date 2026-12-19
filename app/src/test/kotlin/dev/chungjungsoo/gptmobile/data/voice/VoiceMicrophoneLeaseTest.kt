package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMicrophoneLeaseTest {
    @Test fun typedCaptureGenerationsAndStaleAttemptsStayInTheirOwnNamespace() {
        try {
            val identity = VoiceMicrophoneLease.CaptureIdentity(sessionGeneration = 6, modelEpoch = 0, captureAttempt = 0)
            assertTrue(VoiceMicrophoneLease.acquireObserved("typed", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 0, identity).acquired)
            VoiceMicrophoneLease.captureAttempt("typed", 1)
            val first = requireNotNull(VoiceMicrophoneLease.observeOwned("typed"))
            assertEquals(identity.copy(captureAttempt = 1), first.ownerIdentity)
            VoiceMicrophoneLease.release("typed")
            val replacement = VoiceMicrophoneLease.CaptureIdentity(sessionGeneration = 8, modelEpoch = 1, captureAttempt = 1)
            assertTrue(VoiceMicrophoneLease.acquireObserved("replacement", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 1, replacement).acquired)
            VoiceMicrophoneLease.captureAttempt("typed", 99)
            VoiceMicrophoneLease.release("typed")
            assertEquals(replacement, VoiceMicrophoneLease.observeOwned("replacement")?.ownerIdentity)
            assertEquals(1L, first.ownerIdentity?.captureAttempt)
        } finally {
            VoiceMicrophoneLease.release("typed")
            VoiceMicrophoneLease.release("replacement")
        }
    }

    @Test fun ownedCaptureSnapshotCannotBorrowANewOwnerAfterCleanup() {
        try {
            assertTrue(VoiceMicrophoneLease.acquire("capturing", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 7))
            val observed = requireNotNull(VoiceMicrophoneLease.observeOwned("capturing"))
            assertEquals(VoiceMicrophoneLease.ObservationKind.OWNED_CAPTURE, observed.observationKind)
            assertEquals(observed.ownerHash, observed.waiterHash)
            assertFalse("voice_microphone_prerequisite" in observed.reportFields())
            assertNull(VoiceMicrophoneLease.observeOwned("another"))
            VoiceMicrophoneLease.requestRelease("capturing")
            VoiceMicrophoneLease.release("capturing")
            assertTrue(VoiceMicrophoneLease.acquire("another", VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, 9))
            assertNull(VoiceMicrophoneLease.observeOwned("capturing"))
            assertEquals(VoiceMicrophoneLease.ReleaseState.HELD, observed.releaseState)
            assertEquals(7L, observed.ownerGeneration)
            assertFalse(observed.reportFields().values.any { it == "capturing" || it == "another" })
        } finally {
            VoiceMicrophoneLease.release("capturing")
            VoiceMicrophoneLease.release("another")
        }
    }

    @Test fun captureFailureEnrichmentKeepsItsCauseSamplesAndRetryRestrictions() {
        try {
            assertTrue(VoiceMicrophoneLease.acquire("capture-failure", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 4))
            val owner = requireNotNull(VoiceMicrophoneLease.observeOwned("capture-failure"))
            val cause = IllegalStateException("platform cause")
            val original = LocalVoiceCaptureException("Capture stopped", "MICROPHONE_CAPTURE_SILENCED", "capture_read", -6, 1, 3, true, cause, 1)
            assertNull(original.microphoneObservation)
            val enriched = original.withMicrophoneObservation(owner)
            assertSame(original, enriched)
            assertSame(cause, enriched.cause)
            assertEquals(original.stackTrace.toList(), enriched.stackTrace.toList())
            assertEquals(original.code, enriched.code)
            assertEquals(original.phase, enriched.phase)
            assertEquals(original.platformCode, enriched.platformCode)
            assertEquals(original.capturedSamples, enriched.capturedSamples)
            assertSame(owner, enriched.microphoneObservation)
            assertFalse(mayRecreateVoiceCapture(enriched, 1, 0))
            assertSame(enriched, enriched.withMicrophoneObservation(owner))
            assertSame(original, original.withMicrophoneObservation(null))
        } finally {
            VoiceMicrophoneLease.release("capture-failure")
        }
    }

    @Test fun staleReleaseCannotClearANewOwnerAndBlockedEvidenceRemainsAnImmutableObservation() {
        try {
            assertTrue(VoiceMicrophoneLease.acquire("first", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 3))
            VoiceMicrophoneLease.requestRelease("first")
            val blocked = requireNotNull(VoiceMicrophoneLease.acquireObserved("second", VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, 9).blocker)
            assertEquals(VoiceMicrophoneLease.ReleaseState.RELEASE_REQUESTED, blocked.releaseState)
            assertEquals(3L, blocked.ownerGeneration)
            assertEquals(9L, blocked.waiterGeneration)
            assertTrue(blocked.heldMillis in 0L..600_000L)
            VoiceMicrophoneLease.release("first")
            assertTrue(VoiceMicrophoneLease.acquire("second", VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, 9))
            VoiceMicrophoneLease.release("first")
            VoiceMicrophoneLease.releaseUnconfirmed("first")
            val next = requireNotNull(VoiceMicrophoneLease.acquireObserved("third", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 10).blocker)
            assertEquals(VoiceMicrophoneLease.ReleaseState.HELD, next.releaseState)
            assertEquals(VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, next.ownerKind)
            assertTrue(next.leaseGeneration > blocked.leaseGeneration)
            assertEquals(VoiceMicrophoneLease.ReleaseState.RELEASE_REQUESTED, blocked.releaseState)
            assertFalse(blocked.reportFields().values.any { it == "first" || it == "second" })
        } finally {
            VoiceMicrophoneLease.release("first")
            VoiceMicrophoneLease.release("second")
            VoiceMicrophoneLease.release("third")
        }
    }
}
