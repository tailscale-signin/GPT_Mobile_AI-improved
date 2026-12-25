# GitHub conformance, transport and repository intelligence follow-up

## Revision and scope

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; PR #2651;
target branch: `feature/windows-native-benchmark-kit`.
The investigation started from `89110a52b680c3dcd9c869ddb310c9c35741cae0`,
which already includes the conformance/source-delivery implementation in
`b71131687b6`. The concurrent `9b6a92b4fc5` test-compilation correction was
fast-forwarded into this work without replacing the other worker's commit.
The later `35d7dc5d242` Portuguese speech commit was also preserved; generated
navigation and inventories were reconciled from both branches. Source-equivalence
checks retain the applicability of unchanged component test inputs.
The subsequent `33f9267f60f` issue sweep is preserved as well. Its exact graph
comparison-base validation is composed with this patch's query projections and
output allowance. Affected scoped suites were rebuilt against the combined
source, and two incoming graph guard cases were added to that validation.
The task checkpoint records subsequent integration and validation evidence.

The supplied main-branch conformance counts and older PR receipts are historical
incident evidence. They do not describe a new execution on this revision. This
change does not report 129/129 capabilities passing or a completed live fixture
lifecycle.

## Requested behavior and current implementation

| Area | Current behavior and this follow-up |
| --- | --- |
| Read-only and fixture suites | Existing read-only defaults and disjoint mode denominators remain. Fixture plans retain their exact approval, ownership, mutation and cleanup requirements. |
| Discovery dependencies | Existing PR/run/job/tag/source discovery remains. All dependent-read inputs and prior-action suppression now use the selected task/repository's observations, so a foreign inventory cannot supply an ID or suppress a local read. |
| Pagination qualification | Existing bounded first-page/one-hop checks remain separate from exhaustive inventory. A hop must occur after its issuing recipe, and each observed attempt counts once even when earlier pages issued identical recipes. |
| Stagnation | Existing revision-bound graph, prerequisite, source-delivery and pagination progress remains active. A changed timestamp, duplicate page or unissued continuation does not become progress. |
| Full source reads | Full-detail requests now use the same code-first immutable paging route. Wrapper metadata cannot displace a small source range; remaining source is addressed by its issued offset/cursor. The original result remains retained. |
| Replay and summaries | Consumed or duplicate GitHub observations retain useful structural facts and available issued handles. Original-source and current-projection identities remain distinct. A summary, truncated page or placeholder cannot acquire full-source delivery credit. Repeated summary prose is removed before useful paths, and preview completeness reflects the rows actually retained. |
| Verification reserve | Unstarted intent does not reserve speculative verification calls. Actual staged work, owned fixtures and concrete pending verification/CI work create bounded obligations; all existing hard budgets, verification gates and unknown-write reconciliation remain. |
| Literal search and warmup | Immutable-blob candidate filters remain the first lookup. Preparation now prioritizes selected PR/task paths, entrypoints, DI and feature metadata, then application/core implementation, then tests/configuration. A separate cached-only phase parses retained blobs without network; network batches fill missing blobs, and unchanged blob shards survive commit transitions. Cold paths retain bounded fallback and explicit partial coverage. |
| Caching | Existing source storage and mutable ETag revalidation remain. Full-SHA comparison pages now persist in encrypted source storage with exact request/page identity, original observation time and Link metadata. Forced-live reads, opt-outs and current authorization remain effective. Retention is capacity-bounded with no age expiry for immutable source. |
| Task context | Compact preparation consumes retained source first and returns pinned candidate ranges for cold files. Authorized background preparation hydrates missing source. Explicit `hydrate: true`, `verbose: true` or full response detail enables synchronous diagnostics. Repeated progress/test/limitation metadata is omitted before complete source lines. |
| Graph query | Query defaults select indexed, nonhidden nodes, ranked by task relevance and incident degree. Field projection retains node identity and graph qualifications. Separate node/edge continuation offsets prevent relationship records from being silently lost when a node page fills. |
| Evidence budgets | Native adapters receive the remaining allowance. Oversized generic records produce structural source outlines or useful projected rows, retaining available issued recovery recipes and lexical/coverage qualifications. The budget debits the final admitted bytes, including progress controls, and preserves unused reservation for later reads. |
| JVM resolution and ranking | A lightweight Kotlin/Java metadata pass recognizes packages, imports, aliases, declarations and extension receivers. Resolution retains ambiguity and external targets as unresolved. BM25F combines path, declaration and documentation fields before source selection; an available local encoder can rerank bounded class/feature summaries, including nonlexical candidates. |

## Reproduced defects

The selected-context regression originally chose issue 99 from another
repository instead of issue 42 from the selected repository. It could also use
foreign success to suppress a pending dependent read. The pagination regressions
originally accepted a page observed before its issuer and counted one later page
multiple times when the same recipe had multiple issuers. These controls fail
against the original production code and pass after the changes.

