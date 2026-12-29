package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2

/** Room IDs can be reused after clearing or restoring the database; creation time fences reuse. */
data class VoiceRoomIdentity(val id: Int, val createdAt: Long) {
    val preferenceKey: String get() = "voice_room_${id}_$createdAt"

    companion object {
        fun persistent(id: Int, createdAt: Long, temporary: Boolean): VoiceRoomIdentity? =
            if (!temporary && id > 0 && createdAt > 0) VoiceRoomIdentity(id, createdAt) else null

        fun fromPreference(key: String, value: Any?): VoiceRoomIdentity? {
            if (value != true || !key.startsWith("voice_room_")) return null
            val parts = key.removePrefix("voice_room_").split('_')
            if (parts.size != 2) return null
            return persistent(parts[0].toIntOrNull() ?: return null, parts[1].toLongOrNull() ?: return null, temporary = false)
        }
    }
}

internal fun ChatRoomV2.voiceIdentity() = VoiceRoomIdentity.persistent(id, createdAt, isTemporary)

internal fun ChatRoomV2.isVoiceRoom(rooms: Set<VoiceRoomIdentity>) = voiceIdentity() in rooms

/** A saved room may open on a specific message, but is never a new microphone session. */
internal enum class VoiceChatEntry {
    NEW,
    RESUME,
    TRANSCRIPT
}

/** Returning to the menu from a saved room must not cancel its active reply. */
internal fun VoiceChatEntry.shouldEndOnBack(showingTranscript: Boolean, playingInBackground: Boolean): Boolean =
    this == VoiceChatEntry.NEW && !showingTranscript && !playingInBackground

internal fun ChatRoomV2.savedVoiceEntry(rooms: Set<VoiceRoomIdentity>, targetMessageId: Int): VoiceChatEntry? = when {
    !isVoiceRoom(rooms) -> null
    targetMessageId > 0 -> VoiceChatEntry.TRANSCRIPT
    else -> VoiceChatEntry.RESUME
}
