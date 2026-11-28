# Intelligent execution: one admitted task and verifiable outcomes

This implementation follows the November 28 diagnostic audit of PR #2651. It
extends the existing runner, Gateway supervisor, source receipts and admission
controller. The task checkpoint is
`docs/repairs/intelligent-execution-audit-2026-11-28-task.json`.

The initial implementation parent was `08a32dd915e0db0a3da59e03ad7224f04dc2a71a`.
Concurrent bilingual recognition and audio-timed caption work at
`527521ef05326079b02498a1b40ac012303ee5e8` and subsequent caption benchmark
continuation identity work at `0808822b653368279a587bc9bd2d167080777a81`
and multilingual acoustic-alignment work at
`b535016b5f387005f45de56277a96a7c75bce64f` were incorporated before integration.
Neither a prior diagnostic export nor an earlier green check qualifies the
combined branch. Final PR, main and publication evidence belongs to their exact
revisions and workflow attempts.

## Preparation and dispatch share one contract

`PreparedTurn` freezes selected tool definitions and delivered replay before an
asynchronous provider serializer starts. Its schema and replay identities travel
through `PreparedTurnScope` into the existing `RequestAdmission` path. Normal
rounds, saved-page delivery and continuation sessions use the same preparation.
`PreparedModelRequest` retains the actual final serialized bytes. Its receipt
binds the wire digest, capacity, permission revision, output allowance and
measurement provenance. A provider-neutral preparation digest is not presented
as the final wire digest or as proof that the model inspected a source.

The measured route uses the selected direct private llama.cpp server's complete
chat input-token endpoint, including tools and template controls. It requires an
observed model, build and template identity, sends through ordinary authorization
and privacy checks, and revalidates the runtime after counting. A cached count
still needs a fresh matching runtime. Changes to the body, selected model,
template or authority invalidate the observation. Unsupported routes retain the
explicit estimate and safety allowance. This does not increase a context limit,
select a different model or permit a private request to use a public route.

Existing replay fitting preserves mandatory instructions, current user input,
pending call/result pairs and exact owed pages before optional history. Removing
content from a prompt does not delete its retained source receipt; retaining it
on disk does not prove provider delivery. The existing delivery intersection,
irreducible-shortfall reporting and request byte limits remain authoritative.

## Select work from the remaining requirement

The existing `GitHubNextActionPolicy` and `GitHubInvestigationProgress` select
reuse, acquire, verify, wait, reconcile or discovery based on evidence gaps.
`ToolSchemaProjectionCache` reuses only an identical full tool definition,
including its documentation and contract. Current tool authorization still runs
at execution. A schema cache never supplies missing execution permission.
When the criterion moves to wait or verification, the catalog retires its old
acquisition focus rather than keeping unrelated discovery actions pinned.

Unchanged failed dispatches remain governed by `ProviderDispatchRetryGuard` and
the existing changed-input recovery rules. An unknown write outcome retains the
original operation identity for readback. Required inventory pagination remains
incomplete until its cursor and coverage prove otherwise. A newer branch head
invalidates revision-bound CI/source evidence.

Three existing stores keep distinct roles: repository maps and source blobs
describe a revision; task checkpoints retain accepted intent, receipts and
unfinished work; engineering memory supplies scoped historical hints. A previous
repair is a candidate to investigate. It cannot satisfy current acceptance.
Local assistance and delegated workers retain the selected profile, explicit
consent, privacy restrictions and bounded task reservations. Configured,
available, selected, executed and verified remain separate observations.

## Gateway observations and durable ownership

Passive job readers share short-lived identity/contract observations within the
same authorization, profile and network identity. Mutation admission still forces
fresh identity, and late reads must match the current authority before publishing
their result. A result observer retains the accepted job ID and its server retry
guidance; a reconnect does not silently create another job.

The retained-job observer exposes progress revision, hashed generation, local
heartbeat and progress receipt ages, wait reason and next permitted observation.
Heartbeats do not establish useful progress or completion. Recovery consumes the
existing supported event replay in one bounded slice, then uses the same shared
saved-result reader. Stream cooldowns remain ordinary waiting states; Retry-After,
original job identity, selected profile and privacy fences remain authoritative.
Observing state starts no autonomous timer or mutation.

Repository map synchronization uses bounded coordination for repository/ref
scopes. Independent repositories can proceed within the global bound; work for
the same scope remains serialized. Interrupted accepted transfers keep their
cursor and checkpoint, and partial data cannot replace the last good snapshot.
Diagnostic failures retain typed prerequisites, hashed scope/revision identity
and explicit unknown or incomplete coverage.
Recovery also distinguishes the requested revision from the last verified local
manifest and pending transfer revision. It reports the retained offset and a
scope-bound cursor hash; only original checkpoint evidence can establish remote
acceptance. Bounded local reads recheck authority before publishing observations.

## Acceptance uses proof appropriate to the request

