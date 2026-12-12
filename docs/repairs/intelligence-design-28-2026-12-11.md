# December 11 intelligence design implementation

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Delivery target: draft PR
`#2651`, `feature/windows-native-benchmark-kit`. The implementation starts from
`9a047fbd45bf6e516af057b07d77a41a2622bd26` and retains concurrent branch changes.
The machine-readable [task checkpoint](intelligence-design-28-2026-12-11-task.json)
records the actual integration, validation and publication state.

This work implements the source changes from the 28-action audit. It does not
equate source implementation, host regression success, a live model experiment,
an installed-device scenario and a signed release. In particular, D16 still
requires new matched provider trials, and D28 requires the seven outstanding
mandatory scenarios in their intended environments. Those acceptance items stay
open until their actual executions are observed.

## Problem and resulting behavior

The audited export contains four runs and 140 attempts, including three warmups.
It records 20 failures; the retained source identity is
`651f7601dbc73634e5b4eff7dbd0ae9730949539`, Suite 17 / fixture 5. Its SHA-256 is
`9efb54304e36e81d6291e08305c4ae9635f7e89feef7e7c79db75423dd6ba759`.
Those observations explain the changes below; they are not measurements of this
new source. The regression resource preserves each original failure and grade.
The export did not contain complete raw tool-result bodies, so retained body
digests are explicitly distinguished from available content.

The existing native task and evidence owners remain the execution authority.
Tool offers now follow the active criterion and its prerequisites. Successful
work closes acquisition only when the canonical required ledger is complete.
If the work is verified but the requested final format is unresolved, the native
`FINAL_OUTPUT_VALIDATION` route keeps acquisition closed while the answer is
repaired. Overall task completion remains false until that output succeeds.
Unknown writes, pending decisions, changed authority and stale source evidence
retain their existing precedence.

Accepted output contracts survive continuation. Exact values come from eligible
receipts at the same task, request, repository revision and verification epoch.
Missing, conflicting or stale values remain unresolved. A bounded deterministic
verifier checks supported finite logic and scheduling problems and the existing
linear target contract; it does not certify arbitrary reasoning.

Benchmark Suite 19 / fixture 6 makes the changed rubric explicit. Historical
Suite 17 and 18 builders and grades remain readable under their original policy.
Argument validity, issued-identity validity, order, execution, shortest path and
final format have separate observations. Strict workflow failure can therefore
coexist with verified completion without hiding either result.

The reasoning-comparison follow-up collects supported OpenRouter response
provider and response-ID evidence from the physical request that produced it.
It requires complete invocation and physical-attempt coverage, so a successful
retry cannot conceal a missing earlier observation. Flat imported settings are
not a substitute for typed receipts. Saved-profile reasoning trials can enroll
under their own execution policy; execution-mode comparisons still exclude that
policy. The [serving-route record](intelligence-serving-route-2026-12-11.md)
describes supported endpoints and the remaining unknowns.

Concurrent-source review also reproduced a Gateway suspension defect: a saved
mutation stopped by a local credential check before any MCP call was recorded as
an unknown write, preventing retry even after explicit resume. The action journal
now retains a distinct, proven `not_dispatched` outcome. Only the local admission
check before I/O may produce it. A retry must retain the original immutable
identity and pass current authorization; exceptions from the request itself stay
uncertain. The legacy SQLite state constraint migrates in one transaction while
preserving prior outcomes and attempt records. The focused 64-test execution
includes restart, migration rollback, malformed proof and lost-response controls.

## Implementation map

Paths below are relative to
`app/src/main/kotlin/dev/chungjungsoo/gptmobile/` unless prefixed otherwise.
The checkpoint retains the full original acceptance text and owner paths.

