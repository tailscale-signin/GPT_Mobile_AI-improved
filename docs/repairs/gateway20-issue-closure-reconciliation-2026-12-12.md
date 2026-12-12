# Issue closure recovery and remaining policy boundary

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651. Base:
`aa44ce573ed23d531b678c5386ff99e8542b5e0b`. Working branch:
`issue-closure-policy-20261212`.

## Bounded production repair

The native issue-update path previously checked the current `updated_at` before
looking up its existing HTTP mutation receipt. If GitHub applied a closure but
its response was lost, that timestamp could advance. Retrying the original
operation then reported a new precondition failure instead of its retained
uncertain outcome. It did not resend the closure, but obscured the recovery
obligation that the journal still owned.

`GitHubWorkspaceClient.issueMutation` now delegates issue updates to the complete
`GitHubIssueMutation` owner. Creation remains on its existing path. The update
owner still requires an authenticated fresh read of the exact issue, current
account checks before and after observations, and the original timestamp argument.
New writes still require the observed timestamp to match.

An existing claim for the same HTTP method, path and body, under the original
account/connection/conversation/task journal scope, may instead reach the retained
receipt lookup despite a changed timestamp. The lookup passes `replayOnly` to the
existing native request owner. Its physical dispatch callback refuses a write,
including when a concurrent definitive rejection makes the journal's claim
eligible for another execution. Changing display arguments or the expected
timestamp cannot turn the retained payload into another request.

Current issue read access is required before any private saved result can be
returned. A known saved result must match the current issue ID and number.
Revocation, an account change, unavailable reads and replaced issue identities
cannot lend authority to the old response. An unknown outcome remains behind the
existing journal fence even if the issue currently looks closed. Neither a
matching state nor a successful read proves who performed the unknown mutation.

Recovered successful receipts identify the original operation. They retain a
separate compact `current_observation`, omit a misleading new `previous` snapshot,
and explicitly set `remote_state_verified` to false. The continuation requires
`issue_context` with `verify_live=true`. Existing `GitHubOperationAcceptance`
still requires a subsequent live readback before closure acceptance, and
`GitHubIssueRemediation` retains diagnosis, source change, tests and closure as
independent phases. Closure does not complete unfinished repair or runtime work.

## Z10 remains partial

This change supplies no new closure permission and does not implement an
action-taken closure policy. The remaining contract gap is concrete:

- `GitHubIssueIntent` and the frozen `GitHubIssueRemediation` cohort retain repair
  and closure work kinds, including closure-only and explicit keep-open requests.
  They do not retain a typed per-task action-taken condition and its precise proof
  requirements.
- `GitHubTaskIntent` compiles original-request restrictions. An action-taken
  condition remains unresolved; `GitHubIntentAdmission` and `ToolExecutionBudget`
  must continue rejecting it. The existing native CI guard is not proof that an
  issue received a qualifying action.
- `GitHubIssueRemediation.assess` can revalidate a group's diagnosis, published
  change, exact-revision tests and closure from receipts. Its verification-time
  mappings are not a dispatch authority. There is currently no accepted-task and
  frozen-cohort bound live proof supplier at the issue-close dispatch boundary.
- `GitHubTaskIntentScope` currently carries original-task restrictions into the
  retained-file commit owner. A complete action-taken implementation must connect
  the accepted issue policy and current, non-revoked per-issue evidence to native
  close admission, without granting authority from model arguments, issue text,
  generated plans or a final report. It must preserve the existing approval and
  journal owners and reject additional unresolved conditions.

Review-only, repair-only and keep-open contracts are unchanged. No GitHub issue
was closed and no comment was posted during this work.

## Verification scope

The existing `issue_management_host.py` runner now compiles the whole update
owner alongside the actual mutation journal, repository store and issue-management
owners. Eight new regressions cover applied-but-lost closure responses, changed
timestamps, private receipt access, account changes during observations, target
replacement, restart, task/payload separation and a concurrent definitive
rejection during a receipt lookup. HTTP callbacks are controlled test boundaries;
the production journal and persistent store execute.

The existing `GitHubWorkspaceClientTest` lost-response regression now advances
the remote timestamp, exposing the original integration failure. The host runner
binds this test and the caller's source hashes as uncompiled integration inputs.
Full Android/Ktor caller execution, permission UI and device qualification are
not claimed. No architecture ledger or generated map is changed here.

The host runs passed all 35 issue-management/update/journal/pagination cases,
including the eight new regressions, and all ten repair-only assessment cases.
The recorded whole-owner and integration-input hashes remained unchanged.
Kotlin formatting and `git diff --check` passed. The canonical fast command passed
CI policy and authority-boundary checks, then stopped at inherited stale
`criterion-incremental` evidence for `GitHubTaskContinuity.kt`. That source file
is unchanged by this work; integration owns the refreshed shared evidence.
