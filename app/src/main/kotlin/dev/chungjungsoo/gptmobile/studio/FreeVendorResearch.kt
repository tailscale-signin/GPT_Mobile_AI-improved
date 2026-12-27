package dev.chungjungsoo.gptmobile.studio

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val cogViewSizes = mapOf(
    "1:1" to "1024x1024",
    "7:4" to "1344x768",
    "4:7" to "768x1344",
    "4:3" to "1152x864",
    "3:4" to "864x1152",
    "2:1" to "1440x720",
    "1:2" to "720x1440"
)

internal fun researchModels(provider: String): List<StudioModel> {
    fun model(id: String, label: String, ratios: List<String> = emptyList(), steps: Boolean = false) = StudioModel(
        StudioRoute.FREE,
        id,
        label,
        provider = provider,
        ratios = ratios,
        supportsSteps = steps,
        price = if (provider == "modelscope") "Developer · 1 Magic Grain" else "Developer preview"
    )
    return when (provider) {
        "bigmodel" -> listOf(model("cogview-3-flash", "BigModel China · CogView-3-Flash", cogViewSizes.keys.toList()))
        // NVIDIA's preview accepts fixture IDs only for editing. Do not upload reference images.
        "nvidia" -> listOf(model("flux-3-image-klein", "NVIDIA NIM · FLUX.3 Image Klein", listOf("1:1"), steps = true))
        "modelscope" -> listOf(
            model("Tongyi-MAI/Z-Image-Turbo", "ModelScope · Z-Image Turbo"),
            model("Qwen/Qwen-Image-2.1-Turbo", "ModelScope · Qwen Image 2.1 Turbo")
        )
        else -> emptyList()
    }
}

internal suspend fun researchRender(
    http: FreeHttp,
    request: StudioRequest,
    remoteId: String?,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    val model = request.model
    val source = freeSource(model.provider)
    check(source.metered)
    val auth = mapOf("Authorization" to "Bearer ${http.key}")
    progress(StudioProgress("Developer preview · ${source.title}", remoteId = remoteId))
    val bytes = when (source.id) {
        "bigmodel" -> {
            val body = buildJsonObject {
                put("model", "cogview-3-flash")
                put("quality", "standard")
                put("size", cogViewSizes.getValue(request.ratio.ifBlank { "1:1" }))
                put("prompt", request.prompt)
            }
            val response = http.call("https://open.bigmodel.cn/api/paas/v4/images/generations", body.vendorBody(), auth)
            val link = response.vendorDocument().listAt("data").singleOrNull()?.textAt("url") ?: error("BigModel returned no image.")
            http.download(link)
        }
        "nvidia" -> {
            require(request.prompt.length in 1..2000) { "Use up to 2,000 characters including style for NVIDIA NIM." }
            val body = buildJsonObject {
                put("prompt", request.prompt)
                put("width", 1024)
                put("height", 1024)
                put("steps", request.steps ?: 50)
            }
            val url = "https://ai.api.nvidia.com/v1/genai/black-forest-labs/flux-3-image-klein"
            val response = http.call(url, body.vendorBody(), auth + ("Accept" to "application/json"))
            require(response.size in 1..(STUDIO_OUTPUT_LIMIT * 4 / 3 + 8192))
            val artifact = studioDocument(response.decodeToString()).listAt("artifacts").singleOrNull() ?: error("NVIDIA returned no image.")
            check(artifact.textAt("finishReason") == "SUCCESS") { "NVIDIA did not complete this image." }
            studioB64(artifact.textAt("base64").orEmpty())
        }
        "modelscope" -> modelScopeResult(http, request, remoteId, auth, progress)
        else -> error("Unknown developer preview.")
    }
    return StudioOutput(bytes, StudioReceipt(model.label, source.title))
}

private suspend fun modelScopeResult(
    http: FreeHttp,
    request: StudioRequest,
    remoteId: String?,
    auth: Map<String, String>,
    progress: suspend (StudioProgress) -> Unit
): ByteArray {
    val api = "https://api-inference.modelscope.ai/v1"
    val id = remoteId ?: run {
        val body = buildJsonObject {
            put("model", request.model.id)
            put("prompt", request.prompt)
        }
        val headers = auth + ("X-ModelScope-Async-Mode" to "true")
        http.call("$api/images/generations", body.vendorBody(), headers).vendorDocument().textAt("task_id").orEmpty()
    }
    require(studioJobId.matches(id)) { "Invalid ModelScope task ID." }
    progress(StudioProgress("Checking ModelScope", remoteId = id))
    val headers = auth + ("X-ModelScope-Task-Type" to "image_generation")
    repeat(120) {
        delay(5000)
        val state = retryStudioRead { http.call("$api/tasks/$id", headers = headers).vendorDocument() }
        when (state.textAt("task_status")) {
            "SUCCEED" -> {
                val result = state.stringsAt("output_images").singleOrNull() ?: error("ModelScope returned no image.")
                return http.download(result)
            }
            "PENDING", "RUNNING", "QUEUED", "PROCESSING", "SUBMITTED", "WAITING" -> Unit
            else -> error("ModelScope could not complete this image.")
        }
    }
    throw IOException("ModelScope timed out. Check the existing task before resubmitting.")
}
