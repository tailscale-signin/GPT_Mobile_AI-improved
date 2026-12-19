# Current issue and composer repair — 15 December 2026

## Source and scope

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Draft pull request: [#2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651), `feature/windows-native-benchmark-kit`.

The review started at `b8c2b87cb2bf9709ba71536736caa1581387bed2`, with main at `6435462ac6f306d63b720205a9f2aafc33de1e4d`. During implementation the branch advanced through `87a54c9` to `f1f5572915d09a52a883c67fdf4b5f925b971d4b`. Both concurrent commits are preserved. In particular, the concurrent search-capacity repair supplies the retained `EvidenceCompaction` API, causal diagnostics and regression tests; this change builds on that repair.

The initial complete open-issue snapshot contained 23 issues, #3815–#3837. A final refresh found seven additional reports, #3838–#3844; all 30 were reviewed. Their diagnostic builds predate the reviewed head. The saved 42-row Instant–Pro backlog, 75-row UX backlog and execution-intelligence backlog were read as requirements, then compared with current code. This patch records the verified changes below; it does not mark every historical backlog item implemented or every historical incident reproduced.

## Implemented behavior

### Search evidence and partial completion

`AppAssistedSearch` handles insufficient residual context as a typed capacity outcome. It retains acquired sources in the trace, emits one contextual error, and does not throw the old `IllegalStateException`. Full source URLs remain intact, a blank fetched body falls back to its useful snippet, and sentence selection preserves supporting claims and exact adjacency. Source identifiers remain attached to their input records when ranking changes. Preview truncation, page capture truncation and selected-excerpt truncation are recorded separately.

The sentence scan is bounded and fitting uses neighbor/gap length accounting, avoiding repeated reconstruction of all selected sentences. A fetched page whose bounded excerpt is empty is not promoted into a useful completed read.

A native multi-engine aggregate can now retain completed sibling evidence when another **proven read-only** operation has an unresolved outcome. The proof is request-local, bound to the exact returned result, and requires unchanged configuration and live authorization within the original acquisition deadline. Unknown/mixed effects, unsupported receipts, changed payloads, authority revocation, exhausted budgets and cancellation cannot use it. The uncertain operation remains uncertain; it is neither replayed nor declared settled.

Only the settled source records enter the writer. The cache is invalidated for this partial outcome, further engine attempts/refill/page reads stop, and `ChatRepositoryImpl` also disables subsequent connected-memory recall, delegated preparation, provider tools, Gateway local tools and dynamic tool exposure for that answer. The original context/output ceilings remain authoritative. The answer and diagnostic receipts retain source gaps; a model's consistent review cannot convert acquisition gaps into independent verification.

### GitHub health after concurrent commits

The health/status planner previously retained a PR head/base pair from its open-PR inventory after a revision failure, while generic recovery correctly refused to rewrite explicitly pinned reads. Health/status now has its own bounded live inventory refresh. Review requests use the newly observed pair and retain the earlier failure and pages.

The refresh is scoped to the accepted repository, connection and task epoch. It does not apply to explicit pinned analysis, mutation actions, uncertain outcomes, stale observations or untrusted receipts. Changing `verify_live` cannot turn the same uncertain review into a new replay opportunity. Independent health reads and affordable complete review cohorts retain their existing scheduling priority.

### Capacity failure attribution

Early context planning already charged protected conversation history in its rejected prompt total, but its diagnostic component breakdown omitted that same history. Because ownership attribution requires matching totals, this could suppress both the component counts and the owning model/profile hashes.

The breakdown now uses the exact protected turns that were charged, including their attachment reservation once. Positive history counts are exported alongside current input, system text and required schemas. Optional history remains unselected in an early mandatory-input rejection. Mismatched counts cannot acquire an owning capacity observation, and raw history/profile/model text is not added to the projection.

This fixes a reproduced diagnostic defect relevant to #3832. It does not prove which original input component caused that historical oversized request, make the rejected input smaller, or relax the route's capacity limit.

### Planner and reviewer diagnostics

Rejected private planner/reviewer output now receives a closed reason code: malformed JSON, non-object output, wrong fields/types/counts, blank or oversized text, candidate/evidence digest mismatch, invalid verdict, or inconsistent verdict/issues. The failure reason survives checkpoint restore without persisting rejected private model text. Invalid output still contributes zero completed checks. Accepted candidate/evidence bindings and publication checks remain unchanged.

### Composer, settings and answer length

The bold effort selector sits beside `+` and appears during foreground, focused software-keyboard editing. Opening the keyboard does not open the slider; tapping the selector does. Leaving editing closes it. Expansion/fade durations are below one second and follow the system motion scale.

The former Message settings popup is removed. Secondary response controls and profile previews live in Conversation Settings, available through the expanded header and overflow menu. The persistent top wrench is removed. The composer glass and fallback surfaces use the same darker theme-derived tint, with a themed placeholder and outline.

Automatic answer length is resolved when a **fresh** message is accepted:

| Effort label | Automatic answer style |
|---|---|
| Instant | Concise |
| Fast | Concise |
| High | Standard |
| Extra High | Detailed |
| PRO | Detailed |

An explicit answer-length preference survives effort changes; Automatic clears only that conversation's override. Explicit request instructions retain precedence. Queued messages and retries keep the accepted snapshot, including legacy null values. Voice requests do not acquire an automatic length default. Provider hard limits and tool authorization remain unchanged.

Restore-first onboarding, the streamlined voice selection cards, inline saved-choice details and absence of a rendered persistent Pro ETA were already present in the inspected base. Those existing implementations were retained. Their presence in source is not a new device-UX qualification.

## Disposition of all open issues

“Implemented” below describes source changes and scoped regression evidence. Historical incidents still require verification on a build containing the repair before claiming runtime resolution.

| Issue | Finding and implementation status | Remaining evidence or solution |
|---|---|---|
| [#3815](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3815) | Six of seven claims verified; the final claim has no matching measurement in the report. A false rejection is not established. | Bind the exact remaining claim to fresh evidence, or qualify/remove the unsupported completion claim. |
| [#3816](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3816) | Same unsupported-claim pattern. Remaining tool allowance does not prove the claim. | Restore the claim-to-receipt mapping and acquire only the missing authorized observation. |
| [#3817](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3817) | Unresolved search aggregation. Implemented limited synthesis from locally proven completed read-only siblings, with unresolved receipts and no further acquisition. | Reproduce on the current build; an unknown-effect or mutation-bearing operation must still reconcile. |
| [#3818](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3818) | Confirmed exception in evidence compaction. Concurrent capacity repair preserved and extended with sentence/support selection and truncation fixes. | Device/provider delivery qualification remains outstanding. |
| [#3819](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3819) | Schema-2 report has one unmet criterion without causal diagnostics. | Reproduce with current structured criterion and receipt identities; no specific root cause can be inferred. |
| [#3820](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3820) | Workflow pagination rejected before dispatch. Current alias/query-identity protections already exist; historical failure not reproduced. | Restore original page, prior-page identity, generation and next-link evidence; resume the exact missing page. |
| [#3821](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3821) | Unpinned PR context changed during reading. Existing bounded first-page recovery reviewed. | Requalify with the current build and retained revision diagnostics. |
| [#3822](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3822) | Bundle includes PR revision changes and downstream incomplete acceptance. | Existing unpinned recovery and new health-inventory recovery apply to their respective scopes; remaining criteria need matching observations. |
| [#3823](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3823) | Same reported unpinned revision-read pattern as #3821. | Reproduce on current source; do not attribute every revision failure to the new health fix. |
| [#3824](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3824) | Five of seven health criteria verified; checks and reviews missing after a PR revision failure. New health-review refresh fixes a reproduced gap consistent with this symptom. | Finish checks at the selected commit and reviews at the observed pair. Protection 404 remains “not found or inaccessible.” |
| [#3825](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3825) | Bundle includes unavailable canonical replay evidence. Evidence guard retained. | Restore the saved body/digest or perform a newly authorized read; do not replay an uncertain action to recreate evidence. |
| [#3826](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3826) | Three of seven criteria outstanding, without a missing-observation list. | Capture current structured acceptance reasons and pending operation identities. Root cause remains unknown. |
| [#3827](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3827) | Gateway capability preflight timed out before dispatch; no inference request accepted. | Verify the selected endpoint and capability readiness, then use the existing bounded connection retry. Local source tests cannot prove endpoint reachability. |
| [#3828](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3828) | All 32 calls consumed with required observations missing. Current independent-read/review-cohort scheduling reviewed and exercised. | Preserve partial scope and continuation; resume within an appropriate accepted budget. Original receipts are insufficient for full replay. |
| [#3829](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3829) | Same exhausted-budget pattern through another provider. | Current scheduler and new revision recovery need scenario requalification; outstanding scope cannot be silently dropped. |
| [#3830](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3830) | Local comparison processing reported APP_ERROR after HTTP 200. Payload and exception fingerprint are absent. | Capture typed processing failure and the pinned comparison fixture. Successful HTTP transport does not prove a valid comparison. |
| [#3831](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3831) | Comparison-evidence gate blocks 265 criteria after #3830. This is one missing evidence boundary, not proof of 265 independent bugs. | Restore complete evidence for the exact baseline/head, then reassess criteria. |
| [#3832](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3832) | Mandatory input exceeded capacity. Implemented protected-history/count/hash attribution correction. | Use improved component diagnostics to locate the original excess; do not raise unverified limits or silently remove required history. |
| [#3833](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3833) | Bundle of MCP tools unavailable before dispatch; exact catalogue/connection absent. | Match advertised and live contracts, configuration epoch and revocation state; reacquire only an authorized live contract. |
| [#3834](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3834) | Another pre-dispatch MCP tool-unavailable result. No resolver defect proven. | Identify the selected tool/connection before deciding whether a fallback is legitimate. |
| [#3835](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3835) | Dispatched MCP operation has unknown outcome. Current trusted effect classification remains authoritative. | Inspect original identity/readback and trusted operation effect; a query-shaped schema alone cannot establish read-only safety. |
| [#3836](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3836) | Reconciliation tracks the uncertain call in #3835. | Reconcile the original operation; avoid submitting it again as a new call. |
| [#3837](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3837) | Three unresolved operations, without sufficient individual identities in the export. | Reconcile each retained identity separately. Completion remains unqualified while any outcome is unknown. |

### Reports opened during this review

All seven additional reports identify the older `f569ff04a5fb78335add3955febe27023edd3425` build. None demonstrates behavior of the current repair, and the absence of that evidence does not establish runtime resolution.

| Issue | Current-source disposition | Remaining action |
|---|---|---|
| [#3838](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3838) | Unresolved dispatched search; no settled-source count or child cause. The new positive-sibling path is a conditional mitigation only. | Recover child receipts and verify that completed read-only sources actually exist. |
| [#3839](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3839) | Dispatched page-read timeout; retry/reconciliation/remote-acceptance fields absent. Search-sibling recovery does not establish page-read completion. | Reproduce the reader/network failure; retain uncertain transmission and do not assume replay is safe. |
| [#3840](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3840) | Another unresolved search with no child outcome proof. OPENROUTER is the chat provider, not evidence of which search engine failed. | Same conditional mitigation and retained-child investigation as #3838. |
| [#3841](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3841) | Two attempts, both dispatched, zero budget rejections, `NO_ENGINE_SUCCEEDED`. There is no proven successful sibling to synthesize. | Still pending: obtain per-engine transport/credential/service receipts. Raising budgets or clearing reconciliation cannot create sources. |
| [#3842](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3842) | DNS lookup failed before HTTP dispatch, retryable and without reconciliation. Current classification matches the observation. | Resolve the actual hostname/device DNS state and use existing bounded retry when eligible. |
| [#3843](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3843) | HTTP 401 followed by same-turn denial-cache suppression; the second request was not dispatched. Expected source-access handling. | Use an authorized accessible source or resolve its access. Preserve authentication and denial suppression. |
| [#3844](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3844) | Another two-dispatch `NO_ENGINE_SUCCEEDED` batch. The limited-answer path does not solve zero-success acquisition. | Still pending per-engine evidence, as for #3841. |

The current `ReadUrlTool`, `ReadUrlFailureReceipt` and `SearchFailureReceipt` distinguish DNS prechecks, observed HTTP access failures and uncertain transmission. Their existing tests were inspected during this refresh; no additional reader/network run is claimed.

## Verification and limits

Source-bound receipts and execution logs are retained under `docs/repairs/evidence/current-issues-2026-12-15/`. Each receipt names the compiled full owners, extracted declarations, substituted boundaries, dependency hashes and source hashes. Host results do not qualify HTTP/GitHub/provider execution, Android persistence, UI rendering or physical-device behavior unless explicitly stated.

| Executed scope | Passing tests |
|---|---:|
| Intelligence workflow, policy, recovery and publication | 147 |
| Native search acquisition/aggregation and shared regressions | 73 |
| Complete GitHub status planner/evaluator | 30 |
| Actual-planner protected-history attribution fixture | 5 |
| Answer preferences and accepted snapshots | 11 |
| Portable conversation restore, lifecycle and JSON merge | 49 |
| Source-exact composer editing state | 1 |

These are 316 test executions across seven suites, with potentially overlapping coverage. All recorded production/test source bindings were compared with the integrated tree and remained unchanged. Ktlint 1.3.1 passed for all 26 changed Kotlin files before generated inventories were updated.

Baseline counterchecks reproduced the missing GitHub refresh in three of the original 28 cases and the protected-history attribution defect in four of five cases. A later 29-case status run reproduced a second refresh after evidence expiry; the final 30-case suite includes its correction and preserved transient retry policy.

Android/Robolectric/instrumentation tests were updated where behavior changed, but are not represented as executed host tests. The protected-history fixture does not run the report exporter or persistence layer. The complete dispatcher gates received independent source review; this is not a full Android integration run.

The local Android memory preflight returned `UNKNOWN` because cgroup headroom could not be established. Compilation was not started and the required memory guard was not bypassed. Android SDK variables were absent. Full APK, lint, UI and device qualification must use the canonical CI/device environment. Required verification on the final current PR head remains the merge gate; passing these scoped suites cannot substitute for it.

The task checkpoint and validation summary distinguish the implementation scope, preserved concurrent revisions, successful checks, unexecuted checks and unresolved historical evidence.

## Detailed reference contracts

The runtime feature map has a 512 KiB bound. Its compact navigation entries link here for the complete reviewed contracts below; their detail is preserved while the runtime map remains within its existing limit.

### chat-profiles

- Blocked and missing-evidence stages settle as distinct non-success outcomes; approval waits retain pending work and its protected reserve without granting retries.
- Writer election stays inside the accepted roster and captured source authority. Known billing, quota and transport failures do not justify repeating unknown remote effects.
- Majority synthesis is explicit, tools-off and scope-bounded; exact deferred attempts are revalidated transactionally and disclosed with the answer.
- Larger-context selection compares complete local envelopes before dispatch. Cost breaks only fresh observed delivery ties with current configured model prices; explicit primary and unknown evidence remain protected.
- Fresh launcher chats use Single and the exact last profile; unavailable profiles stay explicit. Keep the composer and freeze selection during admission. Only durable first-turn acceptance starts the exit animation.
- Composer effort appears only during active software-keyboard editing; its dropdown alone opens the slider. Conversation Settings remains available through expanded header and overflow.
- Automatic answer detail follows effort only at fresh acceptance. Explicit preferences and prompt constraints win; queued/retried turns retain their accepted snapshot, including legacy null and voice defaults.

### web-academic-research

- Research reuse requires the same conversation, source versions, passages and exact quotes. Findings cannot replace conversation recommendation IDs or authorize repository edits.
- Combined refusal stops optional reads but retains summaries. Paused narrowing binds the reviewed attempt/plan; newer schemas preserve bytes and forbid legacy fallback. Recheck live-source freshness.
- Unknown conversation ownership stays unknown; history retains owner/digest checks. Effort binds once to the original ledger: restart cannot refill optional work or reduce required targets, reserves or hard limits.
- Intent grants no authority. Diagnostics keep their current subject; discovery, explanation, reuse and page reads cannot certify an explicit crawler probe.
- Moderate defaults and bounded routine work preserve saved choices and lower limits. Strict rejects unsupported providers; remote schemas cannot forge native enforcement. Cache identity binds filter policy/capabilities.
- Normalized sources retain capture, publication, origin and partial metadata. Raw, retained and projected byte scopes differ; final result admission stays authoritative.
- Optional deadlines preserve completed sources; parent cancellation propagates. Gateway guards stay fresh, failures are shared, fallback explicit and unknown costs reserved.
- Review issues cannot pass; missing metrics stay unknown. Probe execution, text support, page reads, independent verification and retry scopes remain distinct.
- Helper budgets exclude source API/final-writer costs and grant no cloud access. Routine two-worker/two-page targets remain separate from source counts and Deep/Pro ceilings.
- Compaction stays within the accepted character allowance, retains whole URLs and sentence support, and emits typed capacity failure when no complete source fits; preview and fetched-page truncation remain distinct.
- Only native request-local READ_ONLY proof with live unchanged authority permits settled sibling evidence after an unresolved read. Keep its receipt unresolved, omit unsettled sources, forbid cache reuse and all further acquisition, and deliver explicit source gaps.

### github-request-capacity

- Planning/replay/continuation/final serialization share one effective ceiling/provenance; smaller routes require replanning.
- Only fresh exact model metadata establishes capabilities, never adaptive targets, stale caches or alias guesses.
- Supported AUTO delivery reasoning is a preference, not a numerical token reserve; preserve explicit fixed settings.
- Capture optional memory before source preparation; render within one quarter of residual allowance, returning unused space to pinned source.
- Final wire reserves useful output. One annotation-only schema compaction may remove prose; preserve validation/protocols/user content/authority.
- Required round schemas get the same single prose-only compaction before rejection; retain validation, output/safety reserves and authorized action.
- Fit serialized replay envelopes with mandatory context. Optional history may leave; pending calls, owed bodies and priority evidence stay exact. Acknowledge final bytes.
- Compaction preserves wire/contract invocation identity. Measure replay overhead before admission; preserve private-source controls.
- Serving token counts qualify complete requests only at verified private runtimes; changed template/model/permission/wire invalidates them.
- Keep complete contract audit chains in events/journals, outside model results; retain execution identity/outcome/byte limits.
- Reserve next bounded tool result through wire admission, counting existing replay once. No-tool synthesis/private page reads release only future headroom.
- Calibration is an expiring estimate bound to model/route/template/serializer/request shape. Train on independent complete usage; serving tokenizer wins, ceilings remain.
- Planning failure attribution includes protected history alongside current input and required schemas; reported component totals must match the rejected prompt before attaching owning capacity evidence.

### github-receipt-completion

- Bounded native lookups need publication proof/authority, even without replay.
- Pin CI to accepted repo/head, never historical failures.
- Reuse complete attempt-pinned job/log coverage; refreshes, new attempts and unread bytes stay new.
- Interrupted task/epoch findings stay partial; no completion/replay grant.
- One failure delivery/collection with valid authority/settled writes; explicit resume renews that boundary.
- Keep invocation proof immutable before narrowing repo/head.
- Assess authoritative progress once before compaction/instructions; bound state.
- All-tool checks interleave exact schemas, versioned traversal and authorized reads; discovery renews no freshness, grants or budgets.
- Protected review/transport: one lazy authorized catalog, exact actions, saved-page priority and dispatch guards; no speculative discovery.
- Prefer accepted reads/affordable complete reviews within status budget; unknown/blocked stay unqualified. Retain failures/continuation.
- Status needs unfiltered explicit open-PR queries in canonical order.
- Version optional explanations; preserve exact outcomes/IDs without verdict authority.
- Memory waits retain passing receipts without retry/replay/completion grants.
- Health review may refresh a changed PR inventory once within its accepted scope; explicit pinned analysis and uncertain/mutation outcomes never acquire a replay grant. New review reads use the freshly observed head/base pair.

### adaptive-intelligence-controls

- Active controls require the accepted single-profile STANDARD owner, supported route, live authority and revision CAS.
- Review uses original limits and one no-tools request; unread pages and uncertain writes prevent completion.
- Research effort preserves required reads, verification and original limits.
- Ordinary planning/checks retain accepted controls, shared budgets and final validation; answer detail is separate.
- Optional review preserves requested scope and supported output contracts without creating proof. Missing-evidence fallback remains available; escaped evidence and gap prefixes share a bounded packet.
- Structured local checks require explicit unique question-to-field mapping and fully consumed bounded premises. Retain exact source hashes, unsupported coverage and original values; external facts remain unverified.
- Local corrections retain application lineage and protected redacted evidence. Cancellation, provider-limited finishes, conflicting output types and rejected publication cannot become completed corrected answers.
- Rejected advisory JSON retains a closed failure reason across resume, never private rejected text or a completed-check count; exact candidate and evidence bindings remain required.