| Criterion | Required evidence |
| --- | --- |
| `SOURCE_CHANGE` | Relevant changed paths and current-source behavior/check evidence. |
| `BEHAVIOR_VERIFICATION` | Execution at the intended source; an unchanged path can pass without an artificial commit. |
| `REMOTE_ACTION` | The original authorized operation journal, confirmed response or independently reconciled remote state. |
| `DEVICE_QUALIFICATION` | Approved producer workflow, exact source/run/attempt, approved physical runner and trace bound to verified artifact bytes. |
| `RELEASE_PUBLICATION` | Exact merged commit, trusted build artifact bytes and a fresh matching non-draft release/tag/asset observation. |

Host-approved producer policy is frozen at admission. Model output cannot nominate
its own trusted producer. Device and publication evidence validates the workflow
digest, workflow run, artifact digest and report identity. A manifest claim alone
does not establish a binary digest: the verifier hashes the named member of the
verified archive. Publication also resolves the tag to the intended commit and
compares the live asset's digest and size.

Approved post-merge criteria may permit `merge_ready` while remaining unpassed.
They become passed only after their requested evidence exists. This avoids a
circular publication prerequisite while preserving truthful final completion.
For explicit non-source criteria, preflight can resolve one complete, unique
open PR on the already selected repository/source branch and exact head. Android
retains its normalized number, head and base; admission rechecks it. Missing,
ambiguous, incomplete or changed PR observations remain blocked. Draft-repair
branch creation keeps its existing separate semantics.
Issue closure, successful HTTP handling, verified behavior, merging and publishing
remain separate outcomes. An inaccessible/not-enrolled status cannot become a
successful merge merely because its handler returned normally.

## Voice, rendering and diagnostics

Android recognition error 10 retains its platform meaning and local retry pacing,
while an error before readiness does not claim a verified quota or reset time.
The report includes the observed phase, capture state and bounded microphone
owner/generation evidence. Recorder destruction must be confirmed before its
lease can be released; stale callbacks cannot release another owner's lease.
Shared speech preparation emits one correlated cancellation/failure outcome and
retains the selected backend identity. A selected GPU/NPU or timing mode is not
proof of physical execution or acoustic alignment.

Network diagnostics default to one bounded observation through response headers.
It records an opaque path identity, timing, status, numeric retry guidance and
known response length. Body completion and domain interpretation remain unknown.
Explicit header detail uses bounded, sanitized snapshots tied to the same
exchange and original capture generation. Clear, privacy and setting changes
invalidate late observations; bodies, URL credentials and query data are absent.

Live Markdown syntax now uses the existing bounded, conflated background
preparation queue. Streaming and private content cannot enter shared settled
syntax caches. Final content, reference definitions, font/theme changes and
ownership transitions retain their original semantics. The release benchmark
adds rich Markdown streaming while typing and changing layout settings.

## Validation boundaries and release procedure

Source-bound host receipts accompany each work package. They identify actual
production sources, test counts, substituted platform ports and unexecuted
integration/device boundaries. The retained-history SQLite regression explicitly
denies all writes while attributing its no-write assertion to the requested read
context. A deterministic concurrent write probe stays rejected; background
maintenance is not misclassified as a saved-read mutation.

Run generated-reference, diagnostic-contract, source-inventory, package-manifest,
dependency, secret, resource and repository policy checks on the combined tree.
Run the canonical Gateway suites and Android unit/build/security/emulator gates.
Do not weaken compile-memory guards to obtain a local result on an undersized
host. Required PR verification and CodeQL must be green on the current head;
main must independently qualify before the signed publisher completes.

Actual publication requires observing the non-draft release, exact tag commit,
expected signed artifacts and their verified digests. A successful build or a
release-upload intent alone is not publication.

The audit's discovery-count, passive-read reduction and frame-latency targets
remain measured-scenario goals. Host regressions cannot establish handset
microphone behavior, acoustic caption error, GPU/NPU execution or a release
performance improvement. Those claims require the matching physical-device,
model, thermal state, route and trace evidence.

## Validated metadata observation summaries

Only actually parsed, validated selected-model capacity observations can be
coalesced. Identical values share bounded omission counts within their authorized
scope and original capture epoch. Changes, unknowns, failures and cancellation
remain individual and flush earlier summaries. Physical HTTP records remain
separate, and capacity validation never asserts completed inference.

## Diagnostic counts retain their evidence scope

Provider transport boundaries expose physical attempt identities independently of
logical invocation IDs. Serializing or preparing a request does not establish a
physical dispatch; transmitted-body/header observations remain separate from
successful inference. Missing identities and bounded retention stay explicit.

Acceptance projections retain only hashes of explicit pending dependency IDs.
The export counts the latest retained snapshot for each task, deduplicates shared
dependencies within that task, and discards superseded blockers. Partial pages,
missing dependency evidence, conflicting snapshots and identity limits keep the
overall count unknown while exposing the observed lower bound. Correlated incident,
recovery and invocation counts remain separate, and independently confirmed defect
count remains unknown.
