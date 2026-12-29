package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val STUDIO_CLOUD_BRIDGE = "$STUDIO_GATEWAY/cloud"

/** A paired PC can advertise cloud integrations. They must never enter the local Auto pool. */
internal fun bridgeModels(
    enabled: List<StudioModel>,
    catalog: JsonObject,
    authority: String,
    uid: String,
    pc: String
): List<StudioModel> {
    require(authority.isNotBlank() && uid.isNotBlank() && catalog.intAt("schemaVersion") == 1)
    val offered = catalog.stringsAt("cloudProfiles")
    return enabled.filter { it.route == StudioRoute.FREE && freeSource(it.provider).onPc && it.provider in offered }.map {
        it.copy(profileUid = uid, label = "${it.label} · Cloud via ${pc.take(64)}", authority = "${it.authority}:$authority")
    }
}

internal fun bridgePayload(request: StudioRequest, inputs: StudioInputs, job: String): JsonObject {
    val source = freeSource(request.model.provider)
    require(source.onPc && request.model.route == StudioRoute.FREE && studioJobId.matches(job) && job.length <= 100)
    val template = freeModels(source).single()
    require(request.model.id == template.id && request.count == 1 && request.mask == null && inputs.mask == null)
    require(request.references.size == inputs.images.size)
    request.copy(model = template).validateStudioOptions()
    return buildJsonObject {
        put("provider", source.id)
        put("id", job)
        put("private", false)
        put("consent", true)
        when (source.id) {
            "toshiv" -> {
                require(request.prompt.length <= source.promptLimit)
                val (width, height) = request.dimensions()
                put("width", width)
                put("height", height)
                put("prompt", request.prompt)
                request.seed?.let {
                    require(it in 0..Int.MAX_VALUE.toLong())
                    put("seed", it)
                }
            }
            "removalai" -> put("image", inputs.images.single())
            else -> error("Unsupported Gateway image provider.")
        }
    }
}

internal suspend fun StudioTransport.renderCloudBridge(
    context: Context,
    request: StudioRequest,
    inputs: StudioInputs,
    job: String,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    val model = request.model
    val source = freeSource(model.provider)
    check(pairedGateway && model.authority.substringAfter(':', "") == authority) { "Refresh the paired image profile." }
    val settings = StudioPreferences.read(context)
    settings.permitImage(model)
    val revision = FreeProfiles.revision(context, source.id)
    check(revision != null && model.authority == "$revision:$authority")
    val body = bridgePayload(request, inputs, job)
    progress(StudioProgress("Sending to ${source.title} via paired PC"))
    FreeProfiles.usage(context, source, 1)
    val bytes = exchange(STUDIO_CLOUD_BRIDGE, body) { it.studioBytes(STUDIO_OUTPUT_LIMIT) }
    require(bytes.isStudioBitmap()) { "Invalid cloud image response." }
    return StudioOutput(bytes, StudioReceipt(model.id, "${source.title} via paired PC", seed = request.seed))
}
