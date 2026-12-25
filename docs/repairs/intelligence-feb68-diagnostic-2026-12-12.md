# Intelligence repair from the December 12 partial diagnostics

## Problem

The supplied retained capture from app 0.9.66.19 build 153, source
`464bd622294f87aff06b2cc7b12c996f615d84fb`, contains a blocked GitHub conformance
run, two caught diagnostic-resume exceptions, memory-pressure recovery failures,
and four app-assisted search runs rejected before dispatch with a zero-byte
result allowance. The conformance run retained 100 logical receipts and still
had 156 of 256 calls available. Its immediate stop was graph candidate admission,
not call-count exhaustion. An older failed remote read was incorrectly reported
as the cause of that later stop.

This repair was prepared from `124313d34166f34986b551b5c84bfe904957978f` on the
existing `feature/windows-native-benchmark-kit` draft PR. Concurrent work must
remain in the branch. No raw conversation, connection address, credential, or
private diagnostic payload is checked in.

## Changes

- Preserve exact graph action schemas and PR head assertions during projection.
- Give newly acquired, already admitted graph preparation one execution priority
  slot. Reacquire a displaced schema only once per proven operational progress;
  graph indexing remains nonreplayable and its reconciliation owner is unchanged.
- Complete issue dependency/dependent and milestone read recipes using observed,
  correctly typed selectors. Report milestone-specific prerequisites.
- Permit same-connection compact/full PR read facades to share observed selectors
  and newer revision headers, while retaining original retry identity and limits.
- Distinguish ordinary current-profile participant metadata from research-owned
  memory waits. Keep authority, journal, deadline and uncertain-outcome checks.
- Preserve typed memory-wait refusal/persistence state in terminal diagnostics,
  and distinguish the current stopping reason from historical failed receipts.
- Reserve committed diagnostic prefixes before refreshed collectors consume disk
  space. Reduced-memory mode retains the streamed 64 MiB disk allowance while
  keeping small heap buffers, record limits, integrity and explicit cap checks.
- Distinguish source-limit review from actionable retry in manifest, recovery
  session selection and offline inspection, with legacy archive compatibility.
- Fund an initially tool-free app-assisted search only from proven spare context
  headroom, after an eligible evidence-cache miss. Keep the accepted capacity,
  output and safety reserve, and use the existing one-time budget admission.

## Evidence boundaries

The archive SHA-256 is
`ca763a2f9bdba210f637133417414962ac080336936e564e16d0c363416118cc`.
All 20 section hashes/byte counts and complete chunked record hashes validate.
The manifest reports 90% section completion, not 90% task success or complete
history. Protected source omissions and missing model invocation history remain
explicit; they are not reconstructed or interpreted as zero model calls.

The captured suite reports 28 of 73 applicable capabilities passed, one failed,
11 blocked, seven inconclusive and 26 partial, with 69 excluded operations.
Those original results do not become passes merely because this source patch
exists. The newer branch already contains bounded pagination restart; its host
tests are executed separately without claiming a new pagination implementation.

Observed Gateway timeouts need actual network qualification. Heap pressure,
inter-tool delay and frame stalls require device traces before assigning all
latency to a particular component. The specific old memory-wait refusal reason
was absent, so linking that occurrence to the repaired ownership defect remains
an inference.

## Validation

Final source-bound receipts and the task checkpoint accompany this change.
The focused runners compile whole changed owners with native schema/validation
declarations and explicit excluded boundaries. They include positive and
negative authorization, resource identity, revision, cursor and capacity cases.
Immutable original-owner negative controls reproduce the corrected defects.

The canonical fast gate, pinned Kotlin formatting, secret checks, generated
inventory freshness and focused suites are required before delivery. Full
Android compilation remains subject to the unchanged 8,960 MiB verified memory
guard. Room/journal wake behavior, full catalog integration, final checklist
rendering, live GitHub conformance, device memory recovery and private Gateway
reachability are separate qualification gates. No APK installation, main merge,
release publication or device performance pass is implied by host validation.

### Recorded local result

184 focused JVM tests passed. The canonical fast gate passed with 1,540 Python tests run (9 skipped), generated-reference and policy checks, secret scan, regex and resource validation. All 32 changed Kotlin files pass pinned ktlint 1.3.1. See [qualification](evidence/intelligence-feb68-2026-12-12/qualification.json) for source bindings, negative controls and excluded integration boundaries.

## Follow-up: progress evaluation and delivery qualification

Continuation from published commit `65f6f5a98e7c847a895f1412c69b4119af2dc812`
removes two instances of repeated work within a single GitHub checkpoint:

- Integration progress reuses the requirements already evaluated in its newly
  constructed checklist, using the same immutable receipts, task, tool catalog
  and fixture preflight. The ordinary task assessment and final receipt epoch
  and digest guards remain unchanged.
- The checklist computes its authorized catalog once for its direct catalog and
  conformance projections. Independent nested acceptance assessments remain
  independent. Each later progress update evaluates its current inputs anew.

Three regressions in `GitHubCheckpointCompactionTest` cover evaluation counts,
fresh assessment after receipt and authorization changes, stable criterion
identity and unchanged original receipts. These require the full Android JVM
test runtime; source review and formatting do not constitute their execution.

The focused app-search runner now executes three existing cache and budget
integration methods with whole `AppAssistedSearch`, `AdaptiveWebSearch` and
`ToolExecutionBudget` owners. Its unrelated Android, persistence and transport
ports are explicit and guarded. Removing the actual dispatch-preparation calls
from a generated compiler input makes the original admission-order assertion
fail. The eight reservation cases are rerun, not eight additional unique tests.

The first published head passed hosted production compilation. Its diagnostic
preflight failed because five committed JUnit logs had an extra final blank
line. This follow-up removes exactly those five newline bytes and retains the
original and normalized hashes; no assertion or executed result is changed.
The full diff from the actual PR base is checked after normalization.

Reassembled tool timestamps contain 99 between-tool intervals totaling 1,115
seconds, with a median of ten seconds. The later retained transaction timing
records start after that tool window and cannot explain it. Removing duplicate
evaluation is a source-level work reduction, not a measured handset speedup or
proof of the historical delay's cause. Follow-up receipts and exact validation
limits are retained in `followup-qualification.json` beside the original evidence.
