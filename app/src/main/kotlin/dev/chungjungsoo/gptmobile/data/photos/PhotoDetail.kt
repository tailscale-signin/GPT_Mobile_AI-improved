package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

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

    // The provider may offer only a thumbnail and a 1920px preview. Compare the width
    // retained after edge sampling, favoring the smaller transfer on an exact tie.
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
