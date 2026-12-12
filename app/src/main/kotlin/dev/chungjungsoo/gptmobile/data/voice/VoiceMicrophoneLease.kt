package dev.chungjungsoo.gptmobile.data.voice

import java.security.MessageDigest

/** A microphone belongs to one capture engine, including across screen/engine changes. */
internal object VoiceMicrophoneLease {
    enum class OwnerKind { SYSTEM_RECOGNITION, LOCAL_RECOGNITION, INTERRUPTION_MONITOR, UNKNOWN }
    enum class ReleaseState { HELD, RELEASE_REQUESTED, RELEASE_UNCONFIRMED }
    enum class ObservationKind { BLOCKED_ADMISSION, OWNED_CAPTURE }

    data class Observation(
        val ownerHash: String,
        val waiterHash: String,
        val ownerKind: OwnerKind,
        val leaseGeneration: Long,
        val ownerGeneration: Long,
        val waiterGeneration: Long,
        val heldMillis: Long,
        val releaseState: ReleaseState,
        val observationKind: ObservationKind = ObservationKind.BLOCKED_ADMISSION
    ) {
        fun reportFields(): Map<String, Any?> = mapOf(
            "voice_microphone_owner_hash" to ownerHash,
            "voice_microphone_waiter_hash" to waiterHash,
            "voice_microphone_owner_kind" to ownerKind.name,
            "voice_microphone_lease_generation" to leaseGeneration,
            "voice_microphone_owner_generation" to ownerGeneration,
            "voice_microphone_waiter_generation" to waiterGeneration,
            "voice_microphone_held_ms" to heldMillis,
            "voice_microphone_release_state" to releaseState.name,
            "voice_microphone_observation" to observationKind.name
        ) + if (observationKind == ObservationKind.BLOCKED_ADMISSION) mapOf("voice_microphone_prerequisite" to "OWNER_RELEASE_CONFIRMED") else emptyMap()
    }

    data class Admission(val acquired: Boolean, val blocker: Observation? = null)
    private data class Lease(val owner: String, val kind: OwnerKind, val generation: Long, val attemptGeneration: Long, val acquiredNanos: Long, var releaseState: ReleaseState = ReleaseState.HELD)
    private var lease: Lease? = null
    private var generation = 0L

    @Synchronized fun isHeld(): Boolean = lease != null

    /** Sample the exact owner before capture cleanup; never attribute another session's lease. */
    @Synchronized fun observeOwned(candidate: String): Observation? {
        val held = lease?.takeIf { it.owner == candidate } ?: return null
        return Observation(
            hash(held.owner), hash(candidate), held.kind, held.generation, held.attemptGeneration, held.attemptGeneration,
            ((System.nanoTime() - held.acquiredNanos) / 1_000_000).coerceIn(0, 600_000), held.releaseState, ObservationKind.OWNED_CAPTURE
        )
    }

    @Synchronized fun acquire(candidate: String, kind: OwnerKind = OwnerKind.UNKNOWN, attemptGeneration: Long = 0): Boolean =
        acquireObserved(candidate, kind, attemptGeneration).acquired

    /** Capture the blocker atomically with the denied admission, never a later owner. */
    @Synchronized fun acquireObserved(candidate: String, kind: OwnerKind, attemptGeneration: Long): Admission {
        val held = lease
        if (held != null) {
            return Admission(
                false,
                Observation(hash(held.owner), hash(candidate), held.kind, held.generation, held.attemptGeneration, attemptGeneration, ((System.nanoTime() - held.acquiredNanos) / 1_000_000).coerceIn(0, 600_000), held.releaseState)
            )
        }
        lease = Lease(candidate, kind, ++generation, attemptGeneration, System.nanoTime())
        return Admission(true)
    }

    @Synchronized fun requestRelease(candidate: String) {
        lease?.takeIf { it.owner == candidate && it.releaseState == ReleaseState.HELD }?.releaseState = ReleaseState.RELEASE_REQUESTED
    }

    @Synchronized fun releaseUnconfirmed(candidate: String) {
        lease?.takeIf { it.owner == candidate }?.releaseState = ReleaseState.RELEASE_UNCONFIRMED
    }

    @Synchronized fun release(candidate: String) {
        if (lease?.owner == candidate) {
            lease = null
            dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()
        }
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
