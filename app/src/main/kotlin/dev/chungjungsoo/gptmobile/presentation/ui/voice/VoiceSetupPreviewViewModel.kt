package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import android.media.AudioAttributes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.voice.KokoroOutput
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore
import dev.chungjungsoo.gptmobile.data.voice.createKokoroVoiceOutput
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class VoiceSetupPreviewState(val playing: Boolean = false, val completed: Boolean = false, val error: String? = null, val preparing: Boolean = false)

/** A screen-owned output preview. It never constructs a recognizer or asks for microphone access. */
@HiltViewModel
internal class VoiceSetupPreviewViewModel @Inject constructor(@ApplicationContext private val context: Context) : ViewModel() {
    private var output: KokoroOutput? = null
    private var generation = 0L
    private var preparation: Job? = null
    private var rate = 1f
    private val mutable = MutableStateFlow(VoiceSetupPreviewState())
    val state = mutable.asStateFlow()

    fun play(models: LocalVoiceModelStore, backend: VoiceBackendSettings, preferences: VoicePreferences) {
        if (!backend.loaded || mutable.value.playing || mutable.value.preparing) return
        val current = ++generation
        playSnapshot(models, backend, preferences, current)
    }

    /** A pending audition is cancellable and cannot publish after navigation or a newer choice. */
    fun audition(models: LocalVoiceModelStore, preferences: VoicePreferences, prepare: suspend () -> VoiceBackendSettings) {
        stop()
        val current = ++generation
        mutable.value = VoiceSetupPreviewState(preparing = true)
        preparation = viewModelScope.launch {
            try {
                val backend = prepare()
                if (generation == current) playSnapshot(models, backend, preferences, current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == current) mutable.value = VoiceSetupPreviewState(error = error.message ?: "The voice sample could not play. Check the selected voice pack.")
            }
        }
    }

    private fun playSnapshot(models: LocalVoiceModelStore, backend: VoiceBackendSettings, preferences: VoicePreferences, current: Long) {
        rate = preferences.rate
        val owner = output ?: createKokoroVoiceOutput(
            context,
            models,
            { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() },
            { rate }
        ).also { output = it }
        owner.configureEngine(backend.factory)
        owner.configureThreads(preferences.kokoroThreads)
        owner.configurePacing(preferences.pause, preferences.performance)
        owner.configureSpeechVolume(preferences.tuning.speechVolume)
        owner.configureCaptionAlignment(preferences.captions)
        owner.bindDiagnostics(null)
        owner.bindReply("")
        mutable.value = VoiceSetupPreviewState(playing = true)
        owner.speak(
            backend.synthesisProfile(preferences.synthesis).preview,
            preferences.synthesis.nativeVoice(preferences.kokoroVoice),
            { if (generation == current) mutable.value = VoiceSetupPreviewState(completed = true) },
            { message, _ -> if (generation == current) mutable.value = VoiceSetupPreviewState(error = message) }
        )
    }

    fun stop() {
        generation++
        preparation?.cancel()
        preparation = null
        output?.stop()
        mutable.value = VoiceSetupPreviewState()
    }

    override fun onCleared() {
        stop()
        output?.close()
        output = null
    }
}
