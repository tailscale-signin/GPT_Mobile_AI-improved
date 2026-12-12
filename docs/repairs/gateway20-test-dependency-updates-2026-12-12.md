# Test and dependency update owners

## Revision and scope

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Target PR: #2651, `feature/windows-native-benchmark-kit`.
- Selected base: `822c45f13d36a2737d9d11a4a492002125c59a29`.
- Isolated working branch: `continue-tests-dependencies-20261212`.
- Intent: finish the missing production owners for architecture requirements U06 and U07 while retaining the existing source, approval, execution, and final review boundaries.

## U06: test updates accompanying an implementation candidate

`test_update` starts with an exact retained implementation candidate and the `selection_id` returned by `affected_tests` for that candidate. The normal inspected-source proposal parser prepares test-only edits. Existing implementation bytes remain unchanged in the combined candidate. An update cannot silently replace a test already changed by the parent candidate, delete every changed test, edit production code, select stale discovery, or exceed the existing twenty-path candidate limit.

The same host-approved validator runs a selected test command against the combined implementation and test bytes. The retained candidate records its original patch, test-selection identity, updated test paths, test execution outcome, and the continuing full-validation requirement. Additional tests and incomplete dependency coverage remain explicit; passing a command does not establish total behavioral coverage.

Test workers now hold the same durable write leases as other editing workers. Their proposed edits must use `test_update`, and only test paths can be changed. Their ordinary scoped reads, original-source exposure requirements, cancellation fences, and parent-selected inference route remain in effect. The parent still selects the resulting candidate for complete review and publication.

## U07: host-approved dependency resolution

`dependency_update` discovers bounded recipes in the immutable admitted host validation policy. A recipe identifies exact manifest and lockfile paths, one approved resolver command index, and all required compatibility command indexes. A model can select a recipe; it cannot supply an executable command, enlarge output paths, change policy, or enable network access.

Example recipe inside an existing host validation policy:

```json
{
  "dependency_updates": [
    {
      "id": "application-lock",
      "manifests": ["package.json"],
      "lockfiles": ["package-lock.json"],
      "resolver_index": 0,
      "compatibility_indices": [1, 2]
    }
  ]
}
```

The selected candidate must already contain a manifest change. The resolver runs in the existing isolated, network-disabled validation container against that candidate. It may generate only the declared lockfiles for the returned patch. Manifest inputs must remain identical. Bounded regular UTF-8 outputs pass the existing secret-publication scan before private artifact retention. The original candidate's other changes are preserved, and compatibility checks run in fresh checkouts containing the complete generated candidate.

Each attempt keeps its original candidate, policy, source, account, and task binding. Generation and compatibility checkpoints survive database reopen. An unknown resolver outcome blocks replacement attempts. `operation: reconcile` consults the existing validation resource journal; a confirmed absence of unretired physical resources permits an explicitly new attempt ID, while retaining the original outcome as unverified. No missing output is promoted to success.

The publication validator also reruns every configured resolver in verification mode. If it changes a proposed lockfile, final validation fails with `LOCKFILE_DRIFT`. The independent full-validation verifier requires the matching unchanged-lock receipt. A dependency update reports `READY_FOR_REVIEW` only after its declared compatibility commands pass; the complete publication gate remains required.

Every command also retains bounded initial and final hashes for every recipe's declared manifests and lockfiles. This check covers serial commands, compatibility checks, and each separate parallel checkout. A command that exits successfully after changing dependency inputs fails validation. Only the selected generation call may change its declared lockfile paths. The independent full-validation verifier requires an intact receipt from every command, bound to the original source and exact candidate; a missing receipt cannot be treated as compatibility proof.

Dependency work is owned by the parent because it spans manifest and generated-lockfile scopes. Active or uncertain resolver work prevents branch adoption. Current resolver paths participate in branch conflict checks, and completed candidate projections are invalidated when another source revision is adopted while consumed execution budgets survive.

## Validation scope

New behavior coverage runs actual Python unittest candidates and an actual deterministic offline dependency resolver through the production validator, artifact owner, and SQLite checkpoint path. The tests substitute Docker transport with isolated host execution; these receipts are host behavior evidence, not an installed-Docker, Windows, Android, live-provider, or end-to-end qualification claim.

The test-update regressions verify combined candidate bytes, stale selections, rejected production edits, test-worker authority, overlapping test edits, and retained replay. Dependency regressions verify lockfile generation, exact compatibility, full-validation drift rejection, mandatory receipt verification, SQLite continuation without repeated generation, uncertain-outcome retirement, unchanged manifest inputs, compatibility failure, host-policy changes, scoped-worker rejection, and branch invalidation.

Adjacent regression coverage includes `test_gateway_v14_validation`, `test_gateway_validation_pause_resources`, `test_gateway_workspace_checks`, `test_gateway_workspace_guidance`, `test_gateway_workspace_discovery`, `test_gateway_workspace_evidence`, `test_gateway_worker_contracts`, and `test_gateway_workspace_intelligence`. The root integration must regenerate package/source-reference metadata and execute the canonical fast gate against the combined branch.
