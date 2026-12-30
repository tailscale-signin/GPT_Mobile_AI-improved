package dev.chungjungsoo.gptmobile.studio

import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Keep the complete pricing schedule for review; do not confuse variant tiers with additive charges. */
internal fun JsonObject.verifiedImagePriceLines(): List<StudioImagePriceLine> {
    val raw = get("pricing") as? JsonArray ?: return emptyList()
    if (raw.size !in 1..128) return emptyList()
    val parsed = raw.map { item ->
        val line = item as? JsonObject ?: return emptyList()
        val billable = line.textAt("billable")?.takeIf { it.matches(Regex("[a-z_]{1,64}")) } ?: return emptyList()
        val unit = line.textAt("unit")?.takeIf { it.matches(Regex("[a-z_]{1,32}")) } ?: return emptyList()
        val cost = line.textAt("cost_usd")?.takeIf { it.length <= 32 }?.toBigDecimalOrNull()
            ?.takeIf { it.signum() >= 0 && it.scale() in -12..16 } ?: return emptyList()
        val variant = line.textAt("variant").orEmpty()
        if (variant.length > 64 || variant.any(Char::isISOControl)) return emptyList()
        StudioImagePriceLine(billable, unit, cost.stripTrailingZeros().toPlainString(), variant.lowercase())
    }
    return parsed.sortedWith(compareBy({ it.billable }, { it.unit }, { it.variant }, { it.costUsd }))
}

internal fun List<StudioImagePriceLine>.imagePriceFingerprint(): String {
    if (isEmpty()) return ""
    val canonical = joinToString("\n") { "${it.billable}|${it.unit}|${it.variant.length}:${it.variant}|${it.costUsd}" }
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal data class StudioImageEstimate(val outputUsd: BigDecimal?, val referenceUsd: BigDecimal?) {
    val knownSubtotal: BigDecimal? get() = outputUsd?.add(referenceUsd ?: BigDecimal.ZERO)
}

/** Only calculate directly comparable flat or matching resolution-tier per-image lines.
 * Token and megapixel charges remain unknown; this is not a final quote. */
internal fun StudioModel.estimateImageCharges(count: Int, references: Int, resolution: String): StudioImageEstimate {
    if (unavailableReason.isNotBlank() || count !in 1..maxCount.coerceIn(1, 4) || references !in 0..maxReferences) {
        return StudioImageEstimate(null, null)
    }
    fun rate(lines: List<StudioImagePriceLine>): BigDecimal? {
        if (lines.any { it.unit != "image" }) return null
        val exact = lines.filter { it.variant.isNotBlank() && it.variant == resolution.lowercase() }
        val flat = lines.filter { it.variant.isBlank() }
        val chosen = when {
            exact.size == 1 -> exact.single()
            exact.isNotEmpty() -> return null
            lines.any { it.variant.isNotBlank() } -> return null
            flat.size == 1 -> flat.single()
            else -> return null
        }
        return chosen.costUsd.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it.scale() in -12..16 }
    }
    if (imagePricing.isEmpty()) return StudioImageEstimate(imageOutputLowerBound(count), null)
    val output = rate(imagePricing.filter { it.billable in setOf("output_image", "output_token") })
        ?.multiply(BigDecimal.valueOf(count.toLong()))
    // Two input billing labels may be alternatives rather than cumulative. Do not guess.
    val input = if (references == 0) {
        BigDecimal.ZERO
    } else {
        val inputs = imagePricing.filter { it.billable in setOf("input_image", "input_reference") }
        if (inputs.map { it.billable }.distinct().size > 1) {
            null
        } else {
            rate(inputs)?.multiply(BigDecimal.valueOf(references.toLong()))
        }
    }
    return StudioImageEstimate(output, input)
}
