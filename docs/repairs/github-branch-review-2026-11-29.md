# PR 2651: completion of the previously partial source review

## Conclusion and revision boundaries

The supplied report establishes an incomplete review of
`9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def`. It does not establish that the
requested features were absent. Reading the previously omitted implementation
tails confirms that the branch already contained substantive conformance,
repository graph, fixture, native campaign and Windows packaging behavior.
The accompanying GitHub patch repairs and extends those implementations.

The report's `0 of 1` count describes one unverified analysis acceptance
criterion. It is not a count of implemented features, capability passes or unit
tests. Successful tool-call counts do not establish complete source coverage,
physical HTTP request counts or passing runtime acceptance. The causes of its
failed commit/read operations cannot be recovered without their error records.
The historically omitted `evidenceOmitted` record remains unavailable.

This review pins its source conclusions to `9b6a92b4`, matching the supplied
report. During publication preparation, the same PR advanced to
`35d7dc5d24267f711437a7f69d6d4256b9d5c221`, adding Portuguese speech support.
That concurrent commit was preserved by fast-forwarding before reapplying this
GitHub work. Shared generated inventories and navigation were reconciled from
both changes. Neither old CI results nor this source inspection qualify the
new combined Android build.

The later `33f9267f60f67571aabf2954efc99cc4317378a5` issue sweep was also
preserved. Its graph comparison-base guard and this patch's query/budget schema
are combined, with focused execution checks for the merged behavior. The pinned
`9b6a92b4` findings and historical check snapshot below retain their original scope.

The implementation details and scoped test evidence are in
[the GitHub follow-up report](github-conformance-transport-2026-11-28.md) and
[its verification record](evidence/github-conformance-transport-2026-11-28/verification.json).
The check/rules snapshot and all 54 predecessor unit-test failure names are
retained in [the branch observation](evidence/github-conformance-transport-2026-11-28/branch-review-observation.json).

## Previously unread source is now inspected

| File at the supplied revision | Supplied coverage | Inspection in this review |
| --- | --- | --- |
| `gateway/benchmarks/campaign.py` | Lines 1–450 of 1,070 | Complete file, including capture admission, grading, recovery and report generation |
| `PhoneRepositoryGraph.kt` | Lines 1–200 of 608 | Complete file, including graph construction, matching, paging and bounded traversal |
| `GitHubSelfTestGraph.kt` | Lines 1–235 of 368 | Complete file, including generation-bound background preparation and continuation reconciliation |
| `GitHubSelfTestFixtures.kt` | Lines 1–150 of 281 | Complete file, including fixture isolation, approval, ownership and cleanup handling |

The previously complete pagination, compact-context, continuation-budget,
Windows build/smoke and benchmark guidance files were also checked against the
same revision. The [source identity record](evidence/github-conformance-transport-2026-11-28/branch-source-inspection.json) contains exact paths, Git blob IDs,
SHA-256 values and line counts. This source inspection does not modify the old
external acceptance ledger or retroactively turn its partial tool results into
complete receipts.

## GitHub functionality already present at `9b6a92b4`

### Conformance and dependency planning

New integration tasks already defaulted to read-only qualification, with
disjoint owned-fixture and protected modes. Catalog, requested, executed,
passing and excluded capability counts were separate. Saved tasks retained
their accepted mode and exhaustive scope; changing the default does not
retroactively rescore an old task as a different request.

The planner already derived PR, run/job, issue and release/tag inputs from
observations. Bounded conformance already checked page one plus an advancing
hop, ordinarily using ten items per page, with new records or verified terminal
emptiness. Graph batches, resolved prerequisites, source-delivery progress and
pending pagination state already contributed to forward progress. Changed
timestamps and cursor strings alone were not sufficient.

The patch addresses remaining provenance and ordering defects: dependent inputs
and suppression of previously completed actions are scoped to the selected
task/repository; a pagination attempt must follow its issuing recipe; repeated
issuers cannot count the same child attempt multiple times.

Relevant pinned source:
[SelfTestGraph](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestGraph.kt),
[SelfTestFixtures](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestFixtures.kt),
[pagination conformance](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPaginationConformance.kt).

### Pagination, health and fixture boundaries

REST continuation validation already checked origin, endpoint, query and next
page. Numerical repository aliases required authenticated repository identity.
Health pagination already rejected stalled cursors and changing head/base/count
observations, then rechecked the first page. Bounded capability sampling and
complete merge-health inventory have different contracts: a successful sample
does not prove complete checks or known required-check policy.

