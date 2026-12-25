# Observed recovery and tool delivery — 2026-12-13

## Implemented behavior

The existing resolver, measured wrapper, execution budget and durable tool journal now carry a versioned observation that separates execution evidence, recovery eligibility, task completion and answer delivery. Missing facts decode as unknown. The observation cannot grant dispatch or budget authority, and a newer unsupported observation is retained unchanged. Tool success alone does not establish remote acceptance, task completion, persistence or rendering.

`ToolOperationEffect` records trusted local read, verified idempotent write, mutation or unknown semantics independently of result sharing. The resolver supplies this contract from its audited built-in inventory or the existing local MCP read approval. Measured and budget wrappers retain it. A tool name, remote capability or remote annotation cannot promote an unknown operation. Only a read effect permits generic read replay; an idempotent-write label does not create a submission path.

A search aggregate has a read effect only when every selected child and any post-search callback have trusted read effects. For an eligible transient failure, the aggregate makes at most one additional attempt for that failed member. It preserves successful siblings and the original failed receipt, records a distinct child attempt, and uses the same child authorization, call/output allowances, effort limits, configuration revision and search deadline. Authentication failures, provider cooldowns, cancellation, unknown effects, failed preparation, and exhausted allowances do not gain this recovery. Successful children are not repeated by the recovery pass. Every attempted child remains in cost and request accounting.

The existing `ToolBatchCheckpoint` owns claims and results. Concurrent instances cannot dispatch the same live read claim. Durable dispatch fences bind the result commit to its owner. An interrupted read receives a new current attempt while retaining its original attempt identity; an interrupted write is refused with its original uncertainty intact. An unsent subsequent receipt cannot replace an earlier durable unknown result. Old journals lacking attempt evidence keep that evidence unknown.

The same journal durably reserves one answer-only synthesis attempt per accepted run. The reservation requires settled retained evidence and survives reopening and compaction. Gateway capability wait admission now checks that entries, pending work and synthesis reservations are empty while capturing the checkpoint under the same lock, so a separate observation cannot race a new tool claim. Provider routing, answer-only dispatch and terminal delivery are implemented in the companion delivery lane.

At actual exception catches, bounded reporting captures sanitized cause types, the original fingerprint and the witnessed stage without replacing operation facts. The first caught evidence survives outer wrappers. Diagnostic capture uses the shared `captureIssueReport` admission guard; losing optional telemetry does not change a receipt or replay decision.

## Requirement mapping

| Requirement | Production integration | Behavior evidence |
| --- | --- | --- |
| CON-01 | `ObservedExecutionOutcome`; measured and budget wrappers; companion delivery projection | Missing/malformed facts remain unknown; future projection is retained; success does not imply task completion or delivery. |
| CON-02 | `ToolOperationEffect`; resolver, measured wrapper, bound budget, search/crawl composition | Sharing disabled still preserves read safety; hostile read names remain unknown; idempotent-write effect never grants generic replay. |
| CON-03 | Existing `ToolExecutionBudget`, durable call allowance, original search deadline and immutable policy | Three physical read attempts remain charged; reopening cannot expand the accepted ceiling; deadline/call exhaustion retains sibling success. Companion Gateway/answer work retains original task deadline. |
| CON-04 | `ToolBatchCheckpoint`, existing `DurableTransitionJournal`, private claim/fence | Fresh and recovered concurrent read claims dispatch once; canceled mutation is not replayed; committed results restore without dispatch. |
| CON-05 | Journal v4 migration; observed-outcome decoder; bound no-effect receipts | v1–3 upgrade preserves unknown operations and round debt; future journal is refused without rewrite; future observed record is preserved without replay authority. |
| CON-06 | `PolicyShadowObservation.recovery` emitted by measured failure path | Active and legacy eligibility are recorded as passive values; both authority fields are false; one actual backend invocation occurs. |
| TOOL-01 | `MultiEngineSearchTool`, `aggregateWebSearch`, `SearchCrawlStage`, companion ChatRepository wiring | All-read composition and explicitly read callback allow eligibility; mixed and unknown callback remain conservative. |
| TOOL-02 | Existing bound child executor and aggregation pass | Only the failed child retries; both original failure and successes remain; original debt/deadline constrain attempts. |
| TOOL-03 | Durable original/current/parent attempt hashes; `ToolReconciliationEvidence` | A later local refusal keeps original unknown code/identity; an old record with no attempt identity does not invent one. |
| TOOL-04 | `ToolExceptionEvidence` in measured, runner, budget and search catches | Original sanitized cause/stage retained; secret hostname absent from receipt; cancellation propagates. Shared diagnostic budget implementation is in the diagnostics lane. |
| TOOL-05 | Existing mutation owner and reconciliation barrier; strengthened `ToolResultCheckpoint.confirmsNoEffect` | Missing/foreign call identity and future projection do not release a write; original key, payload, service/account and dedup-window fields survive unchanged. No new automatic write submission is introduced. |

## Rollout and recovery compatibility

`SearchMergePolicy.recoverTransientReadMembers` is an immutable, captured policy gate (policy version 3). A newly created aggregate can set it to false for a rollback. That disables its recovery pass and retains successful evidence; it does not replenish counters, alter live callback authority, replace original request parameters, or change an already captured policy. The aggregate still revalidates the original configuration revision and child authorization. The passive eligibility observation records the current trusted-effect decision and the prior read-approval candidate; it executes neither candidate.

Journal schema 4 makes dispatch fences and synthesis reservations durable. Versions 1–3 migrate under the current journal owner without discarding their transition position, unknown claims, retry identities or loop debt. A reader that does not support schema 4 must preserve the files and refuse to resume them. Rolling code backward is not permission to delete, downgrade or recreate those journals. Restore a reader supporting the original journal, or reconcile the retained operation through its existing owner. Unknown newer outcome projections similarly remain intact and do not grant no-effect proof.

## Verification scope

The repair harness compiles whole current production owners for tool budgeting, measured execution, search aggregation, operation effects, outcome projection, the tool checkpoint and transition journal, and receipt migration. It executes unchanged JUnit test classes with synthetic faults. These are regression controls, not a claim to reproduce an incident's unavailable stack or network cause. The archived incident reports remain separate evidence; the provider TLS failure in issue #3741 is not asserted to be the cause of the earlier tool failure.

Host boundaries are explicit: Android `AtomicFile` publication is a JVM file shim, the test runner is a plain JVM runner, Room annotations are shape ports, small-result compaction is bounded identity projection, and optional GitHub/provider-wait, Combined ledger, reporting storage, transport classification and permission integrations are ports. The host result therefore does not qualify Android power-loss behavior, Room transactions, live HTTP, actual provider synthesis, the full AgentRunner, diagnostic memory admission or device performance. Native tests remain in the app suite for hosted Android validation. Shared architecture references and final integrated release checks are owned by the integration lane.
