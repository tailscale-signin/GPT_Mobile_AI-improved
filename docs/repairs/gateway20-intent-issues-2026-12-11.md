# Gateway 20 intent and issue intelligence continuation

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Parent PR: #2651, `feature/windows-native-benchmark-kit`.
Base revision: `904664ff1b8b04a4a67ea51f2cc4f1fa2df10a4e`.
Working branch: `work/gateway20-intent-issues`.

Intent: complete production gaps in issue triage and request planning while
preserving accepted request wording, current authorization, original task
identity and evidence provenance. Candidate similarity, reported severity,
dependencies and source references remain unverified observations from issue
reports. They cannot authorize writes, close reports or prove a repair.

## Implemented issue investigation support

The existing `GitHubInspection` issue-context response now includes reported
priority labels, explicit issue dependencies, exact failure-code candidates and
immutable source-link locations. Both REST and GraphQL issue inventories expose
a bounded page queue. Known unresolved dependencies follow issues without
reported blockers; explicit priority labels then order each group. Missing
body/label observations remain visible, including the narrower GraphQL list
projection. This adds no requests to either inventory transport.

Repeated failure signatures identify investigation candidates. They never prove
a shared root cause or merge issue identities. Source links retain their reported
origin, commit, path and line bounds without claiming source inspection. Duplicate
issue numbers, missing or cross-repository prerequisites, cyclic dependencies,
and truncated bodies/dependency lists cannot establish readiness. Quoted/fenced
dependency examples cannot reorder the queue. All projections remain bounded.

## Observed validation

`scripts/validation/issue_intelligence_host.py` compiles the whole production
inspection, triage, intelligence and search-query owners. Nine JUnit cases pass,
including REST and GraphQL inventory projection, issue context and adversarial
dependency/identity/coverage cases. The HTTP transports are test functions.
Unexercised commit/policy boundaries throw; the current URL-encoding and cursor
hash declarations are copied exactly and hash-bound. The committed receipt names
every source, test, dependency and scope exclusion.

This establishes the tested host behavior. Android networking, durable issue
cohort acceptance, live report quality and full generation qualification remain
separate. Z03–Z07 gain scoped production behavior and evidence, not unconditional
full requirement completion. Repository-wide synchronization and verified
root-cause analysis still require their own observations.

Before the local commit, live PR head was rechecked at
`01d0bd7a3887817ad94f2bde4c98cb4aa7574bb6`; main remained
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Parent integration must preserve those
concurrent commits. Full Android, shared-branch integration, exact-head checks
and publication are separate gates owned by the parent task.

## Intent preservation and issue planning follow-up

The production planner previously recognized `Resolve every issue` as issue
intake but did not create repair, patch or test steps: its generic write verbs
omitted `resolve`. It also described closure-only intake as repair work. The
planner now uses the same issue work-kind classifier as cohort acceptance and
adds per-issue context, diagnosis, revision-bound repair verification, guarded
closure and live readback steps only where the accepted work kind needs them.
These are planning hints; operation authorization remains independently required.

`GitHubIssueIntent` uses the accepted request-material projection. Reviewing a
pasted progress report does not adopt the report's commands. Explicit issue
prohibitions remain distinct: `Resolve all issues, do not fix` creates neither
a repair cohort nor a closure plan. `Fix all issues but do not close them` saves
`REPAIR_ONLY`, retains diagnosis/change/test obligations and excludes closure.
Quoted instructions and prohibitions targeting a different PR do not change the
issue obligation. Ordinary repair cohorts and closure-only requests retain their
prior meaning.

The saved work kind must match the original request digest, binding and
repository. A legacy missing work kind or a saved broader repair-and-close kind
cannot resume a newly recognized repair-only request. A retained completed
closing receipt fails repair-only assessment; an unresolved or pending closing
operation blocks it. No closing receipt means only that no such operation is
present in this task's retained receipts, not that a final live open state was
observed. `GitHubIssueRemediationTest` adds an integration regression covering
repair-only assessment, missing tests, prohibited closure and unknown outcomes.
The original large `GitHubIssueRemediationTest` class is outside the planning
host scope. The subsequent dedicated whole-owner remediation run below executes
these production paths and their negative cases; the broader Android/unit suite
remains an integrated gate.

