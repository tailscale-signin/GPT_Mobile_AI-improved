package dev.chungjungsoo.gptmobile.studio

import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.delay
import okhttp3.Credentials
import okio.ByteString.Companion.toByteString

internal fun imageKitModels(): List<StudioModel> {
    fun model(id: String, name: String, units: Int, vararg actions: StudioOperation): StudioModel {
        val refs = if (id == "generate") 0 else 1
        return StudioModel(
            StudioRoute.FREE, id, "ImageKit · $name", provider = "imagekit", operations = actions.toList(),
            minReferences = refs, maxReferences = refs, price = "$units extension units",
            ratios = if (id == "fill") studioRatios else emptyList(),
            resolutions = if (id == "fill") listOf("1K", "1.5K") else emptyList()
        )
    }
    return listOf(
        model("generate", "Generate", 65, StudioOperation.CREATE),
        model("edit", "Prompt edit", 50, StudioOperation.EDIT, StudioOperation.STYLE),
        model("variation", "Variation", 25, StudioOperation.VARIATION),
        model("fill", "Generative fill", 90, StudioOperation.EXPAND),
        model("cutout", "Transparent PNG", 10, StudioOperation.REMOVE_BACKGROUND),
        model("retouch", "Retouch", 5, StudioOperation.ENHANCE),
        model("upscale", "Upscale", 5, StudioOperation.UPSCALE)
    )
}

private fun encodedPrompt(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun imageKitPath(request: StudioRequest, name: String): String {
    require(Regex("[a-zA-Z0-9_-]+[.]png").matches(name))
    val prompt = request.prompt
    fun prompt64() = encodedPrompt(Base64.getEncoder().encodeToString(prompt.toByteArray()))
    val path = when (request.model.id) {
        "generate" -> "ik-genimg-prompt-${encodedPrompt(prompt)}/$name"
        "edit" -> "tr:e-edit-prompte-${prompt64()}/$name"
        "variation" -> "tr:e-genvar/$name"
        "cutout" -> "tr:e-bgremove:f-png/$name"
        "retouch" -> "tr:e-retouch/$name"
        "upscale" -> "tr:e-upscale/$name"
        "fill" -> {
            val (width, height) = request.dimensions()
            "tr:bg-genfill-prompte-${prompt64()},w-$width,h-$height,cm-pad_resize/$name"
        }
        else -> error("Unknown ImageKit operation.")
    }
    require(path.length < 7000) { "Use a shorter ImageKit prompt." }
    return path
}

/** ImageKit signs the encoded path relative to the URL endpoint followed by the expiry. */
internal fun signedImageKitUrl(account: String, key: String, path: String, until: Long): String {
    require(Regex("[a-zA-Z0-9_-]{1,100}").matches(account) && key.isNotBlank()) { "Check the ImageKit ID and private key." }
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(key.toByteArray(), "HmacSHA1"))
    val signature = mac.doFinal((path + until).toByteArray()).toByteString().hex()
    return "https://ik.imagekit.io/$account/$path?ik-t=$until&ik-s=$signature"
}

private suspend fun imageKitResult(http: FreeHttp, url: String): ByteArray {
    // A pending transformation can be a 200 HTML document. Poll only the same signed URL.
    repeat(40) {
        val response = http.call(url)
        val prefix = response.decodeToString(0, minOf(512, response.size)).trimStart()
        if (!prefix.startsWith("<")) return response
        require(prefix.startsWith("<!doctype html", true) || prefix.startsWith("<html", true)) {
            "ImageKit returned an unexpected response."
        }
        delay(2500)
    }
    error("ImageKit is still processing the image. Check your account before trying again.")
}

internal suspend fun imageKitRender(
    http: FreeHttp,
    request: StudioRequest,
    inputs: StudioInputs,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    // A new filename is essential. ImageKit caches generated results by output path.
    val name = "nexus-${UUID.randomUUID()}.png"
    val url = signedImageKitUrl(http.account, http.key, imageKitPath(request, name), System.currentTimeMillis() / 1000 + 600)
    val auth = mapOf("Authorization" to Credentials.basic(http.key, ""))
    var upload: String? = null
    var cleaned = true
    val image = try {
        if (inputs.images.isNotEmpty()) {
            progress(StudioProgress("Preparing a private ImageKit source"))
            val body = vendorUpload(inputs.images.single())
                .addFormDataPart("fileName", name)
                .addFormDataPart("useUniqueFileName", "false")
                .addFormDataPart("overwriteFile", "false")
                .addFormDataPart("isPrivateFile", "true")
                .build()
            val asset = http.call("https://upload.imagekit.io/api/v1/files/upload", body, auth).vendorDocument()
            val id = asset.textAt("fileId").orEmpty()
            require(asset.textAt("filePath") == "/$name" && studioJobId.matches(id)) { "Verify the uploaded source in ImageKit." }
            upload = id
        }
        progress(StudioProgress("Processing with ImageKit"))
        imageKitResult(http, url)
    } finally {
        upload?.let { id ->
            cleaned = cleanVendorUpload { http.delete("https://api.imagekit.io/v1/files/$id", auth) }
        }
    }
    val provider = if (cleaned) "ImageKit" else "ImageKit · Check source cleanup"
    return StudioOutput(image, StudioReceipt(request.model.label, provider))
}
