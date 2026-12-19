# Intelligence Engine 5.0 — Complete Feature Architecture

**Status:** Proposed target architecture. This specification does not claim that all 50 features are implemented or qualified.

Intelligence Engine 5.0 evolves GitHub integration into a persistent, autonomous, evidence-driven software engineering system. The persistent task coordinator owns long-running work; the reasoning model focuses on planning and interpretation; deterministic services handle authorization, pagination, durable execution, recovery, and verification.

## Architecture overview

The system has five feature groups, coordinated by a persistent task journal:

| Subsystem | Features | Responsibility |
|---|---:|---|
| Execution | 10 | Durable task lifecycle, tool execution, failure recovery, mutation safety |
| Reasoning | 10 | Decomposition, hypothesis testing, action selection, model routing |
| Repository | 10 | Revision-aware source intelligence, issues, CI, concurrent changes, release qualification |
| Evidence | 10 | Capability schemas, context management, durable evidence, efficiency |
| Interface | 10 | Progress, resume, revision visibility, acceptance and benchmark reporting |

### Coordinated services

1. **Persistent task coordinator** — owns task identity, acceptance criteria, dependencies, budgets, checkpoints, and lifecycle state.
2. **Reasoning engine** — decomposes work, forms hypotheses, interprets evidence, and proposes authorized next actions.
3. **Context broker** — selects evidence, projects action-specific schemas, budgets context and output, and routes eligible models.
4. **Execution engine** — validates schemas and current authorization, schedules reads and writes, and records dispatch outcomes.
5. **Repository graph** — indexes revision-bound source, symbols, dependencies, tests, documentation, issues, and history.
6. **Recovery engine** — resumes checkpoints, reconstructs eligible reads, reconciles uncertain remote outcomes, and prevents duplicate mutations.
7. **Evidence vault** — stores content-addressed observations, provenance, delivery witnesses, and durable references to large payloads.
8. **Independent verification engine** — evaluates each acceptance requirement and release gate against qualifying, exact-revision evidence.

The coordinator and authorization policy govern every service. A plan or cached capability never grants permission. A verified result is emitted only when its acceptance evidence qualifies; otherwise the task remains durably resumable or reports a real blocker.

## Phase 1 — Autonomous execution and reliability

| # | Feature | Required behavior |
|---:|---|---|
| 01 | Persistent execution state machine | Preserve task state across app restarts, network failures, provider interruptions, and execution sessions. |
| 02 | Automatic failure recovery | Recover eligible nonterminal failures without requiring repeated user prompts. |
| 03 | Durable continuation registry | Persist exact pending operations, opaque continuation handles, cursors, and unfinished dependencies. |
| 04 | Content-addressed evidence storage | Identify source files, tool results, logs, and verification evidence by cryptographic content identity and provenance. |
| 05 | Automatic missing-page reconstruction | Reconstruct eligible missing comparison and pagination operations from validated evidence. |
| 06 | Deterministic tool execution | Generate schema-valid arguments in the execution layer when retained evidence is sufficient. |
| 07 | Progress-aware retry management | Detect productive progress, repetitive loops, transient failures, and permanent blockers. |
| 08 | Interrupted task restoration | Resume from the last durable checkpoint without repeating completed operations. |
| 09 | Intelligent failure classification | Distinguish transport, provider, authorization, logical, execution, and verification failures. |
| 10 | Idempotent mutation and reconciliation | Prevent duplicate commits, issue creation, comments, merges, and other remote mutations. |

## Phase 2 — Advanced reasoning and orchestration

| # | Feature | Required behavior |
|---:|---|---|
| 11 | Hierarchical task decomposition | Break engineering requests into smaller, independently verifiable objectives. |
| 12 | Dependency-aware planning | Establish prerequisites and ordering between tasks, source changes, and verification requirements. |
| 13 | Dynamic next-action intelligence | Select the most valuable authorized action given the evidence and remaining objectives. |
| 14 | Hypothesis generation and testing | Generate candidate defect explanations and test them against source and runtime evidence. |
| 15 | Parallel investigation engine | Run independent source reads, issue investigations, and verification operations concurrently. |
| 16 | Automatic root-cause analysis | Trace failures through source, dependencies, execution logs, and relevant history. |
| 17 | Adaptive reasoning budgets | Allocate reasoning resources according to complexity, uncertainty, and measured progress. |
| 18 | Intelligent model routing | Select eligible models using reasoning ability, context capacity, execution needs, reliability, and cost. |
| 19 | Independent correctness verification | Evaluate implementation quality separately and detect unsupported conclusions. |
| 20 | Learning from verified engineering outcomes | Retain validated repair patterns and measured strategies without expanding permissions or weakening acceptance requirements. |

