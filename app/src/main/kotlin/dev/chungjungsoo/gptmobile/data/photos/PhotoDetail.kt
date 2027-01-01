package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlin.math.sqrt

internal data class PreviewSize(val width: Int, val height: Int)

/** Limits apply to the decoded image. Transfers still share the existing byte and time limits. */
internal enum class PhotoDetail(val edge: Int, val pixels: Int) {
    THUMBNAIL(384, 110_000),
    STANDARD(1024, 512_000),
    PRO(1536, 1_600_000),
    ULTRA(2048, 2_400_000);

    val enhanced: Boolean get() = this == PRO || this == ULTRA

    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1

        // Some codecs round each dimension up independently for odd-sized images.
        fun sampled(dimension: Int) = (dimension + sample - 1) / sample
        while (sampled(maxOf(width, height)) > edge || sampled(width) * sampled(height) > pixels) sample *= 2
        return sample
    }

    /** Target the largest native frame inside both limits. Only enhanced previews need precise scaling. */
    fun targetSize(width: Int, height: Int): PreviewSize? {
        if (!enhanced || width <= 0 || height <= 0) return null
        val scale = minOf(edge.toDouble() / maxOf(width, height), sqrt(pixels.toDouble() / width / height))
        if (scale >= 1.0) return null
        // Rounding down a very short side can lose a pixel even against the sampled fallback.
        val sample = sampleSize(width, height)
        fun scaled(side: Int) = maxOf((side * scale).toInt(), (side + sample - 1) / sample)
        val w = scaled(width)
        val h = scaled(height)
        return if (w * h <= pixels) PreviewSize(w, h) else null
    }

    /** Break ties using the pixels this mode can actually show. Wide banners can lose most of their area at the edge limit. */
    fun displayPixels(hit: PhotoHit): Int {
        val width = hit.previewWidth
        val height = hit.previewHeight
        if (!enhanced || width !in 48..8192 || height !in 48..8192 || width * height > 12_000_000) return 0
        targetSize(width, height)?.let { return it.width * it.height }
        val sample = sampleSize(width, height)
        return ((width + sample - 1) / sample) * ((height + sample - 1) / sample)
    }

    // Before downloading, compare conservative fallback widths. Avoid paying for an
    // oversized transfer when an in-budget variant is at least as good on every decoder.
    fun preferredWidth(hit: PhotoHit): Int? {
        if (!enhanced || hit.previewVariants.isEmpty()) return null
        fun retained(width: Int) = if (width > edge) width / 2 else width
        val base = retained(hit.previewWidth)
        return hit.previewVariants.keys.asSequence()
            .filter { it in 640..2048 && retained(it) > base }
            .maxWithOrNull(compareBy<Int> { retained(it) }.thenByDescending { it })
    }

    fun preferredPreview(hit: PhotoHit): PhotoHit? {
        val width = preferredWidth(hit) ?: return null
        return hit.copy(thumbnail = hit.previewVariants.getValue(width), previewVariants = emptyMap())
    }

    fun candidates(requested: Int): Int = when (this) {
        PRO -> maxOf(requested, 3)
        ULTRA -> 4
        else -> requested
    }

    companion object {
        fun forEffort(effort: IntelligenceEffort?, conserve: Boolean = false): PhotoDetail = when {
            conserve -> STANDARD
            effort == IntelligenceEffort.ULTRA -> ULTRA
            effort == IntelligenceEffort.PRO -> PRO
            else -> STANDARD
        }

        /** Score the actual file, before subsampling. A provider's original can be much larger than its preview. */
        fun resolution(width: Int, height: Int): Int = when (minOf(width, height)) {
            in 960..Int.MAX_VALUE -> 6
            in 640..959 -> 5
            in 400..639 -> 4
            in 240..399 -> 3
            in 120..239 -> 2
            in 48..119 -> 1
            else -> 0
        }
    }
}
