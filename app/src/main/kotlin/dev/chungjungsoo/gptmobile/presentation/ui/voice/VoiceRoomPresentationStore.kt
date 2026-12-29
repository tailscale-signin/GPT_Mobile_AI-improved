package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Presentation preference only. It never changes the room's execution mode or AI profile. */
@Singleton
class VoiceRoomPresentationStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = mutableSetOf<VoiceRoomIdentity>()
    private val mutable = MutableStateFlow<Set<VoiceRoomIdentity>?>(null)
    val rooms = mutable.asStateFlow()

    init {
        scope.launch {
            val saved = runCatching { preferences().all }.getOrDefault(emptyMap())
            val ids = saved.mapNotNull { (key, value) -> VoiceRoomIdentity.fromPreference(key, value) }.toSet()
            val additions = synchronized(pending) {
                // A non-null snapshot lets navigation pick the screen. Never expose a partial restore.
                val added = pending - ids
                pending.clear()
                mutable.value = ids + added
                added
            }
            if (additions.isNotEmpty()) persist(additions)
        }
    }

    fun rememberVoiceRoom(room: VoiceRoomIdentity?) {
        if (room == null) return
        synchronized(pending) {
            val current = mutable.value
            if (current == null) {
                pending.add(room)
                return
            }
            if (room in current) return
            // A quick Back followed by a tap must see this marker before disk I/O runs.
            mutable.value = current + room
        }
        scope.launch { persist(setOf(room)) }
    }

    private fun persist(additions: Set<VoiceRoomIdentity>) {
        // Keep the current conversation usable even if persistence is temporarily unavailable.
        runCatching {
            val editor = preferences().edit()
            additions.forEach { editor.putBoolean(it.preferenceKey, true) }
            editor.commit()
        }
    }

    private fun preferences() = context.getSharedPreferences("voice_room_presentation", Context.MODE_PRIVATE)
}

@HiltViewModel
internal class VoiceRoomPresentationViewModel @Inject constructor(private val store: VoiceRoomPresentationStore) : ViewModel() {
    val rooms = store.rooms
    fun rememberVoiceRoom(room: VoiceRoomIdentity?) = store.rememberVoiceRoom(room)
}
