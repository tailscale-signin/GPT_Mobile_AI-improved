# Retained task intent and restrictive operation admission

## Implementation

The accepted original request now has a derived, versioned `engineering.intent.v1`
contract on Android and Gateway. The original request remains authoritative. The
contract records its SHA-256 identity, UTF-16 source length, literal clause text,
source spans, operation/target classifications, prohibitions, unresolved conditions,
and direct contradictions. It explicitly sets `authorization_granted=false` and
`authority=CONSTRAINTS_ONLY`.

`GitHubTaskIntent.kt` and `engineering_intent.py` use the same bounded literal
English dialect. Compound objectives retain distinct exact source spans. Grouped
negative verbs and object-bearing conjuncts preserve inherited negation. Leading
conditions preserve their scope across conjuncts; their provenance is retained as
an original context span. Conditions retain exact source spans into the accepted
original request, without duplicating a potentially long condition or paragraph
for every conjunct. Shared verb groups are scanned iteratively and repeated
identical operations are deduplicated, preventing recursive-regex stack exhaustion.
Clauses without a supported interpretation remain `UNINTERPRETED`; referenced source remains `REFERENCE`.
Neither classification creates authorization or an automatic proof of completion.

Quotes, fenced code, blockquotes, explicit report blocks, and recognized captured
progress reports remain data. Original user directives after an explicit report
end remain constraints. Android reuses `GitHubRequestMaterial`'s existing review
projection and tracks its source line indices. A report's paraphrase never grants
an operation. The compiler retains the original text even when a clause has no
supported semantic interpretation.

The derived view is bounded at 65,536 Unicode code points and 256 clauses. Exceeding
either bound marks the analysis incomplete and blocks the covered mutation
operations at intent admission. The authoritative accepted request is still retained by the
existing task store; bounded analysis does not silently truncate that request.
Diagnostic contradiction edges are bounded at 256, with
`contradictions_truncated=true` when further pairs exist. Every clause still
participates in operation admission, and any reported contradiction still blocks
implementation admission. This avoids quadratic public-output expansion without
discarding the underlying objectives or restrictions.

## Runtime integration

| Boundary | Resulting behavior |
| --- | --- |
| Android acceptance contract | `GitHubAcceptanceContract.json` includes the compiled intent beside the original request. Legacy refinement can add this derived field without changing accepted wording, criterion identities, budgets, or deadlines. An existing altered intent is not silently replaced. |
| Android Gateway submission | `GatewayEngineeringModels.withPreflight` compares the optional returned contract against the exact submitted objective. Implement requests with conflicting or incompatible publication restrictions are rejected. Read/plan requests retain restrictions without acquiring write authority. |
| Gateway preflight and durable create | Preflight returns the contract and blocks incompatible implement routes before policy probes. `EngineeringStore.create` recomputes it after resolving continuation to the original task and retains it transactionally. |
| Gateway continuation | `original_task` checks the saved contract against the saved original objective. The literal follow-up “continue” cannot replace the original restrictions or broaden task scope. Preflight distinguishes submitted-turn and resolved-original contracts. |
| Gateway mutation admission | `EngineeringService.validate_mutation` checks phase effects, actual changed paths and deletions before existing execution-integrity and binding checks. The existing ownership, publication journal, and reconciliation rules remain authoritative. |
| Native tool budget | `ToolExecutionBudget` checks recognized effects before the authorization callback or call acquisition. A rejected call has an explicit nondispatched receipt bound to the original request digest. Reads remain available. |
| Native retained patch | A stage ID does not provide trustworthy file paths. Only native GitHub owners may defer a path-specific check. The budget carries the original restrictions in `GitHubTaskIntentScope`; `GitHubWorkspaceClient.commitFiles` checks actual resolved files before preparation or HTTP. Nested scopes retain parent restrictions. Global no-commit/no-push restrictions are still checked early. |

Native mapping includes direct and facade commit operations, legacy `update_file`
with its normalized singular path, immediate staged commits, branches/tags,
PR publication/merge, release changes, deletions, issue/PR/milestone closure, and
the implemented dependency/collaboration removals. A path-specific restriction is
not applied to an unrelated metadata resource as though it were that file.

Agent repair enrollment (`agent_merge_enable/update`) permits source repair; it
does not control auto-merge. Its possible source/commit/push/deletion effects are
checked, while actual `pr_enable_auto_merge` is a merge effect. Copilot task creation
has source/commit/push/deletion effects and a PR-creation effect when the API's
explicit `create_pull_request` field is true. No model-provided path list or prompt
promise narrows those delegated effects: unavailable remote file constraints cause
conservative rejection under a conflicting retained restriction.

Manual workflow dispatch and rerun do not establish a trusted effect boundary.
When a retained restriction could be affected, admission reports
`TASK_INTENT_EFFECTS_UNVERIFIED`. Workflow status and logs remain readable. A
workflow name, caller-supplied “safe” flag, or successful CI result does not prove
that its future execution cannot publish, deploy, or modify a protected target.

## Conditions and evidence

Arbitrary conditions stay unresolved. The implemented CI predicate recognizes a
small set of literal forms, such as “merge after CI passes” and “do not merge until
CI passes.” “Do not merge after CI passes” is not transformed into permission.

