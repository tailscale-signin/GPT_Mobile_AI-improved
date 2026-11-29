# GitHub conformance, source delivery and indexed search repair

## Scope and implementation

This work implements the follow-up on the reported “Test all GitHub tools” and
“Continue” sessions on PR #2651, `feature/windows-native-benchmark-kit`. The
implementation began from `4d02054521e2d6cd358d3f20a5851078e704f495` and preserves
the subsequent independent Azorean-reference commit
`f66f38dca228090a9d0b60e6e07f9b68167d29c5` and pagination regression compilation
fix `b5b40d058ee5de5eb5e3bd7932ed60aa71cd7f4a`. The task checkpoint records
integration and publication readiness. The original incident counts are supplied
observations; focused regressions do not reproduce those physical-device runs.

| Concern | Implemented behavior | Main boundary |
| --- | --- | --- |
| Lists fail because more inventory exists | New read-only health checks use a first page of 10 and one issued continuation per collection. A verified hop can pass while inventory remains explicitly partial. | `GitHubPaginationConformance`, checklist, report |
| Legitimate canonical Link rejected | Verify GitHub's numeric repository alias against authenticated repository metadata; reject foreign resources, origins, query changes and looping cursors. | `GitHubRestPagination`, `GitHubWorkspaceClient`, host traversal |
| Cached next-page metadata disappears | Store response body and Link together; preserve both through 304 responses and shared-request followers. | `GitHubResponseCache`, workspace client |
| Dependent reads have no IDs | Existing read planners automatically select observed PR/run/job/tag/source inputs; the persistent dependency plan now records their exact receipt and field provenance. | Self-test reads, dependency evidence, preflight |
| Mutation blockers dominate read-only denominator | Selected modes retain the full catalog but report excluded capabilities separately. Complete inventory remains an explicit choice. | Test modes, capability conformance |
| Fixture mode lacks useful collaboration coverage | Freeze child resources in the original approval, create owned records, verify ownership, close under freshness leases and independently verify the final state. | Content, collaboration and owned-fixture planners |
| Replayed source repeats its initial slice | Native source pages carry immutable intervals; continuation follows actually acknowledged source, including disjoint ranges and Unicode boundaries. | Source pages, saved-read progress, replay recovery |
| Small source loses capacity to old envelopes | Prefer actual source content, retain source identity and omission state, and admit a complete small current source page when the real replay budget allows it. | Replay preparation and compaction |
| Read-only turns lose a fixed reserve | Only concrete outstanding proof and unfinished owned cleanup reserve calls. Scheduling and stop reports use the same allocation. | Checklist and tool budgets, verified session |
| Graph replay becomes an empty deduplication message | Retain a bounded structural summary and rerank it for the current question, with revision, coverage, parser and continuation identity. | Graph summaries and replay |
| Literal searches exhaust downloads on negative files | Consult encrypted exact candidate indexes for pinned immutable blobs before downloading; verify positive candidates against actual source. | Repository session, literal candidate index |
| Background map preparation is absent | Schedule bounded resumable phone indexing after eligible repository selection, yielding to active tasks and foreground map reads. | Warmup queue, worker, admission and service |

## Conformance and inventory are separate facts

The new accepted pagination mode is `BOUNDED_CONFORMANCE`. Each collection has its
own continuation allowance; completing branches does not consume tags' sample.
The proof requires an exact previously issued request, the same repository and
execution binding, and actual record advancement. A cached result, an arbitrary
page 2, a changed source, a duplicate page or an opaque cursor change alone cannot
pass. A collection that actually ends on its first page passes without a hop.

Remaining remote pages stay retained and resumable as partial inventory. Local
saved fragments still need delivery. Users can choose complete read-only
inventory, and retained exhaustive tasks keep their original scope. Scope is
stored separately from the original request digest; quoted text cannot override
the accepted mode. Read-only mode excludes mutations from its active denominator
instead of presenting ordinary lack of fixture consent as integration failure.

