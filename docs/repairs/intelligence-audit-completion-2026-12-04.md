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
updates through `5715d099fed9da482fc5557f203b43c91bf537c8`. The reported diagnostic capture is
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
browser checks; the task checkpoint records the final integrated qualification.

## Related intelligence scalability implementation

This candidate also includes the ten requested performance and stability additions: incremental journals, isolated scheduling, weighted memory reservations, lazy graph queries, incremental replay preparation, compiled contracts, persistent warm catalogs, durable retry allowance, shared event observation, and streaming archives with verified cold history. The [scalability implementation record](intelligence-scalability-2026-12-04.md) documents their integration, regression scope, source identities and publication gates. The recovery and preparation changes above retain their original task, authority, source and deadline constraints when combined with that work.
