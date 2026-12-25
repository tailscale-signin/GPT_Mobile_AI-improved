# Selected CI retry verification

A successful workflow run previously satisfied the integration checklist even when its jobs did not include the failed job that the task selected. The checklist could also count an operation that returned a successful no-op as a new workflow execution.

The Android checklist now reconstructs execution evidence from successful, dispatched live receipts. The task binding, repository, tool connection, commit, run and exact attempt must agree. A job-status lookup cannot stand in for a workflow run. The verifier sorts receipts by observation time before checking the two attempts.

For a selected retry, collect the complete jobs inventory before dispatch. Keep its pages and read the next attempt's jobs and terminal run after dispatch. The original selected ID must belong to a failed or timed-out job eligible under the same policy used by the write path. The new attempt must contain one successful job with the same unambiguous name and a fresh ID. The remaining jobs must meet the existing completion criteria. Duplicate names, missing pages, skipped replacements and lost prior evidence leave verification pending. No retry is issued by the verifier.

The match uses the unique name within both inventories as a correlation signal. It cannot establish a unique causal link when two operators act concurrently. Actual workflow dependency selection remains under GitHub control. The result describes one observed workflow execution and cannot establish application-wide test coverage.

Run the host suite with the pinned Kotlin, serialization and JUnit dependencies.

```sh
python3 scripts/validation/ci_execution_evidence_host.py --dependencies "$JARS" --output /tmp/ci-execution.json
```

The [host receipt](evidence/gateway20-ci-execution-2026-12-12/receipt.json) records nine new evidence cases and seven existing retry-policy cases. Only the nine new cases are added to the architecture ledger. The production evidence and retry owners run on the JVM with controlled receipts. The checklist call site is hash-bound and reviewed separately. Android UI, authenticated live retries and automatic affected-workflow selection remain outside this result.
