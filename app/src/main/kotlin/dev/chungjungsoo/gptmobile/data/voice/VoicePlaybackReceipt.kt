package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/** The selected saved generation, captured before playback or asynchronous preparation starts. */
@Serializable
data class VoicePlaybackOwner(
    val chatId: Int,
    val messageId: Int,
    val runId: String,
    val revision: Int,
    val ownershipFence: Long,
    val revisionCount: Int = 0,
    val revisionCreatedAt: Long? = null
) {
    internal fun valid(): Boolean = chatId > 0 &&
        messageId > 0 &&
        runId.isNotBlank() &&
        runId.length <= 256 &&
        revision >= -1 &&
        ownershipFence >= 0 &&
        revisionCount >= 0 &&
        (if (revision == -1) revisionCreatedAt == null else revision < revisionCount && revisionCreatedAt != null)

    internal val messageKey: String get() = VoiceMessageIdentity(messageId, runId, revision).key
}

@Serializable
enum class VoicePlaybackOutcome { INTERRUPTED, COMPLETED }

/** Ephemeral terminal handoff. Hashing and storage run outside the audio/UI callback. */
internal data class VoicePlaybackObservation(
    val owner: VoicePlaybackOwner,
    val attemptId: String,
    val outcome: VoicePlaybackOutcome,
    val reason: String,
    val sourceText: String,
    val sourceComplete: Boolean,
    val projection: String?,
    val presentedPrefixEnd: Int?,
    val audioPlaybackId: String?,
    val rawPresentedFrame: Long?,
    val routeEpoch: Long?,
    val cueProvenance: String?
)

/**
 * Evidence that the output device presented audio, never proof that a person heard it.
 * The digest binds the exact written prefix observed at termination; later append-only
 * generation may extend that body without turning an interrupted rendition into completion.
 */
@Serializable
data class VoicePlaybackReceipt(
    val owner: VoicePlaybackOwner,
    val attemptId: String,
    val outcome: VoicePlaybackOutcome,
    val reason: String,
    val sourceDigest: String,
    val sourceCharacters: Int,
    val sourceComplete: Boolean,
    val projectionDigest: String?,
    val projectionCharacters: Int?,
    val presentedPrefix: String?,
    val presentedPrefixCharacters: Int?,
    val prefixTruncated: Boolean,
    val audioPlaybackId: String?,
    val rawPresentedFrame: Long?,
    val routeEpoch: Long?,
    val cueProvenance: String?,
    val schema: String = "voice.playback-receipt.v1"
) {
    internal fun valid(): Boolean {
        if (schema != "voice.playback-receipt.v1" || !owner.valid() || !attemptId.matches(attemptPattern) || reason !in reasons) return false
        if (!sourceDigest.matches(digestPattern) || sourceCharacters <= 0) return false
        if ((projectionDigest == null) != (projectionCharacters == null)) return false
        if (projectionDigest != null && (!projectionDigest.matches(digestPattern) || projectionCharacters !in 0..MAX_PROJECTION)) return false
        if (audioPlaybackId != null && (audioPlaybackId.isBlank() || audioPlaybackId.length > 256)) return false
        if (rawPresentedFrame != null && rawPresentedFrame < 0 || routeEpoch != null && routeEpoch < 0) return false
        if ((presentedPrefix == null) != (presentedPrefixCharacters == null)) return false
        if (presentedPrefix == null) return !prefixTruncated
        val end = presentedPrefixCharacters ?: return false
        if (projectionCharacters == null || end !in 0..projectionCharacters || presentedPrefix.length > MAX_PREFIX || presentedPrefix.length > end) return false
        if (prefixTruncated != (presentedPrefix.length < end) || rawPresentedFrame == null || audioPlaybackId == null || routeEpoch == null) return false
        return cueProvenance in mappedProvenance
    }

    internal fun matchesBody(text: String): Boolean {
        if (!valid()) return false
        val source = ConversationSubject.withoutMetadata(text)
        if (source.length < sourceCharacters || sourceComplete && source.length != sourceCharacters) return false
        return digest(source.substring(0, sourceCharacters)) == sourceDigest
    }

    fun presentation(): String = when (outcome) {
        VoicePlaybackOutcome.INTERRUPTED -> "Speech playback stopped before completion. The written answer remains available."
        VoicePlaybackOutcome.COMPLETED -> "Playback finished for the selected spoken rendition."
    } + when {
        presentedPrefixCharacters == null -> " The presented word range was not established."
        presentedPrefixCharacters == 0 -> " Audio timing did not establish a complete presented word."
        else -> " Audio timing recorded a presented prefix of $presentedPrefixCharacters text characters."
    }

    companion object {
        internal const val MAX_PREFIX = 1024
        internal const val MAX_PROJECTION = 32768
        private val digestPattern = Regex("[a-f0-9]{64}")
        private val attemptPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        internal val mappedProvenance = setOf("NATIVE_DURATION", "FORCED_ALIGNMENT", "ASR_ALIGNMENT")
        private val reasons = setOf(
            "completed", "session_stopped", "user_barge_in", "user_stop_speaking", "user_stop_turn", "message_superseded",
            "message_replay_selected", "message_playback_started", "response_revised", "playback_failed", "service_stop", "session_closed"
        )

        internal fun create(observation: VoicePlaybackObservation): VoicePlaybackReceipt? {
            val source = ConversationSubject.withoutMetadata(observation.sourceText)
            if (source.isEmpty()) return null
            val projection = observation.projection?.takeIf { it.length <= MAX_PROJECTION }
            val end = observation.presentedPrefixEnd?.takeIf { projection != null && it in 0..projection.length }
            val prefix = end?.let { projection!!.substring(0, minOf(it, MAX_PREFIX).safeBoundary(projection)) }
            return VoicePlaybackReceipt(
                owner = observation.owner,
                attemptId = observation.attemptId,
                outcome = observation.outcome,
                reason = observation.reason.takeIf { it in reasons } ?: "session_stopped",
                sourceDigest = digest(source),
                sourceCharacters = source.length,
                sourceComplete = observation.sourceComplete,
                projectionDigest = projection?.let(::digest),
                projectionCharacters = projection?.length,
                presentedPrefix = prefix,
                presentedPrefixCharacters = end,
                prefixTruncated = prefix != null && prefix.length < requireNotNull(end),
                audioPlaybackId = observation.audioPlaybackId,
                rawPresentedFrame = observation.rawPresentedFrame,
                routeEpoch = observation.routeEpoch,
                cueProvenance = observation.cueProvenance
            ).takeIf { it.valid() }
        }

        internal fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private fun Int.safeBoundary(text: String): Int = if (this > 0 && this < text.length && text[this - 1].isHighSurrogate() && text[this].isLowSurrogate()) this - 1 else this
    }
}
