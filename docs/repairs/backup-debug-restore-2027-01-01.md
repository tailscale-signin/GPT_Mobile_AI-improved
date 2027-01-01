# Backup restore with archived Debug Mode enabled

## Scope and revision

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Integration target: draft PR #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Starting remote head: `c638853b9970694c2d06cf54a63283f88da27561`.
- Base: `main`, `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Isolated work branch: `fix/backup-debug-restore`.
- User report: trouble restoring a backup created with Debug Mode enabled; exact on-device symptom and backup not supplied.

## Findings and acceptance

| Requirement | Owner and paths | Verification | State |
| --- | --- | --- | --- |
| Keep managed diagnostic logs local during old archive restoration; retain normal attachments and validate archive structure | Root: `CompleteBackupFiles.kt`, `CompleteBackupManager.kt`, archive/manager tests | Select attachments plus internal/external diagnostic paths; confirm no staging or overwrite and visible notice | Implemented; focused host regression passed |
| Oversized debug captures must not stop valid chat restoration | Backup reviewer: `CompleteBackupDatabase.kt`, `BackupRows.kt`, focused tests; root wires staging and notices | Remove only debug_request payloads above existing 128 MiB limit from disposable staging; retain ordinary debug rows and all nondiagnostic records | Implemented; focused host regression passed |
| Ignore obsolete legacy debug metadata before type decoding | Legacy owner: `AppBackupModels.kt`, `LegacyDebugPreferenceTest.kt` | Raw JSON true/false/absent/null/string/number/object/array; no export; other malformed fields still fail | Implemented; focused host regression passed |
| Receiving-device debug/network diagnostic choices remain unchanged, including rollback | Existing `BackupDebugModeTest`, `RestoreIndependenceTest`, `CompleteBackupManagerTest`, `DebugOffRestoreInstrumentedTest` | Retain existing assertions; execute applicable suites when environment permits | Existing coverage, execution pending |

## Safety and compatibility

Work is limited to backup/restore. Existing large-record limits, encrypted backup authentication, archive structure/path validation and rollback remain enforced. Original archives remain untouched. Ordinary stored debug captures continue to restore. Only oversized optional captures are omitted, with a user-visible notice. Managed log files belong to the receiving installation; attached diagnostic reports in normal attachment folders remain eligible.

## Validation and delivery

Results will be recorded here with the exact revision and commands. No installed-device fix, merge or publication is claimed by a source edit or a host-only test. Remote head will be refreshed before integration to preserve concurrent work.

## Executed focused validation

Sixteen focused host cases passed. The candidate and baseline used source bound to the same starting revision plus this change:

- Legacy serialization: 5/5 passed. The unchanged baseline failed 3 cases, including a decoding exception for retired `debugMode: null`. Exact production UI preference DTO and real theme definitions were compiled with the repository-verified Kotlin serialization dependencies; full configuration-manager integration was not executed.
- SQLite cleanup and row copying: 3/3 passed. Real SQLite JDBC exercised the production cleanup SQL and row-copy source through AndroidX interface adapters. Boundary values below, at and above 128 MiB, embedded zero bytes, normal record preservation, cancellation and transactional rollback passed. The baseline common fixture reproduced `One saved record is too large for this device.` These are SQLite host results, not Android CursorWindow/SQLCipher qualification.
- Files and preview: 8/8 passed, including all four new `LocalDiagnosticFilesRestoreTest` cases and four existing `BackupRestorePreviewTest` cases. Whole production file/archive code executed real file replacement and rollback. Three baseline cases failed, including a managed-directory collision and loss of a log entry written during restore. AtomicFile journal APIs were not invoked by this focused host fixture. The file suite was repeated successfully after formatting, with matching source hashes.

Added two full manager regressions to `RestoreIndependenceTest`: an old archive containing diagnostic files alongside an attached report, and an oversized captured debug request alongside ordinary debug history and chats. Both assert unchanged original backup bytes and receiving-device debug choice. These manager tests still require Android/Robolectric execution.

The full offline Gradle unit-test command was attempted with the repository's normal 3 GiB daemon ceiling and once with a bounded 768 MiB daemon. Both attempts stopped before task execution with `Gradle build daemon disappeared unexpectedly`. No Android unit-test or installed-device success is claimed. No tests, limits or required checks were bypassed.

Independent review found no blocking defect in the path filters, transaction placement, rollback or record ownership. Current schema inspection found no incoming foreign key to diagnostic workspace records.

The five relevant backup regression classes are also selected in PR Validation's early Android test step. The full unit suite and canonical Required verification aggregate remain unchanged. The workflow regression that exercises both passing and failing test commands passed, and CI policy validation passed. Ktlint passed for every changed Kotlin file after formatting. Generated references and the app audit inventory were refreshed.

## Integration and broader host checks

Rebased onto concurrent work through `040bae9d5858a49794f7c431911a4ce92823e226`. Only generated inventory/reference files conflicted; they were regenerated from the combined sources. Backup implementation and test files remained byte-for-byte identical to the verified candidate.

`bash scripts/validate-local.sh fast` reached 1,852 host test entries: 10 were skipped and the only error was importing `test_gateway_graph_http_qualification` because this Python environment lacked `requests`. The scoped recovery installed the existing repository's five pinned requests dependencies from cached wheels with `--require-hashes`, without modifying requirements. The previously blocked module then passed all 9 cases, with no skips. The broad suite was not rerun as one command, so the first canonical invocation remains recorded as failed; these follow-up results resolve its specific missing-dependency blocker.

After integration, CI policy, the early Android workflow success/failure regression, generated repository references, architecture index and app audit checks passed. Android regex validation reported zero errors (4,069 literal patterns checked, 286 dynamic patterns explicitly skipped). Resource preflight passed for 71 XML files, icon references matched, and `git diff --check` passed. Required GitHub checks, Android coordinator/device execution, merge and publication are still pending.
