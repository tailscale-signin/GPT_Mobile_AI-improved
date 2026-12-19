# Source-bound engineering workspace progress

## Completed production behavior

The Gateway workspace now computes acceptance progress from the existing retained
evidence ledger and completion gate. It does not reuse cached model prose or a
previous completion verdict. Evidence must still match the requirement,
repository, branch, execution binding, producer and source revision. A failed
matching receipt contradicts the criterion. Missing or corrupt references
withhold positive progress; revoked access propagates as an access failure.
Reading this projection does not append evidence or approve publication.

The Android workspace presents verified/total counts, Remaining/Verified/All
filters and expandable evidence references. Global aggregate counts remain
separate from the number of rows in the preview. The final acceptance preview
is limited to 48 KiB, and the complete board has a 256 KiB gate after all owners
have contributed their fields. Omitted details remain in their original stores
and are explicitly identified in the projection metadata.

The flat task-plan list is now a selectable dependency view. Tasks appear by
dependency level; selecting one exposes prerequisites, dependents, accepted
requirements and the existing source-bound evidence-verification action. The
portable projection rejects cycles and duplicate nodes, identifies missing
dependencies, and never invents readiness. The server still rechecks retained
task receipts before returning its plan. A graph preview does not substitute
for acceptance or release validation.

The workspace also displays a bounded CI preview and actionable failed-step
diagnostics. Check statuses stay distinct, including pending, skipped and
neutral outcomes. A positive Android CI summary requires a complete same-source
inventory, a verified required-check policy and consistent successful preview
rows. Failures include their exact run, attempt, job and source identities, with
sanitized diagnostic text rather than raw logs.

An authenticated `ci_status` maintenance command refreshes the already accepted
PR through the existing command queue. It does not resume model work, submit a
new task or adopt a different branch head. If GitHub reports a changed head, the
saved observation becomes stale. Commands with a foreign PR, malformed source,
overridden source or invented request identity are rejected. All panels compare
against the binding's current source, including a retained board viewed after
a source advance.

## Architecture mapping

| Requirement | Implementation |
| --- | --- |
| AI03 | Selectable task dependency graph with prerequisites, dependents and source-bound readiness |
| AI04 | Rechecked acceptance counts, distinct preview counts and criterion evidence filters |
| AI05 | Existing-PR CI refresh, completeness-aware state and exact-attempt actionable diagnostics |
| AI09 | Concise verified summaries with expandable evidence and truthful coverage |

These are identified implementation paths. They do not claim that Compose
rendering, Android/Gateway HTTP integration or device performance has been
qualified.

## Verification and review

The initial integrated workspace scope passed 97 Python tests, including ten
new behavior tests using the real engineering store, encrypted evidence ledger
and command queue with a controlled GitHub boundary. Seven exact-source Kotlin
tests compile and execute the entire portable projection owner without
replacement implementation. The independent review found and corrected a
stale-board display path and an aggregate response-size omission. The large
manifest regression includes multibyte check names and a positive criterion
outside the visible prefix, proving that omissions do not falsify global counts.

The Kotlin harness is `scripts/validation/gateway_workspace_progress_host.py`.
Its immutable receipt records whole production/test file hashes, dependency
hashes, runner hash and compiler/JUnit log hashes. Final execution receipts must
be captured against the integrated published parent before inclusion in the
architecture ledger. Initial scratch receipts are not release evidence.

Full Android compilation, Compose interaction, Room/Hilt construction, live CI
refresh and physical-device testing were not executed in this scope. The
existing Android memory guard and all CI, approval and publication policies
remain enforced. No mandatory end-to-end scenario is promoted by these tests.
