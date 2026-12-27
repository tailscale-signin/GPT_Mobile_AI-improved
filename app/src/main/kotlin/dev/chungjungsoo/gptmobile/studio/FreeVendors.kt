package dev.chungjungsoo.gptmobile.studio

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

// LightCanvas allows one active job per account.
private val canvasGate = Mutex()

private val cutouts = mapOf(
    "photoroom" to "Photoroom sandbox · Watermarked",
    "cutoutlabs" to "Cutout Labs",
    "poof" to "Poof",
    "useknockout" to "useknockout",
    "fapihub" to "FAPIhub"
)

internal fun vendorModels(provider: String): List<StudioModel> = when (provider) {
    "lightcanvas" -> lightCanvasModels()
    "bigmodel", "nvidia", "modelscope" -> researchModels(provider)
    "imagekit" -> imageKitModels()
    "cloudinary" -> listOf(
        StudioModel(
            StudioRoute.FREE,
            "auto",
            "Cloudinary · Economy",
            provider = provider,
            operations = listOf(StudioOperation.CREATE, StudioOperation.EDIT, StudioOperation.STYLE, StudioOperation.VARIATION),
            maxReferences = 4,
            ratios = studioRatios,
            price = "Variable credits"
        )
    )
    "ximilar" -> listOf("precise", "fast").map { variant ->
        StudioModel(
            StudioRoute.FREE,
            "cutout-$variant",
            "Ximilar · ${variant.replaceFirstChar(Char::uppercase)}",
            provider = provider,
            operations = listOf(StudioOperation.REMOVE_BACKGROUND),
            minReferences = 1,
            maxReferences = 1,
            price = "Variable credits"
        )
    }
    in cutouts -> listOf(
        StudioModel(
            StudioRoute.FREE,
            "cutout",
            "${cutouts.getValue(provider)} · Transparent PNG",
            provider = provider,
            operations = listOf(StudioOperation.REMOVE_BACKGROUND),
            minReferences = 1,
            maxReferences = 1,
            price = "1 cutout"
        )
    )
    else -> emptyList()
}

internal suspend fun vendorRender(
    http: FreeHttp,
    request: StudioRequest,
    inputs: StudioInputs,
    remoteId: String?,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    val provider = request.model.provider
    val model = vendorModels(provider).single { it.id == request.model.id }
    request.copy(model = model).validateStudioOptions()
    require(request.model.route == StudioRoute.FREE)
    require(inputs.mask == null && request.mask == null)
    if (remoteId == null) {
        require(inputs.images.size == request.references.size)
    } else {
        require((provider == "lightcanvas" || provider == "modelscope") && inputs.images.isEmpty() && studioJobId.matches(remoteId))
    }
    val output = when (provider) {
        "lightcanvas" -> canvasGate.withLock { lightCanvasRender(http, request, inputs, remoteId, progress) }
        "bigmodel", "nvidia", "modelscope" -> researchRender(http, request, remoteId, progress)
        "ximilar" -> {
            progress(StudioProgress("Removing background with Ximilar"))
            ximilarRender(http, model, inputs.images.single())
        }
        "imagekit" -> imageKitRender(http, request, inputs, progress)
        "cloudinary" -> cloudinaryRender(http, request, inputs, progress)
        else -> {
            val label = cutouts.getValue(provider)
            progress(StudioProgress("Removing background with $label"))
            val png = cutout(http, provider, inputs.images.single())
            StudioOutput(png, StudioReceipt("Background removal", label))
        }
    }
    require(output.bytes.size in 1..STUDIO_OUTPUT_LIMIT && output.bytes.isStudioBitmap()) { "Unsupported or incomplete image response." }
    return listOf(output)
}

private suspend fun ximilarRender(http: FreeHttp, model: StudioModel, image: String): StudioOutput {
    val variant = model.id.removePrefix("cutout-")
    val url = "https://api.ximilar.com/removebg/$variant/removebg"
    val body = buildJsonObject {
        putJsonArray("records") { addJsonObject { put("_base64", image) } }
    }
    val response = http.call(url, body.vendorBody(), mapOf("Authorization" to "Token ${http.key}")).vendorDocument()
    val record = response.listAt("records").singleOrNull() ?: error("Ximilar returned no image.")
    check(record.objectAt("_status").intAt("code") == 200) { "Ximilar could not process this image." }
    val result = record.textAt("_output_url") ?: error("Ximilar returned no image link.")
    return StudioOutput(http.download(result), StudioReceipt(model.label, "Ximilar"))
}

private suspend fun cutout(http: FreeHttp, provider: String, image: String): ByteArray {
    val url = when (provider) {
        "photoroom" -> "https://image-api.photoroom.com/v2/edit"
        "cutoutlabs" -> "https://api.cutoutlabs.com/v1.0/removebg"
        "poof" -> "https://api.poof.bg/v1/remove"
        "useknockout" -> "https://useknockout--api.modal.run/remove"
        "fapihub" -> "https://fapihub.com/v2/rembg/"
        else -> error("Unknown cutout service.")
    }
    val header = when (provider) {
        "photoroom" -> "x-api-key" to ("sandbox_" + http.key.removePrefix("sandbox_"))
        "useknockout" -> "Authorization" to "Bearer ${http.key}"
        "fapihub" -> "ApiKey" to http.key
        else -> "X-Api-Key" to http.key
    }
    val field = when (provider) {
        "photoroom" -> "imageFile"
        "cutoutlabs" -> "image_file"
        "fapihub" -> "image"
        else -> "file"
    }
    val upload = vendorUpload(image, field)
    if (provider == "photoroom") upload.addFormDataPart("removeBackground", "true").addFormDataPart("export.format", "png")
    if (provider == "cutoutlabs") upload.addFormDataPart("format", "png").addFormDataPart("size", "auto")
    return http.call(url, upload.build(), mapOf(header))
}

internal fun vendorUpload(image: String, field: String = "file"): MultipartBody.Builder =
    MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart(field, "reference.png", studioB64(image).toRequestBody("image/png".toMediaType()))

internal fun JsonObject.vendorBody() = toString().toRequestBody("application/json".toMediaType())

internal fun ByteArray.vendorDocument(): JsonObject {
    require(size in 1..1_048_576) { "Unexpected image service response." }
    return studioDocument(decodeToString())
}

/** Best effort only. FreeHttp still checks authorization and privacy on every cleanup request. */
internal suspend fun cleanVendorUpload(clean: suspend () -> Unit): Boolean = withContext(NonCancellable) {
    try {
        withTimeoutOrNull(8_000) {
            clean()
            true
        } ?: false
    } catch (_: Exception) {
        false
    }
}
