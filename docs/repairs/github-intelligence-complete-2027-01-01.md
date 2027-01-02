# GitHub and intelligence implementation — 1 January 2027

## Scope and integration

Repository: tailscale-signin/GPT_Mobile_AI-improved.

Target: existing draft PR **#4432**, branch fix/gateway-sleep-aware-readiness-20261231.
Initial implementation base: bcd8907c036478846654ea11f8973358f067286b.
Local implementation branch: implement/github-intelligence-complete-20270101.
Final integration branch: implement/github-intelligence-final-20270101.
Integrated shared branch through 40ca284c2a27abdecc87457564306587b474c4e2,
including the concurrent Intelligence 4.0, retained issue review, Image Studio
and Horizon work. The GitHub acquisition counter uses the shared canonical
review observation so real PR-list, comment and branch changes remain progress.

The user authorized implementation of the GitHub and intelligence review. This
batch preserves the seven slider stops, accepted task contracts, independent
verification, explicit grants, deadlines and hard resource ceilings. It does not
change installed software or establish release qualification.

## Requirement and implementation ledger

| Requirement | Production owners | Result and regression coverage |
| --- | --- | --- |
| Reuse completed CI logs across windows and jobs | GitHubResponseCache, GitHubCiLogIdentity, GitHubTool, GitHubCiLogReader | Eight sources share a 4 MiB aggregate bound and the existing five-minute TTL. Completed metadata has a separate maximum 15-second lifetime measured from its original observation. Explicit live reads bypass reuse. Native HTTP request-count, alternating-job, rerun, digest, credential and invalidation cases are in GitHubCiLogReuseTest; cache and identity behavior have portable coverage. |
| Traverse native CI pages without another model replan | GitHubCiPageContinuation, GitHubReplayRecovery, GitHubCiInvestigationRecovery | Only issued, source-bound jobs/log recipes advance. Repository, commit, run, attempt, job, digest, explicit live policy, deduplication and the existing automatic-call allowance remain enforced. The first qualified log read stays live; later generated windows may reuse its complete capture. |
| Keep tool schemas, validation and diagnostics aligned | GitHubActionSchema, GitHubOperationTool, GitHubOperationArguments, IssueReportIncidentCapsule, authentication incident contract | The expected_source_sha256 field survives full and projected schemas, receives semantic validation and cannot be used on unrelated operations. Incident reports retain the closed field name/type rather than its value. Existing source corrections and authorization boundaries remain in force. |
| Bound replay allocation and restore large receipts lazily | ReplayContentEncoding, ToolReplayAllocation, ToolReplayPreparation, ToolExchangeCompactor, GitHubOriginalReceiptReader, GitHubEvidenceBook | Hashing and excerpts avoid a whole serialized copy. Allocation follows current work. Early compaction requires native retained-original proof; unread unbacked bodies and owed native pages retain their full allowance. Large durable originals restore as authenticated projections; selected proof can still hydrate the full exact result. |
| Preserve original integrity during bounded restore | GitHubOriginalReceiptReader, GitHubEvidenceBook | Original size/digest, exact metadata, projected values, chunk ownership, current manifest generation and cancellation are checked. Exact named nulls cannot masquerade as array omission placeholders. Malformed Unicode cannot grow the streaming buffer without its bound. Missing or changed proof remains unavailable. |
| Bound optional orchestration while preserving useful delivery | GitHubVerificationExecution, GitHubVerifiedSession, GitHubEvidenceBook | Fresh tasks freeze the selected effort's finite acquisition allowance and an evidence plan covering every accepted criterion. Three unchanged acquisition rounds stop optional investigation. Durable counters survive resumes; clocks, cursor changes and replays do not renew allowances. Native verification/publication retains useful findings and identifies missing requirements. |
| Reserve real cumulative verification and output capacity | GitHubFinalizationReservationSession, ChatRepositoryImpl, existing invocation ledger | Optional requests and helpers use a smaller cumulative ceiling. The existing atomic reservation transaction checks it at dispatch. One admitted verification window and one delivery window retain their input/output capacity. Finalization uses the original ceiling; extra verification batches still need admission. Legacy and explicitly unlimited contracts retain their semantics. |
| Make PRO use a primary investigator | IntelligenceEffortController.preparationWorkers, ChatRepositoryImpl, GitHubVerifiedSession | Repository presence no longer constitutes an explicit team plan. Fresh ordinary PRO and Instant use one automatic lead. Explicit admitted team/review work, accepted plans, resume and structured workflows preserve their existing grants. Ultra retains its bounded authorized team paths. |
| Display the accepted GitHub task and next action | GitHubTaskTarget, GitHubTaskOverview, GitHubWorkflowRecords, GitHubWorkflowViewModel, GitHubWorkflowExecutionPanel, WorkspaceDao | The header shows the accepted repository, PR/branch and commit, or pending latest-PR selection. Changing the workspace picker cannot relabel a running task. Long runs and resumed runs keep their own contract/proof. Progress, verification, unmet requirements and recovery are separate; detailed failures remain in Details. Waiting/recovery states and reduced-motion settings suppress active animation. |
| Preserve source-specific search recovery | Existing AdaptiveWebSearch, WebSearchTool, MultiEngineSearchTool, ReadUrlTool | Read-only review found no further concrete fallback defect requiring a duplicate implementation. Existing behavior keeps challenged routes in cooldown, preserves authorized independent alternatives, detects challenges inside HTTP 200 responses, and retains URL/origin refusal and retry timing. Final source-bound search qualification is reported separately. |