The unread fixture tail contained real task/repository/branch ownership,
approval, isolation, leases, cleanup allowance and remote-absence verification.
Supported disposable branch/content/PR/issue lifecycles existed in source, but
the supplied report did not execute them. Other automatic lifecycles remain
deliberately unsupported, including general release/tag cleanup, comment/review
cleanup, merging and unrelated workflow mutations. A source review cannot
claim that all 62 write/approval-gated capabilities completed E2E.

Relevant pinned source:
[REST pagination](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRestPagination.kt),
[health pagination](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubHealthPagination.kt).

### Existing graph engine and the specific gaps repaired

The parent graph validated immutable revision/tree/blob identities and tracked
inventory, collection, processing and coverage completeness separately. It
constructed file/directory topology, declarations, import candidates and call
candidates. Qualified/path matching, typo matching, fixed term expansion,
revision-bound node cursors, byte-bounded pages, reverse impact and bounded path
search all existed. Import/call results explicitly remained non-compiler
candidates with ambiguity and fan-out bounds.

The parent nevertheless allowed unindexed dot paths to crowd out useful query
results. Its node-only continuation could count cross-page edges without a
separate recoverable edge stream. The patch adds indexed/nonhidden query
defaults, relevance/degree ordering, field projection and independent node/edge
offsets. It improves JVM package/import/alias/receiver resolution while retaining
explicit unresolved and ambiguous states.

Immutable shard reuse across commits also already existed: the key included
parser version, language and blob SHA rather than commit SHA. This patch adds
task/PR priorities, immediate cached-only parsing, a separate connected-network
phase, durable priority-generation fencing, reuse counters and focused raw-source
rehydration. The new JVM metadata requires a parser-version change; old-version
shards need rebuilding, potentially from retained raw blobs. Subsequent commits
reuse unchanged same-version shards.

Relevant pinned source:
[complete parent graph](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraph.kt),
[parent repository session](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositorySession.kt).

### Two similarly named helpers are narrower than the reported symptoms

`GitHubCompactTaskContext.kt` is unchanged by this patch. It supplies one
previously admitted cached source window, at most six lines and 384 excerpt
bytes, with an 896-byte serialized ceiling and an exact next read where
available. It is a narrow fallback. The main preparation changes are in the
separate `task_context_bundle` route; the fallback's deliberate size cannot by
itself explain replay truncation of an ordinary `github_read` range.

`GitHubContinuationBudget.kt` concerns provider context/replay allowance. The
speculative tool-call reserve problem was in checklist/session proof
allocation. The new `GitHubProofObligations` derives that reserve from actual
staged/uncertain work, owned fixtures and current pending verification, releasing
it when those obligations resolve.

Relevant pinned source:
[compact fallback](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompactTaskContext.kt),
[continuation budget](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubContinuationBudget.kt).

## Windows and benchmark implementation

The unread campaign tail is substantive. It admits native product captures,
verifies captured bytes and observer attestations, quarantines rejected inputs,
preserves unknown cost, grades one original durable trial per delivered answer,
and reads back uncertain completion instead of blindly replaying grading. Its
signed plan, audit chain and atomic storage support resuming campaigns.
JSON/Markdown/HTML/CSV reports include coverage, cost/timing and conservative
matched comparisons. Private answer/provenance contents are excluded from those
exports.

The WPF UI exposes campaign setup, budgets, signing-key selection, freeze/resume,
capture import, grade/recovery and export. The build creates actual Windows x64
PyInstaller/.NET/Inno Setup/ZIP artifacts with checksums and source provenance.
Phone provisioning also has implementation and tests for pinned source/image
manifests, bounded proposal paths and typed run artifacts.

These are not completed product-quality measurements. The campaign controller
does not launch native product generations; fresh product capture is a manual
step. Synthetic demonstrations cannot be graded as live measurements. Several
intelligence/comparison metrics intentionally remain null. Windows smoke uses an
offline backend and synthetic fixtures to exercise installed behavior; it does
not measure model quality. Phone tests use temporary Git history and mocked
sandbox behavior, not an actual handset/Actions/container run.

