# Intelligence diagnostic audit and repair — December 12, 2026

## Scope

This audit compares the supplied partial diagnostic capture from Android
0.9.66.19 (153), source `7682ea00bfc2b3e5418e76ad0091a96e272fcbdc`, with
PR #2651, `feature/windows-native-benchmark-kit`, initially inspected at
`a9992a9c6b5d51e7ab4143fc7764c2984318157d`. The PR base was main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Ten commits separate the captured
application source from this initial PR head. The raw archive is not committed.

The capture contains three retained agent runs, 77 tool rows and two model
invocations. JSONL chunks, repeated projections and capture-coverage metadata
are not additional executions. All counts below refer to their stated retained
population; they do not establish complete application history.

During implementation, six concurrent commits through
`47fa173b7ece478367e5817c948b08b72634a6fa` were preserved. They contain
Gateway provider receipts, profile checks, structured edits, bounded execution,
issue intelligence, benchmark-usage validation and architecture-ledger work. Two independently executed
paging qualifications selected the same filename; both immutable results are
preserved, with this audit's run retained under a distinct historical filename.

## What failed

| Observation | Retained evidence | Interpretation and action |
| --- | --- | --- |
| Verified status report followed by a failed run | Initial run lasts 115 seconds. Its acceptance record reports seven of seven criteria verified, `COMPLETED`, and `response_delivered=true`; the agent run later says `FAILED`. | A completed native status could continue optional saved-page/model work while call budget remained. Complete from current verified receipts before that optional work. |
| Repeated saved output read after publication | Initial run reads the same saved-view cursor twice and makes a second model request after the verified report. | The early completion repair removes that unnecessary continuation when the exact accepted status criteria are already verified. It does not suppress cancellation or turn partial results into success. |
| Long GitHub conformance stall | Second run lasts 961 seconds, consumes 47 of its 256 allowed tool calls, and ends blocked. | A read interruption opens the circuit; a delayed wake meets an expired page checkpoint. The next planner is then stopped by a false GitHub authority conflict. Fix the identity comparison and reconcile saved waits against newer observations. |
| False GitHub identity change | The delayed, undispatched expired-page rejection carries a changed general dispatch-policy digest. That digest includes provider settings and document-consent generation. | Separate GitHub account/connection identity from general dispatch configuration. Continue enforcing both at their actual authority boundaries. |
| Follow-up cannot resume qualification | Third run lasts 27 seconds, makes no new tool call and reports `AUTHORIZATION_IDENTITY_CHANGED`; its single accepted request criterion remains unverified. | A fresh suite after the update can use the corrected identity scope. Existing invalidated legacy evidence is preserved and is not silently rebound. |
| Stale saved retry can replay a settled operation | Source review finds that a saved wake originally checked its own call ID but did not reconcile newer independent receipts for the same operation. Persisted rows can also have a different iteration order after restart. | Retire only the superseded wake. A newer success, refusal or cooldown owns the next decision. Preserve authority, task deadlines and uncertain-write fences. |
| Explicit stop could be overtaken by completion | Source review finds native completion precedes finalization, and a complete checkpoint could suppress even a saved `USER_STOP` reason. | Preserve explicit stop at both the early-completion and finalization boundaries while keeping ordinary budget-limit completion behavior. |
| Transport failures | Eight distinct error-level tool log events: five `GITHUB_TRANSIENT_NETWORK`, one `GITHUB_CIRCUIT_OPEN`, two pagination precheck rejections. | These are operation failures, not eight application crashes. Retain typed failure, physical-attempt and retry evidence; do not convert unanswered requests into successful reads. |
| Expired pagination recipe was not used | Workflow-runs page 2 returns `PAGINATION_CHECKPOINT_EXPIRED` and an exact native page-1 restart. | Restart support already existed in the captured source. The invalidated integration context prevented normal acquisition. Presence of the helper alone does not establish that the observed failure was fixed. |
| Discovery overhead | 24 of 77 tool rows are discovery calls (31.2%). The stalled run has 20 discovery executions totaling approximately 17 seconds. | Most requests select different action schemas; this is not 24 identical retries. Native status now uses existing exact-action pre-fit admission where the current authorized contract is available. Broader conformance action-projection overhead remains a separate measured optimization target. |
| Observed CI health was not green | The captured selected-main status contains 1,001 check runs: one failed, one running, 997 skipped and two successful. | A completed status report means the observations were retrieved, not that every check passed. This historical main snapshot is distinct from current PR checks. |
| Slow initial answer | First model request starts approximately 93 seconds into the initial run, after 27 native tool receipts. Its first text arrives 5.764 seconds after request start. | Most pre-model time is native evidence acquisition. Early native completion directly removes work after sufficient evidence; these logs do not justify attributing the whole delay to model inference. |
| Unreachable Gateway | Nine connection-timeout HTTP attempts across five operation IDs. Their summed header waits are 25,074 ms; some overlap. | Investigate local Gateway reachability and optional-probe ownership. Summed attempt time is not elapsed user latency, and a connectivity failure cannot be repaired by declaring the service ready. |
| Relevant schemas omitted under context pressure | Two `TOOL_CONTEXT_PRUNED` warnings report four and six omitted relevant schemas. | Keep required-action acquisition and bounded action discovery. These warnings do not identify a permanently unavailable tool or justify advertising the entire catalog. |
| Incomplete export | 18 of 20 stages have no reported omissions. Two stages contain five protected-payload limit projections (two latest-state, three workspace). | Projections may refer to overlapping source entities. The reported 90% is stage completion, not 90% of all history. Safe limits and redaction remain enforced. |
| Misleading export recovery | No unfinished collector cursor remains, but the old manifest recommends enabling recording and taking another capture. | Distinguish deterministic source-size limits from missing recordings and resumable collection. Explain that the same capture cannot recover oversized payloads. |
| Background indexing and frame delays | 28 continuing warmup slices plus three foreground deferrals; 50 jank observations among 2,821 frames in 20 windows, worst 240.13 ms. | The existing warmup progress guard and shared-process frame observations do not prove an infinite loop or a specific main-thread cause. Device profiling is required before changing those controls. |
| No retained fatal application evidence | No retained fatal-exception, ANR, OOM or fatal-signal marker. Nineteen runtime incidents are QNN library preparation records. | No crash is established by this archive. Hash validation does not establish QNN execution or hardware qualification. |

