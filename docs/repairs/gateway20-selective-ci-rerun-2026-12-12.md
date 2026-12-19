# Gateway 20 selective CI rerun checkpoint — 2026-12-12

Product revision `bd52f27915efc9ba8d2b0a3f531478cb577212c9` is based on concurrent revision `5c0de4e344836b6b23a560d9466dba95220840c2`; its tree `5534da3ab9591c36eb60afc815a50e4da5d04723` exactly matches the tested combined checkout.

The normal Android GitHub CI mutation path now requires an exact 40-character workflow head and positive run attempt for rerun or cancellation. The repository-status UI carries the attempt it independently observed. A selective rerun dispatches only GitHub's `rerun-failed-jobs` endpoint and only for an exact completed attempt with an eligible failure conclusion. Active, successful, neutral, skipped, unknown, stale-attempt and changed-head observations cannot dispatch that mutation. Mutation receipts remain attempt-specific and require read-only reconciliation.

The portable admission owner passed all five host JUnit cases. The combined canonical fast gate passed 1,445 reported cases with seven declared environment skips, and the preserved concurrent benchmark qualification suite passed all 52 cases. Ktlint 1.3.1 passed the seven changed Kotlin files. The source-bound receipt is [host-receipt-v1.json](evidence/gateway20-selective-ci-rerun-2026-12-12/host-receipt-v1.json).

Requirement X09 remains `PARTIAL`. This host run executes the admission policy, not the Android/Ktor integration class, authenticated live GitHub mutation, job-dependency selection performed by GitHub, or a hosted Android build. The unavailable Gradle 9.8 distribution prevented the focused Android unit slice in this worker. No workflow was rerun merely to manufacture qualification evidence.

The architecture remains incomplete: 226 of 400 requirements are implementation-identified, 174 remain partial, 11 of 18 mandatory scenarios are passed, and release progression is still blocked on complete exact-head qualification.
