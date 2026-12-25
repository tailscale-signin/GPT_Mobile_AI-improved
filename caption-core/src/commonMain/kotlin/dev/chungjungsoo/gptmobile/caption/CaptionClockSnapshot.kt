package dev.chungjungsoo.gptmobile.caption

/**
 * Read-only host observation. Uncertainty is an empirical estimate, not Android's guarantee.
 * Accepted frames are successful writes in the same final PCM domain as presented frames.
 */
data class CaptionClockSnapshot(
    val identity: CaptionIdentity,
    val presentedFrame: Long,
    val acceptedFrame: Long,
    val observedAtNanos: Long,
    val playing: Boolean,
    val quality: CaptionClockQuality,
    val uncertaintyFrames: Long = 0,
    val clockEpoch: Long = 0,
    val routeEpoch: Long = 0,
    val terminal: Boolean = false,
    val transport: CaptionTransport = if (playing) CaptionTransport.PLAYING else CaptionTransport.PAUSED
) {
    val lowerFrame: Long get() = (presentedFrame - uncertaintyFrames).coerceAtLeast(0)
    val upperFrame: Long get() = if (uncertaintyFrames > Long.MAX_VALUE - presentedFrame) acceptedFrame else minOf(acceptedFrame, presentedFrame + uncertaintyFrames)
}