The initial run's retained exception chain includes `IllegalArgumentException`,
but does not retain a throw-site stack sufficient to establish its exact cause.
The patch repairs the independently demonstrated unnecessary continuation and
terminal-state weaknesses; it does not claim to identify that missing stack.
The capture also reports 112 dropped ordinary log records and zero dropped
critical records, which further limits conclusions about absent events.

## Implemented changes

### Finish a verified status from native evidence

`GitHubVerifiedSession.completeFromReceipts` now considers a status task while
call budget remains. It permits early completion only when the existing status
renderer proves the accepted criteria complete at the current evidence epoch.
The existing publisher still validates current access, source revisions,
descendant work, pending approvals and uncertain outcomes before committing the
report. Incomplete status continues collecting evidence; exhausted incomplete
work still publishes a partial outcome.

New regressions cover unused and unspecified call allowance, missing checks,
stale observations, unknown writes, revoked authority and cancellation. A real
runner regression keeps a pending saved-page cursor and makes any additional
provider/tool call fail, so full Android tests can verify that native completion
wins before optional replay.

### Admit the next native status action without a discovery round

`GitHubVerifiedSession.requiredToolAction` now proposes the exact missing
status read from the current authorized contract. It uses the existing
`AgentRunner` pre-fit admission and `ProgressiveToolCatalog` projection path.
That path fits the action into the existing schema/request budget, rechecks
current authority, and leaves execution to the usual planner and dispatcher.
The generator replans from the actually fitted schema before executing.

