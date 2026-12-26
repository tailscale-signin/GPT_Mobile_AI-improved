package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoicePreferenceWriter
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class VoiceBackendPreference(
    val backend: VoiceSpeechBackend = VoiceSpeechBackend.DEFAULT,
    val gatewayUid: String = "",
    val streamingVoices: Map<String, String> = emptyMap(),
    val compiledPocketVoiceId: String = "alba",
    val portugueseVoiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE
) {
    fun streamingVoice(engine: MediaPipeSpeechEngine): String = MediaPipeSpeechVoices.selected(engine, streamingVoices[engine.name])
}
internal data class VoiceBackendPreferenceState(val value: VoiceBackendPreference = VoiceBackendPreference(), val error: String? = null)

/** Application ownership lets a selected backend finish saving after its navigation entry closes. */
@Singleton
internal class VoiceBackendPreferenceStore internal constructor(private val open: () -> SharedPreferences, private val scope: CoroutineScope) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        { context.getSharedPreferences("voice_speech_backend", Context.MODE_PRIVATE) },
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val mutable = MutableStateFlow<VoiceBackendPreferenceState?>(null)
    val state = mutable.asStateFlow()
    private val writes = Mutex()
    private val writer = VoicePreferenceWriter<VoiceBackendPreference>(scope) { value -> persist(value) }

    private suspend fun persist(value: VoiceBackendPreference): Boolean = writes.withLock {
        if (mutable.value?.value != value) return@withLock false
        val error = try {
            check(
                open().edit()
                    .putString("backend", value.backend.name)
                    .putString("gateway_uid", value.gatewayUid)
                    .putStringSet("streaming_voices", value.streamingVoices.map { (engine, voice) -> "$engine=$voice" }.toSet())
                    .putString("compiled_pocket_voice", value.compiledPocketVoiceId)
                    .putString("portuguese_voice", value.portugueseVoiceId)
                    .commit()
            )
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            "Speech settings could not be saved. Select the backend again to retry."
        }
        // An older failed write cannot overwrite the outcome of a newer selection.
        mutable.update { current -> if (current?.value == value) current.copy(error = error) else current }
        error == null && mutable.value?.value == value
    }

    init {
        scope.launch {
            val loaded = try {
                val saved = open().all
                val backend = VoiceSpeechBackend.entries.firstOrNull { it.name == saved["backend"] }
                val uid = (saved["gateway_uid"] as? String)?.takeIf { it.length <= 256 }.orEmpty()
                VoiceBackendPreferenceState(
                    VoiceBackendPreference(
                        backend ?: if (dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) VoiceSpeechBackend.DEFAULT else VoiceSpeechBackend.CPU,
                        uid,
                        MediaPipeSpeechVoices.restore(saved["streaming_voices"] as? Set<*>),
                        (saved["compiled_pocket_voice"] as? String)?.takeIf { it in PocketCompiledSpeechCatalog.VOICES } ?: "alba",
                        (saved["portuguese_voice"] as? String)?.takeIf { it in PortugueseSpeechCatalog.VOICES } ?: PortugueseSpeechCatalog.DEFAULT_VOICE
                    ),
                    "Saved speech settings were invalid. Using ${VoiceSpeechBackend.DEFAULT.label}.".takeIf { saved["backend"] != null && backend == null }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                VoiceBackendPreferenceState(error = "Saved speech settings could not be read. Using ${VoiceSpeechBackend.DEFAULT.label}.")
            }
            mutable.compareAndSet(null, loaded)
        }
    }

    fun save(value: VoiceBackendPreference) {
        mutable.value = VoiceBackendPreferenceState(value)
        writer.save(value)
    }

    /** Shares ordering with ordinary saves, so an older queued write cannot undo a confirmed preset. */
    suspend fun saveConfirmed(value: VoiceBackendPreference, expected: VoiceBackendPreferenceState): Boolean {
        val next = VoiceBackendPreferenceState(value)
        if (!scope.isActive || !mutable.compareAndSet(expected, next)) return false
        val operation = scope.async {
            val saved = persist(value)
            if (!saved) mutable.update { current -> if (current?.value == value) expected.copy(error = current.error) else current }
            saved
        }
        operation.invokeOnCompletion { failure ->
            if (failure != null) mutable.update { current -> if (current?.value == value) expected.copy(error = current.error) else current }
        }
        return operation.await()
    }
}