## Phase 3 — Repository and GitHub intelligence

| # | Feature | Required behavior |
|---:|---|---|
| 21 | Persistent repository-wide semantic index | Maintain searchable source, symbol, relationship, and documentation data. |
| 22 | Incremental revision synchronization | Update repository intelligence on new commits while reusing unchanged content. |
| 23 | Dependency impact analysis | Identify affected modules, callers, interfaces, configurations, and likely downstream behavior. |
| 24 | Intelligent test discovery | Find relevant existing tests, missing regression coverage, and affected workflows. |
| 25 | Issue clustering and duplicate detection | Group reports by shared symptoms, source locations, and verified root causes. |
| 26 | Exact PR revision and baseline intelligence | Resolve the intended PR, base branch, head revision, and immutable comparison scope. |
| 27 | Autonomous CI failure diagnosis | Identify the exact workflow, attempt, job, relevant log range, and actionable cause. |
| 28 | Cross-branch comparison engine | Analyze branch, commit, and PR differences while keeping evidence revision-specific. |
| 29 | Concurrent-worker conflict detection | Detect incoming commits, preserve concurrent work, and reject stale mutation assumptions. |
| 30 | Evidence-driven release qualification | Validate exact revisions, required checks, build artifacts, merge outcomes, and publication integrity. |

## Phase 4 — Context, memory, and evidence intelligence

| # | Feature | Required behavior |
|---:|---|---|
| 31 | Persistent authorized capability cache | Retain authorized tool definitions and invalidate them when configuration or permissions change. |
| 32 | Action-specific tool schemas | Provide the needed operation schema instead of repeatedly sending large multipurpose definitions. |
| 33 | Evidence-aware context compression | Reduce context while preserving task authority, requirements, findings, and verification evidence. |
| 34 | Automatic source-window hydration | Retrieve required source ranges without reloading entire files unnecessarily. |
| 35 | Dynamic token and output budgeting | Allocate context, reasoning, tool-result, replay, and final-response capacity to the task. |
| 36 | Streaming large-result reduction | Process large repositories, logs, and API results incrementally before returning relevant evidence. |
| 37 | Intelligent evidence deduplication | Avoid storing or retransmitting identical content and observations. |
| 38 | Adaptive diagnostic export budgeting | Preserve critical execution evidence without overwhelming device resources or losing archive integrity. |
| 39 | Durable large-payload references | Recover oversized results across sessions through durable references rather than destructive truncation. |
| 40 | Independent efficiency monitoring | Measure tokens, tool efficiency, latency, context use, recovery, and evidence delivery. |

## Phase 5 — Intelligent interface and qualification

| # | Feature | Required behavior |
|---:|---|---|
| 41 | Live task dependency visualization | Show objectives, completed steps, dependencies, blockers, and remaining work. |
| 42 | Persistent resume and recovery controls | Resume interrupted, paused, and partially completed tasks reliably. |
| 43 | Accurate execution-state reporting | Distinguish running, waiting, paused, blocked, failed, partial, and verified-complete states. |
| 44 | Repository and revision visibility | Show the selected repository, branch, PR, and exact commit under investigation or modification. |
| 45 | Verified versus unverified findings | Separate demonstrated facts, suspected defects, proposed fixes, and untested conclusions. |
| 46 | Meaningful intelligent progress reporting | Report engineering progress instead of repetitive tool discovery or model processing. |
| 47 | Actionable error recovery interface | Prioritize recoverable failures and present relevant recovery actions without restarting unrelated work. |
| 48 | Acceptance criteria dashboard | Track requirements, evidence dependencies, verification status, and unresolved blockers. |
| 49 | Direct evidence navigation | Link to exact commits, PRs, source locations, CI jobs, workflow attempts, and retained evidence. |
| 50 | Unified intelligence benchmark and regression history | Maintain reproducible scenarios, performance history, intelligence scores, and regression detection. |

## Intended autonomous engineering workflow