## Regression scenarios

New native test classes cover CI reuse/identity/continuation, streamed rendering,
bounded replay, authenticated lazy restore, policy persistence, finalization
reservation, accepted task target, preparation grants, protected task record
selection, Room query behavior and Compose rendering. Existing task-contract,
verified-session, schema, recovery and incident tests remain enabled.

The UI regression also fixes stale instrumented expectations from the earlier
wording change: a successful tool result is a result received, while a verified
requirement comes from the native acceptance verifier.

The CI request-count test distinguishes two different contracts:

- Three explicit live reads expect three physical requests each.
- An initial qualified live capture followed by two generated source-bound
  windows expects physical request counts [3, 0, 0].

These are native HTTP test assertions. They are not a measured live GitHub
performance result until that Android test executes.

## Validation boundaries

Portable JVM qualifications execute changed production owners and source-exact
declarations with their documented boundary ports. They cover cache/identity,
continuation/schema, replay and restore, verification budgets, preparation,
target projection and task display selection. The task query also executes
verbatim against SQLite. Their receipts retain exact source and dependency
hashes. Android storage, Room transactions, full orchestration, Compose runtime,
real providers and device behavior require the normal Android suites.

Gradle project configuration succeeds with the repository's approved recovery
mirror and cached dependencies. The production compiler's memory gate refused
this environment: the large-source path requires 11,008 MiB of verified
headroom, applicable cgroup headroom was unverified, and the host reported about
2.5 GiB available at the recorded check. No lower production heap, disabled
memory gate or weakened dependency verification was substituted.

The original 16 MiB Java-heap safety reserve remains intact. A historical
11.83 MB headroom snapshot would still defer work. This batch reduces copying
and reserves for current work; it does not claim that snapshot could safely run.
The previous expired-memory-wait recovery fix is preserved.

No 80% token reduction, latency guarantee, intelligence score, complete issue
resolution, installed-app behavior or release is claimed from component tests.
The user-facing implementation report records final local checks and current
remote check status separately.

## Publication gate

Integrate current shared-branch changes without overwriting concurrent work.
Refresh generated references, release scope and the CI regression inventory.
Run the canonical host validation and retain its actual result.

Keep PR #4432 draft while qualification is incomplete. Required checks must
execute and pass on the current head/base; queued, pending, missing, skipped,
cancelled and unknown checks do not qualify a release. Android tests must include
the new native HTTP, persistence and UI regressions as well as the existing
Image Studio and PRO/Ultra acceptance. Merge only through the authorized
coordinator with the expected head; publication additionally requires resulting
main checks and signed artifact/version/provenance verification.