### Source-bound host validation

```sh
python3 scripts/validation/issue_planning_host.py \
  --out build/issue-planning-qualified \
  --dependencies /home/agent/.gradle/caches/modules-2/files-2.1 \
  --dependencies /tmp/melo-deps
```

Sixteen JUnit cases passed. Both `GitHubIssueIntentTest` (8 cases) and
`GitHubOperationPlannerTest` (8 cases) execute complete test files. The entire
production intent, operation planner, request material, capability request and
UTF-8 digest owners compile. Routing, work-kind restoration and requirement
wording dependencies are copied from exact current declarations, with source
and compiled-declaration SHA-256 values recorded in the receipt. No alternate
success implementation is supplied. `GitHubIssueRemediation.freeze/assess`,
Android transports, persistence, dispatch authorization and final acceptance are
explicitly outside this host execution. The receipt names all sixteen cases and
pins dependencies and the runner itself. Kotlin formatting and `git diff --check`
also passed on the changed sources.

### Requirement evidence proposal and remaining production gaps

These findings distinguish missing production behavior from missing integrated
qualification. No architecture-ledger statuses are changed by this branch.

| Requirement | Evidence and remaining gap |
| --- | --- |
| B01 | Issue repair/closure/repair-only intent is structured and drives production planning and saved cohorts. `IntelligenceIntent` and the request contract remain separate, bounded compilers; a unified typed intent for arbitrary natural-language engineering requests is still missing. Keep PARTIAL. |
| B02 | The original accepted wording remains in task continuity and literal acceptance partitions. The new issue classifier consumes the request-material projection. A general compiler preserving every compound objective as an executable obligation still needs coverage beyond supported clauses; raw wording retention alone is insufficient evidence of that compilation. Keep PARTIAL. |
| B03 | `GitHubAcceptanceContract` retains original clause spans and proof routes; unsupported clauses remain request-specific. Reported issue acceptance sections are not yet compiled into per-issue, independently verifiable obligations. Keep PARTIAL. |
| B04 | Scoped retention is implemented: explicit issue keep-open intent survives JSON restoration and incompatible broader/legacy kinds are rejected. Existing acceptance contracts retain the whole original criterion and continuity retains prohibitions. Host evidence supports this issue path, but arbitrary prohibition compilation across tool families remains unqualified; do not describe this as a general dispatch prohibition engine. |
| B06/B08 | Existing latest-PR/current-task/continuation mechanisms are unchanged. Repair-only restoration is additionally source-bound tested. Device process death and general continuation qualification remain outside this branch. |
| B09 | Conflicting issue repair/closure instructions are detected before cohort and plan creation. There is no new general operation-admission contradiction resolver across tool families. Keep PARTIAL. |
| B10 | Known request/continuation and issue pronoun forms use context without a prompt. General contextual ambiguity resolution with a source-bound uniqueness check remains missing. Keep PARTIAL. |
| C06/C07/C09/E09 | This patch corrects issue-plan dependencies and phases. It does not implement a general pre-dispatch complexity estimator, complete tool/grant prediction, authorized fallback selection or facade-overlap resolver. No status advance proposed. |
| Z01 | Inventories expose bounded page observations and frozen complete cohorts. Continuous synchronized repository-wide issue state across additions, edits and deletions remains missing. Keep PARTIAL. |
| Z03 | Candidate duplicate detection is production-wired to REST/GraphQL page inventories, with exact normalized-title candidates also retained across frozen cohorts. Whole triage/inspection tests cover matching, nonmatching, generic titles and bounds. IMPLEMENTATION_IDENTIFIED is defensible for the stated criterion “Find potentially duplicate issue reports”, with a declared exact-title candidate scope. Semantic similarity, cross-refresh synchronization and identity merging are not claimed. |
| Z04 | Exact declared failure signatures now form investigation candidates. They do not establish a shared cause. Verified source/failure evidence must be attached before any confirmed root-cause group can be produced. Keep PARTIAL. |
| Z05 | Immutable source URL hints retain origin, revision, path and line ranges. They remain unverified reported links. Resolve them against the selected authorized repository and attach pinned source-range receipts before claiming a relevant-source mapping. Keep PARTIAL. |
| Z06 | Structured report sections expose reproduction and acceptance text with source bounds. Compile each acceptance condition into the frozen issue obligation and a concrete proof-producing check before calling it verifiable acceptance extraction. Keep PARTIAL. |
| Z07 | Explicit priority labels and reported dependencies order a bounded page queue, with missing/cyclic/external blockers visible. Independently observed impact, risk and whole-inventory dependency state are not yet supplied. Keep PARTIAL. |
| Z08 | Existing issue assessment binds implementation and tests to published commit receipts. This patch preserves that contract for repair-only work. No new PR-to-issue proof-link producer is supplied. Keep PARTIAL. |
| Z09 | No new production resolution-comment generator consumes only verified issue phases and outstanding findings. Keep PARTIAL. |
| Z10 | Repair-only scope now excludes closure, retains unresolved repair/test work and detects retained prohibited/unknown closure outcomes at assessment. Final authorization is independent; the dedicated whole-owner assessment tests now execute the new path. Keep PARTIAL pending broader closure-policy qualification. |

