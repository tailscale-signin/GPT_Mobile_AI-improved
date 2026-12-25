# GitHub capability conformance and diagnostic repair

This change extends the existing Android integration checklist and the existing
`scripts/github_live_acceptance.py` entry point. The Android catalog, source
receipts, fixture approval policy and durable task store remain the authorities
for their respective operations. Host API qualification is reported separately
from Android execution, application acceptance and physical-device behavior.

## Diagnostic findings

The supplied partial diagnostic archive identifies app **0.9.66.19 / build 153**.
The implementation investigation started from PR **#2651**, branch
`feature/windows-native-benchmark-kit`, commit
`8e186559ce69b4c57fdd7a8bc53722111feb8f85`. The diagnostic capture is partial;
app-wide reports without the conversation's exact incident identity are not
attributed to these GitHub runs.

| Observation | Consequence | Repair |
| --- | --- | --- |
| Run `f74eabfc` stopped after 64 receipts with 192 of 256 calls remaining and 11 remote continuation recipes pending. | The accepted preset sampled two remote pages. Checks were 100/409; issues were 100/2261. Those reads did not prove complete inventory traversal. | New full-integration requests follow retained continuations inside their original limits. Explicit historical sample contracts retain their original scope. Real checklist read/page progress resets the read-progress stall guard. |
| “Test all intergration with Github” in run `4daa4d5b` missed the deterministic suite and performed only three reads. | Literal integration intent matching could bypass the capability checklist. | Explicit GitHub integration tests accept the observed spelling and capability/operation wording; ordinary implementation and advice stay in the engineering route. |
| Run `795538e1` requested a task context bundle with PR source `b535016…` and the feature branch but received main `643546…`. | `options.source/target` were ignored as revision selectors by the task-bundle path. | Bundle assertions must match the selected immutable workspace before dispatch. Returned source identity is checked again. Graph node selectors keep their original meaning for graph operations. |
| Another bundle returned feature-branch source `8e186559…`, while the coverage row printed main. | A reporting provenance error resembled mixed-source execution. | Coverage uses returned branch/ref only when paired to the returned SHA; it does not borrow the stale selected-branch label. |
| Operation receipts had execution counters but lacked request-ID, rate-limit, permission and API-contract observations. | A final claim could not be traced to the relevant HTTP response. | Bounded transport observations are attached to immutable receipts and linked from the conformance matrix. |

The relevant joined incidents are `d0ca7bf3` (19:57:46 UTC), `acbbb8ee`
(19:58:42 UTC) and `77546b5d` (20:48:41 UTC) on 2026-11-28. No GitHub HTTP
authorization failure or remote mutation was observed in these three retained
runs. An arbitrary `DEFERRED` graph-node source-read state is not interpreted as a
terminal operation result.

## Follow-up on every open issue

The follow-up inventory found 11 open issues, #2887 through #2897. The REST
collection contained those issues and the separate draft PR #2651; its next page
was empty, a repeated first page was stable, and an independent issue-only search
reported 11 results without truncation. Full issue bodies were reviewed.

| Reports | Concrete action |
| --- | --- |
| #2887 | Apply the existing exact advertised-name selector normalization before the unbudgeted runner's catalog validation, while continuing to reject unknown, malformed and unrelated mutation arguments. |
| #2888, #2892 | Identify an empty authorized GitHub tool inventory as a local configuration prerequisite. Keep dispatch blocked and explicitly state that remote repository authorization has not been tested. |
| #2889, #2890, #2893, #2894, #2897 | Persist exact pagination progress, normalize default/explicit page identities, retain resumable continuation failures, and include release/tag progress and source-change states in bounded incident diagnostics. |
| #2891, #2895 | Add dependency-aware readiness and separate modes; repair built-in read-only acceptance predicates so inspection, scope reporting and saved continuations do not demand a new fixture mutation. Pending required pages and missing read IDs remain incomplete. |
| #2896 | Repair receiver validation for the app's search-readiness settings scope, user action and permission-bypass flag. The original saved payload now passes unchanged. Preserve the intentional profile-tools-disabled barrier: enabling tools for the selected profile is still the required user configuration action. |

