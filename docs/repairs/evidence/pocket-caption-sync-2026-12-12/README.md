# Pocket Caption Sync implementation evidence

These receipts record executed host checks for the new Pocket caption plugin. Each receipt records its actual compiled/tested sources and explicit boundaries. The initial checkout was `a18c4e42584bf5fe01cd420b58fe59c6886fcf03`; dirty-source hashes identify the changes under test. Root must preserve newer concurrent commits and obtain required checks on the actual pushed and merged revisions.

| Executed scope | Result |
| --- | --- |
| Caption core, playback clock, final-PCM adapter, source projection, streaming capture/worker, prefix/recovery/replay and renderer model integration | 277 JUnit tests passed |
| Complete voice session, plugin/session ownership, source projection, playback receipt/progress and lifecycle suites | 137 JUnit tests passed |
| Portable renderer, line motion, text layout and precision/completion models | 76 JUnit tests passed |
| Playback measurement, benchmark export/import and protocol compatibility | 64 JUnit tests passed |
| Architecture-owner controls and production owner checker | 29 tests passed; checker passed |
| Native CTC algorithm | 42 complete-target, 35 neighborhood and 180 prefix exhaustive oracle cases passed, with additional boundedness/repetition/anchor/cancellation controls |
| Production Java/JNI declarations and actual-model harness | Java compilation passed; real model/JNI execution was not performed locally |

Stored text logs have trailing blank lines removed to satisfy repository whitespace checks; test outcomes and receipt source fingerprints are unchanged.

Some suites overlap. Their counts must not be added to claim a distinct total.

The adapter regressions include compressed SDK estimates, late current versus expired cues, actual-written frame bounds, pause/replay/cancellation, shared visual ranges after spoken normalization, source/clock epochs, positive-offset completion tails, and malformed or cross-segment SDK hints. A hundred independently owned replay/cancel cycles are executed. Core regressions include 30 minutes and 1,800 source segments with a deliberately small source cache. The session regression exercises word B, a new reacquiring epoch, corrected word A, a phrase downgrade, a natural hold and explicit completed retention.

## Reproduction

Use cached dependency artifacts whose hashes are present in `gradle/verification-metadata.xml`. The runners reject unverified jars; none downloads dependencies or relaxes verification. Provide the tool directory explicitly.

```bash
POCKET_HOST_TOOLS=/absolute/path/to/verified-jars \
POCKET_HOST_WORKSPACE=/absolute/path/to/output/integration \
python3 scripts/validation/pocket_caption_sync_host.py

python3 scripts/validation/pocket_caption_session_host.py \
  --tools /absolute/path/to/verified-jars --output /absolute/path/to/output/session

python3 scripts/validation/pocket_caption_renderer_host.py \
  --tools /absolute/path/to/verified-jars --output /absolute/path/to/output/renderer

python3 scripts/validation/pocket_caption_benchmark_host.py \
  --tools /absolute/path/to/verified-jars --output /absolute/path/to/output/benchmark

python3 docs/repairs/evidence/pocket-caption-sync-2026-12-12/architecture/run.py
bash scripts/validate-local.sh fast
```

The native receipt records the compiler command and source fingerprints. Its actual-model harness contains partial-audio prefix controls ready for the pinned model/runtime fixture environment. Synthetic CTC scores and complete-alignment crop controls are not independently annotated acoustic ground truth.

## Qualification boundaries

Portable host checks do not compile the complete Compose/Android app, execute `AudioTrack`, load real speech/alignment models, prove an output route's latency, or measure audible word accuracy. The local full-Android memory admission was `UNKNOWN`; no local admission limit was bypassed. Required PR validation, current-main checks, certificate continuity, signed package verification and coordinated publication remain necessary.

The design's median/P95 word-error, all-audible-word pre-onset coverage and 30-minute drift targets remain independent physical measurements. This patch does not mark those targets, mainland/Azorean pronunciation, Bluetooth behavior, processor placement or battery consumption as passed. Existing scoped release disclosures remain in force.
