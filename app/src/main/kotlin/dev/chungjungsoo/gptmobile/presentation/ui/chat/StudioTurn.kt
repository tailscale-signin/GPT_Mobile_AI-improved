package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshPreset
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSource
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChatDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.explicitMeshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.tripoCommand

private val previousPicture = Regex(
    """(?i)\b(?:(?:this|that|the last|the latest|the previous|the selected|the above)\s+(?:generated\s+)?(?:image|picture|photo|render|illustration)|(?:turn|convert)\s+(?:it|this|that)\s+(?:in)?to)\b"""
)

internal fun meshPrompt(text: String): String = when {
    tripoCommand(text) -> text.trimStart().drop(6).trim()
    explicitMeshCommand(text) -> text.trimStart().drop(3).trim()
    else -> text.trim()
}

internal fun spokenStudioIntent(text: String): Boolean =
    dev.chungjungsoo.gptmobile.studio.mesh.tripoCommand(text) ||
        dev.chungjungsoo.gptmobile.studio.mesh.meshCommand(text) ||
        dev.chungjungsoo.gptmobile.studio.StudioPolicy.intent(text, false) != null

internal enum class StudioSurface { SINGLE, MULTI, COMBINED, GITHUB, RESEARCH, VOICE, GATEWAY, PRIVATE, TEMPORARY }

/** Privacy wins when multiple surfaces overlap, including a temporary voice or research chat. */
internal fun studioSurface(
    temporary: Boolean,
    privateMode: Boolean,
    voice: Boolean,
    github: Boolean,
    research: Boolean,
    gateway: Boolean,
    combined: Boolean,
    multi: Boolean
) = when {
    temporary -> StudioSurface.TEMPORARY
    privateMode -> StudioSurface.PRIVATE
    voice -> StudioSurface.VOICE
    github -> StudioSurface.GITHUB
    research -> StudioSurface.RESEARCH
    gateway -> StudioSurface.GATEWAY
    combined -> StudioSurface.COMBINED
    multi -> StudioSurface.MULTI
    else -> StudioSurface.SINGLE
}

/** Follow chat depth only on opt-in. Explicit choices on the current image draft still win. */
internal class StudioTurn(val surface: StudioSurface, val effort: IntelligenceEffort?, val defaults: StudioDefaults) {
    val privateMode = surface == StudioSurface.PRIVATE || surface == StudioSurface.TEMPORARY
    val canGenerateModel get() = defaults.meshEnabled && !privateMode
    val meshOptions get() = defaults.mesh.takeIf { canGenerateModel }

    fun meshQuality(form: MeshDraft): MeshDraft {
        if (!defaults.followChatQuality || effort == null) return form
        val preset = when (effort) {
            IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> MeshPreset.QUICK
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> MeshPreset.BALANCED
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> MeshPreset.DETAIL
        }
        // Seed and material choices stay with the draft. The selected engine validates its
        // supported ranges during review before any job can be submitted.
        return preset.applyTo(form, null)?.let { form.copy(options = it) } ?: form
    }

    /** Only the latest result in this room and turn can supply an implicit photo.
     * Ambiguous or unavailable images must be picked in review, never sent as a text job.
     */
    fun meshDraft(
        text: String,
        photos: List<MeshInput>,
        hasAttachments: Boolean,
        latest: StudioJob?,
        afterTurn: Int,
        selected: (StudioImage) -> Boolean
    ): MeshDraft? {
        if (!canGenerateModel || text.isBlank() && photos.isEmpty() && !hasAttachments) return null
        val prompt = meshPrompt(text)
        val form = MeshDraft(text = prompt, photos = photos, composer = true, original = text, options = defaults.mesh)
        if (photos.isNotEmpty()) return form
        if (hasAttachments) return form.switchSource(MeshSource.IMAGE)
        if (!previousPicture.containsMatchIn(prompt.take(4000))) return form
        val job = latest?.takeIf { it.stage == StudioStage.COMPLETE && it.afterTurn == afterTurn && it.roomId > 0 }
        val picture = job?.images?.let { it.singleOrNull() ?: it.singleOrNull(selected) }
        return if (picture != null && picture.jobId == job.id && picture.roomId == job.roomId && picture.path.isNotBlank() && picture.id.isNotBlank()) {
            form.copy(photos = listOf(MeshInput(path = picture.path)))
        } else {
            form.switchSource(MeshSource.IMAGE)
        }
    }

    fun image(
        draft: StudioChatDraft,
        text: String,
        files: List<String>,
        latest: StudioImage?,
        explicit: Boolean
    ): StudioForm? {
        if (!defaults.imageEnabled) return null
        val level = when (effort) {
            IntelligenceEffort.INSTANT -> StudioQuality.INSTANT
            IntelligenceEffort.FAST -> StudioQuality.FAST
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED, null -> StudioQuality.BALANCED
            IntelligenceEffort.DEEP -> StudioQuality.ADVANCED
            IntelligenceEffort.PRO -> StudioQuality.PRO
            IntelligenceEffort.ULTRA -> StudioQuality.ULTRA
        }
        return draft.resolve(
            text,
            files,
            latest,
            level,
            privateMode,
            explicit,
            if (defaults.followChatQuality && effort != null) defaults.image.copy(quality = level) else defaults.image
        )
    }
}
