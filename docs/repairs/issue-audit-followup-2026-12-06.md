# Issue audit and PR follow-up — 2026-12-06

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: [#2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651).
Working branch: `feature/windows-native-benchmark-kit`. Starting head:
`4743be2ff234bf3d828c6772ebaf6eb06251c590`; base `main`:
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Issue scope and closure rule

The complete live open-issue inventory at intake contained **zero issues** and
one pull request. This follow-up also examined the bodies and complete comment
threads of all **100 most recently updated closed reports, #3220–3319**. That
historical sample is not the entire issue history. No issue was reopened or
closed merely to create activity.

The user authorized action-based closure. Existing closures that document
triage, configuration guidance or related work meet that administrative rule;
they do not establish a successful device run, restored external service,
complete acceptance criteria or an exact historical replay. The newest 27
closures generally name source commits and explicit qualification limits.
Older closures more often record diagnosis or a related-PR link. The table
below preserves those distinctions.

## Repairs made in this follow-up

### 1. Keep repository status bound to its actual query

`GitHubStatusEvidence` previously allowed an empty PR list filtered by `head` or
`base` to establish repository-wide absence and review completeness.
`GitHubStatusRequest` could then reuse that narrower read and suppress the
required unfiltered first page. Different ordering could also contribute pages
to the same inventory. Missing `state` was treated as open even though the
native PR query defaults to all.

The shared predicate now requires explicit `state=open`, no branch filters,
and the canonical `created`/`desc` traversal. Omitted ordering values retain
the native defaults. Both evidence collection and prior-call reuse apply the
same predicate. Named filtered reads elsewhere remain available. Existing
status fixtures now state their intended open scope explicitly.

Eight new behavioral cases cover filtered absence, suppressed reads, unrelated
refreshes, mixed traversal ordering, absent/other states, and valid explicit or
omitted defaults. The unchanged production source fails six of those cases;
the repaired scoped status suite passes 31 tests.

### 2. Preserve outcome sentences and exact identifiers in explanations

`GitHubFinalExplanation` previously accepted shortened tokens such as `#2`
from `#2651` and `3` from `13`. Shared vocabulary also allowed the explanation
“The unit tests never failed” when the cited statement said “The unit tests
failed,” or allowed outcomes to move between subjects.

The validator now matches whole identifier/count tokens, including comma-grouped
counts, and requires a sentence containing a guarded operational outcome to
retain its complete cited sentence. Formatting normalization permits emphasis,
bullets, case and whitespace changes. Separate natural-language implications
remain possible. The input contract advances to v2 so an older accepted response
does not occupy the new grounding policy's bounded attempt. Existing evidence,
authorization, time, output and no-tools limits remain in force.

The original validator fails the two primary added regression cases; independent
review reproduced the grouped-count edge case. All 12 focused tests pass after
the repair. This is a conservative lexical integrity guard, not a general
semantic proof. A truthful paraphrase containing a guarded outcome word may be
rejected; the authoritative report remains available when an optional
explanation cannot be accepted.

### 3. Report durable memory waits without losing accepted progress

`GitHubWorkMeasurement` collapsed a durable `WAITING_FOR_MEMORY` observation into
`BLOCKED`, or into `UNASSESSED` before a verdict existed. It now reports the
actual waiting resource in saved measurements and conversation summaries.
Receipt-backed progress is retained, including the tested 3-of-7 case.
Cancellation, interruption, failure and changed authority retain precedence
over stale waiting observations. No retry, replay or completion permission is
added. The original projection fails two of three new tests; all three pass
with the correction.

### 4. Repair two caption test races that failed hosted CI

The production worker legitimately prioritizes complete-source alignment and
retains partial work when that final attempt is rejected. Two tests assumed a
particular scheduling order or polled a transient diagnostic status.

- `PocketCaptionConfigurationTest` now observes rolling alignment while the
  source is open, then separately checks final alignment after close. Both
  retain all 12,000 PCM frames; the assertions distinguish 6,000 rolling
  trailing-context frames from zero final trailing-context frames. Both cue
  boundaries and exactly two alignment calls are checked.
- `PocketCaptionCompletionTest` synchronizes explicit worker milestones. It
  checks that only observed end-of-input permits final alignment, checks the
  final call count and partial/final/partial ordering, and observes both
  retained partial callbacks after final rejection.

The failed [unit/heap job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47670540604/job/146162116484)
ran 2,709 tests with one failure and one skip. The failed
[release validation](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47670540761/job/146149145170)
and [preview](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47670540442/job/146148371120)
each ran 18,837 tests with one failure and seven skips. Aggregate and missing
coverage failures followed the failed suites. This follow-up changes the test
synchronization, with no production voice, CI, memory-limit or gate changes.

The existing scoped caption host suite passes 77 tests. The end-of-input case
also passes 20 repeated executions, and the exact configuration regression
passes separately against the whole production configuration/capture/worker/
wrapper. The configuration host uses explicit Android/native boundary stubs and
a preloaded verified ByteBuddy agent because self-attachment is unavailable.

## Verification boundaries

- Baseline canonical `bash scripts/validate-local.sh fast`: 1,276 tests ran,
  seven skipped; policy, reference, dependency, secret, regex and resource
  checks passed. Final integrated validation is recorded in the task receipt.
- Targeted Kotlin/JUnit execution uses checksum-verified compiler and runtime
  dependencies. The focused source owners compile; narrow unrelated ports and
  slices are named in the validation receipt.
- Full Android/JUnit/Room/runner execution and current-head hosted gates remain
  separate from the portable host results. This editing host has a Java 21 runtime but no Android
  SDK or `javac` toolchain. No device, CTC model, accelerator, external network,
  gateway, release or merge qualification is inferred.
- The release-scope record adds exact new repair/test/evidence paths and this
  change description. Its base, version, qualification, required workflows,
  limitations and enforcement are retained.

## Audited report families

| Error family | Count | Issues | Qualification limit |
|---|---:|---|---|
| TOOL_BUDGET_EXHAUSTED | 1 | #3220 | Admission respected the result-byte ceiling; configured external search success is unobserved. |
| REQUIRED_TOOL_CAPABILITY_UNAVAILABLE | 2 | #3221, #3278 | Closure is configuration triage; no formerly unavailable tool execution is proven. |
| REPOSITORY_GRAPH_UNAVAILABLE | 5 | #3222, #3232, #3234, #3235, #3236 | Transport/HTTP rejection remains external qualification; no graph success is inferred. |
| GITHUB_TASK_INCOMPLETE | 9 | #3223, #3233, #3250, #3251, #3263, #3271, #3313, #3314, #3319 | Reports span correct incomplete verdicts and repaired scheduling/recovery paths; missing criteria remain missing. |
| REPLAY_EVIDENCE_REQUIRED | 7 | #3224, #3226, #3227, #3253, #3265, #3269, #3280 | Closures identify preserved receipts and no replay authority; original payload selection is often unavailable. |
| CONTEXT_CAPACITY_EXCEEDED | 9 | #3225, #3268, #3283, #3284, #3285, #3286, #3287, #3288, #3289 | Capacity refusal is not proof of malformed provider behavior; exact route/tokenizer replay was not supplied. |
| GITHUB_PR_HEAD_CHANGED | 4 | #3228, #3244, #3245, #3248 | HTTP 200 changed-revision rejection is a guard, not network failure; re-observation is required. |
| GITHUB_TRANSIENT_NETWORK | 3 | #3229, #3230, #3231 | DNS/read retry triage does not repair or qualify the external network. |
| GITHUB_LIVE_OBSERVATION_REQUIRED | 1 | #3237 | Definitions/catalog response cannot qualify a workflow execution. |
| CHAT_FAILED | 6 | #3238, #3249, #3255, #3256, #3257, #3258 | Four captures omit causal failure classification; other captures retain unmet execution evidence. |
| GITHUB_REVIEW_COMPARISON_REQUIRED | 2 | #3239, #3317 | a55cede repairs source binding/baselines; redacted original calls do not identify exact absent prerequisite. |
| INVALID_ARGUMENTS | 5 | #3240, #3241, #3242, #3279, #3281 | No remote dispatch occurred; malformed schema/selector refusal is correct, corrected completion is unobserved. |
| GITHUB_EVIDENCE_REQUIRED | 2 | #3243, #3282 | Expired mutable evidence remains invalid; closure is not a successful refresh. |
| VOICE_PLAYBACK_FAILED | 1 | #3246 | CPU preparation plus system-TTS fallback initialization failed; exact device/model cause unavailable. |
| GITHUB_PAGINATION_INCOMPLETE | 3 | #3247, #3262, #3270 | 82342a7 repairs exact-query restart bookkeeping; the original rejection may be correct. |
| VOICE_MICROPHONE_BUSY | 6 | #3252, #3254, #3260, #3261, #3266, #3277 | 82342a7 repairs capture/route lifecycle; physical ASUS silencing/competing audio owner remains unobserved. |
| GATEWAY_CAPABILITY_UNAVAILABLE | 1 | #3259 | Connect timeout before dispatch/acceptance; no remote inference success or gateway deployment proven. |
| OUTPUT_LIMIT | 1 | #3264 | 82342a7 fixes missing diagnostic stage; reported LENGTH at allowance is an expected budget stop. |
| GITHUB_TOOL_CONTEXT_BUDGET | 1 | #3267 | Reported 32-token schema shortfall; no exact schema/device replay proves a narrower feasible projection. |
| GITHUB_RUN_INTERRUPTED | 5 | #3272, #3273, #3274, #3275, #3276 | Local resource deferral, partial evidence retained; no remote failure or device heap increase proven. |
| GITHUB_VERIFICATION_INTERNAL_ERROR | 3 | #3290, #3291, #3292 | f654afc fixes zero-evidence throw via typed incomplete publication; later repair note provides stronger evidence than original closure. |
| LOCAL_INITIALIZATION_FAILED | 1 | #3293 | 7df87635 typed missing-download/accelerator guidance; seven current-source host cases claimed, native/model success unqualified. |
| DNS_RESOLUTION_FAILED | 17 | #3294, #3295, #3296, #3297, #3298, #3299, #3300, #3301, #3302, #3303, #3304, #3305, #3306, #3307, #3308, #3311, #3312 | 7df87635 preserves DNS cause through owned history and sanitizers; external hostname/network repair not proven. |
| TOOL_FAILURE | 2 | #3309, #3310 | Same DNS cause preservation through intentional repeat cap; no bypass/new dispatch. |
| GITHUB_TASK_SOURCE_REQUIRED | 2 | #3315, #3316 | a55cede separates source binding from optional acquisition, retains immutable baseline leases and native created_at. |
| APP_ERROR | 1 | #3318 | a55cede preserves pre-invocation typed deferral; seven exact-catch host cases claimed, complete runner/device integration unqualified. |


## Historical outcomes retained

The existing #3319 closure records a bounded synthetic run reaching 6/7
requirements with 2,500 of 3,100 check observations, preserving a known failure
and an explicit continuation. It does not claim that the remaining check pages
were read. The #3315–3317 source-binding repairs and #3318 typed deferral repair
already exist in `a55cede`; this work does not duplicate them. DNS diagnostics
preserve a causal classification but cannot by themselves restore a hostname
or service. Device and live integration follow-ups remain qualification work.
