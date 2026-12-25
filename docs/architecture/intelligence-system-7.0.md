# GitHub Intelligence System 7.0

## Design decision

Give each engineering task one accepted plan and one evidence ledger. The model interprets the request and proposes changes. The coordinator owns the allowance, dependencies, eligible operations and recovery. The verifier decides whether the requested result was demonstrated. The UI reads the same checkpoint that the coordinator will resume.

The unit of completion is a user requirement for an identified subject. For “review this PR”, that subject includes the repository, PR number and comparison revisions. For “publish this change”, the subject also includes the tested revision, merge result, release and artifacts. A review can finish with a finding. A publication needs an observed publication.

## Evidence used for this revision

The supplied Android diagnostic archive reported build 153, app version 0.9.66.19, and app commit `3c1a897a`. The branch examined for this design was PR 2651 at `d8d0177c`, based on `6435462a`. Historical incidents are test inputs. Current code and fresh execution establish the behavior of this branch.

| Observation from the attachment | Engineering consequence |
|---|---|
| The archive reported 95% capture. All 20 stage file hashes matched. Three protected workspace payloads exceeded the export limit. | Retain the omission reason and the evidence denominator. Missing content leaves a claim open. |
| The run table held 11 records. Nine were blocked, one was partial and one lacked evidence. Five terminal messages said the accepted time expired. The independently captured latest-state projection still said running. | Bind every state observation to its run, source and capture time. An expired window suspends new work while its checkpoint survives. |
| Of 147 reconstructed tool-event records, 141 completed, five failed and one waited for a user choice. All five failed calls used the PR tool. The records included three read deadlines, a revision-pair refresh request and a repeat-stop. | Schedule from a pinned comparison and durable page progress. Preserve choices, cap retries and use a fresh read identity when the binding changes. |
| A status task verified six of seven criteria. Current-commit checks remained unobserved. | Spend the last eligible proof read on the outstanding requirement when its identity and remaining cost are known. Keep unchecked status unknown. |
| Full workspace history contained 11 saved admission policies covering 11 distinct runs. The latest-run policy index and the legacy policy tables returned zero for this capture. | Index the user's selected capture scope. Keep each reference bound to its original chat and run. |
| The snapshot contained 32 configured profiles and five retained model invocations. | Read invocation receipts for execution, and profile settings for preferences. A missing invocation leaves runtime, token cost and routing unmeasured. |

## Architecture and ownership

| Layer | Inputs and outputs | Owner and invariant |
|---|---|---|
| 1. Admission | User request, selected profile, chat restrictions, repository, accepted limits and active grants → versioned plan | `GitHubChatPolicy`, `GitHubTaskScope`, `GitHubIntelligencePlan`, `ConfiguredDispatchAuthority`. Resolve settings once for the primary plan. Check live authority before sending. |
| 2. Requirements | Accepted task → criterion IDs, proof predicates, subjects and prerequisites | `GitHubAcceptanceContract`, `GitHubAcceptanceWork`. Keep unsupported wording and its requirement ID available for interpretation. |
| 3. Scheduling | Outstanding requirements, current grants, tool contracts, time, calls, cleanup and evidence → one eligible action | `GitHubNextActionPolicy`, `GitHubChecklistBudget`, portable `TaskCallAllowance`. Prioritize a hard stop, unresolved remote effect, reusable proof, then eligible reads or other authorized work. |
| 4. Execution | Validated operation, exact target, fresh invocation ID, execution owner → receipt or pending operation | `AgentRunner`, native GitHub tools, `GatewayEngineeringRepository` and the Gateway job controller. The executor owns side effects. A timeout after a write goes to reconciliation. |
| 5. Repository knowledge | Revision and access-scoped intent → tree, source ranges, tests, issues, CI, comparisons | Repository map, context preparation, verified session and engineering memory. Record coverage and source identity. Reuse immutable content and refresh mutable references. |
| 6. Evidence and recovery | Receipt stream → protected checkpoint, deduplicated payloads and next recoverable frontier | `GitHubEvidenceBook`, execution ledger, workspace store and run journal. Store the exact outstanding read, cursor, revision, ownership fence and user choice where available. |
| 7. Verification and delivery | Accepted predicates + terminal observations → verified, failed or unknown per criterion → delivered answer | `GitHubVerifiedSession`, acceptance ledger and task lifecycle. Preserve distinct task, capability, delivery and release outcomes. |
| 8. Presentation and qualification | Checkpoint + receipts → progress, resume controls, diagnostics and revision-bound benchmark | Current repository, accepted criteria, open gaps, choices and next action come from the persisted run. Score only observed outcomes. |

