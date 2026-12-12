# Extensibility implementation, bottom-up

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; parent draft PR: #2651.
Base: `feature/windows-native-benchmark-kit` at
`822c45f13d36a2737d9d11a4a492002125c59a29`; working branch:
`work/extensibility-security-20261212`.

Intent: address AL10, AL09, then AL08 without turning host-only observations
into native-platform qualification or granting new worker authority.

## AL10: portable compatibility qualification

The dedicated compatibility runner executes the real protocol, signed-plugin,
worker-contract and local-Git suites in isolated processes. Its receipts bind
the exact Git revision and all Gateway Python inputs, declare CRLF-to-LF
normalization, retain every executed case and reject skips, expected failures,
empty suites, timeouts and changed source. Matrix reconciliation requires the
same test inventory and same workflow run across Linux, Windows and macOS,
each on Python 3.12 and 3.13. Missing or repeated cells remain failures.

This is portable Gateway contract coverage. Installed Windows, Android,
physical GPU/NPU, deployment and live-provider qualification retain their
existing separate gates. A local Linux receipt cannot establish other systems.

Local Linux/Python 3.12 ran 31 portable production cases and four matrix
evidence controls. All passed with no skips. Other platform/runtime cells are
not inferred from this run and require the new hosted matrix.

## AL09: authenticate local plugin files and delayed dispatch

The existing trusted Ed25519 configuration signature can now include a bounded
inventory of the executable and explicitly reviewed package/script files.
The signing CLI pins the absolute command plus requested files. The host can
require this inventory for all external MCP connections. The runtime checks
stable regular-file bytes before spawn and physical protocol writes, rejecting
missing, replaced, oversized or changed content even when size/mtime match.

Signed configuration, capabilities and file pins are rechecked inside the pipe
writer lock. Revocation while the writer waits prevents dispatch. Revocation
after the external operation responds withholds its result while retaining
`RESPONDED / WITHHELD_AUTHORITY_CHANGED`, so the original write cannot be
misrepresented as undispatched or become an automatic retry.

Validation: nine signed-MCP cases (including six new behavior regressions),
28 GitHub credential-suspension cases and 27 reliability-fault cases passed.
The subprocess cases exercise the real signed MCP loader and protocol writer.
No Windows/macOS result is asserted locally. File pins cover their explicit
inventory, not arbitrary transitive dependencies or hostile privileged changes
to a running host. Android external marketplace/MCP loading remains a separate
integration scope; this record does not qualify that loader.

## AL08: qualify the existing delegated-worker owner

The existing `AgentRuns` owner already dispatches configured cloud and isolated
container workers under the parent's lease, scope, explicit user consent and
durable operation journal. Its workspace list, status, import and control
projections now distinguish runtime/account readiness from one retained
execution qualified against independent host checks.

An execution is qualified only when the encrypted original objective, current
source, confirmed operation history, completed remote identity, source-attributed
candidate bytes and the parent's complete host validation agree. The existing
full-validation verifier independently checks every approved command and named
acceptance case. Provider completion, exploratory checks, stale source, skipped
tests, an unknown mutation or a different candidate cannot establish a pass.
Reports expose unresolved observations and deterministic receipt hashes, never
new mutation, credential, parent-completion or publication authority. Inspection
does not contact the provider, restart a worker or resolve credentials.

Validation: seven production journal/artifact/qualification regressions and all
76 existing agent-adapter cases passed. The new regressions use real SQLite,
encrypted artifacts and the production full-validation verifier with a
controlled provider transport; the named report command actually executes on
the host. This is not live Cursor/Jules/Copilot or physical distributed-system
qualification. The portable CI matrix now includes the seven execution-gate
tests. The package owner requires the new module before runtime composition.
