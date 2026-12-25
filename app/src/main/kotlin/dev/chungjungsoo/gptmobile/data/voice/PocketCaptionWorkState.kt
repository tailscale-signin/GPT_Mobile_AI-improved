package dev.chungjungsoo.gptmobile.data.voice

internal enum class PocketCaptionWorkPhase { IDLE, QUEUED, CONSTRUCTING, READY, ALIGNING, CANCELLATION_PENDING, RETIRING, RETIRED, QUARANTINED }

/** Observes ownership, not completion. Cancelling a constructor never fabricates native retirement. */
internal data class PocketCaptionWorkSnapshot(
    val phase: PocketCaptionWorkPhase = PocketCaptionWorkPhase.IDLE,
    val pendingWindows: Int = 0,
    val nativeInFlight: Boolean = false,
    val cancellationRequested: Boolean = false,
    val inferenceCancellationSupported: Boolean? = null,
    /** True only while a usable alignment owner is actually resident. */
    val modelResident: Boolean = false
)

/** Optional typed observer carried through the existing cancellation callback to the actual JNI boundary. */
internal class PocketCaptionWorkGuard(
    private val check: () -> Unit,
    private val entered: (PocketCaptionWorkPhase) -> Unit,
    private val left: () -> Unit
) : () -> Unit {
    override fun invoke() = check()
    fun nativeEntered(phase: PocketCaptionWorkPhase) = entered(phase)
    fun nativeLeft() = left()
}