| Action | Implemented behavior and main owners | Remaining acceptance boundary |
| --- | --- | --- |
| D01 | `data/agent/ProgressiveToolCatalog` and `data/benchmark/BenchmarkPublicWorkflowPlan` project authorized offers from current criteria, dependencies and issued workflow state. All seven fixture workflow kinds have explicit transitions. | Full catalog and Android controller execution remain app/CI gates; raw and assisted experiments remain separate. |
| D02 | Existing native next-action and authorization owners retain authority; assisted transitions require issued SHA, session, cursor, job and path identities. Failed reconciliation keeps the original uncertain operation. | Live authenticated service and actual client boundaries remain separate qualification. |
| D03 | `GitHubAcceptanceWork.verifiedComplete` requires unique nonblank canonical criterion IDs and required PASS rows. `outputValidationPending` admits only a source-bound native output-only failure; `GitHubNextActionPolicy` and the catalog retire acquisition. | Full session, catalog and publication wiring must pass normal app tests. No output repair grants merge authority. |
| D04 | `ToolArgumentRepairState` persists action/schema/scope/constraint identity and proposal digests beneath `ToolArgumentRepairBudget`. New call IDs or repeated guesses cannot restore consumed allowance. | Android persistence and full runner recovery are broader than the scoped state tests. |
| D05 | `RequestedFinalOutput`, the immutable task contract journal, `CombinedContinuationCheckpoint` and `AnswerValidationSession` preserve exact scalar, supported JSON/schema, table and prose constraints. Malformed present contracts remain unresolved. | Actual Room/process-death recovery and complete delivery integration require app/device evidence. |
| D06 | `GitHubFinalOutput` projects a unique authorized receipt value or validates a shaped model draft against authorized facts. Raw answers and unique matching model lineage remain distinct from application reports. | No guessed value, arbitrary paraphrase or missing raw body becomes proof. |
| D07 | `BenchmarkFinalRepair` gives measured length/range/target feedback and records unchanged repair as no progress. One no-tools repair retains original budgets, deadline and grade. | New model behavior and speed improvement require fresh trials. |
| D08 | `RequestedFiniteAnswer` uses whole-problem bounded grammars and existing solvers; `AnswerCompletionChecks` validates the requested target and preserves parsed premises in checkpoints. | Unsupported, inconsistent and ambiguous problems remain unresolved; this is not a universal solver. |
| D09 | Suite 19 explicitly requests A/B/C labels. A separate semantic diagnostic recognizes the old `Box C` observation without rewriting Suite 17/18 strict outcomes. | New model compliance remains unmeasured until a current run. |
| D10 | `BenchmarkToolDimensions` separates schema, issued arguments, selection, state order, verified execution, minimal path, factual value and final format; absent proof stays null. | A recovered execution does not become a first-pass strict success. |
| D11 | Suite 19 adds bounded rain inflection and contradiction controls. Concept coverage is no longer promoted to general factual correctness; unknown facts remain unknown. | The rubric does not certify every possible scientific statement. |
| D12 | `BenchmarkScorePopulation` and unified score UI expose numerators, denominators, warmups, duplicates, unknowns and weights, including separate basic-tool and engineering populations. | Compose rendering and app export integration remain normal Android gates. |
| D13 | `ReasoningDecisionEvidence` exposes saved Off/Auto/On resolution and actual serialized request controls. Recovery does not silently enable reasoning. | Requested settings alone do not establish provider compliance. |
| D14 | Reasoning receipts bind exact endpoint/model/catalog and wire schema, replay and output shape, with explicit stale/unsupported/unknown/default reasons. | Native provider capabilities cannot be inferred from an aggregator alias. |
| D15 | Request serialization, response identity, acknowledged effort and observed usage remain separate. HTTP success alone cannot confirm effective settings. | Unreported effective settings remain unverified. |
| D16 | Controlled reasoning repeats retain the accepted manifest, seed, source, policy, context and non-treatment settings. Compatible observed model/route/cache strata and independent repeats govern comparison. | Actual post-change provider trials, including at least three independent repeats per cohort, are still required. No ranking is inferred from the four old runs. |
| D17 | Quick retest explains reused setup, source, expiry and fresh canary; measurement, scoring, fixture and execution-policy changes invalidate reuse along with existing identity fences. | Setup savings and remote serving revision remain unknown when not measured/reported. |
| D18 | `ToolSchemaProjectionCache` and catalog fingerprints bind serializer/projection/native scope and current authorized definitions. Presentation subsets do not revoke authorization; actual allowed inventory does. | Cache reuse is not a probe result or provider acknowledgement. |
| D19 | Batch/case timing uses monotonic intervals and their union, records bookkeeping and repair phases, and exposes clipping, truncation and unattributed time. | Full lifecycle/storage behavior and device timings remain unmeasured. |
| D20 | Efficiency is shown beside valid output, strict/recovered workflow outcomes, extra calls, per-verified-step tokens and qualified throughput. Provider output totals are not double-counted with reasoning tokens. | Unknown prices/usage remain unknown; necessary recovery is not labeled entirely avoidable. |
| D21 | Evidence replay prioritizes the active accepted criterion and transitive dependencies while durable original receipts, pending results and cited evidence remain protected. | Token/latency benefits need matched current-build measurements. |
| D22 | Existing original-task continuation, durable budget/deadline and uncertain-write owners were retained and exercised by selected host continuity cases. | Android death/restart, Gateway restart and the complete original-task entry path remain mandatory environment qualification. |
| D23 | `scripts/validation/qualify_gateway_host_evidence.py` captures source before imports, runs declared cases, rejects stale bytecode/reused modules/changed inputs, and writes immutable logs/receipts. Generation reports separate listed and current-source evidence. | A source hash change without a new execution cannot refresh a pass. Historical evidence remains historical. |
| D24 | Existing expected-head, accepted-review-path and post-green source fences retain concurrent changes and refuse overlapping or stale mutations. This implementation also reconciles actual remote commits before pushing. | Local Git reconciliation does not qualify the app's complete concurrent-update scenario. |
| D25 | Comparison identities include suite, fixtures, seed, validator, execution, measurement/scoring policy and installed artifact. Export copies and shared physical executions cannot add independent observations. | Post-change benefit requires post-change measurements; old grades keep their own policy. |
| D26 | Reporting distinguishes raw model fixtures, assisted fixtures, repair, production orchestration, verified production tasks and device proof. | A fixture or host pass cannot close an installed-device or release requirement. |
| D27 | The anonymized `app/src/test/resources/benchmark/intelligence-failures-2026-12-11.json` retains all 20 failures with original hashes, contracts, outcomes and diagnostic distinctions. | Provider-generated behavior is tested separately from deterministic grading; missing raw bodies remain disclosed. |
| D28 | Existing qualification runners and release conditions remain in force, with explicit source/artifact/environment requirements. No scenario was promoted by editing this document. | Seven mandatory scenarios and current-candidate/main/publication gates must actually pass. |