This allows a previously displaced status action to be restored locally when
its full current contract is already authorized. It does not retain every
catalog action, increase context limits, discover a new connection, turn a
hidden tool into a visible one or bypass disabled-tool policy. The improvement
applies to native status planning; the capture's broader conformance discovery
rounds are not all eliminated by this change. No handset latency reduction has
yet been measured.

### Preserve explicit stop through finalization

A saved `USER_STOP` now prevents native receipt completion from overtaking the
runner's stop decision. A complete integration checkpoint also retains the
explicit stop reason rather than discarding it as ordinary budget exhaustion.
The existing allowance-exhaustion path can still complete work that the last
permitted read actually verified. No cancellation is converted into permission
to execute another tool.

### Bind conformance to actual GitHub identity

`GitHubEvidenceBook` stamps a separate `github_authorization_identity_sha256`.
The selected native tool identity comes from the existing authenticated
account/connection resolution. Conflicting or missing selected-tool identities
cannot establish a current identity. `ChatRepositoryImpl` supplies this identity
without changing the current dispatch or saved-evidence guards.

`GitHubIntegrationRunContext` uses that separate identity for new suite
contexts. General provider policy and document-consent changes are still checked
at dispatch, but no longer masquerade as GitHub account changes. A real changed
GitHub identity invalidates the suite; missing or malformed identity becomes
`AUTHORIZATION_IDENTITY_UNAVAILABLE`. Legacy contexts retain their original
conservative comparison and require fresh qualification when invalidated.

### Reconcile durable retries before replay

`GitHubTransportWait` reconciles current same-operation observations before
rescheduling or dispatching a saved read. Supersession does not establish task
success: it retires an obsolete wake and leaves the newest eligible receipt to
determine the next action. Different task, repository, branch, revision,
authority or untrusted observations cannot provide this proof. Both planning
and resume use native predecessor links, with strictly ordered
observation timestamps as a fallback. Ambiguous or cyclic histories cannot
authorize a replay; restoring rows in a different order cannot replenish the
three-wake allowance. This comparison does not require longer deadlines or
additional tool capacity.

### Give accurate diagnostic recovery guidance

The new `DiagnosticCaptureRecovery` owner classifies protected source-size
omissions. `StagedDiagnosticCapture` emits
`SOURCE_LIMIT_REVIEW_REQUIRED` when completed collectors have only those
omissions. It keeps existing resume behavior for unfinished collection and
new-capture advice for genuinely missing recordings. Mixed failures retain both
explanations.

The chat export summary uses the same classification, including for compatible
older manifests. It explains what evidence remains available and why repeating
the same capture or choosing smaller memory limits will not recover an
oversized payload. No export byte, memory, privacy or redaction limit is raised.

## Evidence references

The original supplied files remain the authority for these observations:

- `manifest.json`: application evidence scope, missing stages, source-size
  omissions, resumability and memory observations.
- `runs.jsonl`: three actual `agent_runs` rows; the other three JSON records are
  table-coverage metadata.
- `invocations.jsonl`: two invocation rows; the third JSON record is coverage
  metadata. Their observed usage totals 15,249 tokens for the initial run only.
- `run-journal.jsonl`, records 655–666: verified criteria and committed report;
  records 669–690: subsequent saved-page/model activity and termination.
- `workspace.jsonl`, original record 1161: initial verified acceptance;
  original record 777: the delayed read with changed generic authorization
  digest; original record 758: saved transport wait; original record 343: the
  invalidated native checklist with the exact page-one repair still retained
  and 209 of 256 calls remaining.
- `tool-receipts.jsonl`, original records 69–70: duplicate saved-view cursor;
  records 134–135: open circuit and expired-page rejection.
- `critical-app-logs.jsonl`, records 16, 18, 20, 25, 33, 39, 41, 67: distinct
  retained tool errors; records 66 and 74: schema-pruning warnings.
- `recent-app-logs.jsonl`, records 366, 415, 857, 861, 873, 1405, 1409, 1413,
  1416: Gateway connection timeouts; record 2336: worst retained frame window.

