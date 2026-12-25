# Gateway authenticated connection lifetime and recovery — December 12, 2026

## Scope and source

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, parent PR #2651. The isolated
working branch is `partials-android`, starting at
`5a3ecece71eaa8238b69be61c4f5ef2583025430`. This integrates the earlier
authenticated-connection implementation with current pause/resume controls.
The exact working-tree bytes are identified by the attached host receipt.

The change completes authenticated client reuse and lifetime handling. Ordinary
Gateway metadata already used a shared read pool. Paired requests selected a
separate pinned TLS client, but stale-socket recovery still evicted the ordinary
read pool. The paired-client map also had no capacity or retirement policy.

## Runtime behavior

`GatewayConnectionOwner` bounds retained client resources to eight entries in the
production transport, including retired clients with unfinished requests. It
reuses a healthy client for the same authenticated identity and evicts an idle
least-recently-used entry when capacity is needed. Full capacity with active or
unretired resources rejects another admission rather than cancelling an existing
request. A failed cleanup keeps its capacity reservation for a later cleanup
attempt.

Each signed request holds a client pin until its entire response consumer exits.
Success, parser failure, stream termination and coroutine cancellation release
that pin. A prepared request cannot start after its client is retired. A request
that already started keeps its original client and response ownership until it
finishes. Pool retirement does not rewrite a task, command, cursor, deadline,
execution lease or uncertain mutation receipt.

The paired pool identity includes the endpoint, certificate fingerprint,
installation and a digest of the device key alias and credential. Connected
account settings have a separate account-bound identity in the same bounded
owner. Raw credentials are not added to connection diagnostics or retention
metadata. Certificate pinning, certificate validity, the normal hostname/SAN
check, exact request signatures and explicit request headers remain in force.
Redirects and implicit engine retries remain disabled.

`GatewayReadConnectionAttempt` retains the first selected authenticated route for
one logical safe read. A stale-socket retry evicts only that attempt's actual
idle pool and applies its cooldown to the actual paired TLS endpoint. The retry
receives a fresh nonce and signature. A changed grant or an unpaired replacement
cannot be adopted midway through the retry. The existing two-attempt ceiling and
outer read deadline remain intact. Mutation calls acquire and release the same
lifetime pin without adding a retry loop.

`GatewayControlRepository` retires the previous connection after a durable grant
replacement or revoke intent. Signing may suspend, so preparation rechecks the
retained binding after signing. The final dispatch guard serializes one more
exact authority check and client start with the repository's existing profile
mutex. That closes the interval between a durable revoke write and asynchronous
client cleanup. The mutex is released before waiting for an HTTP response; an
already started operation still returns its original outcome.

The existing network epoch retires old network clients at the next acquisition
or prepared-request start. Active requests continue to own their original
outcome. This introduces no alternate-address selection or new execution owner.

## Executed validation

The portable runner compiles the complete production connection owner, paired
transport, control repository, control models, bounded response reader and
connection retry policy. It uses the repository's pinned Ktor 3.6.0, OkHttp 5.5.0
and serialization dependencies, checked against the committed Gradle verification
manifest. Its TLS listener verifies real JVM ECDSA signatures and returns the
observed peer port, so socket reuse and pool replacement are observed directly.

Command:

```sh
python3 scripts/validation/gateway_connections_host.py \
  --dependencies /workspace/scratch/511ebbc5a602/dependencies \
  --transport-dependencies /workspace/scratch/74e717271d70/connection-dependencies \
  --out /workspace/scratch/f4e3eed131a1/android-connections-final-v2
```

Result: **24 JUnit cases passed**, with `inputs_unchanged: true`. Compilation
produced no warnings. The test runtime reported the absence of an optional SLF4J
logging provider and used its no-operation logger.

The executed cases include concurrent use, bounded capacity, exact selected-pool
eviction, cleanup failure retention, healthy TLS socket reuse, grant separation,
certificate and hostname rejection, a fresh-nonce safe GET retry, rejection of a
changed retry authority, network-epoch retirement, cancellation, an accepted POST
finishing after retirement, a lost POST response without replay, durable revoke
and repository recreation, revoke during suspended signing, and the interval
between durable revoke persistence and client retirement. The multiple-instance test
authenticates two separately registered installations, revokes only the first,
recreates the repository from its retained store, rejects the revoked profile and
continues to reuse the second installation's original healthy TLS connection.

The [retained receipt](evidence/gateway20-partials-android-2026-12-12/connections/receipt.json) has SHA-256 `800a46fcee21f77aef5fbdacdf9862cbb1050a136a7f0757cffe8e8ca531fcba`. The original receipt had SHA-256 `19d3a0ef67f6f50e820796ff77eadeba1baae8d89e305db527d536fa5478d041` before removing a final blank line from the archived log.

The existing Android paired-transport regression also now supplies an actual
connection owner to the real EngineeringClient, JobClient and conversation-command
callers. It checks selected-pool eviction, caller pin release and cancellation.
That Android test population was updated but **was not executed by this portable
runner**.

## Qualification limits

Android Keystore, profile admission, app health and encrypted SecretVault storage
are explicit host boundary ports. The locality and premature-close classifiers
and SecretVault interface are exact declaration slices with their original file
and declaration hashes in the receipt. The Android framework, Hilt construction,
full caller integration, physical LAN/Tailscale authentication and interface
changes, process termination and device sleep were not qualified. The existing
8960 MiB full-Android admission gate was not bypassed.

This evidence supports the concrete authenticated reuse and connection-lifetime
behavior in F04 and the central authenticated-client coordination portion of
F01. It does not establish a general alternate-route registry, cross-route work
migration or execution-lease transfer. F09, H06 and H07 need their own owners and
behavioral evidence. No mandatory live qualification scenario or architecture
ledger status is changed by this patch.
