package dev.chungjungsoo.gptmobile.studio

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

private const val LIGHT_CANVAS_API = "https://lightcanvasai.com/v1"
private const val MING = "ming-image-0.2-design"
private const val TURBO = "z-image-turbo"
private val canvasJob = Regex("[a-f0-9]{32}")

internal fun lightCanvasModels(): List<StudioModel> {
    fun model(id: String, label: String, remix: Boolean = false) = StudioModel(
        StudioRoute.FREE, id, "LightCanvas · $label", provider = "lightcanvas",
        operations = if (remix) listOf(StudioOperation.EDIT, StudioOperation.STYLE, StudioOperation.VARIATION) else listOf(StudioOperation.CREATE),
        minReferences = if (remix) 1 else 0,
        maxReferences = if (remix) 1 else 0,
        ratios = if (remix) listOf("1:1") else listOf("1:1", "16:9", "9:16", "4:3", "3:4"),
        price = "1 standard image"
    )
    return listOf(
        model(MING, "Ming"),
        model("ming-transparent", "Ming transparent PNG"),
        model(TURBO, "Z-Image Turbo"),
        model("z-image-remix", "Z-Image photo remix", true),
        model("z-image-remix-transparent", "Z-Image remix to transparent PNG", true)
    )
}

internal fun lightCanvasPayload(request: StudioRequest, inputs: StudioInputs) = buildJsonObject {
    require(request.prompt.length in 1..600) { "Use up to 600 characters including style for LightCanvas." }
    put("prompt", request.prompt)
    // Never let a quality preset change the billing tier or consume a prepaid balance.
    put("quality", "standard")
    if (inputs.images.isEmpty()) {
        put("mode", "text")
        put("model", if (request.model.id == TURBO) TURBO else MING)
        put("aspect", request.ratio.ifBlank { "1:1" })
        if (request.model.id == "ming-transparent") put("background", "transparent")
    } else {
        put("mode", "remix")
        put("image", inputs.images.single())
        put("strength", if (request.operation == StudioOperation.STYLE) "strong" else "medium")
    }
}

internal suspend fun lightCanvasRender(
    http: FreeHttp,
    request: StudioRequest,
    inputs: StudioInputs,
    remoteId: String?,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    val headers = mapOf("Authorization" to "Bearer ${http.key}")
    val id = remoteId ?: run {
        val body = lightCanvasPayload(request, inputs)
        val usage = http.call("$LIGHT_CANVAS_API/usage", headers = headers).vendorDocument()
        check((usage.intAt("remaining") ?: 0) > 0) { "LightCanvas has no confirmed free images remaining today." }
        progress(StudioProgress("Submitting a standard LightCanvas image"))
        http.call("$LIGHT_CANVAS_API/jobs", body.vendorBody(), headers).vendorDocument().textAt("id").orEmpty()
    }
    require(canvasJob.matches(id)) { "LightCanvas returned an invalid job ID." }
    progress(StudioProgress("Checking LightCanvas", remoteId = id))
    repeat(450) {
        delay(2000)
        val state = retryStudioRead { http.call("$LIGHT_CANVAS_API/jobs/$id", headers = headers).vendorDocument() }
        when (state.textAt("state")) {
            "queued", "running" -> {
                val ahead = state.intAt("jobs_ahead")?.takeIf { it >= 0 }
                val label = if (ahead == null) "Rendering with LightCanvas" else "LightCanvas · $ahead jobs ahead"
                progress(StudioProgress(label, etaSeconds = state.intAt("estimated_wait_seconds"), remoteId = id))
            }
            "done" -> {
                val url = "$LIGHT_CANVAS_API/results/$id"
                val image = if (request.model.id == "z-image-remix-transparent") {
                    http.call("$url/transparent", byteArrayOf().toRequestBody("application/octet-stream".toMediaType()), headers)
                } else {
                    retryStudioRead { http.call(url, headers = headers) }
                }
                return StudioOutput(image, StudioReceipt(request.model.label, "LightCanvas", costUsd = 0.0))
            }
            "failed" -> error("LightCanvas could not complete the image.")
            else -> error("Unknown LightCanvas job state.")
        }
    }
    throw IOException("LightCanvas timed out. Check the existing job before resubmitting.")
}
