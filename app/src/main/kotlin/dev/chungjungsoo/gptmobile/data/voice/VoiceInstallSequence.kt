package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow

internal data class VoiceInstallPart(
    val pack: String,
    val state: StateFlow<LocalVoiceModelState>,
    val install: suspend () -> Unit
)

/** A failure, cancellation or replaced owner cannot start the next selected model. */
internal suspend fun installVoiceParts(parts: List<VoiceInstallPart>, expectedPacks: Set<String> = parts.map { it.pack }.toSet(), owns: () -> Boolean): Boolean {
    require(parts.isNotEmpty() && parts.size == expectedPacks.size && parts.map { it.pack }.toSet() == expectedPacks) { "Download parts must match the selected voice packs." }
    for (part in parts) {
        currentCoroutineContext().ensureActive()
        if (!owns()) return false
        part.install()
        currentCoroutineContext().ensureActive()
        if (!owns() || part.state.value.status != LocalVoiceModelStatus.READY) return false
    }
    return owns() && parts.all { it.state.value.status == LocalVoiceModelStatus.READY }
}

internal fun voiceInstallTransfer(models: List<Pair<String, LocalVoiceModelState>>): VoiceInstallTransfer? {
    val selected = models.firstOrNull { it.second.status == LocalVoiceModelStatus.FAILED }
        ?: models.firstOrNull { it.second.status == LocalVoiceModelStatus.DOWNLOADING }
        ?: models.firstOrNull { it.second.status == LocalVoiceModelStatus.CHECKING }
        ?: models.lastOrNull()?.takeIf { models.all { model -> model.second.status == LocalVoiceModelStatus.READY } }
        ?: return null
    return VoiceInstallTransfer(
        selected.first,
        selected.second.transferStage,
        models.sumOf { it.second.downloadedBytes },
        models.sumOf { it.second.totalBytes },
        selected.second.failureKind,
        selected.second.httpStatus
    )
}