Gateway resolves that predicate only from an existing complete inventory receipt
bound to the saved repository, PR, head and base, with observed successful checks,
verified required-check policy, successful aggregate state, and no blocked,
unsatisfied, or conflicting observations. A nonempty preview, another PR's green
checks, a changed base, or hidden policy is insufficient.

Native direct merge can defer the recognized CI predicate to its existing exact
head/base health guard and fresh pre-dispatch PR check. That guard requires complete
current check evidence, successful selected checks and aggregate state, and eligible
merge policy. This is a delegation to that specific verifier, not a claim that tool
arguments prove CI success. Other conditionally gated operations and remote
auto-merge enrollment do not receive this deferral.

## Verification and qualification boundary

The repeatable host driver is `scripts/validation/engineering_intent_host.py`.
It compiles the whole intent, request-material, operation-admission, dispatch-scope,
and typed rejection owners. Facade action translation is compiled from exact
production declarations. It executes `GitHubTaskIntentTest` and
`GitHubIntentAdmissionTest`, then compares Kotlin and Python contracts for identical
requests, including Unicode spans, CR/LF variants, inherited constraints, reports,
conditions, resource targets, and bounded-analysis failures. Adversarial-size
regressions retain 256 conditionally gated objectives from a 15,500-character
request in a contract below 256 KiB, and bound repeated conflict diagnostics.
They also cover 1,000 shared verbs, repeated supported CI qualifiers, and Unicode
code-point limits on both platforms.

The driver refuses to overwrite an existing receipt before touching generated
files. It records each executed JUnit method, hashes source files and exact
production declarations, and checks the runner, sources, generated declarations,
dependency jars and base revision again after execution. A `PASSED` receipt
requires compilation, JUnit, bridge execution, complete cross-language equality
and unchanged inputs; the receipt also hashes its text logs.

`gateway/tests/test_gateway_engineering_intent.py` exercises production preflight,
SQLite creation/restart, public projection, continuation, and physical mutation
admission. External model/GitHub I/O uses the existing engineering test fixture.
Focused compiler/intent cases passed, and the adjacent engineering,
conversation-continuity and preflight source suites passed 119 tests during
development. The first wider run encountered only the deliberately stale package
manifest while source integration was in progress; package gates are rerun after
the source freeze.

The host driver does **not** execute the whole Android tool budget or native HTTP
client. Additional full-source regression methods were added to
`GitHubToolBudgetTest`, `GitHubWorkspaceClientTest`, and
`GitHubAcceptanceContractTest` for those boundaries. Their presence is not counted
as a host pass or Android/device qualification. Final integrated source hashes,
counts and text logs belong in the revision-bound evidence receipt; generated
classes, dependency jars and temporary compilation trees are not repository
evidence artifacts.

## Requirement scope

- **B01:** production structured-intent implementation for the bounded literal
  dialect, with an explicit unknown interpretation and no authorization grants.
- **B02:** compound objectives and their literal source/context spans are retained
  through the accepted contract and durable continuation. Unknown clauses remain
  retained, rather than being replaced by a shortened plan.
- **B09:** direct contradictory requested/prohibited operations are detected for
  overlapping recognized targets before implement admission. General work plus a
  restriction on one unrelated file is not automatically a contradiction.
- **B03 remains partial:** retaining every literal clause does not establish a
  complete semantic acceptance/evidence mapping for every arbitrary-language
  requirement. Existing typed acceptance and proof producers continue to govern
  completion.
- **B04 remains partial:** recognized restrictions survive continuation and are
  checked at the described native and Gateway boundaries. This does not certify a
  universal natural-language prohibition parser or complete enforcement across
  unrelated execution tools, custom extensions, and all remote automation.

No Android process-termination, real-device, Windows service, live GitHub mutation,
or end-to-end release qualification is claimed by these host results.

## Recovery and amendment lineage

Automatic post-merge recovery retains the immediate accepted objective byte for
byte. Its failure diagnosis is separate model context and cannot replace or
broaden that objective. Paused-task amendments and literal Continue retain a
server-owned chain of prior restrictions. Admission, model execution and covered
physical mutation paths check the intersection against the actual retained
owners, including authenticated cold history.

The chain binds principal, Gateway, execution binding, repository, source request
and the real predecessor/recovery relation. It is bounded to 64 links, 16 distinct
constraint sources and 65,536 source characters. Capacity exhaustion rolls back
admission and conversation mapping rather than truncating an earlier prohibition.
Already-dispatched unknown outcomes remain available to their original readback
owner; a missing instruction source does not grant a retry or replacement write.

Terminal task deletion walks accepted active or paused dependency owners before
removing a source. A required ancestor remains retained. Once dependent work has
stopped, normal exact-target removal can proceed. This guard does not claim that
external exports, backups or physical storage media are erased.

The new actual-store recovery suite executes 19 cases covering ordinary paused
amendments, repeated Continue, automatic children, cold history, forged lineage,
capacity rollback, lost-create reconciliation, model-envelope separation and
original-owner restrictions. The deletion regression also exercises both refusal
while a dependent task is active and successful removal after cancellation.
Integrated receipts retain their exact source hashes and declared host scope.