1. Interpret the complete user request and retain its constraints.
2. Establish persistent acceptance criteria and evidence requirements.
3. Resolve the latest authorized repository, PR, base, and head revisions.
4. Acquire relevant repository intelligence and verify source coverage.
5. Diagnose issues and test candidate root causes against evidence.
6. Construct a dependency-aware implementation plan.
7. Implement changes while detecting and preserving concurrent work.
8. Discover and execute relevant regression tests.
9. Independently verify each acceptance criterion against the exact tested revision.
10. Diagnose and repair CI failures, then re-qualify the new exact head.
11. Merge and validate main only when authorized and required checks pass.
12. Publish and verify release artifacts only after merge qualification.
13. Retain verified outcomes for future engineering work.

## Proposed performance targets

These targets are engineering goals, not measured results. Establish versioned, repeatable scenarios and a documented baseline before reporting progress against them.

| Measurement | Target |
|---|---:|
| Supported benchmark task success | ≥95% |
| Recoverable interruption restoration | ≥99% |
| Recoverable evidence replay | ≥99% |
| Tool-discovery share of execution | <10% |
| Exhaustive inventory completeness | 100% when explicitly required |
| Supported repository source indexing | ≥95% |
| Token reduction on matched tasks | ≥50% |
| False verified completions | 0 |
| Unauthorized mutations | 0 |
| Duplicate remote mutations | 0 |

Benchmark reports must define their denominators, task mix, capture identity, build, repository, base/head revisions, and completeness. Inventory coverage and source-review coverage are separate measurements. Partial evidence, blocked execution, and unavailable device or provider qualification remain visible as such.

## Qualification principles

- Every completion claim is bound to the original request, acceptance criteria, evidence receipts, and exact source revision.
- Current mutable facts such as PR head or workflow state are refreshed before any dependent write or release decision.
- Capability discovery and cached schemas never bypass current authorization or exact-action approval.
- Unknown remote mutation outcomes require reconciliation; they do not authorize blind retries.
- Partial repository indexing, sampled source review, skipped checks, and unavailable measurements cannot be reported as exhaustive or green.
- Learning may improve retrieval and planning, but cannot grant permissions or weaken verification.

The objective is an engineering system that can manage long-running GitHub tasks, investigate large repositories, recover interrupted work, coordinate concurrent changes, diagnose CI, and deliver independently verified releases with less repeated prompting and no unsupported success claims.

## Build 153 implementation and measurement

An explicit or latest-PR review first resolves the PR metadata. For PRs with 300 through 3,000 changed files, the read-only PR context operation can collect the inventory in one planner call. It checks the PR number, repository, both revisions and server total, reads bounded 50-file pages, rejects duplicate paths, and retains page metadata in the existing connection- and task-bound source cache. Resuming can reuse verified pages. A changed revision triggers metadata reconciliation. The response carries a digest and up to eight ranked files with changed hunk coordinates. The reported inventory count and the number of files with observed source remain independent. Explicit exhaustive work and larger inventories retain the pinned tree comparison route. A tree comparison describes the two supplied Git snapshots, which can differ from GitHub’s PR rename and merge-base semantics.

The workflow selector includes quick CI health, failure diagnosis, PR check qualification, workflow history and CI conformance. The existing publication controller continues to apply exact-revision policy and approval checks. Duplicate-title hints in frozen issue cohorts retain a separate obligation for each issue.

Run `python3 scripts/benchmark_github_engine5.py --output /tmp/engine5.json` from a clean checkout with the Android build prerequisites. The versioned suite records the result of each named JUnit scenario and marks missing or skipped tests separately. It measures fixture behavior. Production provider usage and GitHub activity require the Gateway qualification report. Its observations now carry capture IDs, timestamps, Gateway build, job identity, revisions and bounded-scan status. Report comparisons identify each arm’s captures. Historical rows retain their legacy job and route bindings.

## Engine 5.1 execution and qualification

The Android coordinator uses the accepted task, current authorization and retained receipts to choose each repository read. A Gateway job also retains transport cooldowns in its SQLite journal. A verified criterion continues to require fresh evidence for its repository, revision and task. The implementation paths below include services introduced before 5.1 and extended on the PR.