Transport controls cover a small full-detail source range surrounded by large
metadata, consumed/deduplicated results, restored summaries and actual cursor
continuation. Summary controls retain three useful paths within the existing
budget and distinguish omitted metadata from omitted paths.

Independent review also found that persisted comparisons and cached preparation
must not survive an observed access denial, a compacted page's digest must not be
labeled as its original full result, a stale indexing batch must not overwrite a
new priority generation, and graph qualifications must survive display
projection. These cases now have explicit lifecycle handling and regression
coverage.

## Preparation and retrieval behavior

The background queue retains the selected account, connection, repository,
commit and priority generation. It first schedules cached parsing without a
network constraint, then schedules missing-source work under a connected-network
constraint. Cache opt-out, stale selection, missing or expired credentials and
observed authorization failures stop internal preparation. A cached-maintenance
receipt authorizes internal parsing/counts only; normal model-visible source
reads still require current live repository admission. A credential refresh during
live admission cannot bless the earlier credential's maintenance receipt.

Priority hints include paths touched by the selected PR and files deferred by
the active task. A terminal indexing plan can receive a new hydration generation
when its graph shard survived eviction of the underlying source blob. An older
batch cannot overwrite that generation. Preparation cooperatively yields to foreground
repository reads, local inference and isolated measurements while allowing
background hydration during remote inference gaps. Battery/storage constraints,
bounded work slices and lower network request priority remain in effect.

Default task context has a 500 ms preparation target after repository/tree
admission, returning a lexical plan when source is cold or preparation reaches
its target. This is not a measured end-to-end device latency guarantee: live
repository admission and cold tree acquisition remain separate work. Missing
source is marked `BACKGROUND_HYDRATION_REQUIRED` or its actual deadline reason.
The response reports background hydration as scheduled only when the authorized
queue accepted it. Until a later source read observes the blob, the candidate
range is a plan, not delivered source evidence.

The compact packet aims to spend most of its allowance on source. The regression
fixture retains at least 8,400 source bytes within a 12,000-byte serialized
packet. Actual ratios depend on available source and the identities/qualifications
needed to describe it. Small source records cannot be padded to meet a ratio.
The same path respects a smaller remaining native allowance instead of raising
it to the previous 4 KiB minimum. Diagnostic arrays and static prose remain
available through explicit full/verbose detail.

`repository_graph` query options support `indexed_only` (default `true`),
`include_dotfiles` (default `false`) and `fields`, for example
`["path", "kind", "edges"]`. Query filters and projection are bound to issued
cursors, along with source coverage and revision. A later indexing snapshot or
changed selector requires a new query; a different remaining display allowance
does not rewrite the source identity. Architecture views and explicit traversal
starts keep their existing tree-first behavior.

BM25F suppresses structural path words such as `app/src/main` so a named path
does not promote unrelated files into the primary set. The hybrid path ranks at
most 48 retained metadata summaries with the existing on-device encoder before
hydration; selected source can then be reranked separately. Encrypted vectors
are keyed by account/connection/permission/repository/model scope, immutable
summary identity and a digest of the rendered text. Changes to KDoc or feature
metadata included in the rendered summary invalidate its vector; unchanged
rendered summaries can be reused. A missing
ranker or session-only memory policy produces an explicit fallback, without
claiming semantic coverage of the full repository.

No snippet is labeled as measured by a serving tokenizer unless that tokenizer
actually measured it. The context packet now uses the same conservative UTF-8
byte estimator as request planning instead of character-count division by four.
The existing route-bound serving-tokenizer count applies to an exact complete
request; it is not reused as a count for different source chunks.

## Integration repairs

Hosted checks on the intake revision reported a `JsonElement`/`JsonObject`
boundary mismatch in `GitHubWorkspaceClientTest`. Another worker published the
equivalent correction in `9b6a92b4fc5`, which this work preserves.

The intake release-scope gate also omitted 14 exact paths from the already
committed standalone Azorean research workflow. Those paths and its experimental
qualification limits are now declared. The later Portuguese speech commit's
additional paths and limits are declared as well. No release gate, required
workflow, Android memory limit or device qualification requirement is relaxed.

The bounded feature map was already within a few hundred bytes of its 512 KiB
reader limit. New source/test navigation is mapped directly. Forty-eight unchanged
auxiliary test references moved to the existing navigation archive, preserving
the affected features' first 12 tests, routing fixtures and changed tests. The
tests, source files and validation commands remain in their original locations;
the runtime limit was not increased.

## Validation boundaries

The final canonical host gate, `bash scripts/validate-local.sh fast`, passed
after the concurrent branch integration: **1,131 tests, 1,124 passed and 7
skipped**. It also passed the generated-reference, secret, dependency, resource,
icon and provenance checks, including 2,491 literal Android regex patterns
with zero errors. The 165 dynamic patterns remain outside that literal check.
All 85 changed Kotlin files passed ktlint 1.3.1.

