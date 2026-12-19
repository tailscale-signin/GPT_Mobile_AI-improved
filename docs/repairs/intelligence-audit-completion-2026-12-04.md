# Diagnostic intelligence audit implementation

## Accepted work and revision boundaries

The user authorized implementation of every recommendation from the diagnostic
audit, integration into PR 2651, draft verification, merge after successful checks,
and publication of the signed release after main passes. The task checkpoint is
`intelligence-audit-completion-2026-12-04-task.json`.

The implementation started from `c14507b4d44b5db5c7531a7ffe246ce0459df824` and
preserves the concurrent Gateway cgroup admission correction through
`de919fc2dea21dd3db9f2a49b78edb560d904d66` and benchmark scheduler/recovery work in
`bb275dc46789db63b4c61fe3337aa5a128704f9f`, the measured compiler handoff in
`9b4027eea533d24266678b72e25eda546da5a6b9`, and its Gateway mirror/manifest
updates through `5715d099fed9da482fc5557f203b43c91bf537c8`. Subsequent integration
preserves `94cf1da65e46d116276eb7d3384294c56306b54b` (owned transport recovery and
cached-source heap admission) and `3d9c50172aa99f7a0824c1318623a6d8644397f0`
(adaptive evidence waves, retained evidence queries and review recovery). The
concurrent Android regression repair in `ec5f0081f4adb5a054d3f9df0bffd4baaa76abc3`
is merged with compatible assertions from both workers; its compact feature-map
references and unchanged runtime size bound are retained.
The reported diagnostic capture is
identified by `e885e366-7f60-4b60-ac09-44dfaaf1d620`; private diagnostic contents
are not repository fixtures. Regression fixtures use synthetic repositories,
receipts, source text and clocks.

## Implemented behavior

| Audit requirement | Implementation and acceptance evidence |
| --- | --- |
| Continue a successful partial PR review | `GitHubReviewComparison` and `GitHubEffectiveRecovery` retain an actionable pending inventory. `GitHubReviewContinuationTest` restores a legacy inventory after page 16 and continues the exact revision pair. |
| Restore an evicted tool schema | `AgentProviderSession.requiredToolAction` lets the protected planner identify its required action before `AgentRunner` fits schemas. The runner admits that exact authorized action. Local re-admission is bounded by the schema window and action, while dispatch retains ordinary authority, call and context admission. |
| Analyze relevant incidents before exhaustive PR coverage | Review planning requests source needed to explain the captured failure and binds it to the running build and candidate PR. A scoped analysis labels incomplete whole-PR coverage explicitly; it cannot become an exhaustive review verdict. |
| Reserve a complete tool cycle and final response | The concurrent full-cycle `ReplayAllowance` and `GitHubContinuationBudget` changes remain in force. Exact pending calls and authenticated saved-page bodies stay protected. Optional replay can compact; irreducible context failures remain typed and cannot create a fresh task allowance. |
| Coordinate export and background indexing | Diagnostic export reserves priority on the existing shared heap-work admission. Background warmup and optional hydration yield at bounded checkpoints. Heap hysteresis pauses optional preparation without losing the plan or charging a source failure. |
| Resume transient GitHub read failures | `GitHubTransportWait` stores an exact safe read, immutable source-receipt identity, original task deadline and bounded wake attempt. `ProviderWaitStore` uses its existing persisted owner, claim and Android wake mechanism in a distinct transport mode. A restart revalidates grants, profile, task, descriptor and complete tool journal before the deterministic read is emitted. |
| Preserve unsafe or unknown outcomes | Transport waits reject pending approvals, unresolved writes, branch selection, forged cursors and unqualified graph replay. The journal resolver rejects modified results and changed source/profile scope. A consumed wake can prove exactly one settled, matching safe-read append by reproducing the immutable original journal digest after removing that read. A network wake cannot replay an old provider-generation wait or renew the accepted task deadline, tool-round allowance, reserved synthesis request or output-continuation allowance. Its loop owner remains the original run even when fresh diagnostic emission is suppressed. |
| Prioritize incident-relevant indexing | Existing current-tree source priorities are extended with failure paths and bounded dependency context. Partial maps continue to disclose missing files and unavailable compiler resolution. |
| Reduce acquisition overhead | New PR inventories use bounded 100-file pages; existing 50-file checkpoints retain their original page identity. Progressing local saved-page chains use larger issued pages when measured replay and output capacity allow them. Cursor sizes are never invented and provider delivery still requires its exact evidence proof. |
| Acquire executed CI evidence | CI recovery distinguishes workflow definitions from observed runs and jobs. A typed proven read failure may advance to another already observed eligible run or page. Missing jobs stay an unmet prerequisite; read-only work does not create a fixture or dispatch a workflow. |
| Report real progress and provenance | Transport waits show GitHub connection recovery with their exact persisted schedule, independently of provider quota. Actual model generation rechecks the same provider admission gate, while deterministic saved GitHub reads do not acquire model quota. Existing response-authorship and repair-verification records retain the separation between analysis, implementation, exact-revision tests, publication and installed-runtime verification. |
| Avoid unusable source requests | `ToolExecutionBudget` rejects search/page-reader dispatch when fewer than 256 result bytes remain. The refusal records the independent result-byte limit and does not spend another logical call in preflight. Other tool capabilities retain their own admission rules. |
| Preserve voice and QNN evidence boundaries | Existing typed focus-denial handling retains the answer for replay and does not infer microphone/caption success from playback failure. Preparation hashes remain separate from physical QNN execution qualification. No physical-device performance or audio-quality result is inferred from host tests. |
| Preserve benchmark concurrency repairs | Per-round remote inference admission, nested-owner accounting, preparation deadlines and independent measurement identity remain in the integrated branch. Current integrated scheduler tests are rerun after concurrent commits are incorporated. |

