package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import java.util.Locale

/** Only the accepted catalog can advertise a speech locale, including the optional Portugal pack. */
internal fun VoiceSetupPlan.spokenLanguages(): List<SpeechLanguage> =
    MediaPipeSpeechVoices.profiles(install.streamingEngine).filter { it.tag != PocketPortugal.profile.tag || install.portugal }

internal fun voiceLanguageFlag(tag: String): String {
    val country = Locale.forLanguageTag(tag).country.uppercase(Locale.ROOT)
    return if (country.length == 2 && country.all { it in 'A'..'Z' }) country.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("") else ""
}

internal data class VoiceSetupPack(val id: String, val title: String, val bytes: Long, val state: LocalVoiceModelState?) {
    val ready: Boolean get() = state?.status == LocalVoiceModelStatus.READY
    val receivedBytes: Long get() = if (ready) bytes else (state?.downloadedBytes ?: 0).coerceIn(0, bytes)
}

internal data class VoiceSetupProgress(val packs: List<VoiceSetupPack>) {
    val readyCount: Int get() = packs.count { it.ready }
    val ready: Boolean get() = packs.isNotEmpty() && readyCount == packs.size
    val checking: Boolean get() = packs.any { it.state == null || it.state.status == LocalVoiceModelStatus.CHECKING }
    val totalBytes: Long get() = packs.sumOf { it.bytes }
    val receivedBytes: Long get() = packs.sumOf { it.receivedBytes }
    val remainingBytes: Long get() = (totalBytes - receivedBytes).coerceAtLeast(0L)
    val active: VoiceSetupPack? get() = packs.firstOrNull { it.state?.status == LocalVoiceModelStatus.DOWNLOADING }
    val error: String? get() = packs.firstNotNullOfOrNull { it.state?.message }
}

/** Counts and transfer totals include every pack in this immutable accepted plan. */
internal fun VoiceSetupPlan.progress(
    recognition: LocalVoiceModelState?,
    speech: LocalVoiceModelState?,
    forcedAlignment: LocalVoiceModelState?,
    portugal: LocalVoiceModelState?
): VoiceSetupProgress = VoiceSetupProgress(
    buildList {
        add(VoiceSetupPack("recognition", "${this@progress.recognition.model.title} · ${this@progress.recognition.compute.title} recognition", install.recognition.downloadBytes, recognition))
        add(VoiceSetupPack("speech", install.streaming.title, install.streaming.downloadBytes, speech))
        if (install.forcedAlignment) add(VoiceSetupPack("word_timing", "Pocket word timing", PocketForcedAlignmentModelStore.TOTAL_BYTES, forcedAlignment))
        if (install.portugal) add(VoiceSetupPack("portugal", "Portuguese (Portugal)", PocketPortugal.downloadBytes, portugal))
    }
)

/** A changed processor/catalog invalidates the preview; a tap must accept exactly what was shown. */
internal data class VoiceSetupChoice(val preset: VoiceSetupPreset, val planIdentity: String) {
    fun resolve(plans: Map<VoiceSetupPreset, VoiceSetupPlan>?): VoiceSetupPlan? = plans?.get(preset)?.takeIf { it.install.identity == planIdentity }
}
