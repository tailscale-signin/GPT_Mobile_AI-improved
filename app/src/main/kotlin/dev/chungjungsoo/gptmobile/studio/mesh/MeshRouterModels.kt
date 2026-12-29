package dev.chungjungsoo.gptmobile.studio.mesh

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val routerMeshId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}/[A-Za-z0-9][A-Za-z0-9._:-]{0,126}")
private val routerBasePrice = Regex("[0-9]{1,6}([.][0-9]{1,8})?")

internal fun validRouterMeshModelId(id: String): Boolean = routerMeshId.matches(id)

/** Every offer belongs to one authenticated profile. Ambiguous IDs cannot be approved. */
internal fun discoverRouterMeshes(doc: JsonObject, uid: String, authority: String, name: String): List<MeshEngine> {
    val offers = doc.arr("data").filterIsInstance<JsonObject>()
        .groupBy { it.str("id") }
        .mapNotNull { (id, rows) ->
            if (!validRouterMeshModelId(id)) return@mapNotNull null
            rows.singleOrNull()?.routerOffer(id, uid, authority, name)
        }
    check(offers.isNotEmpty()) { "3D · No compatible GLB models with pricing on this OpenRouter profile. Check model access or select another connection." }
    return offers
}

private fun JsonObject.routerOffer(id: String, uid: String, authority: String, name: String): MeshEngine? {
    if ("supported_parameters" in this && this["supported_parameters"] !is JsonObject) return null
    val params = obj("supported_parameters")
    val formats = arr("output_modalities").filterIsInstance<JsonObject>()
        .filter { it.str("type") == "3d" }.map { it.str("format") }.toSet()
    if ("output_modalities" in this && "glb" !in formats) return null
    val explicit = "output_format" in params
    if (explicit) {
        if (JsonPrimitive("glb") !in params.obj("output_format").arr("values")) return null
    } else if (formats != setOf("glb")) {
        // Omitting the selector is safe only when the provider cannot choose another format.
        return null
    }

    val faces = params.obj("face_count")
    val adjustable = "face_count" in params
    // An unconstrained Hunyuan job can default to two million faces, beyond the phone viewer.
    if (!adjustable && id == HY_MODEL) return null
    val lower = if (adjustable) faces.str("min").toIntOrNull() else 3000
    val upper = if (adjustable) faces.str("max").toIntOrNull() else 200000
    if (lower == null || lower < 1 || upper == null) return null
    val minFaces = maxOf(lower, if (id == HY_MODEL) 3000 else 100)
    val maxFaces = minOf(upper, 200000)
    if (minFaces > maxFaces) return null
    if (adjustable && faces.str("type") !in setOf("", "range", "integer")) return null

    val inputs = arr("input_modalities").filterIsInstance<JsonObject>()
    // Legacy Hunyuan catalogs omitted input_modalities. Never guess inputs for new models.
    val legacy = id == HY_MODEL && "input_modalities" !in this
    val text = legacy || inputs.any { it.str("type") == "text" }
    val image = inputs.singleOrNull { it.str("type") == "image" }
    val promptLimit = if ("max_prompt_characters" in this) str("max_prompt_characters").toIntOrNull() ?: 0 else 1024
    val pricing = obj("pricing")
    fun price(key: String) = pricing.str(key).takeIf(routerBasePrice::matches).orEmpty()
    val textPrice = if (text && promptLimit > 0) price("request") else ""
    val imagePrice = when {
        !legacy && image == null -> ""
        !text && ("image_request" !in pricing || pricing["image_request"] == JsonNull) -> price("request")
        else -> price("image_request")
    }

    val label = str("name").filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(80)
    val offer = MeshEngine(
        uid = uid,
        authority = authority,
        name = name,
        cloud = true,
        operations = listOf("generate"),
        textPrice = textPrice,
        pbr = params.booleanOption("enable_pbr"),
        minFaces = minFaces,
        maxFaces = maxFaces,
        modelId = id,
        modelName = label.ifEmpty { if (id == HY_MODEL) "HY 3D 3.6" else id },
        supportsFaces = adjustable,
        explicitGlb = explicit,
        promptLimit = promptLimit.coerceIn(1, 1024)
    )
    if (imagePrice.isNotEmpty()) {
        offer.withPngInput(image, imagePrice, params.booleanOption("images"))?.let { return it }
    }
    return offer.takeIf { textPrice.isNotEmpty() }
}

private fun JsonObject.booleanOption(key: String): Boolean {
    val descriptor = this[key] as? JsonObject ?: return false
    return descriptor.isEmpty() || descriptor.str("type") == "boolean"
}

/** Studio always stages PNGs, with a longest side of at most 1024 pixels. */
private fun MeshEngine.withPngInput(image: JsonObject?, price: String, views: Boolean): MeshEngine? {
    if (image != null && "supported_inputs" in image && image["supported_inputs"] !is JsonObject) return null
    val inputs = image?.obj("supported_inputs") ?: JsonObject(emptyMap())
    if ("formats" in inputs && JsonPrimitive("image/png") !in inputs.obj("formats").arr("values")) return null
    fun bound(field: String, key: String, fallback: Int): Int? {
        if (field !in inputs) return fallback
        return inputs.obj(field).str(key).toIntOrNull()?.takeIf { it > 0 }
    }
    val min = maxOf(minImageSide, bound("side_length", "min", minImageSide) ?: return null)
    val max = minOf(maxImageSide, bound("side_length", "max", maxImageSide) ?: return null)
    if (min > minOf(1024, max)) return null
    val bytes = bound("max_content_size_bytes", "value", maxImageBytes) ?: return null
    val total = bound("max_total_content_size_bytes", "value", maxTotalImageBytes) ?: return null
    return copy(
        imagePrice = price,
        multi = views,
        maxImageBytes = minOf(bytes, maxImageBytes, total),
        maxTotalImageBytes = minOf(total, maxTotalImageBytes),
        minImageSide = min,
        maxImageSide = max
    )
}

/** Record the confirmed charge before following the short-lived artifact redirect. */
internal fun MeshRecord.routerReceipt(offer: MeshEngine, doc: JsonObject): String {
    val label = "OpenRouter · ${offer.modelName}"
    fun charge(value: String) = value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    val previous = receipt.substringAfter("$label · USD ", "").substringBefore(" · ")
    val cost = charge(doc.obj("usage").str("cost")) ?: charge(previous)
    return if (cost == null) label else "$label · USD $cost"
}
