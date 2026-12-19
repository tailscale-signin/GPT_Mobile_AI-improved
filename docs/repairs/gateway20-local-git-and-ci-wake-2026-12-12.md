# Local Git workflows and resuming CI tasks

This review builds on draft PR #2651 at `39763c807`. The [ledger](../architecture/gateway-20-intelligence-10.json) now identifies 317 implementations and 83 partial requirements. Of those 400 requirements, 266 have evidence links. There are 713 current and 72 historical host records.

## Resuming CI work (AJ03)

The authenticated webhook route now requires the repository. Relay clients that sent an action without the repository need to forward the original signed GitHub payload. The normal polling path remains available when a notification is missing or unsupported.

A completed check, suite or workflow selects CI tasks on the same repository and commit. When GitHub supplies associated PRs, the selection also requires a listed PR. A terminal commit status can apply to all PRs at that commit. A synchronization event can target the previous head so the worker can observe the change.

Notifications during an inspection are coalesced. The scheduler retains a due marker until the worker checkpoints or a restarted Gateway claims the task. A new provider cooldown takes precedence. User pauses, other accounts and approvals remain unchanged. A notification can only schedule another inspection. The provider's fresh results and the existing acceptance checks determine what happens next.

## Local Git workflows (AL05)

A local operator can use a dedicated bare mirror already enabled in Gateway's desktop validation settings. Run these commands from the repository root. In an installed Gateway, run the packaged local_repository.py with its Python runtime. Use the installation folder containing the Gateway data directory as GATEWAY_ROOT.

```sh
python gateway/local_repository.py pin --gateway-root "$GATEWAY_ROOT" --repository "$REPOSITORY"
```

Set HEAD_SHA and POLICY_SHA256 from the returned head_sha and policy_sha256. Set BASE_SHA to the full comparison commit. Repeat the scope option for additional files or directory prefixes. Omit it to inspect the whole merge-base comparison.

```sh
python gateway/local_repository.py review --gateway-root "$GATEWAY_ROOT" --repository "$REPOSITORY" --head "$HEAD_SHA" --policy-sha256 "$POLICY_SHA256" --base "$BASE_SHA" --scope src/ --scope tests/
python gateway/local_repository.py validate --gateway-root "$GATEWAY_ROOT" --repository "$REPOSITORY" --head "$HEAD_SHA" --policy-sha256 "$POLICY_SHA256"
```

The local review compares committed objects without fetching, switching branches or running project code. Both sides of a rename must be in scope. A review describes paths and cannot attest to test success. Validation separately runs the host's approved command list in its pinned container with networking disabled. No remote credentials, arbitrary commands or replacement checkouts can be supplied through the CLI. Exit code 2 indicates a blocked or unsuccessful operation, including an out-of-scope change. No result grants permission to publish.

## Verification limits

The [ten new cases](evidence/gateway20-local-wake-2026-12-12/host.json) exercised a real temporary Git mirror and SQLite store. GitHub responses and container execution used controlled fixtures. The [refreshed cases](evidence/gateway20-local-wake-refresh-2026-12-12/) cover 132 affected records in 125 distinct tests. The 11 previously recorded scenario passes remain historical. The seven open [qualification scenarios](gateway20-branch-revision-review-2026-12-12.md) still need their target environments.