Evidence locations:

- `docs/repairs/evidence/gateway20-issue-intelligence-2026-12-11/receipt.json`
  and `junit.log`: nine whole-owner issue inspection/triage tests.
- `docs/repairs/evidence/gateway20-issue-intent-2026-12-11/receipt.json`
  and `junit.log`: sixteen whole intent/planner and exact-declaration restoration
  tests; all source, test, runner and dependency hashes are in the receipt.


## Whole-owner remediation validation follow-up

The additional `issue_remediation_host.py` runner compiles the complete
`GitHubIssueRemediation`, `GitHubOperationAcceptance`,
`GitHubRepairVerificationLedger`, `GitHubRuntimeIdentity`,
`GitHubOperationOutcome`, `GitHubEvidenceOrigin`, `GitHubWorkflowJobEvidence`,
`GitHubInventoryQuery`, `GitHubPullRequestQuery`, `GitHubOperationFamily`,
`GitHubRepositoryInput`, `GitHubRepositoryAcceptance`, issue intent and request
material production files. The complete `GitHubIssueRepairOnlyTest` class passes
**6/6 cases**. Actual engineering acceptance, latest workflow-attempt comparison,
receipt-state classification, native facade argument mapping, pending-approval
classification, canonicalization and hashes are compiled from exact production
declarations. No replacement evaluator supplies success.

The six cases independently establish:

1. Repair-only work needs this issue's diagnosis, pinned source, published change
   and successful tests at that revision; missing, skipped and wrong-revision
   observations cannot pass, and closure remains `NOT_TESTED` in the repair ledger.
2. A retained completed prohibited closure fails assessment. Unknown, failed and
   dispatched closing operations block assessment until reconciled or retired.
3. Task, repository and issue identity remain separate. Untrusted/foreign evidence
   cannot poison another task; a precheck-rejected write does not become a
   completed mutation.
4. Prior repair-and-close work still requires the guarded operation and a live
   final-state readback.
5. Explicit closure-only work passes with closure evidence and does not acquire
   implementation or test obligations.
6. Serialized repair-only proof is rechecked against current receipts. Altered
   source evidence, missing tests and a newly observed prohibited closure prevent
   reusing a prior passing result.

```sh
python3 scripts/validation/issue_remediation_host.py \
  --out build/issue-remediation-qualified \
  --dependencies /home/agent/.gradle/caches/modules-2/files-2.1 \
  --dependencies /tmp/melo-deps
```

Android `Build` and `BuildConfig` are explicit `HOST`/`UNKNOWN` metadata with no
source revision, so this run cannot establish an installed runtime or device
result. Unused final rendering, empty-intake status, request expansion and
repository-lifecycle policy boundaries throw. Journal canonicalization is actual
production code; journal persistence and Android restart are excluded. Two
existing compiler warnings concern unnecessary safe calls in copied receipt and
inventory declarations. There are no compiler errors. Source, test, declaration,
boundary, runner and dependency hashes plus named test cases are committed in
`docs/repairs/evidence/gateway20-issue-remediation-2026-12-11/receipt.json`.