### Decision table

| Condition at the next action boundary | Action | Wake-up condition |
|---|---|---|
| Accepted time expired or authority changed | Suspend. Retain allowance, uncertainty and partial pages. | Renewed task window or revalidated configuration for the same task. |
| A write may have reached the service | Use the exact authorized reconciliation read. Keep dependent writes pending. | Remote state establishes the outcome or the user resolves it. |
| A choice or approval blocks a criterion | Retain the prompt identity and eligible independent work. | A decision bound to that prompt or a change to its prerequisite. |
| A criterion already has eligible linked observations | Verify the linked observations locally before scheduling more acquisition. | Verification succeeds or identifies a specific missing observation. |
| The final ordinary call is the sole missing page of a pinned comparison | With Active selection, require the selected comparison criterion, its linked failure receipt, an exact issued read, one remaining page, live time and zero cleanup reserve. | A terminal observation verifies coverage, or the gap remains visible. |
| A dependency, schema or access prerequisite is missing | Record its identity and reason. Discover through the selected connection only when discovery is eligible. | A new schema, grant, target or dependency receipt. |
| Every required predicate is satisfied | Prepare and deliver the result. Persist delivery separately. | Delivered answer, or a recoverable delivery failure. |

For a resumed 32-call contract, a receipt from a 64-call window showing 11 calls spent leaves 21 available. Forty spent leaves zero available. A live remaining counter of 64 cannot establish use under a 32-call ceiling. A compatible receipt or checkpoint can recover it. Absent either, the counter is unknown. This rule applies before allocating acquisition, verification or fixture cleanup.

## Settings contract

The complete serialized GitHub profile override, including defaults, contributes to the plan's settings digest. The protected plan records a closed set of descriptive values. Editable workflow text, consent bindings and destination identifiers stay opaque in that projection. Existing chat configuration, tool schemas, accepted limits and authority revision remain in their original envelope. An effective policy can turn features off or leave them unavailable.

| Setting or input | Runtime effect and boundary |
|---|---|
| `githubTools`, `webSearch`; global, profile, local/remote and chat tool switches; connection and child allowlists | Intersect grants with selected operations. Discovery and helper models use the same restrictions. |
| `engineeringMode`, `maximumContext`, context and output limits, per-profile cap, total tokens, elapsed-time and call limits | Resolve work and context budgets against the model and accepted task. Protect output, proof and cleanup capacity. |
| `intelligenceLevel`, `sampling`, provider temperature/top-p/top-k, explicit chat reasoning and profile Auto/On/Off | Select task complexity and requested effort. Stage-specific sampling goes through provider capability negotiation. Measured reasoning requires invocation evidence. |
| `nextActionPolicy`, `evidenceElaboration`, adaptive catalog, repetition guard, output and progress limits | Original selection, shadow comparison and active selection retain their meanings. Saved budget toggles feed the request. Mandatory scoped discovery still obeys the executor's catalog rules. Elaboration controls presentation. |
| `contextVariant`, workspace `prepareIndex`, `engineeringMemory`, `allowCloudEngineeringMemory`, `graphSharingConsent`, `workspaceCheckConsent` | Select current, reference, task or semantic context and session, persistent or hybrid engineering memory. Scope source reads, indexing and sharing to the selected repository, revision and destination. |
| `workflowPreset`, `quickWorkflows` | Populate the composer. The submitted request is the authority for the task. Editing a shortcut does not rewrite earlier turns. |
| `engineeringGatewayProfileUid`, `engineeringGatewayDefaultApplied`, `executionBatchMode`, `copilotExecutionOwner` | Resolve execution owner, model and destination. Batch capability is negotiated with the selected host. The default-applied flag records setup history. Existing conversations use their saved binding. |
| `recoveryConsultConsent`, `engineeringTeamConsent`, `recoveryExecutionConsent`, `primaryPatchReviewConsent` | Advice, team work, one bounded recovery read and independent patch review have separate scopes. Revalidate destination, privacy, budget and tool eligibility for each. |
| Conversation identity, private/temporary mode, repository binding, approvals, branch protection and source-sharing settings | Retain private-session restrictions, target fences and publication checks throughout recovery. The plan and diagnostics cannot confer permission. |
| Local assist, model accelerator and preparation, research, delegation, standard chat, combined and voice entry points | Respect the owning subsystem's request and compatibility rules. Voice translation has its text-only contract. Ordinary conversation remains independent of repository planning. A configured accelerator or reviewer requires an observed execution receipt. |
| Network diagnostics, app logs, content mode and full-history selection | Collection switches are independent. The policy index follows capture scope, has a bounded reference limit and discloses truncation. |

