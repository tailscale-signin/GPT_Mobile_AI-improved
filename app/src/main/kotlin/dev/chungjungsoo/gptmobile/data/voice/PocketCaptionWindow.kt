package dev.chungjungsoo.gptmobile.data.voice

/** Known source and copied PCM stay together; target bounds never include optional neighbors. */
internal data class PocketCaptionWindow(
    val text: String,
    val startByte: Int,
    val startFrame: Long,
    val samples: FloatArray,
    val leadingContextFrames: Int,
    val trailingContextFrames: Int,
    val neighborhood: PocketCaptionNeighborhood? = null,
    val estimatedTargetEndFrame: Long = startFrame + samples.size - trailingContextFrames,
    val openPrefix: Boolean = false,
    /** Both the exact selected source and its synthesis region have ended. */
    val finalSource: Boolean = false
) {
    val endFrame: Long get() = startFrame + samples.size
    val targetStartByte: Int get() = startByte + (neighborhood?.targetStartByte ?: 0)
    val targetEndByte: Int get() = startByte + (neighborhood?.targetEndByte ?: text.toByteArray(Charsets.UTF_8).size)
}
