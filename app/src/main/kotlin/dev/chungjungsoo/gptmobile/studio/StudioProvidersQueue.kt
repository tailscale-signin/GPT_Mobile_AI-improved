package dev.chungjungsoo.gptmobile.studio

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal const val STUDIO_GATEWAY = "/gateway/images"
internal const val STUDIO_HORDE = "/generate"

internal data class StudioInputs(val images: List<String> = emptyList(), val mask: String? = null)

/** Bind the switch to the same owner, request ID and selected model as the render. */
internal fun JsonObject.withGatewayModelSwitch(capabilities: JsonObject): JsonObject {
    if (capabilities["supportsIdleModelSwitch"] != JsonPrimitive(true)) return this
    return JsonObject(this + ("unloadIdle" to JsonPrimitive(true)))
}

internal fun StudioRequest.editStrength(): Float = when (operation) {
    StudioOperation.RESTORE, StudioOperation.ENHANCE -> 0.25f
    StudioOperation.EXPAND, StudioOperation.INPAINT -> 0.95f
    StudioOperation.VARIATION -> 0.5f
    else -> 0.65f
}

internal fun gatewayImagePayload(request: StudioRequest, jobId: String, inputs: StudioInputs) = buildJsonObject {
    require(studioJobId.matches(jobId) && jobId.length <= 100)
    require(request.prompt.length <= 4000) { "Shorten the image description for Windows Gateway." }
    request.validateStudioOptions()
    require(inputs.mask == null || request.model.supportsMask && inputs.images.isNotEmpty()) {
        "Choose a model with native mask support."
    }
    require(request.mask == null || inputs.mask != null) { "The area selection could not be prepared. Select the area again." }
    val (width, height) = request.dimensions()
    put("id", jobId)
    put("model", request.model.id)
    put("prompt", request.prompt)
    put("count", request.count)
    put("width", width)
    put("height", height)
    if (request.lora.isNotEmpty()) put("lora", request.lora)
    if (request.controlNet.isNotEmpty()) put("controlNet", request.controlNet)
    if (request.negative.isNotEmpty() && request.model.supportsNegative) put("negative", request.negative)
    request.steps?.let { put("steps", it) }
    request.guidance?.let { put("guidance", it) }
    request.seed?.let {
        require(it <= Int.MAX_VALUE) { "Choose a seed between 0 and 2147483647." }
        put("seed", it)
    }
    if (inputs.images.isNotEmpty()) {
        put("references", JsonArray(inputs.images.map(::JsonPrimitive)))
        put("strength", request.editStrength())
        if (request.model.supportsMask && inputs.mask != null) put("mask", inputs.mask)
    }
}

internal fun hordeImagePayload(request: StudioRequest) = buildJsonObject {
    val account = request.model.provider == "horde"
    require(request.references.isEmpty() && request.count in 1..(if (account) 4 else 1))
    if (account && request.model.id != "horde-account") {
        require(validHordeName(request.model.id))
        put("models", JsonArray(listOf(JsonPrimitive(request.model.id))))
    }
    require(request.prompt.length <= 1000) { "AI Horde accepts image descriptions up to 1,000 characters." }
    put("prompt", request.prompt)
    put("r2", true)
    put("nsfw", false)
    put("censor_nsfw", true)
    putJsonObject("params") {
        val (width, height) = if (account) request.dimensions() else 512 to 512
        put("width", width)
        put("height", height)
        put("steps", listOf(8, 14, 20, 25, 30, 40)[request.quality.ordinal])
        put("n", request.count)
        request.seed?.let { put("seed", it.toString()) }
    }
}

/** Retry reads only. Never create a second billable job to recover a disconnected phone. */
internal suspend fun <T> retryStudioRead(operation: suspend () -> T): T {
    for (attempt in 0..3) {
        try {
            return operation()
        } catch (error: StudioHttpFailure) {
            if (error.code !in setOf(502, 503, 504) || attempt == 3) throw error
        } catch (error: IOException) {
            if (attempt == 3) throw error
        }
        delay(1000L shl attempt)
    }
    error("Image service unreachable.")
}

