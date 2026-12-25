# Intelligence Engine 7.0: resilient execution and recovery

Status: incremental design and initial transport receipt correction. This is not a completed implementation or release qualification.

## Evidence baseline (2026-12-04)

Installed debug build 0.9.66.19 (153), app commit d11f1a2fe89a486498a87df116b8ab29b2fcebdc. The supplied forensic archive reports 75% stage completion, 1,870 exported records (including repeated projections/chunks), and incomplete journal, timeline, tool-receipt and workspace stages due to JAVA_HEAP_PRESSURE. 1,398 record chunks were independently reconstructed and their hashes verified. The retained run table has six rows: two completed, three blocked, one running at capture. Do not infer a stuck live run from a capture interval.

The tool conformance report is tied to main at 6435462ac6f306d63b720205a9f2aafc33de1e4d, not the feature branch. It reports 16/67 requested read-only capabilities passed, 1 failed, 15 prerequisite blocked, 5 inconclusive, 30 partial; 65 additional capability rows excluded. 82 recorded receipts, 40 dispatched calls, 63 recorded HTTP reads, zero mutations; 174 of 256 tool-call allowance remained. Sixteen remote continuation recipes remained. Terminal stop NO_PROGRESS, typed cause GITHUB_TRANSIENT_NETWORK, observed DNS failures in issues/history and CI/runs. No new fixture writes, CI execution, or end-to-end device/Gateway qualification are proven. A separate review paused on baseline selection with 0/4 answer items verified. One earlier provider turn blocked with PROVIDER_WAIT_REVIEW_REQUIRED. Read-only status observed 997 skipped and four successful checks; skipped is not passed execution. The active analysis had 21 dispatched normalized reads, zero duplicate reads and zero verified criteria at its observed checkpoint.

Initial inspected PR #2651 head f3fae38d70315a8aef46dfc95228e0b524c32649. Later branch changes must be assessed using their own immutable revisions; the installed build is older.

## Follow-up diagnostic snapshot (2026-12-04)

The newly supplied `partial-diagnostics` archive is a separate capture from the baseline above. Its manifest reports 90% stage completion, 5,124 exported evidence records (including chunks and repeated projections), and four retained runs, all `BLOCKED`. Two stages have retained-source omissions and two protected workspace payloads were omitted; the capture is resumable but incomplete. Do not merge these counts with the earlier archive.

The four run records identify two no-progress stops and two application recovery failures: two runs stopped after the progress arbiter found no new work, one checkpoint could not authorize reopening its original source page, and one saved-page delivery exhausted the remaining room for another note. The critical logs also show two `GITHUB_TRANSIENT_NETWORK` reads, each with three requests and no fully observed response, plus repeated `TOOL_CONTEXT_PRUNED` warnings for relevant schemas. These are separate causes: transport outage, recovery/carry exhaustion, and provider context admission.

The source-page note exhaustion is now addressed on the active PR branch. When prior derived notes alone consume the bounded allowance, the runner shortens the oldest notes with an explicit ellipsis while preserving their exact source receipt identities, then appends the new note through the existing checkpoint validation. A failed reopen now records whether an authorized schema, provider-round admission, observed-call ceiling, or execution-call allowance was available, so the next archive can distinguish an unavailable source proof from a local budget stop. It still blocks when source identities or provider replay cannot fit. This does not enlarge the accepted context or weaken page-delivery proof. Exact-head CI and runtime qualification remain pending.

The network failures are not treated as task progress or as evidence that GitHub is unavailable globally. Existing transport recovery remains limited to trusted, eligible read receipts with proven no-mutation outcomes and the same task binding. The schema-pruning warnings remain visible admission outcomes; the runner must not overrun the selected model's context to hide them. Exact omitted-tool selection and whether the affected task could proceed through an authorized alternative remain unqualified by this partial capture.

## Design invariants

- Android task coordinator owns the accepted scope, deadlines, progress journal and wake ownership; Gateway workers operate on fenced leases. Model output proposes work but cannot grant authorization, certify completion or invent evidence.
- Use exact task binding, profile/connection authority, repository, pinned revisions, action digest, page cursor, and validated arguments to identify a read. Revalidate permission at dispatch. Never replay an uncertain mutation; reconcile its original outcome.
- Retain evidence, accepted scope, unverified requirements, wake/approval state, and per-action recovery budgets across process death and reconnect. Transport availability and task completion are separate state dimensions.
- A terminal verdict requires independently verified criteria and delivered response. A partial result is not a completed task. No-progress is a bounded recovery boundary rather than evidence of success.
- Preserve user limits, cancellation, current approvals, cleanup reserves, live-test requirements, and immutable evidence provenance. Do not weaken heap guards, authorization or verification to increase completion metrics.

## Execution architecture

