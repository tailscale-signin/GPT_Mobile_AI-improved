# Gateway connection ownership and qualified read routes

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651.
Integration branch: `work/provider-adapters-20261212`.
Initial inspected PR revision: `822c45f13d36a2737d9d11a4a492002125c59a29`.

## Implementation provenance

The current PR had a shared ordinary metadata pool, but paired TLS requests used
an unbounded client map, and retained engineering work could not select a
qualified alternate address. Two completed, committed implementations existed in
clean local repository worktrees and were absent from both this inspected PR
head and the later observed remote `f393629b8`:

- `990a22b11f0369197f0029e37b5beb85d5a52df7`, authenticated connection lifetime
  ownership, was reviewed and cherry-picked as `6cd6efc31`.
- `13746ee69bd92f286758dccb8b9eeadb25e93c3e`, qualified saved-task read handoffs,
  was reviewed and integrated on top of the same connection owner.

The second integration preserves this branch's current store transaction and
ViewModel state. It adds the handoff-history invariant inside that existing
transaction and read-route fields inside the existing ViewModel. The source
commit also assumed separate history-search and observation-inventory changes
that were not present here. Those unrelated additions were not imported as
conflict resolution. The portable workspace harness was adapted to compile this
branch's actual store save/record/events and polling/handoff declarations.
Historical receipts imported with those original commits remain historical;
the new execution receipts below bind this integrated source.

## Runtime behavior

The central `GatewayConnectionOwner` bounds authenticated clients to eight
active or retiring entries. Healthy sequential requests reuse the same identity
and socket pool. A request holds its resource until response consumption,
failure or cancellation is complete. Retirement prevents a prepared request
from dispatching but does not cancel an accepted operation. An active resource
keeps its capacity reservation; a failed close is retained for cleanup instead
of being counted as available capacity. Network-epoch changes retire clients at
the next acquisition or start fence.

`GatewayControlRepository` remains the sole paired credential owner. It checks
the current saved grant after signing and immediately before dispatch, and
retires replaced or revoked authority. Safe GET recovery applies to the actual
selected TLS pool, with fresh signatures and the existing two-attempt ceiling.
The engineering, saved-job and conversation-command callers hold the same
response-lifetime lease. Mutation callers acquire a lease without adding a
retry or resubmission loop.

The Gateway settings UI accepts an explicit alternate HTTPS address. The
existing certificate fingerprint, hostname/SAN validation, device key and token
authenticate it; a signed settings response must repeat the exact installation,
principal and role. Up to eight qualified aliases are retained in the existing
private vault for 24 hours. Qualification does not change the selected primary
endpoint, pairing grant or any task's mutation owner. Changed/revoked grants,
expired or removed aliases and requalified identities invalidate old selections.

An accepted engineering task can explicitly select one of those qualified
addresses for reads. Its `GatewayReadRouteScope` retains the original profile,
endpoint, installation, principal, request, job, execution-binding identity and
hash, request hash, repository, branch, task scope, source identity and
conversation. A `PREPARED` handoff with its original cursor and revision is
saved before the first task GET. Only a validated response for that exact task
advances the cursor and records `OBSERVED` in the original store transaction.
Interruption leaves the same prepared handoff resumable. Missing checkpoints,
privacy changes, foreign task responses and failed observation saves never
create a replacement task or erase the original receipt.

The alternate route is confined to GETs for that saved task and its required
identity/capability metadata. Current binding and alias authority are rechecked
at dispatch and again before the response is accepted. The original endpoint
continues to own workspace commands, pause/resume, approvals, candidate restore
and other writes. A handoff changes observation transport only; it does not
transfer an executor lease, branch mutation authority or merge approval.

## Executed validation

The pinned Ktor/OkHttp runner executed **42 JUnit cases**, including real
loopback TLS sockets and JVM ECDSA signatures. It verifies healthy socket reuse,
actual selected-pool eviction, pin and hostname rejection, capacity/retirement,
network-epoch changes, canceled consumers, a started POST completing after
retirement, lost POST response without replay, revoke/signing races, alias
qualification and expiry, identity mismatch, removal/revocation during a
response, and multiple independent installations.

The workspace runner executed **66 JUnit cases** against current production
workspace/observation owners and exact repository/store declarations. Its ten
handoff cases verify preparation before GET, original scope and cursor,
interrupted read restoration, checkpoint failure, stale taps/privacy changes,
revocation during response, foreign task/binding rejection, terminal-task
readback, immutable handoff history and failed second-checkpoint retention.

Both suites passed with `inputs_unchanged: true`, no test failures or skips.
The 24 original connection cases are included in the 42-case result and are not
counted again. Kotlin lint 1.3.1 passed on every changed Kotlin source/test file.

```text
python3 scripts/validation/gateway_connections_host.py \
  --dependencies /workspace/scratch/511ebbc5a602/dependencies \
  --transport-dependencies /workspace/scratch/74e717271d70/connection-dependencies \
  --out /workspace/scratch/f86bf2cb2234/provider-route-owner-verification

python3 scripts/validation/gateway_workspace_observation_host.py \
  --dependencies /workspace/scratch/511ebbc5a602/dependencies \
  --output /workspace/scratch/f86bf2cb2234/provider-route-workspace-verification
```

Tracked current receipts and logs:
`docs/repairs/evidence/gateway20-connections-integration-2026-12-12/{connections,workspace}/`.

This establishes the supported implementation paths for F09, F08, F06, F04 and
the authenticated transport coordination in F01. The full Android build,
Android Keystore, actual Room-generated storage, Compose/Hilt integration,
physical LAN/Tailscale authentication and transitions, Android process death
and suspended-device recovery were not executed. Those qualification claims
remain open. The architecture ledger and generated manifest changes belong to
the integrating root change.