The dependency plan is an execution graph over the existing typed planners. It
does not introduce a second independent scheduler. Discovered values identify
their source receipt and field. Missing IDs, unavailable schemas, unexercised
operations and explicit authorization denial remain distinct. Cross-turn progress
records newly available inputs and graph high-water marks; changing the chosen
first row of an already-known inventory is not new work.

## Fixture ownership and recovery

The initial branch proposal freezes the selected child resource kinds. An old
content-only approval cannot silently gain PR, issue or workflow mutations.
Native write dispatch still enforces current authorization, selected repository,
the dedicated private fixture-repository policy, exact plan consent and durable
ownership. The planner itself grants no permission.

A new explicit plan approval covers the exact synthetic patch bytes and commit
messages as well as the declared child resources and cleanup. Native patch
bindings retain the original decision, task, conversation, repository, account,
permission revision and verified owned head. Recovery rechecks those identities
before approval and again before publication. The current automatic-approval
setting can authorize the same narrow fixture under its existing policy; it
cannot replace a missing, declined, manual or legacy decision. Edited patches
and old bindings do not acquire broader consent. While an approved patch is
being published, the report says that native verification is pending instead of
asking for a redundant approval.

PR and issue creation use unique task-bound content. Successful creation supplies
the acknowledged ID; a fresh read verifies ownership before close. PR creation
and cleanup retain exact branch/head/base identities, and updates use the observed
`updated_at` lease. Independent final reads must prove closed state. GitHub keeps
closed records and CI evidence as audit history; closure is reported as
`CLOSED_RETAINED`, not deletion. Only the disposable branch is deleted after the
owned resources are settled.

The CI child uses the existing `.github/workflows/integration-test.yml`
synthetic fixture only. Registration discovery is bounded and distinguishes an
incomplete listing from confirmed absence. The complete pinned definition must
match the reviewed template and declared dispatch inputs. The frozen plan keeps
the workflow ID and source evidence. Native dispatch rechecks default-branch
registration, template and exact owned branch/head; only an acknowledged run ID
may supply the child run. Fresh reads require the same workflow, branch, SHA,
event and first attempt. A successful terminal run then supplies one exact jobs
read; only a complete, nonempty, unique inventory with matching run identity and
acceptable completed job outcomes qualifies execution. An incomplete or
mismatched inventory remains partial with its exact continuation. The normal
successful fixture uses 24 calls; admission reserves a conservative 27-call
ceiling for the supported lifecycle. A bounded wait may cancel that owned run under the
approved cleanup plan, then independently verify terminal state. Cancellation is
cleanup evidence and does not claim successful CI or an Android build. Once all
owned runs succeeded, their jobs were verified and parent branches were removed,
an unneeded cancellation is explicitly excluded from the fixture denominator;
it is never counted as an exercised cancellation. The synthetic workflow also
cannot supply application-test coverage.

The durable dispatch claim survives HTTP 408 and transport loss. Changing an
irrelevant request field cannot create another dispatch identity that bypasses
that claim. Unknown creation without an acknowledged run cannot permit branch
teardown. Terminal run logs and one-day synthetic artifact retention remain
explicit in the plan and report.

An unknown create or close is never repeated automatically. A proven-unsent
create may release its cleanup obligation; an ambiguous create without an
acknowledged owned ID stays blocked. Pending children increase the reserved
cleanup allowance. Cleanup-only continuation cannot create a new child, and
aborting before creation cannot qualify an unexercised lifecycle as passed.

## Source, cache and graph boundaries

Delivered source progress is based on the exact admitted source intervals, not
on the requested page size or the size of a compacted JSON envelope. Recovery
uses the actual replay allocation and advances from acknowledged content.
Structural graph summaries keep pointers and coverage separate from actual
source delivery and test evidence. Obsolete task selections and unknown graph
outcomes do not reset progress.

The literal index is a bounded per-blob candidate filter in the existing
encrypted source-index tier. Exact matching remains authoritative. Missing,
corrupt, unsupported or incomplete indexes fall back to source acquisition; they
cannot prove absence. Searches keep their semantic identity while per-call
download/batch limits change, and retained legacy search cursors are migrated
without skipping unscanned files. GitHub REST code search is not used to pretend
that an arbitrary feature-branch SHA was searched.

