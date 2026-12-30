package dev.chungjungsoo.gptmobile.studio

import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** The picker, review and dispatch must agree on the provider tier. */
internal fun StudioModel.renderResolution(requested: String, quality: StudioQuality): String {
    if (requested.isNotBlank() || resolutions.isEmpty()) return requested
    val sizes = resolutions.sortedBy {
        val n = it.removeSuffix("K").toDoubleOrNull() ?: 0.0
        if (it.endsWith("K")) n * 1024 else n
    }
    return sizes[sizes.lastIndex * minOf(4, quality.ordinal) / 4]
}

internal fun StudioModel.imageChargeSummary(count: Int, references: Int, requested: String, quality: StudioQuality): String {
    val tier = renderResolution(requested, quality)
    val estimate = estimateImageCharges(count, references, tier)
    val quantity = if (count == 1) "1 image" else "$count images"
    val detail = listOf(provider, quantity, tier).filter(String::isNotBlank).joinToString(" · ")
    if (verifiedFreeRouterImage) return "$detail · Verified free endpoint"
    val amount = estimate.knownSubtotal?.stripTrailingZeros()?.toPlainString() ?: return "$detail · Total cost unknown"
    val label = if (imagePricing.isEmpty()) "Advertised minimum" else "Known subtotal"
    val missing = if (references > 0 && estimate.referenceUsd == null) " · Reference cost unknown" else ""
    return "$detail · $label US$$amount$missing · Final charge may vary"
}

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

/** One-shot recommendation only. The caller must pin and review the exact endpoint before rendering. */
internal data class StudioCloudChoice(val model: StudioModel, val estimate: BigDecimal, val reason: String)

internal fun List<StudioModel>.cloudImageChoice(
    budget: String,
    count: Int,
    references: Int,
    resolution: String,
    quality: StudioQuality,
    performance: Map<String, StudioImagePerformance>,
    freeOnly: Boolean,
    privateMode: Boolean
): StudioCloudChoice? {
    if (privateMode || count !in 1..4 || !budget.matches(Regex("[0-9]{1,6}(?:[.][0-9]{1,8})?"))) return null
    val ceiling = budget.toBigDecimal()
    val candidates = mapNotNull { model ->
        if (model.route != StudioRoute.OPENROUTER ||
            model.unavailableReason.isNotBlank() ||
            model.chatImage ||
            model.profileUid.isBlank() ||
            model.authority.isBlank() ||
            model.provider.isBlank() ||
            count > model.maxCount ||
            references !in model.minReferences..model.maxReferences
        ) {
            return@mapNotNull null
        }
        if (model.verifiedFreeRouterImage) return@mapNotNull StudioCloudChoice(model, BigDecimal.ZERO, "Verified free endpoint")
        if (freeOnly || ceiling.signum() == 0 || model.price == "Free") return@mapNotNull null
        val lines = model.imagePricing
        if (lines.isEmpty() || lines.imagePriceFingerprint() != model.imagePricingFingerprint) return@mapNotNull null
        if (lines.any { it.unit != "image" || it.billable !in setOf("output_image", "input_image", "input_reference") }) return@mapNotNull null
        val estimate = model.estimateImageCharges(count, references, model.renderResolution(resolution, quality))
        if (estimate.referenceUsd == null) return@mapNotNull null
        val amount = estimate.knownSubtotal ?: return@mapNotNull null
        if (amount > ceiling || amount.signum() <= 0) return@mapNotNull null
        StudioCloudChoice(model, amount, "Lowest known image cost within your estimate limit")
    }.sortedBy { it.estimate }
    if (quality in setOf(StudioQuality.INSTANT, StudioQuality.FAST)) {
        val measured = candidates.filter { (performance[it.model.key]?.samples ?: 0) >= 3 }
        if (measured.size >= 2) {
            val best = measured.minBy { performance.getValue(it.model.key).medianMillis }
            val samples = performance.getValue(best.model.key).samples
            return best.copy(reason = "Fastest measured median within your limit · $samples comparable jobs")
        }
    }
    return candidates.firstOrNull()
}