## Verification and publication

Integration review of the concurrent evidence features found and repaired two
sequencing defects. A wholly failed automatic source wave now acquires its
remaining independent source reads before checking model quota for synthesis;
when those reads are exhausted, the original typed transport wait remains in
charge. Successful or partly successful source waves still reach synthesis,
including after restored exchanges, and a successful observation from an older
wave cannot qualify a newer failed wave. The source, authority, deadline and
call allowances remain unchanged.

Gateway check reuse now selects current passing checks before applying its
24-query limit. Imported unverified candidates no longer displace a valid
executed check in the shared map. The regression retains 23 failed executions,
an imported candidate and the final passing execution, rolls its proof out of
the live context, then reuses the encrypted receipt without spending a new
execution or promoting the query to completion authority.

Historical full-suite failures are reconciled against current contracts, rather
than copied into current qualification. Recovery UI fixtures use the real
scrollable host, typed capacity guidance and visible controls. Output timeline
fixtures verify each invocation's separate text attribution. Review baseline
and progress expectations retain their exact source and evidence semantics.
The full Android suite remains required to qualify these integrated fixtures.
The native result-size regression also reproduced a production defect: retained
tool-contract audit hashes were consuming the model-visible result reservation.
Only that audit chain is now omitted from the model projection. The original
result, trace and checkpoint retain it; source/body/scope/cursor hashes, replay
restrictions, execution ownership and unknown-outcome reconciliation controls
remain in the compact result. Focused real contract/envelope tests passed all
ten merged cases without widening the existing result or context allowances.

The task checkpoint records focused test results and the current release gate.
Host checks validate source maps, agent metadata, diagnostic inventories, package
bindings, dependency policy, secrets, scripts, regular expressions and resources.
The Android compiler still requires 8960 MiB of RAM/cgroup headroom. The native
KAPT-to-production handoff can reobserve measured memory for at most 30 seconds;
unknown capacity fails immediately, insufficient capacity at the deadline still
refuses compilation, and no compilation retry or extra heap is granted.
Full Android, Room, Compose, minified JNI and release checks run on the exact
published PR head in hosted CI.

The draft must become mergeable only after its current required checks succeed.
Publication uses the repository's signed release workflow triggered by the
reviewed version/release scope on main. A successful workflow is followed by
verification of the public release, tag, expected APK/AAB assets, provenance and
checksums. Neither source changes nor focused tests alone establish publication
or physical-device qualification.

Shared general architecture references are retained once in the compact feature map,
with the dedicated transport-recovery route added inside the existing 512 KiB
runtime bound. The full host gate completed 1,213 script tests with seven expected
skips after the final provider-admission and native-page integration. The canonical Gateway gate
completed 2,474 Python test cases with 44 environment-dependent skips and all seven
browser checks. After the concurrent adaptive evidence integration, its full gate
passed 2,487 Python cases with the same 44 environment-dependent skips and all
seven browser checks. The subsequent check-reuse repair passed 30 focused
Gateway regressions; current-head hosted validation remains required.

The final merged host gate again passed all 1,213 script cases with seven expected
skips after the concurrent Android fixes and both evidence-ordering repairs were
integrated and source inventories regenerated. Exact-head hosted CI and signed
publication remain the outstanding release gates.

The concurrent early-validation change in
`9185e8ba162ab96161c584a69bca55afca05e5f3` is also preserved. Its 14 added
Android test selectors retain the complete suite, coverage enforcement and all
existing time bounds. The canonical host gate passed again after that merge.

