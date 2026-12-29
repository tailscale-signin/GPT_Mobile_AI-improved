package dev.chungjungsoo.gptmobile.studio

import java.util.UUID
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Credentials
import okhttp3.FormBody

internal fun cloudinaryPayload(request: StudioRequest, assetIds: List<String>) = buildJsonObject {
    require(assetIds.size <= 4 && assetIds.size == request.references.size)
    put("prompt", request.prompt)
    put("format", "png")
    putJsonObject("target") { put("target_type", "temporary") }
    putJsonObject("model") {
        put("mode", "auto")
        put("preference", if (request.quality <= StudioQuality.FAST) "economy_fast" else "economy")
    }
    if (request.ratio.isNotBlank()) putJsonObject("image_size") { put("aspect_ratio", request.ratio) }
    if (assetIds.isNotEmpty()) {
        putJsonArray("reference_images") {
            assetIds.forEach { id ->
                addJsonObject {
                    put("source_type", "managed_asset")
                    put("asset_id", id)
                }
            }
        }
    }
}

internal suspend fun cloudinaryRender(
    http: FreeHttp,
    request: StudioRequest,
    inputs: StudioInputs,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    val account = http.account
    val parts = http.key.split(':')
    require(Regex("[a-zA-Z0-9_-]{1,100}").matches(account) && parts.size == 2 && parts.none { it.isBlank() }) {
        "Enter your Cloudinary cloud name and API key:secret."
    }
    val headers = mapOf("Authorization" to Credentials.basic(parts[0], parts[1]))
    val media = "https://api.cloudinary.com/v1_1/$account/image"
    val operation = if (inputs.images.isEmpty()) "text_to_image" else "image_to_image"
    val uploads = mutableListOf<String>()
    var cleaned = true
    val output = try {
        val references = inputs.images.mapIndexed { index, image ->
            progress(StudioProgress("Preparing Cloudinary reference ${index + 1}"))
            val name = "nexus-${UUID.randomUUID()}"
            val body = vendorUpload(image)
                .addFormDataPart("type", "authenticated")
                .addFormDataPart("public_id", name)
                .addFormDataPart("overwrite", "false")
                .build()
            val ref = http.call("$media/upload", body, headers).vendorDocument()
            require(ref.textAt("public_id") == name && !ref.flagAt("existing")) { "Check the Cloudinary reference upload." }
            uploads += name
            require(ref.textAt("type") == "authenticated") { "Cloudinary could not secure the reference photo." }
            requireNotNull(ref.textAt("asset_id")?.takeIf(studioJobId::matches))
        }
        progress(StudioProgress("Generating a temporary Cloudinary image"))
        val body = cloudinaryPayload(request, references).vendorBody()
        val response = http.call("https://api.cloudinary.com/v2/generate/$account/$operation", body, headers).vendorDocument()
        val asset = response.objectAt("data").listAt("assets").singleOrNull() ?: error("Cloudinary returned no image.")
        val url = asset.textAt("secure_url") ?: error("Cloudinary returned no image link.")
        val model = asset.objectAt("model").textAt("id")?.takeIf { it.matches(Regex("[a-zA-Z0-9._-]{1,100}")) }
        StudioOutput(http.download(url), StudioReceipt(model ?: request.model.label, "Cloudinary"))
    } finally {
        // Delete only this operation's fresh, authenticated uploads. Never delete the user's existing assets.
        for (name in uploads) {
            val removed = cleanVendorUpload {
                val fields = FormBody.Builder().add("type", "authenticated").add("public_id", name).add("invalidate", "true").build()
                val result = http.call("$media/destroy", fields, headers).vendorDocument()
                check(result.textAt("result") in setOf("ok", "not found"))
            }
            if (!removed) cleaned = false
        }
    }
    return if (cleaned) output else output.copy(receipt = output.receipt.copy(provider = "Cloudinary · Check source cleanup"))
}
