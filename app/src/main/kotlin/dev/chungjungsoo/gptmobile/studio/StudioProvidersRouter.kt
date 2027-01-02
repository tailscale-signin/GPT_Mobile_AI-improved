package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.data.network.boundedResponseText
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal class StudioRouterPolicy(val routing: OpenRouterProviderRouting, settings: OpenRouterSettings?) {
    val noRemoteResponseStorage = settings?.noRemoteResponseStorage == true
    val noStorage = noRemoteResponseStorage || routing.zdr == true || routing.dataCollection == "deny"

    init {
        require(routing.maxPrice == null && routing.quantizations.isNullOrEmpty() && routing.enforceDistillableText != true) {
            "The Images API cannot enforce this profile’s price, quantization or distillation constraints. Use a compatible image profile."
        }
    }

    fun eligible(endpoint: JsonObject): Boolean {
        val slug = endpoint.textAt("provider_slug").orEmpty()
        val tag = endpoint.textAt("provider_tag").orEmpty()
        fun matches(rule: String) = slug == rule || tag == rule || tag.startsWith("$rule/")
        return (routing.only.isNullOrEmpty() || routing.only.orEmpty().any(::matches)) &&
            routing.ignore.orEmpty().none(::matches) &&
            (routing.allowFallbacks != false || routing.order.isNullOrEmpty() || matches(routing.order.orEmpty().first()))
    }

    fun parameters(model: StudioModel, quality: StudioQuality, mask: String?) = buildJsonObject {
        fun field(name: String, list: List<String>?) {
            if (!list.isNullOrEmpty()) put(name, JsonArray(list.map(::JsonPrimitive)))
        }
        field("ignore", routing.ignore)
        if (model.provider.isNotBlank()) {
            field("only", listOf(model.provider))
            put("allow_fallbacks", false)
        } else {
            field("only", routing.only)
            field("order", routing.order)
            routing.allowFallbacks?.let { put("allow_fallbacks", it) }
            val automatic = when (quality) {
                StudioQuality.INSTANT -> "latency"
                else -> null
            }
            (routing.sort ?: automatic?.takeIf { routing.order.isNullOrEmpty() })?.let { put("sort", it) }
        }
        if (noStorage) put("zdr", true)
        if (routing.dataCollection == "deny") put("data_collection", "deny")
        if (mask != null && model.supportsMask && model.maskTransport == "provider") {
            putJsonObject("options") {
                putJsonObject(model.family) { put("mask", "data:image/png;base64,$mask") }
            }
        }
    }
}

private fun routerDetails(pathId: String): String {
    require(routerModelId.matches(pathId))
    return "/images/models/$pathId/endpoints"
}

