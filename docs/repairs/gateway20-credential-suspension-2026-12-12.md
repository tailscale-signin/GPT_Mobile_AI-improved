# Managed-host GitHub credential suspension

## Scope and ownership

This change adds an explicit host suspension and resume command for the managed
Gateway's GitHub credential use. It uses the existing desktop control journal,
its command receipts, and its compare-and-swap revision checks. It does not add
a credential broker, rotate a token, or create a second policy store.

The implementation was developed in an isolated worktree from
`42e282e76bbca172ce2dbc028e21aecb907af9ac`, then rebased onto the delivered
`8bb1e546b503ca4f22d0989d868d1daaac1e2818` tree. The latter's graph physical-request
observer and shared encryption-key retention guard are preserved. The final
native HTTP check follows the graph observer's potentially blocking `started`
callback.

AC10 remains **PARTIAL**. Its criterion is “Support revocation and emergency
suspension of credential use.” This evidence covers managed-host GitHub
suspension and explicit resume. It does not establish every provider's credential
lifecycle, GitHub-side revocation, Android-direct credential use, or revocation
of secrets already delivered to an independently running external process.

## Host command and recovery

On the native Gateway GitHub page, **Suspend GitHub connections** and
**Resume GitHub connections** submit a single-field command through the existing
`control-settings-patch` IPC operation. Both require a host confirmation. The
payload retains the observed installation, principal, settings revision and a
fresh command ID:

```json
{
  "owner_principal": "local:single-user",
  "installation_id": "<observed installation>",
  "expected_revision": 12,
  "command_id": "desktop-<new command id>",
  "changes": {"github_credentials_suspended": true}
}
```

Only authenticated local IPC supplies `local=True` to `ControlStore`. Supplying
the string `local:single-user` through a connected-account route does not grant
that authority. Paired and connected-account settings grants cannot include the
new host-only field. The command must contain only this field, with an exact
JSON boolean.

An accepted command updates both desired and effective policy in one SQLite
transaction, immediately. It does not wait for jobs to become idle or for the
Gateway to restart. The policy survives reconstruction of the control owner and
runtime clients. Runtime settings observations cannot overwrite it.

The existing journal makes repeated delivery inspect the original receipt;
changed contents under the same command ID conflict. A stale revision cannot
resume the host. Replaying an older accepted resume after a later suspension
returns its superseded receipt without reapplying it. The native page disables
new changes while an earlier native settings command has an unresolved receipt
and links to the existing Settings receipts view. It does not automatically
retry a command with a newer revision.

**Remove stored token** remains available during suspension. Removal keeps its
existing semantics: after an explicit host resume, resolution may again select
the dedicated environment credential or the configured GitHub MCP connection.
While suspended, resolution stops before all of these sources. Suspension itself
does not remove or modify Windows credentials or MCP configuration.

Local settings access and ordinary paired-owner access remain available for
recovery. PAT-derived account admission is unavailable before the saved PAT is
read; its retained generation binding resumes unchanged after the explicit host
command. Historical task status and receipts remain available through their
existing authorization paths.

## Enforced boundaries

| Existing owner | Suspension check |
| --- | --- |
| `desktop/control_store.py` | Sole durable policy owner and read-only policy reader; malformed or unavailable existing policy fails closed. |
| `desktop/account_address.py` | Before reading the saved PAT to derive a host account-admission key; existing PAT-bound grants revalidate through this owner. |
| `desktop/github_setup.py` | Before Windows/environment/MCP credential resolution, before an explicit connection probe, and after each API governor admission. |
| `desktop/native_bridge.py`, `desktop/native/MainWindow.Tools.cs` | Existing host command/receipt flow, observed revision and installation, explicit suspend/resume; unresolved commands use the existing recovery UI. |
| `desktop/workspace_actions.py` | Suspended status and token removal stay local; connect/test cannot dispatch or save a credential. |
| `v14/engineering_backend.py` | Before token resolution; after API queue admission; after mutation/graph observation callbacks; before actor verification; after loading a retained completed API result. |
| `v14/engineering_release_checks.py`, backend log download | Before both authenticated GitHub and subsequent private signed-storage requests, after each observation context is entered. |
| `v14/copilot_tasks.py`, `v14/repository_lifecycle.py` | Before captured-token use, after API queue admission and after durable request admission; rejected pre-dispatch receipts remain marked undispatched where that journal records the field. |
| `desktop/repository_validation.py`, `v14/engineering_source.py`, lifecycle `SafeGit` | Before authenticated Git process launch, including after mirror preparation locks, environment preparation and host process setup. |
| `v14/mcp.py` | Before identified GitHub connection spawn, handshake and call; after call-lock queueing and inside the final pipe write lock, immediately before writing a new request. Cancellation notifications and protocol replies remain available. |
| `v14/tools.py` | Before action admission, after loading a retained action result, before physical MCP invocation and after immutable-result waits. Connection revision and suspension are checked against one configuration snapshot at each boundary. |

