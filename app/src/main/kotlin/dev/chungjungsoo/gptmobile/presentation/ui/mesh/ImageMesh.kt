package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TripoSource

/** Resolve the exact result, including its chat incarnation. Never promote a transient preview. */
internal fun StudioImage.studioSource(jobs: List<StudioJob>): TripoSource? {
    if (id.isBlank() || jobId.isBlank() || path.isBlank()) return null
    val job = jobs.singleOrNull { it.id == jobId } ?: return null
    if (job.roomId != roomId || job.stage != StudioStage.COMPLETE) return null
    val current = job.images.singleOrNull { it.id == id } ?: return null
    if (current.jobId != job.id || current.roomId != roomId || current.path != path || current.request.model != request.model) return null
    return TripoSource(jobId, id, roomId, job.roomCreated)
}

/** Keep the identity of the tapped image through local permission, model and settings review. */
internal data class ImageMeshOrigin(val source: TripoSource, val input: MeshInput)

internal fun StudioImage.meshReference(options: MeshOptions, source: TripoSource? = null) = MeshDraft(
    imageOrigin = source?.let { ImageMeshOrigin(it, MeshInput(path = path)) },
    photos = listOf(MeshInput(path = path)),
    photoName = displayName.take(120).ifBlank { "Image Studio model" },
    options = options
)

internal fun StudioImage.gatewayForConversion(preferred: MeshChoice?): String? =
    if (request.model.route == StudioRoute.GATEWAY) request.model.profileUid else preferred?.uid

/** Review can change the source, profile, operation or room. Only the original input can replace a photo. */
internal fun MeshRecord.attachImage(form: MeshDraft): MeshRecord {
    val origin = form.imageOrigin ?: return this
    if (operation != "generate" ||
        engine?.cloud != false ||
        engine.tripo ||
        !engine.idleSwitch ||
        refs != 1 ||
        form.photos.singleOrNull() != origin.input
    ) {
        return this
    }
    val source = origin.source
    check(roomId == source.roomId && roomCreated == source.roomCreated) { "3D · Return to the original chat to use this photo." }
    return copy(imageShortcut = true, tripoSources = listOf(source))
}

/** No implicit cross-PC transfer, paid fallback, untested weights or replacement of a saved choice. */
internal fun StudioImage.quickGateway(offers: List<MeshEngine>, preferred: MeshChoice?): MeshEngine? {
    val origin = request.model.takeIf { it.route == StudioRoute.GATEWAY }
    val local = offers.filter { !it.cloud && !it.tripo }
    val candidates = if (origin != null) {
        local.filter { it.uid == origin.profileUid && it.authority == origin.authority }
    } else {
        local
    }
    val target = if (preferred != null) {
        candidates.singleOrNull { preferred.matches(it) }
    } else {
        if (candidates.map { it.uid }.distinct().size != 1) return null
        candidates.singleOrNull { "generate" in it.operations }
    }
    return target?.takeIf { it.idleSwitch && "generate" in it.operations }
}

internal val MeshRecord.inlineGeneration: Boolean
    get() = engine?.tripo == true || engine?.cloud == false && operation == "generate" && refs == 1