internal suspend fun StudioTransport.renderGateway(
    request: StudioRequest,
    jobId: String,
    resume: String?,
    inputs: StudioInputs,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    require(studioJobId.matches(jobId) && (resume == null || resume == jobId))
    val path = "$STUDIO_GATEWAY/jobs/$jobId"
    if (resume == null) {
        val capabilities = json("$STUDIO_GATEWAY/models")
        val models = gatewayImageModels(capabilities, request.model.profileUid)
        val current = models.singleOrNull { it.id == request.model.id }
        check(current != null && current.unavailableReason.isBlank()) {
            "The selected image model is unavailable. Check its setup on the PC and refresh."
        }
        val checked = request.copy(model = current)
        StudioPolicy.validate(checked, privateMode = false, prepared = true)
        val body = gatewayImagePayload(checked, jobId, inputs).withGatewayModelSwitch(capabilities)
        progress(StudioProgress("Submitting to Gateway", remoteId = jobId))
        val response = try {
            json("$STUDIO_GATEWAY/jobs", body)
        } catch (_: IOException) {
            // The POST may already have committed. Look up the same owner-bound ID.
            retryStudioRead { json(path) }
        }
        check(response.textAt("id") == jobId)
    }
    var lastPreview = 0
    for (attempt in 0 until 1200) {
        val state = retryStudioRead { json(path) }
        check(state.textAt("id") == jobId && state.textAt("model") == request.model.id) {
            "Gateway did not confirm the selected model and image job."
        }
        val status = state.textAt("status")
        when (status) {
            "completed" -> {
                val count = requireNotNull(state.intAt("count"))
                require(count in 1..request.count)
                val receipt = StudioReceipt(
                    request.model.id,
                    if (request.model.family in setOf("flux2", "checkpoint")) "Windows Gateway · ComfyUI" else "Windows Gateway · ${request.model.label}",
                    state.textAt("device").orEmpty().take(100),
                    memoryMiB = state.longAt("vramUsedMiB")?.takeIf { it >= 0 },
                    durationMs = state.longAt("durationMs")?.takeIf { it >= 0 },
                    costUsd = 0.0,
                    seed = state.longAt("seed")
                )
                return List(count) { index ->
                    progress(StudioProgress("Downloading image ${index + 1} of $count", remoteId = jobId))
                    val bytes = retryStudioRead { exchange("$path/results/$index") { it.studioBytes(STUDIO_OUTPUT_LIMIT) } }
                    StudioOutput(bytes, receipt)
                }
            }
            "failed" -> error(gatewayImageMessage(state.textAt("message")) ?: "Gateway rendering failed. Check ComfyUI and available GPU memory on the PC.")
            "cancelled" -> error("Rendering cancelled on the Gateway.")
            "queued", "running" -> {
                val percent = state.intAt("progress")?.takeIf { it in 0..100 }
                val version = state.intAt("previewVersion") ?: 0
                val preview = if (status == "running" && version > lastPreview) {
                    try {
                        exchange("$path/preview") { it.studioBytes(2 * 1024 * 1024) }.takeIf { it.isNotEmpty() }?.also { lastPreview = version }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: StudioImageDownloadLimit) {
                        lastPreview = version
                        null
                    } catch (_: IOException) {
                        null
                    } catch (_: StudioHttpFailure) {
                        null
                    }
                } else {
                    null
                }
                progress(
                    StudioProgress(
                        gatewayImageMessage(state.textAt("message")) ?: if (status == "queued") "Queued on Gateway" else "Rendering on Gateway",
                        percent,
                        state.intAt("etaSeconds")?.takeIf { it >= 0 },
                        jobId,
                        preview
                    )
                )
            }
            else -> error("Gateway returned an unrecognized image status.")
        }
        delay(1500)
    }
    throw IOException("Gateway still rendering. Reconnect to check the original job.")
}

internal suspend fun StudioTransport.renderHorde(
    request: StudioRequest,
    resume: String?,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    if (resume == null) progress(StudioProgress("Submitting to AI Horde"))
    val id = resume ?: requireNotNull(json("$STUDIO_HORDE/async", hordeImagePayload(request)).textAt("id"))
    require(studioJobId.matches(id))
    progress(StudioProgress("Queued on AI Horde", remoteId = id))
    for (attempt in 0 until 240) {
        val state = retryStudioRead { json("$STUDIO_HORDE/check/$id") }
        check(!state.flagAt("faulted")) { "AI Horde could not complete this image." }
        if (state.flagAt("done")) {
            val result = retryStudioRead { json("$STUDIO_HORDE/status/$id") }
            val generations = result.listAt("generations")
            check(generations.size == request.count) { "AI Horde did not complete all requested images." }
            return generations.map { output ->
                check(!output.flagAt("censored") && output.textAt("state") !in setOf("censored", "faulted")) { "AI Horde declined this request." }
                val url = requireNotNull(output.textAt("img"))
                val receipt = StudioReceipt(
                    output.textAt("model")?.take(160) ?: "Not reported",
                    "AI Horde",
                    costUsd = 0.0,
                    seed = output.longAt("seed")
                )
                StudioOutput(download(url), receipt)
            }
        }
        val position = state.intAt("queue_position")
        val label = if ((state.intAt("processing") ?: 0) > 0) "Generating on AI Horde" else "AI Horde queue" + (position?.let { " · $it" } ?: "")
        progress(StudioProgress(label, etaSeconds = state.intAt("wait_time")?.takeIf { it >= 0 }, remoteId = id))
        delay(6000)
    }
    throw IOException("AI Horde still rendering. Reconnect to check the original job.")
}
