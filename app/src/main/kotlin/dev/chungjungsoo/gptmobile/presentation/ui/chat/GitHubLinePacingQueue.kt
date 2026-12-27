package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** FIFO distance budgets. Appending output never changes a running segment's deadline. */
internal class GitHubLinePacingQueue {
    // A single shared scale keeps viewport corrections constant-time even when
    // hundreds of lines arrive faster than they can be read.
    private data class Segment(var units: Double, var millis: Long)
    private val segments = ArrayDeque<Segment>()
    private var remainingUnits = 0.0
    private var pixelsPerUnit = 1.0

    var remainingMillis: Long = 0L
        private set
    val remainingPixels: Float get() = (remainingUnits * pixelsPerUnit).toFloat()
    val isEmpty: Boolean get() = segments.isEmpty()

    fun append(renderedLines: Int, pixels: Float) {
        if (renderedLines <= 0 || !pixels.isFinite() || pixels <= 0f) return
        val duration = if (renderedLines == 1) GITHUB_BOTTOM_FOLLOW_MILLIS.toLong() else renderedLines.toLong() * 1000L
        // Repeated near-total collapses interleaved with new lines can eventually
        // exhaust even Double's exponent range. Normalize only on extreme appends.
        if (pixelsPerUnit < Float.MIN_VALUE || pixelsPerUnit > Float.MAX_VALUE) {
            segments.forEach { it.units *= pixelsPerUnit }
            remainingUnits *= pixelsPerUnit
            pixelsPerUnit = 1.0
        }
        val units = pixels / pixelsPerUnit
        segments.addLast(Segment(units, duration))
        remainingUnits += units
        remainingMillis += duration
    }

    /** Preserve pacing during reflow only while there is still content below the viewport. */
    fun reconcileDistance(pixels: Float) {
        if (segments.isEmpty() || !pixels.isFinite()) return
        // The keyboard can close mid-scroll. Empty segments would otherwise
        // keep the next line waiting behind time reserved for visible text.
        if (pixels <= 0f) return clear()
        pixelsPerUnit = pixels / remainingUnits
    }

    fun advance(elapsedMillis: Long): Float {
        var remaining = elapsedMillis.coerceAtLeast(0L)
        var units = 0.0
        while (remaining > 0 && segments.isNotEmpty()) {
            val segment = segments.first()
            val time = minOf(remaining, segment.millis)
            val step = segment.units * (time.toDouble() / segment.millis)
            units += step
            segment.units -= step
            segment.millis -= time
            remainingMillis -= time
            remaining -= time
            if (segment.millis == 0L) segments.removeFirst()
        }
        val pixels = units * pixelsPerUnit
        remainingUnits -= units
        if (segments.isEmpty()) {
            clear()
        } else if (remainingUnits <= 0.0) {
            // Subtracting a dominant segment can round away a tiny remainder.
            remainingUnits = segments.sumOf { it.units }
        }
        return pixels.toFloat()
    }

    fun clear() {
        segments.clear()
        remainingMillis = 0L
        remainingUnits = 0.0
        pixelsPerUnit = 1.0
    }
}