| Features | Runtime paths | Regression coverage |
| --- | --- | --- |
| 1–2. Capability registry and schema selection | `GitHubCapabilityReadiness`, `AgentRunner`, `ProgressiveToolCatalog` and `GitHubAuthorizedCatalog` retain and revalidate the inventory, schema revision and selected connection. Fitted rounds reference the stored snapshot. An observed provider invocation supplies its own identity. | `GitHubCapabilityReadinessTest`, `GitHubCatalogRecoveryTest` |
| 3–4. Dependencies and restart recovery | `GitHubAcceptanceDependencies`, `GitHubExecutionJournal` and `AgentRunCoordinator` carry prerequisites and retained checkpoints into the next admission. | `GitHubReadDependencyEvidenceTest`, `GitHubRecoveryProgressTest` |
| 5–7. Scheduling, parallel reads and verification reserve | `GitHubChecklistSchedule` limits discretionary discovery while it has executable reads. `GitHubWorkspaceClient` requests check runs and commit statuses independently. Gateway batch execution honors dependencies. `GitHubChecklistBudget` retains capacity for verification and cleanup. | `GitHubChecklistFairnessTest`, `GitHubVerificationReserveTest`, `test_gateway_v14_batch.py` |
| 8–11. Pagination, deduplication, indexed retrieval and revision-aware memory | `GitHubStatusRequest` follows page continuations. `GitHubStatusEvidence` evaluates contiguous pages and unique row IDs at the selected SHA. `GitHubEvidenceProjection`, `GitHubEvidenceBook` and `GitHubEngineeringMemory` keep bounded planning data linked to original evidence. | `GitHubStatusCorrectnessTest`, `GitHubReviewInventoryTest` |
| 12–14. Transport recovery, half-open probes and uncertain writes | `GitHubTransportRecovery`, `GitHubRequestCircuit` and Gateway `github_api_governor.py` gate retries. The Gateway persists cooldowns and fences its half-open read lease across processes. An uncertain mutation goes through reconciliation. | `GitHubRequestCircuitTest`, `test_gateway_github_api_governor.py`, `GitHubEngineeringRemoteReconciliationTest` |
| 15–16. Deterministic and incremental verification | `GitHubVerifiedSession`, `GitHubStatusEvidence` and `GitHubCriterionAcceptance` render status facts from scoped receipts and preserve independently satisfied requirements. | `GitHubStatusCorrectnessTest`, `GitHubCriterionAcceptanceRegressionTest` |
| 17–18. CI diagnosis and concurrent branch reconciliation | `GitHubCiInvestigationRecovery` and `GitHubEngineeringApi` follow the observed run, attempt, job and head. Publication retains the expected remote revision. | `GitHubCiInvestigationRecoveryTest`, `GitHubEngineeringRemoteReconciliationTest` |
| 19–20. Failure classification and progress assessment | `GitHubCapabilityReadiness`, `GitHubTaskLifecycle` and `GitHubWorkMeasurement` separate budget, admission, connection, execution, verification and delivery observations. | `GitHubIntegrationStopReasonTest`, `GitHubMeaningfulProgressTest`, `ConversationCompletionReplayTest` |

### Measuring the nine production targets

Run `python3 scripts/qualify_github_engine51.py manifest.json --tested-sha <40-character-commit>` against a reviewed cohort. Freeze its eligible units before reviewing their outcomes. The manifest uses schema `github.engine51.cohort.v1`, the exact `tested_sha`, and a `units` object mapping metric names to unit IDs and review file digests. Retain pending units with a null digest. Place each reviewed JSON record beside the manifest under its lowercase SHA-256 digest with the extension `.json`.

A review record uses schema `github.engine51.review.v1` and records the same `tested_sha`, `metric` and `unit_id`. Supply the two boolean facts named in the script's `TARGETS` for that metric and an `evidence_sha256` list identifying the original evidence inspected. Use an accepted task for completion, a still-valid criterion for retention, and a physical dispatch or remote effect where the metric requires one. Place each source artifact beside the manifest as `<sha256>.evidence` in a private review directory. The scorer verifies the exact source and review-file hashes and the review scope. The reviewer determines eligibility, source authenticity and whether the evidence establishes each fact.

The report shows positive, examined, excluded and missing counts. An incomplete rate or an empty denominator yields `NOT_MEASURED`. A demonstrated safety violation remains `MISSED` when other cases are pending. The percentages apply to the frozen cohort. Run the Android fixtures separately with `scripts/benchmark_github_engine5.py`.
