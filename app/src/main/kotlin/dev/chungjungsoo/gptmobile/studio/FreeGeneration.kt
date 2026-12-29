package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

internal suspend fun renderFree(
    context: Context,
    request: StudioRequest,
    inputs: StudioInputs,
    remoteId: String?,
    authorize: suspend () -> Unit,
    beforePost: () -> Unit,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    PrivacyModeStore.requireUnprotectedTransport()
    val model = request.model
    val source = freeSource(model.provider)
    require(!source.onPc && model.profileUid.isEmpty())
    check(FreeProfiles.models(context, StudioPreferences.read(context)).contains(model)) { "Refresh models and reselect your image profile." }
    val credentials = FreeProfiles.credential(context, source.id, model.authority)
    val http = FreeTransport(source, credentials) {
        authorize()
        if (remoteId == null) beforePost()
    }
    authorize()
    if (remoteId == null) {
        require(request.references.size == inputs.images.size)
        require(request.prompt.length <= source.promptLimit) { "Use up to ${source.promptLimit} characters including style for ${source.title}." }
        if (model.hostedCutout) require(pixelbinAsset.matches(request.prompt)) { "Enter a hosted image path only." }
        if (source.id == "imagekit") imageKitPath(request, "nexus-00000000-0000-0000-0000-000000000000.png")
        if (source.id == "placeholdr" || source.id == "pollinations") require(request.prompt !in setOf(".", ".."))
        progress(StudioProgress("Reserving ${source.title} allowance"))
        FreeProfiles.usage(context, source, freeUnits(request))
    }
    if (vendorModels(source.id).isNotEmpty()) return vendorRender(http, request, inputs, remoteId, progress)
    if (source.id == "space") return listOf(spaceImage(http, request, remoteId, progress))
    if (source.id == "sikasio") return listOf(sikasio(http, request, remoteId, progress))
    require(remoteId == null)
    return List(request.count) { i ->
        progress(StudioProgress("${source.title} · ${i + 1} of ${request.count}"))
        val candidate = request.copy(count = 1, seed = request.seed?.let { (it + i) and 0x7fffffffL })
        generateOne(http, candidate, inputs)
    }
}

