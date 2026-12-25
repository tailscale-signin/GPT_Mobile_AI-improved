# Combined evidence integration repairs

All source and test edits are frozen in the combined checkout. No commit or push was made by this agent.

## Changes

### H07 retained proof recovery

Captures current non-null head once; validates caller report against actual saved-current report and accepted task binding/repository/request digest; only freshly recomputed next_action_decision may differ. Derives ephemeral repository/head without rewriting retained report. Rejects explicit scope contradictions, unknown IDs, stale source and current authorization exclusion. Does not reset repository epoch or budget.

### Final explanation checkpoint integration

New typed closed validator accepts actual stage_budget, provider_execution and failure_code emitter shape while preserving total bytes, exact hashes, invocation/run/profile/model scope, existing deadline ceilings and JSON-null unknown runtime/model observations. INSUFFICIENT_BUDGET retries require a new explicit message. final_explanation_current is a mutable projection slot; operation receipts and task contracts remain immutable. Historical COMPLETE checkpoints remain readable without inventing budget or inference proof.

### H04/H09 receiver and client compatibility

Server accepts two new typed microphone silence causes and exactly lowercase64-hex tool_permission_revision_hash. Client diagnostic fields and code-only report locations negotiate closed capability C1 before sending approved bytes. C1 is the compact v1 wire token for permission identity and typed silenced-capture causes; existing readiness features are preserved. Actual extended response is4096 bytes; unchanged legacy is1022 bytes. Checker, Kotlin gate, Python receiver and parity tests agree.

## Executed validation

| Scope | Result | Evidence |
|---|---|---|
| python scripts/validation/diagnostic_evidence_host.py | PASS 26 tests | /workspace/scratch/adc94690a791/validation/combined-evidence-final/receipt.json |
| python scripts/validation/criterion_incremental_host.py | PASS 13 tests | /workspace/scratch/adc94690a791/validation/combined-criterion-final/receipt.json |
| python scripts/validation/evidence_checkpoint_host.py | PASS 8 tests | /workspace/scratch/adc94690a791/validation/combined-checkpoint-integration-final/receipt.json |
| python -m unittest authentication.test_incident_report_contract authentication.test_app.IssueReportHttpTest | PASS 234 tests | /workspace/scratch/adc94690a791/validation/combined-receiver-final.log |
| Pinned ktlint-1.3.1 | PASS | local command completed with exit0 |
| git diff | PASS | local command completed with exit0 |

## Qualification limits

- No whole EvidenceBook owner/Android compilation claim; new canonical regression compiles under declaration host adapter with explicit ports.
- Protected persistence callback enforces real currentSnapshot vs append-only classification, but Room/keystore/fence/process-death behavior was not executed by this adapter.
- Whole-receipt restore tests do not execute chunk hydration; that path fails immediately if used in this host scope.
- Argument schema execution, search proof migration, accepted contract loading and inventory migration are outside fixtures and fail if invoked.
- Updated canonical IssueReportDiagnosticsTest and IssueReportSubmissionTest were not run by this agent; Python receivers/readiness were run.
- No physical microphone, native Android crash, UI, real gateway/model/server or final live selected-profile run qualification.

## Changed paths

- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportCodes.kt
- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportDiagnostics.kt
- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportSubmission.kt
- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt
- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRetainedProofRecovery.kt
- /workspace/scratch/adc94690a791/repo/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationCheckpoint.kt
- /workspace/scratch/adc94690a791/repo/app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportDiagnosticsTest.kt
- /workspace/scratch/adc94690a791/repo/app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportSubmissionTest.kt
- /workspace/scratch/adc94690a791/repo/app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceCheckpointIntegrationTest.kt
- /workspace/scratch/adc94690a791/repo/authentication/incident_report_contract.py
- /workspace/scratch/adc94690a791/repo/authentication/issue_reports.py
- /workspace/scratch/adc94690a791/repo/authentication/issue_report_app.py
- /workspace/scratch/adc94690a791/repo/authentication/test_app.py
- /workspace/scratch/adc94690a791/repo/authentication/test_incident_report_contract.py
- /workspace/scratch/adc94690a791/repo/scripts/check_issue_reporting_configuration.py
- /workspace/scratch/adc94690a791/repo/scripts/validation/evidence_checkpoint_host.py
