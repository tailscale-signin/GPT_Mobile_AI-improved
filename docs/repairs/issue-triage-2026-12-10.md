# December 10 issue backlog triage and repair tracking

Reviewed draft PR #2651 at parent `49693b8e6f14b26405702f8fd377f6aae0f76ce8` (branch `feature/windows-native-benchmark-kit`). The reports reference earlier build-153 commits and are not a test of this exact head. This register covers the 52 issue IDs observed through #3563. New reports can arrive concurrently. Duplicate closures mean consolidated tracking, not proven runtime repair. Keep each canonical issue open until its root cause has an actionable code fix or a verified explanation; do not treat a suggested fix as a completed runtime fix.

## Root-cause work queue

| Canonical | Consolidated reports | Priority | Failure | Repair / next validation |
| --- | --- | --- | --- | --- |
| #3563 | — | P0 | Claim extraction repair state invalid | Persist and validate batch repair state and original deadline; reconcile invalid saved state without replaying mutations. Distinct from timeout. |
| #3562 | — | P0 | Repository graph APP_ERROR | Preserve exact typed failure and graph query cursor; inspect exception provenance and add a bounded resume regression. |
| #3561 | — | P0 | Repository graph read deadline | Checkpoint partial graph/index traversal and resume from bounded source cursor; never report completion for partial graph. |
| #3560 | #3522 | P0 | Status observation incomplete | Collect all seven named observations against one pinned head; return explicit unavailable fields and recover remaining read slots. |
| #3559 | #3521 | P0 | Unsupported claims / expired mutable evidence | Refresh only stale receipt observations against the current revision before final evaluation; retain immutable evidence. |
| #3558 | #3555, #3553, #3518 | P0 | Claim extraction timeout | Save each validated batch, bound per-batch output, adapt remaining deadline and resume unfinished batches; preserve partial response. |
| #3557 | — | P1 | Catalog-only / names constraint rejection | Expose exact catalog-only schema branch, validate before dispatch, and generate bounded legal corrective call. |
| #3556 | #3554, #3548, #3544, #3517 | P0 | Gateway preflight connection timeout | Separate connect timeout from unsupported capability; bound retries and prefer an authorized available route, preserving job identity. |
| #3552 | #3520 | P0 | Issue pagination incomplete / source changed | Pin query and observation cutoff; restore contiguous cursor/page journal, restart changed mutable snapshots and disclose gaps. |
| #3551 | #3550, #3549 | P1 | Names schema constraint rejection | Preserve violated constraint and action shape; use advertised exact schema; test legal repair without relaxing validation. |
| #3547 | #3546, #3519 | P0 | Release pagination incomplete | Acquire missing first and intermediate pages; validate all contiguous pages and stable identities before complete result. |
| #3545 | — | P0 | Acceptance verification after extraction | Refresh stale mutable claims before publication and reserve verification budget; do not waive evidence checks. |
| #3543 | #3515 | P0 | Context pagination source changed | Restart observation when inventory changes and use pinned commit for immutable reads; preserve missing-page journal. |
| #3542 | — | P1 | Action requires exactly one name | Advertise single-name contract and repair one validated name, not a list; keep invalid multi-name calls blocked. |
| #3541 | #3538 | P0 | 4,096-token provider admission capacity | Measure full request including tool schema before dispatch; compact evidence and choose a compatible context/model or return a partial answer. |
| #3540 | #3539, #3537, #3536 | P1 | URL reader generic tool failure | This commit fixes request-scope poisoning and timeout category projection; original cause is masked in reports. Reproduce the exact failing URLs locally before claiming incident fixed. |
| #3535 | — | P0 | Replay evidence required / planning | Retain replay-safe operation binding, identify missing evidence, and resume only an admitted read or reconciliation. |
| #3534 | — | P0 | Replay evidence required / github_context | Reconcile the specific retained operation and checkpoint authority; do not auto-replay unknown mutations. |
| #3532 | — | P0 | ToolBatchCheckpoint validation interruption | Inspect saved checkpoint integrity and version at validated/read boundary; retain valid prefix and recover or present precise corruption blocker. |
| #3526 | — | P1 | Approval failure with unrecognized code | Preserve safe typed approval failure, pending approval state and explicit next action. |
| #3513 | — | P1 | Unspecified GitHub task incomplete | Retain criterion-level blockers and evidence receipt provenance; reproduce before changing completion semantics. |
| #3512 | — | P1 | Research policy revision changed | Keep saved action and require current-policy re-admission; improve resume UX, not bypass policy. |
| #3508 | — | P1 | Kokoro playback model load failure | Validate model pack and runtime before synthesis; release failed model and offer supported fallback; device retest. |
| #3504 | — | P1 | Unknown chat failure without causal code | Emit bounded application-owned cause from failed event; preserve partial answer; obtain reproducer. |
| #3503 | — | P1 | Pocket audio focus denied | Observe focus lifecycle and release ownership between sessions; retry only after actual focus becomes available; device retest. |
| #3501 | — | P1 | Dispatch policy changed during delivery | Keep completed tool receipt, revalidate delivery authority and present precise resume path; no policy bypass. |
| #3500 | — | P0 | GitHub conformance final synthesis incomplete | Schedule independent ready reads while cooldown active; checkpoint verification matrix and resume unresolved capability families. |
| #3499 | — | P1 | GitHub operation failed precheck | Classify precheck using retained DNS/operation outcome; retry only admitted read after recovery. |
| #3498 | — | P1 | GitHub transient DNS failure | Retain transport failure kind and use bounded monotonic recovery; existing candidate c6103090 needs live retry validation. |
| #3495 | — | P0 | Provider stream connection aborted | Preserve received prefix, distinguish terminal from interrupted stream, recover via authorized logical continuation, not unsafe request replay. |
| #3494 | — | P1 | Microphone capture silenced | Distinguish system mic arbitration, release stale recording session, retry on availability; do not bypass OS microphone controls. |
| #3490 | — | P1 | TLS failure | Distinguish TLS authentication/security from transient transport; preserve validation, provide verified reconnect path. |
| #3487 | — | P0 | Output continuation no progress | Track exact new text and capacity, stop repetition, retain partial answer and offer bounded continuation on a viable profile. |

