package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChatDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioQuality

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

    fun image(
        draft: StudioChatDraft,
        text: String,
        files: List<String>,
        latest: StudioImage?,
        explicit: Boolean
    ): StudioForm? {
        if (!defaults.imageEnabled) return null
        val level = StudioQuality.entries.getOrNull(effort?.ordinal ?: -1) ?: StudioQuality.BALANCED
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
