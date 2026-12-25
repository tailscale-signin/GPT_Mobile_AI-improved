package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlin.math.roundToInt

internal const val COMPOSER_TRANSFORM_MILLIS = 1_000

/** Pixel geometry shared by the live layout and its boundary tests. Focus owns expansion. */
internal data class ComposerGeometry(
    val height: Int,
    val editorLeft: Int,
    val editorWidth: Int,
    val editorTop: Int,
    val editorHeight: Int,
    val controlsTop: Int
)

internal fun composerGeometry(
    width: Int,
    progress: Float,
    lineHeight: Int,
    expandedTextHeight: Int,
    controlsHeight: Int,
    inset: Int,
    compactLeading: Int,
    compactTrailing: Int,
    textTop: Int,
    textGap: Int
): ComposerGeometry {
    val p = progress.coerceIn(0f, 1f)
    fun between(from: Int, to: Int) = (from + (to - from) * p).roundToInt()
    val compactHeight = maxOf(controlsHeight, lineHeight + textTop * 2)
    val expandedHeight = textTop + expandedTextHeight + textGap + controlsHeight
    val top = between((compactHeight - lineHeight) / 2, textTop)
    val controlsTop = between((compactHeight - controlsHeight) / 2, expandedHeight - controlsHeight)
    // Keep the first line between the buttons until they have moved below it.
    // Text then grows only into the space the moving controls have actually freed.
    val compactTop = (compactHeight - lineHeight) / 2
    val compactControls = (compactHeight - controlsHeight) / 2
    val clearAt = (
        (compactTop + lineHeight - compactControls).toFloat() /
            (expandedHeight - controlsHeight - compactControls - textTop + compactTop).coerceAtLeast(1)
        ).coerceIn(0f, 0.99f)
    val horizontal = ((p - clearAt) / (1f - clearAt)).coerceIn(0f, 1f)
    val left = (compactLeading + (inset - compactLeading) * horizontal).roundToInt()
    val right = (compactTrailing + (inset - compactTrailing) * horizontal).roundToInt()
    return ComposerGeometry(
        height = between(compactHeight, expandedHeight),
        editorLeft = left,
        editorWidth = (width - left - right).coerceAtLeast(1),
        editorTop = top,
        editorHeight = minOf(between(lineHeight, expandedTextHeight), (controlsTop - top - (textGap * p).roundToInt()).coerceAtLeast(lineHeight)).coerceAtLeast(1),
        controlsTop = controlsTop
    )
}
