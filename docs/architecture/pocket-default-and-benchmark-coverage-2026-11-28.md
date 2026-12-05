# Pocket default and voice benchmark follow-up

## Scope and evidence

The cancelled build-153 campaign showed fast Pocket first-PCM production while
its device playback, interruption and speed trials remained pending. Native HTP
repeatedly prepared five token shapes, exceeding its previous residency budget;
the same context working set exceeded the previous disk budget. Those observations
motivate the changes below. They do not establish the performance of the changed
runtime or qualify the new accelerator paths on a physical phone.

## Default and accelerator selection

New or invalid backend preferences select English Pocket CPU. Existing valid
preferences remain authoritative. First-launch setup installs Moonshine, English
Pocket and the selected native Kokoro model through the existing resumable bundle
owner. The one-time installation marker is retained, including explicit cancellation.

`POCKET_GPU` and `POCKET_NPU` use a distinct LiteRT CompiledModel adapter, not a
delegate flag applied to the CPU-only MediaPipe task. Their shared English graph
pack is pinned to publisher revision `e0e68d4fb79feb529d7d0f8d0bbfad8d15a18a1e`,
with individual sizes and SHA-256 digests in `PocketCompiledSpeechCatalog`.
The upstream tokenizer has its own pinned revision and digest. Downloads retain
the existing atomic installation, integrity checks, cancellation and model leases.

Both choices request acceleration for the autoregressive language model and
waveform decoder; the decoder transformer explicitly runs on CPU. LiteRT 2.4.1
opens the graphs, and the Qualcomm route uses the matching LiteRT compiler and
dispatch libraries with the existing QNN 2.52 runtime prerequisites. Selection or
successful audio does not prove that every graph or operator ran on the requested
processor. The report keeps the requested delegate separate from an unknown
observed provider. Unsupported compilation remains an explicit failure.

The adapter emits newly decoded PCM during autoregressive generation. It accepts
complete phrases; it does not claim an SDK append-text API. Existing phrase
scheduling, bounded PCM backpressure, tempo processing, cancellation and owner
retirement remain in control. These graphs provide no word timestamps; the
separate caption aligner below can derive English word timing from generated
audio. All Pocket routes also supply whole-phrase cues tied to their actual PCM.
The compiled pack has its own
voice preference and English synthesis profile. It is never substituted for a
multilingual Pocket artifact in a benchmark.

## Caption synchronization

Pocket CPU, multilingual and compiled routes preserve native speech boundaries. Captions never disable the SDK's incremental input, wait for timestamps before releasing PCM, or restart synthesis every eight words. Native SDK word estimates reach the presentation queue as they arrive. Cue-less compiled output uses a whole-phrase cue tied to emitted audio until a valid acoustic refinement arrives. The presented-audio clock controls highlights; caption work never controls AudioTrack pause, resume or buffering.

CPU English and compiled Pocket use the existing Moonshine 0.1.6 runtime with an independently
installed English attention decoder when captions are requested. The model pack
is 77,748,675 bytes and reuses verified microphone-recognition assets under a
lease when available; the additional decoder is 32,515,016 bytes. Installation is
explicit in CPU caption settings or alongside the compiled speech pack. It does not modify the microphone
recognizer's installation or initiate a download during playback.

A rolling eight-second analysis copy follows emitted post-tempo PCM. A separate CPU worker aligns bounded known-source windows; it has one running and one pending job, observed memory admission and its own native-session gate. It cannot block speech inference or queueing. Slow analysis drops obsolete metadata work while preserving every original PCM sample. Cancellation invalidates the original attempt, and model close retains native leases until the worker returns.

English results retain `ASR_ALIGNMENT` provenance; the separately installed multilingual CTC pack supplies `FORCED_ALIGNMENT`. Valid results update current/future word intervals through the same trimming and source projections. Completed words never reappear, and native-duration cues remain authoritative. Unavailable or rejected analysis retains original SDK estimates or whole-phrase timing without manufactured word durations.

Acoustic refinements may arrive after a word has played and are then omitted from visible replay. SDK estimates, native durations, ASR/forced alignment and provisional synthesis segments remain distinct in benchmark exports. Source coverage, host continuity regressions and playback-clock consistency do not establish physical-device audible synchronization or annotated acoustic accuracy. See [the multilingual alignment guide](pocket-multilingual-acoustic-alignment.md) for lifecycle and measurement details.

## Benchmark completeness and recognition recovery

Quick engine measurements are followed immediately by Pocket/LiteRT cold device
playback, cancellation and recovery, and 0.75×, 1.25×, 1.5× and 2× playback checks.
The exhaustive native, language and sustained sweeps remain in the campaign after
this early coverage. Compiled accelerator experiments cannot delay the initial
Pocket CPU checks.

Every probe has an explicit scope. Dictionary mapping and cue-order checks do not
claim acoustic alignment or pronunciation quality. Stage coverage counts are
separate from pass/fail outcomes; unavailable, interrupted and pending work remains
visible. Partial exports retain completed observations and explain missing samples.

An Android recognition support timeout retires its client and permits one fresh
on-device retry within the original overall deadline. A timeout never counts as
language support, and no late callback can reopen a retired microphone owner.

## Native HTP residency

Compact HTP may retain five exact token shapes only when current free memory is at
least 4 GiB. Lower headroom reduces residency, and unknown headroom retains only the
active shape. The existing 2 GiB estimated cache ceiling and 512 MiB free reserve
remain effective. The context disk budget is 1 GiB, with the existing six-entry,
256 MiB per-entry, identity, digest, storage and atomic-publication bounds.

The native runtime identity changes to invalidate prior qualification and context
receipts. Host regressions cover the observed five-shape working set and disk
eviction pattern. These are cache-behavior tests, not physical HTP speed or memory
qualification. The existing CPU-reference accelerator audio checks remain required.

## Full-turn latency and diagnostic compatibility

`speech_end_to_answer_audio` starts at the detector's retained audio boundary and
ends at the first answer observed by the playback-head or audio-timestamp clock.
It requires the same captured turn's accepted request. A capture can contribute
once; replay, retries, acknowledgment cues, stale callbacks and privacy resets
cannot borrow that boundary. Draft review and request queuing remain included.
An Android utterance-start callback alone cannot qualify a presentation sample.

The dashboard and export report the measure only after a complete sample exists.
It is not microphone-to-speaker loopback latency. CPU/GPU/NPU utilization, energy,
human pronunciation quality and physical accelerator placement remain unknown
unless independently measured.

Compiled Pocket and the new Pocket installation wire values require
`VOICE_POCKET_COMPILED_EVIDENCE_V1`. Older report receivers cannot silently accept
unsupported enum values. The local engine family is `COMPILED_POCKET`, while the
observed execution-provider vocabulary remains unchanged.

## Release qualification

The task checkpoint records the exact base, implementation, verification and
publication receipts. Focused host tests do not replace the exact-head Android,
native, dependency, package and aggregate required checks. The draft PR must be
green at its current head before merge, and publication must satisfy the main
commit's release gates. Physical Pocket GPU/NPU performance is still unqualified.