## Implemented in this change

- URL reader: domain-scope refusal is request-specific; a later authorized read of the same URL is not treated as permanently missing. The negative cache uses observed HTTP status instead of matching prose and includes 410.
- Issue report projection: fixed local `TIMEOUT` maps to supported `NETWORK_TIMEOUT`; arbitrary strings remain outside the closed report vocabulary. This is a diagnostic classification fix, not evidence that all four generic URL reader reports originated from timeout.
- Regression tests cover same-URL authorization after a refused scope and exact timeout projection. Android CI/device execution remains required.

## Existing candidate changes to verify

- `46d539dd`: projected tool evidence eligibility during delivery recovery.
- `c6103090`: monotonic GitHub transport recovery cooldown.
- `0df6a854`: immutable read singleflight and route scoping.
- `98348a52`: remote reconciliation fences.
- `6378e226`: enum/constant argument validation performance, not proof of correcting the names contract.
- `15c106a1`: streamed durable transition journal and prefix verification.

Verify actual outcomes on the exact PR head, including Android CI and device-specific voice/Gateway tests. Do not weaken permissions, TLS, evidence freshness, pagination completeness, or mutation reconciliation to make reports pass.

## Follow-up repair batch

- #3557 / #3551 / #3542: explicitly local inventory aliases now handle omitted selectors and encoded arrays of exact visible names without acquiring another connection. Encoded multi-name action requests receive separate bounded schema-selection proposals, not execution or silently discarded names. The actual raw rejected argument values were redacted; this is a targeted contract repair, not a claim of device reproduction.
- #3561: phone graph read-deadline recovery now retains the same status-only recipe and source call identity in the durable receipt and the response body. Rechecking authority remains required; no index replay, mutation retry, or invented graph coverage is permitted.
- #3563: malformed same-plan claim-repair index metadata now produces a bounded typed blocker rather than an index exception, and malformed state is distinguished from an unsettled dispatch. Do not replay an unsettled extraction or reset its repair allowance. Original timed-out attempt remains subject to explicit reconciliation.
- #3564: the latest report records an explicit 1,200-second deadline, 2,940 active seconds, and no deadline renewal. Preserve this authorization/time-budget fence; a new explicit task window is required for further work.
- Added regression coverage for the new paths. CI/device validation pending.
