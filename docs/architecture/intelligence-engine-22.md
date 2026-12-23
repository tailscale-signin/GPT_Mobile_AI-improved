# Intelligence Engine 22: finish the work already paid for

**Status:** first increment implemented, 23 December 2026. Later stages are proposals.
**Baseline:** `acac7f1a11` on `feature/windows-native-benchmark-kit` (PR #2651).
**Source audit:** diagnostic capture of build 153, commit `970151c7a3ce`, 21 December 2026.

This document upgrades the "System Intelligence 20.0" proposal in that audit. It extends
[Intelligence Engine 21](intelligence-engine-21.md) and does not add a second engine beside it.

## 1. What the audit got right, and what the code shows

The audit recorded 0 of 4 completed tasks and proposed twelve new components and 100 changes.
Tracing each error code to its source changes the diagnosis in three ways.

1. **Most proposed components already have an owner.** The branch has a planner, evidence book,
   recovery state, capability catalog, delivery proofs and transport waits. Tasks failed where
   two correct owners disagreed with each other.
2. **The audited build is about 100 commits old.** PR-head rebinding and "resolve the PR before
   reading CI" were repaired after it (`fa4243fe`, `f069e8c6`).
3. **The most expensive failure was not a storage or checksum fault.** The saved page was intact.
   Two credential filters disagreed, and the run could never satisfy both.

| Audit finding | Cause in the code | State |
|---|---|---|
| Task 2: `REPLAY_EVIDENCE_REQUIRED` after 360,560 tokens | The CI sanitizer writes `password=****`. The provider boundary read that as a new credential, blanked the whole log and refused to certify delivery. Every reread failed the same way. | Fixed, stage 1 |
| Task 4: 54.8% of calls were tool discovery | One planner bound the schema for action A while the scheduler ranked action B first, then spent a call looking up B. | Fixed, stage 1 |
| Task 4: 900 of 40,000 runs paged | Reporting knew the inventory could not fit. Planning did not ask. | Fixed, stage 1 |
| Input is 98.1% of tokens | A newly pinned schema moved to the front of the tool list. Provider caches match from the first token, so the unchanged prefix was lost. | Order fixed, saving not measured |
| Task 3: a pause looks like a failure | The lifecycle records a waiting state. The visible message said "Unable to complete the request." | Fixed, stage 1 |
| Task 1: changed PR head, unresolved source | Ordering of PR discovery and CI reads | Repaired on the branch before this work |
| Task 1: 699 of 999 check runs | Ten offset pages over a list that changes while it is read | Open, stage 2 |

## 2. Design principles

1. **One owner decides, every other owner reads that decision.** Each stage 1 defect was one
   question answered twice: what is masked, which read is next, whether an inventory fits.
2. **An obligation needs a reachable way to be settled.** A gate that no action can satisfy is a
   defect in the gate. Settling is separate from certifying.
3. **Do not pay for what is already local.** Verified contracts, retained pages and sent prefixes
   are reused before a call, a round or a token is spent.
4. **Sample, then ask.** Prove that a mechanism works with a bounded sample. Collect everything
   only when it fits the accepted allowance, and otherwise name the shortfall.
5. **Safety limits stay where they are.** No stage raises an allowance, widens access, retries an
   uncertain write or certifies a masked source.

## 3. Stage 1: implemented

### 3.1 A masked page can finish

`ModelCredentialProjection` accepts a line only when its complete value is already a mask, for
example `GITHUB_TOKEN: ***`, or when it is the exact masked header printed by `actions/checkout`.
A partial mask, a value on the next line or other text on that line is still withheld.

`GitHubReplayRecovery` marks a page **withheld** when the provider can only receive a masked copy.
The obligation is settled, the original is never certified as delivered, and the user sees one
notice. The remaining evidence continues through the normal acceptance rules.

The same rule missed command-line flags such as `--password=value`. Both filters now cover them.

### 3.2 One ranking chooses the read and its schema

`GitHubTestChecklist.focusRead` uses the scheduler's own ranking to bind the next contract. Once
the authorized catalog is verified, `GitHubChecklistSchedule` skips a schema lookup while any read
is ready. If no contract fits the round, ordinary discovery is unchanged.

### 3.3 Planning respects feasibility

An inventory whose remaining pages exceed the complete call allowance stops after three pages.
Calls are unlimited by default, so a capability audit also stops when more than 100 pages remain.
Asking for one inventory by name removes that second limit. The exact next page stays resumable,
coverage stays incomplete, and the report says how to narrow the request.

### 3.4 Stable tool order

`ToolWireOrder` keeps contracts that were sent in the previous round in place and appends new
ones. Selection, fitting and authorization are finished before it runs.

### 3.5 Messages match the state

Waiting for a choice, a GitHub cooldown, a changed pull request, a spent allowance and unfinished
checks have their own wording. Status codes such as 401 match only as separate numbers, so a
commit hash can no longer produce an account warning.

### 3.6 Evidence

The tests compile the changed files against the published debug build of the baseline commit.

| Check | Baseline | Stage 1 |
|---|---|---|
| Real saved log page with a masked secret, through the runner | `REPLAY_EVIDENCE_REQUIRED`, blocked | Completes, error text delivered |
| Simulated read-only audit without long histories | 57 calls, 19 lookups | 40 calls, 1 catalog read |
| Simulated audit with a 40,000-run history | 30 pages of that history | 3 pages |

The simulation uses the production planner with synthetic GitHub responses. It is not a handset
measurement. Completion rate, latency and token use on a device are unmeasured.

A related set of about 2,300 host tests was run on the baseline and on stage 1 with the same
harness. No test failed on stage 1 that passed on the baseline. Tests that need Android,
Robolectric or a device were not run locally and remain with hosted CI.

## 4. Stage 2: next, in order

| # | Change | Seam | Accept when |
|---|---|---|---|
| 1 | Atomic check totals. Read `statusCheckRollup` counts by state in one GraphQL request, then fetch names only for failing runs. | `GitHubWorkspaceClient.get_commit_status_summary`, `GitHubStatusEvidence.checks` | 999 checks are summarized while new checks arrive, and a missing rollup falls back to pages |
| 2 | Independent audit reads run together, up to four at a time. The executor already supports a dependency-aware batch. The session binds only one contract per round. | `AgentProviderSession.requiredToolAction` returning several actions, `GitHubReviewWave` as the model | Wall time falls on the same allowance, with identical receipts and no write in a batch |
| 3 | Withhold one line instead of the complete text. **Needs an owner decision, see section 6.** | `ModelCredentialProjection` | Adversarial cases for multi-line, quoted and repeated secrets pass |
| 4 | Record cached input tokens per invocation beside total input | `OpenRouterReceipts`, invocation ledger | A repeated GitHub task shows its cached share |
| 5 | Warn before an export when recording is off | Diagnostic export entry | The user sees what will be missing before exporting |

## 5. Stage 3: measure before expanding

Freeze a replay set from the four audited tasks. Run each on the baseline and on stages 1 and 2
with the same model, repository revision and allowance. Publish completion, verified criteria,
calls, input and cached tokens, and time to the first useful sentence.

Do not raise effort levels, add agents or start another engine until that comparison exists. The
two costliest failures in the audit occurred in deterministic code, where more reasoning cannot
help.

| Measure | Audit | Target for the replay set |
|---|---|---|
| Tasks finished or correctly paused | 1 of 4 | 4 of 4 |
| Discovery share in a deep audit | 54.8% | Below 10% |
| Runs blocked by a page that cannot be delivered | 1 | 0 |
| CI diagnosis input tokens | 353,656 | Below 100,000, reported with cached share |

## 6. Decision needed

A file that mentions `password: String` is currently withheld from the AI in full. Splitting this
repository's Kotlin sources into 8,000-character pages withholds 274 of 6,431 pages across 195
files, mostly the authentication and provider code. Withholding only the affected line would
restore that context.

It also narrows a protection. A secret that continues onto another line, or is repeated elsewhere
without its label, needs explicit handling. Stage 1 therefore does not change this rule. The
repository owner should choose between the current rule and a line-level rule with a fallback to
full withholding for every ambiguous case.

## 7. Traceability to the audit's 100 changes

"Owner exists" means the named code was found on the branch. It does not mean the behaviour was
qualified on a device.

| Items | State | Where |
|---|---|---|
| 1, 4, 51, 52, 53 | Repaired on the branch before this work | `GitHubSelfTestPullReads`, `GitHubTaskAcceptanceScope`, `GitHubReviewComparison` |
| 2, 3, 33 | Cause fixed here | `GitHubReplayRecovery`, `ModelCredentialProjection` |
| 7, 18, 19, 21, 22, 25, 54, 58 | Improved here | `GitHubTestChecklist`, `GitHubChecklistSchedule` |
| 9, 68, 72, 79 | Wording fixed here, controls exist | `FriendlyFailurePresentation`, `GitHubTaskLifecycle`, `GitHubDecisionTool` |
| 46 | Order fixed here, saving unmeasured | `ToolWireOrder`, `OpenRouterTurnRouting` |
| 5, 24 | Owner exists | `ToolArgumentValidator`, `ToolArgumentRepairBudget`, `GitHubRecoveryCalls` |
| 6, 8, 16, 71, 74, 77, 78 | Owner exists | `GitHubExecutionContinuation`, `GitHubAcceptanceWork`, `GitHubEvidenceBook` |
| 10, 26 | Owner exists | `ToolRepeatAdmissionHistory`, `GitHubActionIdentity` |
| 11 to 15 | Owner exists | `GitHubSelfTestPrerequisites`, `IntelligenceIntent`, `GitHubInvestigationProgress`, `GitHubNextActionPolicy` |
| 20, 50 | Owner exists | `GitHubChecklistBudget`, `IntelligenceTurnLedger` |
| 23, 28, 29, 30 | Owner exists | `GitHubActionSchema`, `GitHubAuthorizationBoundary`, `GitHubTransportWait` |
| 31, 32, 34 to 40 | Owner exists | `GitHubResultViews`, `ToolResultDeliveryProof`, `GitHubClaimBatches`, `SavedPageReadingIntegrity` |
| 41 to 45, 47, 48 | Owner exists | `ToolExchangeCompactor`, `ToolReplayIndex`, `GitHubCiLogReader`, `GitHubContinuationMemory` |
| 55 to 57, 59, 60 | Owner exists | `GitHubPaginationConformance`, `EffectiveBranchPolicy`, `GitHubOwnedFixtures` |
| 75, 81 to 87 | Owner exists | `GenerationQueueManager`, `UltraConcurrentSession`, `AgentRunCoordinator` |
| 88 to 90 | In progress on the branch | Modular Lite and Play delivery work |
| 17, 27 | Open, stage 2 item 2 | `IntelligentToolBatch` |
| 49, 95, 96, 98 | Open, stage 3 measurement | Invocation ledger, `FrameTimingRecorder` |
| 61 to 67, 69, 70, 73, 76, 80 | Not assessed. Needs a device or screenshots. | Presentation layer |
| 91 to 94, 97, 99, 100 | Not assessed here, except the stage 2 export warning | Diagnostics and release gates |