## Feature coverage and implementation sequence

Feature IDs refer to the maintained [5.0 feature specification](intelligence-engine-5.0-complete-feature-architecture.md). The rows map every feature family into the redesign. They describe integration responsibilities. Qualification is recorded separately for each runnable scenario.

| IDs | 7.0 integration | Acceptance example |
|---|---|---|
| 01–05 | Task lifecycle, recovery, continuation registry, content-addressed evidence and page reconstruction share the accepted identity. | Restart after page three. Recover the first missing page in the same comparison. |
| 06–10 | Schema-based dispatch, progress-aware retry, restoration, failure classification and write reconciliation use separate scheduling and execution decisions. | Expire the window during an uncertain write. Renew it, reconcile once and preserve prior receipts. |
| 11–15 | Compile requirements and dependencies. Rank actions by available proof and independent work. Hypotheses travel with a disconfirming observation. | Two source reads can proceed independently while a dependent action waits for CI. |
| 16–20 | Diagnose the failing stage, set effort, route eligible models, review independently and retain verified outcomes. | Disable a helper destination. The primary retains the task and marks unavailable review evidence. |
| 21–25 | Revision-aware semantic index, incremental synchronization, impact analysis, test discovery and issue clustering use immutable source identities. | Update one tracked blob. Reuse unchanged content and refresh dependent evidence. |
| 26–30 | Pin the PR/base/head, diagnose the observed CI attempt, compare branches, detect concurrent work and qualify publication. | A worker pushes after testing. Rebind the comparison and collect checks for the new head. |
| 31–35 | Authorized capability cache, narrow schemas, compact context, source hydration and token/output budgets feed admission. | Revoke a child operation after cache preparation. Its cached schema cannot authorize execution. |
| 36–40 | Reduce streamed results, deduplicate immutable payloads, budget capture size, retain large references and measure costs. | An omitted protected payload keeps its reason. An eligible run missing usage stays in the denominator. |
| 41–45 | Project dependencies, persistent choices, resume, distinct states, revision and verification from the same task. | Reopen the conversation after process death. Show the same choice, commit and verified criteria. |
| 46–50 | Show meaningful progress, actionable recovery, acceptance, evidence navigation and repeatable benchmarks. | A completed provider response with missing checks remains partial and links to its missing proof. |

### Deployment and compatibility

This change implements a primary Android planning contract, portable call accounting, recovery admission, final comparison-page selection, Gateway job admission and dependency scheduling, scope-aware diagnostic indexing and a 7.0 JVM qualification suite. Existing persistence, tool adapters, graph, model runtimes, review and voice systems supply their established functions. The existing run-policy schema accepts the optional 7.0 plan; older checkpoints lack this observation. Historical receipts retain their recorded policy and verdict.

A new Windows work-package plan binds its head, acceptance and admission policy plus a digest of the normalized execution settings. A restored plan with changed settings becomes stale. The worker sorts forward references into dependency order, rejects cycles and missing references before storing a plan, and reopens dependent work when a previously linked receipt identity develops conflicting bodies. Repeated identical receipts remain usable. Old Gateway jobs retain their original binding and request digest.

Android evidence checkpoints and Windows worker evidence both emit `github.intelligence-decision.v7` with execution owner, selection mode, action, reason, hashed criterion IDs and completion authority set to false. Windows records the candidate before its provider call and records the subsequent selection separately. The job and the Android checkpoint supply the enclosing target and revision.

For rollout, first replay Legacy, Shadow and Active decisions on matched immutable tasks. Next compare restart and concurrent-worker scenarios against their original receipts. Then enable each eligible read route under its existing rollout control. A change to mutation ownership or a wire protocol requires its own negotiated version and replay evidence. Reverting the additive fields and scheduler selection leaves earlier checkpoints readable.

### Qualification

Run `python3 scripts/benchmark_github_engine5.py --engine 7 --output /tmp/engine7.json` from a clean checkout. For a PR-bound report, supply the PR number, full base SHA and checked-out head SHA. Full PR validation also collects 7.0 cases from fresh JUnit and records the observed checkout. Portable accounting has independent JVM tests in `core-domain`.

Measure task completion and proof coverage per accepted task. Also report false completions, duplicate remote effects, recovered interruptions, calls and tokens per verified criterion, p95 first useful progress, and unresolved criteria by cause. Keep blocked and evidence-missing cases in the denominator. Compare identical settings, feature grants, revisions and task inputs across versions. Device latency, physical inference, live mutation idempotency and release qualification require their own observations. The attachment is a baseline for those comparisons.
