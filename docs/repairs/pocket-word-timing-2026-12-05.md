# Pocket word timing repair — December 5, 2026

## Scope and starting point

The user reports that Pocket word timing remains broken while the shared pack
shows installed and verified. This repair starts from PR #2651 at
`befe00e97fe8fd1916960322b7148a2ae8ec113c` and stays on that PR's branch,
`feature/windows-native-benchmark-kit`. No new handset recording was supplied
with this request. The defects below are established from current source and
focused reproductions, not a new claim about the installed phone build.

## Corrected behavior

1. **Use the same shared pack throughout English Pocket.** Both CPU and compiled
   GPU/NPU English factories now use a common caption configuration. A verified
   shared pack takes precedence; existing legacy-only English installations stay
   usable. Multilingual Pocket retains its shared-pack requirement. Installation
   and removal change the owning factory identity, including while preparation
   is pending. Compiled setup does not download a redundant legacy alignment pack
   when the shared pack is already ready. The compiled English engine declares its actual `en-US` synthesis language so the shared aligner can admit it. Caption alignment itself remains CPU.

2. **Keep surrounding audio for shared English alignment.** Previously the CPU
   factory selected the shared CTC model but supplied zero acoustic context for
   English. Shared English now receives the same bounded surrounding PCM and
   pending-window capacity as multilingual speech. Estimated SDK boundaries no
   longer become exact audio cuts simply because the synthesis language is English.

3. **Explain known neighboring words in rolling audio.** A capture window carries
   exact UTF-8 source offsets, its mandatory target words, and a bounded known-text
   neighborhood. Native CTC may start or end partway through those neighboring
   words; it must still match every complete target word in order. It returns cues
   only for the target. Wrong text, repeated ambiguous targets, silence, clipped
   target boundaries and invalid source/frame coordinates remain rejected.

4. **Recover when estimated SDK timings drift.** Accepted acoustic endings adjust
   subsequent search windows by at most one second. A rejected window expands
   only the copied search context to at most half a second per edge. Stale,
   out-of-order and estimated cues cannot establish an acoustic anchor. When an
   anchor's audio has left the rolling buffer, capture reacquires near fresh
   source and audio. End-of-input tails use the same correction, including when
   the SDK omitted a final word. These operations choose where to analyze; they
   never manufacture word timestamps or alter playback samples.

5. **Deliver corrections to the live playback owner.** Updates are scoped to the
   mandatory target, leaving neighboring captions intact. All factories that
   actually select acoustic timing can refine an estimated source position and
   participate in optional idle preparation. Replies that have stopped cannot
   publish later cues. The worker retains current cancellation, speech-reserve,
   memory-admission and confirmed-native-retirement rules. A speech-reserve yield retains a healthy newly loaded model for the next window; true cancellation or supersession still retires that owner.

6. **Invalidate incompatible benchmark reuse.** Native/source and capture
   implementation identities change with these semantics. Compiled Pocket
   continuation signatures now include the shared pack's verified availability
   and implementation, just as CPU Pocket already did. Pack-file verification
   remains separate from observed live timing and hardware placement.

## Continuity and ownership

The original synthesis call, incremental text flow and emitted PCM stay intact.
Capture copies at most eight seconds per analysis window and keeps its existing
rolling retention bounds; compiled complete-phrase retention remains separately
bounded. Four central source words leave room for known neighbors within the
existing eight-word and 128-character native request limit. Analysis never
withholds a speech packet or waits in the PCM callback for native inference.

Known-source work uses the existing cancellable native-entry gate. The worker
rechecks speech priority when it actually enters native code, cancels optional
inference when speech reserve is low, and retains the model lease until native
work and destruction have returned. Privacy context and playback generation
still belong to each request. No audio, caption text or credential is added to
the public repair evidence.

## Validation and limits

The task checkpoint and source-bound receipts in
`docs/repairs/evidence/pocket-word-timing-2026-12-05/` record the executed checks.
They distinguish pure Kotlin behavior, controlled platform/native boundaries,
actual CPU JNI/model inference, repository checks and hosted Android tests.

The real model suite includes all 14 independently transcribed public recordings
across seven languages, 54 rolling known-source crops with both early and late
edge perturbations, and retained mismatch/cancellation/resampling controls.
The CTC oracle includes exhaustive path comparisons; a compiling control that
restores the old mandatory-prefix behavior fails the new partial-neighbor case.
These are acoustic acceptance and source-coordinate tests, not human-annotated
boundary-accuracy or physical phone latency measurements.

This environment cannot download its required Gradle 9.8.0 distribution, so the
full Android build and Robolectric application integration remain hosted checks.
No physical phone playback, GPU/NPU placement, battery, thermal or flawless timing
claim is made. No pack redownload is required by this code change because the
verified model and vocabulary files are unchanged.