The incident bodies establish the reported stages and prerequisites but omit the
original requests and complete HTTP cursor/Link evidence. Regression tests prove
the repaired behaviors at the current source; they do not reproduce the original
physical-device sessions. The issue-action checkpoint records each report's body
digest, concrete action and verification scope. The user explicitly authorized
closing actioned reports; that resolution criterion does not certify unexecuted
Android, device or Gateway behavior.

## One immutable execution context

`GitHubIntegrationContextJournal` durably saves the first eligible live repository
status before the evidence book attaches that context to later receipts. The
context identifies owner/repository, selected branch, full commit SHA, available
PR identity, observation time, authentication/authorization binding, tool-contract
digest, declared API version and suite version.

Later observations can invalidate a run; they cannot silently update its target.
Revision, account binding, tool contract and API-version changes retain the old
evidence and require a new qualification context. Cleanup and reconciliation of
already owned resources remain available. Historical records missing identity
fields stay incomplete instead of receiving invented timestamps or identities.

Android invalidates on observed context drift; it does not continuously poll a
remote branch between every request. Existing revision-aware reads and optimistic
mutation guards continue to enforce transport targeting. The host runner resolves
and verifies its exact source revision at admission, before mutations and again at
completion, while preserving original-context cleanup after branch movement.

The task-bundle boundary independently checks asserted and returned revisions.
Callers must resolve the intended branch into the workspace before requesting a
bundle. Passing an unrelated commit in `options.source` no longer produces a
successful response from a different branch.

## Capability matrix and authoritative report

The existing authorized catalog supplies the denominator. Each operation receives
categories for read-only, write, CI/workflow, destructive, fixture-dependent and
cleanup-dependent behavior as appropriate. The conformance projection records:

- prerequisites and required inputs;
- sanitized requests and the exact next transition;
- expected response and execution scope;
- resource ownership and cleanup evidence;
- immutable receipt IDs and bounded HTTP previews;
- a distinct terminal result.

Terminal results are `PASSED`, `FAILED`, `BLOCKED_PREREQUISITE`, `NOT_AUTHORIZED`,
`OUT_OF_SCOPE`, `SKIPPED_UNSAFE`, `INCONCLUSIVE`, `PARTIAL` and `CLEANUP_FAILED`. Internal historic
statuses remain available for compatibility but cannot override this projection.
Every non-pass names its reason and next transition.

The visible report now begins with read-only verification, pagination, writes,
CI execution, authorization and fixture status. Disjoint test-mode denominators
separate requested, executed, passed and intentionally excluded capabilities.
Authentication/authorization, repository reads, pagination, search, issues/PRs,
branches/commits, releases/tags, CI inspection, CI execution, safe mutations,
cleanup and Gateway/source-map work also retain independent health observations.
Those domain populations can overlap and must not be summed.

`FAILED` requires an executed operation. A missing identifier or a rejected
preflight remains `BLOCKED_PREREQUISITE` (displayed as blocked). Missing or stale
authorization evidence requires revalidation; `NOT_AUTHORIZED` requires an explicit
denial. Cached success cannot certify live execution. No aggregate end-to-end
health or device/Gateway execution is inferred from API coverage.

The report distinguishes a finalized catalog, a terminal result for every
requested capability, actual execution of every requested capability, and all
requested capabilities passing. These are separate facts. Missing cleanup,
missing successful receipts, unknown revision identity, incomplete requested
traversal and unexecuted workflow operations cannot become broad integration success. Counts
are derived from operation rows and each row links to its own evidence.

Request and transport previews are bounded. Their omitted counts remain visible
and original receipts keep their IDs, so producing a detailed report does not
reintroduce a large repeated-context payload into the agent loop.

## Pagination and continuation

New integration health requests use the v4 bounded-conformance preset: a small
first page and one independently observed continuation per collection operation.
A single-page collection needs no invented continuation. The separate complete
inventory selection requests full traversal. Retained v3 full-inventory tasks,
saved v2 samples and explicit historical scopes keep their accepted contracts.
The saved pagination mode is authoritative across Continue; quoted examples and
conflicting metadata cannot widen it. Traversal never enlarges the accepted call,
time or context budget.

An explicit instruction not to complete pending pages keeps pagination bounded,
including when a full preset is present. A restriction on an unrelated action,
such as publishing, does not cancel an affirmative pagination request.

