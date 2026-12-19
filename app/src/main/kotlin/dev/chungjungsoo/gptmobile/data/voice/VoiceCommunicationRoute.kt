package dev.chungjungsoo.gptmobile.data.voice

import android.media.AudioManager

/** Owns only the communication route explicitly selected by this voice runtime. */
internal class VoiceCommunicationRoute(private val manager: AudioManager?) {
    private data class Selection(val deviceId: Int)

    @Volatile private var selection: Selection? = null
    val isSelected: Boolean get() = selection != null
    fun hasSelection(deviceId: Int): Boolean = selection?.deviceId == deviceId

    fun ownsCurrent(): Boolean {
        val selected = selection ?: return false
        return runCatching {
            manager?.mode == AudioManager.MODE_IN_COMMUNICATION && manager.communicationDevice?.id == selected.deviceId && selection === selected
        }.getOrDefault(false)
    }

    @Synchronized
    fun select(id: Int): Boolean = runCatching {
        val audio = manager ?: return@runCatching false
        val device = audio.availableCommunicationDevices.firstOrNull { it.id == id } ?: return@runCatching false
        val previous = selection
        if (previous?.deviceId == id && ownsCurrent()) return@runCatching true
        if (audio.mode != AudioManager.MODE_NORMAL && !ownsCurrent()) return@runCatching false
        var accepted = false
        var requestReturned = false
        try {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            accepted = audio.setCommunicationDevice(device)
            requestReturned = true
            if (accepted) selection = Selection(id)
            accepted
        } finally {
            // A returned rejection may retain the previous, confirmed route. An
            // exception cannot prove what the platform accepted, so withdraw our
            // requests instead of retaining a false ownership claim.
            if (!accepted && (!requestReturned || previous == null || !ownsCurrent())) releaseRequests(audio)
        }
    }.getOrDefault(false)

    @Synchronized
    fun release() {
        if (selection == null) return
        releaseRequests(manager)
    }

    private fun releaseRequests(audio: AudioManager?) {
        // Revoke capture's settling permission before calling the platform.
        selection = null
        runCatching { audio?.clearCommunicationDevice() }
        // AudioService.setMode(MODE_NORMAL) removes only the calling process's
        // mode handler. Replaying another app's observed mode would instead
        // create a new request owned by us and could outlive its actual call.
        runCatching { audio?.mode = AudioManager.MODE_NORMAL }
    }
}