## Validation and evidence integrity

Reproducible scoped runners live under `scripts/validation/`:

- `runtime_action_projection_host.py`: whole workflow/state/cache/evidence owners,
  exact declaration slices and explicit unused Android/provider ports; includes a
  missing-revision-pin negative control that must fail.
- `intelligence_contracts_host.py`: whole output/answer-validation/journal owners,
  preserved failure corpus, score populations and exact declaration slices.
- `benchmark_observability_host.py`: actual reasoning receipt/catalog,
  comparison/timing/efficiency/evidence reducers and declared boundary ports.
- `qualify_gateway_host_evidence.py`: real selected Python unittest cases in a
  fresh process, bound to pre-import repository sources, selection ledger,
  runner, Python environment, unchanged revision and immutable log.

Dependency artifacts are checked against pinned SHA-256 values before scoped JVM
execution. JUnit output envelopes retain the original captured text and digest;
readable log copies remove only trailing empty lines. Immutable Gateway logs and
all original execution receipts remain unchanged. Receipts record exactly which sources, declarations and boundary
ports were compiled and which integration sources were not executed. A boundary
port's recorded source hash can validate that fixture input; it never establishes
that the Android framework or transport behind the port was exercised.

The final observed counts, commands and retained paths are recorded in the task
checkpoint after each execution. Counts from focused runs, corpus replay,
selected architecture mappings and the canonical fast gate overlap and must not
be summed as independent tests. In particular, 32 selected architecture mappings
refer to 31 distinct host cases.

The source/evidence validator checks original receipt bytes and complete source
bindings before counting a current record. It does not silently replace old
source hashes. The fresh runner snapshots inputs before unittest imports,
isolates bytecode cache, rejects preloaded repository modules, retains observed
module identities even when removed from `sys.modules`, and rejects revision,
ledger, input or discovery changes. Existing receipts and their logs stay
immutable; reruns use new paths.

The frozen combined candidate `48112d69c` passed the canonical fast gate with
1,435 reported tests and seven skips, without changing any tracked input. Its
receipt remains immutable. Six concurrent commits through `bdd97e5c` subsequently
added task forecasts and hardened atomic Gateway recovery backups. Their sources
were merged normally, generated inventories rebuilt, and the full Gateway
manifest regenerated from the combined source. The earlier full Gateway run
remains evidence for its recorded snapshot; new affected-source checks and CI
are recorded separately rather than rewriting that result.

A further concurrent commit, `0eb493909`, tightened tool-ranking receipt identity
and explicit action validation. Its whole ranking owner and exact production
DTO declarations passed all five scoped JVM tests; the prior-owner negative
control compiled and failed precisely the two added regressions. The integrated
source inventories, release scope and affected Kotlin formatting also passed.
This supplements the earlier fast gate; it does not relabel that earlier run as
an execution of the later source.

## Remaining environment and release gates

At integration, this editing host has no selected Android device/ADB, no
configured Android SDK and no normal Gateway GitHub credential. No live-model
route is configured for current-artifact matched experiments. The existing
Android verified-memory guard remains unchanged. These limitations explain
missing executions; they do not convert them into passes.

A separate [hosted qualification review](intelligence-design-28-hosted-qualification.md) distinguishes available emulator/read-only CI paths from the missing task, principal and controlled-event setup. Local environment admission alone is not the basis for these remaining gates.

The seven open mandatory scenarios cover Android termination during work,
thousands of check contexts, concurrent branch movement through actual client
and service boundaries, lost GitHub mutation response, exhausted quota, complete
original-task continuation and hostile instructions in repository data. Historical
passes for other scenarios must still match the candidate's source and intended
environment before release qualification.

The broader Gateway 20 / Intelligence Engine 10 requirement ledger remains
separate from this 28-action audit. Its partial requirements are not promoted by
these commits. Existing Instant–Pro acceptance and coordinated release conditions
in `release-scope.json` and `RELEASE_NOTES.md` remain required.

Delivery proceeds through the existing draft PR, exact-current-head CI and branch
rules, a normal expected-head merge, independent verification of the resulting
main commit, and the normal signed publisher. Android `0.9.66.19` / build `153`
and Gateway `18.1.6` are publication targets, not publication evidence. The task
checkpoint records observed PR/main/tag/asset state; this report does not claim a
merge or release that has not occurred.