| Focused source-bound suite | Passing tests | Retained receipt |
| --- | ---: | --- |
| Selected-context conformance and proof lifecycle | 131 | [Conformance](evidence/github-conformance-transport-2026-11-28/conformance.json) |
| Source delivery, replay and compact summaries | 88 | [Transport](evidence/github-conformance-transport-2026-11-28/transport.json) |
| Task-context packet, hybrid ranking and repository session | 78 | [Task context](evidence/github-conformance-transport-2026-11-28/task-context.json) |
| Ordinary and automatic semantic admission | 19 | [Semantic admission](evidence/github-conformance-transport-2026-11-28/semantic-admission.json) |
| Priority/offline/delta indexing and durable queue | 128 | [Indexing](evidence/github-conformance-transport-2026-11-28/indexing.json) |
| Offline credential and authorization lifecycle | 20 | [Offline authorization](evidence/github-conformance-transport-2026-11-28/offline-auth.json) |
| Actual Ktor immutable-diff/ETag/pagination requests | 8 | [Diff transport](evidence/github-conformance-transport-2026-11-28/diff-transport.json) |
| Graph query, JVM metadata, remaining-byte admission and merged comparison guard | 48 | [Graph](evidence/github-conformance-transport-2026-11-28/graph.json) |
| Progressive projection and exact budget/snapshot declarations | 12 | [Projection](evidence/github-conformance-transport-2026-11-28/projection.json) |
| Reconciled planner/preset cases | 8 | [Planner cases](evidence/github-conformance-transport-2026-11-28/reconciled-planners.json) |
| Exact native-schema size expressions | 2 | [Schema budget](evidence/github-conformance-transport-2026-11-28/schema-budget.json) |
| API envelope contract and historical/current fixture control | 6 | [API contract](evidence/github-conformance-transport-2026-11-28/api-contract.json) |

These suites overlap; their counts are not summed as unique whole-app coverage.
Every retained source hash matches the published working-tree input. The schema
negative control reproduces both predecessor size failures, while the corrected
ordinary/hinted schemas use 1,592/1,968 estimated tokens within the unchanged
1,600/2,000 limits. Removing description fields leaves the validation schemas
identical. The size harness executes the exact failing expressions, not the
complete catalog-selection test classes.

Focused JVM suites compile the exercised production sources and explicitly
recorded declaration slices with their source hashes. Where a host port replaces
Android infrastructure or unrelated dispatch, that boundary is recorded in the
suite receipt. These checks do not establish full Android compilation, live
GitHub fixture execution, provider delivery or physical-device behavior.

Three adjusted whole-session tests remain unexecuted here: ordinary provider
acquisition with a grounded reserve, graph discovery with/without a reserve, and
source acquisition by a large unstarted task. The exact production reserve
callback and lifecycle methods pass their host tests; that is narrower than
running the complete provider session. Likewise, the corrected Android fixture
passes the envelope contract control without establishing emulator execution of
the deletion/reconciliation lifecycle.

The supplied 48/5,455 coverage count, 11,418 unresolved references and omitted
record are historical observations. This implementation has not measured a new
device-wide coverage percentage, an 80% reduction in unresolved references or a
complete on-device semantic index. The dropped record's original contents remain
unavailable and are not reconstructed from its omission marker.

The local full-Android preflight could not establish the required 8,960 MiB of
RAM/cgroup headroom. The memory guard remains unchanged. Current-head hosted
Android and required CI results remain independent qualification requirements.

See the adjacent task checkpoint and retained verification receipts for the
final tested counts, source identities and publication revision.

## Additional supplied branch report

The [completed source review](github-branch-review-2026-11-29.md) covers the
previously unread campaign, graph and fixture tails at `9b6a92b4`, distinguishes
existing implementations from this patch, and records later predecessor CI
failures and the accessible required-check ruleset. It also identifies the
unexercised successful Windows upgrade into Gateway 18.1.6. The old report's
single incomplete review criterion is not a count of missing features.

The follow-up CI inspection justified narrow corrections to stale conditional
reserve/bounded preset tests and oversized native schema prose. An Android
owned-deletion test also supplied a malformed workflow-runs envelope; its fixture
now includes the required array, with production contract checking unchanged.
Those repairs do not establish that all predecessor unit/emulator failures pass.

## Upstream contracts consulted

- [GitHub REST pagination](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api): follow returned Link recipes and distinguish bounded samples from complete collection traversal.
- [GitHub REST best practices](https://docs.github.com/en/rest/using-the-rest-api/best-practices-for-using-the-rest-api): reuse the exact request's ETag for conditional GETs; an authenticated 304 reuses the representation and does not establish a newly captured body.
- [Microsoft Research BM25F paper](https://www.microsoft.com/en-us/research/wp-content/uploads/2004/01/Microsoft-Cambridge-at-TREC-2004-Web-and-HARD-track.pdf): combine weighted, normalized field frequencies before saturation; the chosen field weights remain retrieval heuristics, not calibrated quality claims.
- [MediaPipe Text Embedder](https://developers.google.com/edge/mediapipe/solutions/text/text_embedder): the integration reuses the existing local encoder and does not add remote embedding calls or a new model dependency.
