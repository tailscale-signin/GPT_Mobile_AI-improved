package dev.chungjungsoo.gptmobile.presentation.ui.chat

internal const val ANSWER_SWEEP_MILLIS = 1_000
internal const val ANSWER_SWEEP_WIDTH = 0.56f

/** The entire band enters from the left, crosses the answer and clears the right edge. */
internal fun answerSweepLeft(progress: Float): Float = progress * (1f + ANSWER_SWEEP_WIDTH) - ANSWER_SWEEP_WIDTH

/** A soft entrance and exit within the same second, including the glow. */
internal fun answerSweepOpacity(progress: Float): Float {
    if (!progress.isFinite()) return 0f
    val t = minOf(progress / 0.12f, (1f - progress) / 0.2f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