A qualified bounded read sample can pass while optional remote pages remain. Its
hop must follow an actually issued same-query recipe, preserve the source and
execution context, and prove additional unique records or an empty terminal
page. Cursor text, timestamps, cached success, an unissued page number and a
duplicate page do not establish advancement. The
report preserves those recipes and labels inventory coverage `PARTIAL`; it records
required and optional continuation counts separately. Full-traversal requests,
local saved fragments, write continuations and explicitly incomplete operation
rows still require their pending work. Source, authorization, contract identity,
completed catalog and independent acceptance evidence remain required in both
modes.

REST Link metadata is accepted only for the same API origin, resource and query.
GitHub's canonical `/repositories/{id}` continuation is admitted only after the
authenticated named repository has supplied that exact repository ID. A foreign
numeric resource or altered query remains rejected. Cached bodies and HTTP 304
revalidation retain the Link metadata belonging to the same response; followers
of a coalesced request record their own pagination observation.
Opaque cursor cycles, including A–B–A cycles, are rejected before another request.
A dispatch ceiling bounds the history. Missing or malformed continuation,
page limits, source changes and transient failures retain explicit partial
coverage and the exact resumable request. Empty items with a pending page are
not a completed empty collection.

The host iterator also detects duplicate resource IDs and changing totals.
Overlapping pages cannot satisfy a total by counting an item twice. Persisted
source-inventory checkpoints contain identifiers rather than private issue
bodies. Live mutation reconciliation always reads current pages instead of
reusing a previously completed empty inventory.

Android persists the pagination boundary through the encrypted task store.
Restoration checks its repository/query identity, expiry and recorded cursor
history before dispatch, preserving earlier page IDs and completed-page progress.
GraphQL queries use the existing bounded read retry policy; GraphQL mutations
remain single-dispatch. Cancellation and an uncertain mutation cannot become
permission for a retry. REST/GraphQL rate-limit waits retain the server deadline.

The host iterator retains a stable operation ID, exact next cursor, source
revision, completed pages, progress and continuation expiry. Failure state
distinguishes a page request failure, omitted or malformed continuation, repeated
cursor/page, source change, batch limit and completed traversal. A deliberate
new invocation can resume its saved page batch; one invocation cannot silently
reset its own page allowance.

## Test modes and dependency-aware preflight

New Android workflow selections and newly admitted typed integration requests
default to read-only. The original request and its digest remain unchanged; a
separate saved scope field records one of four modes: read-only checks, disposable fixture checks, exact mutation checks,
or separately approved protected-resource checks. Historical unmarked tasks retain
their accepted scope and existing task-bound approvals. A mode selection grants
no new permission. Unsupported fixture lifecycles stay explicitly excluded or
blocked with their required resources identified.

The persisted dependency plan lists each capability's required inputs,
prerequisite operations, fixture, permission, approval and cleanup obligation.
Repository context and schema-valid identifier reads precede dependent operations.
Resolved PR, issue, workflow, run, job, tag and source-range inputs retain the
receipt and source field that supplied them. An issue list's PR row cannot supply
an issue-only ID, and a job cannot supply a workflow-run identity. Planning
provenance is evidence of readiness, not mutation authority.
Ready work can continue while unrelated capabilities remain blocked. Complete
requested inventory traversal precedes new fixture preparation.

Read-only diagnostics reserve no speculative verification calls. Concrete
outstanding test/revision/validation/publication proof and unfinished owned
cleanup determine the reserve used by both scheduling and reporting. Progress
counts verified page advancement, newly available prerequisites, acknowledged
source intervals and revision-bound graph preparation. Repeated timestamps,
cursor changes without work and reordered known inventories cannot reset a stall.

The fixture proposal includes its exact repository, source revision, disposable
branch, changed files, synthetic contents, operations, side effects and cleanup.
Its stable plan identity survives continuation. The existing durable decision
queue presents the complete plan and retains the explicit approval or refusal.
Approval must still match the original task, repository and plan after a restart;
declining keeps completed reads and excludes the write lanes for that run.
Suggested answers, notification shortcuts and custom text cannot approve a fixture
plan. Exact mutation/protected modes cannot borrow the automatic fixture-only
approval policy. New full-plan consent also covers the exact frozen synthetic
patches and commit messages. Native bindings retain the decision and owned-head
chain, rechecking current account, permission and workspace policy before every
publication callback. Legacy approvals and changed patches retain their native
review requirement. Approved publication reports no new user-input obligation;
mixed approval lists identify the actual manual card. Live permissions, resource
ownership and cleanup remain independently enforced.

