package dev.chungjungsoo.gptmobile.studio

import kotlin.math.roundToInt

/** Channel order, normalization and class indices from the two pinned MediaPipe model metadata records. */
internal object StudioSubjectMask {
    const val TOUCH_EDGE = 512
    const val SCENE_EDGE = 257
    private val names = listOf(
        "background", "airplane", "bicycle", "bird", "boat", "bottle", "bus", "car", "cat", "chair",
        "cow", "dining table", "dog", "horse", "motorbike", "person", "potted plant", "sheep", "sofa", "train", "TV"
    )

    /** Magic Touch takes normalized RGB and a fourth channel marking the requested point. */
    fun touch(pixels: IntArray, x: Float, y: Float): FloatArray {
        require(x in 0f..1f && y in 0f..1f && pixels.size == TOUCH_EDGE * TOUCH_EDGE)
        val cx = (x * (TOUCH_EDGE - 1)).roundToInt()
        val cy = (y * (TOUCH_EDGE - 1)).roundToInt()
        val result = FloatArray(4 * pixels.size)
        for (i in pixels.indices) {
            val dx = i % TOUCH_EDGE - cx
            val dy = i / TOUCH_EDGE - cy
            val color = pixels[i]
            result[4 * i] = (color ushr 16 and 255) / 255f
            result[4 * i + 1] = (color ushr 8 and 255) / 255f
            result[4 * i + 2] = (color and 255) / 255f
            if (dx * dx + dy * dy <= 16) result[4 * i + 3] = 1f
        }
        return result
    }

    /** White with variable alpha. Composite over black for inpaint or use DST_IN for a cutout. */
    fun matte(probabilities: FloatArray): IntArray {
        require(probabilities.size == TOUCH_EDGE * TOUCH_EDGE)
        var subject = 0
        val result = IntArray(probabilities.size) { i ->
            val p = probabilities[i]
            require(p in 0f..1f)
            if (p >= 0.5f) subject++
            ((p * 255f).roundToInt() shl 24) or 0x00FFFFFF
        }
        check(subject in 1 until result.size) { "Choose a more distinct subject." }
        return result
    }

    fun scene(pixels: IntArray): FloatArray {
        require(pixels.size == SCENE_EDGE * SCENE_EDGE)
        return FloatArray(3 * pixels.size) { i ->
            (pixels[i / 3] ushr (16 - 8 * (i % 3)) and 255) / 127.5f - 1f
        }
    }

    /** Semantic areas, not object counts. Skip the background and very small uncertain fragments. */
    fun labels(scores: FloatArray): List<String> {
        val total = SCENE_EDGE * SCENE_EDGE
        require(scores.size == total * names.size)
        val counts = IntArray(names.size)
        for (base in scores.indices step names.size) {
            var best = 0
            for (c in names.indices) {
                val value = scores[base + c]
                require(value.isFinite())
                if (value > scores[base + best]) best = c
            }
            counts[best]++
        }
        return (1..names.lastIndex).filter { counts[it] >= total / 200 }.sortedByDescending { counts[it] }
            .take(5).map { names[it] }
    }
}
