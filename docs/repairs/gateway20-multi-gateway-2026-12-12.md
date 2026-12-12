# Registered Gateway instance isolation and recovery

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651. Inspected source:
`822c45f13d36a2737d9d11a4a492002125c59a29`. This is the AL07 step of the
requested bottom-up implementation pass.

Saved profiles already retain independent encrypted configuration, installation,
account and credential-record identities through `GatewayKnownProfileStore` and
`GatewayVerifiedScopeStore`. Engineering bindings retain their original endpoint,
Gateway and principal. No routing substitution is added.

The missing recovery behavior was fairness across those instances. A Gateway
with many saved jobs could take every polling slot before a second Gateway was
observed. A stalled read could also consume the complete resource slice. Recovery
now groups the original request IDs by their retained installation/account identity,
rotates across instances, and preserves oldest-attempt ordering within each group.
Unknown registrations remain separate. Selecting a group does not grant access.

When several requests are waiting, each read receives at most eight seconds.
Timed-out reads retain their attempt and cursor, then allow the next eligible
Gateway to proceed within the original shared time, job and page limits. A single
request retains its full existing slice. Cancellation still propagates, foreground
controls still preempt passive reads, and no observation submits a new task.

Review also fixed two timeout classification paths: exhausting a slice after a
transport failure cannot convert that failure into normal deferral, including
when a workspace follow-up remains pending. Actual resource-policy deferral keeps
its existing behavior.

## Observed validation

The existing source-bound host runner compiled the complete portable observation
owners and executed **103 Kotlin tests and three SQLite behavior tests**, all
passing. Ten new regressions cover cross-instance fairness, large queues, unknown
registrations, repeated slices, original request scope, stalled peers, shared
deadlines, single-request budgets and follow-up failure classification. Ten prior
ledger records were requalified using the same run. The first failing timeout
classification run and subsequent passing receipts are retained in
`evidence/gateway20-multi-gateway-2026-12-12/`.

Changed Kotlin files pass the repository's pinned ktlint formatter. The full
Android/Hilt/Room/HTTP integration and actual installed multi-host behavior remain
separate qualification gates. These host tests do not establish physical Windows
or Android acceptance, CI completion, merge approval or publication.