The Android fixture lane freezes PR, issue and dedicated synthetic-workflow
resources before creation. It verifies the registered, pinned workflow template,
acknowledged run, exact first attempt and complete successful jobs before claiming
CI success. Unused cancellation is excluded only after successful workflow proof
and verified branch removal. Cancelled or incompletely verified executions remain
partial. Closed collaboration records and terminal workflow history are retained.

## Isolated fixtures and interruption recovery

New Android self-test fixtures require a verified private repository carrying
the `gpt-mobile-integration-fixtures` topic. The policy uses matching repository
identity and current metadata; the topic does not grant account or task approval.
The existing exact approval and cleanup ownership checks still apply. Retained
legacy fixtures can be reconciled and cleaned after this policy is introduced.

The expanded host suite additionally requires a fixture repository different from
the source repository and explicit consent to the planned writes. Its supported resources are:

| Resource | Identity and reconciliation | Cleanup |
| --- | --- | --- |
| Branch and synthetic commit | Run-specific branch, original SHA, exact content and commit parent/message | Delete only the unchanged owned ref after dependent cleanup |
| Label | Unique name and run marker | Delete and verify absence |
| Issue and PR | Unique marker, saved numeric identity, exact fixture head/base | Verify closed; retain the closed audit record |
| Comment | Saved ID and exact marker | Delete and verify absence |
| Tag and draft prerelease | Owned tag/commit, saved release ID and marker | Delete release before tag; verify absence |
| Workflow run | Exact workflow/path/content, run marker, branch, SHA and attempt | Finish or reconcile cancellation, then delete the owned run |

An OS-released exclusive lock prevents two local processes from dispatching the
same journal. Atomic writes and filesystem sync persist the intent and cleanup
locator after confirmed initial absence and before the only mutation dispatch.
The idempotency key binds the run, context and operation; a different payload
cannot reuse it. Unknown transport outcomes remain `POSSIBLY_APPLIED`.

A restart reconciles that original intent. A later empty listing is not proof
that a lost write failed, and does not authorize a duplicate POST. Edited issue
bodies, changed PR heads, published draft releases and changed refs fail ownership
checks. Unresolved child resources keep their parent branch available for
recovery. Source/fixture-base movement stops new work while original-account
cleanup remains possible at the recorded context.

Cleanup cannot be guaranteed to complete during a service outage, revoked access
or process termination. The guarantee implemented here is durable accountability:
the obligation remains until its owned final state is verified, and an unfinished
obligation is reported as `CLEANUP_FAILED`. No timeout is converted to success.

## Workflow qualification

The host runner requires the dedicated repository's
`.github/workflows/integration-test.yml` at the exact owned commit to match the
reviewed repository template byte for byte. It checks workflow ID/path/active state
before dispatch. It then:

1. Sends one run-correlated dispatch and reconciles delayed run visibility.
2. Polls with explicit time and interval limits.
3. Checks run ID, workflow, branch, SHA and expected attempt.
4. Traverses every job page and requires terminal job conclusions.
5. Retrieves each failed job's logs and records byte count/hash and request receipt.
6. Verifies a controlled first-attempt failure and successful rerun.
7. Exercises cancellation on its own cancellation-window run.
8. Cleans only its owned runs and resources.

Signed log redirects receive no GitHub credential, must use recognized HTTPS
storage origins, and are never persisted. A workflow list response, accepted
dispatch, incomplete job list or wrong-SHA run does not establish execution.

## Permissions, API contracts and negative coverage

The declared REST API version remains `2022-11-28`. The implementation records the
selected version, GitHub request ID, HTTP status, rate-limit state, accepted
permission headers, OAuth scopes when reported, SSO state and deprecation/sunset
headers. SSO authorization URLs and credentials are excluded. Required endpoint
permissions are not mistaken for granted token permissions. Missing scope headers
remain unknown, including for installation and fine-grained credentials.

Android schema checks cover consumed REST list and GraphQL envelopes. Additive
fields are allowed; uncovered shapes are marked `NOT_COVERED`. A mismatch does
not by itself prove that GitHub changed its API: the cause remains undetermined
until the received response and the pinned contract are compared.