1. **Intent and scope resolver:** distinguish current branch review, read-only tool conformance, repair, release and retrospective audit. Resolve a unique selected PR/base/head from authenticated live metadata; ask only for real scope ambiguity or required authority.
2. **Profile tool registry:** persist full effective schema inventory keyed by profile, connection, authorization and schema fingerprints; invalidate on configuration/permission/schema change; refresh changed entries rather than rediscovering everything. Cached availability is not live permission.
3. **Durable dependency scheduler:** create one work node per unverified criterion or independent capability, with exact prerequisites, evidence type, route, budget, and terminal/continuation state.
4. **Frontier engine:** keep separate remote pagination, saved-result delivery and source-range cursors. A successful page advances only its own stream; never infer completeness from a count or a changing cursor.
5. **Evidence acquisition:** select nodes by blocked dependency fan-out, information gain, freshness, estimated cost, risk and remaining allowance. Prefer exact retained sources to repeated remote calls.
6. **Transport recovery:** classify DNS, TLS, auth, rate-limit and server failures separately; share circuit state within the appropriate credential/endpoint route; use one fenced half-open read probe and a bounded retry allowance. Preserve exact read recipes when a route is unavailable. Only eligible trusted later receipts within the same scope may supersede a failed read.
7. **Progress arbiter:** track newly verified criteria, independent page coverage, source spans, prerequisite transitions and recovered eligible transport separately. Do not count repeated responses, discovery churn, timestamp changes or cosmetic text as progress. Before finalizing, assess all remaining authorized work and whether it is currently runnable. Do not reset a spent retry budget merely because a cached/local operation returns.
8. **Durable waiting:** distinguish actionable task, waiting for provider connectivity/deadline, required approval, missing input, uncertain mutation and irrecoverable failure. Persist exact continuation state and verified scheduler/reattachment ownership. No automatic replay based solely on generic task-incomplete prose.
9. **Continuation controller:** use compare-and-swap ownership fences; restore first unfinished dependency, evidence IDs, cursors and remaining call/time budgets. Completed steps are not reexecuted. Use a separate operation identity for explicitly authorized fresh work.
10. **Context/evidence delivery:** use small typed summaries linked to immutable original results, mandatory delivery receipts, and bounded source windows. Keep pending evidence and final answer reserve even under context pressure.
11. **Verification:** independently qualify exact requested criterion, tested SHA, executed workflow attempt/job, mutation outcome and cleanup. Separate cached/local observations from live evidence. Never count skipped checks, fixture exclusions or catalog discovery as executed API verification.
12. **Diagnostic streaming:** persist logical-record boundaries, stage cursors, hashes and high-watermarks; prioritize causal failure envelope and active task evidence. Avoid full-history in-memory materialization, duplicate protected hydration and repeated projections. Under pressure, yield to live foreground work, release only derived caches, checkpoint and defer; report every omission and whether a resumed archive is required.
13. **User interface:** expose current dependency, verified/required criteria, exact observed/tested SHA, remaining time/calls, waiting reason, next safe action, persistent choice/approval and resume controls. Never display a successful release before independently observing the release and assets.
14. **Qualification:** exercise host/unit, Android memory, process restart, Gateway connectivity, real read-only GitHub and approved disposable-fixture lanes independently. Require exact-revision evidence for merge/release gating.

## Incremental implementation mapping

| Component | Existing integration seam | Status at initial patch |
| --- | --- | --- |
| Transport eligibility | GitHubTransportRecovery.nextRead | Patched: untrusted/verification-ineligible matching projections cannot retire an eligible failed read. Trusted no-mutation receipts now include typed DNS, timeout, disconnect, EOF and service-unavailable read failures; same-scope eligible completion and prior recovery still suppress duplicates. |
| Regression coverage | GitHubTransportReceiptEligibilityTest | Added; CI execution pending. |
| Task lifecycle and waiting | GitHubEffectiveRecovery, GitHubTaskLifecycle | Existing typed recovery; audit scheduler wake proof and explicit blocked-transport action. |
| Stagnation | AgentRunner, GitHubInvestigationProgress, GitHubChecklistSchedule | Existing progress guards; extend only with deterministic prerequisite/transport frontier and bounded recovery tests. |
| Capability traversal | GitHubCapabilityConformance, GitHubChecklistBudget | Existing separate coverage; validate durable exact cursor advancement after an outage. |
| Diagnostics | StagedDiagnosticCapture, DiagnosticCaptureMemoryPolicy | Existing guards and resumable stages; profile protected hydration and convert eligible partial noncursor stages to resumable source ranges. |
| Profile registry | Authorized catalog and admission | Validate persisted per-profile schema invalidation and live authorization. |
| Release qualification | PR validation and acceptance workflows | Pending exact-revision CI and device/Gateway qualification. |

## Regression and acceptance matrix

- A trusted retryable read followed by an untrusted or verification-ineligible projection still produces the same exact recovery call; same-scope eligible completion or prior recovery prevents duplicates; different binding/branch does not suppress the read.
- Simulate DNS failure in issues and CI, with zero HTTP responses; keep existing successful evidence and remaining cursor recipes. Restore connectivity and verify only previously unfinished eligible reads; no remote write is replayed.
- Simulate repeated identical pages and misleading counts; only distinct rows and issued cursor coverage advance. Resume after restart with exact bounds and no gap or duplicate.
- Simulate blocked/no-progress with allowance still available; exercise an alternative authorized dependency or persist the exact actionable blocker. Never invent progress or extend deadline/budget.
- Simulate provider approval, revoked permissions, changed schema, TLS failure, ambiguous write outcome and cancellation. No unsafe retry, approval bypass or credential disclosure.
- Simulate branch head advancing between read and write; preserve concurrent commits, use immutable observed/tested revisions and revalidate before mutation/release.
- Test 256 MiB Java heap during active task, memory pressure and partial archive continuation. Verify digest/record atomicity and cursor boundaries; keep successful capture parts, report omissions, do not lower memory admission solely to force completion.
- Measure capability and criterion qualification by execution lane; report skipped and excluded separately; require exact tested commit, independently observed test results and cleanup proof before publication.

Performance objectives (targets, not measured improvements): no duplicate logical execution during restart, zero unsafe mutation replay, bounded recovery independent of model verbosity, 100% qualifying coverage of requested read-only operations in a healthy authorized fixture, and explicit recovery or blocker for every unfinished criterion. Track time to first useful evidence, criteria verified per ten calls, recovery success, duplicate reads, heap deferrals, and skipped-vs-executed coverage.
