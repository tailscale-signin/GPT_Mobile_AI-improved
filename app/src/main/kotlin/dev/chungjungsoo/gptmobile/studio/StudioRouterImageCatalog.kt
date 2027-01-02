package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The provider tag can itself contain slashes; model IDs always have exactly author/slug. */
internal fun pinnedRouterModelId(key: String?): String? {
    if (key == null || key.length > 2048 || !key.startsWith("OPENROUTER/")) return null
    val parts = key.split('/')
    if (parts.size < 5 || parts[1].isBlank()) return null
    return parts.takeLast(2).joinToString("/").takeIf(routerModelId::matches)
}

internal const val STUDIO_ENDPOINT_VERIFICATION_REQUIRED = "Verify endpoint before generating"

internal val StudioModel.needsEndpointVerification: Boolean
    get() = route == StudioRoute.OPENROUTER && unavailableReason == STUDIO_ENDPOINT_VERIFICATION_REQUIRED

internal val StudioModel.verifiedFreeRouterImage: Boolean
    get() = route == StudioRoute.OPENROUTER &&
        !chatImage &&
        unavailableReason.isBlank() &&
        id.endsWith(":free") &&
        price == "Free" &&
        provider.isNotBlank() &&
        imagePricing.size in 1..128 &&
        imagePricing.any { it.billable in setOf("output_image", "output_token") } &&
        imagePricing.all { it.unit in setOf("image", "token", "megapixel") && it.costUsd.toBigDecimalOrNull()?.signum() == 0 } &&
        imagePricingFingerprint == imagePricing.imagePriceFingerprint()

internal fun mergeRouterImageCatalog(
    dedicated: List<StudioModel>,
    general: List<JsonObject>,
    uid: String,
    preferred: String
): List<StudioModel> {
    val known = dedicated.map { it.id }.toSet()
    val chat = general.mapNotNull { entry ->
        val id = entry.textAt("id")?.takeIf(routerModelId::matches) ?: return@mapNotNull null
        if (id in known) return@mapNotNull null
        val architecture = entry.objectAt("architecture")
        val output = architecture.stringsAt("output_modalities")
        val input = architecture.stringsAt("input_modalities")
        if ("image" !in output || "text" !in output || "text" !in input) return@mapNotNull null
        val refs = if ("image" in input) 1 else 0
        StudioModel(
            StudioRoute.OPENROUTER,
            id,
            entry.textAt("name")?.take(160) ?: id,
            uid,
            operations = if (refs == 1) listOf(StudioOperation.CREATE, StudioOperation.EDIT) else listOf(StudioOperation.CREATE),
            maxReferences = refs,
            price = "Usage-based",
            chatImage = true
        )
    }.distinctBy { it.id }
    return (dedicated + chat).distinctBy { it.key }.sortedBy {
        when {
            it.id == preferred -> 0
            it.verifiedFreeRouterImage -> 1
            else -> 2
        }
    }
}

internal fun routerChatImagePayload(
    request: StudioRequest,
    policy: StudioRouterPolicy,
    images: List<String>
): JsonObject = buildJsonObject {
    require(request.model.chatImage && request.model.unavailableReason.isBlank())
    require(images.size in 0..request.model.maxReferences)
    put("model", request.model.id)
    put("stream", false)
    put("modalities", JsonArray(listOf(JsonPrimitive("text"), JsonPrimitive("image"))))
    val content = buildJsonArray {
        add(
            buildJsonObject {
                put("type", "text")
                put("text", request.prompt)
            }
        )
        images.forEach { image ->
            add(
                buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:image/png;base64,$image") }
                }
            )
        }
    }
    val message = buildJsonObject {
        put("role", "user")
        put("content", content)
    }
    put("messages", JsonArray(listOf(message)))
    val provider = policy.parameters(request.model, request.quality, null)
    if (provider.isNotEmpty()) put("provider", provider)
}

internal fun routerChatImageOutput(response: JsonObject, request: StudioRequest): StudioOutput {
    val message = response.listAt("choices").firstOrNull()?.objectAt("message") ?: error("No image was returned.")
    val url = message.listAt("images").singleOrNull()?.objectAt("image_url")?.textAt("url")
        ?: error("Expected one inline image from the provider.")
    val header = url.substringBefore(',')
    require(header in setOf("data:image/png;base64", "data:image/jpeg;base64", "data:image/webp;base64")) {
        "The provider did not return a supported inline image."
    }
    return StudioOutput(
        studioB64(url.substringAfter(',', "")),
        StudioReceipt(response.textAt("model")?.take(160) ?: request.model.id, "OpenRouter", costUsd = response.imageCost())
    )
}