Deterministic behavioral tests cover nonexistent resources, invalid revisions,
private-access ambiguity, revoked and insufficient credentials, protected-branch
denial, rate limits, malformed/cyclic cursors, missing workflows, already-deleted
resources and duplicate mutation intents. The live suite never exhausts a real
account's rate limit or modifies a production protected branch to manufacture a
negative result. Missing live negative fixtures remain explicit prerequisites;
local contract success is not relabeled as a live account result.

## Running the host suite

Supply a token through `GITHUB_ACCEPTANCE_TOKEN` and install the repository's
pinned Python requirements using the existing environment procedure. Read-only
mode requires no fixture repository and persists its own traversal journal:

```bash
python3 scripts/github_live_acceptance.py --capabilities \
  --repository your-owner/source-repository \
  --source-branch your-branch \
  --source-sha YOUR_EXACT_40_CHARACTER_COMMIT_SHA \
  --mode read-only \
  --output /private/path/github-conformance.json
```

For fixture or mutation tests, use a different dedicated private repository with
the fixture topic, issues and Actions enabled. Workflow execution also requires
the exact reviewed workflow on its default branch. Prepare the concrete plan:

```bash
python3 scripts/github_live_acceptance.py --capabilities \
  --repository your-owner/source-repository \
  --source-branch your-branch \
  --source-sha YOUR_EXACT_40_CHARACTER_COMMIT_SHA \
  --fixture-repository your-owner/private-integration-fixtures \
  --mode mutation --plan-only \
  --output /private/path/github-conformance.json
```

Review the saved `approval_plan`, then repeat the same invocation without
`--plan-only`, supplying `--approve-plan` with its exact `plan_sha256`. The plan
binds repository, source revision, run identity, mode, resource names, operations
and cleanup. Retained approval remains valid only for that same plan. The legacy
`--allow-fixture-writes` flag explicitly selects/approves disposable fixture work;
it does not approve CI dispatch/rerun/cancellation. Protected writes remain excluded
from the host suite. Missing optional negative-test fixtures are not applicable,
and do not enlarge the selected mode's denominator.

Reuse the same arguments, output and journal to resume. For cleanup after an
interruption, add `--cleanup-only`; retain the original source SHA even if the
branch moved. The same account and original journal must still be available.
Do not remove a journal while it has unfinished cleanup obligations.

`--max-pages` defaults to 100 per inventory batch, `--poll-seconds` to 180 and
`--poll-interval` to 3. The runner rejects unbounded values. Exit code 0 requires
all selected applicable host cases to execute and pass with the revision still
valid. Explicit exclusions remain visible outside that denominator. A selected
blocked, partial, inconclusive or cleanup-failed case produces exit code 2.

The host API matrix is enumerated from `MATRIX` in the runner and includes complete
branch, commit, issue, PR, release, tag, workflow and search traversal. It does not
claim that native Android capabilities were executed. Android's authorized catalog
continues to report its own operation-level denominator and evidence.

## Verification and limitations

The source-bound workflow reliability results and current qualification boundary
are recorded in `docs/repairs/github-workflow-reliability-2026-11-28-task.json`.
The earlier capability repair retains its own checkpoint in
`docs/repairs/github-capability-conformance-2026-11-28-task.json`. Canonical host
validation remains `bash scripts/validate-local.sh fast`; full app verification
remains the existing Android and required CI gates. No memory gate, approval rule,
branch protection or release qualification is weakened by this change.

No live fixture repository was provisioned or mutated while implementing this
change. Host regression results, including a stateful synthetic fixture lifecycle,
do not establish live GitHub permissions or physical Android behavior.

## Primary references

- [GitHub REST API versions](https://docs.github.com/en/rest/about-the-rest-api/api-versions)
- [REST pagination](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api)
- [REST permission and rate-limit diagnostics](https://docs.github.com/en/rest/using-the-rest-api/troubleshooting-the-rest-api)
- [Workflow dispatch and API-version-specific response behavior](https://docs.github.com/en/rest/actions/workflows?apiVersion=2022-11-28)
- [Workflow runs and attempts](https://docs.github.com/en/rest/actions/workflow-runs?apiVersion=2022-11-28)
