# Pocket caption and diagnostic repair — December 4, 2026

## Evidence and scope

The private user-supplied JSONL capture identifies Android 0.9.66.19 (153),
commit `d11f1a2fe89a486498a87df116b8ab29b2fcebdc`. Implementation started from
PR #2651 at `4d7ca9a2cfb129bb478052757771f3febd7afee0`. The raw log, reply text,
audio, endpoint addresses and credentials are not included in this change.
The repair incorporates the four concurrent upstream commits through
`a484800d80dab3d0bb0434a8092b274221420b13` and preserves their saved-page fixes.

The export has 2,224 records: 2,221 uniquely identified events, two duplicate
reference batches and one summary. Its 234 observed-failure records and 188
counted incidents are not counts of independently diagnosed software defects.
The retained long Pocket playback is still active when the capture ends.

| Observation | Source lines | Disposition |
| --- | --- | --- |
| Pocket Multilingual CPU reaches READY | 1927 | Acoustic analysis is active; this is not evidence of a missing download. The log does not independently verify the installed package manifest. |
| First acoustic window returns four words, all expired; zero scheduled | 2078 | Move bounded analysis handoff ahead of playback queue waits, after source/frame mapping. Expired words remain expired. |
| Next 16 windows reject the audio/text match | 2079–2221 | Carry the copied neighboring-audio context into explicitly bounded native edge states. |
| Three microphone attempts, no PCM, terminal failure code absent | 1819–1832 | Retain unresolved capture failure until actual replacement PCM arrives. |
| Benchmark generic JSON request rejected by Azure | 160–161 | Use JSON-object response mode for the exact unconstrained object contract. |
| Repeated forced discovery on unchanged MCP connections | 172 discovery diagnostics, 79 acquisition failures | Automatic inventory reconciliation preserves transport quarantine and backoff; explicit refresh remains available. |
| Repository warmup continues during voice activity | 21 worker starts | Defer background indexing during active playback, native work and microphone ownership. |

## Caption corrections

### Preserve generated-audio lead

The Pocket wrapper previously copied audio for analysis after its downstream PCM
callback returned. The output callback can wait for queue space. This used up
part of the available generated-audio lead before optional alignment could start.

`VoicePcmChunk.onTimelineAccepted` provides a bounded handoff after the output has
validated the PCM, recorded frame transformations and appended caption source
ranges. Both fixed-text and incremental-text consumers invoke it before
`queuePcm`. The wrapper uses one invocation guard and retains a fallback for
consumers without that handoff. It also starts exact-PCM replay verification at
this boundary. Analysis stays on its own worker and obeys existing memory,
generation, cancellation and speech-reserve admission.

This does not slow the speaker, add silence, replay heard words, or use synthesis
completion as a playback clock. Acoustic results still must arrive while their
audio interval is useful. Very short/cold speech can finish before analysis;
physical-device timing remains to be measured.

### Explain neighboring speech without weakening the target

Streaming capture includes bounded leading/trailing PCM to tolerate estimated
SDK word boundaries. The previous globally constrained CTC path required that
neighboring speech to be either the target words or blank. The copied context
and target text therefore described different scopes.

Capture now supplies exact leading/trailing context frame counts through the
worker, Kotlin aligner and JNI. Only those declared edge intervals permit
neighboring emissions. Interior words, every target token, original-frame
projection and confidence thresholds remain enforced. Repeated complete targets
in discarded edges remain ambiguous and are rejected. Whole-utterance `align`
continues with zero context and its strict contract. Invalid/all-context windows
are rejected before native inference. The alignment runtime identity changes so
earlier timing qualification cannot qualify these semantics.

Diagnostics preserve existing event names while adding the selected backend and
window bounds. Elapsed alignment time is explicitly labelled as cumulative for
the attempt.

## Other repairs

- An unresolved recorder-recovery failure survives replacement-recorder creation.
  Actual captured or drained PCM clears it. Ending an unrecovered silent turn
  reports the microphone cause and does not finalize an empty decoder into an
  apparently successful transcript. Explicit cancellation retains its own outcome.
- Background warmup observes voice activity outside the coroutine inference
  scheduler. Advisory playback leases include actual synthesis and audio-worker
  retirement after Stop. They do not grant audio, model or microphone permission.
- The exact unconstrained `{"type":"object"}` OpenRouter contract becomes
  `{"type":"json_object"}`. Named/strict schemas and constrained objects retain
  their original contracts, and benchmark answer validation remains required.
- Automatic tool-inventory initialization no longer forces MCP rediscovery.
  Revision-bound configuration failures and connection backoff are respected.
  Explicit user refresh and a genuinely changed saved connection still retry.

## Investigated conditions requiring separate evidence

The two blocked GitHub reviews retain their receipts but lack verified comparison
prerequisites. The capture omits the original request and detailed comparison
checkpoint, so it cannot establish an erroneous baseline selection. The review
guard is retained. Its concrete baseline/PR selection action now survives
acceptance publication and terminal/issue diagnostics instead of being replaced
by a generic comparison-evidence action. Three tool-schema budget warnings describe capacity omissions,
not proof that omitted tools were called or that all tool capabilities failed.

Unavailable MCP services, unsupported server discovery/response-ID contracts,
Gateway transport failures, DNS failures and the selected model not being loaded
remain external configuration/runtime conditions. Preventing retry churn does
not establish that those services are repaired or available.

The historical OS resource-usage termination belongs to a different process and
time from the later ASUS framework finalizer exception. Native FastRPC warnings,
ordinary prewarm cancellation and optional Android service messages do not by
themselves establish a failed inference. The observed 489 ms frame and heavy
allocation/CPU window justify reducing contention, but do not prove one cause
for every stall.

## Verification

The native CTC regression suite exercises contextual edge speech, exact frame
projection, undeclared/interior mismatches, repeated-word ambiguity, silence,
invalid context and the retained exhaustive path oracle. JVM regression sources
cover actual output-queue handoff, cancellation/retirement, microphone recovery,
warmup deferral, serialized provider response format and actual MCP transport
cache/backoff behavior.

The task checkpoint records executed checks and outstanding qualification. Local
Gradle execution cannot download its required distribution under the available
network policy; JVM/Android tests therefore require the updated PR's hosted
checks. Host/native checks do not establish handset acoustic accuracy, speech
latency, GPU/NPU placement, thermals or battery behavior.

Observed after upstream integration: canonical host validation completed 1,206
tests, with 1,199 passing and seven environment skips; the 23 alignment Python
tests are included in that total. The strict native CTC and UBSan runs passed. The production Java
bridge and JNI integration harness compiled using the installed `jdk.compiler`
module. Full JNI model execution and Kotlin/Robolectric tests remain pending.
