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

## Generated-PCM and complete-source follow-up

The historical e49 hosted native run also exercised fourteen actual Pocket-generated
recordings. Every complete recording aligned, but six short cropped contexts rejected.
The bounded known-neighbor retry exposed two further original rejections as the fixture
proceeded and left three cropped cases rejected. Those observed results are retained;
none is relabeled as an aligned crop. A fixed whole-source probe using true recording
endpoints aligned the three remaining targets, while a substituted mandatory word in
each source still rejected with empty timing arrays. Native path, word-score and
text-agreement thresholds are unchanged.

This exposed a separate production completion gap: submitting the last SDK word can
advance the source cursor before the optional acoustic worker accepts its timing.
The application now permits one final complete-source refinement at confirmed end of
input when the untruncated source has at most eight words and 128 UTF-16 code units,
fits the existing token budget, and all of its actual audio remains retained within
eight seconds. Fixed text is complete at successful synthesis completion; incremental
input requires an observed terminal null. The request uses the existing queue,
privacy context, generation guard, cancellation and sample-zeroization ownership.
It does not wait for inference in the PCM callback. An identical complete mandatory
window is not submitted twice, and failed refinement cannot erase prior verified cues.

The native receipt keeps both crop attempts and their exact scores and source bounds.
Any complete-source reconciliation is a separate, genuinely executed whole-text
mandatory alignment, at most one per eligible source. A rejected crop qualifies only
through a strict aligned complete-source result that covers its original target;
missing coverage, changed text or audio, excessive budgets and failed recovery remain
failures. This is final optional reconciliation, not proof that a cropped window or an
SDK-owned target was immediately recovered. Longer, incomplete or no-longer-retained
sources keep their existing bounded behavior.

Optional ONNX Runtime telemetry is disabled before constructing the CTC model session.
Local model replays use verified pinned inputs and a network-isolated process. The
source-bound follow-up evidence is retained with the thirty-item integration checkpoint.
Full current-head Android checks and the merged-main publication gates remain required.

### Final combined-source host replay

The final replay incorporates concurrent commits `3f1566f13` and `5bd61b526`.
Original crops retain their deliberate shifts. The latest retry probe adds a
fixed maximum 500 ms of PCM per original edge, clipped to the true source
endpoints. Added audio can contain words outside the supplied neighboring
labels, so receipts identify `CONTROLLED_BOUNDED_CONTEXT` with the exact
`FIXED_EXTRA_CONTEXT_500MS` policy. This is a stress probe, separate from
production recovery and complete-source reconciliation. Original source/target
text, mandatory spans and native score thresholds remain unchanged.

All 28 whole recordings aligned. All 54 independently transcribed public-recording
crops aligned directly without complete-source fallback. Of 50 actual Pocket
crop cases, 38 aligned initially and 47 after the bounded context probe.
The remaining 3 still report their actual rejected status. They reference
exactly 1 separate complete-source alignments, each executed once with every
source word mandatory; all 1 aligned and all 1 substituted-word controls
rejected. The result does not assert that every crop aligned.

The [qualification summary](evidence/intelligence-audit-30-2026-12-05/native-complete-source-qualification.json)
and complete observations bind the JNI, model, vocabulary, fixture identities and
source files. All 104 original attempts, including the six original CI failure
bounds and scores, remain retained. The network-isolated run reports no source
mismatch. Nineteen receipt-validator tests cover 91 subcases and deliberate
admission/source-binding disconnections. Separately, 107 focused Kotlin tests
cover the production completion path; disconnecting its final handoff compiles
and fails five new completion behaviors. These scoped host observations retain
the qualification boundaries above.
