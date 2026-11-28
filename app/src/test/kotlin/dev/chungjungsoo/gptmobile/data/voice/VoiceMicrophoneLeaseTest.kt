package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMicrophoneLeaseTest {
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
