package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.presentation.ui.mesh.inlineGeneration
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.studioSource
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TripoSource

internal sealed class StudioItem(val key: String, val afterTurn: Int, val created: Long) {
    class Image(val job: StudioJob, val models: Map<String, MeshRecord> = emptyMap()) : StudioItem("image-" + job.id, job.afterTurn, job.created)
    class Model(val job: MeshRecord) : StudioItem("mesh-" + job.id, job.afterTurn, job.created)
}

/** An existing room may contain only Studio replies. Wait for both journals before offering the empty-draft lock. */
internal fun List<StudioItem>.allowsDraftPrivacy(roomId: Int, imagesReady: Boolean, modelsReady: Boolean): Boolean =
    isEmpty() && (roomId == 0 || (roomId > 0 && imagesReady && modelsReady))

/**
 * A shortcut belongs to the tapped candidate, even if it was several turns back.
 * Only fold a row once its source is present. Older versions and orphaned models
 * keep their own timeline positions and remain exportable after image deletion.
 */
internal fun studioTimeline(images: List<StudioJob>, models: List<MeshRecord>): List<StudioItem> {
    val latest = mutableMapOf<TripoSource, MeshRecord>()
    for (model in models) {
        if (!model.imageShortcut || !model.inlineGeneration || model.engine?.cloud != false || model.engine.tripo) continue
        val source = model.tripoSources.singleOrNull() ?: continue
        if (model.roomId <= 0 || model.roomId != source.roomId || model.roomCreated != source.roomCreated) continue
        val previous = latest[source]
        if (previous == null || previous.created < model.created) latest[source] = model
    }
    val attached = mutableSetOf<String>()
    val items = mutableListOf<StudioItem>()
    for (job in images.asReversed()) {
        val matches = if (latest.isEmpty()) {
            emptyMap()
        } else {
            val current = listOf(job)
            job.images.mapNotNull { image ->
                val source = image.studioSource(current) ?: return@mapNotNull null
                val model = latest.remove(source) ?: return@mapNotNull null
                attached.add(model.id)
                image.id to model
            }.toMap()
        }
        items.add(StudioItem.Image(job, matches))
    }
    for (model in models.asReversed()) {
        if (model.id !in attached) items.add(StudioItem.Model(model))
    }
    return items.sortedBy { it.created }
}