Immutable source/tree/commit caching and mutable ETag validation reuse the
existing storage architecture. Immutable identity removes TTL-based freshness
ambiguity; it does not override authorization, encrypted storage limits, cache
eviction or the user's cache controls. A permanent unbounded source store is not
introduced.

Phone warmup is bounded to eight attempts and two MiB per batch, is resumable,
and uses unique work keyed to the authorized selected source. It checks network,
battery and storage conditions, yields to foreground work, and stops after
bounded no-progress/error outcomes. It requires the existing global and
connection source-cache settings plus a persistent/hybrid memory policy. Private
and temporary chats cannot create persistent warmup state. Cache opt-outs,
permission changes and SHA replacement cancel obsolete work; in-flight source
publication rechecks admission.

## Validation and limitations

The accompanying task checkpoint and source-hashed evidence manifests distinguish
whole production classes, exact declaration slices, explicit platform/service
ports, focused JVM tests, host Python tests and canonical repository gates. They
also retain the failing original source-delivery negative control. No synthetic
transport fixture is described as a live GitHub mutation or device test.

Full Android compilation and device/provider execution require their normal
environment gates. This workspace's unchanged Android memory preflight requires
8960 MiB of verified RAM/cgroup headroom and excludes swap. A blocked preflight
must remain a validation limitation; the implementation does not relax it.
This repair does not establish that all 129 capabilities passed in a live run,
that every repository contains the needed read identifiers, or that a workflow
missing from the default branch is dispatchable.

## Observed final checks

| Check | Result | Boundary |
| --- | --- | --- |
| Integrated conformance, acceptance and fixture/report suite | 177 passed | Whole planners/report classes, complete 30-case acceptance class, actual 24-call lifecycle and declared host ports |
| Source delivery and graph replay | 78 passed | Whole helpers and exact native declaration slices |
| Indexed source search and phone warmup | 79 passed | Whole source/cache/index/queue/worker code; real WorkManager API compile with platform ports |
| Exact fixture consent and native recovery | 44 passed | Whole authority/binding/store/recovery classes with mocked Android and remote publication services |
| Pagination helpers and native transport | 15 + 3 passed | Whole helpers and exact Ktor transport declarations |
| PR close lease and workflow dispatch admission | 2 + 3 passed | Exact native methods and real Ktor MockEngine |
| Canonical `validate-local.sh fast` | 1,061 run; 1,054 passed, 7 expected skips | Repository host gate, metadata, policy, dependency, secret, regex and resource checks |
| Changed Kotlin formatting | 99 files passed | ktlint 1.3.1, Android Studio style |
| Full Android compile | Blocked before compilation | Unchanged 8,960 MiB verified-memory gate |

These suites overlap; their counts must not be added into a unique Android test
count. The original source-delivery implementation fails three retained regression
controls. A synthetic 4,000-token replay probe retains all 6,221 source characters
after the fix, compared with 729 before it; this does not measure live provider
latency or token savings. Exact source, declaration, recipe and log hashes are in
`evidence/github-conformance-delivery-search-2026-11-28/summary.json` and its linked
manifests. The navigation index remains below the unchanged 524,288-byte bound;
archived auxiliary references retain their source identities.

The retained host recipes document the exact executor paths and declared ports
used for these checks. They are evidence of these host runs, not a replacement for
the repository's normal Android build and test commands. Dependencies and Android
platform services must still be supplied by the appropriate build environment.

## Primary protocol references

- [GitHub REST pagination](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api)
- [GitHub REST best practices and conditional requests](https://docs.github.com/en/rest/using-the-rest-api/best-practices-for-using-the-rest-api)
- [GitHub workflow dispatch](https://docs.github.com/en/rest/actions/workflows#create-a-workflow-dispatch-event)
- [Android unique background work](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/manage-work)
- [Android work constraints](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