The thin `v14/github_credential_use.py` adapter only reads the existing host
policy. Managed native GitHub access is always checked. MCP classification uses
the known GitHub connections, an explicitly selected engineering connection, or
configuration carrying the existing GitHub credential environment keys; tool
descriptions do not grant or define identity. Anonymous public repository
providers remain outside this credential-use boundary.

The policy reader creates no control store and resolves no secret. Pristine and
genuine pre-feature installations preserve their existing active bootstrap
behavior. Once the policy migration is present, missing fields, non-booleans,
conflicting desired/effective flags, duplicate fields, oversized or invalid JSON,
missing records, and unreadable journals refuse credential use. Runtime denials
use `GITHUB_CREDENTIALS_SUSPENDED` or `GITHUB_CREDENTIAL_POLICY_UNAVAILABLE` and do
not include token values or filesystem details.

## Jobs, concurrency and limits

The check admits each new request against the last committed host decision. A
request already handed to an HTTP transport, Git process or external MCP server
may finish. Suspension is not a remote cancellation or token-revocation API, and
there is no claim to recall previously delivered credentials. The final local
check and an external transport are not one distributed transaction.

An engineering job that encounters the denial pauses through its existing
`NEEDS_INPUT` behavior and does not automatically resume when the host policy is
cleared. Copilot and repository operations keep their existing durable ownership
and reconciliation rules. Neither suspend nor resume resets an uncertain write
receipt. The tests exercise a lost Copilot POST across restart and resume and an
unknown MCP mutation without a second dispatch.

## Validation

The final receipt and logs are in
`docs/architecture/evidence/gateway20-credential-suspension/`. The receipt records
the exact test selectors, individual test cases, source SHA-256 values, base
revision, result counts and verification limits. New tests are distinguished from
existing regression reruns.

The focused control/runtime/desktop run contains **71 passing methods**:
**47 new methods** and **24 existing control methods**. The new methods use real
SQLite control and operation journals, host command routing, credential-source
selection, and the production admission boundaries. External HTTP transports,
Windows credential access and process wires are isolated with fixtures; no live
GitHub mutation is performed.

The MCP pipe-lock case executes the production v14 wire writer with a mocked
stdin, holds its actual write lock, commits suspension, releases the lock and
proves that zero requests are written. Other deterministic queue tests commit
the policy through the real control owner at existing API-governor, journal,
mirror-lock or observation callbacks. Those are callback ports rather than live
GitHub latency tests. Desktop tests invoke `native_bridge` through the actual
`Controller` and `ControlStore` while manager IPC is isolated. They do not execute
the WPF visual tree.

The additional affected-owner selection passed **357 existing methods**, skipped
one method requiring Windows Credential Manager, and exited with three startup
errors. Two signed-MCP methods errored during package import. The MCP stability
class failed its setup, so its **17 methods did not execute**. All three startup
errors report the unchanged package manifest rejecting the modified
`desktop/account_address.py`; no integrity check was bypassed and no generated
manifest was changed in this workstream. These 19 startup-blocked methods require
the integrator's package refresh and canonical run. The selected run is recorded
as failed, rather than reported as a passing subset.

Across the two selections, **47 new methods and 381 existing methods passed**.
The receipt lists every result individually. The independent nine-case review is
recorded separately and is not added to these counts. It found no remaining
concrete blocking bypass in its stated managed-host scope after the signed-hop,
retained-result, graph-observer and MCP wire-lock corrections. Its reviewed
15-production-file aggregate SHA-256 is
`2b12611678bff265fed15a653e86d9d20e36a780dbb56fd55ba7b499187f9a20`, computed from
sorted relative path, NUL, file SHA-256 and newline records. The final passing
suspension suite and affected-owner execution used those same production bytes.

Native Windows/WPF execution, live Windows Credential Manager integration, live
GitHub requests, Android integration and a full canonical Gateway run for this
new source tree were **not executed by this workstream**. The release integrator
owns the canonical run and generated manifest/navigation updates. Prior full
Gateway results belong to their earlier recorded revision and are not reused as
validation of this change.
