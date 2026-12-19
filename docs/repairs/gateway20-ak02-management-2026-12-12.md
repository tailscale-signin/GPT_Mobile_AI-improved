# AK02 native milestone and issue dependency management

Task: tailscale-signin/GPT_Mobile_AI-improved, parent PR 2651,
base branch feature/windows-native-benchmark-kit, isolated base
972effd5a88c02410ee5779c61ab37c98b5f6c17, working branch
work/gateway20-ak02-management.

Implement named native github_issue operations through its existing repository
scope, approval boundary and exact HTTP mutation journal. No live GitHub mutation
is part of this repair. The global qualification ledger remains owned by the
integrating task.

## API and recovery contract

Primary references:

- [Milestones REST API](https://docs.github.com/en/rest/issues/milestones?apiVersion=2026-03-10):
  create and update, with Issues write or Pull requests write permission.
- [Issue dependencies REST API](https://docs.github.com/en/rest/issues/issue-dependencies?apiVersion=2026-03-10):
  both list directions, add and remove a blocked-by relationship, with Issues
  write permission for mutations. The issue_id is the blocking issue's database ID.

The app keeps its existing pinned 2026-03-10 API version. This work does not
qualify enterprise version negotiation. A dependency mutation selects both issue
numbers in the same frozen repository, verifies their database identities and
timestamps, and compares the complete observed dependency set. The list is
bounded to ten pages of one hundred items; an incomplete or invalid inventory
cannot authorize a write or prove absence.

Milestone updates require the repository ID, milestone ID and current
updated_at; creation requires the observed repository ID. Fresh readback
checks the returned milestone identity and requested fields. Due dates use the
documented UTC timestamp string. This scope does not add milestone deletion,
cross-repository dependency mutation or undocumented null date clearing.

These REST endpoints do not offer an atomic revision lease. Preconditions and
readback detect observed changes but cannot eliminate a concurrent remote race.
Receipts explicitly identify that limit.

An unknown or in-flight HTTP outcome remains in the existing journal. Changed
display arguments or preconditions cannot resend an identical method/path/body.
Fresh state alone cannot settle such a claim: the historical HTTP fence does not
retain the original immutable repository/object preconditions. A completed
saved HTTP receipt can be replayed without sending a mutation, then checked with
fresh readback. Creation is never inferred from a matching title. Read-only
inspection remains available while an unresolved claim stays fenced.

## Native routing and authority

| github_issue action | Native action | Behavior |
| --- | --- | --- |
| milestones | list_milestones | Fresh paginated milestone inventory, with the observed repository ID retained in its continuation. |
| milestone | get_milestone | Fresh exact milestone read with its database ID and timestamp. |
| dependencies | list_issue_dependencies | Bounded complete blocked-by inventory and set hash, or explicit incomplete coverage without a hash. |
| dependents | list_issue_dependents | The corresponding blocking-direction inventory. |
| create_milestone | create_milestone | Fixed POST, then exact returned-object readback. |
| update_milestone | update_milestone | Guarded fixed PATCH, then requested-field readback. |
| add_dependency | add_issue_dependency | Guard both same-repository issues and the observed set; POST the blocking database ID, then verify membership. |
| remove_dependency | remove_issue_dependency | Apply the same guards; DELETE the blocking database ID, then verify absence in a complete inventory. |

The native facade, action-specific schemas, read/write classification, permission
diagnostics, and existing exact-approval owner all recognize these named actions.
Management writes require a retained account, connection, conversation and task.
Temporary conversations fail before transport, even when they have nominal task
IDs, because their in-memory store cannot preserve an unknown mutation across
client reconstruction. A read-only connection policy and unavailable approval
trust cannot be overridden by workspace auto-approval for these new mutations.

The client checks the selected connection before and after live reads and again
inside queued mutation dispatch. The selected repository remains frozen; fresh
metadata must match the caller's observed repository and target IDs. Fine-grained
server permission failures remain errors and never become an empty collection.

Milestone pages use the established record collection and native continuation
format, so result views keep the qualified connection name. The existing
pagination owner binds initial coverage and subsequent pages to the repository
ID, rejects missing continuation guards, and disqualifies overlapping records.
Omitted list filters remain omitted in continuations rather than starting a
different query identity.

## Validation

| Executed check | Result and scope |
| --- | --- |
| GitHubIssueManagementTest | 22 tests passed. Complete management owner, production execution journal and repository state store, with controlled HTTP callbacks. |
| GitHubIssueManagementPaginationTest | 5 tests passed. Complete management, REST Link observation and facade pagination owners; default and explicit filters, empty/single/multiple pages, overlap, and repository replacement. |
| Existing GitHubOrganizationPaginationBoundaryTest | 5 tests passed after the shared pagination owner changed. |
| Existing issue-remediation host scope | 6 tests passed after native argument routing changed. The harness now extracts the exact additional management action map required by that routing. |
| Issue-number mutation control | 27 tests ran against a deliberately mutated source copy; the database-ID regression failed as expected. One expected failure. |
| Inventory-guard mutation control | 27 tests ran against a deliberately mutated source copy; stale-set and exhausted-budget regressions failed as expected. Two expected failures. |
| ktlint 1.3.1 | Changed Kotlin files formatted and checked successfully with a 512 MiB heap. |
| Python helper syntax and git diff whitespace | Passed. |

There are **38 positive test executions, zero failures and zero skips** across the
three portable runs. Negative-control executions are not counted as positive
passes. The retained [validation summary](evidence/gateway20-ak02-2026-12-12/validation-summary.json)
and [owner receipt](evidence/gateway20-ak02-2026-12-12/owner/receipt.json) enumerate
the exact cases, compiled sources, dependency hashes, declaration slices and
commands. Each retained log has a SHA-256 in its receipt.

The management tests exercise successful create/update/add/remove, complete
directional reads, stale IDs and revisions, cross-repository and PR rejection,
invalid arguments, self dependency, bounded and malformed pagination, permission
errors, changed authority, readback mismatch, completed-receipt recovery, and an
unrelated saved response. They also execute lost responses for all four writes,
store restart, a competing caller, cancellation after dispatch, and a verified
no-op. Lost responses remain unresolved even when the fake upstream applied the
requested change and later arguments have different display or revision fields.

The host runner compiles Kotlin 2.4.20 for JVM 21 using checked existing dependency
pins. Production mutation and persistence logic is not substituted. Unused
Android Context/Keystore/DI, diagnostics and HTTP-policy/scheduler type boundaries
have explicit host ports. Journal receipt projection and JSON bounding helpers
are exact source-bound declarations. These ports do not qualify the Android
components they exclude.

Eight added methods in GitHubIssueManagementIntegrationTest and two added
GitHubRepositoryApprovalTest methods are **NOT_RUN**. They cover facade schemas,
native action classification, qualified result-view continuation, task admission,
temporary-chat rejection, frozen repository, credential change, physical lost
POST fencing, exact approval despite workspace grants, and read-only/no-trust
denial. They belong to the ordinary app test target. No full Android build,
Robolectric approval run, physical device or live GitHub mutation was executed;
the existing 8960 MiB build admission gate was preserved.

The only GitHubWorkspaceClient declaration compiled by the historical
issue-intelligence receipt, segment, is byte-identical to that receipt's recorded
declaration hash. The [equivalence record](evidence/gateway20-ak02-2026-12-12/receipt-equivalence.json)
records the new whole-file hash without relabeling the old execution as a rerun.
The two concretely affected historical scopes were rerun as listed above.
Historical receipts and the global qualification ledger were left intact.

Reproduce the portable owner run from the repository root:

    python3 scripts/validation/issue_management_host.py \
      --dependencies /workspace/scratch/143e4fdb8e15/validation/pinned-jvm-dependencies \
      --out /workspace/scratch/143e4fdb8e15/validation/ak02/owner

Use a separate output directory and either --mutation issue-number-as-id or
--mutation skip-inventory-guard to reproduce the controls. The integrating task
owns generated metadata, canonical host/Gateway validation, ledger decisions and
external delivery. This repair makes no whole-Android or end-to-end AK02 claim.