Record numbers refer to the original archive JSONL lines, before chunk
reassembly. Cross-section records can repeat the same event. Capture intervals,
one-second tool timestamps and incomplete retained history limit timing claims.

## Validation and release boundary

The patch adds 33 native regression methods across nine test files. Eight test
classes were added to the existing early Android regression selector; the full
session class was already selected. The complete unit-suite and required
verification gates remain in place. The selector policy test was updated to
expect these additional classes without changing its failure, timeout,
uniqueness or report-preservation assertions.

| Executed validation | Result | Scope |
| --- | --- | --- |
| Diagnostic capture and export summary | 55/55 passed | Whole capture/summary owners, real ZIP writing, validation and resume; opaque authorization type is a declared port. |
| Durable transport wait | 17/17 passed | Whole wait, recovery and action-identity owners; unavailable Android/authority boundaries are declared ports. Exact prepatch control has five expected failures. |
| GitHub identity context | 11/11 passed | Whole context/journal/origin owners; seven new identity tests and four legacy compatibility tests. Exact prepatch control has six expected failures. |
| Receipt completion and explicit stop | 15/15 passed | Exact changed completion/finalization declarations; renderer, publisher, store and full runner loop are declared fixture ports. Exact prepatch control has six expected failures. |
| Status action admission and planning | 40/40 passed | Exact admission declaration plus whole status planner, evidence and schema logic; nine admission controls and 31 existing planner/pagination tests. Exact prepatch control has four expected failures. |
| Existing public diagnosis qualification | 7/7 passed | Re-executed diagnosis-ledger qualification after the evidence owner changed; no requirement status was promoted. |
| Gateway output paging | Passed | Real loopback Gateway, live anonymous GitHub, process restart after page one, 49,076 bytes reconstructed across six pages; largest response 13,053 bytes under the 16,000-byte ceiling. |
| Repository fast gate | Passed | 1,463 Python tests run, seven skipped, zero failures; CI policy, architecture/evidence bindings, generated inventories, dependencies, secret scan, regex/resource preflight and whitespace checks passed at integrated base `592d5709e`. |
| Latest incoming benchmark qualifier | 68/68 passed | Follow-up at `47fa173b7`, whose only changes were benchmark-export qualification and its tests; generated source inventory remained current. |

These are distinct validation scopes, not a combined full-application pass
count. Source hashes, dependency checksums, declared ports, logs and negative
controls are committed under
`docs/repairs/evidence/intelligence-diagnostic-2026-12-12/`. The adjacent task
checkpoint records the final repository fast-gate outcome. Pinned Kotlin
formatting passed for all 21 changed Kotlin files.

Local host tests do not establish full Android compilation, Room/Keystore
integration, physical-phone behavior, real GitHub/Gateway execution or model
answer quality. The repository's Android compilation guard requires 8,960 MiB
of verified RAM/cgroup headroom; the local environment did not satisfy that
guard, so it was not bypassed. Current-head hosted qualification is still
required. This patch is not evidence that all architecture requirements or all
GitHub capabilities have passed, and it is not a signed-release receipt.

## Device verification after installing a qualified build

1. Repeat repository status/health inspection. Verify one terminal report,
   consistent completed run state, and no further provider or saved-page work
   after all accepted criteria are satisfied.
2. Start a fresh GitHub conformance suite. Change an unrelated provider or
   document-consent setting without changing GitHub authority, then exercise
   a read wait. Confirm ordinary dispatch policy is enforced and the suite
   does not invent a GitHub account change.
3. Change or revoke the actual GitHub connection. Confirm the same task cannot
   continue under substituted authority.
4. Interrupt and resume a paginated read within its accepted deadline. Confirm
   an expired checkpoint uses the exact authorized restart when the suite is
   still valid, and a superseded saved wake cannot replay old work.
5. Export the same retained oversized record. Verify accurate limit guidance,
   usable retained summaries and preserved omissions, without suggesting that
   recording was disabled when it was enabled.
