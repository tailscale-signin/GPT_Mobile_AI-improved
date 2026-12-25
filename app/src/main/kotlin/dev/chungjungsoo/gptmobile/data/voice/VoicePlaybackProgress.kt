package dev.chungjungsoo.gptmobile.data.voice

import java.util.UUID

/** Session-local observations only. No database write, hashing or time interpolation occurs here. */
internal class VoicePlaybackProgress(private val owner: VoicePlaybackOwner, text: String, complete: Boolean) {
    private val attemptId = UUID.randomUUID().toString()
    private var sourceText = text
    private var sourceComplete = complete
    private var projection: String? = null
    private var prefixEnd: Int? = null
    private var audioId: String? = null
    private var rawFrame: Long? = null
    private var routeEpoch: Long? = null
    private var provenance: String? = null
    private var ended = false

    fun source(text: String, complete: Boolean) {
        if (ended) return
        if (!text.startsWith(sourceText)) resetMapping()
        sourceText = text
        sourceComplete = complete
    }

    fun resetMapping() {
        projection = null
        prefixEnd = null
        audioId = null
        rawFrame = null
        routeEpoch = null
        provenance = null
    }

    fun observed(text: String, range: IntRange, timing: VoiceCaptionTiming?) {
        if (ended || range.isEmpty() || range.first < 0 || range.last >= text.length || text.length > VoicePlaybackReceipt.MAX_PROJECTION) return
        val raw = timing?.rawPresentedFrame ?: return
        if (timing.playbackId.isBlank() || timing.playbackId.length > 256 || timing.routeEpoch < 0) return
        if (audioId == timing.playbackId && routeEpoch?.let { timing.routeEpoch < it } == true) return
        if (audioId == timing.playbackId && routeEpoch == timing.routeEpoch && rawFrame?.let { raw < it } == true) return
        if (prefixEnd == null) {
            audioId = timing.playbackId
            rawFrame = raw
            routeEpoch = timing.routeEpoch
            provenance = timing.cueProvenance.name
        }
        if (timing.cueProvenance.name !in VoicePlaybackReceipt.mappedProvenance) return
        if (raw < timing.wordStartFrame || timing.wordEndFrame <= timing.wordStartFrame) return
        val end = if (raw >= timing.wordEndFrame) range.last + 1 else range.first
        if (end > 0 && end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) return
        // A measured correction may move the boundary backwards. Never retain a
        // larger estimated prefix merely because an earlier caption was ahead.
        projection = text
        prefixEnd = end
        audioId = timing.playbackId
        rawFrame = raw
        routeEpoch = timing.routeEpoch
        provenance = timing.cueProvenance.name
    }

    fun finish(outcome: VoicePlaybackOutcome, reason: String): VoicePlaybackObservation? {
        if (ended) return null
        ended = true
        return VoicePlaybackObservation(owner, attemptId, outcome, reason, sourceText, sourceComplete, projection, prefixEnd, audioId, rawFrame, routeEpoch, provenance)
    }
}
