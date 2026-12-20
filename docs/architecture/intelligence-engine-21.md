# GPT Mobile AI • Intelligence Engine 21

## 01  |  What the system must deliver

**Decision draft • 19 December 2026 • Android and Gateway**
Repository [tailscale-signin/GPT_Mobile_AI-improved](https://github.com/tailscale-signin/GPT_Mobile_AI-improved) • [Draft PR #2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651) • branch `feature/windows-native-benchmark-kit`

The app should answer every part of a request it can substantiate, keep working on recoverable gaps and explain any remaining limitation in plain language. A single failed comparison must leave the observed build, PR and independent findings usable. An uncertain write must stop any action that could duplicate it.

**The decisive test is the user's actual comparison.** Five profiles saw two changes before the phone stopped. A direct comparison of the same commits found **218 paths**. A trustworthy response must distinguish a sample, a complete inventory and an actual review of the changed code.

| Measure | Observed or calculated | Required behaviour |
|---|---|---|
| Selected turn | 7 runs, all blocked | Each profile returns an answer or a specific recoverable status. |
| Installed to observed head | 159 modified and 59 added files | Exact set equality with Git, including status and object identity. |
| Fallback traversal | 93 changed directory pairs | Permit 24 progressing batches of four when the existing allowance fits. |
| Overall PR | 8,261 changed files reported | Keep this separate from the deployed build comparison. |
| Open cases | 34 issues, 68 incidents | Retain one regression specification for each failure family. |

### Architecture decision

Introduce one deterministic decision layer between task acceptance and the existing execution owners. Give it a list of user objectives, typed evidence, authorized capabilities, progress and remaining resources. It returns the next permitted action for each objective. Models propose interpretations and write answers. Executors control access, dispatch and persistence. Only the independent acceptance logic certifies completion.

Adopt this gradually. Keep existing profile choices, tool permissions, context limits, local device support and durable task history. First ship measurable repairs to comparison recovery, profile readiness and delegated research. Expand to shared reads, resumption, evidence matching and cross-mode scheduling after parity tests.

This is a design and acceptance plan. A test target here is a proposed release condition. Implementation evidence belongs in the change record.

## 02  |  Reconstructing the failure

**Primary evidence.** The partial diagnostics archive for chat 19, message 107, records version 0.9.66.19, build 153. Its SHA-256 is `889b90b078921301e26ba11638f960d6cc9d6dec26c2f89a776c80a38fa0015d`. The selected request asks for a deep analysis of an interaction against the latest PR.

| Identity | Immutable revision |
|---|---|
| Installed Android source | `178ca14f157c9c46b884f04d407c3c067946cfed` |
| Observed PR head | `65a318b36db59ef20d28c92384c022129373dd45` |
| Observed main / PR base | `6435462ac6f306d63b720205a9f2aafc33de1e4d` |
| Design working branch after sync | `26b74138b4201497a4dc5f644bd791886f8b974f` |

### Three outcomes from one request

1. **Five comparison failures.** PR discovery and metadata each succeeded five times. Each subsequent changes request used the installed SHA and observed head with patches enabled. One page listed RELEASE_NOTES.md and release-scope.json. The second patch was unavailable. Both trees were incomplete and the total covered confirmed differences only. No remote next page existed. The responses repeated a broad explanation and obscured the installed baseline.
2. **One disabled profile.** The profile had tools disabled. The recorded response content was empty and the timeline held a repository admission error. The archive cannot establish what the screen rendered. A repository picker alone cannot fix a disabled profile.
3. **One failed preparation.** A selected delegate model was unloaded. A failed empty handoff was described as unnecessary research. A subsequent tool readiness check had zero executable tools. These are separate stages. The archive does not establish the ownership preference that produced the empty tool set.

### Evidence limits

The 16 tool records comprise 15 GitHub operations and one delegation. Seven run records show BLOCKED. Five acceptance records leave two of three requirements unmet. The selected comparison receipts do not establish a response-size error, a GitHub outage or an Android crash. Log collection lost some events. Treat absence of telemetry as unknown.

Trace the observations to capture-context, conversation, profiles, runs, tool-receipts, workspace, invocations, run-journal, critical-app-logs and recent-app-logs JSONL files. Keep raw prompts, account identifiers and device logs outside the repository.

## 03  |  A single decision model

### What survives from the current engine

| Existing owner | Preserved responsibility | New contract |
|---|---|---|
| AdaptiveIntelligenceController, IntelligenceExecutionPolicy | Effort, optional work and response allowances | Supply bounded estimates and user intent. |
| AgentRunCoordinator, IntelligenceRunControlScope | Run ownership, stop, finish and deeper review | Require a matching run and ownership fence on every transition. |
| ChatRepositoryImpl, AgentRunner | Build sessions, execute accepted calls, handle cancellation | Dispatch only an eligible action with a recorded reservation. |
| GitHubReviewComparison, GitHubEvidenceBook, GitHubVerifiedSession | Bind revisions, keep receipts, verify claims | Report individual coverage and gaps to the decision layer. |
| IntelligenceWorkflowSession, research journal, Combined and Gateway stores | Mode-specific durable work | Return the same outcome vocabulary and source references. |

### Proposed persistent records

- **Task** holds the accepted request digest, chat, user turn, revision, selected profile, model, effort, sensitivity, ownership fence, deadline and contract version. A changed user objective creates a new revision.
- **Objective** holds a stable ID, dependencies, required or optional flag, evidence predicate, minimum useful answer, estimated cost and stop rule. Cycles and unknown dependencies fail validation before dispatch.
- **Capability** binds account, connection, executor, allowed operation, schema digest, destination, authorization generation and expiry. The catalog can describe a tool without making it executable.
- **Attempt** records logical operation, physical attempt, canonical argument digest, effects class, reservation, dispatch phase, response certainty and any reconciliation handle.
- **Observation** records immutable subject, source, collection time, generation, origin, content hash, covered units, missing units and omissions. **Claim** links an answer span to a predicate and observation IDs.
- **Checkpoint** records cursor type, scope digest, verified progress, outstanding work, resource balances and last committed sequence. A checkpoint never grants access.

Read one consistent snapshot, calculate a decision, atomically reserve its resources and persist its intent before invoking an executor. Append the receipt and update the objective in one transaction. If the version or fence changed, discard the pending decision and reload. An interrupted write goes to reconciliation.

## 04  |  Decisions, budgets and failure recovery

### Decide in this order

1. **Check identity and authority.** Respect cancellation and changed settings immediately. An uncertain effect takes precedence over retry. Independent reads may proceed only where policy and data dependencies permit.
2. **Resolve satisfied objectives.** Reuse authorized evidence with matching subject, generation and freshness. Ask one narrow question only when missing user input actually changes the action.
3. **Fund the answer first.** Reserve output, verification, cleanup and safe persistence. Charge logical calls, physical requests, resulting bytes, model tokens, time and cost independently. Child agents draw from the parent reservation.
4. **Rank the remaining work.** Prefer a required dependency, then the greatest number of unresolved criteria a read could inform, then the least additional time and cost. Break ties by stable operation ID. Run independent reads concurrently inside the admitted bounds.
5. **Check progress.** A new covered range, directory pair, page identity or verified criterion counts. Rewording a request, receiving a duplicate or waiting without new evidence does not. Choose one materially different eligible strategy or stop that objective.
6. **Finalize per objective.** Emit verified, partial, awaiting input, temporarily unavailable, reconciliation required or cancelled. Mark overall completion only if every mandatory criterion passes and no required effect is unresolved.

| Signal | Permitted response | Must preserve |
|---|---|---|
| Local rejection before sending | Rebuild a smaller request once when the change is measurable | User constraints, evidence anchors and output reserve |
| Read interrupted | Resume an exact checkpoint or an eligible alternate source | Read scope, freshness and backoff |
| Same failure and no progress | Stop this strategy, retain independent work | Original typed reason and first missing unit |
| Sent write, response lost | Read back the operation by its durable ID | No second mutation until reconciled |
| Policy changed | Recalculate eligibility at the current stage | Completed effects and new delivery restrictions |

Persist the failure class and resource that actually stopped work. A high remaining call count is irrelevant when bytes are exhausted. Missing measurements never become unlimited capacity. A recommendation from the model cannot change a hard limit.

## 05  |  GitHub comparison and code review

### Bind the question before collecting files

Resolve the selected account, host and repository. For “latest PR”, select the newest created open PR from a complete eligible inventory. Check the repository of each ref, including fork ownership. Record the PR number, observation time, head, PR base and running build independently. An interaction review compares the running build to the observed head. A branch review uses the requested baseline. A whole-PR audit has its own complete inventory requirement.

### Recover the exact file set

1. Resolve commits to tree IDs. Prefer complete, validated recursive listings. Otherwise walk paired directories, skipping equal subtrees. Compare object IDs, names, modes and types. Treat moves as add and remove until separate evidence supports a rename.
2. Save the pending queue, verified count and observed rows under the exact pair and authority. Validate checkpoint integrity before reuse. A single incomplete directory cannot prove a deletion. Do not trust a response that changes its tree ID or repeats a path.
3. Return compact progress during traversal. Separate directory discovery, file pages, patch availability, read source ranges and verified findings. A terminal page containing only confirmed differences is an incomplete tree. Never invent another page or mark every file reviewed.
4. For an eligible older patch request with a confirmed partial-tree result, issue at most one narrower metadata read on the same connection and pair. Require a trusted, read-only dispatch with no unknown effects or cooldown. A blocked or malformed result cannot authorize replay.
5. Continue only with increasing directory coverage and valid bindings. Bound automatic continuation independently of the task budget. Use up to 32 batches of four pairs in the first rollout. End sooner on cancellation, lack of progress, resource exhaustion or denied access.
6. Once both trees are complete, stream stable pages of at most 100 files. Verify a single generation, unique identities, contiguous coverage and an exact terminal total. Fetch selected before and after ranges, callers and tests for each claim. Omitted or binary patches never imply zero changes.

**Regression oracle.** A no-rename diff of the two recorded revisions yields 218 files across 93 directory pairs including the root. The prior 12 batches cover at most 48 pairs. A full four-pair fallback needs 24 batches plus two additional pages at size 100. Treat these as logical steps. Network traffic and source review are additional work.

## 06  |  GitHub engineering and safe writes

### Match evidence to the requested action

| Request | Minimum evidence | When evidence is incomplete |
|---|---|---|
| PR status | Matching repo, PR, base and head, requested checks, statuses, reviews and applicable rules | Name the missing category, include observed status and timestamp. |
| Diagnose a failed build | Exact run attempt, job, first actionable failure and corresponding source or config | Distinguish a log hint from a reproduced cause. |
| Review code | Exact comparison, inspected ranges on appropriate sides, impact and test evidence | List reviewed paths and unanswered questions. State sample boundaries. |
| Implement a change | User scope, current branch, expected parent, staged diff, validation outcomes | Keep a reviewable patch and record blocked checks. |
| Merge or release | Specific authorization, current required checks, approvals, correct target, artifact provenance | Preserve the existing draft or release state. Never infer success from missing checks. |

### Preserve a moving target

Before publishing a status claim or preparing a mutation, refresh the mutable identity once. If the head moves, keep old facts bound to their original SHA. Reuse a source excerpt only after confirming the same blob and relevant dependencies. Re-evaluate changed tests, affected callers, checks and approvals. A second move produces an as-of answer and a new checkpoint instead of an endless restart.

Use typed pagination tokens. Page numbers, GraphQL cursors, local view offsets and saved tree checkpoints each have separate schemas and owners. Validate a mutually exclusive continuation before any dispatch. A stale view can trigger a fresh authorized read. It cannot represent a remote receipt.

### Make an effect recoverable

Stage an operation with its expected parent, canonical input hash and result lookup before sending. Serialize writes per repository and ref. Verify the resulting commit, PR or artifact by server readback. If the server response disappears, reconcile that operation before further dependent actions. A non-fast-forward branch update prompts fetch, conflict review and affected retests. Never overwrite a concurrent contributor.

Destructive capability tests require a separately authorized disposable fixture and funded cleanup. If unavailable, report the affected tests as untested. Keep issue closure, publication and repository administration separate from diagnosis or a draft branch edit.

## 07  |  Ordinary, multi-profile and research chats

### Route by user intent

| Surface | Default path | Failure behaviour |
|---|---|---|
| Single chat | Answer directly for stable questions. Acquire evidence for freshness, explicit sources or uncertainty. | Preserve a useful response with precise limits when an optional source fails. |
| Multi-profile | Create one turn with independent profile contracts. Share eligible read results within the turn. | A disabled or unavailable profile gets its own status. Other profiles continue. |
| Combined | Keep contributions, disagreements and source IDs separate until synthesis. | Attribute partial coverage and exclude rejected or unverifiable assertions. |
| Research and crawler | Plan source diversity, cost and deadline before parallel acquisition. | Skip denied sources, rotate eligible alternatives, preserve citations and unresolved questions. |
| Voice and local models | Use the selected language, device capabilities and user data policy. | Stop stale playback, preserve the text and explain missing audio or model availability. |
| Gateway and ULTRA | Require a matching server job, selected model and delegation policy. | Restore the known job or disclose missing preparation. Keep private work on permitted destinations. |

### Share a read without sharing authority

Coalesce simultaneous, equivalent read requests by tenant, account, connection, permission generation, repository, operation, normalized arguments, freshness, output policy and turn. Each subscriber must independently pass admission on join and delivery. Exclude writes, user-specific views, forced independent verification and incompatible privacy scopes. Never cache an error as a valid answer. One subscriber cancelling must leave other authorized subscribers intact.

For the five eligible profiles in the example, the goal is one discovery and one metadata read when policy permits. Record one physical charge, logical references for each subscriber and the original observation ID. A shared result cannot count as an independent confirmation or advance a live traversal.

### Delegate honestly

Classify the result as complete, partial useful, unnecessary, empty or failed. Require a nonblank usable handoff for success. A failed preparation cannot become “no research needed.” Reuse only tools already granted to the primary and permitted by the ownership contract. If that contract requires a delegate, offer configuration guidance and a clearly labelled partial result.

## 08  |  Context, retrieval and answer quality

### Allocate effort under real limits

Preserve the existing five effort settings. Instant starts directly or uses one to two reliable searches when needed. Fast adds a small follow-up. High verifies the main claim. Extra High can follow dependencies and counterevidence. Pro allocates more independent sources and review time only while uncertainty falls. Every setting obeys the same acceptance requirements. Keep the selected model. Preserve fastest-first Instant and cost-first Pro preferences for eligible OpenRouter hosts only.

Compute the final serialized input plus safety margin and promised output before dispatch. Keep the original user constraints, required instructions, tool schemas for the next action and source anchors. Trim repeated descriptions, optional memories, redundant prose and old tool previews in that order. Recount after each change. If the minimum still will not fit, provide the measured shortfall and choices that preserve the user's privacy.

**Capacity regression.** In case #4041, one rejected plan used 6,146 prompt tokens, 2,570 safety tokens and 768 output tokens against 8,273 available. It exceeded capacity by 1,211 tokens before dispatch. Shrinking output alone cannot solve that example. Replan once only when an unsent application receipt proves the request never left the device.

### Bound acquisition without losing sources

Charge read bytes separately from the smaller preview sent back to a model. Preserve source identity, date, result type, authorization and a bounded excerpt. Deduplicate by source and content. Keep full documents only within authorized storage. A preview, malformed page or search snippet cannot satisfy a read requirement. A 401, 402 or 403 blocks that source under the current authority. Respect access restrictions and backoff. Use a different eligible source or name the gap.

### Verify before display

Decompose the answer into factual claims and requested output constraints. Match each material claim to a typed observation. Check scope, freshness, units, citations, required sections, structured formats and contradictions. Allow one bounded correction that addresses a specific failure. Retain the last verified result if an optional critique fails. Separate transport completion, generated text, accepted evidence and successful delivery.

When a stream breaks, preserve visible text with its boundary. Resume only through a supported continuation. Prevent duplicate paragraphs and avoid silently resending a billable request.

## 09  |  Persistence, user experience and diagnostics

### Recovery after interruption

Add versioned records behind the existing Room and Gateway task stores. Start with additive optional fields. Keep old records readable as historical evidence with unknown fields. Unsupported versions or a failed integrity check disable resumption for that affected step. Migrate using a single transaction, explicit defaults and rollback tests. Do not silently rebuild the database or replenish a spent budget.

Use a single active owner per run. On restart, validate the ownership fence, objective digest, current permissions, deadline and last durable sequence. Restore the newest valid checkpoint, reconcile outstanding effects, then continue only the remaining eligible work. Keep source bytes encrypted and evictable. Apply retention and deletion to derived records and caches. If storage fails, surface a local warning and stop operations requiring durable intent.

### What people should see

Show a short stage and measured progress when known. Keep the reasons and technical evidence expandable. Deduplicate identical problems within one turn while retaining per-profile detail. Offer actions such as selecting a repository, loading an authorized model, resuming a verified checkpoint or finishing with current evidence. Offer a retry only when the action is safe.

> **Example of an interrupted comparison**
> I confirmed two changed files between build 178ca14f and PR #2651 at 65a318b3. Both directory listings were incomplete, so the total is unknown. I can still review the confirmed files. The PR's overall file count covers a different comparison.

Store system status separately from assistant-authored text. Never emit a blank terminal bubble. A progress update cannot become a verified answer. Keep network operations, JSON parsing, compression and journal writes off the Compose UI thread. Combine repeated progress frames and preserve the final state, cancellation and accessibility announcement.

### Diagnose the cause, protect the data

Record the typed failure stage, owner, first cause, last action, attempted recovery, result, source coverage, dispatch certainty, remaining budget dimensions and revision identity. Bundle duplicates using scoped identifiers and preserve occurrence counts. Suppress raw prompts, source text, credentials, account IDs and unredacted URLs in shared reports. Log omissions and capture loss explicitly. A provider error without storage evidence should stay unclassified until corroborated.

## 10  |  Regression map for every open case

The snapshot covers [issues #4031 through #4064](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues?q=is%3Aissue+created%3A2026-12-19..2026-12-20) and 20 comments. Expanding six batches gives **68 incident IDs, 42 run hashes and 19 codes**. Only 57 incidents include detailed contexts. One run may produce several reports. Counts are diagnostic volume, not independent failure probabilities.

| Cases | Signals and proposed regression |
|---|---|
| #4031, #4040 | Separate storage, model admission and stream termination. Inject each independently and require the first observed cause, preserved text and correct dispatch state. |
| #4032, #4033 | Move a PR during checks and exhaust 32 calls. Rebind the new head, retain old evidence and mark missing commit checks explicitly. |
| #4034, #4035, #4056, #4057, #4063, #4064 | Replay partial trees, missing patches and generic tool failures. Match all 218 files when funded. Withhold complete status on interruption. Never repeat an unproductive request. |
| #4036, #4051, #4054 | Expire a 900-second task, remove an executor or withhold a disposable fixture. Preserve completed tests, unmet prerequisites and cleanup capacity. |
| #4037, #4059, #4062 | Supply many unrelated receipts and zero matching proof. Bind by criterion, repository, revision and generation. Reject stale claims. Request only the missing observation. |
| #4038, #4039, #4042 | Exhaust 24,576 result bytes while calls remain. Label preflight rejection separately from unresolved effects. Reserve synthesis. Verify no duplicate mutation. |
| #4041 | Replay both rejected context allocations. Preserve required instructions, fit after compaction or fail before dispatch with the measured deficit. |
| #4043–#4049 | Inject timeouts, denials, payment requirements and negative cache hits. Bound retries, rotate eligible sources and stop acquisition before final answer starvation. |
| #4050 | Supply both a page and a cursor. Reject the conflicting request locally and request an unambiguous authorized continuation. |
| #4052, #4053 | Break a document read. Return supported sections, identify the missing source and enforce requested format or report why it remains unmet. |
| #4055, #4058 | Change policy before admission and after dispatch. Replan the former. Recheck delivery authorization for the latter and preserve the operation ID. |
| #4060, #4061 | Disable all tools on one profile and unload a delegate on another. Require distinct, actionable status and no permission expansion. |

Case reports span build 153 at three source revisions. Correlation by run helps select tests. It does not prove one failure caused another or that a defect persists at the current PR head.

## 11  |  Implementation and release criteria

### Delivery order

| Phase | Production work | Exit evidence |
|---|---|---|
| 1 • First repairs | Bound progress on exact tree pairs, handle eligible historical receipts, distinguish missing executors and failed research. | Kotlin regressions, offline comparison against Git and existing host checks. |
| 2 • Shared controller | Integrate objective decisions, admission snapshots and per-attempt receipts across ordinary and GitHub chats. | Deterministic replay, including cancellation, resume and lost-response scenarios. |
| 3 • Acquisition | Add authorized read sharing, adaptive context packing, source rotation and retained evidence reuse. | Matched multi-profile, prompt-capacity and research failure tests. |
| 4 • Engineering | Complete per-criterion evidence matching, mutable ref invalidation and readback workflows. | Disposable-repository integration tests with actual API and job receipts. |
| 5 • Delivery | Migrate stores, add actionable status and consolidate diagnostics. Qualify all chat surfaces. | Android upgrade, process death, accessibility, latency and provider trials. |

### Proposed gates

- Zero false complete results, repeated uncertain writes, stale-head approvals or cross-profile disclosures in adversarial tests. A single violation stops rollout.
- Require exact file-set and status equality on the incident pair. Validate empty trees, changed modes, submodules, inaccessible blobs, malformed pages, a stalled walker, cancellation, a different account and exhausted budgets.
- Require a visible terminal state for all seven profile scenarios. Track success per objective, first useful answer time, recovery rate, duplicate physical calls, bytes per verified claim and p50/p95 latency by effort and device. Report denominators and missing data.
- Run matched trials with the same model, request, authority and budget. Start with at least 30 paired repetitions per latency scenario. Investigate a p95 regression over 10% before expanding. Treat live device, provider and remote repository tests separately from synthetic tests.

### Rollout and rollback

Start in shadow mode for new scheduling decisions with no extra network effects. Enable read-only recovery first, then cohort-based opt-in. Keep the existing adaptive review switch and independently disable new sharing or scheduling. On rollback, preserve user data and pending operation IDs, stop dispatch under incompatible schemas and let the old reader consume supported records.

Use the repository's fast validation, then full Android and Gateway suites, then physical-device and controlled live qualification. Record changed branch heads and rerun affected checks. Keep completion, merge and release decisions distinct. This design assigns no release approval.
