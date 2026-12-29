package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun rememberVoiceHighlightPlayer(allowRemoteSpeech: Boolean = false): VoiceHighlightPlayer {
    val environment: VoiceHighlightEnvironment = hiltViewModel()
    val backend: VoiceBackendViewModel = hiltViewModel()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val player = remember(environment, backend, scope, lifecycle, allowRemoteSpeech) {
        VoiceHighlightPlayer(environment, backend, scope, allowRemoteSpeech) { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    }
    LaunchedEffect(player) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Microphone leases are synchronous. Keep a blocked control usable again when capture ends.
            while (true) {
                player.refreshAdmission()
                delay(250)
            }
        }
    }
    DisposableEffect(player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.stop() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.stop()
        }
    }
    return player
}

/** One foreground player for the teaser and detail page. Playback is never restored automatically. */
internal class VoiceHighlightPlayer(
    private val environment: VoiceHighlightEnvironment,
    private val backend: VoiceBackendViewModel,
    private val scope: CoroutineScope,
    private val allowRemoteSpeech: Boolean,
    private val foreground: () -> Boolean
) {
    var state by mutableStateOf(VoiceHighlightPlaybackState(busy = environment.busy()))
        private set
    private var output: VoiceHighlightOutput? = null
    private var timeline: VoiceHighlightTimeline? = null
    private var generation = 0L
    private var job: Job? = null
    private var release: Job? = null
    private var startedAt = 0L

    internal fun refreshAdmission() {
        val busy = environment.busy()
        if (!environment.permitted(false) || output?.let { it.remote && !environment.permitted(true) } == true) {
            if (output != null || timeline != null || job?.isActive == true) stop()
        } else if (busy && !state.busy && (state.playing || state.preparing || output != null)) {
            blocked()
        }
        if (state.busy != busy) state = state.copy(busy = busy, error = null)
        output?.let { route ->
            if (route.captions != environment.captions) {
                route.captions = environment.captions
                route.native?.configureCaptionAlignment(route.captions)
            }
        }
    }

    fun warm() {
        if (timeline != null || output != null || job?.isActive == true || !allowed()) return
        request(warming = true)
    }

    /** Prime the controls and transcript without synthesizing or requesting audio focus. */
    fun cue(text: String) {
        if (text.isBlank() || !environment.permitted(false)) return stop()
        retire()
        val clip = VoiceHighlightTimeline(text)
        timeline = clip
        state = clip.state.copy(busy = environment.busy())
        releaseLater()
    }

    fun play(text: String) {
        cue(text)
        if (timeline != null) request()
    }

    fun toggle() {
        val clip = timeline ?: return
        when {
            state.playing || state.preparing -> {
                retire()
                clip.pause()
                state = clip.state
                releaseLater()
            }
            state.complete -> replay()
            else -> request()
        }
    }

    fun seek(fraction: Float) {
        val clip = timeline ?: return
        if (!fraction.isFinite()) return
        val restart = state.playing || state.preparing
        retire()
        clip.reposition(fraction)
        state = clip.state.copy(busy = environment.busy())
        if (restart && !state.complete) request() else releaseLater()
    }

    fun replay() {
        val clip = timeline ?: return
        retire()
        clip.reposition(0f)
        request()
    }

    fun stop() {
        retire()
        closeOutput()
        timeline = null
        state = VoiceHighlightPlaybackState(busy = environment.busy())
    }

    private fun retire() {
        generation++
        job?.cancel()
        job = null
        release?.cancel()
        release = null
        // The native player hands a compatible in-flight warmup directly to the first utterance.
        if (state.playing || state.preparing) output?.audio?.stop()
    }

    private fun closeOutput() {
        val old = output
        output = null
        old?.audio?.close()
    }

    private fun releaseLater() {
        release?.cancel()
        val ticket = generation
        release = scope.launch {
            delay(15_000)
            if (ticket == generation && !state.playing && !state.preparing) closeOutput()
        }
    }

    private fun allowed() = foreground() && environment.permitted(false) && !environment.busy()

    private fun request(warming: Boolean = false) {
        val ticket = ++generation
        release?.cancel()
        val clip = timeline
        if (!allowed()) {
            blocked()
            return
        }
        if (clip != null) {
            clip.prepare(output?.preferences?.rate ?: 1f)
            state = clip.state
        }
        job = scope.launch {
            try {
                if (output?.let { !environment.current(it, backend) } == true) closeOutput()
                if (output == null) {
                    withTimeoutOrNull(15_000) {
                        output = environment.prepare(backend, allowRemoteSpeech, warming)
                    }
                }
                if (generation != ticket) return@launch
                val route = output
                if (!allowed() || route != null && !environment.current(route, backend)) {
                    blocked()
                } else if (warming) {
                    if (route != null && !route.remote) route.native?.prewarm(route.voice)
                    releaseLater()
                } else if (clip == null || route == null) {
                    fail()
                } else {
                    clip.prepare(route.preferences.rate)
                    state = clip.state
                    speak(route, clip, ticket)
                    while (generation == ticket && (state.preparing || state.playing)) {
                        delay(50)
                        if (generation != ticket) break
                        if (!allowed() || !environment.current(route, backend)) {
                            blocked()
                            break
                        }
                        if (state.playing) updateClock(route, clip)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (ticket == generation) fail()
            } catch (_: LinkageError) {
                if (ticket == generation) fail()
            }
        }
    }

    private fun speak(route: VoiceHighlightOutput, clip: VoiceHighlightTimeline, ticket: Long) {
        val audio = route.audio
        audio.bindPlaybackStarted {
            if (ticket == generation) {
                startedAt = SystemClock.elapsedRealtime()
                clip.started()
                state = clip.state
            }
        }
        audio.bindSpokenRange { index, segment, range ->
            if (ticket == generation) {
                clip.caption(index, segment, range)
                state = clip.state
            }
        }
        audio.bindTimedSpokenRange { index, segment, range, timing ->
            if (ticket == generation) {
                val accepted = range.takeIf { !timing.retractsWord && timing.allowsWordHighlight() }
                clip.caption(
                    index,
                    segment,
                    accepted,
                    timing.wordStartFrame * 1_000 / timing.sampleRate,
                    timing.wordEndFrame * 1_000 / timing.sampleRate
                )
                state = clip.state
            }
        }
        audio.speak(clip.suffix, complete = {
            if (ticket == generation) {
                generation++
                clip.finish()
                state = clip.state
                releaseLater()
            }
        }, error = { if (ticket == generation) fail() })
    }

    private fun updateClock(route: VoiceHighlightOutput, clip: VoiceHighlightTimeline) {
        // Android's offline speech fallback reports utterance and range callbacks, but no PCM clock.
        val native = route.native
        val elapsed = native?.presentedAudioMs ?: (SystemClock.elapsedRealtime() - startedAt)
        clip.observe(elapsed, native?.renderedDurationMs, native?.outputLevel?.value)
        state = clip.state
    }

    private fun blocked() {
        if (!environment.permitted(false) || !foreground()) return stop()
        fail()
    }

    private fun fail() {
        retire()
        closeOutput()
        timeline?.let { clip ->
            clip.pause()
            state = clip.state
        }
        val busy = environment.busy()
        val message = if (busy) "Voice is busy. Tap play to try again." else "Audio unavailable. Check your voice settings or read the highlight."
        state = state.copy(playing = false, preparing = false, busy = busy, error = message.takeIf { timeline != null }, level = null)
    }
}
