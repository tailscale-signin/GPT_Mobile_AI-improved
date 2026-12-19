# Voice options, microphone readiness and activity appearance

Voice mode keeps recognition, playback and presentation as separate owners. These
options extend the uninterrupted-caption path without giving captions control of
audio delivery. The implementation and scoped validation are recorded in
[`voice-options-and-readiness-2026-11-28-task.json`](../repairs/voice-options-and-readiness-2026-11-28-task.json).
The caption-contention follow-up and settings redesign are recorded in
[`pocket-flow-and-voice-settings-2026-11-28-task.json`](../repairs/pocket-flow-and-voice-settings-2026-11-28-task.json).

## Settings and captions

Settings use three tabs: **Voice** contains voice, output, preview, rate, volume,
listening and conversation choices; **Languages** contains reply and translation
languages, recognition language and pronunciation; **Setup** contains engines,
model packs and recognition configuration. Processing, timing and diagnostics
are collapsed under **Advanced**. Each tab retains its own scroll position while
settings are open and through configuration restoration. Opening settings starts
on Voice. Inline selectors replace duplicate voice controls and the settings-only
audio-route dialog. Welcome, settings and model cards use explicit theme surface
and content-color pairs.

The themed caption button at the lower left, beside Text chat, shares the saved
spoken-reply caption preference with settings. Disabling it hides assistant speech
captions and cancels optional alignment without stopping playback or listening.
Recognition text, translation-source text and text-only assistant replies remain
visible. The last translated reply is retained across hiding and showing captions.
Enabling captions again restores display; optional alignment resumes with the next
synthesis owner.

## Speech volume and rate

Voice options save a speech-volume setting from 0% to 200%, initially 100%.
The setting is independent of Android's device volume. The local/Gateway output
worker applies gain immediately before writing PCM to `AudioTrack`, in bounded
20 ms blocks with a 10 ms gain ramp. Soft limiting keeps boosted finite samples
inside the output range. Neutral gain preserves valid source PCM exactly.

Gain changes neither frame count nor sample rate. Synthesis, trimming, caption
source ranges and presentation-clock ownership stay in the original time domain.
Background acoustic alignment analyzes the pre-gain source PCM; user gain changes
the output amplitude only. Changing volume does not restart synthesis or playback.

Android system TTS receives its supported 0–100% per-utterance volume when speech
is queued. Its already-queued speech cannot receive live gain, and the platform
API does not provide gain above 100%. The options explain that boundary.

Fresh, invalid and reset speech-rate settings use 1.00x. Explicit finite saved
rates remain preserved within the supported range; upgrading does not silently
reset a user's selected rate.

## Recognition defaults and processor selection

Nemotron 3.5 ASR Streaming 0.6B is the initial recognition model for both first-run
language presets and unspecified model selections. Existing explicit model and
processor choices remain valid. Automatic placement selects one processor before
capture: NPU on a supported device/runtime, CPU otherwise. It never selects GPU.

The current NPU catalog contains the SM8750/HTP79 Nemotron export. Selection checks
the exact supported SoC and trusted prepared QNN libraries. A missing model pack
is an installation requirement, not a reason to silently choose another processor.
First-run setup shows the selected route and its complete download size before
acceptance, then journals the exact recognition and speech plan. Only that one
recognition pack is installed; an NPU plan does not download a CPU recovery pack.

NPU initialization or execution errors remain errors on the selected NPU route.
There is no automatic NPU-to-CPU retry or captured-audio replay on another engine.
A hardware name or successful capability probe does not establish observed NPU
execution. Suspended processor checks are discarded when the selection is
cancelled, replaced or left; a late result cannot reconfigure the session or start
a model download. Accepted pending setup plans retain their original identity
across restart and do not silently change processor during reconciliation.

## Earlier microphone capture

Once permission, microphone ownership, verified assets and the native ownership
gate are admitted, the recorder starts before cold decoder model initialization.
This lets the first words be collected while recognition prepares. The startup
queue holds at most 30 seconds of mono 16 kHz audio, then returns to the normal
four-second queue budget after its initial backlog drains. Overflow is an explicit
failure rather than dropped or unbounded audio.

The silence deadline begins only when both recording and decoding are ready.
Model loading is not classified as user silence. The existing turn deadline,
cancellation, recorder release, installation leases and retirement barriers remain
in force. Finishing capture during loading preserves both interruption pre-roll
and newly recorded audio for finalization; cancellation discards the turn.

Preparing the optional microphone sound no longer gates capture admission. If the
sound is unavailable at the admitted start, capture proceeds without scheduling
a delayed sound. A cue that actually plays retains its existing 150 ms local
input mask to avoid recognizing the sound itself. Routine startup uses a neutral
preparation status; actionable permission, device and ownership failures remain
visible.

## Activity appearance

The voice canvas and central text are grayscale while idle, reviewing, stopped or
in error. Listening, microphone preparation, reply preparation and speaking use
the current theme's colors. Each activity transition fades for two seconds and
can reverse from its current intermediate color. Theme luminance and light/dark
contrast are retained in the grayscale projection, including central error text.

The microphone control shows Stop throughout capture and active reply work.
Only actual listening pulses, with 24% scale amplitude, three times the previous
8%; its 112 dp layout footprint contains the enlarged 88 dp button. The main voice
visualization responds more strongly to microphone speech and audible AI output.
The active playback route owns meter availability: local output uses measured
levels, while Android speech without a meter uses a labelled speaking activity
animation. A local null/zero meter or refill remains quiet. Its state and levels
continue to distinguish listening, speech and preparation. Reduced-motion
preferences suppress continuous animation and make color transitions immediate.

## Validation boundary

Focused JVM/Robolectric checks cover buffering, cancellation, processor ownership,
saved settings, output gain and Compose state/animation behavior with injected
native/audio boundaries. They do not establish physical microphone startup time,
speaker loudness, real NPU execution, acoustic accuracy, thermal or battery
performance. A full Android build still requires the repository's unchanged
memory admission and current-revision hosted validation.
