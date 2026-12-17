# Adaptive intelligence 5.0 recovery integration

## Baseline and scope

PR 2651, branch `feature/windows-native-benchmark-kit`, base
`6435462ac6f306d63b720205a9f2aafc33de1e4d`, starting head
`1861669be35369e19e930f3c6beb622ee485222e`.

The diagnostic build predates this head. The branch already owns encrypted
conversation-scoped evidence, authorized aggregate search, provider cooldowns,
read/write reconciliation, provider reasoning adapters, durable task journals,
and intelligence status presentation. These remain the canonical owners.

## Changes

- Permit a limitations-only response when the search aggregate cannot be
  prepared. Explicit configuration blocks and unresolved mutations retain their
  existing boundaries.
- Reuse substantive, relevant evidence from two distinct publisher groups for
  general topics outside the curated domain list. The existing conversation,
  authority, privacy and freshness checks still apply. Reuse supplies previews
  to the writer and does not establish factual verification.
- End optional acquisition early for a narrowly shaped status lookup with two
  corroborating preferred publishers. Explicit verification requests and
  conflicting evidence retain their review requirements.
- Record content-free per-source outcomes and observed cooldown deadlines.
  Extend the existing GitHub and diagnostics intelligence panel with source
  health and a labeled policy preview.
- Add a reproducible randomized five-level trial planner and scorer. The
  scorer rejects mismatched source, fixture and provider identities and
  separates provider outages, missing trials and reviewed quality scores.

## Existing integration owners

| Requested area | Owner and qualification boundary |
| --- | --- |
| Source failover and cooldown | `MultiEngineSearchTool`, `WebSearchTool`, `SearchFailureRecovery` enforce selected engines and retry fences. |
| Evidence persistence | `ScopedSearchEvidenceStore` uses the encrypted vault and checks live authority; `AppAssistedSearch` binds cache keys to the conversation and policy. |
| Crawler and source reads | `SearchCrawlStage` and `SearchEvidenceContract` bound authorized reads and distinguish previews from pages. |
| Planning and reasoning | `IntelligenceExecutionPolicy`, `IntelligenceEffort`, `IntelligenceWorkflowSession`, provider request constraints and adapters own task classification, optional work and wire controls. |
| Durable execution | `AgentRunCoordinator`, tool checkpoints and the research task stores retain accepted budgets and reconciliation state. |
| Output and verification | `UsefulOutputBudget`, request admission and the existing evidence/review contracts retain provider limits and required checks. |
| Visibility | `SearchEffortReceipt`, run journal and `IntelligenceStatusPanel` distinguish observed data from the policy preview. |
| Qualification | `IntelligenceSearchReplayTest`, `SearchEvidenceContractTest`, `AppAssistedSearchTest` and `scripts/benchmark_intelligence_range.py` cover controlled behavior and matched comparisons. |

## Qualification

Run the focused Android unit tests for the three named test classes and the
canonical Android and Gateway checks on the exact PR head. Run
`bash scripts/validate-local.sh fast` for host checks.

For matched comparisons, create a manifest with `source_sha`, `seed`,
`repeats` and `tasks`. Each task has an `id`, `fixture_sha256` and
`provider_sha256`. Generate a schedule with
`python3 scripts/benchmark_intelligence_range.py plan manifest.json`.
Collect actual observations against that schedule and score with
`python3 scripts/benchmark_intelligence_range.py score schedule.json --observations observations.json`.
Each observation retains the scheduled fields, source SHA, outcome and optional
reviewed quality score from zero to one. A provider outage is reported separately.
The planner and host tests establish no live-model quality or device latency.

The supplied eight-run diagnostic archives were not available in this workspace.
The existing eight-run regression is a controlled fixture. Live provider,
physical-device, Gateway and exact-head Android qualification remain required
before claiming the proposed 8/8 result or measured improvement.