internal suspend fun generateOne(http: FreeHttp, request: StudioRequest, inputs: StudioInputs): StudioOutput {
    request.validateStudioOptions()
    val source = freeSource(request.model.provider)
    val id = request.model.id
    val (width, height) = request.dimensions()
    val auth = if (source.keyless) emptyMap() else mapOf("Authorization" to "Bearer ${http.key}")
    val path = "https://${source.host}"
    val data = when (source.id) {
        "erasebg" -> {
            require(pixelbinZone.matches(http.account) && pixelbinAsset.matches(request.prompt))
            require(inputs.images.isEmpty() && request.style.isBlank())
            http.call("$path/v2/${http.account}/erase.bg()/${request.prompt}")
        }
        "pollinations", "placeholdr" -> {
            val base = if (source.id == "pollinations") "$path/prompt" else "$path/${width}x$height"
            require(request.prompt !in setOf(".", ".."))
            val url = base.toHttpUrl().newBuilder().addPathSegment(request.prompt)
            if (source.id == "pollinations") url.addQueryParameter("width", "$width").addQueryParameter("height", "$height")
            http.call(url.build().toString())
        }
        "cloudflare" -> {
            val url = "$path/client/v4/accounts/${http.account}/ai/run/@cf/black-forest-labs/$id"
            val body = if (id == "flux-1-schnell") {
                buildJsonObject {
                    put("prompt", request.prompt)
                    put("steps", 4)
                }.vendorBody()
            } else {
                val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("prompt", request.prompt).addFormDataPart("width", "$width").addFormDataPart("height", "$height")
                request.seed?.let { form.addFormDataPart("seed", "$it") }
                request.guidance?.let { form.addFormDataPart("guidance", "$it") }
                inputs.images.forEachIndexed { i, image ->
                    form.addFormDataPart("input_image_$i", "reference-$i.png", studioB64(image).toRequestBody("image/png".toMediaType()))
                }
                form.build()
            }
            val response = http.call(url, body, auth)
            if (response.isStudioBitmap()) {
                response
            } else {
                val result = studioDocument(response.decodeToString())
                require(result.textAt("success") != "false") { "Cloudflare could not generate the image." }
                http.readImage(result.objectAt("result").takeIf { it.isNotEmpty() } ?: result)
            }
        }
        else -> {
            val endpoint = when (source.id) {
                "imageapi" -> "/api/v1/generate"
                "imagerouter" -> "/v1/openai/images/generations"
                "grex" -> "/api/v1/images/generations"
                "vercel", "clipcloud", "anoman", "clod" -> "/v1/images/generations"
                else -> error("Unsupported image provider.")
            }
            val body = buildJsonObject {
                put("prompt", request.prompt)
                if (source.id == "imageapi") {
                    put("model", id)
                    put("width", width)
                    put("height", height)
                } else {
                    put("model", id)
                    if (source.id !in setOf("anoman", "clipcloud", "vercel") || id == "bfl/flux-2-klein-4b") put("size", "${width}x$height")
                    when (source.id) {
                        "imagerouter" -> put("response_format", "b64_ephemeral")
                        "clod" -> Unit
                        else -> put("response_format", "b64_json")
                    }
                    if (source.id == "anoman") put("enhance", request.quality >= StudioQuality.FAST)
                    if (source.id == "grex" && inputs.images.isNotEmpty()) put("image_b64", inputs.images.single())
                }
            }
            val root = studioDocument(http.call(path + endpoint, body.vendorBody(), auth).decodeToString())
            require(root.textAt("success") != "false") { "The provider declined this image." }
            http.readImage(root.listAt("data").firstOrNull() ?: root.objectAt("data").takeIf { it.isNotEmpty() } ?: root)
        }
    }
    return checkedFreeImage(data, request)
}

private suspend fun FreeHttp.readImage(record: JsonObject): ByteArray {
    val content = record.textAt("b64_json") ?: record.textAt("image") ?: record.textAt("url")
        ?: error("No image was returned by this model.")
    return if (content.startsWith("https://")) download(content) else studioB64(content.substringAfter("base64,"))
}

internal fun ByteArray.isStudioBitmap() = size >= 12 &&
    (
        take(3) == listOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) ||
            take(4) == listOf(0x89.toByte(), 80.toByte(), 78.toByte(), 71.toByte()) ||
            decodeToString(0, 4) == "RIFF" &&
            decodeToString(8, 12) == "WEBP"
        )

internal fun checkedFreeImage(data: ByteArray, request: StudioRequest): StudioOutput {
    require(data.size in 1..STUDIO_OUTPUT_LIMIT && data.isStudioBitmap()) { "Unsupported or incomplete image response." }
    return StudioOutput(data, StudioReceipt(request.model.id, freeSource(request.model.provider).title, seed = request.seed))
}

internal suspend fun sikasio(
    http: FreeHttp,
    request: StudioRequest,
    remoteId: String?,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    val headers = mapOf("X-API-Key" to http.key)
    val base = "https://img-gen-api.sikasio.com/v1"
    val id = remoteId ?: http.call(
        "$base/generate",
        buildJsonObject {
            put("prompt", request.prompt)
            put("model", request.model.id)
            put("count", 1)
        }.vendorBody(),
        headers
    ).vendorDocument().textAt("id")
    require(id != null && studioJobId.matches(id))
    progress(StudioProgress("Queued on Sikasio", remoteId = id))
    repeat(120) {
        delay(3000)
        val state = http.call("$base/jobs/$id", headers = headers).vendorDocument()
        when (state.textAt("status")) {
            "done" -> return checkedFreeImage(http.readImage(state.listAt("images").single()), request)
            "queued", "running" -> progress(StudioProgress("Rendering on Sikasio", remoteId = id))
            else -> error("Sikasio could not finish this image.")
        }
    }
    throw java.io.IOException("Sikasio is still rendering.")
}
