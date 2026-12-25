# Acceptance proof report compatibility

## Confirmed failure path

The current request-completion owner emits criterion/proof-specific evaluator
branches and mismatch labels. `GitHubAcceptanceReportDiagnostics.fields` routes
these values through `IssueReportIncidentCapsule.validValue` before public
capture. The closed Kotlin and Python validators did not recognize the new
values, so live projection silently omitted them and constructed approved reports
containing them were rejected. The separate ledger round-trip repair is owned by
the acceptance agent.

## Implemented contract

The existing public fields now accept exactly these additional values:

| Field | Additional closed values |
| --- | --- |
| `acceptance_evaluator_branch` | `CRITERION_SPECIFIC_ACCEPTANCE`, `SUBORDINATE_PROOF_ACCEPTANCE` |
| `acceptance_mismatch` | `PINNED_SOURCE_ASSESSMENT_REQUIRED`, `DEPENDENCIES_INCOMPLETE`, `SUBORDINATE_PROOF_REQUIRED` |

Android requires `GITHUB_ACCEPTANCE_PROOF_EVIDENCE_V1` only when one of these
actual values is present. Existing labels, absent/omitted fields, no-capture
snapshots and matching words in user-authored descriptions do not create the new
capability requirement. The sender requests bounded extended readiness and
refuses dispatch before POST if support is missing. With support, it sends the
original approved bytes. The receiver advertises the feature only in extended
readiness, and the deployment probe requires it.

No public proof-obligation object, task-source binding, raw path, repository
identifier or proof body is admitted. Existing field, byte and privacy caps are
unchanged. These labels describe observed acceptance state and grant no execution,
completion or replay authority.

## Validation

Executed:

```text
python3 -m unittest authentication.test_app authentication.test_incident_report_contract scripts.tests.test_issue_reporting_configuration scripts.tests.test_generate_diagnostic_schema
```

**255 tests passed in 2.002 seconds.** These include all old and new closed
acceptance values, Kotlin/Python vocabulary parity, rejection of private/untyped
values and raw proof/binding fields, real receiver HTTP submission of each new
label, refusal by the deployment probe when the feature is missing, and the
readiness response limits. Plain readiness remains exactly **1,022 bytes**;
extended readiness remains within **4,096 bytes**.

`scripts/generate_diagnostic_schema.py --check`, ktlint over all six affected
Kotlin source/test files, and `git diff --check` also passed. The initial Python
test run caught a missing `copy` import in the new HTTP fixture; the import was
fixed and the complete command above reran successfully. Its initial error log
is retained separately and is not an unresolved production failure.

Native regressions were added for capture/serialization/restoration, value-specific
capability negotiation, older-service no-POST behavior, unchanged legacy-label
submission, and sanitized current/retained verdict projection without private
proof contents. Those Android/OkHttp and full report-projection tests have not
been executed in this portable qualification and remain hosted validation.

Evidence is in `python-tests.log` and `receipt.json`. The receipt identifies
the tested working-tree file hashes; it does not claim that these changes were
already committed, pushed or released. No repository mutation or CI rerun was
performed by this compatibility task beyond the authorized source/test edits.