## Related intelligence scalability implementation

This candidate also includes the ten requested performance and stability additions: incremental journals, isolated scheduling, weighted memory reservations, lazy graph queries, incremental replay preparation, compiled contracts, persistent warm catalogs, durable retry allowance, shared event observation, and streaming archives with verified cold history. The [scalability implementation record](intelligence-scalability-2026-12-04.md) documents their integration, regression scope, source identities and publication gates. The recovery and preparation changes above retain their original task, authority, source and deadline constraints when combined with that work.

## Combined scalability and performance qualification

The integration preserves the scalability source and manifest through
`e1035bbd44d6d478704c9b35f7158ece75a83589`, its evidence-formatting corrections
through `5cee7f057f8f1069f1db74588d39131a6b257d92`, and the conversation,
performance and benchmark implementation in
`e21b9c0d5b172c85e7ff47467379e73b6c22f631`. The latter adds encrypted history
search, bounded transcript projections, native preparation ownership, bounded
shared results, independent startup preparation, persisted ranking, exact-source
Baseline/Startup Profile delivery, provisional Quick retests and measured
workload recommendations. Its implementation record retains the separate
physical-device and live-provider qualification requirements.

The merged Gateway suite passed 2,534 Python cases with 44 environment-dependent
skips and all seven browser checks. The integrated journal/retry/contract host
harness passed 222 cases with 155 checked source identities. Fourteen merged
review-wave/acquisition tests preserve both independent failed-wave progress and
strict transport-source ancestry. These scoped host results do not replace the
complete Android and exact-revision hosted gates.

A reproduced MCP race allowed a stale contract to dispatch after authenticated
catalog invalidation during an approval/admission callback. Dispatch now retains
the original catalog epoch, configuration, tool and validated declaration, and
rechecks that identity on both sides of the callback. A continuation also retains
its original operation; rejection after a physical request remains an uncertain
outcome for writes. Elapsed handshake freshness alone cannot invalidate an
already-admitted exact contract, while observed invalidation or disconnection
still refuses it. All 14 focused manager/transport tests passed with the actual
MCP SDK and Ktor mock transport.

The historical credential finding was the synthetic retrieval fixture's fixed
`token_estimate_method` label. The sole new scanner exception matches that exact
path and whole field/value line. Its test verifies the literal production
`token_receipt` declaration and the fixture's zero network/model calls. Changed
paths, values, fields, surrounding text and adjacent credentials remain scanned.
The pinned scanner passed all 298 controls and all three history-integrity
scenarios, then scanned 7,711 reachable commits with no findings. No rule, history
range, missing-object check or redaction requirement was weakened.

The conversation extraction removed `followAcceptedTurn` while three accepted-turn
call sites still referenced it. The concurrent repair in
`ac024e657050c23dc55b74b5637a2c788d19505c` is preserved: all three accepted-turn
call sites now use `returnToLatest()` through the extracted controller. The
intermediate local wrapper is removed because it is no longer called. Full Android compilation still owns
ViewModel/Hilt qualification. Release-scope reconciliation also retains the newer
aggregate-byte cache behavior and its current limitations, without resurrecting
the superseded entry-count-only limitation from the predecessor.

The combined canonical host gate passed all 1,224 cases with seven expected
skips at local integration commit `2b543af788125e693d99ea1400179f838099a405`.
The new ranking/graph harness passed 16 source-bound cases, and the merged
benchmark harness passed 58 with all 88 source identities checked. These results
retain the separate Android/Room, native/device and live-provider gates.

A deterministic cache regression found that an expired completed read could serve
a new caller while its first subscriber was delayed before delivery. Lookup now
rejects that expired entry for new subscribers using the same observed timestamp;
the original subscriber retains its result and is not cancelled. The pre-change
broker passed the reproduction, the concurrent cache implementation failed it,
and the repaired broker passed all 16 committed cases plus the independent
probe. The combined full credential-history rerun also passed: 7,720 commits,
298 scanner controls, all three integrity scenarios and no findings.

## Wiring follow-up and complete startup validation

The integration preserves the expanded-transcript repair in `562b8c97` and the
subsequent wiring/lifecycle audit through `d80fb1e3`. Independent review checked
the extracted chat preparation and deferred-result code against its prior
statements, retaining order, authority checks, replay and publication behavior.
The 25 CI selector-policy tests pass with the full suite, timeouts and separate
early-result files retained. Focused actual-source MCP dispatch (14) and output/
availability (12) suites, real Robolectric benchmark ownership (10), transcript
ownership (7) and Gateway consumers (8) pass within their recorded host boundaries.

