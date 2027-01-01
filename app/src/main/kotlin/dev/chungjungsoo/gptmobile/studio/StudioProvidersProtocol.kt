package dev.chungjungsoo.gptmobile.studio

import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonObject.textAt(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.flagAt(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.intAt(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
internal fun JsonObject.longAt(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.objectAt(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.listAt(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun JsonObject.stringsAt(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
internal fun JsonObject.imageCost() = (objectAt("usage")["cost"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }

internal const val STUDIO_OUTPUT_LIMIT = 12 * 1024 * 1024
internal const val STUDIO_INPUT_LIMIT = 8 * 1024 * 1024
internal val studioJobId = Regex("[A-Za-z0-9_-]{8,160}")
internal val routerModelId = Regex("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,99}/[a-zA-Z0-9_-][a-zA-Z0-9._:-]{0,159}")
internal val studioRatios = listOf("1:1", "16:9", "9:16", "4:3", "3:4", "3:2", "2:3")

internal fun studioActions(min: Int, max: Int): List<StudioOperation> = StudioOperation.entries.filter {
    when (it) {
        StudioOperation.CREATE -> min == 0
        StudioOperation.UPSCALE -> false
        else -> max > 0
    }
}

internal fun studioB64(data: String): ByteArray {
    require(data.length in 1..(STUDIO_OUTPUT_LIMIT * 4 / 3)) { "Image exceeds the download limit." }
    return Base64.getDecoder().decode(data)
}

internal fun StudioRequest.validateStudioOptions() {
    require(prompt.isNotBlank() && prompt.length <= 8000 && negative.length <= 2000)
    require(operation in model.operations) { "Choose a model that supports this operation." }
    require(references.size in model.minReferences..model.maxReferences && references.size <= 8) { "Check the reference photo count." }
    require(operation == StudioOperation.CREATE || references.isNotEmpty()) { "Select an image to edit." }
    require(mask == null || references.isNotEmpty())
    require(model.route != StudioRoute.GATEWAY || operation !in setOf(StudioOperation.INPAINT, StudioOperation.EXPAND) || model.supportsMask) {
        "Choose a model with native mask support."
    }
    require(count in 1..minOf(4, model.maxCount))
    require(ratio.isBlank() || ratio in model.ratios)
    require(resolution.isBlank() || resolution in model.resolutions || (model.supportsSize && resolution.matches(Regex("[0-9]{3,4}x[0-9]{3,4}"))))
    require(steps == null || steps in 1..model.stepLimit)
    require(guidance == null || guidance in 1f..15f)
    require(model.family != "flux3" || guidance == null || model.supportsGuidance || guidance == 1f) {
        "FLUX 3 Image Klein distilled uses a fixed guidance of 1."
    }
    require(seed == null || seed >= 0)
}

internal fun StudioRequest.dimensions(): Pair<Int, Int> {
    val step = model.dimensionMultiple
    val max = model.dimensionLimit
    if ('x' in resolution) {
        val sides = resolution.split('x').map(String::toInt)
        require(sides.size == 2 && sides.all { it in 256..max && it % step == 0 }) {
            "Choose dimensions from 256 to $max in multiples of $step."
        }
        return sides[0] to sides[1]
    }
    val edge = when (resolution) {
        "512" -> 512
        "768" -> 768
        "1K" -> 1024
        "1.5K", "1536" -> 1536
        "2K" -> if (model.route == StudioRoute.GATEWAY) 2048 else 1024
        else -> if (model.route == StudioRoute.GATEWAY) resolution.toIntOrNull() ?: minOf(1024, max) else 1024
    }
    require(model.route != StudioRoute.GATEWAY || edge in 256..max && edge % step == 0) {
        "Choose dimensions from 256 to $max in multiples of $step."
    }
    val sides = ratio.ifBlank { "1:1" }.split(':').map(String::toInt)
    fun scaled(side: Int) = ((edge.toDouble() * side / sides.max() / step).roundToInt() * step).coerceAtLeast(256)
    return scaled(sides.first()) to scaled(sides.last())
}

internal fun gatewayImageModels(document: JsonObject, uid: String): List<StudioModel> {
    check(document.intAt("schemaVersion") == 1) { "Update Windows Gateway to use Image Studio." }
    return document.listAt("models").mapNotNull { entry ->
        val id = entry.textAt("id")?.takeIf { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) } ?: return@mapNotNull null
        val family = entry.textAt("family")?.takeIf { it in setOf("flux3", "flux2", "flux1", "zimage", "qwen", "qwen-edit", "ming", "checkpoint", "rembg", "withoutbg", "realesrgan", "localai", "automatic1111", "diffusers") } ?: return@mapNotNull null
        val label = entry.textAt("name")?.take(160) ?: id
        val unavailable = when (entry.textAt("compatibility")) {
            null, "", "compatible", "unverified" -> ""
            else -> entry.textAt("compatibilityMessage")?.filterNot(Char::isISOControl)?.take(200)
                ?.takeIf { it.isNotBlank() } ?: "Update the image renderer on the PC before using this model."
        }
        if (family in setOf("rembg", "withoutbg", "realesrgan")) {
            return@mapNotNull StudioModel(
                StudioRoute.GATEWAY, id, label, uid,
                operations = listOf(if (family == "realesrgan") StudioOperation.UPSCALE else StudioOperation.REMOVE_BACKGROUND),
                minReferences = 1, maxReferences = 1, family = family, price = "Local", unavailableReason = unavailable
            )
        }
        val tuning = family !in setOf("localai", "diffusers")
        val max = (entry.intAt("maxReferences") ?: 0).coerceIn(0, if (family == "flux3") 1 else 3)
        val step = if (family in setOf("flux3", "flux2", "flux1", "zimage", "qwen", "qwen-edit")) 16 else 8
        val edge = minOf(entry.intAt("maxSize") ?: 1024, if (family == "ming") 2048 else 1536).let { it - it % step }
        if (edge < 256) return@mapNotNull null
        val mask = family != "flux3" && max > 0 && entry.flagAt("mask")
        val resolutions = mapOf("512" to 512, "768" to 768, "1K" to 1024, "1.5K" to 1536, "2K" to 2048)
            .filterValues { it <= edge }.keys.toList().ifEmpty { listOf(edge.toString()) }
        StudioModel(
            StudioRoute.GATEWAY, id, label, uid,
            operations = studioActions(if (family == "qwen-edit") 1 else 0, max).filter {
                it != StudioOperation.REMOVE_BACKGROUND && (mask || it !in setOf(StudioOperation.INPAINT, StudioOperation.EXPAND))
            },
            minReferences = if (family == "qwen-edit") 1 else 0, maxReferences = max, ratios = studioRatios + "4:5",
            resolutions = resolutions,
            maxCount = if (family == "flux3") 1 else (entry.intAt("maxCount") ?: 1).coerceIn(1, 4), supportsSeed = tuning,
            supportsNegative = tuning && family != "flux3" && entry.flagAt("negative"), supportsSteps = tuning,
            supportsGuidance = tuning && (family != "flux3" || entry.textAt("variant") == "base"),
            supportsMask = mask, supportsSize = true, family = family, price = "Local",
            unavailableReason = unavailable,
            loras = entry.stringsAt("loras").filter { it.length <= 180 }.take(200),
            controlNets = entry.stringsAt("controlNets").filter { it.length <= 180 }.take(200),
            maxSize = edge, maxSteps = (entry.intAt("maxSteps") ?: 50).coerceIn(1, 50)
        )
    }
}

internal fun routerImageModel(summary: JsonObject, uid: String, endpoint: JsonObject? = null): StudioModel? {
    val id = summary.textAt("id")?.takeIf(routerModelId::matches) ?: return null
    val record = endpoint ?: summary
    val params = record.objectAt("supported_parameters")
    fun values(key: String) = params.objectAt(key).stringsAt("values").filter { it.isNotBlank() && it.length <= 32 }.distinct()
    val formats = values("output_format")
    if (formats.isNotEmpty() && formats.none { it in setOf("png", "jpeg", "webp") }) return null
    val refs = params.objectAt("input_references")
    val min = (refs.intAt("min") ?: 0).coerceAtLeast(0)
    val max = (refs.intAt("max") ?: if (refs.isNotEmpty()) 1 else 0).coerceIn(0, 8)
    if (min > max) return null
    val pricing = record.listAt("pricing").mapNotNull { line ->
        val raw = line.textAt("cost_usd")?.takeIf { it.length <= 32 }?.toBigDecimalOrNull() ?: return@mapNotNull null
        val unit = line.textAt("unit")?.takeIf { it in setOf("image", "megapixel", "token") } ?: return@mapNotNull null
        if (line.textAt("billable") !in setOf("output_image", "output_token") || raw.signum() < 0 || raw.scale() !in -12..16) return@mapNotNull null
        raw to unit
    }.minWithOrNull(
        compareBy<Pair<java.math.BigDecimal, String>> {
            when (it.second) {
                "image" -> 0
                "megapixel" -> 1
                else -> 2
            }
        }.thenBy { it.first }
    )
    val slug = record.textAt("provider_slug").orEmpty()
    // provider_slug names the options namespace. Only provider_tag can pin a request.
    val provider = record.textAt("provider_tag").orEmpty()
    val passthrough = record.stringsAt("allowed_passthrough_parameters")
    val maskTransport = when {
        "markup" in params -> "markup"
        "mask" in passthrough && id.startsWith("black-forest-labs/") && slug.isNotBlank() -> "provider"
        else -> ""
    }
    val mask = maskTransport.isNotBlank()
    val free = endpoint != null && id.endsWith(":free") && provider.isNotBlank() && record.hasExplicitZeroImagePricing()
    val priceLines = if (endpoint != null) record.verifiedImagePriceLines() else emptyList()
    return StudioModel(
        StudioRoute.OPENROUTER, id, summary.textAt("name")?.take(160) ?: id, uid,
        operations = studioActions(min, max).filter { it !in setOf(StudioOperation.INPAINT, StudioOperation.EXPAND) || mask }, minReferences = min, maxReferences = max,
        maxCount = (params.objectAt("n").intAt("max") ?: 1).coerceIn(1, 4),
        ratios = values("aspect_ratio").filter { it.matches(Regex("[0-9]{1,2}:[0-9]{1,2}")) },
        resolutions = values("resolution").filter { it in listOf("512", "768", "1K", "1.5K", "2K", "2.5K", "3.5K", "4K") },
        supportsSeed = "seed" in params && params["seed"] != JsonPrimitive(false),
        supportsMask = mask,
        maskTransport = maskTransport,
        outputFormats = formats.filter { it in setOf("png", "jpeg", "webp") },
        supportsStream = record.flagAt("supports_streaming"),
        supportsSize = id.startsWith("openai/gpt-image-") && "size" in params,
        provider = provider, family = slug,
        imagePricing = priceLines, imagePricingFingerprint = priceLines.imagePriceFingerprint(),
        qualities = listOf("low", "medium", "high", "xhigh", "max").filter { it in values("quality") },
        price = when {
            free -> "Free"
            pricing != null -> "From US$" + pricing.first.stripTrailingZeros().toPlainString() + "/" + pricing.second
            else -> "Usage-based"
        }
    )
}

internal fun geminiImageModel(id: String, uid: String): StudioModel? {
    val model = id.removePrefix("models/")
    if (!model.matches(Regex("gemini-(?:nano-banana-[0-9.]+|[0-9.]+-(?:flash(?:-lite)?|pro)-image)(?:-preview)?"))) return null
    val lite = "lite" in model || "2.5-flash" in model
    return StudioModel(
        StudioRoute.GEMINI, model, model, uid, studioActions(0, 1),
        maxReferences = if (lite) 1 else 4, ratios = studioRatios,
        resolutions = if (lite) listOf("1K") else listOf("1K", "2K", "4K"), price = "Usage-based"
    )
}

/** A name or missing price is not evidence of free generation. Require a zero-rated output and every listed charge to be zero. */
internal fun JsonObject.hasExplicitZeroImagePricing(): Boolean {
    val pricing = get("pricing") as? JsonArray ?: return false
    val lines = pricing.filterIsInstance<JsonObject>()
    return lines.size == pricing.size &&
        lines.any { it.textAt("billable") in setOf("output_image", "output_token") } &&
        lines.all { line ->
            line.textAt("billable")?.isNotBlank() == true &&
                line.textAt("unit") in setOf("image", "megapixel", "token") &&
                line.textAt("cost_usd")?.takeIf { it.length <= 32 }?.toBigDecimalOrNull()?.signum() == 0
        }
}
