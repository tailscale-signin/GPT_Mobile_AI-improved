# Preserve the current deadline stop in saved-task recovery

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Delivery target: PR #2651,
`feature/windows-native-benchmark-kit`, inspected at
`40db0b4b60bea845f141a2c0d95beb91e34bba66` (base `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`). Work was isolated on
`issue-task-repair` for integration into the current PR branch.

## Finding and repair

The December 12 intake contains repeated expired-task reports (#3584,
#3596–#3600 and #3621). Their recorded time windows really had expired; unused
tool-call allowance does not authorize more elapsed time. Current admission
already retains the task, receipts, unused allowance and an explicit time-grant
path.

A related remaining defect was reproduced against the inspected head. When a
current checklist recorded `ACCEPTED_TASK_DEADLINE_REACHED` in the report's
`stop_reason`, recovery inspected only `original_failure.stop_reason`. An older
generic incomplete-task failure with a resume hint could therefore project
`CONTINUE_WORK` over the newer expiry. Final admission still rejected expired
work, but the recovery action could point the user back into that rejection.

`GitHubEffectiveRecovery` now honors either typed deadline location. It projects
`AUTHORIZE_NEW_TIME_WINDOW`, keeps the prior cause and remaining criteria, and
does not authorize replay, automatic renewal or verification. Uncertain remote
outcomes and changed authority retain their existing higher precedence. Plain
error prose and malformed stop values cannot establish expiration.

The host runner was also refreshed to compile the current production
`ReplayUtf8` digest dependency and use the existing repository-pinned
`kotlin-reflect-1.6.10` and `annotations-23.0.0` artifacts. No dependency pins,
build memory limits or required checks were changed.

## Validation

- The current-source host run passed **15 JUnit tests**, comprising the complete
  existing `GitHubVerificationCheckpointTest` and three new
  `GitHubDeadlineRecoveryTest` cases.
- A compiling negative control removed only the new deadline predicate. It ran
  the same 15 tests and failed exactly the new current-stop regression, returning
  `CONTINUE_WORK` instead of `INSPECT_FAILURE`.
- The supplied JVM dependencies were checked against the unchanged
  `gradle/verification-metadata.xml` SHA-256 values.
- Source identities, boundary slices, compiler commands, dependency hashes and
  test output are retained under
  `docs/repairs/evidence/issue-deadline-recovery-2026-12-12/`.

This is host policy/checkpoint evidence. It does not establish complete Android
session execution, live-provider behavior, device timing, CI completion or
publication. The historical reports do not prove that this projection defect
caused every expiry. Their original payloads are preserved; action-based issue
closure records the review and repair without asserting that an expired task
was completed.
