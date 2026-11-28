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
`SKIPPED_UNSAFE`, `INCONCLUSIVE`, `PARTIAL` and `CLEANUP_FAILED`. Internal historic
statuses remain available for compatibility but cannot override this projection.
Every non-pass names its reason and next transition.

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

New full integration requests use the full-traversal preset. A saved v2 preset or
an explicit sampled request keeps its accepted sampling contract. Traversal does
not enlarge the user's call, time or context budget.

An explicit instruction not to complete pending pages keeps pagination bounded,
including when a full preset is present. A restriction on an unrelated action,
such as publishing, does not cancel an affirmative pagination request.

A qualified bounded read sample can pass while optional remote pages remain. The
report preserves those recipes and labels inventory coverage `PARTIAL`; it records
required and optional continuation counts separately. Full-traversal requests,
local saved fragments, write continuations and explicitly incomplete operation
rows still require their pending work. Source, authorization, contract identity,
completed catalog and independent acceptance evidence remain required in both
modes.

REST Link metadata is accepted only for the same API origin, endpoint and query.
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

## Isolated fixtures and interruption recovery

New Android self-test fixtures require a verified private repository carrying
the `gpt-mobile-integration-fixtures` topic. The policy uses matching repository
identity and current metadata; the topic does not grant account or task approval.
The existing exact approval and cleanup ownership checks still apply. Retained
legacy fixtures can be reconciled and cleaned after this policy is introduced.

The expanded host suite additionally requires a fixture repository different from
the source repository and an explicit write flag. Its supported resources are:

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

Use a dedicated private fixture repository containing the exact reviewed workflow
on its default branch, with issues and Actions enabled and the fixture topic set.
Supply a token with the permissions for the intended fixture operations through
`GITHUB_ACCEPTANCE_TOKEN`. Additional negative credential variables are optional
and their missing cases remain blocked. Install the repository's pinned Python
requirements using the existing environment procedure.

```bash
python3 scripts/github_live_acceptance.py --capabilities \
  --repository your-owner/source-repository \
  --source-branch your-branch \
  --source-sha YOUR_EXACT_40_CHARACTER_COMMIT_SHA \
  --fixture-repository your-owner/private-integration-fixtures \
  --allow-fixture-writes \
  --output /private/path/github-conformance.json
```

Reuse the same arguments, output and journal to resume. For cleanup after an
interruption, add `--cleanup-only`; retain the original source SHA even if the
branch moved. The same account and original journal must still be available.
Do not remove a journal while it has unfinished cleanup obligations.

`--max-pages` defaults to 100, `--poll-seconds` to 180 and `--poll-interval` to 3.
The runner rejects unbounded values. Exit code 0 requires all declared host cases
to pass and the revision to remain valid; blocked, skipped, partial, inconclusive
or cleanup-failed cases produce exit code 2 and a complete status report.

The 29 declared host cases are a host API matrix, not a claim that all native
Android capabilities were executed. Android's authorized catalog continues to
report its own operation-level denominator and evidence.

## Verification and limitations

The source-bound validation results and current qualification boundary are recorded
in `docs/repairs/github-capability-conformance-2026-11-28-task.json`. Canonical host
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
