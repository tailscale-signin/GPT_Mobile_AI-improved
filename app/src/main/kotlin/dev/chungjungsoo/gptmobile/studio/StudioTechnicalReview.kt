package dev.chungjungsoo.gptmobile.studio

import java.security.MessageDigest
import kotlin.math.sqrt

/** Technical observations from a bounded local pixel sample, not aesthetic or semantic judgments. */
internal data class StudioTechnicalReview(
    val visiblePixels: Int,
    val transparentPercent: Int,
    val darkPercent: Int?,
    val brightPercent: Int?,
    val lumaSpread: Double?,
    val sampleFingerprint: String
) {
    val largelyTransparent: Boolean get() = transparentPercent >= 95
    val largelyDark: Boolean get() = darkPercent != null && darkPercent >= 90
    val largelyBright: Boolean get() = brightPercent != null && brightPercent >= 90
    val lowLumaVariation: Boolean get() = lumaSpread != null && lumaSpread < 8.0
}

/** A single nonzero alpha value protects intentionally sparse art from replacement. */
internal inline fun fullyTransparent(width: Int, height: Int, readRow: (Int, IntArray) -> Unit): Boolean {
    val row = IntArray(width)
    for (y in 0 until height) {
        readRow(y, row)
        if (row.any { it ushr 24 != 0 }) return false
    }
    return true
}

/** Recommend only a unique, visible result when every sample could be inspected. */
internal fun preferredStudioCandidate(reviews: Map<String, StudioTechnicalReview?>): String? {
    if (reviews.size < 2 || reviews.values.any { it == null }) return null
    val warnings = reviews.mapValues { (_, sample) ->
        val review = requireNotNull(sample)
        listOf(review.largelyTransparent, review.largelyDark, review.largelyBright, review.lowLumaVariation).count { it }
    }
    return warnings.entries.singleOrNull { it.value == 0 }?.key
}

internal fun reviewStudioPixels(pixels: IntArray, width: Int, height: Int): StudioTechnicalReview {
    require(width in 1..128 && height in 1..128 && pixels.size == width * height)
    var visible = 0
    var dark = 0
    var bright = 0
    var total = 0.0
    var squares = 0.0
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update(width.toByte())
    hash.update(height.toByte())
    for (pixel in pixels) {
        val alpha = pixel ushr 24
        val red = pixel ushr 16 and 255
        val green = pixel ushr 8 and 255
        val blue = pixel and 255
        hash.update(byteArrayOf(alpha.toByte(), red.toByte(), green.toByte(), blue.toByte()))
        if (alpha < 16) continue
        visible++
        val luma = 0.2126 * red + 0.7152 * green + 0.0722 * blue
        if (luma <= 12) dark++
        if (luma >= 243) bright++
        total += luma
        squares += luma * luma
    }
    fun percent(value: Int, denominator: Int): Int = (value * 100 + denominator / 2) / denominator
    return StudioTechnicalReview(
        visiblePixels = visible,
        transparentPercent = percent(pixels.size - visible, pixels.size),
        darkPercent = if (visible == 0) null else percent(dark, visible),
        brightPercent = if (visible == 0) null else percent(bright, visible),
        lumaSpread = if (visible == 0) null else sqrt((squares / visible - (total / visible) * (total / visible)).coerceAtLeast(0.0)),
        sampleFingerprint = hash.digest().joinToString("") { "%02x".format(it) }
    )
}