**Successful upgrade remains unqualified for Gateway 18.1.6.** At `9b6a92b4`,
the Windows workflow invokes installer smoke without `--upgrade-archive`, while
`build_v17_transition.py` returns unless the version is `18.0.0`. The normal
workflow therefore does not exercise a successful upgrade into `18.1.6`.
Install, repair, rollback and offline UI checks cover separate behavior. This is
a qualification gap, not evidence that upgrading fails. Closing it requires a
retained Windows run that upgrades an installed predecessor to the exact
reviewed package and verifies startup, settings/data preservation and shutdown.

Relevant pinned sources:
[campaign implementation](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/benchmarks/campaign.py),
[native UI](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/desktop/native/MainWindow.NativeProducts.cs),
[Windows build](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/desktop/build_windows.py),
[Windows smoke](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/desktop/smoke_windows.py),
[installer workflow](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/.github/workflows/gateway-windows-installer.yml),
[version-specific transition](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/desktop/build_v17_transition.py),
[phone provisioning](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/blob/9b6a92b4fc5b7767089ccfa5c77ff95fe6c40def/gateway/benchmarks/phone_provision.py).

## Later CI and required-check observations

The supplied partial list with zero observed failures was not an all-checks
pass. At **2026-11-29 05:10:05 UTC**, the API returned all 46 then-listed check
runs for `9b6a92b4`: **31 successful, 3 skipped, 4 failed, 7 cancelled and
1 in progress**. The branch had meanwhile advanced to `35d7dc5`; these are
predecessor results, not results for this patch.

| Failed job at `9b6a92b4` | Observed boundary |
| --- | --- |
| [Build draft review APK](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/46224013615/job/141227177586) | Application compilation and APK assembly passed. Packaged method-size verification failed: `VoiceChatSessionScreen` contained 17,509 DEX code units, 1,126 above the warning boundary. |
| [GenieX preview](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/46224013815/job/141224862505) | Production and unit-test compilation passed. Execution reported 16,936 tests, 54 failures and 6 skipped. Later APK/package stages were skipped. |
| [API 36 emulator](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/46224013686/job/141230087894) | The logs include a GitHub owned-deletion fixture contract failure and two voice-conversation UI assertion failures. |
| [API 34 emulator](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/46224013686/job/141230087593) | The logs include the same GitHub fixture contract failure and three voice-conversation UI assertion failures. |

The GitHub instrumented fixture returned `{"total_count":0}` for workflow runs,
omitting the required `workflow_runs` array. This patch corrects the fixture to
return `{"total_count":0,"workflow_runs":[]}` while preserving production
contract validation. A host control verifies that the historical fixture fails
and the corrected fixture passes that same contract; the Android deletion
lifecycle itself still needs a fresh emulator run.

Some predecessor unit tests also retained exhaustive-preset and speculative
reserve expectations that conflict with the requested bounded/conditional
behavior. Their narrow reconciliation and schema-size regression results are
recorded separately in the implementation verification. Neither targeted repair
nor passing component tests establishes that all 54 old failures are resolved.

Legacy branch protection still returned `403 Resource not accessible by
integration`. However, the active
[Verified main changes ruleset](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/rules/27005122)
was readable: it applies to `main`, requires `Required verification` and
`Analyze (java-kotlin)`, enables strict required status checks and provides no
bypass for this user. Thus some required-check policy is now known, while the
unreadable legacy protection endpoint prevents claiming complete policy
visibility. A draft PR, old success or partial check list is not merge approval.

## Remaining qualification and useful next work

1. Obtain current-commit hosted Android and required-check results after this
   patch. Diagnose surviving unit/emulator failures by their exact new revision;
   do not transfer old outcomes or assume the concurrent voice work fixes them.
2. Measure the priority/offline queue on a device using the complete selected
   repository, including process restart and battery/network constraints. The
   targeted 11-blob offline drain and three-of-four delta-reuse fixtures do not
   establish 5,455-file completion or an 80% unresolved-reference reduction.
3. Run a live read-only capability suite and separately approved disposable
   fixture E2E suite. Historical counts and source inspection do not establish
   129/129 passing or grant unsupported fixture lifecycles.
4. Measure cached/cold task-context latency and actual native embedding quality.
   The preparation target excludes repository/tree admission. Exact snippet
   token counts remain unavailable without a suitable selected text tokenizer.
5. Add the exact-version successful Windows upgrade qualification described
   above, then collect real phone/native-product campaign evidence before
   reporting comparative product scores.

The implementation can be reviewed from source and its focused receipts. The
unmeasured outcomes above remain explicit acceptance work rather than inferred
completion.
