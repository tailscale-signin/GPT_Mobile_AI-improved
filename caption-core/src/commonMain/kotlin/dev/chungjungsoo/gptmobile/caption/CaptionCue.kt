package dev.chungjungsoo.gptmobile.caption

/** UTF-16 display offsets are half-open; frame positions describe final playback PCM. */
data class CaptionCue(
    val id: String,
    val segment: Int,
    val startChar: Int,
    val endCharExclusive: Int,
    val startFrame: Long,
    val endFrameExclusive: Long,
    val provenance: CaptionProvenance,
    val revision: Long = 0,
    val sourceRevision: Long = 0
) {
    val range: IntRange get() = startChar until endCharExclusive
    val isWord: Boolean get() = provenance != CaptionProvenance.PHRASE
}

data class CaptionOfferResult(
    val accepted: Int = 0,
    val pending: Int = 0,
    val late: Int = 0,
    val rejected: Int = 0,
    val conflicts: Int = 0
)