/** Only like-for-like output-image prices are comparable; token and megapixel rates are not totals. */
internal val StudioModel.outputImageRate: Double?
    get() {
        if (unavailableReason.isNotBlank()) return null
        if (verifiedFreeRouterImage) return 0.0
        if (!price.startsWith("From US$") || !price.endsWith("/image")) return null
        return price.removePrefix("From US$").removeSuffix("/image").toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0 }
    }

/** Model IDs, not connection identifiers or API keys, are stored for picker preferences. */
internal val StudioModel.pickerIdentity: String
    get() = "${route.name}/$id"

internal fun List<StudioModel>.sortImagePicker(mode: String, recent: List<String>): List<StudioModel> = when (mode) {
    "Name A–Z" -> sortedBy { it.label.lowercase() }
    "Image price" -> sortedWith(compareBy<StudioModel> { it.outputImageRate == null }.thenBy { it.outputImageRate })
    "Resolution" -> sortedByDescending { it.imageResolutionCeiling }
    "Streaming" -> sortedByDescending { it.supportsStream }
    "Recent" -> sortedBy { recent.indexOf(it.pickerIdentity).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
    else -> this
}

/** Sort on a selected resolution tier, not a cheaper unrelated output size. */
internal fun List<StudioModel>.sortByRequestedImagePrice(resolution: String, quality: StudioQuality = StudioQuality.BALANCED): List<StudioModel> =
    map { it to it.estimateImageCharges(1, 0, it.renderResolution(resolution, quality)).outputUsd }
        .sortedWith(compareBy<Pair<StudioModel, java.math.BigDecimal?>> { it.second == null }.thenBy { it.second })
        .map { it.first }

/** Rank only advertised controls, never claim that resolution or a quality option is a visual benchmark. */
private fun resolutionPixels(value: String): Int {
    val number = value.removeSuffix("K").toDoubleOrNull() ?: return 0
    return (if (value.endsWith("K")) number * 1024 else number).toInt()
}

internal val StudioModel.imageResolutionLabel: String?
    get() = resolutions.maxByOrNull(::resolutionPixels)?.takeIf { resolutionPixels(it) > 0 }

internal val StudioModel.imageResolutionCeiling: Int
    get() = imageResolutionLabel?.let(::resolutionPixels) ?: 0

internal fun List<StudioModel>.recommendImageModel(
    quality: StudioQuality,
    performance: Map<String, StudioImagePerformance> = emptyMap()
): StudioModel? {
    val available = filter { it.unavailableReason.isBlank() }
    if (quality in setOf(StudioQuality.INSTANT, StudioQuality.FAST)) {
        val measured = available.filter { (performance[it.key]?.samples ?: 0) >= 3 }
        if (measured.size >= 2) return measured.minByOrNull { checkNotNull(performance[it.key]).medianMillis }
    }
    return when (quality) {
        StudioQuality.INSTANT -> available.firstOrNull { it.supportsStream } ?: available.firstOrNull()
        StudioQuality.FAST -> available.firstOrNull { it.supportsStream } ?: available.firstOrNull()
        StudioQuality.BALANCED -> available.firstOrNull()
        StudioQuality.ADVANCED, StudioQuality.PRO, StudioQuality.ULTRA -> available.maxWithOrNull(
            compareBy<StudioModel> { it.imageResolutionCeiling }
                .thenBy { it.qualities.size }
                .thenBy { it.supportsStream }
        )
    }
}

/** Lower bound, not a total estimate: other billable input, resolution or token charges can apply. */
internal fun StudioModel.imageOutputLowerBound(count: Int): java.math.BigDecimal? {
    if (count !in 1..maxCount.coerceIn(1, 4) || unavailableReason.isNotBlank()) return null
    if (verifiedFreeRouterImage) return java.math.BigDecimal.ZERO
    if (!price.startsWith("From US$") || !price.endsWith("/image")) return null
    return price.removePrefix("From US$").removeSuffix("/image").toBigDecimalOrNull()
        ?.takeIf { it.signum() >= 0 && it.scale() in -12..16 }
        ?.multiply(java.math.BigDecimal.valueOf(count.toLong()))
}
