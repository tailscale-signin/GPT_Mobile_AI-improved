# Authorized engineering schedules — December 12, 2026

## Implemented behavior

The Gateway operator schedule owner now runs five explicit engineering schedule
types through its existing desktop dispatcher, Python schedule panel, native
Windows schedule panel, durable database and application lifespan:

| Requirement | Schedule | Retained observation |
| --- | --- | --- |
| AJ02 | Watch pull request commits | Exact authorized repository and PR number, observed head/base revisions, state, and head changes since admission or the previous retained observation. |
| AJ05 | Inspect repository health | Exact branch revision, bounded check-run and status inventories, observed failures/pending/skipped/success states, and explicit completeness. Required branch policy and merge permission are not inferred from these observations. |
| AJ06 | Monitor dependency and security updates | Open Dependabot, code-scanning and secret-scanning alert metadata, plus open Dependabot/Renovate pull requests. Unavailable alert capabilities and bounded inventories remain visibly partial. |
| AJ07 | Triage open repository issues | Bounded open-issue inventory, deterministic label/assignment/age priority reasons, newly observed or changed metadata, and complete-inventory absence. Absence is not resolution evidence or closure permission. |
| AJ08 | Run approved tests and benchmarks | The complete existing host-approved validation command list against the approved local mirror's exact revision. Tests/benchmarks is the operator's declared purpose. Each command retains observed elapsed time and output digest; no statistical benchmark interpretation or Android-device qualification is inferred. |

The runtime owners are `gateway/v14/scheduled_engineering.py` and
`gateway/v14/scheduled_engineering_reads.py`. `operator_schedule.py` dispatches
them from the real Gateway lifespan and persists their original schedules,
occurrences, notifications, transitions and cancellation controls. These paths do
not dispatch model prompts or GitHub mutations. They do not trigger releases;
AJ09 remains outside this repair. The separate Crossref literature publication
schedule is not engineering release publication.

## Admission and recurring authorization

Admission accepts typed repository/PR/branch/suite fields. It rejects arbitrary
commands, URLs and additional effect fields. The current selected credential must
verify the numeric GitHub account, numeric repository, read permission, exact PR
or source revision, and the existing Gateway installation. That original binding
is encrypted with the existing `EngineeringCipher`; authenticated additional
data binds ciphertext to its schedule, installation and occurrence. The
missing-key guard knows both new encrypted tables and cannot silently replace a
key while their ciphertext exists.

Every occurrence re-resolves the selected credential, rechecks the same account
and repository identities, and revalidates current source access. A replacement
token for the same account and selected connection is allowed between
occurrences. Changing it during an occurrence stops that occurrence. Changing
the account, connection, installation, repository identity or original approved
validation policy blocks execution. Retained evidence export also performs
fresh account/repository authorization before and after reading ciphertext.

All new network reads use `GitHubEngineeringBackend.api` with its existing
durable GitHub governor, read-only guard, cancellation, credential-digest and
actor checks. Admission and export use the existing encrypted desktop physical
request observer. Occurrences persist primary-request timing and completion
receipts under their exact token before and after dispatch. The transport's
additional internal account-check requests are explicitly excluded from the
primary-request receipt count. No second HTTP transport is introduced.

## Bounded execution and uncertain outcomes

One physical lane executes reads; another executes approved validation. Both
hold existing state-directory locks for the whole callable. The database
advances a due slot before dispatch and records one immutable occurrence
identity. The oldest due schedule runs first. A live callable cannot be adopted
merely because its displayed lease time expires. Cancellation remains attached
to that original owner and discards a late result. Disabling a schedule prevents
future occurrences while allowing its existing occurrence to finish.

GitHub collections are bounded to ten pages of fifty items per collection,
with strict endpoint/filter/continuation and duplicate checks. Full retained
results are bounded to 768 KiB. An occurrence permits at most 64 primary reads;
the read deadline is 300 seconds and the approved-suite deadline is 1,900
seconds. The existing validator's command, network, source, image, resource and
deadline policy remains authoritative. There are ten encrypted evidence
receipts per schedule, alongside the existing bounded occurrence and transition
history. UI previews truncate item lists and long request paths explicitly;
the authenticated evidence-export action returns the complete retained receipt.

The suite uses `scheduled_validation.approved_mirror` and `approved_suite`, then
the actual existing validator and resource pool. The optional internal
`_validation_resource_owner` lifecycle hook saves the original generated
container name and reservation identity before container creation. Persistence
failure prevents dispatch. The existing cleanup helper must verify retirement;
return from a command, cancellation, time expiry and missing telemetry do not
establish it.

An unconfirmed container cleanup leaves `CLEANUP_PENDING` and retains the
original occurrence token. Re-enabling or deleting that schedule cannot discard
the ownership barrier. A restarted worker reconciles only the original sealed
container name and label identity, performs at most one bounded cleanup per
tick, and keeps the validation lane blocked until retirement is verified. A
missing or corrupt resource receipt fails closed. The original due slot is
recorded as interrupted or cancelled and is never replayed. Read schedules use
their independent lane while validation is busy.

The older local-only “Run repository tests” schedule remains available through
its existing policy owner. It does not acquire the new cross-account GitHub
observation guarantees merely by sharing the scheduler.

## Validation and remaining qualification

The following actual-source host command passed all 94 tests, with no skips:

```bash
PYTHONPATH=gateway:gateway/tests python3 -m unittest \
  test_gateway_scheduled_engineering \
  test_gateway_schedule_recovery \
  test_gateway_operator_work \
  test_gateway_desktop_workspaces \
  test_gateway_v14_validation \
  test_gateway_workspace_resources -q
```

The new module contributes 33 tests. They execute real SQLite ownership and
encryption, operator dispatch, lifecycle worker wiring, the production GitHub
transport wrapper, source materialization from a real temporary Git repository,
approved-policy checks, validator resource registration, bounded retention and
restart/cancellation transitions. Tests cover account/repository/source changes,
mid-call credential rotation, secret suppression, invalid pagination and record
identity, partial inventories, no-check and skipped-check health, failed cleanup,
owner loss, missing resource telemetry and persistence failure before container
dispatch. Five cases specifically exercise the real validator lifecycle hook.

GitHub responses and Docker execution/retirement are controlled fixtures. The
validator fixture executes a known harmless host command to measure elapsed time
and output hashing, while exercising the production source/policy/admission
path; it does not establish Docker isolation on this host. Native WPF compilation
was not run because no .NET SDK is available. Windows installer CI, live-account
schedule checks and live Docker runtime qualification remain required. The
Python UI's dispatcher is exercised through owner tests; desktop rendering and
widget callbacks are not claimed as tested. These results establish bounded
implementation paths, not release completion, full CI or end-to-end platform
qualification.

The source changes were prepared in the isolated schedule worktree based on
`d9bc32b7d4705b0e858b652d39aa801ea97c937d`. Final integration evidence must be
captured again after replay onto the published parent. The package's required
module registry must include both new runtime modules during that replay.
