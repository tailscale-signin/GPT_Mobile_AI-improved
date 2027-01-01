package dev.chungjungsoo.gptmobile.presentation.ui.chat

/**
 * Correlates the layout and draw observations for one decoded preview attempt.
 * A draw alone can be offscreen; clipped window bounds alone do not establish a draw.
 * This is renderer telemetry, not a screenshot or proof of what the reader saw.
 */
internal class PhotoDeliveryObservation(private val record: (String) -> Unit) {
    private var placed = false
    private var drawn = false
    private var inViewport = false
    private var reported = false

    fun positioned(width: Int, height: Int, clippedWidth: Float, clippedHeight: Float) {
        if (width <= 0 || height <= 0) {
            inViewport = false
            return
        }
        if (!placed) {
            placed = true
            record("PREVIEW_PLACED")
        }
        val visible = clippedWidth.coerceIn(0f, width.toFloat()) * clippedHeight.coerceIn(0f, height.toFloat())
        inViewport = visible >= width.toFloat() * height.toFloat() * 0.5f
    }

    fun drawn() {
        if (!drawn) {
            drawn = true
            record("PREVIEW_DRAWN")
        }
        reportViewport()
    }

    private fun reportViewport() {
        if (placed && drawn && inViewport && !reported) {
            reported = true
            record("PREVIEW_DRAWN_IN_VIEWPORT")
        }
    }
}
