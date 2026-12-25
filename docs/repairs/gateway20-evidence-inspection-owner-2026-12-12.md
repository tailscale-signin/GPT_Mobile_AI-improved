# Preserve the owner of retained-evidence authorization reads

The real workspace-command admission path called `EngineeringService.evidence_access`, which temporarily replaced an active job's persisted phase with `VERIFY`. The physical request trace correctly required the persisted phase, so an `IMPLEMENT` job was rejected as `EXECUTION_OWNER_CHANGED` before the authorization request. Existing workspace-command unit fixtures replaced this access method and did not exercise the conflict.

Retained-evidence inspection now keeps the original job identity, phase and revision. Its private read-only copy receives a 90-second inspection lifetime, including when the persisted phase is `MERGE` or `VERIFY`. This lifetime is never saved or returned and does not renew execution. The transport refuses writes carrying the inspection marker. Both authorization calls use read-only credential access; the repository read also checks the account observed by the identity read. Cancellation and access revocation during inspection prevent delivery.

## Validation

`PYTHONPATH=gateway:gateway/tests python3 -m unittest -v test_gateway_evidence_inspection test_gateway_workspace_commands test_gateway_v14_engineering_backend`

**96 tests passed**, including nine new tests that use the actual `EngineeringService`, `GitHubEngineeringBackend`, SQLite store, encrypted evidence and physical request trace with simulated HTTP responses. The cases cover active lease preservation, expired execution without renewed write authority, paused/completed phases, read-only credential access, account changes, permission loss, cancellation, mid-read revocation, owner movement, and the bounded inspection lifetime in publication phases.

`bash scripts/validate-local.sh fast` passed CI policy and authority-boundary checks, then stopped at the inherited stale `criterion-incremental` evidence fingerprint for `GitHubTaskContinuity.kt`. This isolated worktree does not change that Kotlin file or regenerate the shared evidence ledger.

No live GitHub mutation or provider qualification was performed. The separate package/version implementation which exposed this problem is outside this fix.
