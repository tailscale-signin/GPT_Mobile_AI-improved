# Published-draft acceptance regression qualification and ledger repair

## Result

The scoped host-JVM qualification passes **81/81 tests**. The new ledger regression failed against immutable published draft `cefd285e79890eb9a969f341b05cc946e3e32e83` before the repair: **79 tests, one failure**, precisely the dropped evaluated child proof. Two additional bounds/source-binding regressions were then added; the final 81-test run passes.

No commit, push, PR update or CI bypass was performed by this agent. Root owns integration and publication.

## Confirmed integration bug

`GitHubRequestCompletion.evaluate` produced subordinate diagnosis/change/validation proof, but `GitHubAcceptanceLedger.snapshot` omitted those evaluated rows. It also omitted the new evaluator and mismatch labels. `GitHubAcceptanceWork.outstanding` prefers ledger rows, so the next validation step was lost after ledger attachment and durable restoration.

The repair preserves bounded evaluated proof and the task source observation. The existing accepted criterion remains the authority and is unchanged. This is a projection fix; it does not create a planner or dispatch grant.

## Projection rules

- At most 12 child definitions, with complete unique accepted child IDs and the same parent criterion.
- Evaluated producer, phase, dependency definition, complete-condition scope, conditional flag, source type and `execution_authority=false` must match the accepted child definition.
- Pending dependencies must agree with the preceding child states. Unknown children, producers, states, altered authority, foreign pending dependencies or unlinked receipt IDs do not enter the evaluated projection.
- Child receipt links must already belong to the parent. Retained previews cap at 64 IDs, with `receipt_count` and `receipt_ids_complete=false` when incomplete. These indicators survive repeated projection; the parent retains its original receipt linkage.
- Evaluated reasons cap at 512 characters. Repeated child text caps at 2,048 characters; longer text refers to the unchanged criterion contract.
- Derived PR binding uses a bounded field/type whitelist, exact schema/selector/authorization-source values, and `changes_saved_workspace=false`. It remains evidence. Dispatch still re-derives and revalidates its own task target.
- Internal ledger labels include `SUBORDINATE_PROOF_ACCEPTANCE` and `SUBORDINATE_PROOF_REQUIRED`. The separate diagnostics owner handles exact closed public label compatibility and its value-specific capability handshake. Raw child proof and binding objects are not added to public diagnostic fields.

## Tests

The three new regressions are in the existing `GitHubSubordinateAcceptanceTest`:

1. `generatedSubordinateProofSurvivesLedgerRestorationAndKeepsTheNextValidationStep`: actual completion evaluation → actual ledger attachment → JSON restoration → next-work planning and proof budget; adding successful exact-revision test evidence completes the task and releases the reserve.
2. `ledgerProofProjectionRejectsForeignShapeAndBoundsEvaluatedPreviews`: rejects malformed or oversized child shapes, checks 65→64 receipt preview/count/incomplete metadata, verifies reason bounds, removes unknown fields and checks repeated projection.
3. `generatedLatestPrBindingSurvivesTheLedgerAsEvidenceWithoutWorkspaceAuthority`: actual PR resolver/evaluator output survives attachment; a workspace-authority mutation is rejected.

Whole existing legacy classes qualified against actual owners:

| Class | Passing tests |
| --- | ---: |
| GitHubAcceptanceContractTest | 9 |
| GitHubCriterionAcceptanceRegressionTest | 15 |
| GitHubOperationAcceptanceTest | 10 |
| GitHubRepositoryAcceptanceTest | 4 |
| GitHubReviewWavePlanningTest | 5 |
| GitHubAcceptanceDependenciesTest | 4 |

These 47 legacy tests pass, including existing conditional/no-authority and criterion classification regressions. Together with the prior focused suites and three new ledger cases, the final total is 81.

## Reproduction and evidence

Runner: `../acceptance_binding_host.py` from this directory.

Baseline command uses `--budget --legacy --revision cefd285e79890eb9a969f341b05cc946e3e32e83 --overlay-tests`. Production inputs are read using immutable `git show`; the then-current test overlay is explicitly recorded and SHA-256 bound in the baseline receipt. It contained the first new regression. The baseline receipt does not claim that the two later bounds/source-binding tests existed in that run.

Final command:

```sh
python3 docs/repairs/evidence/intelligence-completion-3414-2026-12-05/acceptance_binding_host.py --repo . --deps /path/to/dependencies --out /tmp/legacy-ledger-fixed --budget --legacy
```

`legacy-ledger-baseline/` and `legacy-ledger-fixed/` each publish `receipt.json`, `compile.log` and `junit.log`. Exact generated host source snapshots remain disposable local outputs and are not included in the repository. Receipts identify source and compiled SHA-256 hashes. The final run compiles 115 effective inputs: 59 whole files, 47 exact declaration slices and 9 declared boundary files. Whole ledger, diagnostic projection, knowledge, excerpt and privacy dependencies replaced the prior enum-only ledger slice. No additional ports were introduced for legacy qualification.

Changed Kotlin was formatted and owned-file `git diff --check` passed. Compiler heap remains 768 MiB and JUnit heap 512 MiB.

## Limits

This is portable host-JVM evidence, not an Android build, Room persistence test, emulator test, HTTP dispatch test, or hosted CI result. Durable full EvidenceBook behavior remains a hosted gate. The separate whole `GitHubRequestCompletionTest` includes a full EvidencePolicy rendering path not in this harness; that class remains hosted. Review tests requiring provider sessions, database models, or full runner integration also remain hosted. No permissive replacement verifier was introduced to claim coverage for those paths.