The expanded Gateway package check initially missed imports inside mandatory
startup installers. An omission reproduction failed for `desktop/phone_policies.py`
and `v14/retained_work_control.py`. Both are now required. The test derives
imports from the actual composition root and all 18 directly invoked installers,
checks omissions of all 124 mandatory startup modules, and validates the complete
609-file package. Optional route handlers and lazy platform integrations keep
their feature-specific checks.

The cancelled historical `3d9c5017` unit run recorded an obsolete 48-byte success
expectation for capability-selected source readers. The production 256-byte
minimum is retained. Its updated fixture covers refusal at zero, 48 and 255 bytes
without authorization, dispatch or budget spend, plus admitted 256-byte source
projection, retained full content, exhaustion and no second dispatch. Eleven
actual envelope/projection/identity checks pass; complete budget execution remains
an Android CI gate. Historical partial test output is not current qualification.


## Demand-based catalog admission and concurrent recovery repairs

The same historical partial run exposed speculative catalog enumeration before
ordinary GitHub provider rounds. The required-action hook now accepts a lazy
supplier, and the runner shares one authorized snapshot only when needed.
Protected review and transport continuations still re-admit the exact action
before model schema fitting. Independent CI and capability preflight retain their
original discovery predicate. The existing policy-change and unknown-write
assertions stay intact. A bounded exact-method reproduction fails five of nine
cases before the correction and passes all nine afterward; the complete provider
interface and actual generation wrapper pass three cases. Full Runner and
VerifiedSession integration remains an Android CI requirement.

The integration preserves concurrent recovery repairs through `6b7bb757`,
including retained original-read retry debt, nested-child scheduler capacity,
canonical research-index reconstruction, durable benchmark setup revocation and
current voice recommendation visibility. The deterministic cold-history test
from `7947bd71` corrupts and restores every retained ciphertext. Review found no
gate weakening in the additional early selectors. Both exact public estimator
label provenance controls coexist, and all 308 actual scanner controls pass on
the combined source. Current commit history, full Android and publication gates
remain required.


The combined source through `6b7bb757` passes the canonical host gate (1,228
cases, seven expected skips), all nine exact admission-method regressions and
three actual provider-wrapper tests with 11 consumed-source identities checked.
The complete locked-environment Gateway run passes 2,542 Python cases across
182 suites (44 expected environment skips), plus seven browser bridge checks.
The incoming retry/scheduler/checkpoint slice also passes 34 cases with 128
verified consumed-source records. These receipts retain their source scope;
subsequent commits and full Android/release qualification require current checks.


## Scoped search, authenticated history and execution ownership

Concurrent integration through `b4df501b` is preserved. Focused current-source
checks pass for authenticated cold history and complete startup packaging (23
cases, including all 124 startup omission subcases), scoped search and favorite
pagination (21 cases with real SQLite/FTS), and benchmark execution/service
ownership (15 cases with real Robolectric API34). These checks keep their explicit
platform/storage ports; they do not claim complete Android or device execution.

The overlapping policy fixtures keep the new refusal to enumerate inventory
after authority invalidation, while retaining the original zero-speculative-
discovery expectations made possible by the production lazy-catalog correction.
The restored-review fixture now carries its original runner checkpoint and
completed exchanges alongside the evidence book. Source-reader fixtures combine
exact 256-byte projection and retained full content with unchanged physical-call
accounting and rejection below the minimum. Existing early selectors, complete
suite execution, coverage, memory, DEX and publication gates remain intact.


The final combined source through `b4df501b` passes the canonical host gate:
1,229 cases with seven expected skips. All 318 pinned scanner controls and the
three intact/missing/restored-history integrity scenarios pass. The journal and
checkpoint suites pass 21 cases with 129 consumed-source identities verified.
All 11 catalog-admission source records still match the earlier passing 9+3
checks. Kotlin formatting, exact release-scope paths and generated identities
pass. Full Android, current-head Gateway/Windows workflows, main qualification
and actual public release assets remain completion requirements.


The final reconciliation also preserves `8c7f4260`: an interrupted logical call
keeps its historical charge when a later attempt is refused locally, while a
fresh pre-dispatch refusal remains free. Twelve complete journal cases pass with
128 consumed-source identities verified; full Runner assertions remain hosted.
The merged registry/storage/discovery check passes 30 cases using real SQLite
transactions with its recorded platform ports, and all 14 consumed-source
records match the final source. The canonical 1,229-case host gate passes again
with seven expected skips. The exact same scanner controls, Gateway payloads and
catalog-admission methods retain their recorded results; new commit history and
all Android/main/publication workflows still require current-head qualification.