/** Pricing belongs to the individual serving endpoint. No token-price assumption is made for images. */
internal suspend fun StudioTransport.routerModels(
    uid: String,
    preferred: String,
    policy: StudioRouterPolicy,
    onPartial: (dedicatedFailed: Boolean, generalFailed: Boolean) -> Unit = { _, _ -> }
): List<StudioModel> {
    val (dedicatedResult, generalResult) = coroutineScope {
        suspend fun catalog(path: String): Result<List<JsonObject>> = try {
            Result.success(json(path, limit = 5_000_000).listAt("data"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        val dedicated = async { catalog("/images/models") }
        val general = async { catalog("/models?output_modalities=image") }
        dedicated.await() to general.await()
    }
    if (dedicatedResult.isFailure && generalResult.isFailure) {
        throw checkNotNull(dedicatedResult.exceptionOrNull())
    }
    if (dedicatedResult.isFailure || generalResult.isFailure) {
        onPartial(dedicatedResult.isFailure, generalResult.isFailure)
    }
    val entries = dedicatedResult.getOrDefault(emptyList())
        .mapNotNull { entry -> routerImageModel(entry, uid)?.let { it to entry } }
        .distinctBy { it.first.id }
        .sortedBy {
            if (it.first.id == preferred) {
                0
            } else if (it.first.id.endsWith(":free")) {
                1
            } else {
                2
            }
        }
    // Avoid dozens of endpoint requests on opening the picker. Verify other models on demand.
    val detailed = coroutineScope {
        entries.take(4).map { (model, summary) ->
            async {
                try {
                    withTimeoutOrNull(4000L) {
                        val endpoints = json(routerDetails(model.id)).listAt("endpoints")
                        model.id to endpoints.filter(policy::eligible).mapNotNull { routerImageModel(summary, uid, it) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }
    val dedicated = entries.flatMap { (model, _) ->
        val endpoints = detailed[model.id]
        when {
            endpoints == null -> listOf(model.copy(unavailableReason = STUDIO_ENDPOINT_VERIFICATION_REQUIRED))
            endpoints.isEmpty() -> listOf(model.copy(unavailableReason = "No endpoint matches this profile"))
            else -> endpoints
        }
    }
    val merged = mergeRouterImageCatalog(dedicated, generalResult.getOrDefault(emptyList()), uid, preferred)
    if (merged.isEmpty() && (dedicatedResult.isFailure || generalResult.isFailure)) {
        throw checkNotNull(dedicatedResult.exceptionOrNull() ?: generalResult.exceptionOrNull())
    }
    return merged
}

/** User-entered IDs are discovered through a read-only request; no speculative paid probe. */
internal suspend fun StudioTransport.lookupRouterImageModel(
    id: String,
    uid: String,
    policy: StudioRouterPolicy
): List<StudioModel> {
    require(routerModelId.matches(id)) { "Enter an OpenRouter model ID in author/model format." }
    val summary = buildJsonObject {
        put("id", id)
        put("name", id)
    }
    val endpoints = try {
        json(routerDetails(id)).listAt("endpoints")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: StudioHttpFailure) {
        if (failure.code != 404) throw failure
        null
    }
    // A successful dedicated lookup with no eligible endpoint is not a chat-model discovery.
    // Only an absent dedicated model may be considered through the secondary catalog.
    if (endpoints != null) {
        return endpoints.filter(policy::eligible).mapNotNull { routerImageModel(summary, uid, it) }
            .distinctBy { it.key }
    }
    val general = json("/models?output_modalities=image", limit = 5_000_000).listAt("data")
        .filter { it.textAt("id") == id }
    return mergeRouterImageCatalog(emptyList(), general, uid, id)
}

/** Recheck capabilities and profile restrictions for this exact endpoint before a paid POST. */
internal suspend fun StudioTransport.routerEndpoint(request: StudioRequest, policy: StudioRouterPolicy): StudioModel {
    val model = request.model
    require(!model.chatImage && model.unavailableReason.isBlank()) { "Refresh models and choose an available image endpoint." }
    val summary = buildJsonObject {
        put("id", model.id)
        put("name", model.label)
    }
    require(model.price != "Free" || model.verifiedFreeRouterImage) { "Refresh the free endpoint before generating." }
    val eligible = json(routerDetails(model.id)).listAt("endpoints").filter(policy::eligible).mapNotNull {
        routerImageModel(summary, model.profileUid, it)
    }
    val endpoints = eligible.filter {
        (model.provider.isBlank() || it.provider == model.provider) &&
            (request.seed == null || it.supportsSeed) &&
            (request.mask == null || it.supportsMask) &&
            (!model.verifiedFreeRouterImage || it.verifiedFreeRouterImage) &&
            runCatching { request.copy(model = it).validateStudioOptions() }.isSuccess
    }
    require(endpoints.isNotEmpty()) { "No image endpoint supports these settings. Refresh models or change the size and references." }
    val selection = policy.routing.order.orEmpty().firstNotNullOfOrNull { name ->
        endpoints.firstOrNull { it.provider == name || it.family == name }
    } ?: endpoints.first()
    if (model.imagePricingFingerprint.isNotBlank() &&
        eligible.any { (selection.provider.isBlank() || it.provider == selection.provider) && it.imagePricingFingerprint != model.imagePricingFingerprint }
    ) {
        error("Available image endpoints have different pricing. Choose a specific provider before generating.")
    }
    if (model.imagePricingFingerprint.isNotBlank() && model.imagePricingFingerprint != selection.imagePricingFingerprint) {
        error("The image provider pricing schedule changed. Refresh the model and review the cost.")
    }
    if ((model.price.startsWith("From US") || model.verifiedFreeRouterImage) && model.price != selection.price) {
        error("The image provider price changed. Refresh the model and review the cost.")
    }
    return selection
}

internal fun routerPayload(request: StudioRequest, policy: StudioRouterPolicy, inputs: StudioInputs) = buildJsonObject {
    val model = request.model
    put("model", model.id)
    put("prompt", request.prompt)
    listOf("png", "webp", "jpeg").firstOrNull { it in model.outputFormats }?.let { put("output_format", it) }
    if (request.count > 1) put("n", request.count)
    if ('x' in request.resolution) {
        val (w, h) = request.dimensions()
        require(maxOf(w, h) <= minOf(w, h) * 3)
        put("size", "${w}x$h")
    } else {
        if (request.resolution.isNotBlank()) put("resolution", request.resolution)
        if (request.ratio.isNotBlank()) put("aspect_ratio", request.ratio)
    }
    if (model.qualities.isNotEmpty()) {
        val index = minOf(request.quality.ordinal, 4) * (model.qualities.size - 1) / 4
        put("quality", model.qualities[index])
    }
    if (model.supportsSeed) request.seed?.let { put("seed", it) }
    fun image(b64: String) = buildJsonObject {
        put("type", "image_url")
        putJsonObject("image_url") { put("url", "data:image/png;base64,$b64") }
    }
    if (inputs.images.isNotEmpty()) put("input_references", buildJsonArray { inputs.images.forEach { add(image(it)) } })
    if (inputs.mask != null) {
        require(model.supportsMask && model.maskTransport in setOf("markup", "provider")) {
            "Refresh the model to verify its mask support."
        }
        if (model.maskTransport == "markup") put("markup", image(inputs.mask))
    }
    val options = policy.parameters(model, request.quality, inputs.mask)
    if (options.isNotEmpty()) put("provider", options)
}

private fun routerOutput(request: StudioRequest, bytes: ByteArray, result: JsonObject, provider: String?): StudioOutput {
    val total = result.imageCost()
    val backend = provider?.takeIf { it.isNotBlank() && it.length <= 120 && it.none(Char::isISOControl) }
    return StudioOutput(
        bytes,
        StudioReceipt(
            result.textAt("model")?.take(160) ?: "${request.model.id} (requested)",
            backend?.let { "OpenRouter · $it" } ?: "OpenRouter",
            costUsd = total.takeIf { request.count == 1 },
            seed = result.longAt("seed").takeIf { request.count == 1 }
        ),
        requestCostUsd = total
    )
}

@Suppress("DEPRECATION")
internal suspend fun readRouterImages(
    response: HttpResponse,
    request: StudioRequest,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    val provider = response.headers["X-Provider-Name"]
    if (response.contentType()?.withoutParameters() != ContentType.Text.EventStream) {
        val data = studioDocument(response.boundedResponseText(STUDIO_JSON_LIMIT))
        val results = data.listAt("data")
        require(results.size in 1..request.count) { "No valid image was returned." }
        return results.map { output ->
            val bytes = output.textAt("b64_json")?.let(::studioB64) ?: error("The provider did not return inline image data.")
            routerOutput(request, bytes, data, provider)
        }
    }
    val channel = response.bodyAsChannel()
    var remaining = 64L * 1024 * 1024
    while (true) {
        val line = channel.readUTF8Line(STUDIO_JSON_LIMIT) ?: break
        remaining -= line.length + 1
        check(remaining > 0)
        if (!line.startsWith("data:")) continue
        val value = line.removePrefix("data:").trim()
        if (value == "[DONE]") break
        val event = studioDocument(value)
        when (event.textAt("type")) {
            "image_generation.partial_image" -> {
                val b64 = event.textAt("b64_json") ?: continue
                if (b64.length <= 2_796_200) progress(StudioProgress("Rendering preview", preview = studioB64(b64)))
            }
            "image_generation.completed" -> {
                val bytes = studioB64(requireNotNull(event.textAt("b64_json")))
                return listOf(routerOutput(request, bytes, event, provider))
            }
            "error" -> error("The image provider could not finish this request.")
        }
    }
    error("The image stream ended before a final image arrived.")
}

internal suspend fun StudioTransport.renderRouter(
    request: StudioRequest,
    policy: StudioRouterPolicy,
    resume: String?,
    inputs: StudioInputs,
    progress: suspend (StudioProgress) -> Unit
): List<StudioOutput> {
    if (request.model.chatImage) {
        require(resume == null) { "Chat image requests cannot resume a remote job." }
        require(request.model.unavailableReason.isBlank())
        request.validateStudioOptions()
        require(request.count == 1 && inputs.mask == null && request.seed == null)
        // A previously discovered multimodal model may have been retired or changed its input modalities.
        val general = json("/models?output_modalities=image", limit = 5_000_000).listAt("data")
            .filter { it.textAt("id") == request.model.id }
        val current = mergeRouterImageCatalog(emptyList(), general, request.model.profileUid, request.model.id)
            .singleOrNull { it.key == request.model.key && it.chatImage }
            ?: error("This model no longer advertises chat image generation. Refresh models.")
        request.copy(model = current).validateStudioOptions()
        require(inputs.images.size <= current.maxReferences) { "The model no longer supports these reference images." }
        progress(StudioProgress("Rendering with OpenRouter"))
        val response = json("/chat/completions", routerChatImagePayload(request.copy(model = current), policy, inputs.images), limit = STUDIO_JSON_LIMIT)
        return listOf(routerChatImageOutput(response, request))
    }
    val id = if (resume == null) {
        val selected = request.copy(model = routerEndpoint(request, policy))
        val payload = routerPayload(selected, policy, inputs)
        val stream = selected.model.supportsStream && selected.count == 1
        // Prefer a recoverable ID for text renders. Preserve Instant previews, reference
        // handling and every profile restriction on remote storage.
        val async = !policy.noStorage && inputs.images.isEmpty() && !(stream && request.quality == StudioQuality.INSTANT)
        progress(StudioProgress("Rendering with OpenRouter"))
        if (!async) {
            val body = JsonObject(payload + mapOf("stream" to JsonPrimitive(stream), "response_format" to JsonPrimitive("b64_json")))
            return exchange("/images", body) { readRouterImages(it, selected, progress) }
        }
        val accepted = try {
            json("/images/jobs", payload)
        } catch (failure: StudioHttpFailure) {
            // A rejected request (e.g. account disallows signed URLs) never created a job.
            if (failure.code != 400) throw failure
            val body = JsonObject(payload + mapOf("stream" to JsonPrimitive(stream), "response_format" to JsonPrimitive("b64_json")))
            return exchange("/images", body) { readRouterImages(it, selected, progress) }
        }
        requireNotNull(accepted.textAt("id"))
    } else {
        resume
    }
    require(studioJobId.matches(id))
    // A worker stop must not interrupt persistence between acknowledgement and the first poll.
    withContext(NonCancellable) { progress(StudioProgress("Queued on OpenRouter", remoteId = id)) }
    for (attempt in 0 until 480) {
        val state = retryStudioRead { json("/images/jobs/$id") }
        check(state.textAt("id") == null || state.textAt("id") == id)
        when (state.textAt("status")) {
            "completed" -> {
                val urls = state.stringsAt("urls")
                require(urls.size in 1..request.count)
                return urls.mapIndexed { index, url ->
                    progress(StudioProgress("Downloading image ${index + 1} of ${urls.size}", remoteId = id))
                    routerOutput(request, download(url), state, state.textAt("provider"))
                }
            }
            "pending", "in_progress" -> {
                progress(StudioProgress(if (state.textAt("status") == "pending") "Queued on OpenRouter" else "Rendering on OpenRouter", remoteId = id))
                delay(2500L)
            }
            else -> error("OpenRouter could not complete this image.")
        }
    }
    throw java.io.IOException("Image still pending. Reconnect to check this job.")
}
