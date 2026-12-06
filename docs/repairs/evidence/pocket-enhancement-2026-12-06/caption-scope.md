# Pocket final caption coalescing: host evidence

Base: `a55cedeaccaecaee49dff6c6c5951d7543e5c845` on
`feature/windows-native-benchmark-kit`. The receipts bind the compiled working
sources to SHA-256 hashes. No commit, push, or device qualification is implied.

## Reproduced behavior and change

For the three-sentence fixture `One. Two. Three.`, one running alignment was held
while the producer emitted all 78,000 PCM frames and returned. The existing queue
then ran both waiting partials before its complete-source refinement:
`One.`, `Two.`, `Three.`, complete source.

The worker now chooses a capture-authorized complete-source request before the
pending partials with the same per-produce owner. It retains ordinary submission
order and oldest-copy eviction, including when the next phrase arrives at a full
queue. It does not interrupt running native work. Only after a nonempty accepted
final result has been delivered does it remove and zero that owner's remaining
pending copies, without sending a misleading backlog callback. Rejection, native
failure, an empty result, and reserve-yield retain available partial fallback work.

The accepted fixture changes from four alignment calls and 180,000 analyzed input
frames to two calls and 108,000 input frames. These are controlled request counts,
not measured CPU savings, device latency, or acoustic accuracy. The producer PCM
and source text remain exact, and the producer returns before the held native
operation is released. The existing one-running/at-most-three-pending bound,
speech reserve admission, native gate, and bounded terminal retry remain in force.

`pocket-playback-pcm-v13-final-coalescing` distinguishes this policy from earlier
capture identities. Complete-source authority still originates only from the
capture's existing sealed, untruncated source and retained PCM checks.

## Results

| Run | Compilation | Tests |
| --- | --- | --- |
| Final working source | Passed | 165 passed |
| Disabled priority/coalescing control | Passed | 7 expected failures among 15 cases |

The seven new regression methods cover actual wrapper completion, rejection,
native failure, empty final results, exact owner identity, saturated queue arrival
of a new phrase, reserve yield, cancellation, and replay. Existing caption capture,
worker, native ownership, UTF-8 mapping, fallback, playback clock, pause/trim,
replay, and forced-alignment validation tests also run in the current-source suite.

The initial full test run exposed a fixture synchronization error: its fake
aligner does not enter a native gate, so a READY phase alone could precede its
callback completion. The final fixture waits for actual callbacks and owned-copy
erasure. The recorded final source run has no source hash mismatches.

## Scope and ports

The harness compiles whole current production capture, worker, gate, wrapper,
replay, frame mapping, caption queue, pause/clock, and forced-alignment source and
validation code. It also compiles the production Java forced-alignment contract.
The `VoicePhraseEngine`, language identity, and presentation state are exact
source excerpts. Receipt fields identify each compiled source, excerpt, boundary
port, and publisher-verified cached toolchain jar.

Android model-store acquisition, legacy Moonshine JNI loading, unrelated native
speech APIs, and unused recognition state types are explicit host ports. Controlled
native callbacks test scheduling, ownership, validation, and failure handling.
No real CTC model, Ktor/network path, Android lifecycle, AudioTrack, physical
speaker synchronization, or annotated acoustic accuracy was executed here.

The control changes only scratch copies of the worker's two new policy guards.
The same final tests compile before their expected failures; the checkout is
never restored or changed by a control run. No binaries are retained in this
evidence directory.

## Reproduction

Use the cached jars whose digests match `gradle/verification-metadata.xml`:

```bash
POCKET_HOST_TOOLS=/path/to/verified/kotlin-host \
POCKET_HOST_WORKSPACE=/tmp/pocket-enhancement-current \
python docs/repairs/evidence/pocket-enhancement-2026-12-06/caption-host.py
```

Run the compiled behavior control in a separate output directory:

```bash
POCKET_BEHAVIOR_CONTROL=1 \
POCKET_HOST_TOOLS=/path/to/verified/kotlin-host \
POCKET_HOST_WORKSPACE=/tmp/pocket-enhancement-control \
python docs/repairs/evidence/pocket-enhancement-2026-12-06/caption-host.py \
  PocketCaptionCompletionTest PocketCaptionCoalescingTest
```

The positive run should exit zero. The control should compile successfully and
exit nonzero from JUnit with the seven documented regressions.
